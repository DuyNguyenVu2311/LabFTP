package doanmonhoc.db;

public record UserRecord(
        String username,
        String passwordHash,
        String role,
        String homeSubdir,
        boolean active,
        /** Nơi nhận mã đăng nhập 6 số, rỗng là chỉ đăng nhập bằng mật khẩu. */
        String email
) {
    public UserRecord(String username, String passwordHash, String role, String homeSubdir, boolean active) {
        this(username, passwordHash, role, homeSubdir, active, "");
    }

    public UserRecord withActive(boolean value) {
        return new UserRecord(username, passwordHash, role, homeSubdir, value, email);
    }

    public UserRecord withEmail(String value) {
        return new UserRecord(username, passwordHash, role, homeSubdir, active, value);
    }

    public boolean isAdmin() {
        return "admin".equalsIgnoreCase(role);
    }

    /** Chỉ chữ thường, vì Windows coi thư mục "SV01" và "sv01" là một. */
    public static boolean isValidUsername(String name) {
        return name.matches("[a-z0-9_]{1,32}");
    }
}
