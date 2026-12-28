# LabFTP

Hệ thống truyền tệp kiểu FTP cho phòng lab, viết bằng Java. Giảng viên mở Server trên một máy, sinh viên đăng nhập từ các máy cùng mạng để nộp bài, tải tài liệu và chia sẻ tệp. Rớt mạng giữa chừng thì truyền tiếp từ chỗ dừng, truyền xong thì so mã SHA-256 để biết tệp có nguyên vẹn không.

![Tải tệp lên, tạm dừng rồi tiếp tục](docs/images/demo.gif)

![Java 22](https://img.shields.io/badge/Java-22-2EC4B6)
![Không dùng thư viện ngoài](https://img.shields.io/badge/thư_viện_ngoài-0-2EC4B6)
![Supabase](https://img.shields.io/badge/CSDL-Supabase-2EC4B6)

## Tính năng

| | |
|---|---|
| **Tạm dừng và tiếp tục** | Phần đã nhận nằm trong tệp `.part`. Bấm Tiếp tục thì chỉ gửi phần còn thiếu. |
| **Kiểm tra toàn vẹn** | Mã SHA-256 được lưu lúc tải lên. Tệp bị sửa thẳng trên ổ đĩa vẫn bị phát hiện. |
| **Gửi cả thư mục** | Chọn nhiều tệp hoặc cả thư mục, 3 tệp truyền cùng lúc. |
| **Cấp quyền tải** | Sinh viên thấy bài của nhau nhưng phải được admin duyệt mới tải được. |
| **Mã hóa đường truyền** | Kênh lệnh và kênh dữ liệu đều chạy trên TLS. |
| **Quản trị** | Xem ai đang kết nối, khóa tài khoản đang đăng nhập, xem lịch sử truyền. |
| **Chạy khi mất Internet** | Server dùng dữ liệu lưu tạm trong mạng LAN, có mạng lại thì gửi bù lên Supabase. |

## Giao diện

Mỗi máy mở trang `localhost` của chính nó. Có thêm bản cửa sổ Swing với các chức năng chính.

**Chọn Server hoặc Client**

![Trang chọn Server hoặc Client](docs/images/trang-chu.png)

**Truyền nhiều tệp, có nhật ký lệnh FTP kèm giải thích**

![Truyền một thư mục, ba tệp chạy cùng lúc](docs/images/nhieu-tep.png)

**Tệp của người khác bị khóa cho tới khi được cấp quyền**

![Tệp bị khóa ở máy sinh viên và nút Xin quyền tải](docs/images/xin-quyen.png)

**Admin duyệt yêu cầu ở trang Server**

![Trang quản lý tài khoản có yêu cầu xin quyền đang chờ duyệt](docs/images/quan-ly.png)

## Cách hoạt động

```mermaid
flowchart LR
    B["Trình duyệt<br>localhost:8088"] --> C["LabFTP Client"]
    C -- "Kênh lệnh, TCP 2121, TLS" --> S["LabFTP Server"]
    C -- "Kênh dữ liệu, TCP 2122–2140, TLS" --> S
    S --> D[("Ổ đĩa máy chủ<br>nội dung tệp")]
    S -- HTTPS --> P[("Supabase<br>tài khoản, quyền, SHA-256, lịch sử")]
```

Lệnh và dữ liệu đi trên hai kết nối riêng như FTP. Mỗi Client có một luồng phục vụ riêng. Khóa Supabase chỉ nằm trên máy Server.

LabFTP dựa trên mô hình FTP nhưng có lệnh riêng, nên không dùng chung được với FileZilla.

## Chạy thử

Cần JDK 22 trở lên. Mở PowerShell tại thư mục dự án, chạy lần lượt:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run_tests.ps1
java -cp build\classes doanmonhoc.DoAnMonHoc
```

Lệnh đầu biên dịch rồi chạy kiểm thử. Lệnh sau mở cửa sổ khởi chạy, bấm **Mở bản web**, bấm **Khởi động** ở Server, rồi mở Client và đăng nhập vào `127.0.0.1`.

Chưa cấu hình Supabase thì chương trình vẫn chạy với dữ liệu trong bộ nhớ và các tài khoản mẫu: `admin` / `admin123`, `sv01` / `123456`, `sv02` / `123456`. Mật khẩu mẫu ai cũng đọc được ở đây, nên chỉ dùng để chạy thử.

Cài Supabase, chạy nhiều máy, mở tường lửa và xử lý lỗi: xem [hướng dẫn cài đặt](docs/HUONG_DAN.md).

## Cấu trúc mã nguồn

```text
src/doanmonhoc/
├── server/   nhận kết nối, xử lý lệnh, phân quyền, lưu tệp
├── client/   gửi lệnh, truyền tệp, truyền tiếp
├── web/      trang web chạy ở localhost
├── ui/       giao diện Swing
├── db/       Supabase, bản lưu tạm, bản trong bộ nhớ
└── common/   giao thức, SHA-256, TLS, JSON
database/     tạo bảng và khung nhìn tiếng Việt
test/         5 bộ kiểm thử
```

## Giới hạn

- Chứng chỉ TLS do Server tự ký. Client tin ở lần kết nối đầu, các lần sau so với chứng chỉ đã nhớ.
- Máy ở mạng khác cần VPN như Tailscale. Phần này chưa được thử trên hai máy thật.
- Trang Server không hỏi mật khẩu quản trị, ai dùng được máy đó đều mở được.
- Gửi thư mục chỉ có ở bản web.
