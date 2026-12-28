package doanmonhoc.web;

import doanmonhoc.common.FileItem;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Đọc thư mục trên máy đang mở trang web, vì trình duyệt không cho trang tự đọc đường dẫn thật.
 */
final class LocalFiles {
    private static final Path HOME = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();

    private LocalFiles() {
    }

    static Path home() {
        return HOME;
    }

    /** Thư mục đứng trước, rồi xếp theo tên; bỏ qua tệp .part đang truyền dở. */
    static List<FileItem> list(Path dir) throws IOException {
        List<FileItem> items = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String name = p.getFileName().toString();
                if (name.endsWith(".part")) {
                    continue;
                }
                boolean isDir = Files.isDirectory(p);
                long size = 0L;
                try {
                    size = isDir ? 0L : Files.size(p);
                } catch (IOException ignored) {
                    // Tệp hệ thống bị khóa vẫn hiện tên, kích thước để 0
                }
                items.add(new FileItem(isDir, name, size, 0L, ""));
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IOException("Không mở được thư mục " + dir, e);
        }
        items.sort(Comparator.comparing(FileItem::directory).reversed()
                .thenComparing(FileItem::name, String.CASE_INSENSITIVE_ORDER));
        return items;
    }

    /** Dữ liệu cho hộp chọn thư mục: thư mục con, thư mục cha và các nơi hay dùng. */
    static Map<String, Object> folders(String rawDir) throws IOException {
        Path dir = rawDir == null || rawDir.isBlank() ? HOME : Path.of(rawDir.trim()).toAbsolutePath().normalize();
        List<Map<String, Object>> places = new ArrayList<>();
        for (Path p : List.of(HOME, HOME.resolve("Desktop"), HOME.resolve("Documents"), HOME.resolve("Downloads"))) {
            if (Files.isDirectory(p)) {
                places.add(Map.of("name", p.getFileName().toString(), "dir", p.toString()));
            }
        }
        for (File root : File.listRoots()) {
            places.add(Map.of("name", root.getPath(), "dir", root.getPath()));
        }
        Map<String, Object> out = new HashMap<>();
        out.put("dir", dir.toString());
        out.put("parent", dir.getParent() == null ? null : dir.getParent().toString());
        out.put("folders", list(dir).stream().filter(FileItem::directory).map(FileItem::name).toList());
        out.put("places", places);
        return out;
    }
}
