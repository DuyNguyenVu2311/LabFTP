-- Lược đồ cơ sở dữ liệu Mini-FTP cho phòng lab (Supabase PostgreSQL)
-- Script có thể chạy lặp lại nhiều lần không gây lỗi trùng bảng hoặc trùng dữ liệu mẫu.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Bảng tài khoản người dùng
CREATE TABLE IF NOT EXISTS public.users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('admin', 'student')),
    home_subdir TEXT NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Email nhận mã đăng nhập 6 số. Rỗng là tài khoản chỉ cần mật khẩu. Viết riêng để project cũ chạy lại script này là có cột mới.
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS email TEXT NOT NULL DEFAULT '';

-- 2. Bảng thông tin tệp và mã băm SHA-256
CREATE TABLE IF NOT EXISTS public.file_metadata (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    relative_path TEXT NOT NULL UNIQUE,
    file_size BIGINT NOT NULL CHECK (file_size >= 0),
    sha256 CHAR(64) NOT NULL,
    uploaded_by TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_file_metadata_uploaded_by
    ON public.file_metadata (uploaded_by);

-- 3. Bảng lịch sử truyền tệp và kiểm tra toàn vẹn
CREATE TABLE IF NOT EXISTS public.transfer_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username TEXT NOT NULL,
    action TEXT NOT NULL CHECK (action IN ('UPLOAD', 'DOWNLOAD', 'HASH_CHECK')),
    file_path TEXT NOT NULL,
    bytes_transferred BIGINT NOT NULL CHECK (bytes_transferred >= 0),
    total_bytes BIGINT NOT NULL CHECK (total_bytes >= 0),
    resumed_from BIGINT NOT NULL DEFAULT 0 CHECK (resumed_from >= 0),
    status TEXT NOT NULL CHECK (status IN ('COMPLETED', 'PAUSED', 'FAILED', 'HASH_MISMATCH')),
    sha256_ok BOOLEAN,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_transfer_logs_created_at
    ON public.transfer_logs (created_at DESC);

CREATE INDEX IF NOT EXISTS idx_transfer_logs_username
    ON public.transfer_logs (username);

-- 4. Bảng quyền tải: grantee được tải tệp của owner trong /shared. granted = FALSE là đang xin, chờ admin duyệt
CREATE TABLE IF NOT EXISTS public.download_permissions (
    grantee TEXT NOT NULL REFERENCES public.users (username) ON DELETE CASCADE,
    owner TEXT NOT NULL REFERENCES public.users (username) ON DELETE CASCADE,
    granted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (grantee, owner),
    CHECK (grantee <> owner)
);

CREATE INDEX IF NOT EXISTS idx_download_permissions_owner
    ON public.download_permissions (owner);

-- Bật Row Level Security trên cả 4 bảng.
-- Không mở policy cho anon; chỉ Server dùng khóa service_role được đọc ghi.
ALTER TABLE public.users ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.file_metadata ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.transfer_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.download_permissions ENABLE ROW LEVEL SECURITY;

-- Project Supabase mới có thể không tự cấp quyền cho bảng mới, nên cấp rõ cho khóa của Server.
GRANT USAGE ON SCHEMA public TO service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.users, public.file_metadata, public.transfer_logs, public.download_permissions TO service_role;

-- Dữ liệu mẫu (chuẩn băm: pbkdf2_sha256:65536:<salt_hex_16B>:<hash_hex_32B>)
-- Tài khoản mẫu:
--   admin / admin123 (vai trò admin)
--   sv01  / 123456   (vai trò student, thư mục riêng home/sv01)
--   sv02  / 123456   (vai trò student, thư mục riêng home/sv02)
INSERT INTO public.users (username, password_hash, role, home_subdir, is_active)
VALUES
    ('admin', 'pbkdf2_sha256:65536:101112131415161718191a1b1c1d1e1f:b98f2969139ae6d687e3b64631004636c4ff9dbfe6129c01dc0f71bb9eb0dc19', 'admin', '', TRUE),
    ('sv01',  'pbkdf2_sha256:65536:202122232425262728292a2b2c2d2e2f:5380b18145bb93c92183d53666379e5145838cdef56aa2d35fa892dc1b8bde1e', 'student', 'home/sv01', TRUE),
    ('sv02',  'pbkdf2_sha256:65536:303132333435363738393a3b3c3d3e3f:f64275bf0d853b333077e00cdef88a5e16ffcd5f61a0d50dc0ca2409e7f02055', 'student', 'home/sv02', TRUE)
ON CONFLICT (username) DO NOTHING;
