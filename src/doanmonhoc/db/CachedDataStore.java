package doanmonhoc.db;

import doanmonhoc.common.HashUtil;
import doanmonhoc.common.MiniJson;
import doanmonhoc.common.Tls;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Bọc ngoài Supabase để Server vẫn chạy khi mất Internet. Có mạng thì đọc, ghi thẳng Supabase và giữ một bản sao
 * trên ổ đĩa. Mất mạng thì dùng bản sao đó, ghi lại những thay đổi vào hàng chờ, có mạng lại thì gửi bù theo thứ tự.
 */
public final class CachedDataStore implements DataStore {
    private static final int SYNC_SECONDS = 30;
    private static final Map<String, DataStore> OPENED = new HashMap<>();

    private final DataStore remote;
    private final Path file;
    private final Object syncLock = new Object();
    // Các trường dưới đây được khóa bằng synchronized(this)
    private Map<String, UserRecord> users = new LinkedHashMap<>();
    private Map<String, FileMetaRecord> metas = new LinkedHashMap<>();
    /** FileMetaRecord là lưu, String là xóa đường dẫn đó, TransferLogRecord là thêm nhật ký. */
    private final List<Object> pending = new ArrayList<>();
    private List<TransferLogRecord> recentLogs = List.of();
    private List<PermissionRecord> permissions = List.of();
    /** Đã có bản sao đầy đủ. Chưa có thì không được trả lời thay Supabase. */
    private boolean synced;
    private volatile boolean offline;

    public CachedDataStore(DataStore remote, Path file) throws IOException {
        this.remote = remote;
        this.file = file;
        if (Files.exists(file)) {
            load();
        }
        offline = !pending.isEmpty();
    }

    /** Kho dùng cho Server thật: mỗi project Supabase một tệp lưu tạm, tự đồng bộ mỗi 30 giây. */
    public static synchronized DataStore open(String supabaseUrl, String key) {
        return OPENED.computeIfAbsent(supabaseUrl, url -> {
            DataStore supabase = new SupabaseDataStore(url, key);
            try {
                Path file = Tls.homeDir().resolve("cache-" + HashUtil.shortHash(HashUtil.sha256String(url)) + ".json");
                if (!lockForThisProcess(file)) {
                    return supabase; // một LabFTP khác trên máy này đang giữ tệp lưu tạm
                }
                CachedDataStore store = new CachedDataStore(supabase, file);
                ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "LabFTP-Sync");
                    t.setDaemon(true);
                    return t;
                });
                timer.scheduleWithFixedDelay(store::sync, 0, SYNC_SECONDS, TimeUnit.SECONDS);
                return store;
            } catch (IOException e) {
                System.err.println("Không dùng được bản lưu tạm, chỉ chạy khi có Internet: " + e.getMessage());
                return supabase;
            }
        });
    }

    private static boolean lockForThisProcess(Path file) throws IOException {
        // Không đóng channel: khóa được giữ tới khi chương trình tắt
        FileChannel channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock != null) {
                return true;
            }
        } catch (OverlappingFileLockException heldHere) {
            // Coi như không lấy được khóa
        }
        channel.close();
        return false;
    }

    /** Gửi bù hàng chờ rồi tải bản sao mới. Lỗi mạng thì để nguyên, lần sau làm tiếp. */
    public void sync() {
        synchronized (syncLock) {
            try {
                while (true) {
                    Object change;
                    synchronized (this) {
                        if (pending.isEmpty()) {
                            pull(); // giữ khóa để không có thay đổi mới chen vào giữa
                            offline = false;
                            return;
                        }
                        change = pending.get(0);
                    }
                    // shortcut: nếu mất mạng đúng lúc Supabase đã ghi mà chưa kịp trả lời thì một dòng lịch sử có thể bị lặp
                    push(change);
                    synchronized (this) {
                        pending.remove(0);
                        save();
                    }
                }
            } catch (IOException | RuntimeException stillDown) {
                offline = true;
            }
        }
    }

    private void push(Object change) throws IOException {
        try {
            if (change instanceof FileMetaRecord meta) {
                remote.upsertFileMeta(meta);
            } else if (change instanceof TransferLogRecord log) {
                remote.insertTransferLog(log);
            } else {
                remote.deleteFileMeta((String) change);
            }
        } catch (SupabaseHttpClient.RejectedException e) {
            // Gửi lại cũng bị từ chối, bỏ qua để không chặn các thay đổi phía sau
            System.err.println("Supabase từ chối một thay đổi lưu tạm: " + e.getMessage());
        }
    }

    private synchronized void pull() throws IOException {
        Map<String, UserRecord> newUsers = new LinkedHashMap<>();
        remote.listUsers().forEach(u -> newUsers.put(u.username(), u));
        Map<String, FileMetaRecord> newMetas = new LinkedHashMap<>();
        remote.listFileMetas().forEach(m -> newMetas.put(m.relativePath(), m));
        List<PermissionRecord> newPermissions;
        try {
            newPermissions = remote.listPermissions();
        } catch (SupabaseHttpClient.RejectedException noTable) {
            newPermissions = List.of(); // thiếu bảng này thì chỉ mất phần cấp quyền, các phần khác vẫn chạy
        }
        recentLogs = remote.listTransferLogs(100);
        boolean changed = !synced || !newUsers.equals(users) || !newMetas.equals(metas) || !newPermissions.equals(permissions);
        permissions = newPermissions;
        users = newUsers;
        metas = newMetas;
        synced = true;
        if (changed) {
            saveQuietly();
        }
    }

    @FunctionalInterface
    private interface Call<T> {
        T run() throws IOException;
    }

    /** Có mạng thì hỏi Supabase, không thì lấy bản sao. */
    private <T> T read(Call<T> online, Call<T> cached) throws IOException {
        if (!offline) {
            try {
                return online.run();
            } catch (SupabaseHttpClient.RejectedException e) {
                throw e;
            } catch (IOException e) {
                offline = true;
            }
        }
        synchronized (this) {
            requireCopy();
            return cached.run();
        }
    }

    private void requireCopy() throws IOException {
        if (!synced) {
            throw new IOException("Máy chủ đang mất Internet và chưa từng lưu tạm dữ liệu Supabase");
        }
    }

    /** Ghi thông tin tệp: lên Supabase nếu được, không thì vào hàng chờ. Bản sao luôn được sửa theo. */
    private synchronized void writeMeta(Object change, Runnable updateCopy) throws IOException {
        if (!offline) {
            try {
                if (change instanceof FileMetaRecord meta) {
                    remote.upsertFileMeta(meta);
                } else {
                    remote.deleteFileMeta((String) change);
                }
                updateCopy.run();
                saveQuietly();
                return;
            } catch (SupabaseHttpClient.RejectedException e) {
                throw e;
            } catch (IOException e) {
                offline = true;
            }
        }
        requireCopy();
        updateCopy.run();
        pending.add(change);
        save();
    }

    @Override
    public boolean ping() {
        if (offline) {
            sync();
        } else if (!remote.ping()) {
            offline = true;
        }
        return !offline;
    }

    @Override
    public String getBackendName() {
        return remote.getBackendName() + ", có lưu tạm tại máy chủ";
    }

    @Override
    public Optional<UserRecord> findUser(String username) throws IOException {
        return read(() -> remote.findUser(username), () -> Optional.ofNullable(users.get(username)));
    }

    @Override
    public List<UserRecord> listUsers() throws IOException {
        return read(remote::listUsers, () -> users.values().stream().sorted(Comparator.comparing(UserRecord::username)).toList());
    }

    @Override
    public synchronized void createUser(UserRecord user) throws IOException {
        onlineOnly(() -> {
            remote.createUser(user);
            return null;
        });
        users.put(user.username(), user);
        saveQuietly();
    }

    @Override
    public synchronized void setUserActive(String username, boolean active) throws IOException {
        onlineOnly(() -> {
            remote.setUserActive(username, active);
            return null;
        });
        users.computeIfPresent(username, (k, u) -> u.withActive(active));
        saveQuietly();
    }

    @Override
    public synchronized void setUserEmail(String username, String email) throws IOException {
        onlineOnly(() -> {
            remote.setUserEmail(username, email);
            return null;
        });
        users.computeIfPresent(username, (k, u) -> u.withEmail(email));
        saveQuietly();
    }

    private void onlineOnly(Call<Void> call) throws IOException {
        if (!offline) {
            try {
                call.run();
                return;
            } catch (SupabaseHttpClient.RejectedException e) {
                throw e;
            } catch (IOException e) {
                offline = true;
            }
        }
        throw new IOException("Máy chủ đang mất Internet nên chưa sửa được tài khoản và quyền tải, hãy thử lại khi có mạng");
    }

    @Override
    public void upsertFileMeta(FileMetaRecord meta) throws IOException {
        writeMeta(meta, () -> metas.put(meta.relativePath(), meta));
    }

    @Override
    public Optional<FileMetaRecord> findFileMeta(String relativePath) throws IOException {
        return read(() -> remote.findFileMeta(relativePath), () -> Optional.ofNullable(metas.get(relativePath)));
    }

    @Override
    public void deleteFileMeta(String relativePath) throws IOException {
        writeMeta(relativePath, () -> metas.remove(relativePath));
    }

    @Override
    public Map<String, String> listFileHashes() throws IOException {
        return read(remote::listFileHashes, () -> {
            Map<String, String> out = new LinkedHashMap<>();
            metas.values().forEach(m -> out.put(m.relativePath(), m.sha256()));
            return out;
        });
    }

    @Override
    public List<FileMetaRecord> listFileMetas() throws IOException {
        return read(remote::listFileMetas, () -> List.copyOf(metas.values()));
    }

    @Override
    public List<PermissionRecord> listPermissions() throws IOException {
        return read(remote::listPermissions, () -> permissions);
    }

    @Override
    public synchronized void requestPermission(String grantee, String owner) throws IOException {
        onlineOnly(() -> {
            remote.requestPermission(grantee, owner);
            return null;
        });
        if (permissions.stream().noneMatch(p -> p.grantee().equals(grantee) && p.owner().equals(owner))) {
            replacePermission(grantee, owner, new PermissionRecord(grantee, owner, false));
        }
    }

    @Override
    public synchronized void setPermission(String grantee, String owner, boolean allowed) throws IOException {
        onlineOnly(() -> {
            remote.setPermission(grantee, owner, allowed);
            return null;
        });
        replacePermission(grantee, owner, allowed ? new PermissionRecord(grantee, owner, true) : null);
    }

    private void replacePermission(String grantee, String owner, PermissionRecord now) {
        List<PermissionRecord> copy = new ArrayList<>(permissions);
        copy.removeIf(p -> p.grantee().equals(grantee) && p.owner().equals(owner));
        if (now != null) {
            copy.add(now);
        }
        permissions = List.copyOf(copy);
        saveQuietly();
    }

    @Override
    public void insertTransferLog(TransferLogRecord log) throws IOException {
        if (!offline) {
            try {
                remote.insertTransferLog(log);
                return;
            } catch (SupabaseHttpClient.RejectedException e) {
                throw e;
            } catch (IOException e) {
                offline = true;
            }
        }
        synchronized (this) {
            pending.add(new TransferLogRecord(log.username(), log.action(), log.filePath(), log.bytesTransferred(),
                    log.totalBytes(), log.resumedFrom(), log.status(), log.sha256Ok(), Instant.now().toString()));
            save();
        }
    }

    /** Lúc mất mạng: các dòng đang chờ gửi, rồi tới những dòng đọc được lần gần nhất. */
    @Override
    public List<TransferLogRecord> listTransferLogs(int limit) throws IOException {
        return read(() -> remote.listTransferLogs(limit), () -> {
            List<TransferLogRecord> out = new ArrayList<>();
            pending.forEach(p -> {
                if (p instanceof TransferLogRecord log) {
                    out.add(0, log);
                }
            });
            out.addAll(recentLogs);
            return limit > 0 && out.size() > limit ? out.subList(0, limit) : out;
        });
    }

    /** Dữ liệu đã nằm trên Supabase rồi, nên ghi bản sao lỗi (đầy ổ đĩa) không được làm hỏng lần truyền. */
    private void saveQuietly() {
        try {
            save();
        } catch (IOException e) {
            System.err.println("Không ghi được bản lưu tạm: " + e.getMessage());
        }
    }

    private synchronized void save() throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("synced", synced);
        root.put("users", users.values().stream().map(u -> Map.<String, Object>of("username", u.username(),
                "hash", u.passwordHash(), "role", u.role(), "home", u.homeSubdir(), "active", u.active(), "email", u.email())).toList());
        root.put("metas", metas.values().stream().map(CachedDataStore::toJson).toList());
        root.put("permissions", permissions.stream().map(p -> Map.<String, Object>of("grantee", p.grantee(),
                "owner", p.owner(), "granted", p.granted())).toList());
        root.put("pending", pending.stream().map(CachedDataStore::toJson).toList());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, MiniJson.stringify(root));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Map<String, Object> toJson(Object change) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (change instanceof FileMetaRecord meta) {
            m.put("type", "meta");
            m.put("path", meta.relativePath());
            m.put("size", meta.fileSize());
            m.put("sha", meta.sha256());
            m.put("by", meta.uploadedBy());
        } else if (change instanceof TransferLogRecord log) {
            m.put("type", "log");
            m.put("user", log.username());
            m.put("action", log.action());
            m.put("path", log.filePath());
            m.put("bytes", log.bytesTransferred());
            m.put("total", log.totalBytes());
            m.put("resumed", log.resumedFrom());
            m.put("status", log.status());
            m.put("ok", log.sha256Ok());
            m.put("at", log.createdAt());
        } else {
            m.put("type", "delete");
            m.put("path", change);
        }
        return m;
    }

    private static Object fromJson(Map<String, Object> m) {
        String path = MiniJson.asString(m, "path");
        return switch (MiniJson.asString(m, "type")) {
            case "meta" -> new FileMetaRecord(path, MiniJson.asLong(m, "size", 0L), MiniJson.asString(m, "sha"), MiniJson.asString(m, "by"));
            case "log" -> new TransferLogRecord(MiniJson.asString(m, "user"), MiniJson.asString(m, "action"), path,
                    MiniJson.asLong(m, "bytes", 0L), MiniJson.asLong(m, "total", 0L), MiniJson.asLong(m, "resumed", 0L),
                    MiniJson.asString(m, "status"), (Boolean) m.get("ok"), MiniJson.asString(m, "at"));
            default -> path;
        };
    }

    @SuppressWarnings("unchecked")
    private void load() throws IOException {
        try {
            Map<String, Object> root = (Map<String, Object>) MiniJson.parse(Files.readString(file));
            for (Object o : (List<Object>) root.get("users")) {
                Map<String, Object> u = (Map<String, Object>) o;
                String name = MiniJson.asString(u, "username");
                String email = MiniJson.asString(u, "email"); // bản lưu tạm cũ chưa có mục này
                users.put(name, new UserRecord(name, MiniJson.asString(u, "hash"), MiniJson.asString(u, "role"),
                        MiniJson.asString(u, "home"), MiniJson.asBoolean(u, "active", false), email == null ? "" : email));
            }
            for (Object o : (List<Object>) root.get("metas")) {
                FileMetaRecord meta = (FileMetaRecord) fromJson((Map<String, Object>) o);
                metas.put(meta.relativePath(), meta);
            }
            List<PermissionRecord> saved = new ArrayList<>();
            for (Object o : (List<Object>) root.getOrDefault("permissions", List.of())) { // bản lưu tạm cũ chưa có mục này
                Map<String, Object> p = (Map<String, Object>) o;
                saved.add(new PermissionRecord(MiniJson.asString(p, "grantee"), MiniJson.asString(p, "owner"),
                        MiniJson.asBoolean(p, "granted", false)));
            }
            permissions = List.copyOf(saved);
            for (Object o : (List<Object>) root.get("pending")) {
                pending.add(fromJson((Map<String, Object>) o));
            }
            synced = MiniJson.asBoolean(root, "synced", false);
        } catch (RuntimeException e) {
            throw new IOException("Tệp lưu tạm bị hỏng: " + file, e);
        }
    }
}
