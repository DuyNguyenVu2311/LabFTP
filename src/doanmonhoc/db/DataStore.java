package doanmonhoc.db;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Giao diện lưu trữ dữ liệu quản lý (users, file_metadata, download_permissions, transfer_logs).
 */
public interface DataStore {
    boolean ping();

    String getBackendName();

    Optional<UserRecord> findUser(String username) throws IOException;

    List<UserRecord> listUsers() throws IOException;

    void createUser(UserRecord user) throws IOException;

    void setUserActive(String username, boolean active) throws IOException;

    /** email rỗng là tắt xác thực hai lớp của tài khoản này. */
    void setUserEmail(String username, String email) throws IOException;

    void upsertFileMeta(FileMetaRecord meta) throws IOException;

    Optional<FileMetaRecord> findFileMeta(String relativePath) throws IOException;

    void deleteFileMeta(String relativePath) throws IOException;

    Map<String, String> listFileHashes() throws IOException;

    List<FileMetaRecord> listFileMetas() throws IOException;

    List<PermissionRecord> listPermissions() throws IOException;

    /** Sinh viên xin quyền. Đã xin hoặc đã được cấp rồi thì giữ nguyên. */
    void requestPermission(String grantee, String owner) throws IOException;

    /** Admin cấp quyền, hoặc xóa quyền và yêu cầu đang chờ. */
    void setPermission(String grantee, String owner, boolean allowed) throws IOException;

    void insertTransferLog(TransferLogRecord log) throws IOException;

    List<TransferLogRecord> listTransferLogs(int limit) throws IOException;
}
