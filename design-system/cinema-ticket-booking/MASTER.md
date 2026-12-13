# DESIGN SYSTEM MASTER — CINEMA TICKET BOOKING (JAVA SWING + FLATLAF)

> **Nguồn khởi tạo:** Tổng hợp từ `ui-ux-pro-max` (`--design-system`, domain `color`, `typography`, `ux`, `chart`, stack `javafx` enterprise theme rules) và hiệu chỉnh chuyên biệt cho **Java 24 Swing + FlatLaf 3.4.1** trên Windows.
>
> **Quy tắc truy xuất phân cấp:** Khi code bất kỳ màn hình nào, đọc file `MASTER.md` này trước, sau đó kiểm tra file override tương ứng trong `pages/<ten-man-hinh>.md`. Nếu có xung đột, quy tắc ở file page được ưu tiên.

---

## 1. Định hướng thẩm mỹ & Design Dials

| Thuộc tính | Giá trị | Lý do áp dụng |
| :--- | :--- | :--- |
| **Theme chủ đạo** | **Cinematic Dark Theater** (`FlatDarkLaf` tùy biến) | Hợp ngữ cảnh rạp chiếu phim, làm nổi bật màu trạng thái ghế (`AVAILABLE`, `HOLDING`, `BOOKED`) và ảnh QR/Poster. |
| **Layout Pattern** | **Enterprise App Shell + 3-Step Funnel** | Thanh trạng thái mạng trên cùng (TLS, UDP, Session) + quy trình chọn Phim/Suất → Giữ ghế → Thanh toán/Xuất vé mạch lạc. |
| **Variance** | `5 / 10` (Balanced / Modern) | Bố cục rõ ràng, dễ căn chỉnh bằng `BorderLayout` / `GridBagLayout` / `MigLayout` (hoặc Grid/Box thuần Swing). |
| **Motion** | `3 / 10` (Subtle) | Không dùng animation nặng trên Swing EDT; chỉ đổi màu hover/focus tức thì, progress ring/countdown mượt theo giây. |
| **Density** | `7 / 10` (Standard-Compact Desktop) | Vừa đủ thoáng cho thẻ phim/sơ đồ ghế, vừa đủ chặt (`36px` row height) cho bảng Client & Doanh thu ở Server Dashboard. |

---

## 2. Hệ thống màu sắc (Color Tokens & Tương phản WCAG AA)

> **Nguyên tắc sống còn:** Toàn bộ màu sắc phải đặt tập trung trong `CinemaTheme.java` và file `CinemaDarkLaf.properties` — **tuyệt đối không** hardcode `new Color(...)` rải rác trong các `JPanel`.

### 2.1. Bảng màu nền & chữ (Core Surfaces & Text)

| Token Name | Hex | Dùng cho FlatLaf / Swing | Ghi chú tương phản |
| :--- | :--- | :--- | :--- |
| `bg.canvas` | `#0F0F23` | `Panel.background`, nền chính Frame | Nền sâu Midnight Navy giảm chói mắt |
| `bg.surface` | `#1B1B30` | Card phim, vùng sơ đồ ghế, panel tóm tắt | Tách khối rõ trên nền `#0F0F23` |
| `bg.elevated` | `#27273B` | `TextField.background`, `ComboBox`, Header bảng, Hover card | Bề mặt tương tác cấp 2 |
| `bg.topbar` | `#14142B` | Thanh Top Header + Status Bar mạng | Cố định nhận diện kết nối |
| `border.subtle` | `#334155` | Viền card, `JSeparator`, lưới bảng | Rõ trên nền tối |
| `border.focus` | `#4338CA` | `Component.focusColor`, viền ô đang focus | Kết hợp focus border `2px` |
| `text.primary` | `#F8FAFC` | Tiêu đề, chữ chính (`Label.foreground`) | Tương phản **> 14:1** trên `#1B1B30` |
| `text.secondary` | `#CBD5E1` | Mô tả phụ, thông số suất chiếu | Tương phản **> 9:1** trên `#1B1B30` |
| `text.muted` | `#94A3B8` | Nhãn phụ, chú thích, placeholder | Tương phản **> 5.5:1** trên `#1B1B30` |

### 2.2. Màu thương hiệu & Hành động (Brand & CTA)

| Token Name | Hex | Dùng cho Swing |
| :--- | :--- | :--- |
| `brand.primary` | `#1E1B4B` | Nền nút phụ nổi bật, badge suất chiếu |
| `brand.secondary` | `#312E81` | Nền tab đang chọn, header nhóm |
| `accent.gold` | `#CA8A04` | Nút CTA chính (*"Giữ ghế"*, *"Thanh toán ngay"*), ghế của tôi |
| `accent.gold.hover` | `#EAB308` | Hover của nút CTA chính |
| `accent.onGold` | `#0F172A` | Chữ đậm trên nền vàng `#CA8A04` (tương phản **> 7:1**, dễ đọc hơn chữ trắng!) |

### 2.3. Màu trạng thái Ghế ngồi (Seat Semantic Tokens — Bắt buộc kèm ký hiệu/viền)

> **Quy tắc Accessibility:** Không bao giờ phân biệt trạng thái chỉ bằng màu sắc. Mỗi nút ghế (`SeatButton`) phải kết hợp **Màu nền + Viền + Chữ/Tag trạng thái + Tooltip**.

| Trạng thái (`SeatStatus` / Loại) | Nền (`Fill`) | Viền (`Border`) | Chữ (`Foreground`) | Quy ước hiển thị & Tương tác |
| :--- | :--- | :--- | :--- | :--- |
| **`AVAILABLE` (Thường)** | `#14532D` | `#22C55E` (1.5px) | `#DCFCE7` | Hover sáng lên `#166534`; bấm để chọn (tối đa 8 ghế) |
| **`AVAILABLE` (Đang chọn local trước khi Hold)** | `#1D4ED8` | `#60A5FA` (2px) | `#FFFFFF` | Đánh dấu check góc nhỏ; sẵn sàng bấm nút *"Giữ ghế"* |
| **`AVAILABLE` (`VIP` tier)** | `#1E1B4B` | `#EAB308` (1.5px) | `#FEF08A` | Hiển thị phụ đề `VIP` nhỏ hoặc icon ngôi sao vector |
| **`AVAILABLE` (`COUPLE` tier)** | `#3B0764` | `#C084FC` (1.5px) | `#F3E8FF` | Rộng gấp đôi ghế thường (`gridwidth = 2`) |
| **`HOLDING` (Của tôi — `isMyHeldSeat`)** | `#CA8A04` | `#FDE047` (2px) | `#0F172A` | Chữ đậm + dấu `*`; bấm lại hoặc chọn *"Nhả ghế"* để trả |
| **`HOLDING` (Người khác giữ)** | `#334155` | `#64748B` (1px nét đứt) | `#CBD5E1` | Không cho chọn; tooltip: *"Đang được khách khác giữ"* |
| **`BOOKED` (Đã bán)** | `#450A0A` | `#991B1B` (1px) | `#FCA5A5` | Vô hiệu hóa (`setEnabled(false)`), kèm dấu gạch chéo / `X` |

### 2.4. Màu trạng thái Mạng & Hệ thống (Network & Feedback Tokens)

| Trạng thái | Màu (`Hex`) | Text đi kèm bắt buộc | Dùng ở đâu |
| :--- | :--- | :--- | :--- |
| **`ONLINE` / `TLS ON`** | `#22C55E` | `ONLINE • TLSv1.3` | Status badge trên Top Bar Client & Dashboard |
| **`RECONNECTING` / `Cảnh báo TTL < 30s`** | `#F59E0B` | `Đang kết nối lại (lần X/5)...` | Banner cảnh báo cam + đồng hồ đếm ngược sắp hết giờ |
| **`OFFLINE` / `SESSION_EXPIRED` / `Lỗi`** | `#EF4444` | `Mất kết nối` / `Phiên hết hạn` | Inline error text + nút *"Kết nối lại"* |
| **`INFO` / `UDP Discovery`** | `#38BDF8` | `Đã tìm thấy Server (RTT: 3ms)` | Hộp thoại chọn Server LAN |

---

## 3. Hệ thống Typography (Chuẩn tiếng Việt trên Windows Swing)

Font chọn theo `ui-ux-pro-max` (`Inter` / `Fira Code`), kèm fallback chuẩn Windows hỗ trợ đầy đủ dấu tiếng Việt (`Segoe UI` + `Consolas`) để tuyệt đối không lỗi ô vuông (`□`):

| Role | Font Family Stack | Size | Weight | Dùng cho |
| :--- | :--- | :--- | :--- | :--- |
| `font.display` | `Inter`, fallback `Segoe UI` | `22px` | `Bold` | Tên ứng dụng, tiêu đề màn hình lớn |
| `font.h2` | `Inter`, fallback `Segoe UI` | `17px` | `SemiBold / Bold` | Tiêu đề panel (`Sơ đồ ghế`, `Thanh toán`) |
| `font.h3` | `Inter`, fallback `Segoe UI` | `14px` | `SemiBold` | Tên phim trong thẻ, tiêu đề bảng |
| `font.body` | `Inter`, fallback `Segoe UI` | `13px` | `Plain` | Nhãn form, mô tả, nội dung bảng |
| `font.caption` | `Inter`, fallback `Segoe UI` | `11.5px` | `Plain` | Chú thích ghế, trạng thái phụ, timestamp |
| `font.mono` | `Fira Code`, fallback `Consolas` | `13px` | `Bold` | Mã ghế (`A1`), `BookingId`, `ClientId`, đồng hồ `04:45`, `IP:Port`, `TicketCode` |

---

## 4. Khoảng cách, Bo góc & Kích thước chuẩn (Spacing & Geometry)

Dựa trên nhịp **4px / 8px**:
* **Khoảng cách chuẩn:** `4`, `8`, `12`, `16`, `24`, `32` (`CinemaSpacing` constants).
* **Padding container:** Card `16px`, Panel chính `20px–24px`, Dialog `24px`.
* **Bo góc (FlatLaf UIManager):**
  * `Component.arc = 10`
  * `Button.arc = 10`
  * `TextComponent.arc = 8`
  * `CheckBox.arc = 6`
  * `ScrollBar.thumbArc = 999` (`ScrollBar.width = 10`)
* **Kích thước tối thiểu (Desktop ergonomics):**
  * Chiều cao nút hành động chuẩn: `38px` (`42px` cho CTA chính).
  * Chiều cao ô nhập liệu (`JTextField`, `JPasswordField`): `38px`.
  * Kích thước ô ghế trên sơ đồ: tối thiểu `52 x 44px` (`COUPLE`: `110 x 44px`), khoảng hở giữa các ghế `6px–8px`.
  * Chiều cao dòng `JTable`: `36px` (padding ô ngang `12px`).
  * Kích thước cửa sổ Client tối thiểu: `1120 x 720` (khuyến nghị mở mặc định `1280 x 800`).
  * Kích thước cửa sổ Server Dashboard tối thiểu: `1160 x 740`.

---

## 5. Kiến trúc Component & Quy tắc kỹ thuật Java Swing (Bắt buộc)

1. **Quản lý Theme tập trung (`CinemaTheme.java`):**
   * Gọi `FlatDarkLaf.registerCustomDefaultsSource("com.cinema.ui.theme")` (nếu dùng `.properties`) và `FlatDarkLaf.setup()` **trước khi tạo bất kỳ `JFrame` nào** trên `SwingUtilities.invokeLater(...)`.
   * Không gán trực tiếp `new Color(...)` trong View; luôn trỏ qua `ThemeTokens`.
2. **Tuân thủ tuyệt đối Event Dispatch Thread (Mục 2.10 trong `diem_yeu.md`):**
   * Toàn bộ sự kiện từ `ClientEventListener` (`onSeatsUpdated`, `onBookingCompleted`, `onHoldCountdownTick`, `onHoldExpired`, `onDisconnected`, `onReconnecting`, `onReconnected`, `onSessionExpired`) và `ClientSessionRegistry.SessionListener` (bên Server Dashboard) chạy trên **luồng mạng nền**.
   * **Bắt buộc** bọc mọi thao tác cập nhật Swing component bên trong `SwingUtilities.invokeLater(() -> { ... })`.
3. **Không đóng băng UI khi gọi mạng (`SwingWorker`):**
   * Mọi thao tác gọi `BookingController` (`discoverLanServers`, `connect`, `login`, `register`, `getMovies`, `getSeats`, `holdSeats`, `releaseSeats`, `initPayment`, `confirmMockPayment`) phải chạy trong `SwingWorker<T, Void>`:
     * Disable nút bấm + hiện trạng thái *"Đang xử lý..."* trước khi chạy `execute()`.
     * Khôi phục nút + hiển thị kết quả hoặc inline error banner trong `done()`.
4. **Không dùng Emoji làm Icon:**
   * Tuyệt đối không chèn `🎬`, `🔒`, `✅`, `⚠️` vào chữ trên `JButton`/`JLabel` (Windows Swing render emoji xám/lệch font).
   * Dùng icon vẽ vector bằng `Graphics2D` (`VectorIcons.java`: icon khóa TLS, chấm trạng thái mạng, wifi/UDP, ghế, QR, cảnh báo) với nét vẽ đồng nhất `1.75f` — không cần thêm dependency mới ngoài `flatlaf:3.4.1` đã có trong `pom.xml`.
5. **Thân thiện bàn phím & Phản hồi lỗi:**
   * Mọi form phải có label rõ ràng phía trên ô nhập (`top-aligned`), lỗi validation hiện **ngay dưới ô nhập** màu `#EF4444` (kèm focus vào ô lỗi đầu tiên) — không dùng `JOptionPane.showMessageDialog` cho mọi lỗi nhỏ.
   * Gắn `getRootPane().setDefaultButton(...)` cho nút Submit chính và phím `ESC` để đóng modal/dialog.
   * Mọi nút bấm đều gắn `Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)` (trừ nút `disabled`).

---

## 6. Danh sách màn hình & Page Overrides

| File Page Override | Màn hình | Vai trò chính |
| :--- | :--- | :--- |
| [pages/connect-and-auth.md](pages/connect-and-auth.md) | Kết nối Server & Đăng nhập / Đăng ký | Dò UDP LAN, chọn IP/Port, xem trạng thái TLS, tab Đăng nhập / Đăng ký |
| [pages/seat-booking.md](pages/seat-booking.md) | Đặt vé chính (Phim → Suất → Sơ đồ ghế) | Danh sách phim/suất, sơ đồ ghế realtime + màn hình chiếu, thanh giữ ghế & đồng hồ TTL |
| [pages/checkout-and-ticket.md](pages/checkout-and-ticket.md) | Thanh toán & Vé điện tử QR | Chọn `MOCK` / `VNPAY` / `MOMO`, quét/mở URL thanh toán, hiển thị ảnh PNG QR (ZXing) & lưu/in vé |
| [pages/server-dashboard.md](pages/server-dashboard.md) | Trang quản trị Server (`ServerDashboard`) | KPI thời gian thực (Online, Ghế đang giữ, Tổng vé, Doanh thu), bảng Client & log sự kiện mạng |
