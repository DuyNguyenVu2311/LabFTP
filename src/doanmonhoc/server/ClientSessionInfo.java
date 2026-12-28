package doanmonhoc.server;

import java.util.List;

public record ClientSessionInfo(
        String sessionId,
        String remoteIp,
        String username,
        String currentDir,
        String status
) {
    public interface ServerListener {
        void onLog(String message);

        void onSessionsChanged(List<ClientSessionInfo> sessions);

        /** Có sinh viên vừa xin quyền tải tệp của người khác. */
        default void onPermissionRequested() {
        }
    }
}
