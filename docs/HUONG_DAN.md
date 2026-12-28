# Hướng dẫn cài đặt và sử dụng

Phần giới thiệu nằm ở [README](../README.md).

## 1. Cần chuẩn bị

| Máy | Vai trò | Cần có |
|---|---|---|
| A | Server | JDK 22 trở lên, file `config.properties`, Internet để gọi Supabase |
| B | Client 1 | Java 22 trở lên |
| C (nếu có) | Client 2 | Java 22 trở lên |

Các máy phải vào cùng một mạng Wi-Fi hoặc LAN. Wi-Fi công cộng thường chặn các máy thấy nhau, nên dùng mạng phòng lab hoặc điện thoại phát hotspot. Máy ở mạng khác thì vào qua Internet, xem mục 3.1.

Kiểm tra bản Java trên từng máy:

```powershell
java -version
```

## 2. Cài đặt

### Supabase (làm một lần)

1. Mở SQL Editor của project Supabase, chạy toàn bộ [database/schema.sql](../database/schema.sql). Script tạo 4 bảng và 3 tài khoản mẫu, chạy lại không bị trùng. Muốn xem bảng bằng tiếng Việt thì chạy thêm [database/xem_tieng_viet.sql](../database/xem_tieng_viet.sql): tệp này tạo 4 khung nhìn `Tai_Khoan`, `Thong_Tin_Tep`, `Lich_Su_Truyen_Tep`, `Quyen_Tai_Tep`, bảng gốc giữ nguyên.
2. Trên máy A, sao chép `config.example.properties` thành `config.properties`, rồi điền `supabase.url` và `supabase.key`.

`supabase.key` là khóa bí mật có toàn quyền trên database. Chỉ để nó trên máy A. Không chép `config.properties` sang máy Client và không đưa lên Git.

### Tạo file chạy

Mở project bằng NetBeans, chọn **Run > Clean and Build Project** (Shift+F11). Kết quả là `dist\DoAnMonHoc.jar`.

- **Máy A:** mở PowerShell tại thư mục dự án (thư mục chứa `config.properties`), rồi chạy:

  ```powershell
  java -jar dist\DoAnMonHoc.jar
  ```

- **Máy B và C:** chỉ cần chép file `DoAnMonHoc.jar` sang, rồi chạy tại thư mục chứa nó:

  ```powershell
  java -jar DoAnMonHoc.jar
  ```

Cả ba máy phải dùng cùng một bản jar. Bản cũ chưa có mã hóa TLS nên không đăng nhập được vào Server bản mới, và ngược lại.

Lần đầu chạy, chương trình tạo thư mục `.labftp` trong thư mục người dùng Windows (ví dụ `C:\Users\TenBan\.labftp`). Ở máy Server, thư mục này giữ khóa TLS và bản lưu tạm dữ liệu Supabase. Ở máy Client, nó giữ `known_servers.properties` để nhớ chứng chỉ của Server. Không gửi thư mục này cho ai.

### Mở giao diện

Chạy jar xong sẽ hiện một cửa sổ nhỏ có ba nút:

- **Mở bản web:** mở trình duyệt tại `http://localhost:8088`. Trên trang có hai lựa chọn Server và Client.
- **Mở Mini-FTP Server**, **Mở Mini-FTP Client:** mở cửa sổ Swing như trước, dùng khi trình duyệt có trục trặc.

Giữ cửa sổ nhỏ này mở trong lúc dùng bản web, đóng nó thì trang web cũng tắt. Cổng 8088 đang bận thì chương trình dùng cổng kế tiếp và ghi địa chỉ đúng trên cửa sổ.

Mỗi máy mở trang `localhost` của chính nó. Trang web không mở được từ máy khác, nên không cần mở tường lửa cho cổng 8088. Các máy vẫn trao đổi file với nhau qua cổng 2121 và 2122–2140.

### Tài khoản mẫu

| Tên đăng nhập | Mật khẩu | Quyền |
|---|---|---|
| `admin` | `admin123` | Toàn bộ thư mục gốc |
| `sv01` | `123456` | `/my` (riêng) và `/shared` (chung) |
| `sv02` | `123456` | `/my` (riêng) và `/shared` (chung) |

## 3. Mở tường lửa trên máy A

Server dùng cổng TCP 2121 cho lệnh và 2122–2140 cho dữ liệu. Mở PowerShell bằng **Run as administrator** tại thư mục dự án, rồi chạy:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\open_firewall.ps1
```

Nếu mạng đang là Public, script hỏi có chuyển sang Private không. Chọn `y` khi đó là mạng bạn tin tưởng. Để Public thì máy khác không vào được. Script in sẵn lệnh để trả mạng về Public, hãy lưu lại.

Mở Server (bấm **Mở bản web**, rồi **Khởi động** ở Server), rồi kiểm tra từ máy B. Thay `IP_MAY_A` bằng IP hiện trên cửa sổ Server:

```powershell
Test-NetConnection IP_MAY_A -Port 2121
```

`TcpTestSucceeded : True` là thông.

Dùng xong, xóa luật tường lửa bằng PowerShell quyền Administrator:

```powershell
Remove-NetFirewallRule -DisplayName "LabFTP Server (TCP 2121-2140)"
```

### 3.1. Dùng qua Internet (máy ở mạng khác)

Cách này dùng Tailscale, một phần mềm VPN miễn phí cho cá nhân. Nó tạo một mạng riêng giữa các máy của bạn, nên máy B ở nhà vẫn thấy máy A ở phòng lab. Không phải mở cổng trên router, và người lạ trên Internet không thấy Server.

1. Trên máy A và máy B, tải Tailscale từ `https://tailscale.com/download`, cài đặt rồi đăng nhập **cùng một tài khoản**.
2. Trên máy A, xem địa chỉ VPN. Địa chỉ này bắt đầu bằng `100.`:

   ```powershell
   tailscale ip -4
   ```

3. Trên máy A, chạy lại script tường lửa ở đầu mục 3. Bản script cũ chỉ cho máy cùng LAN vào. Script hỏi về mạng Tailscale thì chọn `y`.
4. Khởi động Server **sau khi** đã bật Tailscale. Nhật ký Server có thêm đoạn **Máy ở mạng khác, qua Internet (VPN), kết nối tới: 100...**
5. Máy B kiểm tra rồi đăng nhập bằng địa chỉ `100...` đó, cổng 2121:

   ```powershell
   Test-NetConnection DIA_CHI_100_CUA_MAY_A -Port 2121
   ```

Muốn chắc là đi qua Internet, cho máy B dùng 4G của điện thoại, máy A dùng Wi-Fi. Tốc độ phụ thuộc đường lên của mạng máy gửi, nên thử bằng file nhỏ trước.

Phần này chưa được thử trên hai máy qua Tailscale thật.

## 4. Khi gặp lỗi

| Hiện tượng | Cách xử lý |
|---|---|
| Client báo hết thời gian chờ (`timed out`) | Chạy `Test-NetConnection` ở mục 3. Nếu `False`: xem lại IP, mạng Private hay Public, và hai máy có cùng mạng không |
| Client báo `Connection refused` | Server chưa bấm **Khởi động Server**, hoặc sai cổng |
| Đăng nhập được nhưng không truyền được file | Tường lửa chưa mở dải 2122–2140, chạy lại script ở mục 3 |
| Server hiện **DB: Cục bộ (chưa gắn Supabase)** | Không tìm thấy `config.properties`. Chạy lệnh `java -jar` từ thư mục dự án |
| Server hiện **Supabase: Mất mạng, dùng dữ liệu lưu tạm** | Vẫn truyền file được trong LAN. Muốn nối lại thì kiểm tra Internet của máy A, project Supabase có bị tạm ngưng không, và khóa trong `config.properties` |
| `451 Máy chủ chưa kết nối được cơ sở dữ liệu` | Máy A mất Internet hoặc Supabase bị tạm ngưng, và chưa từng lưu tạm dữ liệu. Sửa xong thì đăng nhập lại |
| `534 Máy chủ bắt buộc mã hóa TLS` hoặc `Máy chủ chưa hỗ trợ mã hóa TLS` | Hai máy dùng hai bản khác nhau. Chép cùng một `DoAnMonHoc.jar` sang cả hai |
| `Chứng chỉ của máy chủ ... khác lần trước` | Vừa đổi máy làm Server mà trùng IP cũ thì xóa tệp nêu trong thông báo rồi kết nối lại. Không đổi máy mà gặp thì đừng nhập mật khẩu, kiểm tra lại IP |
| `530 Too many failed logins` | Sai mật khẩu 5 lần. Chờ hết số giây trong thông báo, hoặc dừng rồi khởi động lại Server |
| `425 Máy chủ đang hết cổng truyền tệp` | Quá nhiều người truyền cùng lúc (dải 2122–2140 có 19 cổng). Chờ một lượt xong rồi thử lại |
| Báo `Xong a/b tệp, c tệp lỗi` | Vài file trong nhóm bị lỗi, lý do nằm cạnh tên file. Sửa xong bấm **Tiếp tục**, chỉ các file lỗi được gửi lại |
| `550 Ổ đĩa máy chủ không đủ chỗ trống` | Dọn bớt ổ đĩa chứa `lab_storage` trên máy A rồi bấm **Tiếp tục** |
| Không vào được bằng địa chỉ `100...` | Kiểm tra Tailscale đang bật và cùng tài khoản ở hai máy, chạy lại script tường lửa mới. Phần mềm diệt virus có tường lửa riêng cũng có thể chặn |
| `450 File busy` | File đang được phiên khác truyền. Chờ xong rồi thử lại |
| Trang web báo **Chương trình LabFTP trên máy này đã tắt** | Cửa sổ khởi chạy đã bị đóng. Chạy lại jar, bấm **Mở bản web** |
| **cổng 2121 đang được chương trình khác dùng** | Một Server khác đang chạy trên máy này, thường là cửa sổ Swing. Dừng nó trước |
| `552 Checksum mismatch` khi bấm Tiếp tục | File gốc đã đổi trong lúc tạm dừng. Bấm **Tiếp tục** lần nữa để truyền lại từ đầu |
| `UnsupportedClassVersionError` | Java trên máy đó cũ hơn bản 22 |

## 5. Chạy test

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run_tests.ps1
```

Script chạy 5 bộ test: băm và quyền thư mục, lớp dữ liệu, giao thức truyền file, bản web, giao diện Swing. Kết quả đúng kết thúc bằng `ALL TESTS PASSED (5/5)`.

## 6. Giới hạn hiện tại

- Chứng chỉ TLS do Server tự ký, không có tổ chức nào xác nhận. Lần kết nối đầu tiên Client tin luôn rồi ghi nhớ, nên kẻ giả mạo chen vào đúng lần đầu thì chưa phát hiện được. Muốn chắc thì so vân tay chứng chỉ trong nhật ký Server với tệp `known_servers.properties` trên máy Client.
- Mất Internet thì chưa tạo, khóa hay mở khóa tài khoản được. Khóa tài khoản thẳng trên Supabase trong lúc Server mất mạng thì phải chờ có mạng mới có hiệu lực.
- Mất mạng đúng lúc Supabase vừa ghi xong mà chưa kịp trả lời thì một dòng lịch sử có thể bị lặp khi gửi bù.
- Gửi thư mục và nhiều file một lúc chỉ có ở bản web, mỗi lượt tối đa 2000 file và thư mục, 3 file chạy cùng lúc. Bản Swing vẫn truyền từng file.
- Chưa xóa được thư mục trên Server, chỉ xóa được từng file.
- Dùng qua Internet phải cài VPN trên mọi máy, chưa có địa chỉ công khai để ai cũng vào được.
- Cổng dữ liệu chỉ nhận kết nối từ đúng địa chỉ IP đang đăng nhập. Hai người dùng chung một máy thì chưa phân biệt được.
- File đã tải lên qua app mà bị thay trực tiếp trong `lab_storage` thì không tải xuống được nữa, vì lệch mã gốc. Muốn đổi nội dung, hãy tải bản mới lên bằng app.
- Khóa tạm khi nhập sai tính theo IP và tên tài khoản. Người dò mật khẩu đổi IP thì được đếm lại từ đầu.
- Bất kỳ ai dùng được máy A đều mở được trang Server, vì trang này không hỏi mật khẩu quản trị. Cửa sổ Swing cũng vậy.
- Tên tài khoản chỉ gồm chữ thường không dấu, số và dấu `_`.
- Tên file và thư mục không được chứa `< > : " | ? *`, hoặc có đuôi `.part`.
