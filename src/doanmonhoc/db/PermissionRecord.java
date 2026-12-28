package doanmonhoc.db;

/**
 * grantee được tải tệp của owner trong /shared. granted là false khi mới xin, admin chưa duyệt.
 */
public record PermissionRecord(
        String grantee,
        String owner,
        boolean granted
) {
}
