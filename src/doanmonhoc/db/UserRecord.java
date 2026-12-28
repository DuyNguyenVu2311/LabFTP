package doanmonhoc.db;

public record UserRecord(
        String username,
        String passwordHash,
        String role,
        String homeSubdir,
        boolean active
) {
    public boolean isAdmin() {
        return "admin".equalsIgnoreCase(role);
    }

    /** Chỉ chữ thường, vì Windows coi thư mục "SV01" và "sv01" là một. */
    public static boolean isValidUsername(String name) {
        return name.matches("[a-z0-9_]{1,32}");
    }
}
