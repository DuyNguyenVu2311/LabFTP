package doanmonhoc.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nhật ký cho trang web: trang gửi số dòng đã có, chỉ nhận về các dòng mới.
 */
final class LineLog {
    private static final int MAX_LINES = 500;
    private final List<String> lines = new ArrayList<>();
    private long dropped;

    synchronized void add(String line) {
        lines.add(line);
        if (lines.size() > MAX_LINES) {
            lines.remove(0);
            dropped++;
        }
    }

    synchronized Map<String, Object> since(long from) {
        int start = (int) Math.max(0, Math.min(from - dropped, lines.size()));
        return Map.of("log", List.copyOf(lines.subList(start, lines.size())), "logNext", dropped + lines.size());
    }
}
