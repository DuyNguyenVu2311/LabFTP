package doanmonhoc.common;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Gửi thư bằng giao thức SMTP viết trực tiếp trên Socket. Với Gmail: smtp.gmail.com cổng 465, mã hóa TLS ngay từ đầu,
 * đăng nhập bằng mật khẩu ứng dụng.
 */
public final class SmtpMailer implements MailSender {
    // Client chờ một lệnh tối đa 30 giây, nên thư phải gửi xong hoặc báo lỗi trước đó
    private static final int TIMEOUT_MS = 6_000;

    private final String host;
    private final int port;
    private final String user;
    private final String password;
    private final boolean tls;

    public SmtpMailer(String host, int port, String user, String password) {
        this(host, port, user, password, true);
    }

    /** tls là false chỉ dùng khi kiểm thử với máy chủ thư giả trên máy này. */
    public SmtpMailer(String host, int port, String user, String password, boolean tls) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.password = password;
        this.tls = tls;
    }

    /** Không cho dấu cách, dấu ngoặc nhọn và dấu xuống dòng, để không chèn được lệnh SMTP hay người nhận khác. */
    public static boolean isValidEmail(String email) {
        return email.length() <= 254 && email.matches("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");
    }

    /** nguyenvana@gmail.com thành ng***@gmail.com. */
    public static String mask(String email) {
        int at = email.indexOf('@');
        return email.substring(0, Math.min(2, at)) + "***" + email.substring(at);
    }

    @Override
    public void send(String to, String subject, String body) throws IOException {
        if (!isValidEmail(to)) {
            throw new IOException("Địa chỉ email không hợp lệ");
        }
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
            raw.setSoTimeout(TIMEOUT_MS);
            Socket s = tls ? secure(raw) : raw;
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            expect(in, "220");
            command(out, in, "EHLO labftp", "250");
            command(out, in, "AUTH LOGIN", "334");
            command(out, in, base64(user), "334");
            try {
                command(out, in, base64(password), "235");
            } catch (IOException e) {
                throw new IOException("máy chủ thư từ chối mail.user hoặc mail.password (" + e.getMessage() + ")", e);
            }
            command(out, in, "MAIL FROM:<" + user + ">", "250");
            command(out, in, "RCPT TO:<" + to + ">", "250");
            command(out, in, "DATA", "354");
            // Mã hóa base64 để giữ dấu tiếng Việt, và để không dòng nào bắt đầu bằng dấu chấm (dấu hết thư)
            command(out, in, "From: LabFTP <" + user + ">\r\nTo: <" + to + ">\r\n"
                    + "Subject: =?UTF-8?B?" + base64(subject) + "?=\r\n"
                    + "MIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n"
                    + Base64.getMimeEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)) + "\r\n.", "250");
            out.write("QUIT\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    /** Kiểm chứng chỉ và tên máy chủ thư, để không gửi mật khẩu ứng dụng cho máy giả mạo. */
    private Socket secure(Socket raw) throws IOException {
        SSLSocket s = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
        SSLParameters p = s.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        s.setSSLParameters(p);
        s.startHandshake();
        return s;
    }

    private static void command(OutputStream out, BufferedReader in, String line, String code) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        expect(in, code);
    }

    /** Câu trả lời nhiều dòng có dấu gạch sau mã số, ví dụ 250-SIZE; dòng cuối thì có dấu cách. */
    private static void expect(BufferedReader in, String code) throws IOException {
        String line;
        do {
            line = in.readLine();
            if (line == null) {
                throw new IOException("Máy chủ thư đóng kết nối");
            }
        } while (line.length() > 3 && line.charAt(3) == '-');
        if (!line.startsWith(code)) {
            throw new IOException(line);
        }
    }

    private static String base64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
