package doanmonhoc.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.Properties;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Bọc Socket TCP bằng TLS cho cả đường lệnh và đường dữ liệu. Server dùng chứng chỉ tự ký, tạo ở lần chạy đầu;
 * Client ghi nhớ vân tay của chứng chỉ đó và từ chối nếu lần sau thấy khác (cách SSH dùng).
 */
public final class Tls {
    private static final int HANDSHAKE_TIMEOUT_MS = 15_000;
    // shortcut: mật khẩu cố định, tệp khóa chỉ được giữ kín nhờ quyền thư mục người dùng; dùng thật thì hỏi mật khẩu riêng
    private static final String KEY_PASSWORD = "labftp";
    private static SSLContext serverContext;
    private static String serverFingerprint;
    private static SSLContext clientContext;

    private Tls() {
    }

    /** Thư mục riêng của người dùng Windows, nằm ngoài project để không bị đóng gói theo mã nguồn. */
    public static Path homeDir() throws IOException {
        String custom = System.getProperty("labftp.home");
        return Files.createDirectories(custom != null ? Path.of(custom) : Path.of(System.getProperty("user.home"), ".labftp"));
    }

    /** Vân tay SHA-256 của chứng chỉ máy chủ, tạo chứng chỉ nếu chưa có. */
    public static synchronized String serverFingerprint() throws IOException {
        serverContext();
        return serverFingerprint;
    }

    /** Bắt tay TLS phía Server trên một Socket đã kết nối. Đóng Socket trả về thì raw cũng đóng. */
    public static SSLSocket serverSocket(Socket raw) throws IOException {
        return handshake(serverContext(), raw, false);
    }

    /** Bắt tay TLS phía Client. host và port là địa chỉ của đường lệnh, dùng làm tên để nhớ chứng chỉ. */
    public static SSLSocket clientSocket(Socket raw, String host, int port) throws IOException {
        SSLSocket s = handshake(clientContext(), raw, true);
        try {
            checkKnownServer(host, port, fingerprint((X509Certificate) s.getSession().getPeerCertificates()[0]));
            return s;
        } catch (IOException e) {
            raw.close();
            throw e;
        }
    }

    private static SSLSocket handshake(SSLContext context, Socket raw, boolean clientMode) throws IOException {
        try {
            int oldTimeout = raw.getSoTimeout();
            raw.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            SSLSocket s = (SSLSocket) context.getSocketFactory()
                    .createSocket(raw, raw.getInetAddress().getHostAddress(), raw.getPort(), true);
            s.setUseClientMode(clientMode);
            s.startHandshake(); // bắt tay ngay, vì tệp rỗng không có byte nào để kích hoạt bắt tay
            raw.setSoTimeout(oldTimeout);
            return s;
        } catch (IOException e) {
            raw.close();
            throw e;
        }
    }

    private static synchronized void checkKnownServer(String host, int port, String fingerprint) throws IOException {
        Path file = homeDir().resolve("known_servers.properties");
        Properties known = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                known.load(in);
            }
        }
        String name = (host + "_" + port).replace(':', '.');
        String old = known.getProperty(name);
        if (old == null) {
            known.setProperty(name, fingerprint);
            try (OutputStream out = Files.newOutputStream(file)) {
                known.store(out, "Van tay chung chi cua cac may chu LabFTP da ket noi");
            }
        } else if (!old.equals(fingerprint)) {
            throw new IOException("Chứng chỉ của máy chủ " + host + ":" + port + " khác lần trước, có thể máy khác đang giả làm Server."
                    + " Nếu bạn vừa đổi máy Server thì xóa tệp " + file + " rồi kết nối lại");
        }
    }

    private static synchronized SSLContext serverContext() throws IOException {
        if (serverContext == null) {
            Path file = homeDir().resolve("server.p12");
            if (!Files.exists(file)) {
                createKeyStore(file);
            }
            try (InputStream in = Files.newInputStream(file)) {
                KeyStore keys = KeyStore.getInstance("PKCS12");
                keys.load(in, KEY_PASSWORD.toCharArray());
                KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                factory.init(keys, KEY_PASSWORD.toCharArray());
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(factory.getKeyManagers(), null, null);
                serverFingerprint = fingerprint((X509Certificate) keys.getCertificate("labftp"));
                serverContext = context;
            } catch (GeneralSecurityException e) {
                throw new IOException("Không đọc được chứng chỉ của Server: " + file, e);
            }
        }
        return serverContext;
    }

    /** Java không có hàm công khai để tạo chứng chỉ tự ký, nên gọi keytool có sẵn trong JDK. */
    private static void createKeyStore(Path file) throws IOException {
        Path temp = file.resolveSibling("server-" + ProcessHandle.current().pid() + ".tmp");
        Files.deleteIfExists(temp);
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "labftp", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=LabFTP Server",
                "-validity", "3650", "-storetype", "PKCS12", "-keystore", temp.toString(), "-storepass", KEY_PASSWORD)
                .redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes());
        try {
            if (p.waitFor() != 0) {
                throw new IOException("Không tạo được chứng chỉ cho Server: " + output.trim());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Việc tạo chứng chỉ bị ngắt", e);
        }
        Files.move(temp, file);
    }

    private static synchronized SSLContext clientContext() throws IOException {
        if (clientContext == null) {
            try {
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[]{new SelfSignedTrust()}, null);
                clientContext = context;
            } catch (GeneralSecurityException e) {
                throw new IOException("Máy này không bật được TLS", e);
            }
        }
        return clientContext;
    }

    private static String fingerprint(X509Certificate cert) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        } catch (GeneralSecurityException e) {
            throw new IOException("Không đọc được chứng chỉ", e);
        }
    }

    /** Chứng chỉ tự ký không có tổ chức nào bảo đảm, nên việc tin hay không do checkKnownServer quyết định sau khi bắt tay. */
    private static final class SelfSignedTrust implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
