package doanmonhoc.web;

import doanmonhoc.common.AppConfig;
import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.NetworkUtil;
import doanmonhoc.common.SmtpMailer;
import doanmonhoc.db.CachedDataStore;
import doanmonhoc.db.DataStore;
import doanmonhoc.db.InMemoryDataStore;
import doanmonhoc.db.TransferLogRecord;
import doanmonhoc.db.UserRecord;
import doanmonhoc.server.ClientSessionInfo;
import doanmonhoc.server.FileStorage;
import doanmonhoc.server.FtpServer;
import doanmonhoc.server.TwoFactor;
import java.io.IOException;
import java.net.BindException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Điều khiển Mini-FTP Server từ trang web, làm cùng việc với ServerFrame.
 */
public final class ServerControl implements AutoCloseable, ClientSessionInfo.ServerListener {
    private final AppConfig config;
    private final DataStore dataStore;
    private final LineLog log = new LineLog();
    private volatile List<ClientSessionInfo> sessions = List.of();
    /** Tăng mỗi khi có người xin quyền, để trang Server biết mà tải lại danh sách. */
    private volatile long askCount;
    private volatile FtpServer ftpServer;
    /** Các địa chỉ LAN của máy này lúc khởi động, địa chỉ chính đứng đầu. */
    private volatile List<String> ips = List.of();
    private volatile String status = "Server đang dừng";
    private volatile boolean dbWasOk = true;
    private String port;

    public ServerControl(AppConfig config) {
        this.config = config;
        this.dataStore = config.hasSupabaseConfig()
                ? CachedDataStore.open(config.getSupabaseUrl(), config.getSupabaseKey())
                : new InMemoryDataStore();
        this.port = String.valueOf(config.getServerPort());
    }

    @Override
    public void onLog(String message) {
        log.add(message);
    }

    @Override
    public void onSessionsChanged(List<ClientSessionInfo> sessions) {
        this.sessions = sessions;
    }

    @Override
    public synchronized void onPermissionRequested() {
        askCount++;
    }

    private boolean isRunning() {
        FtpServer s = ftpServer;
        return s != null && s.isRunning();
    }

    synchronized void start(int port) throws IOException {
        if (isRunning()) {
            throw new IOException("Server đang chạy rồi");
        }
        int min = config.getPasvMinPort();
        int max = config.getPasvMaxPort();
        FtpServer server = new FtpServer(port, min, max, new FileStorage(config.getRootDir()), dataStore, this);
        server.setTwoFactor(new TwoFactor(config.getMailer(), System::currentTimeMillis));
        try {
            server.start();
        } catch (BindException e) {
            throw new IOException("Không khởi động được Server: cổng " + port + " đang được chương trình khác dùng", e);
        }
        ftpServer = server;
        this.port = String.valueOf(port);
        ips = NetworkUtil.getLocalLanIpv4Addresses();
        status = "IP LAN: " + ips.get(0) + ":" + port + " (PASV " + min + "-" + max + ")";
        log.add(NetworkUtil.connectHint(ips, " cổng " + port + " (PASV " + min + "-" + max + ")"));
    }

    synchronized void stop() {
        if (isRunning()) {
            ftpServer.stop();
        }
        status = "Server đang dừng";
    }

    synchronized Map<String, Object> state(long logFrom) {
        Map<String, Object> out = new HashMap<>(log.since(logFrom));
        out.put("running", isRunning());
        out.put("status", status);
        out.put("ips", ips);
        out.put("vpn", ips.stream().filter(NetworkUtil::isVpnAddress).findFirst().orElse(""));
        out.put("twoFactor", config.getMailer() != null);
        out.put("port", port);
        out.put("askCount", askCount);
        out.put("sessions", sessions.stream().map(s -> Map.of(
                "id", s.sessionId(), "ip", s.remoteIp(), "user", s.username(),
                "dir", s.currentDir(), "status", s.status())).toList());
        return out;
    }

    /** Không trả địa chỉ hay khóa Supabase về trình duyệt. */
    Map<String, Object> database() {
        boolean ok = dataStore.ping();
        if (dataStore instanceof InMemoryDataStore) {
            return Map.of("text", "DB: Cục bộ (chưa gắn Supabase)", "level", "warn");
        }
        if (ok != dbWasOk) {
            log.add(ok ? "Đã nối lại Supabase, các thay đổi lưu tạm đã được gửi bù"
                    : "Cảnh báo: không kết nối được Supabase, Server dùng dữ liệu lưu tạm và gửi bù khi có mạng");
            dbWasOk = ok;
        }
        return Map.of("text", ok ? "Supabase: Đã kết nối" : "Supabase: Mất mạng, dùng dữ liệu lưu tạm", "level", ok ? "ok" : "warn");
    }

    List<Map<String, Object>> users() throws IOException {
        return dataStore.listUsers().stream().map(u -> Map.<String, Object>of(
                "username", u.username(), "role", u.role(), "home", u.homeSubdir(),
                "active", u.active(), "email", u.email(), "admin", u.isAdmin())).toList();
    }

    /** Mỗi dòng: grantee được (hoặc đang xin) tải tệp của owner. */
    List<Map<String, Object>> permissions() throws IOException {
        return dataStore.listPermissions().stream().map(p -> Map.<String, Object>of(
                "grantee", p.grantee(), "owner", p.owner(), "granted", p.granted())).toList();
    }

    /** allowed là false thì thu hồi quyền, hoặc từ chối yêu cầu đang chờ. */
    void setPermission(String grantee, String owner, boolean allowed) throws IOException {
        for (String name : new String[]{grantee, owner}) {
            UserRecord user = dataStore.findUser(String.valueOf(name)).orElseThrow(() -> new IOException("Không có tài khoản " + name));
            if (user.isAdmin()) {
                throw new IOException("Quản trị viên tải được mọi tệp, và tệp của quản trị viên thì ai cũng tải được");
            }
        }
        if (grantee.equals(owner)) {
            throw new IOException("Tài khoản nào cũng tải được tệp của chính mình");
        }
        dataStore.setPermission(grantee, owner, allowed);
        log.add(allowed ? "Admin cho " + grantee + " tải tệp của " + owner : "Admin không cho " + grantee + " tải tệp của " + owner);
    }

    /** email rỗng thì tài khoản chỉ cần mật khẩu. */
    void setEmail(String username, String email) throws IOException {
        String value = checkedEmail(email);
        dataStore.findUser(String.valueOf(username)).orElseThrow(() -> new IOException("Không có tài khoản " + username));
        try {
            dataStore.setUserEmail(username, value);
        } catch (IOException e) {
            throw noEmailColumn(e);
        }
        log.add(value.isEmpty() ? "Admin tắt xác thực hai lớp của " + username
                : "Admin đặt email nhận mã của " + username + ": " + SmtpMailer.mask(value));
    }

    private static String checkedEmail(String email) throws IOException {
        String value = email == null ? "" : email.trim();
        if (!value.isEmpty() && !SmtpMailer.isValidEmail(value)) {
            throw new IOException("Email không hợp lệ, ví dụ đúng: ten@gmail.com");
        }
        return value;
    }

    private static IOException noEmailColumn(IOException e) {
        String msg = String.valueOf(e.getMessage());
        return msg.contains("PGRST204") && msg.contains("email")
                ? new IOException("Supabase chưa có cột email. Chạy lại database/schema.sql trong SQL Editor rồi thử lại", e) : e;
    }

    void createUser(String username, String password, String email) throws IOException {
        String mail = checkedEmail(email);
        if (username == null || password == null || !UserRecord.isValidUsername(username.trim()) || password.length() < 4) {
            throw new IOException("Tên đăng nhập chỉ gồm chữ thường không dấu, số, dấu _ (tối đa 32 ký tự) và mật khẩu tối thiểu 4 ký tự");
        }
        String name = username.trim();
        try {
            dataStore.createUser(new UserRecord(name, HashUtil.hashPassword(password), "student", "home/" + name, true, mail));
        } catch (IOException e) {
            throw noEmailColumn(e);
        }
        log.add("Admin đã tạo tài khoản sinh viên: " + name);
    }

    /** Khóa tài khoản thì ngắt luôn các phiên đang mở của tài khoản đó. */
    void setLocked(String username, boolean locked) throws IOException {
        UserRecord user = dataStore.findUser(username).orElseThrow(() -> new IOException("Không có tài khoản " + username));
        if (user.isAdmin()) {
            throw new IOException("Không khóa tài khoản quản trị");
        }
        dataStore.setUserActive(username, !locked);
        FtpServer s = ftpServer;
        if (locked && s != null) {
            s.disconnectUser(username);
        }
        log.add("Đã cập nhật trạng thái tài khoản " + username + ": " + (locked ? "Khóa" : "Mở khóa"));
    }

    List<Map<String, Object>> history() throws IOException {
        return dataStore.listTransferLogs(100).stream().map(ServerControl::historyRow).toList();
    }

    private static Map<String, Object> historyRow(TransferLogRecord l) {
        Map<String, Object> row = new HashMap<>();
        row.put("time", l.createdAt());
        row.put("user", l.username());
        row.put("action", l.action());
        row.put("path", l.filePath());
        row.put("size", FileItem.formatSize(l.bytesTransferred()) + " / " + FileItem.formatSize(l.totalBytes()));
        row.put("resumed", FileItem.formatSize(l.resumedFrom()));
        row.put("status", l.status());
        row.put("sha", l.sha256Ok() == null ? "-" : l.sha256Ok() ? "Khớp" : "Lệch");
        return row;
    }

    @Override
    public void close() {
        stop();
    }
}
