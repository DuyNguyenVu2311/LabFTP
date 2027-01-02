package doanmonhoc.common;

/**
 * Hằng số lệnh và mã phản hồi của giao thức Mini-FTP phòng lab.
 */
public final class Protocol {
    public static final int DEFAULT_PORT = 2121;
    public static final int CHUNK_SIZE = 64 * 1024;
    public static final int PASV_TIMEOUT_MS = 15_000;

    // Lệnh điều khiển
    public static final String CMD_AUTH = "AUTH";
    /** Tham số của AUTH để bật mã hóa, giống FTPS (RFC 4217). */
    public static final String AUTH_TLS = "TLS";
    /** Lớp đăng nhập thứ hai: OTP SEND để gửi mã qua email, OTP kèm 6 số để xác nhận, OTP kèm thẻ phiên khi nối lại. */
    public static final String CMD_OTP = "OTP";
    public static final String OTP_SEND = "SEND";
    public static final String CMD_PWD = "PWD";
    public static final String CMD_CWD = "CWD";
    public static final String CMD_LIST = "LIST";
    public static final String CMD_MKDIR = "MKDIR";
    public static final String CMD_DELE = "DELE";
    public static final String CMD_PASV = "PASV";
    public static final String CMD_PART = "PART";
    public static final String CMD_REST = "REST";
    public static final String CMD_STOR = "STOR";
    public static final String CMD_RETR = "RETR";
    public static final String CMD_HASH = "HASH";
    /** Xin admin cấp quyền tải tệp của người khác trong /shared. */
    public static final String CMD_ASK = "ASK";
    public static final String CMD_ABOR = "ABOR";
    public static final String CMD_QUIT = "QUIT";

    // Mã phản hồi 3 chữ số
    public static final int CODE_DATA_OPEN = 150;
    public static final int CODE_OK = 200;
    public static final int CODE_FILE_STATUS = 213;
    public static final int CODE_READY = 220;
    public static final int CODE_BYE = 221;
    public static final int CODE_TRANSFER_DONE = 226;
    public static final int CODE_PASV_OK = 227;
    public static final int CODE_LOGIN_OK = 230;
    public static final int CODE_TLS_READY = 234;
    public static final int CODE_PATH_OK = 250;
    public static final int CODE_PWD_OK = 257;
    /** Mật khẩu đúng, còn thiếu mã 6 số. */
    public static final int CODE_NEED_OTP = 331;
    public static final int CODE_REST_OK = 350;
    public static final int CODE_NO_DATA_PORT = 425;
    public static final int CODE_FILE_BUSY = 450;
    public static final int CODE_SERVER_ERROR = 451;
    public static final int CODE_BAD_CMD = 500;
    public static final int CODE_BAD_ARGS = 501;
    public static final int CODE_NOT_LOGGED_IN = 530;
    public static final int CODE_NEED_TLS = 534;
    public static final int CODE_ACTION_FAILED = 550;
    public static final int CODE_HASH_MISMATCH = 552;

    private Protocol() {
    }
}
