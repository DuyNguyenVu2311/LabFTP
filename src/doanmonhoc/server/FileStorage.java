package doanmonhoc.server;

import doanmonhoc.common.FileItem;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;

/**
 * Quản lý tệp và thư mục trên máy chủ với đường dẫn ảo (/my, /shared, /),
 * chống thoát thư mục gốc và khóa đọc ghi theo từng tệp.
 */
public final class FileStorage {
    private final Path rootDir;
    private final ConcurrentHashMap<Path, ReentrantReadWriteLock> fileLocks = new ConcurrentHashMap<>();

    public FileStorage(Path rootDir) throws IOException {
        Path root = rootDir.toAbsolutePath().normalize();
        Files.createDirectories(root.resolve("shared"));
        Files.createDirectories(root.resolve("home"));
        this.rootDir = root.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    public Path getRootDir() {
        return rootDir;
    }

    public void ensureUserHome(String username) throws IOException {
        validateSegment(username);
        Files.createDirectories(rootDir.resolve("home").resolve(username));
    }

    /**
     * Chuẩn hóa đường dẫn ảo dựa trên thư mục hiện tại và đích người dùng nhập.
     * Chặn mọi ký tự điều khiển, ổ đĩa tuyệt đối hoặc thoát lên trên gốc ảo.
     */
    public String resolveVirtualPath(String currentVirtualDir, String target) {
        if (target == null || target.trim().isEmpty()) {
            return normalizeVirtual(currentVirtualDir);
        }
        String raw = target.trim().replace('\\', '/');
        if (raw.contains("\0") || raw.contains(":")) {
            throw new SecurityException("Đường dẫn chứa ký tự không hợp lệ");
        }
        String combined = raw.startsWith("/") ? raw : (normalizeVirtual(currentVirtualDir) + "/" + raw);
        String[] parts = combined.split("/");
        List<String> stack = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p)) {
                continue;
            }
            if ("..".equals(p)) {
                if (stack.isEmpty()) {
                    throw new SecurityException("Không được truy cập ra ngoài thư mục gốc");
                }
                stack.remove(stack.size() - 1);
            } else {
                validateName(p);
                stack.add(p);
            }
        }
        return stack.isEmpty() ? "/" : "/" + String.join("/", stack);
    }

    /**
     * Ánh xạ đường dẫn ảo sang đường dẫn thật trên ổ đĩa theo vai trò.
     * Trả null nếu là gốc ảo "/" của sinh viên (chỉ liệt kê 2 nhánh ảo my và shared).
     */
    public Path toPhysicalPath(String virtualPath, String username, boolean isAdmin) {
        String norm = normalizeVirtual(virtualPath);
        Path base;
        Path resolved;

        if (isAdmin) {
            base = rootDir;
            String rel = "/".equals(norm) ? "" : norm.substring(1);
            resolved = base.resolve(rel).normalize();
        } else {
            if ("/".equals(norm)) {
                return null;
            }
            if ("/my".equals(norm) || norm.startsWith("/my/")) {
                base = rootDir.resolve("home").resolve(username).normalize();
                String rel = "/my".equals(norm) ? "" : norm.substring("/my/".length());
                resolved = base.resolve(rel).normalize();
            } else if ("/shared".equals(norm) || norm.startsWith("/shared/")) {
                base = rootDir.resolve("shared").normalize();
                String rel = "/shared".equals(norm) ? "" : norm.substring("/shared/".length());
                resolved = base.resolve(rel).normalize();
            } else {
                throw new SecurityException("Không có quyền truy cập đường dẫn: " + norm);
            }
        }

        if (!resolved.startsWith(base)) {
            throw new SecurityException("Phát hiện truy cập vượt thư mục cho phép");
        }
        return resolved;
    }

    /**
     * Đường dẫn chuẩn tương đối so với rootDir để lưu vào bảng file_metadata.
     */
    public String toMetadataRelativePath(Path physicalPath) {
        Path norm = physicalPath.toAbsolutePath().normalize();
        try {
            // Windows coi "Nhom1" và "nhom1" là một, nên lấy tên thư mục đúng như trên ổ đĩa
            norm = norm.getParent().toRealPath(LinkOption.NOFOLLOW_LINKS).resolve(norm.getFileName());
        } catch (IOException parentNotCreated) {
            // Thư mục chưa có thì dùng tên như người dùng gõ
        }
        if (!norm.startsWith(rootDir)) {
            throw new SecurityException("Tệp nằm ngoài thư mục gốc phòng lab");
        }
        return rootDir.relativize(norm).toString().replace('\\', '/');
    }

    public List<FileItem> listVirtualDirectory(
            String virtualDir,
            String username,
            boolean isAdmin,
            Map<String, String> shaByRelPath
    ) throws IOException {
        String norm = normalizeVirtual(virtualDir);
        if (!isAdmin && "/".equals(norm)) {
            List<FileItem> rootItems = new ArrayList<>();
            rootItems.add(new FileItem(true, "my", 0L, 0L, ""));
            rootItems.add(new FileItem(true, "shared", 0L, 0L, ""));
            return rootItems;
        }
        Path phys = toPhysicalPath(norm, username, isAdmin);
        if (phys == null || !Files.isDirectory(phys)) {
            throw new IOException("Thư mục không tồn tại: " + norm);
        }
        List<FileItem> items = new ArrayList<>();
        try (Stream<Path> stream = Files.list(phys)) {
            stream.forEach(p -> {
                String name = p.getFileName().toString();
                if (name.endsWith(".part")) {
                    return;
                }
                boolean isDir = Files.isDirectory(p);
                long size = 0L;
                long mod = 0L;
                try {
                    size = isDir ? 0L : Files.size(p);
                    mod = Files.getLastModifiedTime(p).toMillis();
                } catch (IOException ignored) {
                    // Giữ giá trị mặc định 0 nếu không đọc được thuộc tính
                }
                String sha = "";
                if (!isDir && shaByRelPath != null) {
                    String rel = toMetadataRelativePath(p);
                    sha = shaByRelPath.getOrDefault(rel, "");
                }
                items.add(new FileItem(isDir, name, size, mod, sha));
            });
        }
        items.sort(Comparator.comparing(FileItem::directory).reversed()
                .thenComparing(FileItem::name, String.CASE_INSENSITIVE_ORDER));
        return items;
    }

    /** Mỗi người có tệp tạm riêng, ví dụ bai.txt.sv01.part, để không xóa nhầm phần tải dở của nhau. */
    public Path partFileFor(Path targetFile, String username) {
        return targetFile.resolveSibling(targetFile.getFileName() + "." + username + ".part");
    }

    public ReentrantReadWriteLock lockFor(Path physicalPath) {
        return fileLocks.computeIfAbsent(physicalPath.toAbsolutePath().normalize(), k -> new ReentrantReadWriteLock());
    }

    public void commitPartFile(Path partFile, Path targetFile) throws IOException {
        try {
            Files.move(partFile, targetFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(partFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public boolean isInSharedBranch(String virtualPath) {
        String norm = normalizeVirtual(virtualPath);
        return "/shared".equals(norm) || norm.startsWith("/shared/");
    }

    private static String normalizeVirtual(String path) {
        if (path == null || path.isEmpty() || "/".equals(path)) {
            return "/";
        }
        String clean = path.replace('\\', '/');
        if (!clean.startsWith("/")) {
            clean = "/" + clean;
        }
        while (clean.length() > 1 && clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    private static void validateName(String name) {
        String lower = name.toLowerCase();
        if (lower.matches(".*[<>:\"|?*\\p{Cntrl}].*") || lower.endsWith(".") || lower.endsWith(" ")) {
            throw new SecurityException("Tên không được chứa < > : \" | ? * hoặc kết thúc bằng dấu chấm, dấu cách");
        }
        if (lower.matches("(con|prn|aux|nul|com\\d|lpt\\d)(\\..*)?")) {
            throw new SecurityException("Tên này do Windows giữ riêng, hãy chọn tên khác");
        }
        if (lower.endsWith(".part")) {
            throw new SecurityException("Đuôi .part dành cho tệp đang tải dở, hãy đổi tên tệp");
        }
    }

    private static void validateSegment(String seg) {
        if (seg == null || seg.isEmpty() || seg.contains("/") || seg.contains("\\") || seg.contains("..")) {
            throw new SecurityException("Tên thư mục người dùng không hợp lệ");
        }
    }
}
