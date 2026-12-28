package doanmonhoc.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.function.LongPredicate;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Tính SHA-256 cho tệp và băm mật khẩu theo chuẩn PBKDF2-HMAC-SHA256.
 * Định dạng lưu mật khẩu: pbkdf2_sha256:65536:<salt_hex_16B>:<hash_hex_32B>.
 */
public final class HashUtil {
    public static final String PBKDF2_PREFIX = "pbkdf2_sha256";
    public static final int PBKDF2_ITERATIONS = 65_536;
    public static final int SALT_BYTES = 16;
    public static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private HashUtil() {
    }

    public static String sha256File(Path path) throws IOException {
        return sha256File(path, hashed -> true);
    }

    /** keepGoing nhận số byte đã tính; trả về false thì dừng giữa chừng và kết quả là null. */
    public static String sha256File(Path path, LongPredicate keepGoing) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[Protocol.CHUNK_SIZE];
            try (InputStream in = Files.newInputStream(path)) {
                long hashed = 0L;
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                    hashed += n;
                    if (!keepGoing.test(hashed)) {
                        return null;
                    }
                }
            }
            return toHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK thiếu SHA-256", e);
        }
    }

    public static String sha256Bytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK thiếu SHA-256", e);
        }
    }

    public static String hashPassword(String plainPassword) {
        if (plainPassword == null || plainPassword.isEmpty()) {
            throw new IllegalArgumentException("Mật khẩu không được rỗng");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(plainPassword, salt, PBKDF2_ITERATIONS);
        return PBKDF2_PREFIX + ":" + PBKDF2_ITERATIONS + ":" + toHex(salt) + ":" + toHex(derived);
    }

    public static boolean verifyPassword(String plainPassword, String storedHash) {
        if (plainPassword == null || storedHash == null) {
            return false;
        }
        String[] parts = storedHash.split(":");
        if (parts.length != 4 || !PBKDF2_PREFIX.equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = fromHex(parts[2]);
            byte[] expected = fromHex(parts[3]);
            byte[] actual = pbkdf2(plainPassword, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không thể tính PBKDF2WithHmacSHA256", e);
        }
    }

    public static String shortHash(String sha256) {
        if (sha256 == null || sha256.isEmpty()) {
            return "-";
        }
        return sha256.length() > 12 ? sha256.substring(0, 12) : sha256;
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Chuỗi hex không hợp lệ");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Ký tự hex không hợp lệ");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static String sha256String(String text) {
        return sha256Bytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
