package doanmonhoc;

import com.sun.net.httpserver.HttpServer;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.MiniJson;
import doanmonhoc.db.CachedDataStore;
import doanmonhoc.db.DataStore;
import doanmonhoc.db.FileMetaRecord;
import doanmonhoc.db.InMemoryDataStore;
import doanmonhoc.db.PermissionRecord;
import doanmonhoc.db.SupabaseDataStore;
import doanmonhoc.db.SupabaseHttpClient;
import doanmonhoc.db.TransferLogRecord;
import doanmonhoc.db.UserRecord;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Kiểm thử DataStore (InMemoryDataStore và SupabaseDataStore qua máy chủ HTTP giả lập PostgREST).
 */
public final class DataStoreTest {
    public static void main(String[] args) throws Exception {
        testInMemoryStore();
        testSupabaseRestContract();
        testWorksWithoutInternetThenSyncs();
        testOfflineSurvivesRestart();
        testNeverSyncedCannotGuess();
        testRejectedChangeDoesNotBlockTheRest();
        testPermissionsOnSupabaseAndOffline();
        System.out.println("PASS: DataStoreTest (7/7)");
    }

    /** Supabase giả: down là true thì mọi lệnh báo mất mạng. */
    private static DataStore remote(InMemoryDataStore real, AtomicBoolean down) {
        return (DataStore) Proxy.newProxyInstance(DataStore.class.getClassLoader(), new Class<?>[]{DataStore.class}, (p, method, args) -> {
            if (down.get()) {
                if (method.getName().equals("ping")) {
                    return false;
                }
                throw new IOException("giả lập mất Internet");
            }
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    private static FileMetaRecord meta(String path, String digit, String owner) {
        return new FileMetaRecord(path, 10L, digit.repeat(64), owner);
    }

    private static TransferLogRecord log(String path) {
        return new TransferLogRecord("sv01", "UPLOAD", path, 10L, 10L, 0L, "COMPLETED", true, null);
    }

    private static void testWorksWithoutInternetThenSyncs() throws Exception {
        InMemoryDataStore real = new InMemoryDataStore();
        AtomicBoolean down = new AtomicBoolean();
        real.upsertFileMeta(meta("shared/cu.txt", "1", "sv01"));
        real.upsertFileMeta(meta("shared/xoa.txt", "2", "sv02"));
        Path dir = Files.createTempDirectory("labftp_cache_");
        CachedDataStore store = new CachedDataStore(remote(real, down), dir.resolve("cache.json"));
        store.sync();
        assert store.ping();

        down.set(true);
        assert store.findUser("sv01").isPresent() : "Mất Internet vẫn phải đăng nhập được";
        assert store.findUser("khong_co").isEmpty() && store.listUsers().size() == 3;
        assert !store.ping() : "Phải báo là đang mất kết nối";
        assert "sv01".equals(store.findFileMeta("shared/cu.txt").orElseThrow().uploadedBy());
        store.upsertFileMeta(meta("shared/moi.txt", "3", "sv02"));
        store.upsertFileMeta(meta("shared/cu.txt", "4", "sv01"));
        store.deleteFileMeta("shared/xoa.txt");
        store.insertTransferLog(log("shared/moi.txt"));
        assert store.listFileHashes().size() == 2 && store.findFileMeta("shared/xoa.txt").isEmpty();
        assert store.listTransferLogs(10).size() == 1 && store.listTransferLogs(10).get(0).createdAt() != null;
        for (boolean create : new boolean[]{true, false}) {
            try {
                if (create) {
                    store.createUser(new UserRecord("sv09", "x", "student", "home/sv09", true));
                } else {
                    store.setUserActive("sv01", false);
                }
                throw new AssertionError("Mất Internet thì không được đổi tài khoản");
            } catch (IOException expected) {
                assert expected.getMessage().contains("Internet") : expected.getMessage();
            }
        }
        assert real.listFileMetas().size() == 2 : "Chưa có mạng thì Supabase chưa đổi";

        down.set(false);
        store.sync();
        assert store.ping();
        assert real.findFileMeta("shared/cu.txt").orElseThrow().sha256().startsWith("4");
        assert real.findFileMeta("shared/moi.txt").isPresent() && real.findFileMeta("shared/xoa.txt").isEmpty();
        assert real.listTransferLogs(10).size() == 1 : "Nhật ký phải được gửi bù đúng một lần";
        store.sync();
        assert real.listTransferLogs(10).size() == 1;
        store.setUserEmail("sv02", "sv02@gmail.com");
        store.setUserActive("sv02", false);
        down.set(true);
        assert "sv02@gmail.com".equals(store.findUser("sv02").orElseThrow().email());
        assert "sv02@gmail.com".equals(new CachedDataStore(remote(real, down), dir.resolve("cache.json")).findUser("sv02").orElseThrow().email())
                : "Mất Internet rồi bật lại Server thì vẫn phải đòi mã 6 số";
        assert !store.findUser("sv02").orElseThrow().active() : "Khóa tài khoản xong rồi mất mạng thì vẫn bị khóa";
    }

    /** Tắt Server lúc đang mất Internet, bật lại vẫn chạy và không mất phần chờ gửi. */
    private static void testOfflineSurvivesRestart() throws Exception {
        InMemoryDataStore real = new InMemoryDataStore();
        AtomicBoolean down = new AtomicBoolean();
        Path file = Files.createTempDirectory("labftp_cache_").resolve("cache.json");
        CachedDataStore first = new CachedDataStore(remote(real, down), file);
        first.sync();
        down.set(true);
        first.upsertFileMeta(meta("shared/Báo cáo.txt", "5", "sv01"));
        first.insertTransferLog(log("shared/Báo cáo.txt"));

        CachedDataStore second = new CachedDataStore(remote(real, down), file);
        assert second.findUser("admin").orElseThrow().isAdmin();
        assert second.findFileMeta("shared/Báo cáo.txt").isPresent();
        down.set(false);
        assert second.findFileMeta("shared/Báo cáo.txt").isPresent() : "Còn phần chờ gửi thì chưa được đọc thẳng Supabase";
        second.sync();
        assert real.findFileMeta("shared/Báo cáo.txt").isPresent() && real.listTransferLogs(10).size() == 1;
    }

    /** Chưa từng nối được Supabase thì phải báo lỗi, không được coi như không có tài khoản hay tệp chưa có mã. */
    private static void testNeverSyncedCannotGuess() throws Exception {
        CachedDataStore store = new CachedDataStore(remote(new InMemoryDataStore(), new AtomicBoolean(true)),
                Files.createTempDirectory("labftp_cache_").resolve("cache.json"));
        store.sync();
        try {
            store.findUser("sv01");
            throw new AssertionError("Phải báo lỗi");
        } catch (IOException expected) {
            // Đúng
        }
        try {
            store.findFileMeta("shared/a.txt");
            throw new AssertionError("Phải báo lỗi");
        } catch (IOException expected) {
            // Đúng
        }
    }

    private static void testRejectedChangeDoesNotBlockTheRest() throws Exception {
        InMemoryDataStore real = new InMemoryDataStore();
        AtomicBoolean down = new AtomicBoolean();
        DataStore picky = remote(real, down);
        DataStore remote = (DataStore) Proxy.newProxyInstance(DataStore.class.getClassLoader(), new Class<?>[]{DataStore.class}, (p, method, args) -> {
            if (!down.get() && method.getName().equals("upsertFileMeta") && ((FileMetaRecord) args[0]).relativePath().contains("hong")) {
                throw new SupabaseHttpClient.RejectedException("Supabase HTTP 400");
            }
            try {
                return method.invoke(picky, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        CachedDataStore store = new CachedDataStore(remote, Files.createTempDirectory("labftp_cache_").resolve("cache.json"));
        store.sync();
        try {
            store.upsertFileMeta(meta("shared/hong.txt", "6", "sv01"));
            throw new AssertionError("Supabase từ chối thì phải báo lỗi, không coi là mất mạng");
        } catch (SupabaseHttpClient.RejectedException expected) {
            assert store.ping();
        }
        down.set(true);
        store.upsertFileMeta(meta("shared/hong.txt", "6", "sv01"));
        store.upsertFileMeta(meta("shared/tot.txt", "7", "sv01"));
        down.set(false);
        store.sync();
        assert store.ping() && real.findFileMeta("shared/tot.txt").isPresent();
    }

    private static void testPermissionsOnSupabaseAndOffline() throws Exception {
        // Đúng lệnh gửi lên Supabase
        List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicBoolean noTable = new AtomicBoolean();
        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mock.createContext("/rest/v1/download_permissions", exchange -> {
            sent.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getQuery() + " "
                    + exchange.getRequestHeaders().getFirst("Prefer") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            boolean firstPage = exchange.getRequestURI().getQuery().endsWith("offset=0");
            byte[] resp = (noTable.get() ? "{}" : firstPage ? "[{\"grantee\":\"sv02\",\"owner\":\"sv01\",\"granted\":true}]" : "[]")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(noTable.get() ? 404 : 200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        mock.start();
        try {
            SupabaseDataStore ds = new SupabaseDataStore("http://127.0.0.1:" + mock.getAddress().getPort(), "sb_secret_test");
            assert ds.listPermissions().equals(List.of(new PermissionRecord("sv02", "sv01", true)));
            sent.clear();
            ds.requestPermission("sv02", "sv01");
            ds.setPermission("sv02", "sv01", true);
            ds.setPermission("sv02", "sv01", false);
            assert sent.get(0).contains("ignore-duplicates") && sent.get(0).contains("\"granted\":false") : sent;
            assert sent.get(1).contains("merge-duplicates") && sent.get(1).contains("\"granted\":true") : sent;
            assert sent.get(2).startsWith("DELETE grantee=eq.sv02&owner=eq.sv01") : sent;
            noTable.set(true);
            try {
                ds.listPermissions();
                assert false : "Thiếu bảng phải báo lỗi";
            } catch (SupabaseHttpClient.RejectedException e) {
                assert e.getMessage().contains("schema.sql") : e;
            }
        } finally {
            mock.stop(0);
        }

        // Mất Internet: quyền đã cấp vẫn dùng được, còn cấp mới thì phải đợi có mạng
        InMemoryDataStore real = new InMemoryDataStore();
        AtomicBoolean down = new AtomicBoolean();
        Path cache = Files.createTempDirectory("labftp_quyen_").resolve("cache.json");
        CachedDataStore store = new CachedDataStore(remote(real, down), cache);
        store.sync();
        store.requestPermission("sv02", "sv01");
        assert store.listPermissions().equals(List.of(new PermissionRecord("sv02", "sv01", false)));
        store.setPermission("sv02", "sv01", true);
        down.set(true);
        CachedDataStore restarted = new CachedDataStore(remote(real, down), cache);
        assert restarted.listPermissions().equals(List.of(new PermissionRecord("sv02", "sv01", true)));
        try {
            restarted.setPermission("sv02", "sv01", false);
            assert false : "Mất mạng thì không được báo là đã lưu quyền";
        } catch (IOException expected) {
            assert real.listPermissions().size() == 1;
        }
    }

    private static void testInMemoryStore() throws Exception {
        InMemoryDataStore store = new InMemoryDataStore();
        assert store.ping();
        Optional<UserRecord> sv01 = store.findUser("sv01");
        assert sv01.isPresent() && sv01.get().active() && !sv01.get().isAdmin();

        store.createUser(new UserRecord("sv03", HashUtil.hashPassword("abc123"), "student", "home/sv03", true));
        store.setUserActive("sv03", false);
        assert !store.findUser("sv03").orElseThrow().active();

        store.upsertFileMeta(new FileMetaRecord("shared/a.txt", 10L, "0".repeat(64), "sv01"));
        assert "0".repeat(64).equals(store.listFileHashes().get("shared/a.txt"));

        store.insertTransferLog(new TransferLogRecord("sv01", "UPLOAD", "shared/a.txt", 10L, 10L, 0L, "COMPLETED", true, null));
        assert store.listTransferLogs(10).size() == 1;
    }

    private static void testSupabaseRestContract() throws Exception {
        AtomicReference<String> lastAuth = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();

        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mock.createContext("/rest/v1/users", exchange -> {
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!body.isEmpty()) {
                lastBody.set(body);
            }
            byte[] resp;
            if ("GET".equals(exchange.getRequestMethod())) {
                String json = MiniJson.stringify(List.of(Map.of(
                        "username", "sv01",
                        "password_hash", "pbkdf2_sha256:65536:aa:bb",
                        "role", "student",
                        "home_subdir", "home/sv01",
                        "is_active", true
                )));
                resp = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, resp.length);
            } else {
                resp = new byte[0];
                exchange.sendResponseHeaders(201, -1);
            }
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        mock.createContext("/rest/v1/transfer_logs", exchange -> {
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if ("GET".equals(exchange.getRequestMethod())) {
                String json = MiniJson.stringify(List.of(Map.of(
                        "username", "sv01",
                        "action", "UPLOAD",
                        "file_path", "shared/Báo cáo.pdf",
                        "bytes_transferred", 1024,
                        "total_bytes", 1024,
                        "resumed_from", 512,
                        "status", "COMPLETED",
                        "sha256_ok", true,
                        "created_at", "2026-12-21T16:00:00Z"
                )));
                byte[] resp = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, resp.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp);
                }
            } else {
                exchange.sendResponseHeaders(201, -1);
                exchange.close();
            }
        });
        mock.start();
        try {
            String url = "http://127.0.0.1:" + mock.getAddress().getPort();
            SupabaseDataStore ds = new SupabaseDataStore(url, "test_service_key");
            assert ds.ping();
            assert "Bearer test_service_key".equals(lastAuth.get());

            // Kiểm khóa mới sb_secret_ không gửi header Authorization Bearer
            lastAuth.set("SENTINEL");
            SupabaseDataStore dsNewKey = new SupabaseDataStore(url, "sb_secret_test_123");
            assert dsNewKey.ping();
            assert lastAuth.get() == null : "Khóa sb_secret_ không được gửi Authorization Bearer";

            UserRecord u = ds.findUser("sv01").orElseThrow();
            assert "sv01".equals(u.username()) && u.active();
            assert u.email().isEmpty() : "Project chưa có cột email vẫn phải đọc được tài khoản";
            ds.createUser(u);
            assert !lastBody.get().contains("email") : "Chưa có email thì không gửi cột có thể chưa tồn tại";
            ds.setUserEmail("sv01", "a@gmail.com");
            assert lastBody.get().contains("a@gmail.com") : lastBody.get();

            ds.insertTransferLog(new TransferLogRecord("sv01", "UPLOAD", "shared/Báo cáo.pdf", 1024, 1024, 512, "COMPLETED", true, null));
            assert lastBody.get().contains("Báo cáo.pdf");

            List<TransferLogRecord> logs = ds.listTransferLogs(10);
            assert logs.size() == 1 && "shared/Báo cáo.pdf".equals(logs.get(0).filePath()) && Boolean.TRUE.equals(logs.get(0).sha256Ok());
        } finally {
            mock.stop(0);
        }
    }
}
