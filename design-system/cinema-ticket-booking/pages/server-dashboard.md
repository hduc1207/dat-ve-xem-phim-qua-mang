# PAGE OVERRIDE: TRANG QUẢN TRỊ SERVER THỜI GIAN THỰC (`server-dashboard`)

> Kế thừa toàn bộ quy tắc từ [MASTER.md](../MASTER.md) kết hợp nguyên tắc **Enterprise Dense Table & Real-Time Ops Monitoring** từ `ui-ux-pro-max`. Phục vụ Mục 3.7 trong `diem_yeu.md`.

---

## 1. Bố cục tổng thể (`1200 x 760`, nền `#0F0F23`)

1. **Header Bar (`NORTH`, cao `56px`, nền `#14142B`):**
   * Trái: Tiêu đề *"Cinema Server Monitor"* + Badge trạng thái dịch vụ (`TCP/TLS :8888`, `UDP Discovery :8889`, `HTTP Callback :8080`, `SQL Pool OK`).
   * Phải: Đồng hồ Server UTC/Local + Nút *"Làm mới thống kê"* + Nút *"Tạm dừng Log"*.

2. **Hàng KPI Cards (`NORTH-SUB`, 4 thẻ ngang đều nhau bằng `GridLayout(1, 4, 14, 0)`):**
   Mỗi card nền `#1B1B30`, bo góc `10px`, padding `16px`, số liệu dùng `font.mono` `24px`:
   * **Card 1 — Client Online:** Số kết nối TCP/TLS đang mở + số phiên `DETACHED` đang chờ reconnect trong Grace Period.
   * **Card 2 — Ghế đang giữ (`HOLDING`):** Tổng ghế đang giữ tạm thời theo TTL.
   * **Card 3 — Vé đã phát hành:** Tổng bản ghi `dbo.Tickets` (từ `BookingRepository.getServerStats`).
   * **Card 4 — Doanh thu (`VND`):** Tổng doanh thu thực tế từ vé đã bán (`#22C55E` / `#FDE047`).

3. **Vùng trung tâm (`CENTER`, `JSplitPane` ngang hoặc Tab/2 cột):**
   * **Bảng Phiên Client trực tuyến (`JTable` mật độ cao, row height `36px`):**
     * Cột: `ClientId` (`font.mono`), `Địa chỉ IP`, `Tài khoản (Email)`, `Suất đang xem`, `Trạng thái` (`ONLINE` xanh / `DETACHED (Grace)` cam).
     * **Quy tắc mật độ bảng:** Canh lề phải với số, canh trái với chữ, dùng `font.mono` cho ID/IP, màu nền xen kẽ nhẹ (`#1B1B30` / `#21213A`), viền phân cách mảnh `#334155`.
   * **Bảng Ghế đang giữ / Thống kê theo Suất chiếu (`JTable`):**
     * Hiển thị từng `ShowtimeId`, Phim, Số ghế `AVAILABLE` / `HOLDING` / `BOOKED`, tỷ lệ lấp đầy (`JProgressBar` kèm % dạng text để không phụ thuộc màu).

4. **Khung Log Mạng Thời Gian Thực (`SOUTH`, cao `190px`, nền `#0A0A18`, font `Consolas` `12px`):**
   * Hiển thị luồng sự kiện từ `ClientSessionRegistry.SessionListener` (`onClientConnected`, `onSessionDetached`, `onSessionResumed`, `onSeatsBroadcasted`, `onClientDisconnected`) với timestamp và màu phân loại mức độ (`INFO`, `WARN`, `ERROR`).
   * **Bắt buộc:** Giới hạn tối đa số dòng log giữ trong bộ nhớ (ví dụ `500` dòng gần nhất) và mọi cập nhật đều đẩy qua `SwingUtilities.invokeLater(...)`.
