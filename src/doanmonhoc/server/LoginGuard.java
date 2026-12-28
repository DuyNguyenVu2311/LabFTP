package doanmonhoc.server;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Chặn dò mật khẩu: sai 5 lần liên tiếp thì phải chờ 60 giây. Đếm theo IP kèm tên tài khoản,
 * để người ngồi máy khác không khóa được tài khoản của bạn.
 */
public final class LoginGuard {
    private static final int MAX_FAILS = 5;
    private static final long LOCK_MS = 60_000L;

    private record Attempts(int count, long lastTime) {
    }

    private final Map<String, Attempts> attempts = new HashMap<>();
    private final LongSupplier clock;

    public LoginGuard(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Trả về 0 nếu được thử, ngược lại là số giây phải chờ. Đếm trước khi kiểm mật khẩu,
     * để nhiều kết nối gửi cùng lúc cũng không vượt quá số lần cho phép.
     */
    public synchronized long tryLogin(String key) {
        long now = clock.getAsLong();
        attempts.values().removeIf(a -> now - a.lastTime() >= LOCK_MS);
        Attempts a = attempts.get(key);
        if (a != null && a.count() >= MAX_FAILS) {
            return (LOCK_MS - (now - a.lastTime()) + 999) / 1000;
        }
        attempts.put(key, new Attempts(a == null ? 1 : a.count() + 1, now));
        return 0L;
    }

    /** Đăng nhập đúng, hoặc chưa kiểm được mật khẩu, thì đếm lại từ đầu. */
    public synchronized void forget(String key) {
        attempts.remove(key);
    }
}
