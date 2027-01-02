package doanmonhoc.client;

import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.Protocol;
import doanmonhoc.common.Tls;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Lõi kết nối TCP Control + Data PASV phía Client, hỗ trợ Pause, Resume và xác thực SHA-256.
 */
public final class FtpClientCore implements Closeable {
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int IO_TIMEOUT_MS = 30_000;
    private static final int PROBE_TIMEOUT_MS = 5_000;

    private String host;
    private int port;
    private String username;
    private String password;
    /** Thẻ phiên Server cấp sau khi nhập đúng mã 6 số, để nối lại không phải nhập mã lần nữa. */
    private String ticket;
    private String currentDir = "/";
    private volatile Socket controlSocket;
    private volatile Socket dataSocket;
    private volatile boolean disconnected;
    private BufferedReader in;
    private BufferedWriter out;
    private BiConsumer<String, String> protocolLogger;

    public void setProtocolLogger(BiConsumer<String, String> logger) {
        this.protocolLogger = logger;
    }

    public synchronized String connect(String host, int port) throws IOException {
        close();
        this.host = host;
        this.port = port;
        this.controlSocket = new Socket();
        if (disconnected) {
            throw new IOException("Đã ngắt kết nối");
        }
        Socket raw = this.controlSocket;
        try {
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(IO_TIMEOUT_MS);
            openStreams(raw);
            String welcome = readReply();
            if (!welcome.startsWith("220")) {
                throw new IOException("Phản hồi chào không hợp lệ: " + welcome);
            }
            sendCommand(Protocol.CMD_AUTH + " " + Protocol.AUTH_TLS);
            String reply = readReply();
            if (!reply.startsWith("234")) {
                throw new IOException("Máy chủ chưa hỗ trợ mã hóa TLS, hãy chép bản LabFTP mới sang máy Server (" + reply + ")");
            }
            // controlSocket vẫn là Socket gốc: đóng nó thì đường TLS bên trên đứt ngay, không phải chờ
            openStreams(Tls.clientSocket(raw, host, port));
            return welcome;
        } catch (IOException e) {
            close(); // không để lại đường lệnh chưa mã hóa
            throw e;
        }
    }

    private void openStreams(Socket s) throws IOException {
        this.in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
        this.out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
    }

    public synchronized boolean isConnected() {
        return controlSocket != null && controlSocket.isConnected() && !controlSocket.isClosed();
    }

    /** Mật khẩu đúng, nhưng tài khoản bật xác thực hai lớp: gọi sendCode() rồi confirmCode(). */
    public static final class CodeRequiredException extends IOException {
        /** Email đã che bớt, ví dụ ng***@gmail.com. */
        public final String email;

        CodeRequiredException(String reply) {
            super(reply);
            email = reply.substring(reply.lastIndexOf(' ') + 1);
        }
    }

    public synchronized void sendCode() throws IOException {
        sendCommand(Protocol.CMD_OTP + " " + Protocol.OTP_SEND);
        String reply = readReply();
        if (!reply.startsWith("200")) {
            throw new IOException(reply);
        }
    }

    public synchronized void confirmCode(String code) throws IOException {
        sendCommand(Protocol.CMD_OTP + " " + code, Protocol.CMD_OTP + " ******");
        String line = readLine();
        String[] parts = line.split(" ");
        boolean ok = parts.length == 5 && "230".equals(parts[0]);
        if (protocolLogger != null) {
            protocolLogger.accept("<", ok ? line.substring(0, line.lastIndexOf(' ')) + " ******" : line);
        }
        if (!ok) {
            throw new IOException(line);
        }
        ticket = parts[4];
        currentDir = "/";
    }

    public synchronized String login(String username, String password) throws IOException {
        sendCommand(Protocol.CMD_AUTH + " " + username + " " + password,
                Protocol.CMD_AUTH + " " + username + " ******");
        String reply = readReply();
        if (!reply.startsWith("230") && !reply.startsWith("331")) {
            throw new IOException(reply);
        }
        this.username = username;
        this.password = password;
        if (reply.startsWith("331")) {
            if (ticket == null) {
                throw new CodeRequiredException(reply);
            }
            confirmCode(ticket);
        }
        this.currentDir = "/";
        return reply;
    }

    /**
     * Thử kênh Control; nếu đã đứt hoặc lệch phản hồi thì kết nối, đăng nhập lại và về đúng thư mục cũ.
     */
    public synchronized void ensureConnected() throws IOException {
        if (isConnected()) {
            try {
                controlSocket.setSoTimeout(PROBE_TIMEOUT_MS);
                pwd();
                controlSocket.setSoTimeout(IO_TIMEOUT_MS);
                return;
            } catch (IOException deadConnection) {
                // Kết nối cũ không dùng được nữa, mở phiên mới bên dưới
            }
        }
        String dir = currentDir;
        connect(host, port);
        try {
            relogin();
            // Giữ thư mục cũ kể cả khi CWD lỗi, để lần thử sau không ghi nhầm vào "/"
            currentDir = dir;
            if (!"/".equals(dir)) {
                cwd(dir);
            }
        } catch (IOException e) {
            close(); // chưa đăng nhập xong thì bỏ, để lần sau nối lại từ đầu
            throw e;
        }
    }

    /** Admin vừa bật xác thực hai lớp cho phiên chưa có thẻ, thì coi như hết phiên và người dùng phải đăng nhập lại. */
    private void relogin() throws IOException {
        try {
            login(username, password);
        } catch (CodeRequiredException e) {
            throw new IOException("530 Session expired, log in again", e);
        }
    }

    /** Mở thêm một phiên cùng máy chủ, cùng tài khoản, đứng ở thư mục dir, để truyền song song nhiều tệp. */
    public synchronized FtpClientCore openSibling(String dir, BiConsumer<String, String> logger) throws IOException {
        FtpClientCore other = new FtpClientCore();
        other.setProtocolLogger(logger);
        try {
            other.connect(host, port);
            other.ticket = ticket;
            other.username = username;
            other.password = password;
            other.relogin();
            other.cwd(dir);
            return other;
        } catch (IOException e) {
            other.close();
            throw e;
        }
    }

    public synchronized String pwd() throws IOException {
        sendCommand(Protocol.CMD_PWD);
        String reply = readReply();
        if (!reply.startsWith("257 ")) {
            throw new IOException(reply);
        }
        return reply.substring(4).trim();
    }

    public synchronized String cwd(String dir) throws IOException {
        sendCommand(Protocol.CMD_CWD + " " + dir);
        String reply = readReply();
        if (!reply.startsWith("250 ")) {
            throw new IOException(reply);
        }
        currentDir = reply.substring(4).trim();
        return currentDir;
    }

    public synchronized List<FileItem> list() throws IOException {
        sendCommand(Protocol.CMD_LIST);
        String header = readReply();
        if (!header.startsWith("150 ")) {
            throw new IOException(header);
        }
        int count = Integer.parseInt(header.substring(4).trim());
        List<FileItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            items.add(FileItem.fromProtocolLine(readLine()));
        }
        String done = readReply();
        if (!done.startsWith("226")) {
            throw new IOException(done);
        }
        return items;
    }

    public synchronized void mkdir(String dirName) throws IOException {
        sendCommand(Protocol.CMD_MKDIR + " " + dirName);
        String reply = readReply();
        if (!reply.startsWith("250")) {
            throw new IOException(reply);
        }
    }

    public synchronized void delete(String fileName) throws IOException {
        sendCommand(Protocol.CMD_DELE + " " + fileName);
        String reply = readReply();
        if (!reply.startsWith("250")) {
            throw new IOException(reply);
        }
    }

    /** Xin admin cho tải tệp của người khác. */
    public synchronized void askPermission(String fileName) throws IOException {
        sendCommand(Protocol.CMD_ASK + " " + fileName);
        String reply = readReply();
        if (!reply.startsWith("200")) {
            throw new IOException(reply);
        }
    }

    public synchronized long[] partInfo(String fileName) throws IOException {
        sendCommand(Protocol.CMD_PART + " " + fileName);
        String reply = readReply();
        if (!reply.startsWith("213 ")) {
            throw new IOException(reply);
        }
        String[] parts = reply.substring(4).trim().split("\\s+");
        return new long[]{Long.parseLong(parts[0]), Long.parseLong(parts[1])};
    }

    /** stored là SHA-256 đã lưu lúc tải lên, null nếu máy chủ chưa có bản ghi. */
    public record HashCheck(String actual, String stored) {
    }

    public synchronized HashCheck hash(String fileName) throws IOException {
        sendCommand(Protocol.CMD_HASH + " " + fileName);
        String reply = readReply();
        if (!reply.startsWith("213 ")) {
            throw new IOException(reply);
        }
        String[] parts = reply.substring(4).trim().split("\\s+");
        return new HashCheck(parts[0], "-".equals(parts[2]) ? null : parts[2]);
    }

    public synchronized void abortUpload(String fileName) throws IOException {
        sendCommand(Protocol.CMD_ABOR + " " + fileName);
        String reply = readReply();
        if (!reply.startsWith("250")) {
            throw new IOException(reply);
        }
    }

    public synchronized void rest(long offset) throws IOException {
        sendCommand(Protocol.CMD_REST + " " + offset);
        String reply = readReply();
        if (!reply.startsWith("350")) {
            throw new IOException(reply);
        }
    }

    public synchronized int pasv() throws IOException {
        sendCommand(Protocol.CMD_PASV);
        String reply = readReply();
        if (!reply.startsWith("227 ")) {
            throw new IOException(reply);
        }
        return Integer.parseInt(reply.substring(4).trim());
    }

    public record TransferResult(boolean completed, boolean paused, String sha256, long transferredBytes, String serverMessage) {
    }

    /** Dừng khi chưa gửi byte nào. Chỉ giữ phần dở trên Server khi lượt này vốn đang truyền tiếp phần đó. */
    private TransferResult stoppedWhileHashing(String remoteFileName, boolean resume, boolean cancelled) throws IOException {
        if (cancelled || !resume) {
            try {
                abortUpload(remoteFileName);
            } catch (IOException e) {
                if (!String.valueOf(e.getMessage()).startsWith("550")) {
                    throw e; // chưa dọn được thì không báo là đã dọn; 550 là không có quyền ghi nên không có gì để dọn
                }
            }
        }
        return cancelled ? new TransferResult(false, false, "", 0L, "Đã hủy tải lên và dọn tệp tạm")
                : new TransferResult(false, true, "", resume ? partInfo(remoteFileName)[0] : 0L, "");
    }

    public synchronized TransferResult upload(
            Path localFile,
            String remoteFileName,
            boolean resume,
            AtomicBoolean pauseFlag,
            AtomicBoolean cancelFlag,
            TransferProgress progress
    ) throws IOException {
        long totalSize = Files.size(localFile);
        String localSha = HashUtil.sha256File(localFile, hashed -> {
            if (progress != null) {
                progress.onHashing(hashed, totalSize);
            }
            return !(pauseFlag != null && pauseFlag.get()) && !(cancelFlag != null && cancelFlag.get());
        });
        if (localSha == null) {
            return stoppedWhileHashing(remoteFileName, resume, cancelFlag != null && cancelFlag.get());
        }

        long offset = 0L;
        if (resume) {
            long[] info = partInfo(remoteFileName);
            offset = info[0];
            if (offset > 0 && offset < totalSize) {
                rest(offset);
            } else {
                offset = 0L;
            }
        }

        int dataPort = pasv();
        sendCommand(Protocol.CMD_STOR + " " + totalSize + " " + localSha + " " + remoteFileName);
        String pre = readReply();
        if (!pre.startsWith("150")) {
            throw new IOException(pre);
        }

        long sent = offset;
        long startNs = System.nanoTime();
        boolean stoppedEarly = false;
        try (Socket dataSocket = openDataSocket(dataPort);
             OutputStream dataOut = dataSocket.getOutputStream();
             RandomAccessFile raf = new RandomAccessFile(localFile.toFile(), "r")) {
            raf.seek(offset);
            byte[] buf = new byte[Protocol.CHUNK_SIZE];
            int n;
            while ((n = raf.read(buf)) != -1) {
                if ((pauseFlag != null && pauseFlag.get()) || (cancelFlag != null && cancelFlag.get())) {
                    stoppedEarly = true;
                    break;
                }
                dataOut.write(buf, 0, n);
                sent += n;
                if (progress != null) {
                    long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                    long bps = ((sent - offset) * 1000L) / elapsedMs;
                    progress.onProgress(sent, totalSize, bps, offset);
                }
            }
            dataOut.flush();
            // Báo hết dữ liệu rồi chờ Server đóng trước. Đóng ngay khi còn gói TLS chưa đọc thì TCP hủy luôn phần đang gửi
            dataSocket.shutdownOutput();
            while (dataSocket.getInputStream().read(buf) != -1) {
                // Server không gửi gì thêm trên đường này
            }
        } catch (IOException e) {
            close(); // còn câu trả lời của server chưa đọc, lệnh sau sẽ đọc nhầm
            throw e;
        }

        String finalReply = readReply();
        // Xét 226 trước: server đã lưu xong thì không còn gì để hủy, dù người dùng vừa bấm Hủy
        if (finalReply.startsWith("226")) {
            return new TransferResult(true, false, localSha, sent, finalReply);
        }
        if (cancelFlag != null && cancelFlag.get()) {
            try {
                abortUpload(remoteFileName);
            } catch (IOException ignored) {
            }
            return new TransferResult(false, false, "", sent, "Đã hủy tải lên và dọn tệp tạm");
        }
        if (stoppedEarly || finalReply.startsWith("426")) {
            return new TransferResult(false, true, localSha, sent, finalReply);
        }
        throw new IOException(finalReply);
    }

    public synchronized TransferResult download(
            String remoteFileName,
            Path localTarget,
            boolean resume,
            AtomicBoolean pauseFlag,
            AtomicBoolean cancelFlag,
            TransferProgress progress
    ) throws IOException {
        Path partFile = localTarget.resolveSibling(localTarget.getFileName().toString() + ".part");
        long offset = 0L;
        if (resume && Files.isRegularFile(partFile)) {
            offset = Files.size(partFile);
            if (offset > 0) {
                rest(offset);
            }
        } else {
            Files.deleteIfExists(partFile);
        }

        int dataPort = pasv();
        sendCommand(Protocol.CMD_RETR + " " + remoteFileName);
        String pre = readReply();
        if (!pre.startsWith("150 ")) {
            if (pre.contains("Offset out of range")) {
                Files.deleteIfExists(partFile); // tệp trên máy chủ nay ngắn hơn phần đã tải
            }
            throw new IOException(pre);
        }
        String[] parts = pre.substring(4).trim().split("\\s+");
        long totalSize = Long.parseLong(parts[0]);
        String expectedSha = parts[1].toLowerCase();

        long received = offset;
        long startNs = System.nanoTime();
        boolean stoppedEarly = false;
        try (Socket dataSocket = openDataSocket(dataPort);
             InputStream dataIn = dataSocket.getInputStream();
             RandomAccessFile raf = new RandomAccessFile(partFile.toFile(), "rw")) {
            raf.seek(offset);
            if (offset == 0L) {
                raf.setLength(0L);
            }
            byte[] buf = new byte[Protocol.CHUNK_SIZE];
            int n;
            while ((n = dataIn.read(buf)) != -1) {
                if ((pauseFlag != null && pauseFlag.get()) || (cancelFlag != null && cancelFlag.get())) {
                    stoppedEarly = true;
                    break;
                }
                raf.write(buf, 0, n);
                received += n;
                if (progress != null) {
                    long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                    long bps = ((received - offset) * 1000L) / elapsedMs;
                    progress.onProgress(received, totalSize, bps, offset);
                }
            }
            raf.setLength(received);
        } catch (IOException e) {
            close(); // như ở upload()
            throw e;
        }

        String finalReply = readReply();
        if (cancelFlag != null && cancelFlag.get()) {
            Files.deleteIfExists(partFile);
            return new TransferResult(false, false, "", received, "Đã hủy tải xuống");
        }
        if (stoppedEarly || received < totalSize) {
            return new TransferResult(false, true, expectedSha, received, finalReply);
        }

        String actualSha = HashUtil.sha256File(partFile);
        if (!actualSha.equalsIgnoreCase(expectedSha)) {
            Files.deleteIfExists(partFile); // giữ lại thì lần Tiếp tục nào cũng lệch
            throw new IOException("552 Checksum mismatch: expected " + expectedSha + " got " + actualSha);
        }
        try {
            Files.move(partFile, localTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(partFile, localTarget, StandardCopyOption.REPLACE_EXISTING);
        }
        return new TransferResult(true, false, actualSha, received, finalReply);
    }

    public synchronized void quit() {
        if (!isConnected()) {
            return;
        }
        try {
            sendCommand(Protocol.CMD_QUIT);
            readReply();
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    /**
     * Ngắt ngay cả khi đang truyền tệp. Không dùng synchronized, vì luồng truyền đang giữ khóa
     * của đối tượng này; đóng socket làm luồng đó gặp IOException và dừng, tệp .part được giữ lại.
     */
    public void disconnectNow() {
        disconnected = true;
        for (Socket socket : new Socket[]{controlSocket, dataSocket}) {
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public synchronized void close() {
        try {
            if (controlSocket != null && !controlSocket.isClosed()) {
                controlSocket.close();
            }
        } catch (IOException ignored) {
        }
        controlSocket = null;
        in = null;
        out = null;
    }

    private Socket openDataSocket(int dataPort) throws IOException {
        Socket s = new Socket();
        dataSocket = s;
        if (disconnected) {
            throw new IOException("Đã ngắt kết nối");
        }
        try {
            s.connect(new InetSocketAddress(host, dataPort), CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            throw new IOException("Không nối được cổng dữ liệu " + dataPort + " của máy chủ. Kiểm tra tường lửa máy chủ"
                    + " đã mở dải cổng dữ liệu chưa, rồi bấm Tiếp tục. (" + e.getMessage() + ")", e);
        }
        s.setSoTimeout(IO_TIMEOUT_MS);
        return Tls.clientSocket(s, host, port);
    }

    private void sendCommand(String cmd) throws IOException {
        sendCommand(cmd, cmd);
    }

    private void sendCommand(String wireCmd, String logCmd) throws IOException {
        if (out == null) {
            throw new IOException("Chưa kết nối tới máy chủ");
        }
        if (protocolLogger != null) {
            protocolLogger.accept(">", logCmd);
        }
        try {
            out.write(wireCmd);
            out.write("\r\n");
            out.flush();
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    /** Đọc lỗi thì đóng luôn đường lệnh, để lần sau nối lại thay vì đọc nhầm câu trả lời đến muộn. */
    private String readLine() throws IOException {
        try {
            String line = in.readLine();
            if (line == null) {
                throw new IOException("Server đã đóng kết nối");
            }
            return line;
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    private String readReply() throws IOException {
        String line = readLine();
        if (protocolLogger != null) {
            protocolLogger.accept("<", line);
        }
        return line;
    }
}
