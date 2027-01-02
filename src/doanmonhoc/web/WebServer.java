package doanmonhoc.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import doanmonhoc.common.MiniJson;
import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Phục vụ giao diện HTML tại localhost và chuyển thao tác trên trang thành lời gọi tới FtpClientCore, FtpServer.
 * Trang web đọc được tệp trên máy, nên chỉ nhận yêu cầu từ chính trang LabFTP mở trên máy này.
 */
public final class WebServer implements AutoCloseable {
    public static final int DEFAULT_PORT = 8088;
    private static final int PORT_TRIES = 10;
    /** Trình duyệt chỉ cho tab bị ẩn gọi mỗi phút một lần, nên phải chờ lâu hơn một phút. */
    private static final long TAB_IDLE_MS = 120_000L;
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Map<String, String> PAGES = Map.of(
            "/", "index.html",
            "/nha.js", "nha.js",
            "/client", "client.html",
            "/client.js", "client.js",
            "/giai.js", "giai.js",
            "/server", "server.html",
            "/server.js", "server.js",
            "/chung.css", "chung.css",
            "/chung.js", "chung.js");
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8");

    /** Một thao tác của trang web. tab là mã riêng của mỗi tab trình duyệt. */
    @FunctionalInterface
    private interface Action {
        Object run(String tab, Map<String, Object> body) throws IOException;
    }

    private final Map<String, Action> actions = new HashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool(task -> {
        Thread t = new Thread(task, "LabFTP-Web");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, ClientSession> sessions = new ConcurrentHashMap<>();
    /** Đã đúng mật khẩu, còn chờ người dùng nhập mã 6 số. */
    private final Map<String, ClientSession> waiting = new ConcurrentHashMap<>();
    private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread t = new Thread(task, "LabFTP-Web-Cleaner");
        t.setDaemon(true);
        return t;
    });
    private final long tabIdleMs;
    private HttpServer http;

    public WebServer(ServerControl control) {
        this(control, TAB_IDLE_MS);
    }

    public WebServer(ServerControl control, long tabIdleMs) {
        this.tabIdleMs = tabIdleMs;
        actions.put("folders", (tab, body) -> LocalFiles.folders(text(body, "dir")));
        addClientActions();
        addServerActions(control);
    }

    private void addServerActions(ServerControl control) {
        actions.put("server/state", (tab, body) -> control.state(MiniJson.asLong(body, "logFrom", 0L)));
        actions.put("server/db", (tab, body) -> control.database());
        actions.put("server/users", (tab, body) -> Map.of("items", control.users()));
        actions.put("server/history", (tab, body) -> Map.of("items", control.history()));
        actions.put("server/start", (tab, body) -> {
            control.start(port(body));
            return Map.of();
        });
        actions.put("server/stop", (tab, body) -> {
            control.stop();
            return Map.of();
        });
        actions.put("server/users/create", (tab, body) -> {
            control.createUser(text(body, "username"), text(body, "password"), text(body, "email"));
            return Map.of();
        });
        actions.put("server/users/email", (tab, body) -> {
            control.setEmail(text(body, "username"), text(body, "email"));
            return Map.of();
        });
        actions.put("server/permissions", (tab, body) -> Map.of("items", control.permissions()));
        actions.put("server/permissions/set", (tab, body) -> {
            control.setPermission(text(body, "grantee"), text(body, "owner"), Boolean.TRUE.equals(body.get("allowed")));
            return Map.of();
        });
        actions.put("server/users/lock", (tab, body) -> {
            control.setLocked(text(body, "username"), Boolean.TRUE.equals(body.get("locked")));
            return Map.of();
        });
    }

    private void addClientActions() {
        actions.put("client/login", (tab, body) -> {
            String host = text(body, "host");
            String username = text(body, "username");
            String password = text(body, "password");
            if (host == null || username == null || password == null || host.isBlank() || username.isBlank() || password.isEmpty()) {
                throw new IOException("Cần nhập địa chỉ máy chủ, tên đăng nhập và mật khẩu");
            }
            ClientSession session = new ClientSession(host.trim(), port(body), username.trim(), password);
            if (session.codeEmail() != null) {
                logout(waiting.put(tab, session));
                return Map.of("codeEmail", session.codeEmail());
            }
            logout(waiting.remove(tab));
            logout(sessions.put(tab, session));
            return Map.of();
        });
        actions.put("client/code", (tab, body) -> {
            ClientSession session = waiting(tab);
            String code = String.valueOf(text(body, "code")).trim();
            if (!code.matches("[0-9]{6}")) {
                throw new IOException("Mã gồm đúng 6 chữ số");
            }
            session.confirmCode(code);
            waiting.remove(tab, session);
            logout(sessions.put(tab, session));
            return Map.of();
        });
        actions.put("client/code/send", (tab, body) -> {
            waiting(tab).sendCode();
            return Map.of();
        });
        actions.put("client/code/cancel", (tab, body) -> {
            logout(waiting.remove(tab));
            return Map.of();
        });
        actions.put("client/logout", (tab, body) -> {
            logout(sessions.remove(tab));
            return Map.of();
        });
        actions.put("client/state", (tab, body) -> {
            ClientSession notYet = waiting.get(tab);
            if (notYet != null) {
                notYet.touch(); // trang còn mở thì còn chờ mã
            }
            if (!sessions.containsKey(tab)) {
                return Map.of("loggedIn", false);
            }
            return session(tab).state(MiniJson.asLong(body, "logFrom", 0L));
        });
        actions.put("client/local", (tab, body) -> session(tab).local(text(body, "go")));
        actions.put("client/remote", (tab, body) -> session(tab).remote(text(body, "cd")));
        actions.put("client/hash", (tab, body) -> session(tab).hash(name(body)));
        actions.put("client/mkdir", (tab, body) -> {
            session(tab).mkdir(name(body));
            return Map.of();
        });
        actions.put("client/delete", (tab, body) -> {
            session(tab).delete(name(body));
            return Map.of();
        });
        actions.put("client/ask", (tab, body) -> {
            session(tab).ask(name(body));
            return Map.of();
        });
        actions.put("client/upload", (tab, body) -> transfer(tab, body, true));
        actions.put("client/download", (tab, body) -> transfer(tab, body, false));
        actions.put("client/pause", (tab, body) -> {
            session(tab).pause();
            return Map.of();
        });
        actions.put("client/resume", (tab, body) -> {
            session(tab).resume();
            return Map.of();
        });
        actions.put("client/cancel", (tab, body) -> {
            session(tab).cancel();
            return Map.of();
        });
    }

    private ClientSession waiting(String tab) throws IOException {
        ClientSession s = waiting.get(tab);
        if (s == null) {
            throw new IOException("Phiên chờ mã đã hết, hãy đăng nhập lại");
        }
        s.touch();
        return s;
    }

    private ClientSession session(String tab) throws IOException {
        ClientSession s = sessions.get(tab);
        if (s == null) {
            throw new IOException("Chưa đăng nhập, hoặc phiên đã hết");
        }
        s.touch();
        return s;
    }

    /** Trang gửi name khi truyền một tệp, gửi names khi chọn nhiều mục hoặc chọn thư mục. */
    private Object transfer(String tab, Map<String, Object> body, boolean upload) throws IOException {
        if (!(body.get("names") instanceof List<?> raw)) {
            return session(tab).start(upload, name(body), text(body, "choice"));
        }
        List<String> names = new ArrayList<>();
        for (Object n : raw) {
            names.add(name(Collections.singletonMap("name", n)));
        }
        return session(tab).startMany(upload, names, text(body, "choice"));
    }

    /** Thoát ở luồng riêng, vì phải chờ máy chủ FTP trả lời. */
    private void logout(ClientSession s) {
        if (s != null) {
            pool.execute(s::logout);
        }
    }

    private void closeIdleTabs() {
        for (Map<String, ClientSession> map : List.of(sessions, waiting)) {
            map.forEach((tab, s) -> {
                if (s.isIdle(tabIdleMs) && map.remove(tab, s)) {
                    logout(s);
                }
            });
        }
    }

    /** Lệnh FTP kết thúc bằng dấu xuống dòng, nên chữ gửi từ trang không được chứa ký tự này. */
    static String text(Map<String, Object> body, String key) {
        String v = MiniJson.asString(body, key);
        if (v != null && (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0)) {
            throw new IllegalArgumentException("Dữ liệu không được chứa ký tự xuống dòng");
        }
        return v;
    }

    private static String name(Map<String, Object> body) throws IOException {
        String v = text(body, "name");
        if (v == null || v.isBlank()) {
            throw new IOException("Chưa có tên tệp hoặc thư mục");
        }
        return v;
    }

    static int port(Map<String, Object> body) throws IOException {
        String raw = String.valueOf(text(body, "port")).trim();
        if (!raw.matches("[0-9]{1,5}") || Integer.parseInt(raw) < 1 || Integer.parseInt(raw) > 65535) {
            throw new IOException("Cổng phải là số từ 1 đến 65535");
        }
        return Integer.parseInt(raw);
    }

    /** Cổng đang bận thì thử các cổng kế tiếp. */
    public void start(int firstPort) throws IOException {
        for (int port = firstPort; http == null; port++) {
            try {
                http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            } catch (BindException busy) {
                if (port >= firstPort + PORT_TRIES) {
                    throw busy;
                }
            }
        }
        http.setExecutor(pool);
        http.createContext("/", this::servePage);
        http.createContext("/api/", this::serveApi);
        http.start();
        long every = Math.max(250L, tabIdleMs / 4);
        cleaner.scheduleWithFixedDelay(this::closeIdleTabs, every, every, TimeUnit.MILLISECONDS);
    }

    public int getPort() {
        return http.getAddress().getPort();
    }

    public String getUrl() {
        return "http://localhost:" + getPort();
    }

    @Override
    public void close() {
        if (http != null) {
            http.stop(0);
        }
        cleaner.shutdownNow();
        sessions.values().forEach(ClientSession::logout);
        waiting.values().forEach(ClientSession::logout);
        pool.shutdownNow();
    }

    private void servePage(HttpExchange ex) throws IOException {
        String name = PAGES.get(ex.getRequestURI().getPath());
        if (!isOwnHost(ex)) {
            send(ex, 403, TYPES.get("html"), "Không được phép".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (name == null) {
            send(ex, 404, TYPES.get("html"), "Không có trang này".getBytes(StandardCharsets.UTF_8));
            return;
        }
        try (InputStream in = WebServer.class.getResourceAsStream("pages/" + name)) {
            if (in == null) {
                throw new IOException("Thiếu tệp giao diện pages/" + name);
            }
            send(ex, 200, TYPES.get(name.substring(name.lastIndexOf('.') + 1)), in.readAllBytes());
        }
    }

    private void serveApi(HttpExchange ex) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Chỉ nhận POST"));
            return;
        }
        // Trang lạ không gửi được header riêng này nếu không xin phép (CORS), và LabFTP không bao giờ cho phép
        String tab = ex.getRequestHeaders().getFirst("X-LabFTP");
        if (!isOwnHost(ex) || tab == null || !tab.matches("[A-Za-z0-9-]{8,64}")) {
            sendJson(ex, 403, Map.of("error", "Yêu cầu không đến từ trang LabFTP"));
            return;
        }
        Action action = actions.get(ex.getRequestURI().getPath().substring("/api/".length()));
        if (action == null) {
            sendJson(ex, 404, Map.of("error", "Không có chức năng này"));
            return;
        }
        try {
            sendJson(ex, 200, action.run(tab, readBody(ex)));
        } catch (IOException | IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage() == null ? e.toString() : e.getMessage()));
        } catch (RuntimeException | StackOverflowError e) {
            System.err.println("Lỗi khi xử lý " + ex.getRequestURI() + ": " + e);
            sendJson(ex, 500, Map.of("error", "Lỗi trong chương trình: " + e));
        }
    }

    /** Chặn tên miền lạ được trỏ về 127.0.0.1 (DNS rebinding). */
    private boolean isOwnHost(HttpExchange ex) {
        return Set.of("localhost:" + getPort(), "127.0.0.1:" + getPort())
                .contains(String.valueOf(ex.getRequestHeaders().getFirst("Host")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readBody(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY_BYTES);
        return MiniJson.parse(new String(raw, StandardCharsets.UTF_8)) instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
    }

    private static void sendJson(HttpExchange ex, int status, Object value) throws IOException {
        send(ex, status, "application/json; charset=utf-8", MiniJson.stringify(value).getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, String type, byte[] data) throws IOException {
        try (ex) {
            ex.getResponseHeaders().set("Content-Type", type);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("X-Frame-Options", "DENY");
            ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'");
            ex.sendResponseHeaders(status, data.length);
            ex.getResponseBody().write(data);
        }
    }
}
