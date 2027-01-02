package doanmonhoc.common;

import java.io.IOException;

/** Gửi một thư. Tách riêng để kiểm thử không phải gửi thư thật. */
@FunctionalInterface
public interface MailSender {
    void send(String to, String subject, String body) throws IOException;
}
