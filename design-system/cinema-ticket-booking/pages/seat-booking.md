# PAGE OVERRIDE: MÀN HÌNH ĐẶT VÉ CHÍNH & SƠ ĐỒ GHẾ REALTIME (`seat-booking`)

> Kế thừa toàn bộ quy tắc từ [MASTER.md](../MASTER.md). Đây là màn hình làm việc chính của Client sau khi kết nối & đăng nhập thành công.

---

## 1. Kiến trúc App Shell (3 vùng cố định)

Sử dụng `BorderLayout` trên cửa sổ `1280 x 800`:

1. **Top Bar (`NORTH`, cao `56px`, nền `#14142B`, viền dưới `1px #334155`):**
   * **Trái:** Logo vector + tên rạp + tên người dùng đang đăng nhập (`Nguyen Van A`).
   * **Giữa:** Pill trạng thái kết nối mạng (`ONLINE • TLSv1.3 • CLI-XXXXXXXX`) — tự đổi sang màu `#F59E0B` khi đang Auto-Reconnect (`Đang kết nối lại lần 1/5...`) hoặc `#EF4444` khi mất phiên.
   * **Phải:** Nút *"Làm mới"* (`GET_SEATS`), nút *"Đơn chờ"* (nếu có), nút *"Đăng xuất"*.

2. **Sidebar Trái (`WEST`, rộng `320px`, nền `#1B1B30`, chia 2 phần dọc):**
   * **Phần trên (55%):** Danh sách Phim (`JList` với custom `ListCellRenderer` card gọn: Tên phim đậm `14px`, Thể loại + Thời lượng + Nhãn tuổi `T13`/`T18`/`P` dạng pill).
   * **Phần dưới (45%):** Danh sách Suất chiếu của phim đang chọn (Phòng chiếu, Giờ bắt đầu, Giá cơ bản `VND`). Chọn suất nào sẽ gọi `GET_SEATS` và tải sơ đồ ghế ngay bên phải.

3. **Vùng chính (`CENTER`, nền `#0F0F23`, `BorderLayout`):**
   * **Banner trên cùng của `CENTER`:** Thanh chú thích trạng thái ghế (đủ 6 mẫu: Trống, Đang chọn, Ghế VIP, Ghế Đôi, Tôi đang giữ `*`, Khách khác giữ `!`, Đã bán `X`).
   * **Giữa (`JScrollPane` căn giữa):**
     * Thanh cong/dải sáng mô phỏng **MÀN HÌNH CHIẾU (`SCREEN`)** ở phía trên cùng.
     * Lưới ghế (`GridBagLayout` hoặc `JPanel` theo hàng `A, B, C, D, E` + nhãn hàng bên trái/phải):
       * Mỗi ghế là custom `SeatButton` (`54 x 44px`, ghế `COUPLE` rộng `116 x 44px`), hiển thị mã ghế `A1` + ký hiệu trạng thái.
   * **Cột Tóm tắt bên phải (`EAST`, rộng `310px`, nền `#1B1B30`, padding `20px`):**
     * Thông tin suất đang xem (Tên phim, Phòng, Giờ chiếu).
     * **Đồng hồ đếm ngược TTL nổi bật (`font.mono`, `26px`)**: mặc định ẩn hoặc `--:--`, khi có ghế `HOLDING` hiện `04:59` màu `#CA8A04` (chuyển sang `#EF4444` khi `< 30 giây`).
     * Danh sách ghế đã chọn / đang giữ + giá từng ghế + **Tổng tiền (`font.mono` đậm)**.
     * 2 nút hành động dưới đáy:
       * Nút chính (`accent.gold`, cao `42px`): *"Giữ ghế đã chọn"* (khi chọn ghế `AVAILABLE`) → chuyển thành *"Tiến hành thanh toán"* (khi đang có ghế `HOLDING` của mình).
       * Nút phụ (viền `#334155`, cao `38px`): *"Nhả ghế đang giữ"* (chỉ bật khi đang giữ ghế).

---

## 2. Quy tắc cập nhật Realtime & EDT
* Khi nhận `SEAT_UPDATED` từ `ClientEventListener`:
  * **Bắt buộc** chạy qua `SwingUtilities.invokeLater(...)`.
  * Chỉ cập nhật đúng các nút ghế trong `event.getUpdatedSeats()` và làm mới panel tóm tắt (không dựng lại toàn bộ lưới giao diện gây giật/mất scroll).
* Khi nhận `onHoldExpired()`: xóa trạng thái giữ local, cập nhật label đồng hồ thành *"Hết thời gian giữ ghế"* màu `#EF4444` và gọi làm mới `GET_SEATS`.
* Khi đang `RECONNECTING`: khóa tạm nút *"Giữ ghế"* / *"Thanh toán"* và hiện banner cam mỏng phía dưới Top Bar; ngay khi `onReconnected` thành công thì tự gọi lại `GET_SEATS` để đồng bộ trạng thái mới nhất sau thời gian rớt mạng.
