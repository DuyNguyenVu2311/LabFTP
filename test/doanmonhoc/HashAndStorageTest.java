package doanmonhoc;

import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.MiniJson;
import doanmonhoc.common.NetworkUtil;
import doanmonhoc.server.FileStorage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kiểm thử đơn vị cho HashUtil, MiniJson, FileItem và FileStorage (chạy bằng java -ea).
 */
public final class HashAndStorageTest {
    public static void main(String[] args) throws Exception {
        testSha256();
        testPbkdf2MatchesSchemaSeed();
        testMiniJson();
        testFileStoragePermissionsAndAntiTraversal();
        String hint = NetworkUtil.connectHint(List.of("192.168.1.5", "100.101.2.3"), " cổng 2121");
        assert hint.contains("tới: 192.168.1.5 cổng") && hint.endsWith("(VPN), kết nối tới: 100.101.2.3") : hint;
        assert !NetworkUtil.isVpnAddress("100.63.0.1") && !NetworkUtil.isVpnAddress("100.128.0.1") && !NetworkUtil.isVpnAddress("10.64.0.1");
        System.out.println("PASS: HashAndStorageTest (4/4)");
    }

    private static void testSha256() throws Exception {
        String emptyHash = HashUtil.sha256String("");
        assert "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855".equals(emptyHash)
                : "SHA-256 chuỗi rỗng sai: " + emptyHash;

        Path tmp = Files.createTempFile("labftp_sha_", ".txt");
        try {
            Files.writeString(tmp, "abc", StandardCharsets.UTF_8);
            String fileHash = HashUtil.sha256File(tmp);
            assert "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".equals(fileHash)
                    : "SHA-256 tệp sai: " + fileHash;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void testPbkdf2MatchesSchemaSeed() {
        // Phải khớp tuyệt đối chuỗi hash mẫu trong database/schema.sql
        String adminSeed = "pbkdf2_sha256:65536:101112131415161718191a1b1c1d1e1f:b98f2969139ae6d687e3b64631004636c4ff9dbfe6129c01dc0f71bb9eb0dc19";
        String sv01Seed = "pbkdf2_sha256:65536:202122232425262728292a2b2c2d2e2f:5380b18145bb93c92183d53666379e5145838cdef56aa2d35fa892dc1b8bde1e";
        assert HashUtil.verifyPassword("admin123", adminSeed) : "admin123 không khớp seed";
        assert !HashUtil.verifyPassword("sai_mat_khau", adminSeed) : "Mật khẩu sai lại khớp";
        assert HashUtil.verifyPassword("123456", sv01Seed) : "sv01 không khớp seed";

        String generated = HashUtil.hashPassword("MatKhau@2026");
        assert HashUtil.verifyPassword("MatKhau@2026", generated) : "Hash vừa sinh không khớp";
        assert !HashUtil.verifyPassword("MatKhau@2025", generated) : "Hash vừa sinh khớp sai";
    }

    private static void testMiniJson() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("username", "sv01");
        row.put("file_path", "shared/Báo cáo \"tuần 1\"\\nhóm.pdf");
        row.put("bytes_transferred", 1048576L);
        row.put("sha256_ok", true);
        row.put("note", null);

        String json = MiniJson.stringify(List.of(row));
        List<Map<String, Object>> parsed = MiniJson.parseObjectArray(json);
        assert parsed.size() == 1 : "Sai số phần tử mảng JSON";
        Map<String, Object> first = parsed.get(0);
        assert "sv01".equals(MiniJson.asString(first, "username"));
        assert "shared/Báo cáo \"tuần 1\"\\nhóm.pdf".equals(MiniJson.asString(first, "file_path"));
        assert MiniJson.asLong(first, "bytes_transferred", -1L) == 1048576L;
        assert MiniJson.asBoolean(first, "sha256_ok", false);
        assert first.get("note") == null;
    }

    private static void testFileStoragePermissionsAndAntiTraversal() throws Exception {
        Path tempRoot = Files.createTempDirectory("labftp_storage_test_");
        try {
            FileStorage storage = new FileStorage(tempRoot);
            storage.ensureUserHome("sv01");

            // Sinh viên tại gốc ảo "/" thấy đúng 2 thư mục my và shared
            List<FileItem> rootList = storage.listVirtualDirectory("/", "sv01", false, Map.of());
            assert rootList.size() == 2 : "Gốc ảo sinh viên phải có 2 mục";
            assert "my".equals(rootList.get(0).name()) && "shared".equals(rootList.get(1).name());

            // Đường dẫn hợp lệ của sinh viên
            String pMy = storage.resolveVirtualPath("/", "my/Bai tap 1.txt");
            assert "/my/Bai tap 1.txt".equals(pMy);
            Path physMy = storage.toPhysicalPath(pMy, "sv01", false);
            assert physMy.startsWith(tempRoot.resolve("home").resolve("sv01"));

            // Chặn path traversal
            assertThrowsSecurity(() -> storage.resolveVirtualPath("/my", "../../etc/passwd"));
            assertThrowsSecurity(() -> storage.resolveVirtualPath("/shared", "C:\\Windows\\win.ini"));
            assertThrowsSecurity(() -> storage.toPhysicalPath("/home/sv02/secret.txt", "sv01", false));

            // Admin xem được toàn bộ gốc
            Path adminPath = storage.toPhysicalPath("/home/sv01", "admin", true);
            assert adminPath.equals(tempRoot.resolve("home").resolve("sv01"));

            // Đổi tên tệp .part sang tệp đích
            Path target = tempRoot.resolve("shared").resolve("test.bin");
            Path part = storage.partFileFor(target, "sv01");
            Files.writeString(part, "ok", StandardCharsets.UTF_8);
            storage.commitPartFile(part, target);
            assert Files.isRegularFile(target) && !Files.exists(part);
        } finally {
            deleteRecursive(tempRoot);
        }
    }

    private static void assertThrowsSecurity(Runnable action) {
        try {
            action.run();
        } catch (SecurityException expected) {
            return;
        }
        throw new AssertionError("Kỳ vọng SecurityException nhưng không ném lỗi");
    }

    private static void deleteRecursive(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        }
    }
}
