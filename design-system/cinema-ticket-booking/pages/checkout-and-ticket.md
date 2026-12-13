# PAGE OVERRIDE: THANH TOÁN & HIỂN THỊ VÉ ĐIỆN TỬ QR (`checkout-and-ticket`)

> Kế thừa toàn bộ quy tắc từ [MASTER.md](../MASTER.md). Dùng cho `CheckoutDialog` và `TicketResultDialog`.

---

## 1. Bước Thanh toán (`CheckoutDialog` — Modal `540px` rộng)
1. **Header:** *"Xác nhận & Thanh toán"* + pill **TTL còn lại** (`04:12`) màu vàng/đỏ đồng bộ với màn hình chính để người dùng biết còn bao nhiêu thời gian trước khi ghế hết hạn.
2. **Tóm tắt đơn hàng (Card `#27273B`, padding `14px`):**
   * Phim, Phòng, Suất chiếu, Danh sách ghế (`A1, A2`), Tổng thanh toán (`font.mono`, `18px`, màu `#FDE047`).
3. **Chọn phương thức thanh toán (3 Radio Card ngang):**
   * **Thanh toán giả lập (`MOCK`)** — Xác nhận tức thì trong demo.
   * **VNPay Sandbox (`VNPAY`)** — Mở URL thanh toán trình duyệt + chờ IPN đẩy `BOOKING_COMPLETED`.
   * **MoMo Sandbox (`MOMO`)** — Tạo URL/QR MoMo + chờ IPN đẩy `BOOKING_COMPLETED`.
4. **Khu vực chờ cổng thanh toán (sau `INIT_PAYMENT`):**
   * Hiển thị `BookingId` (`font.mono`), số tiền, trạng thái `PENDING_PAYMENT`.
   * Nếu chọn `MOCK`: hiện nút chính *"Xác nhận thanh toán ngay"* (`CONFIRM_PAYMENT`).
   * Nếu chọn `VNPAY` / `MOMO`: hiện ảnh mã QR thanh toán (`ZXing` render từ `qrData`), nút *"Mở trang thanh toán trên trình duyệt"* (`Desktop.browse`), nút *"Kiểm tra trạng thái"* (`CHECK_PAYMENT_STATUS`), và tự động chuyển màn hình vé ngay khi `onBookingCompleted` được Server đẩy về!
   * Nút phụ *"Hủy đơn & Trả ghế"* (`CANCEL_BOOKING`) luôn sẵn sàng.

---

## 2. Màn hình Vé điện tử (`TicketResultDialog` — Modal `560px` rộng)
* **Banner thành công:** Nền `#14532D`, viền `#22C55E`, tiêu đề *"Đặt vé thành công!"* + thông báo đã gửi email/SMS (nếu cấu hình).
* **Thẻ vé điện tử (Scrollable list nếu mua nhiều ghế, nền `#1B1B30`, viền `#CA8A04`):**
  * **Bên trái:** Khung nền trắng `#FFFFFF` (padding `10px`, bo góc `8px`) chứa **ảnh mã QR PNG (`140 x 140px`)** sinh bằng `ZXing` từ `ticket.getQrContent()` *(nền trắng bắt buộc để camera/máy quét QR đọc được chuẩn 100%!)*.
  * **Bên phải:**
    * Mã vé (`TK-...`, `font.mono`, màu `#FDE047`).
    * Tên phim, Phòng chiếu, Thời gian chiếu, Mã ghế + Loại ghế (`VIP`/`STANDARD`), Giá vé (`VND`).
    * Chuỗi `QrContent` thu gọn bên dưới cho giảng viên kiểm tra đối chiếu với SQL Server `dbo.Tickets`.
* **Nút đáy:** *"Đóng & Tiếp tục đặt vé"* (đóng modal và tự làm mới sơ đồ ghế màn hình chính).
