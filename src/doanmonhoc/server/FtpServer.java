package doanmonhoc.server;

import doanmonhoc.common.Tls;
import doanmonhoc.db.DataStore;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.StandardSocketOptions;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.net.ExtendedSocketOptions;

/**
 * Máy chủ Mini-FTP đa luồng lắng nghe kết nối TCP Control và phân phối ClientHandler.
 */
public final class FtpServer {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final int requestedPort;
    private final int pasvMinPort;
    private final int pasvMaxPort;
    private final AtomicInteger pasvCursor = new AtomicInteger(0);
    private final FileStorage storage;
    private final DataStore dataStore;
    private final ClientSessionInfo.ServerListener listener;
    private final LoginGuard loginGuard = new LoginGuard(System::currentTimeMillis);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger seq = new AtomicInteger(0);
    private final ConcurrentHashMap<String, ClientSessionInfo> sessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientHandler> handlers = new ConcurrentHashMap<>();

    private TwoFactor twoFactor = new TwoFactor(null, System::currentTimeMillis);
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private Thread acceptThread;

    public FtpServer(int port, FileStorage storage, DataStore dataStore, ClientSessionInfo.ServerListener listener) {
        this(port, 0, 0, storage, dataStore, listener);
    }

    public FtpServer(
            int port,
            int pasvMinPort,
            int pasvMaxPort,
            FileStorage storage,
            DataStore dataStore,
            ClientSessionInfo.ServerListener listener
    ) {
        this.requestedPort = port;
        this.pasvMinPort = pasvMinPort;
        this.pasvMaxPort = pasvMaxPort;
        this.storage = storage;
        this.dataStore = dataStore;
        this.listener = listener;
    }

    /** Bật lớp đăng nhập thứ hai cho các tài khoản có email. Gọi trước start(). */
    public void setTwoFactor(TwoFactor twoFactor) {
        this.twoFactor = twoFactor;
    }

    public synchronized void start() throws IOException {
        if (running.get()) {
            return;
        }
        String fingerprint = Tls.serverFingerprint();
        serverSocket = new ServerSocket(requestedPort, 50, InetAddress.getByName("0.0.0.0"));
        pool = Executors.newCachedThreadPool();
        running.set(true);
        log("Server khởi động trên cổng " + serverSocket.getLocalPort() + " (" + dataStore.getBackendName() + ")");
        log("Mã hóa TLS đã bật, vân tay chứng chỉ: " + fingerprint.substring(0, 16));
        log(twoFactor.isOn() ? "Xác thực hai lớp đã bật: tài khoản có email phải nhập thêm mã 6 số"
                : "Xác thực hai lớp đang tắt: chưa điền mail.user và mail.password trong config.properties");

        acceptThread = new Thread(this::acceptLoop, "LabFTP-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        if (pool != null) {
            pool.shutdown();
        }
        handlers.values().forEach(ClientHandler::disconnect);
        sessions.clear();
        notifySessions();
        log("Server đã dừng");
    }

    /** Ngắt mọi phiên của một tài khoản, dùng khi admin khóa tài khoản đó. */
    public void disconnectUser(String username) {
        for (ClientHandler handler : handlers.values()) {
            if (handler.belongsTo(username)) {
                handler.disconnect();
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getPort() {
        return serverSocket == null ? requestedPort : serverSocket.getLocalPort();
    }

    public FileStorage getStorage() {
        return storage;
    }

    public DataStore getDataStore() {
        return dataStore;
    }

    TwoFactor getTwoFactor() {
        return twoFactor;
    }

    LoginGuard getLoginGuard() {
        return loginGuard;
    }

    /**
     * Mở ServerSocket kênh Data trong dải cổng PASV cấu hình (hoặc cổng động 0 nếu chưa đặt dải).
     */
    ServerSocket openPasvSocket(int timeoutMs) throws IOException {
        InetAddress bindAll = InetAddress.getByName("0.0.0.0");
        if (pasvMinPort > 0 && pasvMaxPort >= pasvMinPort) {
            int span = pasvMaxPort - pasvMinPort + 1;
            int start = Math.floorMod(pasvCursor.getAndIncrement(), span);
            for (int i = 0; i < span; i++) {
                int candidate = pasvMinPort + ((start + i) % span);
                try {
                    ServerSocket ss = new ServerSocket(candidate, 1, bindAll);
                    ss.setSoTimeout(timeoutMs);
                    return ss;
                } catch (IOException ignored) {
                    // Cổng đang bận, thử cổng kế tiếp trong dải
                }
            }
            throw new IOException("Hết cổng trống trong dải PASV " + pasvMinPort + "-" + pasvMaxPort);
        }
        ServerSocket ss = new ServerSocket(0, 1, bindAll);
        ss.setSoTimeout(timeoutMs);
        return ss;
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket client = serverSocket.accept();
                detectDeadPeer(client);
                String sid = "S" + seq.incrementAndGet();
                String ip = client.getInetAddress().getHostAddress();
                updateSession(new ClientSessionInfo(sid, ip, "(chưa đăng nhập)", "/", "Đang kết nối"));
                ClientHandler handler = new ClientHandler(sid, client, this);
                handlers.put(sid, handler);
                try {
                    pool.submit(handler);
                } catch (RejectedExecutionException serverStopped) {
                    handler.disconnect();
                }
            } catch (SocketException e) {
                if (running.get()) {
                    log("Lỗi chấp nhận kết nối: " + e.getMessage());
                }
            } catch (IOException e) {
                if (running.get()) {
                    log("Lỗi I/O ServerSocket: " + e.getMessage());
                }
            }
        }
    }

    /** Máy Client mất điện thì không báo gì; Windows tự hỏi thăm khi đường lệnh im 60 giây, hỏi 5 lần cách 10 giây rồi cắt. */
    private static void detectDeadPeer(Socket client) throws IOException {
        client.setOption(StandardSocketOptions.SO_KEEPALIVE, true);
        if (client.supportedOptions().contains(ExtendedSocketOptions.TCP_KEEPIDLE)) {
            client.setOption(ExtendedSocketOptions.TCP_KEEPIDLE, 60);
            client.setOption(ExtendedSocketOptions.TCP_KEEPINTERVAL, 10);
            client.setOption(ExtendedSocketOptions.TCP_KEEPCOUNT, 5);
        }
    }

    void updateSession(ClientSessionInfo info) {
        sessions.put(info.sessionId(), info);
        notifySessions();
    }

    void removeSession(String sessionId) {
        handlers.remove(sessionId);
        if (sessions.remove(sessionId) != null) {
            notifySessions();
        }
    }

    void log(String msg) {
        String line = "[" + LocalTime.now().format(TIME_FMT) + "] " + msg;
        if (listener != null) {
            listener.onLog(line);
        }
    }

    void permissionRequested(String grantee, String owner) {
        log("[" + grantee + "] ASK xin quyền tải tệp của " + owner + ", chờ admin duyệt ở mục Quản lý tài khoản");
        if (listener != null) {
            listener.onPermissionRequested();
        }
    }

    private void notifySessions() {
        if (listener != null) {
            listener.onSessionsChanged(new ArrayList<>(sessions.values()));
        }
    }
}
