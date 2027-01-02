package doanmonhoc.web;

import doanmonhoc.client.TransferProgress;
import doanmonhoc.common.FileItem;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Một lượt tải lên hoặc tải xuống. Luồng truyền ghi, luồng trả lời trang web đọc.
 */
class Transfer implements TransferProgress {
    final boolean upload;
    final String name;
    final Path localFile;
    final String remoteDir;
    final AtomicBoolean pause = new AtomicBoolean();
    final AtomicBoolean cancel = new AtomicBoolean();
    private boolean running;
    private boolean canResume;
    private long percent;
    private long done;
    private long total;
    private long speed;
    /** false khi còn đang tính SHA-256 hoặc chờ Server trả lời, chưa có byte nào chạy trên kênh dữ liệu. */
    private boolean sending;
    private long lastMoveMs;
    /** Phần trăm SHA-256 đã tính trước khi gửi, -1 khi không tính. */
    private long hashPercent = -1L;
    private String stats = "";
    private String text = "";
    private String level = "";

    Transfer(boolean upload, String name, Path localFile, String remoteDir) {
        this.upload = upload;
        this.name = name;
        this.localFile = localFile;
        this.remoteDir = remoteDir;
    }

    /** Tên tệp ở nơi nhận; khác tên gốc khi người dùng chọn giữ cả hai tệp. */
    String savedName() {
        return upload ? name : localFile.getFileName().toString();
    }

    synchronized boolean isRunning() {
        return running;
    }

    synchronized boolean canResume() {
        return canResume;
    }

    synchronized void begin() {
        pause.set(false);
        cancel.set(false);
        running = true;
        canResume = false;
        sending = false;
        hashPercent = -1L;
        say(upload ? "Đang truyền và tính SHA-256..." : "Đang tải xuống...", "");
    }

    synchronized void end(boolean canResume, String text, String level) {
        running = false;
        this.canResume = canResume;
        if ("ok".equals(level)) {
            percent = 100;
        }
        say(text, level);
    }

    synchronized void say(String text, String level) {
        this.text = text;
        this.level = level;
    }

    @Override
    public synchronized void onHashing(long hashed, long total) {
        hashPercent = total <= 0 ? 100 : hashed * 100 / total;
    }

    @Override
    public void onProgress(long done, long total, long bytesPerSecond, long from) {
        progress(done, total, bytesPerSecond, from);
    }

    synchronized void progress(long done, long total, long bytesPerSecond, long from) {
        this.done = done;
        this.total = total;
        speed = bytesPerSecond;
        sending = true;
        lastMoveMs = System.currentTimeMillis();
        percent = total <= 0 ? 100 : Math.min(100, done * 100 / total);
        stats = FileItem.formatSize(done) + " / " + FileItem.formatSize(total) + " (" + percent + "%) | "
                + FileItem.formatSize(bytesPerSecond) + "/s" + (from > 0 ? " | REST " + from : "");
    }

    synchronized Map<String, Object> state() {
        Map<String, Object> out = new HashMap<>(Map.of("upload", upload, "name", name, "running", running,
                "canResume", canResume, "percent", percent, "stats", stats, "text", text, "level", level));
        out.put("saved", savedName());
        out.put("done", done);
        out.put("total", total);
        out.put("speed", speed);
        out.put("sending", sending);
        out.put("hashPercent", hashPercent);
        // Đang gửi mà lâu không có byte nào đi: trang báo đang chờ mạng, không đợi tới lúc hết giờ 30 giây
        out.put("idleMs", running && sending ? System.currentTimeMillis() - lastMoveMs : 0L);
        return out;
    }
}
