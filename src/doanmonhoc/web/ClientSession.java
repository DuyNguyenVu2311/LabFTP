package doanmonhoc.web;

import doanmonhoc.client.FtpClientCore;
import doanmonhoc.client.TransferProgress;
import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLException;

/**
 * Một phiên Client của bản web, ứng với một tab trình duyệt. Làm cùng việc với ClientFrame.
 */
final class ClientSession {
    /** Máy chủ giữ khóa tệp của phiên bị rớt mạng tới 30 giây. */
    private static final long LOCK_WAIT_MS = 35_000L;
    private final FtpClientCore client = new FtpClientCore();
    private final LineLog log = new LineLog();
    private final String title;
    private volatile long lastSeen = System.currentTimeMillis();
    private Path localDir = LocalFiles.home();
    /** Thư mục trang đang hiện. */
    private String remoteDir = "/";
    /** Thư mục mà kết nối FTP đang đứng; khác remoteDir sau khi truyền tiếp hoặc hủy tệp ở thư mục cũ. */
    private volatile String workDir = "/";
    private List<FileItem> remoteItems = List.of();
    private volatile Transfer transfer;
    /** Thao tác gần nhất không tới được máy chủ; trang dựa vào đây để vẽ dây đứt. */
    private volatile boolean lost;
    /** Các kết nối phụ khi truyền nhiều tệp song song. */
    private final List<FtpClientCore> workers = new CopyOnWriteArrayList<>();
    private volatile boolean loggedOut;
    /** Email đã che bớt đang chờ nhập mã, null khi tài khoản không bật xác thực hai lớp. */
    private String codeEmail;

    ClientSession(String host, int port, String username, String password) throws IOException {
        title = username + " @ " + host + ":" + port;
        client.setProtocolLogger((direction, line) -> log.add(direction + " " + line));
        try {
            client.connect(host, port);
            try {
                client.login(username, password);
            } catch (FtpClientCore.CodeRequiredException e) {
                client.sendCode();
                codeEmail = e.email;
            }
        } catch (IOException e) {
            client.close();
            throw isLost(e) ? new IOException("Không kết nối được máy chủ " + host + ":" + port
                    + ". Kiểm tra địa chỉ IP, cổng và Server đã khởi động chưa. (" + e.getMessage() + ")", e) : e;
        }
    }

    String codeEmail() {
        return codeEmail;
    }

    void sendCode() throws IOException {
        client.sendCode();
    }

    void confirmCode(String code) throws IOException {
        client.confirmCode(code);
    }

    @FunctionalInterface
    private interface Call<T> {
        T run() throws IOException;
    }

    /** Mất kết nối giữa chừng (server khởi động lại, rớt mạng) thì nối lại rồi thử thêm một lần. */
    private <T> T withReconnect(Call<T> call) throws IOException {
        requireIdle();
        try {
            if (!workDir.equals(remoteDir)) {
                client.cwd(remoteDir);
                workDir = remoteDir;
            }
            T result = call.run();
            lost = false;
            return result;
        } catch (IOException e) {
            lost = isLost(e);
            if (!lost || e instanceof SocketTimeoutException) {
                throw e;
            }
        }
        reconnect(remoteDir);
        return call.run();
    }

    /** Kết nối lại nếu phiên đã đứt, rồi về đúng thư mục cần làm việc. */
    private void reconnect(String dir) throws IOException {
        try {
            client.ensureConnected();
            if (!dir.equals(client.pwd())) {
                client.cwd(dir);
            }
            workDir = dir;
            lost = false;
        } catch (IOException e) {
            lost = isLost(e);
            client.close();
            throw isLost(e) ? new IOException("Mất kết nối tới máy chủ. Kiểm tra Server còn chạy không rồi thử lại. ("
                    + e.getMessage() + ")", e) : e;
        }
    }

    private static boolean isLost(IOException e) {
        return e instanceof SocketException || e instanceof SocketTimeoutException || e instanceof UnknownHostException
                || e instanceof SSLException
                || String.valueOf(e.getMessage()).matches("Server đã đóng kết nối|Chưa kết nối tới máy chủ");
    }

    void touch() {
        lastSeen = System.currentTimeMillis();
    }

    boolean isIdle(long idleMs) {
        return !isRunning() && System.currentTimeMillis() - lastSeen > idleMs;
    }

    /** Đang truyền mà gọi quit() thì phải chờ truyền xong, nên cắt kết nối luôn. */
    void logout() {
        loggedOut = true;
        if (isRunning()) {
            if (transfer instanceof Batch) {
                transfer.pause.set(true);
            }
            client.disconnectNow();
            workers.forEach(FtpClientCore::disconnectNow);
        } else {
            client.quit();
        }
    }

    private boolean isRunning() {
        Transfer t = transfer;
        return t != null && t.isRunning();
    }

    private void requireIdle() throws IOException {
        if (isRunning()) {
            throw new IOException("Đang truyền tệp, hãy chờ xong hoặc bấm Tạm dừng");
        }
    }

    Map<String, Object> state(long logFrom) {
        Map<String, Object> out = new HashMap<>(log.since(logFrom));
        out.put("loggedIn", true);
        out.put("title", title);
        out.put("lost", lost);
        Transfer t = transfer;
        out.put("transfer", t == null ? null : t.state());
        return out;
    }

    /** go để trống là đọc lại thư mục hiện tại. */
    synchronized Map<String, Object> local(String go) throws IOException {
        Path dir = localDir;
        if ("..".equals(go)) {
            dir = localDir.getParent() == null ? localDir : localDir.getParent();
        } else if (go != null) {
            dir = localDir.resolve(go).normalize();
        }
        List<FileItem> items = LocalFiles.list(dir);
        localDir = dir;
        return listing(localDir.toString(), items);
    }

    synchronized Map<String, Object> remote(String cd) throws IOException {
        return withReconnect(() -> {
            if (cd != null) {
                client.cwd(cd);
            }
            remoteDir = client.pwd();
            workDir = remoteDir;
            remoteItems = client.list();
            return listing(remoteDir, remoteItems);
        });
    }

    synchronized void mkdir(String name) throws IOException {
        withReconnect(() -> {
            client.mkdir(name);
            return null;
        });
    }

    synchronized void delete(String name) throws IOException {
        withReconnect(() -> {
            client.delete(name);
            return null;
        });
    }

    synchronized void ask(String name) throws IOException {
        withReconnect(() -> {
            client.askPermission(name);
            return null;
        });
    }

    synchronized Map<String, Object> hash(String name) throws IOException {
        FtpClientCore.HashCheck h = withReconnect(() -> client.hash(name));
        if (h.stored() == null) {
            return Map.of("level", "warn", "actual", h.actual(), "stored", "", "text", "Chưa có SHA-256 gốc để so sánh (" + name + "): " + h.actual());
        }
        if (h.actual().equalsIgnoreCase(h.stored())) {
            return Map.of("level", "ok", "actual", h.actual(), "stored", h.stored(), "text", "Toàn vẹn, SHA-256 khớp (" + name + "): " + h.actual());
        }
        return Map.of("level", "error", "actual", h.actual(), "stored", h.stored(), "text", "TỆP ĐÃ BỊ THAY ĐỔI (" + name + "): hiện tại "
                + HashUtil.shortHash(h.actual()) + ", lúc tải lên " + HashUtil.shortHash(h.stored()));
    }

    /**
     * Bắt đầu tải lên hoặc tải xuống. Nếu lần trước còn tệp .part, hoặc sắp ghi đè một tệp đã có, thì trả về
     * câu hỏi; trang hỏi người dùng rồi gọi lại với choice là "resume", "restart", hoặc "keep" để giữ cả hai tệp.
     */
    synchronized Map<String, Object> start(boolean upload, String name, String choice) throws IOException {
        requireIdle();
        Path file = localDir.resolve(name).normalize();
        if (!localDir.equals(file.getParent())) {
            throw new IOException("Tên tệp không hợp lệ: " + name);
        }
        if (upload && !Files.isRegularFile(file)) {
            throw new IOException("Chọn một tệp ở khung Máy cá nhân để tải lên");
        }
        if (!upload && Files.isDirectory(file)) {
            throw new IOException("Trên máy đã có thư mục trùng tên " + name);
        }
        if (choice == null) {
            long part;
            long total;
            String replaces = ""; // khác rỗng khi lần truyền này sẽ thay một tệp đã có
            if (upload) {
                long[] info = withReconnect(() -> client.partInfo(name));
                part = info[0];
                total = Files.size(file);
                if (info[1] > 0) {
                    replaces = "Trên máy chủ, thư mục " + remoteDir + " đã có tệp " + name + " ("
                            + FileItem.formatSize(info[1]) + ").\nGhi đè sẽ thay tệp đó. Giữ cả hai sẽ lưu tệp mới với tên khác.";
                }
            } else {
                Path partFile = partFile(file);
                part = Files.isRegularFile(partFile) ? Files.size(partFile) : 0L;
                total = remoteItems.stream().filter(i -> i.name().equals(name)).mapToLong(FileItem::size).findFirst().orElse(0L);
                if (Files.exists(file)) {
                    replaces = "Trong " + localDir + " đã có tệp " + name + " ("
                            + FileItem.formatSize(Files.size(file)) + ").\nGhi đè sẽ thay tệp này. Giữ cả hai sẽ lưu tệp mới với tên khác.";
                }
            }
            if (part > 0 && part < total) {
                return Map.of("keep", !replaces.isEmpty(), "ask", "Lần truyền trước dừng ở " + FileItem.formatSize(part) + " / "
                        + FileItem.formatSize(total) + ".\n" + (replaces.isEmpty() ? "" : replaces + "\n") + "Truyền tiếp từ đó?");
            }
            if (!replaces.isEmpty()) {
                return Map.of("overwrite", true, "ask", replaces);
            }
        }
        if ("keep".equals(choice)) {
            String free = FileItem.freeName(name, false, namesAtTarget(upload)::contains);
            transfer = upload ? new Transfer(true, free, file, remoteDir) : new Transfer(false, name, localDir.resolve(free), remoteDir);
        } else {
            transfer = new Transfer(upload, name, file, remoteDir);
        }
        run(transfer, "resume".equals(choice));
        return Map.of();
    }

    /** Mọi tên đang có ở nơi nhận. Windows coi BAI.txt và bai.txt là một nên không phân biệt chữ hoa. */
    private Set<String> namesAtTarget(boolean upload) throws IOException {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (upload) {
            withReconnect(client::list).forEach(i -> names.add(i.name()));
        } else {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(localDir)) {
                files.forEach(p -> names.add(p.getFileName().toString()));
            }
        }
        return names;
    }

    /** Như start(), nhưng cho nhiều mục cùng lúc; mục nào là thư mục thì truyền mọi thứ bên trong. */
    synchronized Map<String, Object> startMany(boolean upload, List<String> names, String choice) throws IOException {
        requireIdle();
        if (names.isEmpty()) {
            throw new IOException("Chưa chọn tệp hoặc thư mục nào");
        }
        for (String name : names) {
            Path p = localDir.resolve(name).normalize();
            if (!localDir.equals(p.getParent())) {
                throw new IOException("Tên tệp không hợp lệ: " + name);
            }
            if (upload && !Files.exists(p)) {
                throw new IOException("Trên máy không còn " + name + ", hãy bấm Làm mới");
            }
        }
        Map<String, String> renamed = new HashMap<>();
        if (!"restart".equals(choice)) {
            Set<String> there = namesAtTarget(upload);
            List<String> same = names.stream().filter(there::contains).toList();
            if ("keep".equals(choice)) {
                there.addAll(names); // tên mới cũng không được trùng mục khác trong cùng lượt
                for (String name : same) {
                    boolean directory = upload ? Files.isDirectory(localDir.resolve(name))
                            : remoteItems.stream().anyMatch(i -> i.directory() && i.name().equals(name));
                    String free = FileItem.freeName(name, directory, there::contains);
                    there.add(free);
                    renamed.put(name, free);
                }
            } else if (!same.isEmpty()) {
                return Map.of("overwrite", true, "ask", (upload ? "Trên máy chủ, thư mục " + remoteDir : "Trong " + localDir)
                        + " đã có: " + String.join(", ", same.subList(0, Math.min(5, same.size())))
                        + (same.size() > 5 ? " và " + (same.size() - 5) + " mục khác" : "")
                        + ".\nGhi đè sẽ thay các tệp trùng tên, kể cả trong thư mục. Giữ cả hai sẽ lưu mục mới với tên khác.");
            }
        }
        Batch b = new Batch(upload, List.copyOf(names), renamed, localDir, remoteDir);
        transfer = b;
        runBatch(b);
        return Map.of();
    }

    synchronized void pause() {
        if (isRunning()) {
            transfer.pause.set(true);
        }
    }

    synchronized void resume() throws IOException {
        requireIdle();
        requireUnfinished();
        if (transfer instanceof Batch b) {
            runBatch(b);
            return;
        }
        run(transfer, true);
    }

    /** Hủy được cả khi đang truyền, đang tạm dừng hoặc vừa bị rớt mạng. */
    synchronized void cancel() throws IOException {
        if (isRunning()) {
            transfer.cancel.set(true);
            return;
        }
        requireUnfinished();
        if (transfer instanceof Batch b) {
            b.cancel.set(true);
            cleanUp(b);
            b.finish();
            return;
        }
        if (transfer.upload) {
            reconnect(transfer.remoteDir);
            client.abortUpload(transfer.name);
        } else {
            Files.deleteIfExists(partFile(transfer.localFile));
        }
        transfer.end(false, transfer.upload ? "Đã hủy tải lên và dọn tệp tạm" : "Đã hủy tải xuống", "");
    }

    private void requireUnfinished() throws IOException {
        if (transfer == null || !transfer.canResume()) {
            throw new IOException("Không có tệp nào đang truyền dở");
        }
    }

    private static Path partFile(Path file) {
        return file.resolveSibling(file.getFileName() + ".part");
    }

    private void run(Transfer t, boolean resume) {
        t.begin();
        Thread worker = new Thread(() -> {
            try {
                reconnect(t.remoteDir);
                FtpClientCore.TransferResult res = t.upload ? uploadWaitingForLock(t, resume)
                        : client.download(t.name, t.localFile, resume, t.pause, t.cancel, t);
                if (res != null) {
                    finish(t, res);
                }
            } catch (IOException e) {
                lost = isLost(e);
                t.end(true, "Lỗi truyền tệp: " + (isLost(e) ? "mất kết nối tới máy chủ. Khi có mạng lại, bấm Tiếp tục. (" + e.getMessage() + ")"
                        : e.getMessage()), "error");
            } catch (RuntimeException e) {
                t.end(true, "Lỗi truyền tệp: " + e, "error");
            }
        }, "LabFTP-Web-Transfer");
        worker.setDaemon(true);
        worker.start();
    }

    private void runBatch(Batch b) {
        b.begin();
        Thread main = new Thread(() -> {
            try {
                reconnect(b.remoteDir);
                if (!b.isListed()) {
                    b.setItems(b.upload ? listLocal(b) : listRemote(b));
                }
                b.say("Đang truyền " + b.count() + " tệp, tính SHA-256 từng tệp...", "");
                transferAll(b);
            } catch (IOException e) {
                b.stop(null, e);
            } catch (RuntimeException e) {
                b.stop(null, new IOException(e.toString(), e));
            }
            try {
                if (b.cancel.get()) {
                    cleanUp(b);
                }
            } catch (IOException e) {
                lost = isLost(e);
                b.end(true, "Chưa dọn được tệp tạm trên máy chủ, hãy bấm Hủy lần nữa. (" + e.getMessage() + ")", "error");
                return;
            }
            IOException e = b.fatal();
            if (e == null || b.cancel.get()) {
                b.finish();
                return;
            }
            lost = isLost(e);
            b.end(true, "Lỗi truyền tệp: " + (lost ? "mất kết nối tới máy chủ. Khi có mạng lại, bấm Tiếp tục. (" + e.getMessage() + ")"
                    : e.getMessage()), "error");
        }, "LabFTP-Web-Batch");
        main.setDaemon(true);
        main.start();
    }

    /** Mỗi kết nối phụ là một phiên FTP riêng: có đường lệnh và đường dữ liệu của nó, lần lượt nhận tệp kế tiếp. */
    private void transferAll(Batch b) throws IOException {
        List<Thread> threads = new ArrayList<>();
        try {
            // Đăng nhập lần lượt, vì Server đếm số lần thử đăng nhập chưa xong để chống dò mật khẩu
            int n = Math.min(Batch.PARALLEL, b.waiting());
            for (int i = 1; i <= n; i++) {
                String tag = " [" + i + "] ";
                FtpClientCore c = client.openSibling(b.remoteDir, (direction, line) -> log.add(direction + tag + line));
                workers.add(c);
                if (loggedOut) {
                    c.disconnectNow();
                }
                Thread t = new Thread(() -> transferSome(b, c), "LabFTP-Web-Transfer-" + i);
                t.setDaemon(true);
                t.start();
                threads.add(t);
            }
        } catch (IOException e) {
            b.stop(null, e);
        }
        try {
            for (Thread t : threads) {
                t.join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        workers.forEach(FtpClientCore::quit);
        workers.clear();
    }

    private static void transferSome(Batch b, FtpClientCore c) {
        Batch.Item it;
        while ((it = b.next()) != null) {
            try {
                if (!c.isConnected()) {
                    c.ensureConnected(); // tệp trước lỗi giữa chừng nên đường lệnh đã bị đóng
                }
                b.finished(it, transferOne(b, c, it));
            } catch (FileSystemException e) {
                b.failed(it, "Không đọc hoặc ghi được tệp trên máy này");
            } catch (IOException e) {
                String msg = String.valueOf(e.getMessage());
                if (isLost(e) || msg.startsWith("530") || msg.startsWith("Không nối được cổng dữ liệu")) {
                    b.stop(it, e);
                } else {
                    b.failed(it, msg);
                }
            } catch (RuntimeException e) {
                b.failed(it, e.toString());
            }
        }
    }

    /** Server tạm hết cổng dữ liệu (425), hoặc còn giữ khóa tệp của phiên vừa rớt mạng (450), thì chờ rồi thử lại. */
    private static FtpClientCore.TransferResult transferOne(Batch b, FtpClientCore c, Batch.Item it) throws IOException {
        long deadline = System.currentTimeMillis() + LOCK_WAIT_MS;
        TransferProgress progress = (done, total, bps, from) -> b.progress(it, done, from);
        while (true) {
            try {
                if (b.upload) {
                    return c.upload(it.file, it.name, it.resume(), b.pause, b.cancel, progress);
                }
                Files.createDirectories(it.file.getParent());
                return c.download(it.name, it.file, it.resume(), b.pause, b.cancel, progress);
            } catch (IOException e) {
                String msg = String.valueOf(e.getMessage());
                boolean wait = msg.startsWith("425") || (msg.startsWith("450") && it.resume());
                if (!wait || System.currentTimeMillis() > deadline) {
                    throw e;
                }
                if (b.pause.get() || b.cancel.get()) {
                    return new FtpClientCore.TransferResult(false, true, "", 0L, msg);
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /** Liệt kê mọi tệp cần tải lên và tạo sẵn cây thư mục trên máy chủ, để thư mục trống cũng được giữ. */
    private List<Batch.Item> listLocal(Batch b) throws IOException {
        List<Batch.Item> files = new ArrayList<>();
        List<String> dirs = new ArrayList<>();
        for (String root : b.roots) {
            Files.walkFileTree(b.localFile.resolve(root), new SimpleFileVisitor<>() {
                private String nameOf(Path p) {
                    return b.localFile.relativize(p).toString().replace('\\', '/');
                }

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    dirs.add(b.savedPath(nameOf(dir)));
                    checkCount(files.size() + dirs.size());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (attrs.isRegularFile() && !file.toString().endsWith(".part")) {
                        files.add(new Batch.Item(b.savedPath(nameOf(file)), file, attrs.size()));
                        checkCount(files.size() + dirs.size());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    files.add(new Batch.Item(b.savedPath(nameOf(file)), file, 0L)); // để báo tên mục không đọc được
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        for (String dir : dirs) {
            client.mkdir(dir);
        }
        return files;
    }

    private List<Batch.Item> listRemote(Batch b) throws IOException {
        List<Batch.Item> files = new ArrayList<>();
        Deque<String> dirs = new ArrayDeque<>();
        List<FileItem> here = client.list();
        for (String root : b.roots) {
            FileItem item = here.stream().filter(i -> i.name().equals(root)).findFirst()
                    .orElseThrow(() -> new IOException("Máy chủ không còn " + root + ", hãy bấm Làm mới"));
            addRemote(b, "", item, files, dirs);
        }
        int count = files.size() + dirs.size();
        workDir = ""; // đường lệnh chính sắp đi khắp cây thư mục
        while (!dirs.isEmpty()) {
            String dir = dirs.pop();
            Files.createDirectories(b.localFile.resolve(b.savedPath(dir)));
            client.cwd((b.remoteDir.endsWith("/") ? b.remoteDir : b.remoteDir + "/") + dir);
            for (FileItem item : client.list()) {
                addRemote(b, dir + "/", item, files, dirs);
                checkCount(++count);
            }
        }
        client.cwd(b.remoteDir);
        workDir = b.remoteDir;
        return files;
    }

    /** Tên do máy chủ gửi về không được dẫn ra ngoài thư mục đang chọn. */
    private static void addRemote(Batch b, String parent, FileItem item, List<Batch.Item> files, Deque<String> dirs) throws IOException {
        String path = b.savedPath(parent + item.name());
        Path dir = b.localFile.resolve(path.substring(0, path.lastIndexOf('/') + 1)).normalize();
        Path target = b.localFile.resolve(path).normalize();
        if (!dir.equals(target.getParent())) {
            throw new IOException("Tên tệp không hợp lệ: " + item.name());
        }
        if (item.directory()) {
            dirs.push(parent + item.name());
        } else {
            files.add(new Batch.Item(parent + item.name(), target, item.size()));
        }
    }

    private static void checkCount(int count) throws IOException {
        if (count > Batch.MAX_ENTRIES) {
            throw new IOException("Có hơn " + Batch.MAX_ENTRIES + " tệp và thư mục, hãy nén lại thành một tệp rồi truyền");
        }
    }

    /** Hủy cả lượt: dọn tệp .part của những tệp chưa xong. */
    private void cleanUp(Batch b) throws IOException {
        List<Batch.Item> left = b.unfinished();
        if (left.isEmpty()) {
            return;
        }
        if (b.upload) {
            reconnect(b.remoteDir);
        }
        for (Batch.Item it : left) {
            if (b.upload) {
                try {
                    client.abortUpload(it.name);
                } catch (IOException e) {
                    if (!String.valueOf(e.getMessage()).startsWith("550")) {
                        throw e; // 550 là máy chủ chưa từng nhận tệp này nên không có gì để dọn
                    }
                }
            } else {
                Files.deleteIfExists(partFile(it.file));
            }
        }
    }

    /** Khi rớt mạng, máy chủ còn giữ khóa tệp của phiên cũ; chờ khóa nhả thay vì báo lỗi ngay. Trả về null nếu người dùng thôi chờ. */
    private FtpClientCore.TransferResult uploadWaitingForLock(Transfer t, boolean resume) throws IOException {
        long deadline = System.currentTimeMillis() + LOCK_WAIT_MS;
        while (true) {
            try {
                return client.upload(t.localFile, t.name, resume, t.pause, t.cancel, t);
            } catch (IOException e) {
                boolean busy = e.getMessage() != null && e.getMessage().startsWith("450");
                if (!resume || !busy || System.currentTimeMillis() > deadline) {
                    throw e;
                }
                if (t.pause.get() || t.cancel.get()) {
                    t.end(true, "Đã thôi chờ. Máy chủ còn giữ tệp của phiên cũ, sau ít giây hãy bấm "
                            + (t.cancel.get() ? "Hủy lần nữa" : "Tiếp tục"), "warn");
                    return null;
                }
                t.say("Máy chủ đang giải phóng phiên cũ, chờ tối đa 35 giây...", "warn");
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static void finish(Transfer t, FtpClientCore.TransferResult res) {
        if (res.completed()) {
            t.end(false, (t.cancel.get() ? "Đã truyền xong trước khi kịp hủy. " : "")
                    + "Toàn vẹn: SHA-256 khớp (" + HashUtil.shortHash(res.sha256()) + ")", "ok");
        } else if (res.paused()) {
            t.end(true, res.transferredBytes() == 0 ? "Tạm dừng khi chưa gửi byte nào"
                    : "Tạm dừng tại byte " + res.transferredBytes() + " (đã lưu .part)", "warn");
        } else {
            t.end(false, res.serverMessage(), "");
        }
    }

    private static Map<String, Object> listing(String dir, List<FileItem> items) {
        return Map.of("dir", dir, "items", items.stream().map(i -> Map.of(
                "name", i.name(),
                "directory", i.directory(),
                "bytes", i.size(),
                "owner", i.owner(),
                "access", i.access(),
                "size", i.directory() ? "" : FileItem.formatSize(i.size()),
                "sha", i.directory() || i.sha256().isEmpty() ? "" : HashUtil.shortHash(i.sha256()))).toList());
    }
}
