package doanmonhoc.db;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Kho lưu trữ trong bộ nhớ dùng cho kiểm thử tự động hoặc khi chưa cấu hình Supabase.
 */
public final class InMemoryDataStore implements DataStore {
    private final ConcurrentHashMap<String, UserRecord> users = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FileMetaRecord> metas = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PermissionRecord> permissions = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<TransferLogRecord> logs = new CopyOnWriteArrayList<>();

    public InMemoryDataStore() {
        // Tài khoản mẫu khớp database/schema.sql (admin/admin123, sv01/123456, sv02/123456)
        users.put("admin", new UserRecord(
                "admin",
                "pbkdf2_sha256:65536:101112131415161718191a1b1c1d1e1f:b98f2969139ae6d687e3b64631004636c4ff9dbfe6129c01dc0f71bb9eb0dc19",
                "admin",
                "",
                true));
        users.put("sv01", new UserRecord(
                "sv01",
                "pbkdf2_sha256:65536:202122232425262728292a2b2c2d2e2f:5380b18145bb93c92183d53666379e5145838cdef56aa2d35fa892dc1b8bde1e",
                "student",
                "home/sv01",
                true));
        users.put("sv02", new UserRecord(
                "sv02",
                "pbkdf2_sha256:65536:303132333435363738393a3b3c3d3e3f:f64275bf0d853b333077e00cdef88a5e16ffcd5f61a0d50dc0ca2409e7f02055",
                "student",
                "home/sv02",
                true));
    }

    @Override
    public boolean ping() {
        return true;
    }

    @Override
    public String getBackendName() {
        return "Bộ nhớ cục bộ (chưa cấu hình Supabase)";
    }

    @Override
    public Optional<UserRecord> findUser(String username) {
        return Optional.ofNullable(users.get(username));
    }

    @Override
    public List<UserRecord> listUsers() {
        List<UserRecord> out = new ArrayList<>(users.values());
        out.sort(Comparator.comparing(UserRecord::username));
        return out;
    }

    @Override
    public void createUser(UserRecord user) throws IOException {
        if (users.putIfAbsent(user.username(), user) != null) {
            throw new IOException("Tài khoản đã tồn tại: " + user.username());
        }
    }

    @Override
    public void setUserActive(String username, boolean active) throws IOException {
        UserRecord old = users.get(username);
        if (old == null) {
            throw new IOException("Không tìm thấy tài khoản: " + username);
        }
        users.put(username, old.withActive(active));
    }

    @Override
    public void setUserEmail(String username, String email) throws IOException {
        if (users.computeIfPresent(username, (k, u) -> u.withEmail(email)) == null) {
            throw new IOException("Không tìm thấy tài khoản: " + username);
        }
    }

    @Override
    public void upsertFileMeta(FileMetaRecord meta) {
        metas.put(meta.relativePath(), meta);
    }

    @Override
    public Optional<FileMetaRecord> findFileMeta(String relativePath) {
        return Optional.ofNullable(metas.get(relativePath));
    }

    @Override
    public void deleteFileMeta(String relativePath) {
        metas.remove(relativePath);
    }

    @Override
    public Map<String, String> listFileHashes() {
        Map<String, String> out = new LinkedHashMap<>();
        for (FileMetaRecord m : metas.values()) {
            out.put(m.relativePath(), m.sha256());
        }
        return out;
    }

    @Override
    public List<FileMetaRecord> listFileMetas() {
        return new ArrayList<>(metas.values());
    }

    @Override
    public List<PermissionRecord> listPermissions() {
        return new ArrayList<>(permissions.values());
    }

    @Override
    public void requestPermission(String grantee, String owner) {
        permissions.putIfAbsent(grantee + "|" + owner, new PermissionRecord(grantee, owner, false));
    }

    @Override
    public void setPermission(String grantee, String owner, boolean allowed) {
        if (allowed) {
            permissions.put(grantee + "|" + owner, new PermissionRecord(grantee, owner, true));
        } else {
            permissions.remove(grantee + "|" + owner);
        }
    }

    @Override
    public void insertTransferLog(TransferLogRecord log) {
        String ts = (log.createdAt() == null || log.createdAt().isEmpty())
                ? Instant.now().toString()
                : log.createdAt();
        logs.add(new TransferLogRecord(
                log.username(), log.action(), log.filePath(),
                log.bytesTransferred(), log.totalBytes(), log.resumedFrom(),
                log.status(), log.sha256Ok(), ts));
    }

    @Override
    public List<TransferLogRecord> listTransferLogs(int limit) {
        List<TransferLogRecord> copy = new ArrayList<>(logs);
        Collections.reverse(copy);
        if (limit > 0 && copy.size() > limit) {
            return copy.subList(0, limit);
        }
        return copy;
    }
}
