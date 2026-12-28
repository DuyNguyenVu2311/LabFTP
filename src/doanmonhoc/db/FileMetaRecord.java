package doanmonhoc.db;

public record FileMetaRecord(
        String relativePath,
        long fileSize,
        String sha256,
        String uploadedBy
) {
}
