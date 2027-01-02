package doanmonhoc;

import doanmonhoc.client.FtpClientCore;
import doanmonhoc.common.AppConfig;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.MiniJson;
import doanmonhoc.db.InMemoryDataStore;
import doanmonhoc.server.ClientSessionInfo;
import doanmonhoc.server.FileStorage;
import doanmonhoc.server.FtpServer;
import doanmonhoc.server.TwoFactor;
import doanmonhoc.web.ServerControl;
import doanmonhoc.web.WebServer;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Kiểm thử bản web: gọi thẳng các địa chỉ /api như trang HTML gọi. Không đụng tới Supabase.
 */
public final class WebServerTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static Path temp;
    private static final long IDLE_MS = 5_000;
    private static WebServer web;
    private static FtpServer ftp;
    private static volatile List<ClientSessionInfo> ftpSessions = List.of();

    public static void main(String[] args) throws Exception {
        temp = Files.createTempDirectory("labftp_web_");
        System.setProperty("labftp.home", temp.resolve("home").toString());
        try (ServerControl control = new ServerControl(new AppConfig("", "", 0, 0, 0, temp.resolve("kho")));
                WebServer server = new WebServer(control, IDLE_MS)) {
            web = server;
            web.start(0);
            startFtp(0);
            testPagesServed();
            testOtherSitesAndMachinesBlocked();
            testFolderChooser();
            testBusyPortMovesOn(control);
            testLogin();
            testBrowseAndManageFiles();
            testTwoTabsAreSeparate();
            testClosedTabIsLoggedOut();
            testUploadThenOtherUserDownloads();
            testPauseResumeAndCancel(true);
            testPauseResumeAndCancel(false);
            testResumeAfterServerDies();
            testUnfinishedPartAsksFirst();
            testStopWhileServerHoldsOldSession();
            testDownloadAsksBeforeOverwriting();
            testUploadAsksBeforeOverwriting();
            testKeepBothFiles();
            testTwoFactorOnWeb();
            testRefreshAfterFailedTransfer();
            testFolderBothWays();
            testManyFilesPauseResumeCancel(true);
            testManyFilesPauseResumeCancel(false);
            testManyFilesPartlyFail();
            testManyFilesAfterServerDies();
            testServerPage();
            System.out.println("PASS: WebServerTest (25/25)");
        } finally {
            if (ftp != null) {
                ftp.stop();
            }
            try (Stream<Path> s = Files.walk(temp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static void testPagesServed() throws Exception {
        HttpResponse<String> home = get("/");
        assert home.statusCode() == 200 && home.body().contains("LabFTP") : home.statusCode();
        assert home.headers().firstValue("Content-Type").orElse("").contains("text/html");
        // Không cho trang khác nhúng LabFTP vào khung ẩn để lừa bấm nút
        assert home.headers().firstValue("X-Frame-Options").orElse("").equals("DENY");
        for (String page : List.of("/", "/client", "/server")) {
            String html = get(page).body();
            // CSP của trang chặn CSS và JS viết liền trong HTML: viết vào là trang mất kiểu dáng, nút không chạy
            assert !html.matches("(?s).*(<style|<script>| style=| on[a-z]+=).*") : page + " có CSS hoặc JS viết liền";
            Matcher link = Pattern.compile("(?:src|href)=\"([^\"#:]+)\"").matcher(html);
            while (link.find()) {
                String to = link.group(1).startsWith("/") ? link.group(1) : "/" + link.group(1);
                assert get(to).statusCode() == 200 : page + " trỏ tới tệp không có: " + to;
            }
        }
        for (String bad : List.of("/khong-co", "/config.properties", "/..%2Fconfig.properties", "/WebServer.class")) {
            assert get(bad).statusCode() == 404 : bad;
        }
    }

    private static void testOtherSitesAndMachinesBlocked() throws Exception {
        String here = "127.0.0.1:" + web.getPort();
        assert raw(here, "X-LabFTP: tab-kiem-thu").contains(" 200 ");
        assert raw("localhost:" + web.getPort(), "X-LabFTP: tab-kiem-thu").contains(" 200 ");
        assert raw(here, "Origin: http://trang-la.com").contains(" 403 ") : "Thiếu header riêng phải bị chặn";
        assert raw("trang-la.com", "X-LabFTP: tab-kiem-thu").contains(" 403 ") : "Tên miền lạ trỏ về máy này phải bị chặn";
        assert get("/api/folders").statusCode() == 405 : "API chỉ nhận POST";

        for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress ip : Collections.list(nif.getInetAddresses())) {
                if (nif.isUp() && ip instanceof Inet4Address && !ip.isLoopbackAddress()) {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(ip, web.getPort()), 800);
                        throw new AssertionError("Máy khác vào được trang web qua " + ip);
                    } catch (IOException blocked) {
                        // Đúng: trang web chỉ mở trên chính máy này
                    }
                }
            }
        }
    }

    private static void testFolderChooser() throws Exception {
        Files.createDirectories(temp.resolve("chon/con 1"));
        Files.writeString(temp.resolve("chon/tep.txt"), "x");
        Map<String, Object> res = ok("tab-a-0001", "folders", Map.of("dir", temp.resolve("chon").toString()));
        assert List.of("con 1").equals(res.get("folders")) : res;
        assert temp.toString().equals(res.get("parent")) : res;
        fail("tab-a-0001", "folders", Map.of("dir", temp.resolve("khong-co").toString()), "Không mở được thư mục");
        fail("tab-a-0001", "folders", Map.of("dir", "a\u0000b"), "");
        HttpResponse<String> deep = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.getPort() + "/api/folders"))
                .header("X-LabFTP", "tab-a-0001").timeout(java.time.Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString("[".repeat(60_000))).build(), HttpResponse.BodyHandlers.ofString());
        assert deep.statusCode() == 500 : "JSON lồng quá sâu phải báo lỗi, không được treo";
    }

    private static void testBusyPortMovesOn(ServerControl control) throws Exception {
        try (WebServer second = new WebServer(control, IDLE_MS)) {
            second.start(web.getPort());
            assert second.getPort() != web.getPort() : "Cổng bận phải chuyển sang cổng kế tiếp";
        }
    }

    private static void testLogin() throws Exception {
        assert Boolean.FALSE.equals(ok("tab-b-0001", "client/state", Map.of()).get("loggedIn"));
        fail("tab-b-0001", "client/remote", Map.of(), "Chưa đăng nhập");
        fail("tab-b-0001", "client/login", login("sv01", "sai-mat-khau"), "530");
        fail("tab-b-0001", "client/login", Map.of("host", "127.0.0.1", "port", "70000", "username", "sv01", "password", "1"), "Cổng");
        fail("tab-b-0001", "client/login", Map.of("host", "", "port", "2121", "username", "", "password", ""), "Cần nhập");
        ok("tab-b-0001", "client/login", login("sv01", "123456"));
        Map<String, Object> state = ok("tab-b-0001", "client/state", Map.of());
        assert Boolean.TRUE.equals(state.get("loggedIn"));
        assert ("sv01 @ 127.0.0.1:" + ftp.getPort()).equals(state.get("title")) : state;
        String log = String.valueOf(state.get("log"));
        assert log.contains("AUTH sv01 ******") && !log.contains("123456") : "Nhật ký không được lộ mật khẩu";
        ok("tab-b-0001", "client/logout", Map.of());
        assert Boolean.FALSE.equals(ok("tab-b-0001", "client/state", Map.of()).get("loggedIn"));
    }

    private static void testBrowseAndManageFiles() throws Exception {
        String tab = "tab-c-0001";
        ok(tab, "client/login", login("sv01", "123456"));
        assert names(ok(tab, "client/remote", Map.of())).equals(List.of("my", "shared"));
        assert "/my".equals(ok(tab, "client/remote", Map.of("cd", "my")).get("dir"));
        ok(tab, "client/mkdir", Map.of("name", "bai nop"));
        Path mine = temp.resolve("ftp/home/sv01");
        Files.writeString(mine.resolve("a.txt"), "abc");
        assert names(ok(tab, "client/remote", Map.of())).equals(List.of("bai nop", "a.txt"));

        Map<String, Object> hash = ok(tab, "client/hash", Map.of("name", "a.txt"));
        assert String.valueOf(hash.get("text")).contains(HashUtil.sha256String("abc")) && "warn".equals(hash.get("level")) : hash;
        assert HashUtil.sha256String("abc").equals(hash.get("actual")) && "".equals(hash.get("stored")) : hash;
        ok(tab, "client/delete", Map.of("name", "a.txt"));
        assert !Files.exists(mine.resolve("a.txt"));
        fail(tab, "client/delete", Map.of("name", "khong-co.txt"), "550");
        fail(tab, "client/mkdir", Map.of("name", "a\nDELE b.txt"), "xuống dòng");
        fail(tab, "client/remote", Map.of("cd", "/home/sv02"), "550");

        Files.createDirectories(temp.resolve("may/con"));
        Files.writeString(temp.resolve("may/b.bin"), "12345");
        Files.writeString(temp.resolve("may/dang_do.bin.part"), "1");
        Map<String, Object> local = ok(tab, "client/local", Map.of("go", temp.resolve("may").toString()));
        assert names(local).equals(List.of("con", "b.bin")) : local;
        assert String.valueOf(local.get("items")).contains("bytes=5") : "Trang cần số byte để xếp theo kích thước: " + local;
        assert temp.resolve("may/con").toString().equals(ok(tab, "client/local", Map.of("go", "con")).get("dir"));
        assert temp.resolve("may").toString().equals(ok(tab, "client/local", Map.of("go", "..")).get("dir"));
        fail(tab, "client/local", Map.of("go", "khong-co"), "Không mở được");
        assert temp.resolve("may").toString().equals(ok(tab, "client/local", Map.of()).get("dir")) : "Mở lỗi thì giữ thư mục cũ";
        ok(tab, "client/logout", Map.of());
    }

    private static void testTwoTabsAreSeparate() throws Exception {
        ok("tab-d-0001", "client/login", login("sv01", "123456"));
        ok("tab-d-0002", "client/login", login("sv02", "123456"));
        ok("tab-d-0001", "client/remote", Map.of("cd", "my"));
        assert "/".equals(ok("tab-d-0002", "client/remote", Map.of()).get("dir"));
        assert String.valueOf(ok("tab-d-0002", "client/state", Map.of()).get("title")).startsWith("sv02");
        ok("tab-d-0001", "client/logout", Map.of());
        assert Boolean.TRUE.equals(ok("tab-d-0002", "client/state", Map.of()).get("loggedIn"));
        ok("tab-d-0002", "client/logout", Map.of());
    }

    /** Server FTP không tự ngắt phiên bỏ không, nên bản web phải tự thoát khi tab đã đóng. */
    private static void testClosedTabIsLoggedOut() throws Exception {
        ok("tab-e-0001", "client/login", login("sv01", "123456"));
        for (int i = 0; i < 6; i++) {
            Thread.sleep(IDLE_MS / 3);
            assert Boolean.TRUE.equals(ok("tab-e-0001", "client/state", Map.of()).get("loggedIn")) : "Tab còn mở thì không được thoát";
        }
        long deadline = System.currentTimeMillis() + 10_000;
        while (!ftpSessions.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assert ftpSessions.isEmpty() : "Đóng tab rồi mà phiên vẫn còn trên server: " + ftpSessions;
    }

    /** Đúng kịch bản demo: sv01 gửi vào /shared, sv02 lấy về, tệp phải giống hệt. */
    private static void testUploadThenOtherUserDownloads() throws Exception {
        Path a = Files.createDirectories(temp.resolve("mayA"));
        Path b = Files.createDirectories(temp.resolve("mayB"));
        makeFile(a.resolve("bai tap 1.zip"), 3);
        open("tab-f-0001", "sv01", a, "shared");
        ok("tab-f-0001", "client/upload", Map.of("name", "bai tap 1.zip"));
        Map<String, Object> t = waitEnd("tab-f-0001");
        assert String.valueOf(t.get("text")).contains("SHA-256 khớp") && "ok".equals(t.get("level")) : t;
        assert Boolean.TRUE.equals(t.get("upload")) && MiniJson.asLong(t, "percent", 0L) == 100L : t;
        assert MiniJson.asLong(t, "done", 0L) == 3L * 1024 * 1024 && t.get("done").equals(t.get("total")) : t;
        Map<String, Object> hash = ok("tab-f-0001", "client/hash", Map.of("name", "bai tap 1.zip"));
        assert "ok".equals(hash.get("level")) && hash.get("actual").equals(hash.get("stored")) : hash;
        Path onServer = temp.resolve("ftp/shared/bai tap 1.zip");
        byte[] good = Files.readAllBytes(onServer);
        Files.writeString(onServer, "bị sửa");
        hash = ok("tab-f-0001", "client/hash", Map.of("name", "bai tap 1.zip"));
        assert "error".equals(hash.get("level")) && hash.get("actual").equals(HashUtil.sha256String("bị sửa"))
                && !hash.get("actual").equals(hash.get("stored")) : hash;
        Files.write(onServer, good);

        open("tab-f-0002", "sv02", b, "shared");
        assert String.valueOf(ok("tab-f-0002", "client/remote", Map.of())).contains("access=LOCKED");
        ok("tab-f-0002", "client/download", Map.of("name", "bai tap 1.zip"));
        assert String.valueOf(waitEnd("tab-f-0002")).contains("550 Permission denied") && Files.notExists(b.resolve("bai tap 1.zip"));
        ok("tab-f-0002", "client/ask", Map.of("name", "bai tap 1.zip"));
        assert String.valueOf(ok("tab-f-0002", "client/remote", Map.of())).contains("access=WAITING");
        ftp.getDataStore().setPermission("sv02", "sv01", true);
        ok("tab-f-0002", "client/download", Map.of("name", "bai tap 1.zip"));
        assert "ok".equals(waitEnd("tab-f-0002").get("level"));
        assert Files.mismatch(a.resolve("bai tap 1.zip"), b.resolve("bai tap 1.zip")) == -1L : "Tệp nhận khác tệp gốc";

        // Tên tệp do máy chủ gửi về không được ghi ra ngoài thư mục đang chọn
        fail("tab-f-0002", "client/download", Map.of("name", "../lot_ra_ngoai.txt"), "không hợp lệ");
        fail("tab-f-0002", "client/upload", Map.of("name", "khong-co.txt"), "Chọn một tệp");
        ok("tab-f-0001", "client/logout", Map.of());
        ok("tab-f-0002", "client/logout", Map.of());
    }

    private static void testPauseResumeAndCancel(boolean upload) throws Exception {
        String tab = upload ? "tab-g-0001" : "tab-g-0002";
        String api = upload ? "client/upload" : "client/download";
        Path pc = Files.createDirectories(temp.resolve(upload ? "mayC" : "mayD"));
        Path remote = temp.resolve("ftp/home/sv01");
        Path source = (upload ? pc : remote).resolve("lon.bin");
        Path target = (upload ? remote : pc).resolve("lon.bin");
        Files.deleteIfExists(target);
        makeFile(source, 90);
        open(tab, "sv01", pc, "my");

        ok(tab, api, Map.of("name", "lon.bin"));
        waitMoving(tab);
        fail(tab, "client/mkdir", Map.of("name", "x"), "Đang truyền tệp");
        Map<String, Object> moving = transfer(tab);
        assert Boolean.TRUE.equals(moving.get("sending")) && MiniJson.asLong(moving, "speed", 0L) > 0L : moving;
        assert MiniJson.asLong(moving, "idleMs", -1L) >= 0L && MiniJson.asLong(moving, "idleMs", -1L) < 3_000L : moving;
        ok(tab, "client/pause", Map.of());
        Map<String, Object> t = waitEnd(tab);
        assert Boolean.TRUE.equals(t.get("canResume")) && String.valueOf(t.get("text")).startsWith("Tạm dừng tại byte") : t;
        assert !Files.exists(target);

        // Đổi sang thư mục khác rồi mới bấm Tiếp tục: vẫn phải truyền đúng chỗ cũ
        ok(tab, "client/remote", Map.of("cd", "/shared"));
        ok(tab, "client/local", Map.of("go", temp.toString()));
        ok(tab, "client/resume", Map.of());
        t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && String.valueOf(t.get("stats")).contains("REST") : t;
        assert Files.mismatch(source, target) == -1L : "Nối lại bị sai nội dung";
        fail(tab, "client/resume", Map.of(), "Không có");
        assert "/shared".equals(ok(tab, "client/remote", Map.of()).get("dir")) : "Trang đang mở /shared thì lệnh sau phải chạy ở /shared";

        // Hủy khi đang chạy, rồi hủy khi đang tạm dừng: không để lại tệp .part
        Files.delete(target);
        ok(tab, "client/remote", Map.of("cd", "/my"));
        ok(tab, "client/local", Map.of("go", pc.toString()));
        for (boolean pauseFirst : new boolean[]{false, true}) {
            ok(tab, api, Map.of("name", "lon.bin"));
            waitMoving(tab);
            if (pauseFirst) {
                ok(tab, "client/pause", Map.of());
                waitEnd(tab);
            }
            Files.writeString(remote.resolve("trung ten.txt"), "của tôi");
            Files.writeString(temp.resolve("ftp/shared/trung ten.txt"), "chung");
            if (pauseFirst) {
                ok(tab, "client/remote", Map.of("cd", "/shared"));
            }
            ok(tab, "client/cancel", Map.of());
            t = waitEnd(tab);
            if (pauseFirst) {
                // Tệp trong /shared không phải của sv01 nên bị từ chối; chạy nhầm ở /my thì đã xóa mất
                fail(tab, "client/delete", Map.of("name", "trung ten.txt"), "550 Permission denied");
                assert Files.exists(remote.resolve("trung ten.txt")) : "Xóa nhầm tệp ở thư mục khác";
            }
            assert Boolean.FALSE.equals(t.get("canResume")) && String.valueOf(t.get("text")).startsWith("Đã hủy") : t;
            assert !Files.exists(target);
            try (Stream<Path> s = Files.walk(target.getParent())) {
                assert s.noneMatch(p -> p.getFileName().toString().contains("lon.bin.")) : "Hủy rồi mà còn tệp tạm";
            }
        }
        ok(tab, "client/logout", Map.of());
    }

    private static void testResumeAfterServerDies() throws Exception {
        String tab = "tab-h-0001";
        Path pc = Files.createDirectories(temp.resolve("mayE"));
        makeFile(pc.resolve("rot mang.bin"), 90);
        open(tab, "sv01", pc, "my");
        ok(tab, "client/upload", Map.of("name", "rot mang.bin"));
        waitMoving(tab);
        int port = ftp.getPort();
        ftp.stop();
        Map<String, Object> t = waitEnd(tab);
        assert "error".equals(t.get("level")) && Boolean.TRUE.equals(t.get("canResume")) : t;
        assert String.valueOf(t.get("text")).contains("mất kết nối") : t;
        assert Boolean.TRUE.equals(ok(tab, "client/state", Map.of()).get("lost")) : "Rớt mạng thì trang phải biết để vẽ dây đứt";
        fail(tab, "client/remote", Map.of(), "Mất kết nối tới máy chủ");
        startFtp(port);
        assert "/my".equals(ok(tab, "client/remote", Map.of()).get("dir")) : "Máy chủ chạy lại thì Làm mới phải tự nối lại";
        assert Boolean.FALSE.equals(ok(tab, "client/state", Map.of()).get("lost")) : "Nối lại được thì dây phải lành";
        ok(tab, "client/resume", Map.of());
        t = waitEnd(tab);
        assert "ok".equals(t.get("level")) : t;
        assert Files.mismatch(pc.resolve("rot mang.bin"), temp.resolve("ftp/home/sv01/rot mang.bin")) == -1L;
        ok(tab, "client/logout", Map.of());
    }

    /** Lần trước bỏ dở rồi thoát hẳn: lần sau phải hỏi, và nghe đúng câu trả lời. */
    private static void testUnfinishedPartAsksFirst() throws Exception {
        String tab = "tab-i-0001";
        Path pc = Files.createDirectories(temp.resolve("mayF"));
        Path source = temp.resolve("ftp/home/sv01/do dang.bin");
        makeFile(source, 2);
        byte[] all = Files.readAllBytes(source);
        for (String choice : List.of("resume", "restart")) {
            Files.write(pc.resolve("do dang.bin.part"), java.util.Arrays.copyOf(all, 500_000));
            open(tab, "sv01", pc, "my");
            Map<String, Object> res = ok(tab, "client/download", Map.of("name", "do dang.bin"));
            assert String.valueOf(res.get("ask")).contains("Truyền tiếp") : res;
            // Lượt "restart" chạy sau nên trên máy đã có tệp của lượt trước
            assert String.valueOf(res.get("ask")).contains("đã có tệp") == choice.equals("restart") : res;
            ok(tab, "client/download", Map.of("name", "do dang.bin", "choice", choice));
            Map<String, Object> t = waitEnd(tab);
            assert "ok".equals(t.get("level")) : t;
            assert String.valueOf(t.get("stats")).contains("REST 500000") == choice.equals("resume") : t;
            assert Files.mismatch(source, pc.resolve("do dang.bin")) == -1L;
            ok(tab, "client/logout", Map.of());
        }
    }

    /** Sau khi rớt mạng, máy chủ còn giữ khóa tệp một lúc. Trong lúc chờ đó, Tạm dừng và Hủy vẫn phải có tác dụng. */
    private static void testStopWhileServerHoldsOldSession() throws Exception {
        String tab = "tab-k-0001";
        Path pc = Files.createDirectories(temp.resolve("mayK"));
        makeFile(pc.resolve("giu khoa.bin"), 90);
        open(tab, "sv01", pc, "my");
        ok(tab, "client/upload", Map.of("name", "giu khoa.bin"));
        waitMoving(tab);
        ok(tab, "client/pause", Map.of());
        waitEnd(tab);

        FtpClientCore old = new FtpClientCore();
        old.connect("127.0.0.1", ftp.getPort());
        old.login("sv01", "123456");
        old.cwd("/my");
        AtomicBoolean stopOld = new AtomicBoolean();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread oldSession = new Thread(() -> {
            try {
                old.upload(pc.resolve("giu khoa.bin"), "giu khoa.bin", true, stopOld, null, (done, total, bps, from) -> {
                    holding.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            } catch (IOException ignored) {
                // Phiên cũ chỉ dùng để giữ khóa
            }
        });
        oldSession.start();
        holding.await();
        for (String button : List.of("client/pause", "client/cancel")) {
            ok(tab, "client/resume", Map.of());
            long deadline = System.currentTimeMillis() + 10_000;
            while (!String.valueOf(transfer(tab).get("text")).contains("giải phóng phiên cũ")) {
                assert System.currentTimeMillis() < deadline : transfer(tab);
                Thread.sleep(20);
            }
            ok(tab, button, Map.of());
            long pressed = System.currentTimeMillis();
            Map<String, Object> t = waitEnd(tab);
            assert System.currentTimeMillis() - pressed < 5_000 : "Bấm rồi mà vẫn phải chờ";
            String text = String.valueOf(t.get("text"));
            // Tạm dừng rơi đúng lúc đang tính lại SHA-256 thì dừng luôn, không cần chờ máy chủ nhả tệp
            assert Boolean.TRUE.equals(t.get("canResume")) && (text.contains("còn giữ tệp")
                    || button.endsWith("pause") && text.startsWith("Tạm dừng tại byte")) : t;
        }
        stopOld.set(true);
        release.countDown();
        oldSession.join();
        old.quit();
        ok(tab, "client/resume", Map.of());
        assert "ok".equals(waitEnd(tab).get("level"));
        assert Files.mismatch(pc.resolve("giu khoa.bin"), temp.resolve("ftp/home/sv01/giu khoa.bin")) == -1L;
        ok(tab, "client/logout", Map.of());
    }

    private static void testDownloadAsksBeforeOverwriting() throws Exception {
        String tab = "tab-l-0001";
        Path pc = Files.createDirectories(temp.resolve("mayL"));
        Path remote = temp.resolve("ftp/home/sv01");
        Files.writeString(remote.resolve("de.txt"), "bản trên máy chủ");
        Files.writeString(pc.resolve("de.txt"), "bản của tôi");
        Files.writeString(remote.resolve("trung"), "x");
        Files.createDirectories(pc.resolve("trung"));
        Files.createFile(remote.resolve("rong.txt"));
        open(tab, "sv01", pc, "my");

        Map<String, Object> res = ok(tab, "client/download", Map.of("name", "de.txt"));
        assert Boolean.TRUE.equals(res.get("overwrite")) && String.valueOf(res.get("ask")).contains("de.txt") : res;
        assert Files.readString(pc.resolve("de.txt")).equals("bản của tôi") : "Chưa đồng ý thì không được ghi đè";
        ok(tab, "client/download", Map.of("name", "de.txt", "choice", "restart"));
        assert "ok".equals(waitEnd(tab).get("level"));
        assert Files.readString(pc.resolve("de.txt")).equals("bản trên máy chủ");
        fail(tab, "client/download", Map.of("name", "trung"), "thư mục trùng tên");

        ok(tab, "client/download", Map.of("name", "rong.txt"));
        Map<String, Object> t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && MiniJson.asLong(t, "percent", 0L) == 100L : "Tệp rỗng xong thì dây phải đầy: " + t;
        ok(tab, "client/logout", Map.of());
    }

    private static void testUploadAsksBeforeOverwriting() throws Exception {
        String tab = "tab-m-0001";
        Path pc = Files.createDirectories(temp.resolve("mayM"));
        Path onServer = temp.resolve("ftp/home/sv01/bai nop.txt");
        Files.writeString(pc.resolve("bai nop.txt"), "bản mới");
        Files.writeString(onServer, "bản cũ");
        open(tab, "sv01", pc, "my");
        Map<String, Object> res = ok(tab, "client/upload", Map.of("name", "bai nop.txt"));
        assert Boolean.TRUE.equals(res.get("overwrite")) && String.valueOf(res.get("ask")).contains("bai nop.txt") : res;
        assert Files.readString(onServer).equals("bản cũ") : "Chưa đồng ý thì không được ghi đè";
        ok(tab, "client/upload", Map.of("name", "bai nop.txt", "choice", "restart"));
        assert "ok".equals(waitEnd(tab).get("level"));
        assert Files.readString(onServer).equals("bản mới");
        ok(tab, "client/logout", Map.of());
    }

    /** Giữ cả hai: tệp mới có tên bai(1).txt, bai(2).txt; tệp cũ không đổi. */
    private static void testKeepBothFiles() throws Exception {
        String tab = "tab-keep-001";
        Path pc = Files.createDirectories(temp.resolve("mayKeep"));
        Path remote = Files.createDirectories(temp.resolve("ftp/home/sv01/keep"));
        Files.writeString(pc.resolve("bai.txt"), "máy");
        Files.writeString(remote.resolve("bai.txt"), "chủ");
        open(tab, "sv01", pc, "my/keep");
        for (int i = 1; i <= 2; i++) {
            ok(tab, "client/upload", Map.of("name", "bai.txt", "choice", "keep"));
            Map<String, Object> t = waitEnd(tab);
            assert "ok".equals(t.get("level")) && ("bai(" + i + ").txt").equals(t.get("saved")) : t;
            assert Files.readString(remote.resolve("bai(" + i + ").txt")).equals("máy");
        }
        assert Files.readString(remote.resolve("bai.txt")).equals("chủ") : "Tệp cũ phải giữ nguyên";

        ok(tab, "client/download", Map.of("name", "bai.txt", "choice", "keep"));
        assert "bai(1).txt".equals(waitEnd(tab).get("saved"));
        assert Files.readString(pc.resolve("bai(1).txt")).equals("chủ") && Files.readString(pc.resolve("bai.txt")).equals("máy");

        // Nhiều mục có cả thư mục; bai(1).txt cũng nằm trong lượt nên bai.txt không được lấy tên đó
        Files.createDirectories(pc.resolve("BaiTap/anh"));
        Files.writeString(pc.resolve("BaiTap/anh/1.txt"), "mới");
        Files.createDirectories(remote.resolve("BaiTap/anh"));
        Files.writeString(remote.resolve("BaiTap/anh/1.txt"), "cũ");
        Files.writeString(pc.resolve("rieng.txt"), "riêng");
        Map<String, Object> many = Map.of("names", List.of("bai.txt", "BaiTap", "rieng.txt"));
        assert Boolean.TRUE.equals(ok(tab, "client/upload", many).get("overwrite"));
        ok(tab, "client/upload", Map.of("names", many.get("names"), "choice", "keep"));
        Map<String, Object> t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && List.of("bai(3).txt", "BaiTap(1)", "rieng.txt").equals(t.get("roots")) : t;
        assert Files.readString(remote.resolve("BaiTap(1)/anh/1.txt")).equals("mới");
        assert Files.readString(remote.resolve("BaiTap/anh/1.txt")).equals("cũ") && Files.exists(remote.resolve("rieng.txt"));

        ok(tab, "client/remote", Map.of());
        ok(tab, "client/download", Map.of("names", List.of("bai.txt", "bai(1).txt", "BaiTap"), "choice", "keep"));
        t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && List.of("bai(2).txt", "bai(1)(1).txt", "BaiTap(1)").equals(t.get("roots")) : t;
        assert Files.readString(pc.resolve("BaiTap(1)/anh/1.txt")).equals("cũ");
        assert Files.readString(pc.resolve("BaiTap/anh/1.txt")).equals("mới") && Files.readString(pc.resolve("bai(1).txt")).equals("chủ");
        ok(tab, "client/logout", Map.of());
    }

    private static void testTwoFactorOnWeb() throws Exception {
        String tab = "tab-otp-0001";
        AtomicReference<String> mail = new AtomicReference<>();
        InMemoryDataStore store = new InMemoryDataStore();
        store.setUserEmail("sv01", "sv01.lab@gmail.com");
        FtpServer server = new FtpServer(0, new FileStorage(temp.resolve("ftp2fa")), store, null);
        server.setTwoFactor(new TwoFactor((to, subject, body) -> mail.set(subject.substring(subject.length() - 6)), System::currentTimeMillis));
        server.start();
        try {
            Map<String, String> who = Map.of("host", "127.0.0.1", "port", String.valueOf(server.getPort()), "username", "sv01", "password", "123456");
            assert "sv***@gmail.com".equals(ok(tab, "client/login", who).get("codeEmail"));
            assert Boolean.FALSE.equals(ok(tab, "client/state", Map.of()).get("loggedIn")) : "Chưa nhập mã thì chưa được coi là đăng nhập";
            fail(tab, "client/remote", Map.of(), "Chưa đăng nhập");
            fail(tab, "client/code", Map.of("code", "12"), "6 chữ số");
            fail(tab, "client/code", Map.of("code", mail.get().equals("000000") ? "000001" : "000000"), "Wrong code");
            String first = mail.get();
            ok(tab, "client/code/send", Map.of());
            fail("tab-otp-0002", "client/code", Map.of("code", mail.get()), "đăng nhập lại");
            if (!first.equals(mail.get())) {
                fail(tab, "client/code", Map.of("code", first), "Wrong code");
            }
            ok(tab, "client/code", Map.of("code", mail.get()));
            Path pc = Files.createDirectories(temp.resolve("mayOtp"));
            Files.writeString(pc.resolve("a.txt"), "a");
            Files.writeString(pc.resolve("b.txt"), "b");
            ok(tab, "client/local", Map.of("go", pc.toString()));
            ok(tab, "client/remote", Map.of("cd", "/my"));
            String used = mail.get();
            ok(tab, "client/upload", Map.of("names", List.of("a.txt", "b.txt"))); // mở phiên song song
            assert "ok".equals(waitEnd(tab).get("level"));
            assert used.equals(mail.get()) : "Truyền song song không được đòi mã mới";
            String log = MiniJson.stringify(ok(tab, "client/state", Map.of()));
            assert !log.contains(used) && log.contains("OTP ******") : "Mã không được hiện trong nhật ký";
            assert !log.matches("(?s).*230 Login OK student [0-9a-f]{20}.*") : "Thẻ phiên không được hiện trong nhật ký";
            ok(tab, "client/logout", Map.of());
        } finally {
            server.stop();
        }
    }

    /** Lần truyền bị lỗi (tường lửa chặn cổng dữ liệu, ổ đĩa đầy...) thì Làm mới và các nút khác vẫn phải dùng được. */
    private static void testRefreshAfterFailedTransfer() throws Exception {
        String tab = "tab-n-0001";
        Path pc = Files.createDirectories(temp.resolve("mayN"));
        Files.writeString(temp.resolve("ftp/home/sv01/loi.txt"), "abc");
        open(tab, "sv01", pc, "my");
        Files.delete(pc);
        ok(tab, "client/download", Map.of("name", "loi.txt"));
        assert "error".equals(waitEnd(tab).get("level"));
        for (int i = 0; i < 2; i++) {
            assert "/my".equals(ok(tab, "client/remote", Map.of()).get("dir"));
        }
        ok(tab, "client/logout", Map.of());
    }

    private static void sameTree(Path a, Path b) throws IOException {
        List<String> inA = tree(a);
        assert inA.equals(tree(b)) : inA + " khác " + tree(b);
        for (String name : inA) {
            assert Files.isDirectory(a.resolve(name)) || Files.mismatch(a.resolve(name), b.resolve(name)) == -1L : name;
        }
    }

    private static List<String> tree(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            return s.map(p -> root.relativize(p).toString()).sorted().toList();
        }
    }

    /** Cả cây thư mục, kèm thư mục trống, tệp rỗng, tên tiếng Việt, đi lên rồi đi xuống phải y nguyên. */
    private static void testFolderBothWays() throws Exception {
        String tab = "tab-o-0001";
        Path pc = Files.createDirectories(temp.resolve("mayO"));
        Path src = pc.resolve("Bài nộp");
        Files.createDirectories(src.resolve("ảnh/nhỏ"));
        Files.createDirectories(src.resolve("trống"));
        Files.createFile(src.resolve("rỗng.txt"));
        for (int i = 0; i < 12; i++) {
            Files.writeString(src.resolve(i % 2 == 0 ? "ảnh/" + i + ".txt" : "ảnh/nhỏ/" + i + ".txt"), "tệp " + i);
        }
        Files.writeString(pc.resolve("le.txt"), "tệp lẻ");
        open(tab, "sv01", pc, "my");
        ok(tab, "client/upload", Map.of("names", List.of("Bài nộp", "le.txt")));
        Map<String, Object> t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && String.valueOf(t.get("text")).contains("14 tệp") : t;
        assert MiniJson.asLong(t, "percent", 0L) == 100L : t;
        Path onServer = temp.resolve("ftp/home/sv01");
        sameTree(src, onServer.resolve("Bài nộp"));
        assert Files.readString(onServer.resolve("le.txt")).equals("tệp lẻ");
        assert "/my".equals(ok(tab, "client/remote", Map.of()).get("dir"));

        // Đã có trên máy chủ rồi thì phải hỏi, chưa đồng ý thì không chạy
        Map<String, Object> ask = ok(tab, "client/upload", Map.of("names", List.of("Bài nộp")));
        assert Boolean.TRUE.equals(ask.get("overwrite")) && String.valueOf(ask.get("ask")).contains("Bài nộp") : ask;

        Path back = Files.createDirectories(temp.resolve("mayO2"));
        ok(tab, "client/local", Map.of("go", back.toString()));
        ok(tab, "client/download", Map.of("names", List.of("Bài nộp", "le.txt")));
        assert "ok".equals(waitEnd(tab).get("level")) : transfer(tab);
        sameTree(src, back.resolve("Bài nộp"));
        ok(tab, "client/mkdir", Map.of("name", "sau khi tải thư mục"));
        assert Files.isDirectory(onServer.resolve("sau khi tải thư mục")) : "Tải xong phải còn đứng ở /my";

        Files.createDirectories(pc.resolve("chỉ trống"));
        ok(tab, "client/local", Map.of("go", pc.toString()));
        ok(tab, "client/upload", Map.of("names", List.of("chỉ trống")));
        assert "ok".equals(waitEnd(tab).get("level")) && Files.isDirectory(onServer.resolve("chỉ trống")) : transfer(tab);

        fail(tab, "client/download", Map.of("names", List.of("../ra ngoài")), "không hợp lệ");
        fail(tab, "client/upload", Map.of("names", List.of("..")), "không hợp lệ");
        fail(tab, "client/upload", Map.of("names", List.of()), "Chưa chọn");
        fail(tab, "client/upload", Map.of("names", List.of("a\nDELE le.txt")), "xuống dòng");
        ok(tab, "client/logout", Map.of());
    }

    private static void testManyFilesPauseResumeCancel(boolean upload) throws Exception {
        String tab = upload ? "tab-p-0001" : "tab-p-0002";
        String api = upload ? "client/upload" : "client/download";
        String folder = upload ? "gửi nhiều" : "nhận nhiều";
        Path pc = Files.createDirectories(temp.resolve(upload ? "mayP" : "mayP2"));
        Path remote = temp.resolve("ftp/home/sv01");
        Path source = Files.createDirectories((upload ? pc : remote).resolve(folder));
        Path target = (upload ? remote : pc).resolve(folder);
        for (int i = 0; i < 5; i++) {
            makeFile(source.resolve("t" + i + ".bin"), 40 + i);
        }
        open(tab, "sv01", pc, "my");
        ok(tab, api, Map.of("names", List.of(folder)));
        int parallel = 0;
        int sessionsSeen = 0;
        long deadline = System.currentTimeMillis() + 20_000;
        while (parallel < 3 && System.currentTimeMillis() < deadline) {
            Map<String, Object> t = transfer(tab);
            assert Boolean.TRUE.equals(t.get("running")) : t;
            parallel = Math.max(parallel, (int) ((List<?>) t.get("files")).stream()
                    .filter(f -> MiniJson.asLong(asMap(f), "percent", 0L) > 0L).count());
            sessionsSeen = Math.max(sessionsSeen, (int) ftpSessions.stream().filter(s -> s.status().startsWith("Đang tải")).count());
        }
        assert parallel == 3 && sessionsSeen == 3 : "Phải có 3 tệp chạy cùng lúc, thấy " + parallel + ", phiên trên Server " + sessionsSeen;
        fail(tab, "client/mkdir", Map.of("name", "x"), "Đang truyền tệp");
        ok(tab, "client/pause", Map.of());
        Map<String, Object> t = waitEnd(tab);
        assert Boolean.TRUE.equals(t.get("canResume")) && "warn".equals(t.get("level")) && String.valueOf(t.get("text")).startsWith("Tạm dừng") : t;
        assert tree(target).stream().anyMatch(n -> n.endsWith(".part")) : "Tạm dừng phải giữ phần đã truyền";

        ok(tab, "client/remote", Map.of("cd", "/shared"));
        ok(tab, "client/resume", Map.of());
        t = waitEnd(tab);
        assert "ok".equals(t.get("level")) && MiniJson.asLong(t, "filesDone", 0L) == 5L : t;
        sameTree(source, target);
        assert String.valueOf(ok(tab, "client/state", Map.of()).get("log")).contains("] REST ") : "Tiếp tục phải nối từ chỗ dở";
        assert "/shared".equals(ok(tab, "client/remote", Map.of()).get("dir"));

        ok(tab, "client/remote", Map.of("cd", "/my"));
        for (boolean pauseFirst : new boolean[]{false, true}) {
            ok(tab, api, Map.of("names", List.of(folder), "choice", "restart"));
            waitMoving(tab);
            if (pauseFirst) {
                ok(tab, "client/pause", Map.of());
                waitEnd(tab);
            }
            ok(tab, "client/cancel", Map.of());
            t = waitEnd(tab);
            assert Boolean.FALSE.equals(t.get("canResume")) && String.valueOf(t.get("text")).startsWith("Đã hủy") : t;
            assert tree(target).stream().noneMatch(n -> n.endsWith(".part")) : "Hủy rồi mà còn tệp tạm: " + tree(target);
            sameTree(source, target); // bản cũ còn nguyên
        }
        long until = System.currentTimeMillis() + 5_000;
        while (ftpSessions.size() > 1 && System.currentTimeMillis() < until) {
            Thread.sleep(20);
        }
        assert ftpSessions.size() == 1 : "Truyền xong phải đóng các kết nối phụ: " + ftpSessions;
        ok(tab, "client/logout", Map.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    /** Một tệp bị từ chối thì các tệp khác vẫn xong; sửa nguyên nhân rồi bấm Tiếp tục thì chỉ gửi lại tệp lỗi. */
    private static void testManyFilesPartlyFail() throws Exception {
        String tab = "tab-q-0001";
        Path pc = Files.createDirectories(temp.resolve("mayQ"));
        Path shared = temp.resolve("ftp/shared");
        for (String n : List.of("q1.txt", "q2.txt", "q3.txt")) {
            Files.writeString(pc.resolve(n), "của sv01 " + n);
        }
        Files.writeString(shared.resolve("q2.txt"), "của người khác");
        open(tab, "sv01", pc, "shared");
        ok(tab, "client/upload", Map.of("names", List.of("q1.txt", "q2.txt", "q3.txt"), "choice", "restart"));
        Map<String, Object> t = waitEnd(tab);
        assert "error".equals(t.get("level")) && String.valueOf(t.get("text")).startsWith("Xong 2/3 tệp, 1 tệp lỗi") : t;
        assert String.valueOf(t.get("files")).contains("q2.txt") && String.valueOf(t.get("files")).contains("Permission denied") : t;
        assert Files.readString(shared.resolve("q2.txt")).equals("của người khác");
        assert Files.readString(shared.resolve("q3.txt")).contains("sv01");
        Files.delete(shared.resolve("q2.txt"));
        ok(tab, "client/resume", Map.of());
        assert "ok".equals(waitEnd(tab).get("level")) : transfer(tab);
        assert Files.readString(shared.resolve("q2.txt")).contains("sv01");
        ok(tab, "client/logout", Map.of());
    }

    private static void testManyFilesAfterServerDies() throws Exception {
        String tab = "tab-r-0001";
        Path pc = Files.createDirectories(temp.resolve("mayR"));
        Path src = Files.createDirectories(pc.resolve("rớt mạng"));
        for (int i = 0; i < 5; i++) {
            makeFile(src.resolve("r" + i + ".bin"), 40 + i);
        }
        open(tab, "sv01", pc, "my");
        ok(tab, "client/upload", Map.of("names", List.of("rớt mạng")));
        waitMoving(tab);
        int port = ftp.getPort();
        ftp.stop();
        Map<String, Object> t = waitEnd(tab);
        assert "error".equals(t.get("level")) && Boolean.TRUE.equals(t.get("canResume")) && String.valueOf(t.get("text")).contains("mất kết nối") : t;
        assert Boolean.TRUE.equals(ok(tab, "client/state", Map.of()).get("lost"));
        startFtp(port);
        ok(tab, "client/resume", Map.of());
        t = waitEnd(tab);
        assert "ok".equals(t.get("level")) : t;
        sameTree(src, temp.resolve("ftp/home/sv01/rớt mạng"));
        // Đăng xuất giữa chừng thì mọi kết nối phụ cũng phải ngắt
        ok(tab, "client/upload", Map.of("names", List.of("rớt mạng"), "choice", "restart"));
        waitMoving(tab);
        ok(tab, "client/logout", Map.of());
        // Ngắt đúng lúc chưa mở kênh dữ liệu thì Server chờ kênh đó hết PASV_TIMEOUT_MS mới đóng phiên
        long until = System.currentTimeMillis() + doanmonhoc.common.Protocol.PASV_TIMEOUT_MS + 5_000;
        while (!ftpSessions.isEmpty() && System.currentTimeMillis() < until) {
            Thread.sleep(20);
        }
        assert ftpSessions.isEmpty() : "Đăng xuất rồi mà còn phiên: " + ftpSessions;
    }

    /** Trang Server: khởi động, tạo tài khoản, khóa tài khoản đang đăng nhập, lịch sử, dừng rồi chạy lại. */
    private static void testServerPage() throws Exception {
        String admin = "tab-s-0001";
        String tab = "tab-j-0001";
        String port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = String.valueOf(free.getLocalPort());
        }
        assert Boolean.FALSE.equals(ok(admin, "server/state", Map.of()).get("running"));
        assert String.valueOf(ok(admin, "server/db", Map.of()).get("text")).contains("Cục bộ");
        fail(admin, "server/start", Map.of("port", "0"), "Cổng");
        fail(admin, "server/start", Map.of("port", String.valueOf(ftp.getPort())), "đang được chương trình khác dùng");
        ok(admin, "server/start", Map.of("port", port));
        Map<String, Object> state = ok(admin, "server/state", Map.of());
        assert Boolean.TRUE.equals(state.get("running")) && String.valueOf(state.get("status")).contains(":" + port) : state;
        assert String.valueOf(state.get("ips")).matches("\\[\\d+\\.\\d+\\.\\d+\\.\\d+.*\\]") : "Trang cần địa chỉ máy này: " + state;
        assert !post(admin, "server/state", Map.of()).body().contains("rootDir") : "Trang không được nhận đường dẫn kho tệp";
        fail(admin, "server/start", Map.of("port", port), "đang chạy");

        fail(admin, "server/users/create", Map.of("username", "Sinh Viên", "password", "1234"), "chữ thường");
        fail(admin, "server/users/create", Map.of("username", "web1", "password", "123"), "tối thiểu 4");
        ok(admin, "server/users/create", Map.of("username", "web1", "password", "1234"));
        fail(admin, "server/users/create", Map.of("username", "web1", "password", "1234"), "");
        fail(admin, "server/users/create", Map.of("username", "web2", "password", "1234", "email", "sai"), "Email không hợp lệ");
        fail(admin, "server/users/email", Map.of("username", "web1", "email", "a@b.com> x"), "Email không hợp lệ");
        ok(admin, "server/users/email", Map.of("username", "web1", "email", " web1@gmail.com "));
        assert MiniJson.stringify(ok(admin, "server/users", Map.of())).contains("web1@gmail.com");
        ok(admin, "server/users/email", Map.of("username", "web1", "email", ""));
        assert !MiniJson.stringify(ok(admin, "server/users", Map.of())).contains("web1@gmail.com");
        HttpResponse<String> users = post(admin, "server/users", Map.of());
        assert users.body().contains("\"web1\"") && !users.body().toLowerCase().contains("hash") && !users.body().contains("$") : users.body();

        fail(admin, "server/permissions/set", Map.of("grantee", "web1", "owner", "web1", "allowed", true), "chính mình");
        fail(admin, "server/permissions/set", Map.of("grantee", "web1", "owner", "admin", "allowed", true), "Quản trị viên");
        fail(admin, "server/permissions/set", Map.of("grantee", "web1", "owner", "khong-co", "allowed", true), "Không có tài khoản");
        ok(admin, "server/permissions/set", Map.of("grantee", "web1", "owner", "sv01", "allowed", true));
        assert post(admin, "server/permissions", Map.of()).body().contains("\"granted\":true");
        ok(admin, "server/permissions/set", Map.of("grantee", "web1", "owner", "sv01", "allowed", false));
        assert !post(admin, "server/permissions", Map.of()).body().contains("web1");

        Map<String, String> login = Map.of("host", "127.0.0.1", "port", port, "username", "web1", "password", "1234");
        ok(tab, "client/login", login);
        Path pc = Files.createDirectories(temp.resolve("mayG"));
        makeFile(pc.resolve("a.bin"), 1);
        ok(tab, "client/local", Map.of("go", pc.toString()));
        ok(tab, "client/remote", Map.of("cd", "my"));
        ok(tab, "client/upload", Map.of("name", "a.bin"));
        assert "ok".equals(waitEnd(tab).get("level"));
        assert Files.exists(temp.resolve("kho/home/web1/a.bin")) : "Tệp phải nằm trong server.rootDir của cấu hình";
        String history = post(admin, "server/history", Map.of()).body();
        assert history.contains("a.bin") && history.contains("Khớp") : history;

        assert String.valueOf(ok(admin, "server/state", Map.of()).get("sessions")).contains("web1");
        fail(admin, "server/users/lock", Map.of("username", "admin", "locked", true), "quản trị");
        ok(admin, "server/users/lock", Map.of("username", "web1", "locked", true));
        long deadline = System.currentTimeMillis() + 5_000;
        while (String.valueOf(ok(admin, "server/state", Map.of()).get("sessions")).contains("web1")) {
            assert System.currentTimeMillis() < deadline : "Khóa rồi mà phiên vẫn còn";
            Thread.sleep(50);
        }
        fail(tab, "client/mkdir", Map.of("name", "x"), "530");
        fail("tab-j-0002", "client/login", login, "530");
        while (!String.valueOf(ok(admin, "server/state", Map.of()).get("sessions")).equals("[]")) {
            assert System.currentTimeMillis() < deadline : "Bị từ chối đăng nhập thì phải đóng luôn kết nối";
            Thread.sleep(50);
        }
        ok(admin, "server/users/lock", Map.of("username", "web1", "locked", false));
        ok("tab-j-0002", "client/login", login);

        ok(admin, "server/stop", Map.of());
        assert Boolean.FALSE.equals(ok(admin, "server/state", Map.of()).get("running"));
        fail("tab-j-0002", "client/login", login, "Không kết nối được máy chủ");
        ok(admin, "server/start", Map.of("port", port));
        ok("tab-j-0002", "client/login", login);
        ok(admin, "server/stop", Map.of());
    }

    // ----- Hàm dùng chung -----

    private static void makeFile(Path file, int megabytes) throws IOException {
        byte[] block = new byte[1024 * 1024];
        new Random(megabytes).nextBytes(block);
        try (var out = Files.newOutputStream(file)) {
            for (int i = 0; i < megabytes; i++) {
                block[0] = (byte) i;
                out.write(block);
            }
        }
    }

    private static void open(String tab, String user, Path dir, String remoteDir) throws Exception {
        ok(tab, "client/login", login(user, "123456"));
        ok(tab, "client/local", Map.of("go", dir.toString()));
        ok(tab, "client/remote", Map.of("cd", "/" + remoteDir));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> transfer(String tab) throws Exception {
        return (Map<String, Object>) ok(tab, "client/state", Map.of()).get("transfer");
    }

    private static void waitMoving(String tab) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> t = transfer(tab);
            assert Boolean.TRUE.equals(t.get("running")) : "Tệp truyền xong quá nhanh, cần tệp lớn hơn: " + t;
            if (MiniJson.asLong(t, "percent", 0L) > 0L) {
                return;
            }
        }
        throw new AssertionError("Không thấy tiến độ chạy");
    }

    private static Map<String, Object> waitEnd(String tab) throws Exception {
        long deadline = System.currentTimeMillis() + 45_000;
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> t = transfer(tab);
            if (Boolean.FALSE.equals(t.get("running"))) {
                return t;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Truyền mãi không xong: " + transfer(tab));
    }

    private static void startFtp(int port) throws IOException {
        ftp = new FtpServer(port, new FileStorage(temp.resolve("ftp")), new InMemoryDataStore(), new ClientSessionInfo.ServerListener() {
            @Override
            public void onLog(String message) {
            }

            @Override
            public void onSessionsChanged(List<ClientSessionInfo> sessions) {
                ftpSessions = sessions;
            }
        });
        ftp.start();
    }

    private static Map<String, String> login(String user, String pass) {
        return Map.of("host", "127.0.0.1", "port", String.valueOf(ftp.getPort()), "username", user, "password", pass);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> names(Map<String, Object> listing) {
        return ((List<Map<String, Object>>) listing.get("items")).stream().map(i -> i.get("name")).toList();
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.getPort() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** Gửi thẳng qua Socket, vì HttpClient không cho đổi header Host. */
    private static String raw(String host, String header) throws IOException {
        try (Socket s = new Socket("127.0.0.1", web.getPort())) {
            s.setSoTimeout(10_000);
            s.getOutputStream().write(("POST /api/folders HTTP/1.1\r\nHost: " + host + "\r\n" + header
                    + "\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}").getBytes(StandardCharsets.UTF_8));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().findFirst().orElse("");
        }
    }

    private static HttpResponse<String> post(String tab, String api, Map<String, ?> body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + web.getPort() + "/api/" + api))
                .header("X-LabFTP", tab)
                .POST(HttpRequest.BodyPublishers.ofString(MiniJson.stringify(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ok(String tab, String api, Map<String, ?> body) throws Exception {
        HttpResponse<String> res = post(tab, api, body);
        assert res.statusCode() == 200 : api + " -> " + res.statusCode() + " " + res.body();
        return (Map<String, Object>) MiniJson.parse(res.body());
    }

    private static void fail(String tab, String api, Map<String, ?> body, String expected) throws Exception {
        HttpResponse<String> res = post(tab, api, body);
        assert res.statusCode() == 400 && res.body().contains(expected) : api + " -> " + res.statusCode() + " " + res.body();
    }
}
