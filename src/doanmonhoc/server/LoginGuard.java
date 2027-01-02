package doanmonhoc.server;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Chặn dò mật khẩu: sai 5 lần liên tiếp thì phải chờ 60 giây. Đếm theo IP kèm tên tài khoản,
 * để người ngồi máy khác không khóa được tài khoản của bạn.
 */
public final class LoginGuard {
    private record Attempts(int count, long lastTime) {
    }

    private final Map<String, Attempts> attempts = new HashMap<>();
    private final LongSupplier clock;
    private final int maxTries;
    private final long lockMs;

    public LoginGuard(LongSupplier clock) {
        this(clock, 5, 60_000L);
    }

    LoginGuard(LongSupplier clock, int maxTries, long lockMs) {
        this.clock = clock;
        this.maxTries = maxTries;
        this.lockMs = lockMs;
    }

    /**
     * Trả về 0 nếu được thử, ngược lại là số giây phải chờ. Đếm trước khi kiểm mật khẩu,
     * để nhiều kết nối gửi cùng lúc cũng không vượt quá số lần cho phép.
     */
    public synchronized long tryLogin(String key) {
        long now = clock.getAsLong();
        attempts.values().removeIf(a -> now - a.lastTime() >= lockMs);
        Attempts a = attempts.get(key);
        if (a != null && a.count() >= maxTries) {
            return (lockMs - (now - a.lastTime()) + 999) / 1000;
        }
        attempts.put(key, new Attempts(a == null ? 1 : a.count() + 1, now));
        return 0L;
    }

    /** Đăng nhập đúng, hoặc chưa kiểm được mật khẩu, thì đếm lại từ đầu. */
    public synchronized void forget(String key) {
        attempts.remove(key);
    }
}
