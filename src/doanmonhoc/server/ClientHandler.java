package doanmonhoc.server;

import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.Protocol;
import doanmonhoc.common.SmtpMailer;
import doanmonhoc.common.Tls;
import doanmonhoc.db.FileMetaRecord;
import doanmonhoc.db.PermissionRecord;
import doanmonhoc.db.TransferLogRecord;
import doanmonhoc.db.UserRecord;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Xử lý một phiên Client TCP Control và kênh Data PASV tương ứng.
 */
final class ClientHandler implements Runnable {
    private static final int DATA_IO_TIMEOUT_MS = 30_000;
    /** Chủ của tệp được chép thẳng vào máy Server, không qua FTP. */
    private static final String PLACED_ON_SERVER = "(server)";

    private final String sessionId;
    private final Socket controlSocket;
    private final FtpServer server;
    private final String remoteIp;

    private volatile UserRecord currentUser;
    /** Đã đúng mật khẩu, còn chờ mã 6 số. */
    private volatile UserRecord waitingUser;
    private TwoFactor.Code code;
    private String currentDir = "/";
    private long pendingOffset = 0L;
    private boolean secure;
    private volatile ServerSocket pasvSocket;
    private volatile Socket dataSocket;

    ClientHandler(String sessionId, Socket controlSocket, FtpServer server) {
        this.sessionId = sessionId;
        this.controlSocket = controlSocket;
        this.server = server;
        this.remoteIp = controlSocket.getInetAddress().getHostAddress();
    }

    String username() {
        UserRecord user = currentUser;
        return user == null ? null : user.username();
    }

    /** Tính cả phiên mới đúng mật khẩu, để khóa tài khoản thì phiên đang chờ mã cũng bị ngắt. */
    boolean belongsTo(String username) {
        UserRecord waiting = waitingUser;
        return username.equals(username()) || (waiting != null && username.equals(waiting.username()));
    }

    /** Đóng cả ba socket từ luồng khác; luồng của phiên này sẽ gặp IOException và tự kết thúc. */
    void disconnect() {
        closeQuietly(controlSocket);
        closeQuietly(pasvSocket);
        closeQuietly(dataSocket);
    }

    @Override
    public void run() {
        try (Socket sock = controlSocket) {
            BufferedReader in = reader(sock);
            BufferedWriter out = writer(sock);
            sendLine(out, Protocol.CODE_READY + " LabFTP Server ready");
            String line;
            while ((line = in.readLine()) != null) {
                line = line.stripLeading();
                if (line.isEmpty()) {
                    continue;
                }
                int spaceIdx = line.indexOf(' ');
                String cmd = (spaceIdx < 0 ? line : line.substring(0, spaceIdx)).toUpperCase();
                String rawArg = spaceIdx < 0 ? "" : line.substring(spaceIdx + 1).stripLeading();
                String arg = rawArg.trim();

                if (Protocol.CMD_QUIT.equals(cmd)) {
                    sendLine(out, Protocol.CODE_BYE + " Bye");
                    break;
                }
                if (!secure) {
                    if (Protocol.CMD_AUTH.equals(cmd) && Protocol.AUTH_TLS.equalsIgnoreCase(arg)) {
                        sendLine(out, Protocol.CODE_TLS_READY + " Ready for TLS");
                        Socket tls = Tls.serverSocket(sock);
                        in = reader(tls);
                        out = writer(tls);
                        secure = true;
                    } else {
                        sendLine(out, Protocol.CODE_NEED_TLS + " Máy chủ bắt buộc mã hóa TLS, hãy dùng LabFTP bản mới");
                    }
                    continue;
                }
                if (Protocol.CMD_AUTH.equals(cmd)) {
                    handleAuth(rawArg, out); // mật khẩu có thể kết thúc bằng dấu cách
                    continue;
                }
                if (Protocol.CMD_OTP.equals(cmd)) {
                    handleOtp(arg, out);
                    continue;
                }
                if (currentUser == null) {
                    sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Not logged in");
                    continue;
                }

                switch (cmd) {
                    case Protocol.CMD_PWD -> sendLine(out, Protocol.CODE_PWD_OK + " " + currentDir);
                    case Protocol.CMD_CWD -> handleCwd(arg, out);
                    case Protocol.CMD_LIST -> handleList(out);
                    case Protocol.CMD_MKDIR -> handleMkdir(arg, out);
                    case Protocol.CMD_DELE -> handleDele(arg, out);
                    case Protocol.CMD_PASV -> handlePasv(out);
                    case Protocol.CMD_PART -> handlePart(arg, out);
                    case Protocol.CMD_REST -> handleRest(arg, out);
                    case Protocol.CMD_STOR -> handleStor(arg, out);
                    case Protocol.CMD_RETR -> handleRetr(arg, out);
                    case Protocol.CMD_HASH -> handleHash(arg, out);
                    case Protocol.CMD_ASK -> handleAsk(arg, out);
                    case Protocol.CMD_ABOR -> handleAbor(arg, out);
                    default -> sendLine(out, Protocol.CODE_BAD_CMD + " Unknown command");
                }
            }
        } catch (IOException e) {
            server.log("Phiên " + sessionId + " (" + remoteIp + ") đóng kết nối: " + e.getMessage());
        } finally {
            closePasv();
            server.removeSession(sessionId);
        }
    }

    private void handleAuth(String arg, BufferedWriter out) throws IOException {
        waitingUser = null;
        code = null;
        int sp = arg.indexOf(' ');
        if (sp <= 0) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Usage: AUTH <username> <password>");
            return;
        }
        String username = arg.substring(0, sp).trim();
        String password = arg.substring(sp + 1);
        server.log("[" + remoteIp + "] AUTH " + username + " ******");

        if (!UserRecord.isValidUsername(username)) {
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Invalid credentials");
            return;
        }
        String guardKey = remoteIp + "|" + username;
        long waitSeconds = server.getLoginGuard().tryLogin(guardKey);
        if (waitSeconds > 0) {
            server.log("[" + remoteIp + "] Tạm chặn đăng nhập " + username + " vì sai nhiều lần, còn " + waitSeconds + " giây");
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Too many failed logins, try again in " + waitSeconds + " s");
            return;
        }
        Optional<UserRecord> found;
        try {
            found = server.getDataStore().findUser(username);
        } catch (IOException e) {
            server.getLoginGuard().forget(guardKey);
            server.log("Không đọc được tài khoản " + username + " từ cơ sở dữ liệu: " + e.getMessage());
            sendLine(out, Protocol.CODE_SERVER_ERROR + " Máy chủ chưa kết nối được cơ sở dữ liệu, hãy thử lại sau");
            return;
        }
        if (found.isEmpty()) {
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Invalid credentials");
            return;
        }
        UserRecord user = found.get();
        if (!user.active()) {
            server.getLoginGuard().forget(guardKey);
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Account locked");
            return;
        }
        if (!HashUtil.verifyPassword(password, user.passwordHash())) {
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Invalid credentials");
            return;
        }
        server.getLoginGuard().forget(guardKey);
        if (server.getTwoFactor().isNeeded(user)) {
            waitingUser = user;
            sendLine(out, Protocol.CODE_NEED_OTP + " Need code by email " + SmtpMailer.mask(user.email()));
            return;
        }
        openSession(user, "", out);
    }

    /** Lớp thứ hai. Chỉ nhận sau khi AUTH đã đúng mật khẩu trên cùng kết nối này. */
    private void handleOtp(String arg, BufferedWriter out) throws IOException {
        UserRecord user = waitingUser;
        TwoFactor twoFactor = server.getTwoFactor();
        if (user == null) {
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Not logged in");
            return;
        }
        if (Protocol.OTP_SEND.equalsIgnoreCase(arg)) {
            long waitSeconds = twoFactor.tryToSend(user);
            if (waitSeconds > 0) {
                sendLine(out, Protocol.CODE_FILE_BUSY + " Đã gửi quá nhiều mã, thử lại sau " + waitSeconds + " giây");
                return;
            }
            code = null; // gửi mã mới thì mã cũ hết dùng được
            try {
                code = twoFactor.send(user, remoteIp);
            } catch (IOException e) {
                server.log("Không gửi được mã đăng nhập cho " + user.username() + ": " + e.getMessage());
                sendLine(out, Protocol.CODE_SERVER_ERROR + " Máy chủ không gửi được email chứa mã, hãy báo quản trị viên xem nhật ký Server");
                return;
            }
            server.log("Đã gửi mã đăng nhập của " + user.username() + " tới " + SmtpMailer.mask(user.email()));
            sendLine(out, Protocol.CODE_OK + " Code sent");
            return;
        }
        if (twoFactor.isTicketOf(arg, user)) {
            openSession(user, arg, out);
        } else if (arg.length() > 6) {
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + " Session expired, log in again");
        } else if (twoFactor.matches(code, arg)) {
            openSession(user, twoFactor.newTicket(user), out);
        } else {
            server.log("[" + remoteIp + "] Sai mã đăng nhập của " + user.username());
            sendLine(out, Protocol.CODE_NOT_LOGGED_IN + (twoFactor.isAlive(code) ? " Wrong code" : " Code expired, send a new one"));
        }
    }

    private void openSession(UserRecord user, String ticket, BufferedWriter out) throws IOException {
        waitingUser = null;
        code = null;
        if (!user.isAdmin()) {
            server.getStorage().ensureUserHome(user.username());
        }
        this.currentUser = user;
        this.currentDir = "/";
        this.pendingOffset = 0L;
        updateStatus("Sẵn sàng");
        sendLine(out, Protocol.CODE_LOGIN_OK + " Login OK " + user.role() + (ticket.isEmpty() ? "" : " " + ticket));
    }

    private void handleCwd(String arg, BufferedWriter out) throws IOException {
        try {
            String next = server.getStorage().resolveVirtualPath(currentDir, arg);
            if (!currentUser.isAdmin() && "/".equals(next)) {
                currentDir = "/";
                updateStatus("Sẵn sàng");
                sendLine(out, Protocol.CODE_PATH_OK + " " + currentDir);
                return;
            }
            Path phys = server.getStorage().toPhysicalPath(next, currentUser.username(), currentUser.isAdmin());
            if (phys == null || !Files.isDirectory(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Directory not found");
                return;
            }
            currentDir = next;
            updateStatus("Sẵn sàng");
            sendLine(out, Protocol.CODE_PATH_OK + " " + currentDir);
        } catch (SecurityException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handleList(BufferedWriter out) throws IOException {
        try {
            Map<String, String> hashes = Map.of();
            Map<String, String> owners = new HashMap<>();
            boolean mayBeLocked = !currentUser.isAdmin() && server.getStorage().isInSharedBranch(currentDir);
            try {
                if (mayBeLocked) {
                    hashes = new HashMap<>();
                    for (FileMetaRecord m : server.getDataStore().listFileMetas()) {
                        hashes.put(m.relativePath(), m.sha256());
                        owners.put(m.relativePath(), m.uploadedBy());
                    }
                } else {
                    hashes = server.getDataStore().listFileHashes();
                }
            } catch (IOException e) {
                // Tệp nằm trên ổ đĩa máy chủ, nên mất cơ sở dữ liệu chỉ làm trống cột SHA-256
                server.log("Cảnh báo: không đọc được mã SHA-256 để liệt kê (" + e.getMessage() + ")");
            }
            List<FileItem> items = server.getStorage().listVirtualDirectory(
                    currentDir, currentUser.username(), currentUser.isAdmin(), hashes);
            if (mayBeLocked) {
                items = markLocked(items, owners);
            }
            sendLine(out, Protocol.CODE_DATA_OPEN + " " + items.size());
            for (FileItem item : items) {
                sendLine(out, item.toProtocolLine());
            }
            sendLine(out, Protocol.CODE_TRANSFER_DONE + " List complete");
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handleMkdir(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing directory name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            if (!currentUser.isAdmin() && ("/".equals(targetVirtual) || "/my".equals(targetVirtual) || "/shared".equals(targetVirtual))) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            if (Files.isRegularFile(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Đã có tệp trùng tên");
                return;
            }
            Files.createDirectories(phys);
            server.log("[" + currentUser.username() + "] MKDIR " + targetVirtual);
            sendLine(out, Protocol.CODE_PATH_OK + " Directory created");
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handleDele(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            if (!currentUser.isAdmin() && "/".equals(targetVirtual)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null || !Files.isRegularFile(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " File not found");
                return;
            }
            String relPath = server.getStorage().toMetadataRelativePath(phys);
            if (!canModify(targetVirtual, relPath)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            ReentrantReadWriteLock lock = server.getStorage().lockFor(phys);
            if (!lock.writeLock().tryLock()) {
                sendLine(out, Protocol.CODE_FILE_BUSY + " File busy");
                return;
            }
            try {
                deleteFileAndMeta(phys, relPath);
                Files.deleteIfExists(server.getStorage().partFileFor(phys, currentUser.username()));
            } finally {
                lock.writeLock().unlock();
            }
            server.log("[" + currentUser.username() + "] DELE " + targetVirtual);
            sendLine(out, Protocol.CODE_PATH_OK + " File deleted");
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handlePasv(BufferedWriter out) throws IOException {
        closePasv();
        try {
            pasvSocket = server.openPasvSocket(Protocol.PASV_TIMEOUT_MS);
        } catch (IOException e) {
            // Bỏ luôn REST đã gửi trước đó, để nó không áp nhầm vào lần truyền sau
            pendingOffset = 0L;
            server.log("Không mở được cổng dữ liệu: " + e.getMessage());
            sendLine(out, Protocol.CODE_NO_DATA_PORT + " Máy chủ đang hết cổng truyền tệp, hãy thử lại sau");
            return;
        }
        int dataPort = pasvSocket.getLocalPort();
        sendLine(out, Protocol.CODE_PASV_OK + " " + dataPort);
    }

    private void handlePart(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            Path partFile = server.getStorage().partFileFor(phys, currentUser.username());
            long partBytes = Files.isRegularFile(partFile) ? Files.size(partFile) : 0L;
            long finalBytes = Files.isRegularFile(phys) ? Files.size(phys) : 0L;
            sendLine(out, Protocol.CODE_FILE_STATUS + " " + partBytes + " " + finalBytes);
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handleRest(String arg, BufferedWriter out) throws IOException {
        try {
            long offset = Long.parseLong(arg);
            if (offset < 0) {
                sendLine(out, Protocol.CODE_BAD_ARGS + " Invalid offset");
                return;
            }
            this.pendingOffset = offset;
            sendLine(out, Protocol.CODE_REST_OK + " Restarting at " + offset);
        } catch (NumberFormatException e) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Invalid offset");
        }
    }

    /**
     * Cú pháp: STOR <filesize> <sha256> <filename>
     * Đặt filename ở cuối dòng để hỗ trợ tên có dấu cách và tiếng Việt UTF-8.
     */
    private void handleStor(String arg, BufferedWriter out) throws IOException {
        long offset = this.pendingOffset;
        this.pendingOffset = 0L;
        try {
            if (pasvSocket == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Use PASV first");
                return;
            }
            int sp1 = arg.indexOf(' ');
            if (sp1 <= 0) {
                sendLine(out, Protocol.CODE_BAD_ARGS + " Usage: STOR <filesize> <sha256> <filename>");
                return;
            }
            int sp2 = arg.indexOf(' ', sp1 + 1);
            if (sp2 <= sp1 + 1) {
                sendLine(out, Protocol.CODE_BAD_ARGS + " Usage: STOR <filesize> <sha256> <filename>");
                return;
            }
            long expectedSize = Long.parseLong(arg.substring(0, sp1));
            String expectedSha = arg.substring(sp1 + 1, sp2).trim().toLowerCase();
            String filename = arg.substring(sp2 + 1).trim();
            if (expectedSize < 0 || expectedSha.length() != 64 || filename.isEmpty()) {
                sendLine(out, Protocol.CODE_BAD_ARGS + " Invalid STOR arguments");
                return;
            }

            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, filename);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            if (Files.isDirectory(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Đã có thư mục trùng tên");
                return;
            }
            Files.createDirectories(phys.getParent());
            Path partFile = server.getStorage().partFileFor(phys, currentUser.username());
            String relPath = server.getStorage().toMetadataRelativePath(phys);

            ReentrantReadWriteLock lock = server.getStorage().lockFor(phys);
            if (!lock.writeLock().tryLock()) {
                sendLine(out, Protocol.CODE_FILE_BUSY + " File busy");
                return;
            }
            try {
                if (Files.exists(phys) && !canModify(targetVirtual, relPath)) {
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied: file belongs to another user");
                    return;
                }
                long existingPart = Files.isRegularFile(partFile) ? Files.size(partFile) : 0L;
                if (offset > existingPart) {
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Offset exceeds server partial size");
                    return;
                }
                if (offset == 0L) {
                    Files.deleteIfExists(partFile);
                }

                if (Files.getFileStore(phys.getParent()).getUsableSpace() < expectedSize - offset) {
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Ổ đĩa máy chủ không đủ chỗ trống");
                    return;
                }

                updateStatus("Đang tải lên: " + filename);
                sendLine(out, Protocol.CODE_DATA_OPEN + " Ready for data");

                long totalWritten = offset;
                boolean interrupted = false;
                boolean tooLarge = false;
                try (Socket data = acceptData();
                     RandomAccessFile raf = new RandomAccessFile(partFile.toFile(), "rw")) {
                    data.setSoTimeout(DATA_IO_TIMEOUT_MS);
                    InputStream dataIn = data.getInputStream();
                    raf.seek(offset);
                    if (offset == 0L) {
                        raf.setLength(0L);
                    }
                    byte[] buf = new byte[Protocol.CHUNK_SIZE];
                    int n;
                    try {
                        while ((n = dataIn.read(buf)) != -1) {
                            if (totalWritten + n > expectedSize) {
                                tooLarge = true;
                                break;
                            }
                            raf.write(buf, 0, n);
                            totalWritten += n;
                        }
                    } catch (IOException readEx) {
                        interrupted = true;
                    }
                    raf.setLength(totalWritten);
                }

                if (tooLarge) {
                    Files.deleteIfExists(partFile);
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "UPLOAD", relPath,
                            totalWritten, expectedSize, offset, "FAILED", null, null));
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Dữ liệu vượt dung lượng đã khai báo");
                    return;
                }

                if (interrupted || totalWritten < expectedSize) {
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "UPLOAD", relPath,
                            totalWritten, expectedSize, offset, "PAUSED", null, null));
                    server.log("[" + currentUser.username() + "] STOR PAUSED " + targetVirtual + " (" + totalWritten + "/" + expectedSize + ")");
                    sendLine(out, "426 Transfer interrupted " + totalWritten);
                    return;
                }

                String actualSha = HashUtil.sha256File(partFile);
                if (!actualSha.equalsIgnoreCase(expectedSha)) {
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "UPLOAD", relPath,
                            totalWritten, expectedSize, offset, "HASH_MISMATCH", false, null));
                    server.log("[" + currentUser.username() + "] STOR HASH_MISMATCH " + targetVirtual);
                    sendLine(out, Protocol.CODE_HASH_MISMATCH + " Checksum mismatch " + actualSha);
                    return;
                }

                saveFileAndMeta(partFile, phys, new FileMetaRecord(relPath, expectedSize, actualSha, currentUser.username()));
                safeInsertLog(new TransferLogRecord(
                        currentUser.username(), "UPLOAD", relPath,
                        totalWritten, expectedSize, offset, "COMPLETED", true, null));
                server.log("[" + currentUser.username() + "] STOR OK " + targetVirtual + " (" + HashUtil.shortHash(actualSha) + ")");
                sendLine(out, Protocol.CODE_TRANSFER_DONE + " Transfer complete " + actualSha);
            } finally {
                lock.writeLock().unlock();
                updateStatus("Sẵn sàng");
            }
        } catch (NumberFormatException e) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Invalid filesize");
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        } finally {
            closePasv();
        }
    }

    private void handleRetr(String arg, BufferedWriter out) throws IOException {
        long offset = this.pendingOffset;
        this.pendingOffset = 0L;
        try {
            if (pasvSocket == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Use PASV first");
                return;
            }
            if (arg.isEmpty()) {
                sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
                return;
            }
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null || !Files.isRegularFile(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " File not found");
                return;
            }

            ReentrantReadWriteLock lock = server.getStorage().lockFor(phys);
            if (!lock.readLock().tryLock()) {
                sendLine(out, Protocol.CODE_FILE_BUSY + " File busy");
                return;
            }
            try {
                long fileSize = Files.size(phys);
                if (offset > fileSize) {
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Offset out of range");
                    return;
                }
                String relPath = server.getStorage().toMetadataRelativePath(phys);
                String lockedBy = lockedOwner(targetVirtual, phys);
                if (lockedBy != null) {
                    server.log("[" + currentUser.username() + "] RETR DENIED " + targetVirtual + " (tệp của " + lockedBy + ")");
                    sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied: tệp của " + lockedBy + ", cần admin cấp quyền tải");
                    return;
                }
                Optional<FileMetaRecord> meta = server.getDataStore().findFileMeta(relPath);
                // Luôn gửi mã gốc, kể cả khi dung lượng đã đổi, để Client phát hiện tệp bị sửa
                String sha256 = meta.map(FileMetaRecord::sha256).orElse(null);
                if (sha256 == null || sha256.length() != 64) {
                    sha256 = HashUtil.sha256File(phys);
                    // Người tải xuống không được trở thành chủ sở hữu tệp
                    String owner = meta.map(FileMetaRecord::uploadedBy).orElse(PLACED_ON_SERVER);
                    server.getDataStore().upsertFileMeta(new FileMetaRecord(relPath, fileSize, sha256, owner));
                }

                updateStatus("Đang tải xuống: " + phys.getFileName());
                sendLine(out, Protocol.CODE_DATA_OPEN + " " + fileSize + " " + sha256);

                long sentTotal = offset;
                boolean interrupted = false;
                try (Socket data = acceptData();
                     RandomAccessFile raf = new RandomAccessFile(phys.toFile(), "r")) {
                    data.setSoTimeout(DATA_IO_TIMEOUT_MS);
                    OutputStream dataOut = data.getOutputStream();
                    raf.seek(offset);
                    byte[] buf = new byte[Protocol.CHUNK_SIZE];
                    int n;
                    while ((n = raf.read(buf)) != -1) {
                        dataOut.write(buf, 0, n);
                        sentTotal += n;
                    }
                    dataOut.flush();
                } catch (IOException e) {
                    interrupted = true;
                }

                if (interrupted || sentTotal < fileSize) {
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "DOWNLOAD", relPath,
                            sentTotal, fileSize, offset, "PAUSED", null, null));
                    server.log("[" + currentUser.username() + "] RETR PAUSED " + targetVirtual + " (" + sentTotal + "/" + fileSize + ")");
                    sendLine(out, "426 Transfer interrupted " + sentTotal);
                } else if (!HashUtil.sha256File(phys).equalsIgnoreCase(sha256)) {
                    // Tệp trên máy chủ đã khác bản gốc; Client cũng tự tính và từ chối lưu
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "DOWNLOAD", relPath,
                            sentTotal, fileSize, offset, "HASH_MISMATCH", false, null));
                    server.log("[" + currentUser.username() + "] RETR HASH_MISMATCH " + targetVirtual);
                    sendLine(out, Protocol.CODE_HASH_MISMATCH + " Checksum mismatch");
                } else {
                    safeInsertLog(new TransferLogRecord(
                            currentUser.username(), "DOWNLOAD", relPath,
                            sentTotal, fileSize, offset, "COMPLETED", true, null));
                    server.log("[" + currentUser.username() + "] RETR OK " + targetVirtual + " (" + HashUtil.shortHash(sha256) + ")");
                    sendLine(out, Protocol.CODE_TRANSFER_DONE + " Transfer complete");
                }
            } finally {
                lock.readLock().unlock();
                updateStatus("Sẵn sàng");
            }
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        } finally {
            closePasv();
        }
    }

    private void handleHash(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null || !Files.isRegularFile(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " File not found");
                return;
            }
            long size = Files.size(phys);
            String sha = HashUtil.sha256File(phys);
            String relPath = server.getStorage().toMetadataRelativePath(phys);
            String stored = server.getDataStore().findFileMeta(relPath).map(FileMetaRecord::sha256).orElse(null);
            Boolean ok = stored == null ? null : stored.equalsIgnoreCase(sha);
            safeInsertLog(new TransferLogRecord(
                    currentUser.username(), "HASH_CHECK", relPath,
                    size, size, 0L, Boolean.FALSE.equals(ok) ? "HASH_MISMATCH" : "COMPLETED", ok, null));
            sendLine(out, Protocol.CODE_FILE_STATUS + " " + sha + " " + size + " " + (stored == null ? "-" : stored));
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void handleAbor(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Permission denied");
                return;
            }
            ReentrantReadWriteLock lock = server.getStorage().lockFor(phys);
            if (!lock.writeLock().tryLock()) {
                sendLine(out, Protocol.CODE_FILE_BUSY + " File busy");
                return;
            }
            try {
                Files.deleteIfExists(server.getStorage().partFileFor(phys, currentUser.username()));
            } finally {
                lock.writeLock().unlock();
            }
            server.log("[" + currentUser.username() + "] ABOR " + targetVirtual);
            sendLine(out, Protocol.CODE_PATH_OK + " Partial file removed");
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    /**
     * Lưu mã SHA-256 trước, thay tệp sau. Mất cơ sở dữ liệu thì tệp cũ còn nguyên; không thay được tệp
     * thì trả bản ghi về như cũ, để tệp và mã gốc luôn khớp nhau.
     */
    private void saveFileAndMeta(Path partFile, Path target, FileMetaRecord meta) throws IOException {
        Optional<FileMetaRecord> oldMeta = null;
        try {
            oldMeta = server.getDataStore().findFileMeta(meta.relativePath());
            server.getDataStore().upsertFileMeta(meta);
            server.getStorage().commitPartFile(partFile, target);
        } catch (IOException e) {
            restoreMeta(oldMeta, meta.relativePath());
            throw new IOException("Máy chủ chưa lưu được tệp, hãy tải lên lại (" + e.getMessage() + ")", e);
        }
    }

    /** Xóa mã SHA-256 trước, xóa tệp sau. Mất cơ sở dữ liệu thì tệp còn nguyên; không xóa được tệp thì trả lại mã cũ. */
    private void deleteFileAndMeta(Path file, String relPath) throws IOException {
        Optional<FileMetaRecord> oldMeta = null;
        try {
            oldMeta = server.getDataStore().findFileMeta(relPath);
            server.getDataStore().deleteFileMeta(relPath);
            Files.deleteIfExists(file);
        } catch (IOException e) {
            restoreMeta(oldMeta, relPath);
            throw new IOException("Máy chủ chưa xóa được tệp, hãy thử lại (" + e.getMessage() + ")", e);
        }
    }

    /** Đưa bản ghi về như trước khi sửa. oldMeta là null khi chưa đọc được bản ghi cũ, lúc đó chưa sửa gì. */
    private void restoreMeta(Optional<FileMetaRecord> oldMeta, String relPath) {
        try {
            if (oldMeta != null && oldMeta.isPresent()) {
                server.getDataStore().upsertFileMeta(oldMeta.get());
            } else if (oldMeta != null) {
                server.getDataStore().deleteFileMeta(relPath);
            }
        } catch (IOException restoreFailed) {
            server.log("Cảnh báo: không trả lại được thông tin cũ của " + relPath + " (" + restoreFailed.getMessage() + ")");
        }
    }

    /** Chỉ nhận kết nối dữ liệu từ đúng máy đang giữ đường lệnh; máy khác nối vào thì đóng và chờ tiếp. Mã hóa rồi mới trả về. */
    private Socket acceptData() throws IOException {
        long deadline = System.currentTimeMillis() + Protocol.PASV_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Socket data = pasvSocket.accept();
            if (data.getInetAddress().equals(controlSocket.getInetAddress())) {
                dataSocket = data;
                return Tls.serverSocket(data);
            }
            server.log("Từ chối kết nối dữ liệu lạ từ " + data.getInetAddress().getHostAddress() + " vào phiên của " + remoteIp);
            closeQuietly(data);
        }
        throw new SocketTimeoutException("Hết thời gian chờ kết nối dữ liệu");
    }

    /** Trong /shared, sinh viên chỉ được ghi đè hoặc xóa tệp do chính mình tải lên. */
    private boolean canModify(String virtualPath, String relPath) throws IOException {
        if (currentUser.isAdmin() || !server.getStorage().isInSharedBranch(virtualPath)) {
            return true;
        }
        return server.getDataStore().findFileMeta(relPath)
                .filter(m -> currentUser.username().equals(m.uploadedBy()))
                .isPresent();
    }

    /**
     * Trong /shared, sinh viên chỉ tải được tệp của mình, tệp của admin và tệp của người mà admin đã cấp quyền.
     * Trả về tên chủ tệp nếu bị chặn, null nếu tải được.
     */
    private String lockedOwner(String virtualPath, Path phys) throws IOException {
        if (currentUser.isAdmin() || !server.getStorage().isInSharedBranch(virtualPath)) {
            return null;
        }
        // Lấy tên thật trên ổ đĩa: gõ BAI.TXT cũng mở được bai.txt nhưng không được lách qua quyền của bai.txt
        String relPath = server.getStorage().toMetadataRelativePath(phys.toRealPath(LinkOption.NOFOLLOW_LINKS));
        String owner = server.getDataStore().findFileMeta(relPath).map(FileMetaRecord::uploadedBy).orElse(PLACED_ON_SERVER);
        String me = currentUser.username();
        if (owner.equals(PLACED_ON_SERVER) || owner.equals(me)
                || server.getDataStore().findUser(owner).filter(UserRecord::isAdmin).isPresent()) {
            return null;
        }
        return server.getDataStore().listPermissions().contains(new PermissionRecord(me, owner, true)) ? null : owner;
    }

    /** Đánh dấu tệp bị khóa trong danh sách. Chỉ để hiển thị; việc chặn nằm ở lockedOwner(). */
    private List<FileItem> markLocked(List<FileItem> items, Map<String, String> owners) throws IOException {
        String me = currentUser.username();
        Set<String> open = new HashSet<>(Set.of(PLACED_ON_SERVER, me));
        Set<String> asked = new HashSet<>();
        try {
            server.getDataStore().listUsers().stream().filter(UserRecord::isAdmin).forEach(u -> open.add(u.username()));
            for (PermissionRecord p : server.getDataStore().listPermissions()) {
                if (p.grantee().equals(me)) {
                    (p.granted() ? open : asked).add(p.owner());
                }
            }
        } catch (IOException e) {
            server.log("Cảnh báo: không đọc được quyền tải để liệt kê (" + e.getMessage() + ")");
        }
        Path dir = server.getStorage().toPhysicalPath(currentDir, me, false);
        return items.stream().map(i -> {
            String owner = i.directory() ? null : owners.get(server.getStorage().toMetadataRelativePath(dir.resolve(i.name())));
            return owner == null || open.contains(owner) ? i : new FileItem(false, i.name(), i.size(), i.lastModifiedEpochMs(),
                    i.sha256(), owner, asked.contains(owner) ? FileItem.WAITING : FileItem.LOCKED);
        }).toList();
    }

    private void handleAsk(String arg, BufferedWriter out) throws IOException {
        if (arg.isEmpty()) {
            sendLine(out, Protocol.CODE_BAD_ARGS + " Missing file name");
            return;
        }
        try {
            String targetVirtual = server.getStorage().resolveVirtualPath(currentDir, arg);
            Path phys = server.getStorage().toPhysicalPath(targetVirtual, currentUser.username(), currentUser.isAdmin());
            if (phys == null || !Files.isRegularFile(phys)) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " File not found");
                return;
            }
            String owner = lockedOwner(targetVirtual, phys);
            if (owner == null) {
                sendLine(out, Protocol.CODE_ACTION_FAILED + " Tệp này đã tải được, không cần xin quyền");
                return;
            }
            server.getDataStore().requestPermission(currentUser.username(), owner);
            server.permissionRequested(currentUser.username(), owner);
            sendLine(out, Protocol.CODE_OK + " Request sent for files of " + owner);
        } catch (SecurityException | IOException e) {
            sendLine(out, Protocol.CODE_ACTION_FAILED + " " + e.getMessage());
        }
    }

    private void safeInsertLog(TransferLogRecord record) {
        try {
            server.getDataStore().insertTransferLog(record);
        } catch (IOException e) {
            server.log("Cảnh báo: không ghi được transfer_logs (" + e.getMessage() + ")");
        }
    }

    private void updateStatus(String status) {
        String uname = currentUser == null ? "(chưa đăng nhập)" : currentUser.username();
        server.updateSession(new ClientSessionInfo(sessionId, remoteIp, uname, currentDir, status));
    }

    private void closePasv() {
        closeQuietly(pasvSocket);
        pasvSocket = null;
    }

    private static void closeQuietly(Closeable socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static BufferedWriter writer(Socket s) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
    }

    private static void sendLine(BufferedWriter out, String line) throws IOException {
        out.write(line);
        out.write("\r\n");
        out.flush();
    }
}
