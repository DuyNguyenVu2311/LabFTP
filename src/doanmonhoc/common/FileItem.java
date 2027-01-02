package doanmonhoc.common;

import java.util.function.Predicate;

/**
 * Đại diện một tệp hoặc thư mục trong danh sách Local hoặc Remote.
 */
public record FileItem(
        boolean directory,
        String name,
        long size,
        long lastModifiedEpochMs,
        String sha256,
        /** Người tải lên, chỉ có khi tệp đang khóa với người xem. */
        String owner,
        /** Rỗng là tải được, nếu không thì là LOCKED hoặc WAITING. */
        String access
) {
    /** Tệp của người khác, chưa được cấp quyền tải. */
    public static final String LOCKED = "LOCKED";
    /** Như LOCKED, đã xin quyền và đang chờ admin duyệt. */
    public static final String WAITING = "WAITING";

    public FileItem(boolean directory, String name, long size, long lastModifiedEpochMs, String sha256) {
        this(directory, name, size, lastModifiedEpochMs, sha256, "", "");
    }

    /** Tên chưa ai dùng, giống Google Drive: bai.txt, bai(1).txt, bai(2).txt. Thư mục thì thêm số vào cuối tên. */
    public static String freeName(String name, boolean directory, Predicate<String> taken) {
        int dot = directory ? -1 : name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String free = name;
        for (int i = 1; taken.test(free); i++) {
            free = base + "(" + i + ")" + ext;
        }
        return free;
    }

    public String toProtocolLine() {
        String type = directory ? "DIR" : "FILE";
        String hash = sha256 == null ? "" : sha256;
        return type + "|" + name + "|" + size + "|" + lastModifiedEpochMs + "|" + hash + "|" + owner + "|" + access;
    }

    public static FileItem fromProtocolLine(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 5) {
            throw new IllegalArgumentException("Dòng LIST không hợp lệ: " + line);
        }
        boolean isDir = "DIR".equals(parts[0]);
        String name = parts[1];
        long size = Long.parseLong(parts[2]);
        long modified = Long.parseLong(parts[3]);
        String hash = parts[4];
        return parts.length < 7 ? new FileItem(isDir, name, size, modified, hash)
                : new FileItem(isDir, name, size, modified, hash, parts[5], parts[6]);
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format("%.1f MB", mb);
        }
        return String.format("%.2f GB", mb / 1024.0);
    }
}
