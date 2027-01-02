package doanmonhoc.server;

import doanmonhoc.common.MailSender;
import doanmonhoc.db.UserRecord;
import java.io.IOException;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Lớp đăng nhập thứ hai: mã 6 số gửi qua email. Nhập đúng thì Client nhận một thẻ phiên, dùng để tự nối lại khi rớt mạng
 * và để mở các kết nối truyền song song mà không phải nhập mã lần nữa.
 */
public final class TwoFactor {
    public static final long CODE_MS = 5 * 60_000L;
    static final int MAX_TRIES = 5;
    private static final long TICKET_MS = 12 * 60 * 60_000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Ticket(String username, long expires) {
    }

    /** Dùng chung cho cả chương trình, để bấm Dừng rồi Khởi động lại Server thì Client vẫn tự nối lại được. */
    private static final Map<String, Ticket> TICKETS = new ConcurrentHashMap<>();

    /** Một mã đang chờ nhập, thuộc về đúng một kết nối. */
    static final class Code {
        private final String digits = String.format("%06d", RANDOM.nextInt(1_000_000));
        private final long expires;
        private int tries;

        private Code(long expires) {
            this.expires = expires;
        }
    }

    private final MailSender mailer;
    private final LongSupplier clock;
    /** Gửi 5 mã liền thì phải chờ 5 phút, để không ai dùng Server làm ngập hộp thư hoặc xin mã mới để đoán tiếp. */
    private final LoginGuard sends;

    public TwoFactor(MailSender mailer, LongSupplier clock) {
        this.mailer = mailer;
        this.clock = clock;
        this.sends = new LoginGuard(clock, 5, CODE_MS);
    }

    boolean isNeeded(UserRecord user) {
        return mailer != null && !user.email().isEmpty();
    }

    boolean isOn() {
        return mailer != null;
    }

    /** Số giây phải chờ trước khi được gửi mã, 0 là gửi được. */
    long tryToSend(UserRecord user) {
        return sends.tryLogin(user.username());
    }

    Code send(UserRecord user, String ip) throws IOException {
        Code code = new Code(clock.getAsLong() + CODE_MS);
        mailer.send(user.email(), "Mã đăng nhập LabFTP: " + code.digits, "Mã đăng nhập LabFTP của tài khoản "
                + user.username() + " là: " + code.digits + "\n\nMã dùng được trong 5 phút, chỉ một lần. Yêu cầu đến từ máy có địa chỉ "
                + ip + ".\nKhông đưa mã này cho ai. Nếu bạn không đăng nhập, có người đã biết mật khẩu của bạn: hãy báo quản trị viên.\n");
        return code;
    }

    /** Đếm lần thử trước khi so, nên mã bị bỏ sau 5 lần dù đúng hay sai. */
    boolean matches(Code code, String typed) {
        return isAlive(code) && ++code.tries <= MAX_TRIES && code.digits.equals(typed);
    }

    boolean isAlive(Code code) {
        return code != null && code.tries < MAX_TRIES && clock.getAsLong() < code.expires;
    }

    String newTicket(UserRecord user) {
        long now = clock.getAsLong();
        sends.forget(user.username());
        TICKETS.values().removeIf(t -> t.expires() <= now);
        String id = new BigInteger(160, RANDOM).setBit(160).toString(16);
        TICKETS.put(id, new Ticket(user.username(), now + TICKET_MS));
        return id;
    }

    boolean isTicketOf(String id, UserRecord user) {
        Ticket t = TICKETS.get(id);
        return t != null && t.username().equals(user.username()) && clock.getAsLong() < t.expires();
    }
}
