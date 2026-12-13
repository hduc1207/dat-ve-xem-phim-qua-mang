# PAGE OVERRIDE: MÀN HÌNH KẾT NỐI LAN & XÁC THỰC (`connect-and-auth`)

> Kế thừa toàn bộ quy tắc từ [MASTER.md](../MASTER.md). Áp dụng cho bước đầu khi mở Client (`ConnectionDialog` + `AuthPanel`).

---

## 1. Bố cục & Cấu trúc màn hình
* **Kiểu bố cục:** Centered Card (`460px` chiều rộng tối đa, bo góc `14px`, padding `28px`) đặt giữa nền `#0F0F23`.
* **Thành phần từ trên xuống:**
  1. **Header thương hiệu:** Logo vector rạp chiếu phim + tên *"Cinema Booking Client"* + badge trạng thái mạng ở góc trên phải (`TLSv1.3 ON` / `OFF`).
  2. **Khối kết nối Server (Collapsible hoặc Step 1 trước khi Auth):**
     * Nút phụ *"Quét Server trong LAN (UDP 8889)"* (`SwingWorker`) → danh sách `JComboBox` / list các Server tìm được (`Cinema Booking Server — 192.168.1.x:8888 (TLS • 3ms)`).
     * Ô nhập `Host : Port` cho phép nhập tay khi demo qua mạng khác subnet.
     * Nút *"Kết nối"* (`accent.gold`) chuyển sang trạng thái đã kết nối và mở khóa tab Đăng nhập / Đăng ký.
  3. **Khối Xác thực (`JTabbedPane` 2 tab: `Đăng nhập` | `Đăng ký`):**
     * **Tab Đăng nhập:** Email, Mật khẩu (`JPasswordField` kèm nút con mắt hiện/ẩn mật khẩu), nút chính *"Đăng nhập"*. Có dòng gợi ý nhỏ tài khoản demo nếu bật dev mode.
     * **Tab Đăng ký:** Họ tên, Email, Số điện thoại, Mật khẩu (`>= 6 ký tự`), nút chính *"Tạo tài khoản & Đăng nhập"*.

---

## 2. Quy tắc UX & Validation riêng cho trang này
* **Inline Validation:** Mỗi ô nhập có label riêng (`text.secondary`, `12.5px`) và 1 `JLabel` thông báo lỗi (`#EF4444`, `11.5px`) ngay bên dưới; không bật popup cho lỗi thiếu email hoặc sai định dạng.
* **Khóa nút khi gọi mạng:** Khi bấm *"Quét LAN"*, *"Kết nối"*, hay *"Đăng nhập"*, disable nút + đổi text thành *"Đang xử lý..."* cho đến khi `SwingWorker.done()`.
* **Xử lý lỗi Rate-Limit / Sai mật khẩu:** Hiển thị banner cảnh báo `#EF4444` ngay đầu form (giữ nguyên email vừa nhập, xóa hoặc focus lại ô mật khẩu để nhập lại nhanh).
* **Phím tắt:** Nhấn `Enter` ở ô mật khẩu tự kích hoạt nút Submit của tab đang mở.
