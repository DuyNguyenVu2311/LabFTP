package doanmonhoc.client;

/**
 * Callback cập nhật tiến độ truyền tệp và nhật ký giao thức cho giao diện Client.
 */
public interface TransferProgress {
    void onProgress(long transferredBytes, long totalBytes, long bytesPerSecond, long resumedFrom);

    /** Đang tính SHA-256 trên máy này trước khi gửi, chưa có byte nào đi. */
    default void onHashing(long hashedBytes, long totalBytes) {
    }

    default void onProtocolLog(String direction, String line) {
    }
}
