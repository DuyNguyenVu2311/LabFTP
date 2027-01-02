package doanmonhoc.db;

import doanmonhoc.common.MiniJson;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Triển khai DataStore kết nối 4 bảng users, file_metadata, download_permissions, transfer_logs trên Supabase.
 */
public final class SupabaseDataStore implements DataStore {
    private final SupabaseHttpClient client;

    public SupabaseDataStore(String supabaseUrl, String serviceRoleKey) {
        this.client = new SupabaseHttpClient(supabaseUrl, serviceRoleKey);
    }

    @Override
    public boolean ping() {
        try {
            client.get("/users?select=username&limit=1");
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public String getBackendName() {
        return "Supabase REST API";
    }

    @Override
    public Optional<UserRecord> findUser(String username) throws IOException {
        String q = "/users?select=*&username=eq."
                + SupabaseHttpClient.encodeParam(username) + "&limit=1";
        List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(mapUser(rows.get(0)));
    }

    @Override
    public List<UserRecord> listUsers() throws IOException {
        String q = "/users?select=*&order=username.asc";
        List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
        List<UserRecord> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            out.add(mapUser(r));
        }
        return out;
    }

    @Override
    public void createUser(UserRecord user) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", user.username());
        body.put("password_hash", user.passwordHash());
        body.put("role", user.role());
        body.put("home_subdir", user.homeSubdir());
        body.put("is_active", user.active());
        if (!user.email().isEmpty()) {
            body.put("email", user.email());
        }
        client.post("/users", MiniJson.stringify(body), "return=minimal");
    }

    @Override
    public void setUserActive(String username, boolean active) throws IOException {
        String q = "/users?username=eq." + SupabaseHttpClient.encodeParam(username);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("is_active", active);
        client.patch(q, MiniJson.stringify(body));
    }

    @Override
    public void setUserEmail(String username, String email) throws IOException {
        client.patch("/users?username=eq." + SupabaseHttpClient.encodeParam(username), MiniJson.stringify(Map.of("email", email)));
    }

    @Override
    public void upsertFileMeta(FileMetaRecord meta) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("relative_path", meta.relativePath());
        body.put("file_size", meta.fileSize());
        body.put("sha256", meta.sha256());
        body.put("uploaded_by", meta.uploadedBy());
        body.put("updated_at", Instant.now().toString());
        client.post(
                "/file_metadata?on_conflict=relative_path",
                MiniJson.stringify(body),
                "resolution=merge-duplicates,return=minimal"
        );
    }

    @Override
    public Optional<FileMetaRecord> findFileMeta(String relativePath) throws IOException {
        String q = "/file_metadata?select=relative_path,file_size,sha256,uploaded_by&relative_path=eq."
                + SupabaseHttpClient.encodeParam(relativePath) + "&limit=1";
        List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(mapMeta(rows.get(0)));
    }

    @Override
    public void deleteFileMeta(String relativePath) throws IOException {
        String q = "/file_metadata?relative_path=eq." + SupabaseHttpClient.encodeParam(relativePath);
        client.delete(q);
    }

    @Override
    public Map<String, String> listFileHashes() throws IOException {
        String q = "/file_metadata?select=relative_path,sha256";
        List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String path = MiniJson.asString(r, "relative_path");
            String sha = MiniJson.asString(r, "sha256");
            if (path != null && sha != null) {
                out.put(path, sha);
            }
        }
        return out;
    }

    /** Supabase chỉ trả tối đa 1000 dòng mỗi lần, nên đọc từng trang cho tới khi hết. */
    @Override
    public List<FileMetaRecord> listFileMetas() throws IOException {
        List<FileMetaRecord> out = new ArrayList<>();
        while (true) {
            String q = "/file_metadata?select=relative_path,file_size,sha256,uploaded_by&order=relative_path.asc&offset=" + out.size();
            List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
            if (rows.isEmpty()) {
                return out;
            }
            rows.forEach(r -> out.add(mapMeta(r)));
        }
    }

    @FunctionalInterface
    private interface Call {
        String run() throws IOException;
    }

    /** Project tạo trước khi có tính năng cấp quyền thì chưa có bảng này; đó không phải là mất mạng. */
    private static String permissionCall(Call call) throws IOException {
        try {
            return call.run();
        } catch (IOException e) {
            if (String.valueOf(e.getMessage()).startsWith("Supabase HTTP 404")) {
                throw new SupabaseHttpClient.RejectedException(
                        "Supabase chưa có bảng download_permissions, hãy chạy database/schema.sql trong SQL Editor");
            }
            throw e;
        }
    }

    @Override
    public List<PermissionRecord> listPermissions() throws IOException {
        List<PermissionRecord> out = new ArrayList<>();
        while (true) {
            String q = "/download_permissions?select=grantee,owner,granted&order=grantee.asc,owner.asc&offset=" + out.size();
            List<Map<String, Object>> rows = MiniJson.parseObjectArray(permissionCall(() -> client.get(q)));
            if (rows.isEmpty()) {
                return out;
            }
            rows.forEach(r -> out.add(new PermissionRecord(MiniJson.asString(r, "grantee"),
                    MiniJson.asString(r, "owner"), MiniJson.asBoolean(r, "granted", false))));
        }
    }

    @Override
    public void requestPermission(String grantee, String owner) throws IOException {
        writePermission(grantee, owner, false, "ignore-duplicates");
    }

    @Override
    public void setPermission(String grantee, String owner, boolean allowed) throws IOException {
        if (allowed) {
            writePermission(grantee, owner, true, "merge-duplicates");
            return;
        }
        permissionCall(() -> client.delete("/download_permissions?grantee=eq." + SupabaseHttpClient.encodeParam(grantee)
                + "&owner=eq." + SupabaseHttpClient.encodeParam(owner)));
    }

    private void writePermission(String grantee, String owner, boolean granted, String onDuplicate) throws IOException {
        String body = MiniJson.stringify(Map.of("grantee", grantee, "owner", owner, "granted", granted));
        permissionCall(() -> client.post("/download_permissions?on_conflict=grantee,owner", body,
                "resolution=" + onDuplicate + ",return=minimal"));
    }

    @Override
    public void insertTransferLog(TransferLogRecord log) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", log.username());
        body.put("action", log.action());
        body.put("file_path", log.filePath());
        body.put("bytes_transferred", log.bytesTransferred());
        body.put("total_bytes", log.totalBytes());
        body.put("resumed_from", log.resumedFrom());
        body.put("status", log.status());
        body.put("sha256_ok", log.sha256Ok());
        if (log.createdAt() != null) {
            body.put("created_at", log.createdAt()); // nhật ký gửi bù giữ đúng giờ truyền
        }
        client.post("/transfer_logs", MiniJson.stringify(body), "return=minimal");
    }

    @Override
    public List<TransferLogRecord> listTransferLogs(int limit) throws IOException {
        int safeLimit = limit <= 0 ? 100 : limit;
        String q = "/transfer_logs?select=username,action,file_path,bytes_transferred,total_bytes,resumed_from,status,sha256_ok,created_at&order=created_at.desc&limit="
                + safeLimit;
        List<Map<String, Object>> rows = MiniJson.parseObjectArray(client.get(q));
        List<TransferLogRecord> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Object okObj = r.get("sha256_ok");
            Boolean shaOk = okObj == null ? null : MiniJson.asBoolean(r, "sha256_ok", false);
            out.add(new TransferLogRecord(
                    MiniJson.asString(r, "username"),
                    MiniJson.asString(r, "action"),
                    MiniJson.asString(r, "file_path"),
                    MiniJson.asLong(r, "bytes_transferred", 0L),
                    MiniJson.asLong(r, "total_bytes", 0L),
                    MiniJson.asLong(r, "resumed_from", 0L),
                    MiniJson.asString(r, "status"),
                    shaOk,
                    MiniJson.asString(r, "created_at")
            ));
        }
        return out;
    }

    /** Đọc mọi cột, để project chưa thêm cột email vẫn đăng nhập được bằng mật khẩu. */
    private static UserRecord mapUser(Map<String, Object> r) {
        String email = MiniJson.asString(r, "email");
        return new UserRecord(
                MiniJson.asString(r, "username"),
                MiniJson.asString(r, "password_hash"),
                MiniJson.asString(r, "role"),
                MiniJson.asString(r, "home_subdir"),
                MiniJson.asBoolean(r, "is_active", true),
                email == null ? "" : email
        );
    }

    private static FileMetaRecord mapMeta(Map<String, Object> r) {
        return new FileMetaRecord(
                MiniJson.asString(r, "relative_path"),
                MiniJson.asLong(r, "file_size", 0L),
                MiniJson.asString(r, "sha256"),
                MiniJson.asString(r, "uploaded_by")
        );
    }
}
