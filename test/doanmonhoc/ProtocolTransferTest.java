package doanmonhoc;

import doanmonhoc.client.FtpClientCore;
import doanmonhoc.client.TransferProgress;
import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.SmtpMailer;
import doanmonhoc.common.Tls;
import doanmonhoc.db.DataStore;
import doanmonhoc.db.InMemoryDataStore;
import doanmonhoc.db.UserRecord;
import doanmonhoc.server.FileStorage;
import doanmonhoc.server.FtpServer;
import doanmonhoc.server.LoginGuard;
import doanmonhoc.server.TwoFactor;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Kiểm thử tích hợp toàn bộ giao thức Mini-FTP trên Socket localhost thật.
 */
public final class ProtocolTransferTest {
    public static void main(String[] args) throws Exception {
        Path serverRoot = Files.createTempDirectory("labftp_srv_");
        Path clientDir = Files.createTempDirectory("labftp_cli_");
        Path home = Files.createTempDirectory("labftp_home_");
        System.setProperty("labftp.home", home.toString()); // không đụng tới chứng chỉ thật của máy
        InMemoryDataStore store = new InMemoryDataStore();
        FileStorage storage = new FileStorage(serverRoot);
        FtpServer server = new FtpServer(0, 2122, 2140, storage, store, null);
        server.start();
        int port = server.getPort();
        try {
            testPasvPortRange(port);
            testAuthAndLockedAccount(port, store);
            testDirectoryAndSharedPermissions(port);
            testLarge20MbAndVietnameseFilename(port, clientDir);
            testPauseResumeAndPartAndRestBounds(port, clientDir);
            testHashMismatchDetection(port, clientDir, serverRoot);
            testCancelUploadNotPaused(port, clientDir);
            testSharedOverwriteOnlyByOwner(port, clientDir, serverRoot);
            testHashCommandDetectsChangedFile(port, clientDir, serverRoot, store);
            testDownloadNeedsPermission(port, clientDir, serverRoot, store);
            testNoPermissionTable(clientDir);
            testReconnectAndResume(port, clientDir);
            testConcurrentClientsAndFileBusy(port, clientDir);
            testUsernameRule(port, store);
            testInvalidNames(port, clientDir, serverRoot);
            testPartFilePerUser(port, clientDir);
            testUploadLargerThanDeclared(port, serverRoot);
            testDownloadBusyFile(port, clientDir);
            testDownloadLogOfChangedFile(port, clientDir, serverRoot, store);
            testStopDisconnectsClients();
            testLockAndDisconnectDuringUpload(server, clientDir);
            testDataPortRejectsOtherIp();
            testMetadataFailureKeepsFileConsistent(clientDir);
            testCancelAfterFullySent(port, clientDir);
            testPasvPortsExhausted(clientDir);
            testDatabaseDownMessages(clientDir);
            testCommandsWorkAfterFailedTransfer(port, clientDir);
            testPasswordEndingWithSpace(port, store);
            testDeleteKeepsFileAndHashTogether(clientDir);
            testBlockedDataPortSaysSo(clientDir);
            testLockedAccountCanReconnectAfterUnlock(port, store);
            testResumeDownloadAfterRemoteFileChanged(port, clientDir);
            testServerRequiresTls(port);
            testNothingReadableOnTheWire(port, clientDir);
            testChangedCertificateIsRefused(port, home);
            testOldServerWithoutTlsIsRefused();
            testLoginGuard();
            testTooManyWrongPasswords();
            testFreeName();
            testTwoFactorLogin();
            testSmtpMailer();
            System.out.println("PASS: ProtocolTransferTest (41/41)");
        } finally {
            server.stop();
            deleteRecursive(serverRoot);
            deleteRecursive(clientDir);
            deleteRecursive(home);
        }
    }

    private static void testFreeName() {
        Set<String> there = Set.of("bai.txt", "bai(1).txt", "BaiTap.v2", ".env", "ghichu");
        assert "bai(2).txt".equals(FileItem.freeName("bai.txt", false, there::contains));
        assert "moi.txt".equals(FileItem.freeName("moi.txt", false, there::contains)) : "Chưa trùng thì giữ nguyên tên";
        assert "BaiTap.v2(1)".equals(FileItem.freeName("BaiTap.v2", true, there::contains)) : "Thư mục không có phần đuôi";
        assert ".env(1)".equals(FileItem.freeName(".env", false, there::contains));
        assert "ghichu(1)".equals(FileItem.freeName("ghichu", false, there::contains));
    }

    private static void refused(FtpClientCore c, String code, String expected) {
        try {
            c.confirmCode(code);
        } catch (IOException e) {
            assert e.getMessage().contains(expected) : e.getMessage();
            return;
        }
        throw new AssertionError("Mã " + code + " phải bị từ chối");
    }

    /** Đúng mật khẩu, nhận được yêu cầu nhập mã, nhưng chưa xin gửi mã. */
    private static FtpClientCore passwordOnly(int port, String user) throws IOException {
        FtpClientCore c = new FtpClientCore();
        c.connect("127.0.0.1", port);
        try {
            c.login(user, "123456");
        } catch (FtpClientCore.CodeRequiredException e) {
            assert "sv***@gmail.com".equals(e.email) : "Email phải được che bớt: " + e.email;
            return c;
        }
        throw new AssertionError("Tài khoản có email phải đòi mã");
    }

    private static void testTwoFactorLogin() throws Exception {
        Path root = Files.createTempDirectory("labftp_2fa_");
        List<String> mails = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicBoolean mailDown = new AtomicBoolean();
        AtomicLong now = new AtomicLong(1_000_000L);
        InMemoryDataStore store = new InMemoryDataStore();
        store.setUserEmail("sv01", "sv01.lab@gmail.com");
        FtpServer server = new FtpServer(0, new FileStorage(root), store, null);
        server.setTwoFactor(new TwoFactor((to, subject, body) -> {
            if (mailDown.get()) {
                throw new IOException("mất mạng");
            }
            assert "sv01.lab@gmail.com".equals(to) : to;
            mails.add(subject.substring(subject.length() - 6));
        }, now::get));
        server.start();
        int port = server.getPort();
        try {
            FtpClientCore noEmail = new FtpClientCore();
            noEmail.connect("127.0.0.1", port);
            noEmail.login("sv02", "123456"); // chưa có email thì chỉ cần mật khẩu
            noEmail.quit();
            FtpClientCore wrongPass = new FtpClientCore();
            wrongPass.connect("127.0.0.1", port);
            try {
                wrongPass.login("sv01", "sai");
                throw new AssertionError("Sai mật khẩu phải bị từ chối");
            } catch (IOException e) {
                assert e.getMessage().startsWith("530") && !(e instanceof FtpClientCore.CodeRequiredException) : e;
            }
            try {
                wrongPass.sendCode();
                throw new AssertionError("Sai mật khẩu thì không được xin mã");
            } catch (IOException e) {
                assert e.getMessage().startsWith("530") && mails.isEmpty() : e;
            }
            wrongPass.close();

            FtpClientCore c = passwordOnly(port, "sv01");
            refused(c, "123456", "530"); // chưa gửi mã nào
            c.sendCode();
            try {
                c.list();
                throw new AssertionError("Chưa nhập mã thì không được xem tệp");
            } catch (IOException e) {
                assert e.getMessage().startsWith("530") : e;
            }
            String good = mails.get(0);
            String bad = good.equals("000000") ? "000001" : "000000";
            FtpClientCore thief = passwordOnly(port, "sv01");
            refused(thief, good, "530"); // mã thuộc về đúng kết nối đã xin
            thief.close();
            refused(c, bad, "Wrong code");
            c.confirmCode(good);
            c.cwd("my");

            // Nối lại và mở phiên song song: không gửi thêm thư, không hỏi mã
            c.close();
            c.ensureConnected();
            assert "/my".equals(c.pwd()) : c.pwd();
            FtpClientCore sibling = c.openSibling("/my", null);
            sibling.list();
            sibling.quit();
            assert mails.size() == 1 : "Nối lại không được gửi mã mới";

            FtpClientCore tired = passwordOnly(port, "sv01");
            tired.sendCode();
            for (int i = 0; i < 5; i++) {
                refused(tired, mails.get(1).equals(bad) ? "000002" : bad, i < 4 ? "Wrong code" : "Code expired");
            }
            refused(tired, mails.get(1), "Code expired"); // sai 5 lần thì mã đúng cũng hết dùng được
            tired.sendCode();
            now.addAndGet(TwoFactor.CODE_MS);
            refused(tired, mails.get(2), "Code expired");

            // Khóa tài khoản lúc đang chờ mã
            tired.sendCode();
            store.setUserActive("sv01", false);
            server.disconnectUser("sv01");
            try {
                tired.confirmCode(mails.get(3));
                throw new AssertionError("Tài khoản vừa bị khóa mà vẫn vào được");
            } catch (IOException expected) {
                // Server đã ngắt phiên đang chờ mã
            }
            store.setUserActive("sv01", true);

            now.addAndGet(TwoFactor.CODE_MS);
            FtpClientCore many = passwordOnly(port, "sv01");
            mailDown.set(true);
            try {
                many.sendCode();
                throw new AssertionError("Không gửi được thư phải báo lỗi");
            } catch (IOException e) {
                assert e.getMessage().startsWith("451") : e;
            }
            mailDown.set(false);
            for (int i = 0; i < 4; i++) {
                many.sendCode();
            }
            try {
                many.sendCode();
                throw new AssertionError("Xin mã liên tục phải bị chặn");
            } catch (IOException e) {
                assert e.getMessage().startsWith("450") : e;
            }
            many.close();

            // Thẻ của phiên cũ hết hạn sau 12 giờ thì phải đăng nhập lại
            now.addAndGet(13 * 60 * 60_000L);
            c.close();
            try {
                c.ensureConnected();
                throw new AssertionError("Thẻ hết hạn mà vẫn nối lại được");
            } catch (IOException e) {
                assert e.getMessage().startsWith("530") : e;
            }
        } finally {
            server.stop();
            deleteRecursive(root);
        }
    }

    /** Máy chủ thư giả trên máy này: kiểm đúng trình tự lệnh SMTP và nội dung thư. */
    private static void testSmtpMailer() throws Exception {
        List<String> got = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (ServerSocket fake = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (Socket s = fake.accept()) {
                    rawSend(s, "220 thu gia");
                    boolean data = false;
                    for (String line = rawLine(s); ; line = rawLine(s)) {
                        got.add(line);
                        if (line.equals("QUIT")) {
                            return;
                        }
                        if (data) {
                            if (line.equals(".")) {
                                data = false;
                                rawSend(s, "250 ok");
                            }
                        } else if (line.startsWith("EHLO")) {
                            rawSend(s, "250-SIZE 100\r\n250 AUTH LOGIN");
                        } else if (line.equals("DATA")) {
                            data = true;
                            rawSend(s, "354 go");
                        } else if (line.equals("AUTH LOGIN") || got.size() == 3) {
                            rawSend(s, "334 xx");
                        } else {
                            rawSend(s, got.size() == 4 ? "235 ok" : "250 ok");
                        }
                    }
                } catch (IOException e) {
                    got.add("LỖI " + e);
                }
            });
            t.start();
            SmtpMailer mailer = new SmtpMailer("127.0.0.1", fake.getLocalPort(), "gui@gmail.com", "matkhau", false);
            mailer.send("nhan@gmail.com", "Mã đăng nhập", "Mã là 012345");
            t.join(5_000);
            java.util.Base64.Decoder b64 = java.util.Base64.getMimeDecoder();
            assert "gui@gmail.com".equals(new String(b64.decode(got.get(2)), StandardCharsets.UTF_8)) : got;
            assert "matkhau".equals(new String(b64.decode(got.get(3)), StandardCharsets.UTF_8)) : got;
            assert got.contains("MAIL FROM:<gui@gmail.com>") && got.contains("RCPT TO:<nhan@gmail.com>") : got;
            String body = String.join("", got.subList(got.indexOf("") + 1, got.indexOf(".")));
            assert "Mã là 012345".equals(new String(b64.decode(body), StandardCharsets.UTF_8)) : got;
            for (String evil : List.of("a@b.com>\r\nRCPT TO:<x@y.com", "a b@c.com", "khong-co-a-cong", "a@b")) {
                try {
                    mailer.send(evil, "x", "x");
                    throw new AssertionError("Phải chặn địa chỉ " + evil);
                } catch (IOException e) {
                    assert e.getMessage().contains("không hợp lệ") : e;
                }
            }
        }
    }

    /** Đọc từng byte, để không nuốt mất phần bắt tay TLS theo sau. */
    private static String rawLine(Socket s) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int b; (b = s.getInputStream().read()) != -1 && b != '\n';) {
            sb.append((char) b);
        }
        return sb.toString().trim();
    }

    private static void rawSend(Socket s, String line) throws IOException {
        s.getOutputStream().write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static Socket openTlsControl(int port) throws IOException {
        Socket raw = new Socket("127.0.0.1", port);
        raw.setSoTimeout(10_000);
        assert rawLine(raw).startsWith("220");
        rawSend(raw, "AUTH TLS");
        assert rawLine(raw).startsWith("234");
        return Tls.clientSocket(raw, "127.0.0.1", port);
    }

    /** Chưa bật TLS thì không lệnh nào chạy, kể cả đăng nhập đúng mật khẩu. */
    private static void testServerRequiresTls(int port) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            rawLine(s);
            for (String cmd : List.of("AUTH sv01 123456", "LIST", "PASV")) {
                rawSend(s, cmd);
                String reply = rawLine(s);
                assert reply.startsWith("534") : cmd + " -> " + reply;
            }
        }
    }

    /** Đặt một máy nghe lén ở giữa, ghi lại mọi byte của đường lệnh và đường dữ liệu. */
    private static void testNothingReadableOnTheWire(int port, Path clientDir) throws Exception {
        java.io.ByteArrayOutputStream wire = new java.io.ByteArrayOutputStream();
        try (ServerSocket tap = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread relay = new Thread(() -> {
                try (Socket c = tap.accept(); Socket s = new Socket("127.0.0.1", port)) {
                    Thread back = new Thread(() -> copy(s, c, wire));
                    back.start();
                    copy(c, s, wire);
                    back.join();
                } catch (Exception ignored) {
                }
            });
            relay.start();
            try (FtpClientCore c = new FtpClientCore()) {
                c.connect("127.0.0.1", tap.getLocalPort());
                c.login("sv01", "123456");
                c.cwd("/my");
                c.mkdir("thu_muc_bi_mat");
                c.quit();
            }
            relay.join(10_000);
        }
        String seen = wire.toString(StandardCharsets.ISO_8859_1);
        assert seen.contains("AUTH TLS") && seen.length() > 500 : "Máy nghe lén chưa bắt được gì";
        assert !seen.contains("123456") && !seen.contains("sv01") && !seen.contains("bi_mat") : "Còn đọc được nội dung trên dây";

        // Đường dữ liệu: đọc thẳng byte trên dây, không giải mã
        Files.createDirectories(clientDir);
        Path src = Files.writeString(clientDir.resolve("ro.txt"), "NOI DUNG BI MAT ".repeat(200));
        try (FtpClientCore c = open(port, "sv01", "/my")) {
            c.upload(src, "ro.txt", false, null, null, null);
        }
        try (Socket control = openTlsControl(port)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(control.getOutputStream(), true);
            for (String cmd : List.of("AUTH sv01 123456", "CWD /my", "PASV")) {
                out.println(cmd);
                String reply = in.readLine();
                if (cmd.equals("PASV")) {
                    out.println("RETR ro.txt");
                    in.readLine();
                    try (Socket data = new Socket("127.0.0.1", Integer.parseInt(reply.substring(4)))) {
                        data.setSoTimeout(5_000);
                        rawSend(data, "khong phai TLS");
                        String got;
                        try {
                            got = new String(data.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                        } catch (IOException cut) {
                            got = "";
                        }
                        assert !got.contains("BI MAT") : "Đường dữ liệu gửi tệp khi chưa mã hóa";
                    }
                }
            }
        }
    }

    private static void copy(Socket from, Socket to, java.io.ByteArrayOutputStream seen) {
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = from.getInputStream().read(buf)) != -1;) {
                synchronized (seen) {
                    seen.write(buf, 0, n);
                }
                to.getOutputStream().write(buf, 0, n);
            }
            to.shutdownOutput();
        } catch (IOException ignored) {
        }
    }

    /** Máy khác giả làm Server thì có chứng chỉ khác, Client phải dừng trước khi gửi mật khẩu. */
    private static void testChangedCertificateIsRefused(int port, Path home) throws Exception {
        open(port, "sv01", "/my").close();
        Path known = home.resolve("known_servers.properties");
        String saved = Files.readString(known);
        assert saved.contains(Tls.serverFingerprint()) : saved;
        Files.writeString(known, saved.replace(Tls.serverFingerprint(), "0".repeat(64)));
        try (FtpClientCore c = new FtpClientCore()) {
            expectIoError(() -> c.connect("127.0.0.1", port), "Chứng chỉ");
            assert !c.isConnected() : "Phải đóng kết nối với máy chủ lạ";
        } finally {
            Files.writeString(known, saved);
        }
        open(port, "sv01", "/my").close();
    }

    private static void testOldServerWithoutTlsIsRefused() throws Exception {
        try (ServerSocket old = new ServerSocket(0); FtpClientCore c = new FtpClientCore()) {
            StringBuilder got = new StringBuilder();
            Thread server = new Thread(() -> {
                try (Socket s = old.accept()) {
                    rawSend(s, "220 ban cu");
                    got.append(rawLine(s));
                    rawSend(s, "501 Usage");
                    got.append(rawLine(s));
                } catch (IOException ignored) {
                }
            });
            server.start();
            expectIoError(() -> c.connect("127.0.0.1", old.getLocalPort()), "TLS");
            server.join(5_000);
            assert got.toString().equals("AUTH TLS") : "Client không được gửi gì thêm: " + got;
        }
    }

    private static void testLoginGuard() {
        AtomicLong now = new AtomicLong(1_000_000);
        LoginGuard guard = new LoginGuard(now::get);
        for (int i = 0; i < 5; i++) {
            assert guard.tryLogin("ip1|sv01") == 0 : "Lần " + (i + 1) + " phải được thử";
        }
        assert guard.tryLogin("ip1|sv01") == 60;
        now.addAndGet(20_000);
        assert guard.tryLogin("ip1|sv01") == 40 : "Thử thêm trong lúc bị chặn không được kéo dài thời gian chặn";
        assert guard.tryLogin("ip2|sv01") == 0 : "Máy khác không bị ảnh hưởng";
        assert guard.tryLogin("ip1|sv02") == 0 : "Tài khoản khác không bị ảnh hưởng";
        now.addAndGet(40_000);
        assert guard.tryLogin("ip1|sv01") == 0 : "Hết 60 giây phải vào lại được";
        guard.forget("ip1|sv01");
        for (int i = 0; i < 5; i++) {
            assert guard.tryLogin("ip1|sv01") == 0 : "Đăng nhập đúng thì đếm lại từ đầu";
        }
    }

    private static void testTooManyWrongPasswords() throws Exception {
        withServer(new InMemoryDataStore(), 0, 0, (server, root) -> {
            for (int i = 0; i < 4; i++) {
                try (FtpClientCore c = new FtpClientCore()) {
                    c.connect("127.0.0.1", server.getPort());
                    expectIoError(() -> c.login("sv01", "sai"), "Invalid credentials");
                }
            }
            open(server.getPort(), "sv01", "/my").close(); // đúng ở lần thứ 5 thì xóa số lần sai
            try (FtpClientCore c = new FtpClientCore()) {
                c.connect("127.0.0.1", server.getPort());
                for (int i = 0; i < 5; i++) {
                    expectIoError(() -> c.login("sv01", "sai"), "Invalid credentials");
                }
                expectIoError(() -> c.login("sv01", "123456"), "530 Too many failed logins");
            }
            open(server.getPort(), "sv02", "/my").close();
        });
    }

    /** Tệp trên Server đổi trong lúc tạm dừng: lần Tiếp tục đầu báo lỗi, lần sau phải tải được bản mới. */
    private static void testResumeDownloadAfterRemoteFileChanged(int port, Path clientDir) throws Exception {
        Path source = clientDir.resolve("doi_ban.bin");
        Path target = clientDir.resolve("doi_ban_dl.bin");
        byte[] old = new byte[2 * 1024 * 1024];
        new Random(71).nextBytes(old);
        byte[] sameSize = new byte[old.length];
        new Random(72).nextBytes(sameSize);
        byte[] shorter = {1, 2, 3};
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");
            for (byte[] changed : List.of(sameSize, shorter)) {
                Files.write(source, old);
                c.upload(source, "doi_ban.bin", false, null, null, null);
                AtomicBoolean pause = new AtomicBoolean(false);
                c.download("doi_ban.bin", target, false, pause, null, (got, total, bps, from) -> pause.set(got >= total / 2));
                Files.write(source, changed);
                c.upload(source, "doi_ban.bin", false, null, null, null);
                expectIoError(() -> c.download("doi_ban.bin", target, true, null, null, null),
                        changed == sameSize ? "552" : "Offset out of range");
                assert c.download("doi_ban.bin", target, true, null, null, null).completed();
                assert Files.mismatch(source, target) == -1L : "Tệp tải về không phải bản mới";
            }
            c.quit();
        }
    }

    private static void testCancelUploadNotPaused(int port, Path clientDir) throws Exception {
        Path srcFile = clientDir.resolve("cancel_up.bin");
        byte[] data = new byte[2 * 1024 * 1024];
        new Random(55).nextBytes(data);
        Files.write(srcFile, data);

        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");
            AtomicBoolean cancel = new AtomicBoolean(false);
            // Tạm dừng ngay khi còn đang tính SHA-256: chưa gửi gì, và lần sau vẫn truyền được
            AtomicBoolean pauseHash = new AtomicBoolean();
            long[] sentWhileHashing = {0};
            FtpClientCore.TransferResult hashing = c.upload(srcFile, "cancel_up.bin", false, pauseHash, null, new TransferProgress() {
                @Override
                public void onProgress(long done, long total, long bps, long from) {
                    sentWhileHashing[0] = done;
                }

                @Override
                public void onHashing(long hashed, long total) {
                    pauseHash.set(true);
                }
            });
            assert hashing.paused() && hashing.transferredBytes() == 0 && sentWhileHashing[0] == 0 : hashing;
            assert c.partInfo("cancel_up.bin")[0] == 0 : "Chưa gửi thì không được có phần dở";

            FtpClientCore.TransferResult res = c.upload(srcFile, "cancel_up.bin", false, null, cancel,
                    (sent, total, bps, from) -> {
                        if (sent >= 256 * 1024) {
                            cancel.set(true);
                        }
                    });
            assert !res.completed() && !res.paused() : "Hủy Upload không được trả paused=true";
            long[] partAfterCancel = c.partInfo("cancel_up.bin");
            assert partAfterCancel[0] == 0L : "Tệp .part trên Server phải được xóa sau khi Hủy, hiện tại: " + partAfterCancel[0];
            c.quit();
        }
    }

    private static void testSharedOverwriteOnlyByOwner(int port, Path clientDir, Path serverRoot) throws Exception {
        Path v1 = Files.writeString(clientDir.resolve("v1.txt"), "bai cua sv01");
        Path v2 = Files.writeString(clientDir.resolve("v2.txt"), "ban khac");
        Path onServer = serverRoot.resolve("shared").resolve("bai.txt");
        Path placed = Files.writeString(serverRoot.resolve("shared").resolve("de_bai.txt"), "chep tay vao server");
        try (FtpClientCore sv01 = new FtpClientCore(); FtpClientCore sv02 = new FtpClientCore(); FtpClientCore admin = new FtpClientCore()) {
            sv01.connect("127.0.0.1", port);
            sv01.login("sv01", "123456");
            sv01.cwd("/shared");
            sv02.connect("127.0.0.1", port);
            sv02.login("sv02", "123456");
            sv02.cwd("/shared");

            sv01.upload(v1, "bai.txt", false, null, null, null);
            expectIoError(() -> sv02.upload(v2, "bai.txt", false, null, null, null), "Permission denied");
            assert Files.mismatch(v1, onServer) == -1 : "Tệp của sv01 bị thay đổi";
            assert sv01.upload(v2, "bai.txt", false, null, null, null).completed() : "Chủ tệp phải ghi đè được";

            // Tải xuống tệp chưa có metadata không được biến người tải thành chủ sở hữu
            assert sv02.download("de_bai.txt", clientDir.resolve("de_bai.txt"), false, null, null, null).completed();
            expectIoError(() -> sv02.upload(v2, "de_bai.txt", false, null, null, null), "Permission denied");
            expectIoError(() -> sv02.delete("de_bai.txt"), "Permission denied");
            assert Files.exists(placed);

            admin.connect("127.0.0.1", port);
            admin.login("admin", "admin123");
            admin.cwd("/shared");
            assert admin.upload(v1, "bai.txt", false, null, null, null).completed() : "Admin phải ghi đè được";
        }
    }

    private static FileItem item(FtpClientCore c, String name) throws IOException {
        return c.list().stream().filter(i -> i.name().equals(name)).findFirst().orElseThrow();
    }

    /** Trong /shared: chưa được cấp thì thấy nhưng không tải được, xin quyền, được duyệt, rồi bị thu hồi. */
    private static void testDownloadNeedsPermission(int port, Path clientDir, Path serverRoot, InMemoryDataStore store) throws Exception {
        Path src = Files.writeString(clientDir.resolve("quyen.txt"), "bai lam cua sv01");
        Path got = clientDir.resolve("quyen_dl.txt");
        store.createUser(new doanmonhoc.db.UserRecord("sv09", HashUtil.hashPassword("123456"), "student", "home/sv09", true));
        try (FtpClientCore sv01 = open(port, "sv01", "/shared"); FtpClientCore sv02 = open(port, "sv02", "/shared");
                FtpClientCore sv09 = open(port, "sv09", "/shared"); FtpClientCore admin = new FtpClientCore()) {
            admin.connect("127.0.0.1", port);
            admin.login("admin", "admin123");
            admin.cwd("/shared");
            sv01.upload(src, "quyen.txt", false, null, null, null);
            sv09.upload(src, "quyen_sv09.txt", false, null, null, null);
            admin.upload(src, "de_thi.txt", false, null, null, null);
            Files.writeString(serverRoot.resolve("shared/chep_tay.txt"), "chep thang vao may Server");

            item(admin, "de_thi.txt");
            item(sv09, "quyen_sv09.txt");
            FileItem locked = item(sv02, "quyen.txt");
            assert FileItem.LOCKED.equals(locked.access()) && "sv01".equals(locked.owner()) : locked;
            assert item(sv01, "quyen.txt").access().isEmpty() && item(admin, "quyen.txt").access().isEmpty();
            for (String name : List.of("quyen.txt", "QUYEN.TXT", "/shared/quyen.txt")) {
                expectIoError(() -> sv02.download(name, got, false, null, null, null), "550 Permission denied");
            }
            assert Files.notExists(got) : "Bị chặn thì không được có byte nào về máy";
            for (String name : List.of("de_thi.txt", "chep_tay.txt")) {
                assert item(sv02, name).access().isEmpty() : name;
                assert sv02.download(name, clientDir.resolve(name), false, null, null, null).completed() : name;
            }
            assert sv01.download("quyen.txt", clientDir.resolve("cua_minh.txt"), false, null, null, null).completed();
            assert admin.download("quyen.txt", clientDir.resolve("cua_admin.txt"), false, null, null, null).completed();

            // Xin quyền chưa phải là có quyền, xin lại lần nữa cũng vậy
            sv02.askPermission("quyen.txt");
            sv02.askPermission("quyen.txt");
            assert FileItem.WAITING.equals(item(sv02, "quyen.txt").access());
            expectIoError(() -> sv02.download("quyen.txt", got, false, null, null, null), "550 Permission denied");
            expectIoError(() -> sv02.askPermission("de_thi.txt"), "không cần xin");
            expectIoError(() -> sv02.askPermission("khong_co.txt"), "File not found");

            // Quyền theo từng người, một chiều, chỉ cho tải xuống
            store.setPermission("sv02", "sv01", true);
            sv02.askPermission("quyen_sv09.txt");
            assert item(sv02, "quyen.txt").access().isEmpty();
            assert sv02.download("quyen.txt", got, false, null, null, null).completed() && Files.mismatch(src, got) == -1;
            expectIoError(() -> sv02.download("quyen_sv09.txt", got, false, null, null, null), "550 Permission denied");
            expectIoError(() -> sv09.download("quyen.txt", got, false, null, null, null), "550 Permission denied");
            item(sv09, "quyen.txt"); // lệnh sau trả lời được nghĩa là Server đã nhả khóa tệp của lệnh trước
            expectIoError(() -> sv02.delete("quyen.txt"), "Permission denied");
            expectIoError(() -> sv02.upload(src, "quyen.txt", false, null, null, null), "Permission denied");
            sv02.upload(src, "quyen_sv02.txt", false, null, null, null);
            item(sv02, "quyen_sv02.txt");
            expectIoError(() -> sv01.download("quyen_sv02.txt", got, false, null, null, null), "550 Permission denied");
            store.requestPermission("sv02", "sv01");
            assert item(sv02, "quyen.txt").access().isEmpty() : "Xin lại không được làm mất quyền đã cấp";

            store.setPermission("sv02", "sv01", false);
            expectIoError(() -> sv02.download("quyen.txt", got, false, null, null, null), "550 Permission denied");
            assert FileItem.LOCKED.equals(item(sv02, "quyen.txt").access());
        }
    }

    /** Supabase chưa chạy đoạn SQL mới: tệp của người khác vẫn phải bị khóa, các việc khác vẫn chạy. */
    private static void testNoPermissionTable(Path clientDir) throws Exception {
        InMemoryDataStore real = new InMemoryDataStore();
        DataStore store = (DataStore) Proxy.newProxyInstance(DataStore.class.getClassLoader(), new Class<?>[]{DataStore.class}, (p, method, args) -> {
            if (method.getName().contains("Permission")) {
                throw new IOException("chưa có bảng quyền");
            }
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        Path root = Files.createTempDirectory("labftp_noperm_");
        FtpServer server = new FtpServer(0, new FileStorage(root), store, null);
        server.start();
        Path src = Files.writeString(clientDir.resolve("np.txt"), "np");
        try (FtpClientCore sv01 = open(server.getPort(), "sv01", "/shared"); FtpClientCore sv02 = open(server.getPort(), "sv02", "/shared")) {
            assert sv01.upload(src, "np.txt", false, null, null, null).completed();
            assert sv01.download("np.txt", clientDir.resolve("np1.txt"), false, null, null, null).completed();
            assert FileItem.LOCKED.equals(item(sv02, "np.txt").access());
            expectIoError(() -> sv02.download("np.txt", clientDir.resolve("np2.txt"), false, null, null, null), "chưa có bảng quyền");
            expectIoError(() -> sv02.askPermission("np.txt"), "chưa có bảng quyền");
        } finally {
            server.stop();
            deleteRecursive(root);
        }
    }

    private static void testHashCommandDetectsChangedFile(int port, Path clientDir, Path serverRoot, InMemoryDataStore store) throws Exception {
        Path src = Files.writeString(clientDir.resolve("hash.txt"), "noi dung goc");
        Path onServer = serverRoot.resolve("home").resolve("sv01").resolve("hash.txt");
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");
            c.upload(src, "hash.txt", false, null, null, null);
            FtpClientCore.HashCheck same = c.hash("hash.txt");
            assert same.actual().equals(same.stored());

            Files.writeString(onServer, "noi dung sua");
            FtpClientCore.HashCheck changed = c.hash("hash.txt");
            assert changed.stored().equals(same.stored()) && !changed.actual().equals(changed.stored());
            assert "HASH_MISMATCH".equals(store.listTransferLogs(1).get(0).status());
            assert Boolean.FALSE.equals(store.listTransferLogs(1).get(0).sha256Ok());

            // Sửa làm đổi dung lượng: tải xuống phải báo lệch và không được thay mã gốc
            Files.writeString(onServer, "noi dung bi sua dai hon ban goc");
            expectIoError(() -> c.download("hash.txt", clientDir.resolve("hash_dl.txt"), false, null, null, null), "552");
            assert !Files.exists(clientDir.resolve("hash_dl.txt")) : "Không được lưu tệp đã bị sửa";
            assert same.stored().equals(c.hash("hash.txt").stored()) : "Mã SHA-256 gốc bị ghi đè sau khi tải xuống";

            // Chủ tệp tải lên lại thì mã gốc mới được cập nhật
            assert c.upload(src, "hash.txt", false, null, null, null).completed();
            assert c.download("hash.txt", clientDir.resolve("hash_dl.txt"), false, null, null, null).completed();

            Files.writeString(onServer.resolveSibling("khong_meta.txt"), "x");
            assert c.hash("khong_meta.txt").stored() == null;
        }
    }

    private static void testReconnectAndResume(int port, Path clientDir) throws Exception {
        Path src = clientDir.resolve("reconnect.bin");
        byte[] data = new byte[2 * 1024 * 1024];
        new Random(77).nextBytes(data);
        Files.write(src, data);
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");
            AtomicBoolean pause = new AtomicBoolean(false);
            c.upload(src, "reconnect.bin", false, pause, null, (s, t, b, f) -> pause.set(s >= t / 2));
            c.close();
            expectIoError(c::list, "Chưa kết nối");

            c.ensureConnected();
            assert "/my".equals(c.pwd()) : "Phải về đúng thư mục cũ sau khi kết nối lại";
            long[] from = {0L};
            assert c.upload(src, "reconnect.bin", true, null, null, (s, t, b, f) -> from[0] = f).completed();
            assert from[0] > 0 : "Phải truyền tiếp thay vì gửi lại từ đầu";
        }
    }

    private static void testPasvPortRange(int port) throws Exception {
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            int dataPort = c.pasv();
            assert dataPort >= 2122 && dataPort <= 2140 : "Cổng PASV nằm ngoài dải 2122-2140: " + dataPort;
            c.quit();
        }
    }

    private static void testAuthAndLockedAccount(int port, InMemoryDataStore store) throws Exception {
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            expectIoError(() -> c.login("sv01", "sai_mat_khau"), "530");
            store.setUserActive("sv02", false);
            expectIoError(() -> c.login("sv02", "123456"), "Account locked");
            store.setUserActive("sv02", true);
            String ok = c.login("sv01", "123456");
            assert ok.startsWith("230") : ok;
            c.quit();
        }
    }

    private static void testDirectoryAndSharedPermissions(int port) throws Exception {
        try (FtpClientCore sv01 = new FtpClientCore(); FtpClientCore sv02 = new FtpClientCore()) {
            sv01.connect("127.0.0.1", port);
            sv01.login("sv01", "123456");
            List<FileItem> rootItems = sv01.list();
            assert rootItems.size() == 2 : "Gốc ảo sinh viên phải có my và shared";
            expectIoError(() -> sv01.mkdir("cam_tao_o_goc"), "550");
            expectIoError(() -> sv01.cwd("../../"), "550");

            sv01.cwd("/shared");
            Path tmp = Files.createTempFile("labftp_shared_", ".txt");
            try {
                Files.writeString(tmp, "noi dung cua sv01");
                sv01.upload(tmp, "file_sv01.txt", false, null, null, null);
            } finally {
                Files.deleteIfExists(tmp);
            }

            sv02.connect("127.0.0.1", port);
            sv02.login("sv02", "123456");
            sv02.cwd("/shared");
            expectIoError(() -> sv02.delete("file_sv01.txt"), "Permission denied");

            sv01.delete("file_sv01.txt");
            sv01.quit();
            sv02.quit();
        }
    }

    private static void testLarge20MbAndVietnameseFilename(int port, Path clientDir) throws Exception {
        Path bigFile = clientDir.resolve("Báo cáo tuần 1.bin");
        byte[] data = new byte[20 * 1024 * 1024];
        new Random(42).nextBytes(data);
        Files.write(bigFile, data);
        String expectedSha = HashUtil.sha256File(bigFile);

        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");
            FtpClientCore.TransferResult up = c.upload(bigFile, "Báo cáo tuần 1.bin", false, null, null, null);
            assert up.completed() && expectedSha.equals(up.sha256());

            FtpClientCore.HashCheck remoteHash = c.hash("Báo cáo tuần 1.bin");
            assert expectedSha.equals(remoteHash.actual()) && expectedSha.equals(remoteHash.stored());

            Path downloaded = clientDir.resolve("downloaded_20mb.bin");
            FtpClientCore.TransferResult down = c.download("Báo cáo tuần 1.bin", downloaded, false, null, null, null);
            assert down.completed() && expectedSha.equals(HashUtil.sha256File(downloaded));
            c.quit();
        }
    }

    private static void testPauseResumeAndPartAndRestBounds(int port, Path clientDir) throws Exception {
        Path srcFile = clientDir.resolve("resume_test.bin");
        byte[] data = new byte[4 * 1024 * 1024];
        new Random(7).nextBytes(data);
        Files.write(srcFile, data);
        String expectedSha = HashUtil.sha256File(srcFile);

        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");

            // Kiểm biên REST âm
            expectIoError(() -> c.rest(-10), "501");

            // Tạm dừng Upload giữa chừng (~50%)
            AtomicBoolean pauseUp = new AtomicBoolean(false);
            FtpClientCore.TransferResult partialUp = c.upload(srcFile, "resume_test.bin", false, pauseUp, null,
                    (sent, total, bps, from) -> {
                        if (sent >= total / 2) {
                            pauseUp.set(true);
                        }
                    });
            assert partialUp.paused() && !partialUp.completed();

            // Kiểm lệnh PART trả đúng số byte đã ghi trên Server
            long[] partInfo = c.partInfo("resume_test.bin");
            assert partInfo[0] > 0 && partInfo[0] < data.length : "PART size sai: " + partInfo[0];

            // Resume Upload hoàn tất
            FtpClientCore.TransferResult resumedUp = c.upload(srcFile, "resume_test.bin", true, null, null, null);
            assert resumedUp.completed() && expectedSha.equals(resumedUp.sha256());

            // Tạm dừng Download giữa chừng (~50%)
            Path dlTarget = clientDir.resolve("resume_dl.bin");
            AtomicBoolean pauseDown = new AtomicBoolean(false);
            FtpClientCore.TransferResult partialDown = c.download("resume_test.bin", dlTarget, false, pauseDown, null,
                    (recv, total, bps, from) -> {
                        if (recv >= total / 2) {
                            pauseDown.set(true);
                        }
                    });
            assert partialDown.paused() && !partialDown.completed();

            // Resume Download hoàn tất và khớp SHA-256
            FtpClientCore.TransferResult resumedDown = c.download("resume_test.bin", dlTarget, true, null, null, null);
            assert resumedDown.completed() && expectedSha.equals(HashUtil.sha256File(dlTarget));
            c.quit();
        }
    }

    private static void testHashMismatchDetection(int port, Path clientDir, Path serverRoot) throws Exception {
        Path srcFile = clientDir.resolve("corrupt_test.bin");
        byte[] data = new byte[1024 * 1024];
        new Random(99).nextBytes(data);
        Files.write(srcFile, data);

        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            c.login("sv01", "123456");
            c.cwd("/my");

            AtomicBoolean pause = new AtomicBoolean(false);
            c.upload(srcFile, "corrupt_test.bin", false, pause, null, (sent, total, bps, from) -> {
                if (sent >= 256 * 1024) {
                    pause.set(true);
                }
            });

            // Cố tình sửa 1 byte trong tệp .part trên Server
            Path partOnServer = serverRoot.resolve("home").resolve("sv01").resolve("corrupt_test.bin.sv01.part");
            try (RandomAccessFile raf = new RandomAccessFile(partOnServer.toFile(), "rw")) {
                raf.seek(10);
                int b = raf.read();
                raf.seek(10);
                raf.write(b ^ 0xFF);
            }

            expectIoError(() -> c.upload(srcFile, "corrupt_test.bin", true, null, null, null), "552");
            c.quit();
        }
    }

    private static void testConcurrentClientsAndFileBusy(int port, Path clientDir) throws Exception {
        Path fileA = clientDir.resolve("c1.bin");
        Path fileB = clientDir.resolve("c2.bin");
        byte[] data = new byte[2 * 1024 * 1024];
        new Random(123).nextBytes(data);
        Files.write(fileA, data);
        Files.write(fileB, data);

        ExecutorService exec = Executors.newFixedThreadPool(2);
        try {
            // 1. Hai Client tải 2 tệp khác nhau đồng thời
            Future<Boolean> f1 = exec.submit(() -> {
                try (FtpClientCore c = new FtpClientCore()) {
                    c.connect("127.0.0.1", port);
                    c.login("sv01", "123456");
                    c.cwd("/shared");
                    return c.upload(fileA, "parallel_1.bin", false, null, null, null).completed();
                }
            });
            Future<Boolean> f2 = exec.submit(() -> {
                try (FtpClientCore c = new FtpClientCore()) {
                    c.connect("127.0.0.1", port);
                    c.login("sv02", "123456");
                    c.cwd("/shared");
                    return c.upload(fileB, "parallel_2.bin", false, null, null, null).completed();
                }
            });
            assert f1.get(15, TimeUnit.SECONDS) && f2.get(15, TimeUnit.SECONDS);

            // 2. Hai Client cùng ghi 1 tên tệp -> Client thứ 2 nhận 450 File busy
            CountDownLatch uploadStarted = new CountDownLatch(1);
            CountDownLatch allowFinish = new CountDownLatch(1);
            Future<Boolean> holder = exec.submit(() -> {
                try (FtpClientCore c = new FtpClientCore()) {
                    c.connect("127.0.0.1", port);
                    c.login("sv01", "123456");
                    c.cwd("/shared");
                    return c.upload(fileA, "same_name.bin", false, null, null, (s, t, b, f) -> {
                        uploadStarted.countDown();
                        try {
                            allowFinish.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                        }
                    }).completed();
                }
            });
            assert uploadStarted.await(5, TimeUnit.SECONDS);
            try (FtpClientCore contender = new FtpClientCore()) {
                contender.connect("127.0.0.1", port);
                contender.login("sv02", "123456");
                contender.cwd("/shared");
                expectIoError(() -> contender.upload(fileB, "same_name.bin", false, null, null, null), "450");
            } finally {
                allowFinish.countDown();
            }
            assert holder.get(15, TimeUnit.SECONDS);
        } finally {
            exec.shutdownNow();
        }
    }

    private static FtpClientCore open(int port, String user, String dir) throws IOException {
        FtpClientCore c = new FtpClientCore();
        c.connect("127.0.0.1", port);
        c.login(user, "123456");
        c.cwd(dir);
        return c;
    }

    /** Windows không phân biệt hoa thường nên "SV01" sẽ dùng chung thư mục với "sv01". */
    private static void testUsernameRule(int port, InMemoryDataStore store) throws Exception {
        store.createUser(new UserRecord("SV01", HashUtil.hashPassword("123456"), "student", "home/SV01", true));
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            expectIoError(() -> c.login("SV01", "123456"), "530");
        }
    }

    private static void testInvalidNames(int port, Path clientDir, Path serverRoot) throws Exception {
        Path src = Files.writeString(clientDir.resolve("ten.txt"), "abc");
        Files.createDirectories(serverRoot.resolve("home/sv01/thu_muc"));
        try (FtpClientCore c = open(port, "sv01", "/my")) {
            for (String bad : new String[]{"a.part", "a?.txt", "a*.txt", "a|b", "con", "NUL.txt", "a."}) {
                expectIoError(() -> c.mkdir(bad), "550");
                expectIoError(() -> c.upload(src, bad, false, null, null, null), "550");
            }
            expectIoError(() -> c.upload(src, "thu_muc", false, null, null, null), "Đã có thư mục");
            c.upload(src, "ten.txt", false, null, null, null);
            expectIoError(() -> c.mkdir("ten.txt"), "Đã có tệp");
            assert "/my".equals(c.pwd()) : "Phiên phải còn dùng được sau các tên không hợp lệ";
        }
    }

    private static void testPartFilePerUser(int port, Path clientDir) throws Exception {
        Path src = Files.write(clientDir.resolve("dang_do.bin"), new byte[2 * 1024 * 1024]);
        try (FtpClientCore sv01 = open(port, "sv01", "/shared"); FtpClientCore sv02 = open(port, "sv02", "/shared")) {
            AtomicBoolean pause = new AtomicBoolean(false);
            sv01.upload(src, "dang_do.bin", false, pause, null, (s, t, b, f) -> pause.set(true));
            long saved = sv01.partInfo("dang_do.bin")[0];
            assert saved > 0;
            assert sv02.partInfo("dang_do.bin")[0] == 0 : "sv02 không được thấy phần tải dở của sv01";
            sv02.abortUpload("dang_do.bin");
            assert sv01.partInfo("dang_do.bin")[0] == saved : "sv02 đã xóa phần tải dở của sv01";
            assert sv01.upload(src, "dang_do.bin", true, null, null, null).completed();
        }
    }

    private static void testUploadLargerThanDeclared(int port, Path serverRoot) throws Exception {
        try (Socket control = openTlsControl(port)) {
            BufferedReader in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(control.getOutputStream(), true);
            out.println("AUTH sv01 123456");
            in.readLine();
            out.println("CWD /my");
            in.readLine();
            out.println("PASV");
            int dataPort = Integer.parseInt(in.readLine().substring(4));
            out.println("STOR 3 " + "0".repeat(64) + " qua_co.bin");
            assert in.readLine().startsWith("150");
            try (Socket data = Tls.clientSocket(new Socket("127.0.0.1", dataPort), "127.0.0.1", port)) {
                data.getOutputStream().write(new byte[4 * 1024 * 1024]);
            } catch (IOException serverStoppedReading) {
                // Server được phép cắt kết nối khi client gửi quá số byte đã khai báo
            }
            String reply = in.readLine();
            assert reply.startsWith("550") : reply;
            try (var files = Files.list(serverRoot.resolve("home/sv01"))) {
                assert files.noneMatch(f -> f.getFileName().toString().startsWith("qua_co")) : "Phần gửi quá phải được dọn";
            }
        }
    }

    private static void testDownloadBusyFile(int port, Path clientDir) throws Exception {
        Path src = Files.write(clientDir.resolve("ban.bin"), new byte[2 * 1024 * 1024]);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch allowFinish = new CountDownLatch(1);
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try (FtpClientCore writer = open(port, "sv01", "/shared"); FtpClientCore reader = open(port, "sv02", "/shared")) {
            writer.upload(src, "ban.bin", false, null, null, null);
            Future<Boolean> holder = exec.submit(() -> writer.upload(src, "ban.bin", false, null, null, (s, t, b, f) -> {
                started.countDown();
                try {
                    allowFinish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }).completed());
            assert started.await(5, TimeUnit.SECONDS);
            long begin = System.nanoTime();
            try {
                expectIoError(() -> reader.download("ban.bin", clientDir.resolve("ban_dl.bin"), false, null, null, null), "450");
                assert System.nanoTime() - begin < 2_000_000_000L : "Phải báo bận ngay, không chờ";
            } finally {
                allowFinish.countDown();
            }
            assert holder.get(15, TimeUnit.SECONDS);
            assert "/shared".equals(reader.pwd());
        } finally {
            allowFinish.countDown();
            exec.shutdownNow();
        }
    }

    private static void testDownloadLogOfChangedFile(int port, Path clientDir, Path serverRoot, InMemoryDataStore store) throws Exception {
        Path src = Files.writeString(clientDir.resolve("log.txt"), "goc");
        try (FtpClientCore c = open(port, "sv01", "/my")) {
            c.upload(src, "log.txt", false, null, null, null);
            Files.writeString(serverRoot.resolve("home/sv01/log.txt"), "sua");
            expectIoError(() -> c.download("log.txt", clientDir.resolve("log_dl.txt"), false, null, null, null), "552");
            var log = store.listTransferLogs(1).get(0);
            assert "DOWNLOAD".equals(log.action()) && Boolean.FALSE.equals(log.sha256Ok()) : "Lịch sử phải ghi Lệch: " + log;
        }
    }

    /** Khóa tài khoản và đóng cửa sổ đều phải dừng lần truyền đang chạy ngay, giữ lại phần đã truyền. */
    private static void testLockAndDisconnectDuringUpload(FtpServer server, Path clientDir) throws Exception {
        Path src = Files.write(clientDir.resolve("ngat.bin"), new byte[4 * 1024 * 1024]);
        for (boolean byServer : new boolean[]{true, false}) {
            String name = byServer ? "ngat_server.bin" : "ngat_client.bin";
            CountDownLatch started = new CountDownLatch(1);
            ExecutorService exec = Executors.newSingleThreadExecutor();
            try (FtpClientCore c = open(server.getPort(), "sv01", "/my"); FtpClientCore other = open(server.getPort(), "sv02", "/my")) {
                Future<?> upload = exec.submit(() -> c.upload(src, name, false, null, null, (s, t, b, f) -> {
                    started.countDown();
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                    }
                }));
                assert started.await(5, TimeUnit.SECONDS);
                Thread.sleep(300);
                long begin = System.nanoTime();
                if (byServer) {
                    server.disconnectUser("sv01");
                } else {
                    c.disconnectNow();
                }
                try {
                    upload.get(5, TimeUnit.SECONDS);
                    throw new AssertionError("Lần truyền phải bị ngắt");
                } catch (ExecutionException e) {
                    assert e.getCause() instanceof IOException : e.getCause();
                }
                assert System.nanoTime() - begin < 1_500_000_000L : "Phải dừng ngay";
                assert "/my".equals(other.pwd()) : "Phiên của người khác không bị ảnh hưởng";
                if (!byServer) {
                    expectIoError(c::ensureConnected, "Đã ngắt kết nối");
                }
            } finally {
                exec.shutdownNow();
            }
            try (FtpClientCore again = open(server.getPort(), "sv01", "/my")) {
                assert again.partInfo(name)[0] > 0 : "Phần đã truyền phải còn để tiếp tục";
            }
        }
    }

    private static void testStopDisconnectsClients() throws Exception {
        Path root = Files.createTempDirectory("labftp_stop_");
        FtpServer server = new FtpServer(0, new FileStorage(root), new InMemoryDataStore(), null);
        server.start();
        try (FtpClientCore c = open(server.getPort(), "sv01", "/my")) {
            server.stop();
            try {
                c.pwd();
                throw new AssertionError("Dừng Server phải ngắt client đang kết nối");
            } catch (IOException expected) {
                // Kết nối đã bị server đóng
            }
        } finally {
            server.stop();
            deleteRecursive(root);
        }
    }

    /** Kho dữ liệu trong bộ nhớ, nhưng báo lỗi ở những hàm có tên nằm trong failing. */
    private static DataStore storeFailingOn(Set<String> failing) {
        InMemoryDataStore real = new InMemoryDataStore();
        return (DataStore) Proxy.newProxyInstance(DataStore.class.getClassLoader(), new Class<?>[]{DataStore.class}, (p, method, args) -> {
            if (failing.contains(method.getName())) {
                throw new IOException("giả lập mất Supabase");
            }
            try {
                Object result = method.invoke(real, args);
                if (failing.contains(method.getName() + " mất câu trả lời")) {
                    throw new IOException("giả lập mất Supabase");
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    @FunctionalInterface
    private interface ServerAction {
        void run(FtpServer server, Path root) throws Exception;
    }

    private static void withServer(DataStore store, int pasvMin, int pasvMax, ServerAction action) throws Exception {
        Path root = Files.createTempDirectory("labftp_loi_");
        FtpServer server = new FtpServer(0, pasvMin, pasvMax, new FileStorage(root), store, null);
        server.start();
        try {
            action.run(server, root);
        } finally {
            server.stop();
            deleteRecursive(root);
        }
    }

    /** Máy khác nối trước vào cổng dữ liệu không được nhận tệp; chủ phiên vẫn tải được. */
    private static void testDataPortRejectsOtherIp() throws Exception {
        withServer(new InMemoryDataStore(), 0, 0, (server, root) -> {
            Files.createDirectories(root.resolve("home/sv01"));
            Files.writeString(root.resolve("home/sv01/rieng.txt"), "noi dung rieng");
            try (Socket control = openTlsControl(server.getPort())) {
                BufferedReader in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(control.getOutputStream(), true);
                out.println("AUTH sv01 123456");
                in.readLine();
                out.println("CWD /my");
                in.readLine();
                out.println("PASV");
                int dataPort = Integer.parseInt(in.readLine().substring(4));
                try (Socket stranger = new Socket("127.0.0.1", dataPort, InetAddress.getByName("127.0.0.9"), 0)) {
                    stranger.setSoTimeout(5_000);
                    out.println("RETR rieng.txt");
                    assert in.readLine().startsWith("150");
                    int first;
                    try {
                        first = stranger.getInputStream().read();
                    } catch (IOException closedByServer) {
                        first = -1;
                    }
                    assert first == -1 : "Máy khác đọc được dữ liệu của sv01";
                }
                try (Socket owner = Tls.clientSocket(new Socket("127.0.0.1", dataPort), "127.0.0.1", server.getPort())) {
                    owner.setSoTimeout(5_000);
                    assert "noi dung rieng".equals(new String(owner.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                }
                assert in.readLine().startsWith("226");
            }
        });
    }

    /** Không lưu được SHA-256 thì tệp cũ phải còn nguyên, và người tải lên phải thử lại được. */
    private static void testMetadataFailureKeepsFileConsistent(Path clientDir) throws Exception {
        Set<String> failing = ConcurrentHashMap.newKeySet();
        Path v1 = Files.writeString(clientDir.resolve("meta_v1.txt"), "ban mot");
        Path v2 = Files.writeString(clientDir.resolve("meta_v2.txt"), "ban hai");
        withServer(storeFailingOn(failing), 0, 0, (server, root) -> {
            try (FtpClientCore c = open(server.getPort(), "sv01", "/shared")) {
                failing.add("upsertFileMeta");
                expectIoError(() -> c.upload(v1, "bai.txt", false, null, null, null), "550");
                assert c.list().isEmpty() : "Báo lỗi thì tệp không được xuất hiện trên server";
                failing.add("findFileMeta");
                expectIoError(() -> c.upload(v1, "bai.txt", false, null, null, null), "hãy tải lên lại");
                failing.clear();
                assert c.upload(v1, "bai.txt", false, null, null, null).completed() : "Phải tải lại được";

                failing.add("upsertFileMeta");
                expectIoError(() -> c.upload(v2, "bai.txt", false, null, null, null), "550");
                failing.clear();
                FtpClientCore.HashCheck h = c.hash("bai.txt");
                assert h.actual().equals(HashUtil.sha256File(v1)) && h.actual().equals(h.stored()) : "Tệp cũ và mã gốc phải còn khớp";

                // Chiều ngược lại: lưu được mã nhưng không thay được tệp (chương trình khác đang mở)
                Path onServer = root.resolve("shared/bai.txt");
                try (RandomAccessFile opened = new RandomAccessFile(onServer.toFile(), "r")) {
                    expectIoError(() -> c.upload(v2, "bai.txt", false, null, null, null), "550");
                }
                h = c.hash("bai.txt");
                assert h.actual().equals(HashUtil.sha256File(v1)) && h.actual().equals(h.stored()) : "Mã gốc phải được trả về bản cũ";
                c.delete("bai.txt");
            }
        });
    }

    /** Bấm Hủy sau khi server đã nhận đủ và lưu tệp thì không được báo là đã hủy. */
    private static void testCancelAfterFullySent(int port, Path clientDir) throws Exception {
        Path src = Files.writeString(clientDir.resolve("huy_muon.txt"), "abc");
        try (FtpClientCore c = open(port, "sv01", "/my")) {
            AtomicBoolean cancel = new AtomicBoolean(false);
            var res = c.upload(src, "huy_muon.txt", false, null, cancel, (s, t, b, f) -> cancel.set(s == t));
            boolean onServer = c.list().stream().anyMatch(i -> i.name().equals("huy_muon.txt"));
            assert res.completed() == onServer : "Kết quả báo cho người dùng không khớp với server: " + res;
        }
    }

    private static void testPasvPortsExhausted(Path clientDir) throws Exception {
        Path src = Files.writeString(clientDir.resolve("het_cong.txt"), "abc");
        withServer(new InMemoryDataStore(), 2140, 2140, (server, root) -> {
            try (FtpClientCore holder = open(server.getPort(), "sv01", "/my"); FtpClientCore next = open(server.getPort(), "sv02", "/my")) {
                holder.pasv();
                next.rest(2);
                expectIoError(next::pasv, "425");
                assert "/my".equals(next.pwd()) : "Hết cổng thì phiên vẫn phải còn";
                holder.quit();
                // REST của lần bị từ chối không được áp vào lần truyền sau
                assert next.upload(src, "het_cong.txt", false, null, null, null).completed();
            }
        });
    }

    private static void testDatabaseDownMessages(Path clientDir) throws Exception {
        Set<String> failing = ConcurrentHashMap.newKeySet();
        Path src = Files.writeString(clientDir.resolve("mat_db.txt"), "abc");
        withServer(storeFailingOn(failing), 0, 0, (server, root) -> {
            try (FtpClientCore c = open(server.getPort(), "sv01", "/my"); FtpClientCore late = new FtpClientCore()) {
                c.upload(src, "mat_db.txt", false, null, null, null);
                failing.addAll(Set.of("findUser", "listFileHashes"));
                List<FileItem> items = c.list();
                assert items.size() == 1 && items.get(0).sha256().isEmpty() : "Mất Supabase vẫn phải xem được thư mục";

                late.connect("127.0.0.1", server.getPort());
                expectIoError(() -> late.login("sv02", "123456"), "451");
                expectIoError(late::pwd, "530");
                failing.clear();
                assert late.login("sv02", "123456").startsWith("230") : "Có Supabase lại thì đăng nhập được ngay";
            }
        });
    }

    /** Truyền hỏng giữa chừng thì câu trả lời còn lại của server không được lẫn vào lệnh sau. */
    private static void testCommandsWorkAfterFailedTransfer(int port, Path clientDir) throws Exception {
        Path src = Files.writeString(clientDir.resolve("hong.txt"), "abc");
        try (FtpClientCore c = open(port, "sv01", "/my")) {
            c.upload(src, "hong.txt", false, null, null, null);
            expectIoError(() -> c.download("hong.txt", clientDir.resolve("khong_co/hong.txt"), false, null, null, null), "");
            if (!c.isConnected()) {
                c.ensureConnected();
            }
            assert "/my".equals(c.pwd()) : "Lệnh sau đọc nhầm câu trả lời của lần truyền hỏng";
            assert c.list().stream().anyMatch(i -> i.name().equals("hong.txt"));
        }
    }

    private static void testPasswordEndingWithSpace(int port, InMemoryDataStore store) throws Exception {
        store.createUser(new UserRecord("sv_cach", HashUtil.hashPassword(" mat khau "), "student", "home/sv_cach", true));
        try (FtpClientCore c = new FtpClientCore()) {
            c.connect("127.0.0.1", port);
            expectIoError(() -> c.login("sv_cach", " mat khau"), "530");
            assert c.login("sv_cach", " mat khau ").startsWith("230");
        }
    }

    /** Xóa tệp và xóa mã SHA-256 phải cùng xong hoặc cùng không. */
    private static void testDeleteKeepsFileAndHashTogether(Path clientDir) throws Exception {
        Set<String> failing = ConcurrentHashMap.newKeySet();
        Path src = Files.writeString(clientDir.resolve("xoa.txt"), "abc");
        withServer(storeFailingOn(failing), 0, 0, (server, root) -> {
            Path onServer = root.resolve("home/sv01/xoa.txt");
            try (FtpClientCore c = open(server.getPort(), "sv01", "/my")) {
                c.upload(src, "xoa.txt", false, null, null, null);
                for (String down : List.of("findFileMeta", "deleteFileMeta", "deleteFileMeta mất câu trả lời")) {
                    failing.add(down);
                    expectIoError(() -> c.delete("xoa.txt"), "550");
                    assert Files.exists(onServer) : "Báo lỗi xóa thì tệp phải còn";
                    failing.clear();
                    assert c.hash("xoa.txt").stored() != null : "Tệp còn thì mã gốc phải còn: " + down;
                }
                // Chương trình khác đang mở tệp nên Windows không cho xóa
                try (RandomAccessFile opened = new RandomAccessFile(onServer.toFile(), "r")) {
                    expectIoError(() -> c.delete("xoa.txt"), "550");
                    assert c.hash("xoa.txt").stored() != null : "Không xóa được tệp thì mã gốc phải còn";
                    failing.add("upsertFileMeta");
                    expectIoError(() -> c.delete("xoa.txt"), "xoa.txt"); // phải nêu lỗi của tệp, không phải lỗi khi trả lại mã
                    failing.clear();
                }
                c.delete("xoa.txt");
                assert !Files.exists(onServer) && c.list().isEmpty();
            }
        });
    }

    /** Tường lửa mở đường lệnh nhưng chặn cổng dữ liệu: phải nói đúng chỗ hỏng, vì lúc này mạng vẫn tốt. */
    private static void testBlockedDataPortSaysSo(Path clientDir) throws Exception {
        Path src = Files.writeString(clientDir.resolve("chan.txt"), "abc");
        try (ServerSocket fake = new ServerSocket(0); FtpClientCore c = new FtpClientCore()) {
            Thread server = new Thread(() -> {
                try (Socket raw = fake.accept()) {
                    rawSend(raw, "220 san sang");
                    rawLine(raw);
                    rawSend(raw, "234 ok");
                    Socket s = Tls.serverSocket(raw);
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    PrintWriter out = new PrintWriter(s.getOutputStream(), true);
                    for (String line; (line = in.readLine()) != null;) {
                        out.println(line.startsWith("AUTH") ? "230 ok" : line.startsWith("PASV") ? "227 1" : "150 ok");
                    }
                } catch (IOException ignored) {
                }
            });
            server.start();
            c.connect("127.0.0.1", fake.getLocalPort());
            c.login("sv01", "123456");
            expectIoError(() -> c.upload(src, "chan.txt", false, null, null, null), "tường lửa");
            assert !c.isConnected();
        }
    }

    private static void testLockedAccountCanReconnectAfterUnlock(int port, InMemoryDataStore store) throws Exception {
        try (FtpClientCore c = open(port, "sv02", "/my")) {
            c.close();
            store.setUserActive("sv02", false);
            expectIoError(c::ensureConnected, "530");
            assert !c.isConnected() : "Đăng nhập lại bị từ chối thì không được giữ kết nối chưa đăng nhập";
            store.setUserActive("sv02", true);
            c.ensureConnected();
            assert "/my".equals(c.pwd());
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws Exception;
    }

    private static void expectIoError(IoAction action, String expectedSubstring) throws Exception {
        try {
            action.run();
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains(expectedSubstring)) {
                return;
            }
            throw new AssertionError("Thông báo lỗi không chứa '" + expectedSubstring + "': " + e.getMessage(), e);
        }
        throw new AssertionError("Kỳ vọng IOException chứa '" + expectedSubstring + "' nhưng không ném lỗi");
    }

    private static void deleteRecursive(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        }
    }
}
