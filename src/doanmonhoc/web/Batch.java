package doanmonhoc.web;

import doanmonhoc.client.FtpClientCore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nhiều tệp hoặc cả thư mục, truyền song song trên vài kết nối FTP. Trang web thấy nó như một lượt truyền:
 * số byte và tốc độ là tổng của mọi tệp. Các luồng truyền cùng lấy việc từ danh sách này.
 */
final class Batch extends Transfer {
    static final int PARALLEL = 3;
    // shortcut: đọc hết danh sách vào bộ nhớ trước khi truyền; cần nhiều hơn thì vừa duyệt thư mục vừa truyền
    static final int MAX_ENTRIES = 2000;
    private static final int SHOWN_FAILURES = 20;

    private enum Step {
        WAITING, RUNNING, DONE, FAILED
    }

    static final class Item {
        /** Đường dẫn tính từ thư mục đang mở, ví dụ BaiTap/anh/1.png. */
        final String name;
        final Path file;
        final long size;
        private Step step = Step.WAITING;
        /** Đã truyền dở ít nhất một lần, nên có thể còn tệp .part. */
        private boolean started;
        private boolean resume;
        private long done;
        /** Số byte tính tốc độ gần nhất, -1 khi lần truyền này chưa có byte nào. */
        private long counted;
        private String error = "";

        Item(String name, Path file, long size) {
            this.name = name;
            this.file = file;
            this.size = size;
        }

        boolean resume() {
            return resume;
        }
    }

    final List<String> roots;
    /** Mục trùng tên mà người dùng chọn giữ cả hai: tên gốc sang tên mới ở nơi nhận. */
    private final Map<String, String> renamed;
    private List<Item> items = List.of();
    private boolean listed;
    private IOException fatal;
    private long doneBytes;
    private long totalBytes;
    private long movedBytes;
    private long beginNs;

    Batch(boolean upload, List<String> roots, Map<String, String> renamed, Path localDir, String remoteDir) {
        super(upload, roots.size() == 1 ? renamed.getOrDefault(roots.get(0), roots.get(0)) : roots.size() + " mục", localDir, remoteDir);
        this.roots = roots;
        this.renamed = renamed;
    }

    /** Đổi tên mục đứng đầu đường dẫn, ví dụ BaiTap/anh/1.png thành BaiTap(1)/anh/1.png. */
    String savedPath(String path) {
        int slash = path.indexOf('/');
        String root = slash < 0 ? path : path.substring(0, slash);
        return renamed.getOrDefault(root, root) + (slash < 0 ? "" : path.substring(slash));
    }

    @Override
    String savedName() {
        return name;
    }

    @Override
    synchronized void begin() {
        super.begin();
        say("Đang đọc danh sách tệp...", "");
        fatal = null;
        movedBytes = 0L;
        beginNs = System.nanoTime();
        for (Item it : items) {
            if (it.step == Step.FAILED) {
                it.step = Step.WAITING;
            }
        }
    }

    synchronized boolean isListed() {
        return listed;
    }

    synchronized void setItems(List<Item> found) {
        items = List.copyOf(found);
        totalBytes = items.stream().mapToLong(i -> i.size).sum();
        listed = true;
    }

    synchronized int count() {
        return items.size();
    }

    private int count(Step step) {
        return (int) items.stream().filter(i -> i.step == step).count();
    }

    synchronized int waiting() {
        return count(Step.WAITING);
    }

    /** Tệp kế tiếp cần truyền, null khi hết việc hoặc phải dừng. */
    synchronized Item next() {
        if (pause.get() || cancel.get() || fatal != null) {
            return null;
        }
        for (Item it : items) {
            if (it.step == Step.WAITING) {
                it.step = Step.RUNNING;
                it.resume = it.started;
                it.started = true;
                it.counted = -1L;
                return it;
            }
        }
        return null;
    }

    synchronized void progress(Item it, long done, long from) {
        movedBytes += done - (it.counted < 0 ? from : it.counted);
        it.counted = done;
        setDone(it, done);
        long ms = Math.max(1L, (System.nanoTime() - beginNs) / 1_000_000L);
        progress(doneBytes, totalBytes, movedBytes * 1000L / ms, 0L);
    }

    private void setDone(Item it, long done) {
        doneBytes += done - it.done;
        it.done = done;
    }

    /** Truyền xong, hoặc dừng giữa chừng vì người dùng bấm Tạm dừng, Hủy. */
    synchronized void finished(Item it, FtpClientCore.TransferResult res) {
        it.step = res.completed() ? Step.DONE : Step.WAITING;
        if (res.completed()) {
            setDone(it, it.size);
        }
    }

    synchronized void failed(Item it, String reason) {
        it.step = Step.FAILED;
        it.error = reason;
        setDone(it, 0L);
    }

    /** Lỗi làm mọi tệp còn lại cũng không truyền được, ví dụ mất mạng: dừng cả lượt, tệp này để truyền tiếp sau. */
    synchronized void stop(Item it, IOException reason) {
        if (it != null) {
            it.step = Step.WAITING;
        }
        if (fatal == null) {
            fatal = reason;
        }
    }

    synchronized IOException fatal() {
        return fatal;
    }

    /** Các tệp có thể còn để lại .part. */
    synchronized List<Item> unfinished() {
        return items.stream().filter(i -> i.started && i.step != Step.DONE).toList();
    }

    synchronized void finish() {
        int done = count(Step.DONE);
        int failed = count(Step.FAILED);
        if (done == items.size()) {
            end(false, items.isEmpty() ? "Thư mục trống, đã tạo thư mục"
                    : "Đã truyền xong " + done + " tệp, SHA-256 của mọi tệp đều khớp", "ok");
        } else if (cancel.get()) {
            end(false, "Đã hủy" + (done > 0 ? ", " + done + " tệp truyền xong trước đó được giữ lại" : ""), "");
        } else if (failed > 0 && failed + done == items.size()) {
            end(true, "Xong " + done + "/" + items.size() + " tệp, " + failed + " tệp lỗi. Bấm Tiếp tục để thử lại các tệp lỗi", "error");
        } else {
            end(true, "Tạm dừng, đã xong " + done + "/" + items.size() + " tệp", "warn");
        }
    }

    @Override
    synchronized Map<String, Object> state() {
        Map<String, Object> out = super.state();
        List<Map<String, Object>> shown = new ArrayList<>();
        for (Item it : items) {
            if (it.step == Step.RUNNING) {
                shown.add(Map.of("name", it.name, "percent", it.size == 0 ? 0L : Math.min(100, it.done * 100 / it.size), "error", ""));
            }
        }
        items.stream().filter(i -> i.step == Step.FAILED).limit(SHOWN_FAILURES)
                .forEach(i -> shown.add(Map.of("name", i.name, "percent", 0L, "error", i.error)));
        out.put("roots", roots.stream().map(this::savedPath).toList());
        out.put("files", shown);
        out.put("filesDone", count(Step.DONE));
        out.put("filesTotal", items.size());
        return out;
    }
}
