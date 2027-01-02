package doanmonhoc.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Đọc cấu hình Server từ tệp config.properties.
 */
public final class AppConfig {
    private final String supabaseUrl;
    private final String supabaseKey;
    private final int serverPort;
    private final int pasvMinPort;
    private final int pasvMaxPort;
    private final Path rootDir;
    private final MailSender mailer;

    public AppConfig(String supabaseUrl, String supabaseKey, int serverPort, int pasvMinPort, int pasvMaxPort, Path rootDir) {
        this(supabaseUrl, supabaseKey, serverPort, pasvMinPort, pasvMaxPort, rootDir, null);
    }

    public AppConfig(String supabaseUrl, String supabaseKey, int serverPort, int pasvMinPort, int pasvMaxPort, Path rootDir,
            MailSender mailer) {
        this.mailer = mailer;
        this.supabaseUrl = supabaseUrl == null ? "" : supabaseUrl.trim();
        this.supabaseKey = supabaseKey == null ? "" : supabaseKey.trim();
        this.serverPort = serverPort;
        this.pasvMinPort = pasvMinPort;
        this.pasvMaxPort = pasvMaxPort;
        this.rootDir = rootDir;
    }

    public static AppConfig loadDefault() throws IOException {
        Path direct = Path.of("config.properties");
        if (Files.isRegularFile(direct)) {
            return load(direct);
        }
        Path nested = Path.of("DoAnMonHoc", "config.properties");
        if (Files.isRegularFile(nested)) {
            return load(nested);
        }
        return load(direct);
    }

    public static AppConfig load(Path configFile) throws IOException {
        Properties props = new Properties();
        if (Files.isRegularFile(configFile)) {
            try (InputStream in = Files.newInputStream(configFile)) {
                props.load(in);
            }
        }
        String url = props.getProperty("supabase.url", "").trim();
        String key = props.getProperty("supabase.key", "").trim();
        int port = Protocol.DEFAULT_PORT;
        String rawPort = props.getProperty("server.port", String.valueOf(Protocol.DEFAULT_PORT)).trim();
        if (!rawPort.isEmpty()) {
            port = Integer.parseInt(rawPort);
        }
        int pasvMin = Integer.parseInt(props.getProperty("server.pasvMinPort", "2122").trim());
        int pasvMax = Integer.parseInt(props.getProperty("server.pasvMaxPort", "2140").trim());
        String root = props.getProperty("server.rootDir", "lab_storage").trim();
        return new AppConfig(url, key, port, pasvMin, pasvMax, Path.of(root).toAbsolutePath().normalize(), mailer(props));
    }

    /** Chưa điền đủ Gmail và mật khẩu ứng dụng thì không bật xác thực hai lớp. */
    private static MailSender mailer(Properties props) {
        String user = props.getProperty("mail.user", "").trim();
        String password = props.getProperty("mail.password", "").replace(" ", ""); // Google hiện mật khẩu thành 4 nhóm cách nhau
        return user.isEmpty() || password.isEmpty() ? null : new SmtpMailer(props.getProperty("mail.host", "smtp.gmail.com").trim(),
                Integer.parseInt(props.getProperty("mail.port", "465").trim()), user, password);
    }

    /** null khi chưa bật xác thực hai lớp. */
    public MailSender getMailer() {
        return mailer;
    }

    public boolean hasSupabaseConfig() {
        return !supabaseUrl.isEmpty()
                && !supabaseKey.isEmpty()
                && !supabaseUrl.contains("YOUR_PROJECT_ID")
                && !supabaseKey.contains("YOUR_SUPABASE");
    }

    public String getSupabaseUrl() {
        return supabaseUrl;
    }

    public String getSupabaseKey() {
        return supabaseKey;
    }

    public int getServerPort() {
        return serverPort;
    }

    public int getPasvMinPort() {
        return pasvMinPort;
    }

    public int getPasvMaxPort() {
        return pasvMaxPort;
    }

    public Path getRootDir() {
        return rootDir;
    }
}
