-- Bốn khung nhìn (VIEW) tiếng Việt để xem và trình bày trên Supabase.
-- Chỉ để xem: bảng gốc users, file_metadata, transfer_logs, download_permissions giữ nguyên, Server vẫn dùng bảng gốc.
-- Chạy sau schema.sql, trong SQL Editor của project Supabase của LabFTP. Chạy lại nhiều lần không lỗi.

-- 1. Tài khoản (chỉ hiện cách băm, không hiện mật khẩu đã băm)
CREATE OR REPLACE VIEW public."Tai_Khoan" WITH (security_invoker = true) AS
SELECT
    username AS "Ten_Dang_Nhap",
    CASE role WHEN 'admin' THEN 'Quản trị viên' ELSE 'Sinh viên' END AS "Vai_Tro",
    COALESCE(NULLIF(home_subdir, ''), '(toàn bộ kho)') AS "Thu_Muc_Rieng",
    CASE WHEN is_active THEN 'Đang mở' ELSE 'Đã khóa' END AS "Trang_Thai",
    split_part(password_hash, ':', 1) AS "Cach_Bam_Mat_Khau",
    to_char(created_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'DD/MM/YYYY HH24:MI:SS') AS "Ngay_Tao",
    CASE WHEN email = '' THEN 'Chưa có' ELSE left(email, 2) || '***' || substr(email, strpos(email, '@')) END AS "Email_Nhan_Ma"
FROM public.users
ORDER BY username;

-- 2. Tệp trên máy chủ và mã SHA-256 gốc
CREATE OR REPLACE VIEW public."Thong_Tin_Tep" WITH (security_invoker = true) AS
SELECT
    relative_path AS "Duong_Dan_Tep",
    pg_size_pretty(file_size) AS "Kich_Thuoc",
    uploaded_by AS "Nguoi_Tai_Len",
    sha256 AS "Ma_SHA256",
    to_char(updated_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'DD/MM/YYYY HH24:MI:SS') AS "Lan_Cap_Nhat_Cuoi"
FROM public.file_metadata
ORDER BY updated_at DESC;

-- 3. Lịch sử truyền tệp, mới nhất ở trên
CREATE OR REPLACE VIEW public."Lich_Su_Truyen_Tep" WITH (security_invoker = true) AS
SELECT
    to_char(created_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'DD/MM/YYYY HH24:MI:SS') AS "Thoi_Gian",
    username AS "Tai_Khoan",
    CASE action
        WHEN 'UPLOAD' THEN 'Tải lên'
        WHEN 'DOWNLOAD' THEN 'Tải xuống'
        WHEN 'HASH_CHECK' THEN 'Kiểm tra SHA-256'
    END AS "Hanh_Dong",
    file_path AS "Duong_Dan_Tep",
    CASE status
        WHEN 'COMPLETED' THEN 'Hoàn tất'
        WHEN 'PAUSED' THEN 'Dừng giữa chừng'
        WHEN 'FAILED' THEN 'Lỗi'
        WHEN 'HASH_MISMATCH' THEN 'Sai mã SHA-256'
    END AS "Ket_Qua",
    pg_size_pretty(bytes_transferred) AS "Da_Truyen",
    pg_size_pretty(total_bytes) AS "Tong_Dung_Luong",
    pg_size_pretty(resumed_from) AS "Truyen_Tiep_Tu",
    CASE WHEN sha256_ok THEN 'Khớp' WHEN NOT sha256_ok THEN 'Lệch' ELSE 'Chưa kiểm tra' END AS "Toan_Ven"
FROM public.transfer_logs
ORDER BY created_at DESC;

-- 4. Quyền tải tệp của nhau trong thư mục shared
CREATE OR REPLACE VIEW public."Quyen_Tai_Tep" WITH (security_invoker = true) AS
SELECT
    grantee AS "Nguoi_Duoc_Tai",
    owner AS "Chu_Tep",
    CASE WHEN granted THEN 'Đã cấp quyền' ELSE 'Đang chờ duyệt' END AS "Trang_Thai",
    to_char(created_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'DD/MM/YYYY HH24:MI:SS') AS "Ngay_Xin"
FROM public.download_permissions
ORDER BY grantee, owner;

-- Không cho khóa công khai đọc các khung nhìn này.
REVOKE ALL ON public."Tai_Khoan", public."Thong_Tin_Tep", public."Lich_Su_Truyen_Tep", public."Quyen_Tai_Tep" FROM anon, authenticated;
