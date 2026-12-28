package doanmonhoc.db;

public record TransferLogRecord(
        String username,
        String action,
        String filePath,
        long bytesTransferred,
        long totalBytes,
        long resumedFrom,
        String status,
        Boolean sha256Ok,
        String createdAt
) {
}
