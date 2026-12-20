# Hệ Thống Đặt Vé Xem Phim Qua Mạng (Cinema Ticket Booking System)

Dự án Lập trình mạng (**Java 24 / Maven Multi-module**) áp dụng kiến trúc **Client – Server qua TCP/TLS Socket song công đa luồng**, kết hợp **UDP LAN Discovery**, xử lý đồng bộ hóa tránh tranh chấp ghế (**Race Condition**), lưu trữ bền vững trên **Microsoft SQL Server (`CinemaBookingDB`)**, và tích hợp cổng thanh toán VietQR (**payOS**), gửi vé điện tử mã QR qua **Email (SMTP TLS)** và **SMS (Twilio)**.

> Tài liệu này tổng hợp đầy đủ kiến trúc, luồng hoạt động, kỹ thuật cốt lõi, bảo mật, cấu trúc module, CSDL và hướng dẫn vận hành để các thành viên trong nhóm tham khảo viết báo cáo và demo.

---

## 1. Kiến trúc tổng thể & Hiện trạng 3 Module Maven

Dự án được tổ chức thành 3 module trong [pom.xml](pom.xml):

### 1.1. Module `cinema-shared` (`com.cinema.shared`)
Chứa toàn bộ hợp đồng giao tiếp và thực thể dữ liệu dùng chung (`implements Serializable`, `serialVersionUID = 1L`, không phụ thuộc thư viện ngoài):
* **`enums/`**:
  * `MessageType` (21 loại lệnh):
    * Xác thực & Phiên: `REGISTER`, `LOGIN`, `LOGOUT`, `RESUME_SESSION`, `FORGOT_PASSWORD`, `RESET_PASSWORD`.
    * Tra cứu: `GET_MOVIES`, `GET_SHOWTIMES`, `GET_SEATS`.
    * Giữ ghế & Đặt vé 2 bước: `HOLD_SEATS`, `RELEASE_SEATS`, `INIT_PAYMENT`, `CHECK_PAYMENT_STATUS`, `CANCEL_BOOKING`, `GET_MY_BOOKINGS`.
    * Server Push (Server chủ động đẩy): `WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`.
    * Hệ thống: `PING`, `PONG`, `DISCONNECT`.
  * `SeatStatus`: `AVAILABLE`, `HOLDING`, `BOOKED`.
  * `SeatType`: `STANDARD` (x1.0), `VIP` (x1.25), `COUPLE` (x2.0).
  * `BookingStatus`: `PENDING_PAYMENT`, `PAID`, `PAID_EXPIRED`, `CANCELLED`, `EXPIRED`, `FAILED`.
  * `PaymentMethod`: `PAYOS` (`"Chuyển khoản VietQR (payOS)"`).
  * `ErrorCode`: mã lỗi chuẩn hóa (`TICKET_SOLD_OUT`, `SEAT_HOLD_EXPIRED`, `AUTH_FAILED`, `EMAIL_ALREADY_EXISTS`, `UNAUTHORIZED`, `SESSION_EXPIRED`, `BOOKING_INVALID_STATE`, `PAYMENT_FAILED`, `NETWORK_TIMEOUT`, `SERVER_ERROR`, ...).
* **`exception/`**: `CinemaException` (gốc), `TicketSoldOutException`, `SeatHoldExpiredException`, `AuthException`, `InvalidBookingException`, `NetworkTimeoutException`.
* **`model/`**: `User` (tự chuẩn hóa email bằng `normalizeEmail`), `Movie`, `CinemaRoom`, `Showtime`, `Seat` (có copy constructor tạo snapshot an toàn khi broadcast), `Ticket`.
* **`protocol/` & `protocol/dto/`**:
  * `Message` (gắn `requestId`, `type`, `senderId`, `success`, `errorCode`, `errorSeatIds`, `payload`, `timestamp`).
  * `TlsContextFactory`: khởi tạo `SSLContext` PKCS12, ép giao thức mạnh `TLSv1.3` / `TLSv1.2`.
  * `DiscoveryProtocol`: khuôn dạng gói tin UDP tìm Server trong mạng LAN (`CINEMA_DISCOVER_V1|<nonce>` và `CINEMA_SERVER_V1|<nonce>|<tcpPort>|<tlsEnabled>|<serverName>`).
  * `SerializationFilter`: bộ lọc `ObjectInputFilter` whitelist chống tấn công Java Deserialization.
  * Bộ DTO: `WelcomeEvent`, `LoginRequest`, `RegisterRequest`, `ResetPasswordRequest`, `AuthResponse` (kèm `sessionToken`), `ResumeSessionRequest`, `ResumeSessionResponse`, `HoldSeatRequest`, `HoldSeatResponse`, `ReleaseSeatRequest`, `ConfirmBookingRequest`, `PaymentInitResponse`, `BookingResultResponse`, `BookingSummary`, `SeatUpdateEvent`, `ServerStatsSnapshot`.
* **`util/`**: `ConsoleEncoding` (chuẩn hóa `System.out`/`System.err` sang UTF-8 trên Windows).

### 1.2. Module `cinema-server` (`com.cinema.server`)
* **Khởi chạy & Cấu hình (`config/`, `resources/`)**:
  * `ServerApplication` & `ServerGuiApplication`: điểm khởi chạy Server (hỗ trợ `--headless` để tắt GUI), lắp ráp toàn bộ dịch vụ và `shutdown-hook` giải phóng tài nguyên.
  * `AppConfig`: nạp cấu hình từ `application.properties` kết hợp `.env` qua `dotenv-java` (tìm ở thư mục gốc hoặc `cinema-server/.env`), cho phép ghi đè qua biến môi trường các thông số TLS, DB (`DB_TRUST_SERVER_CERTIFICATE`), payOS (`PAYOS_*`), SMTP (`SMTP_*`), Twilio và thời gian giữ ghế/thanh toán (`SEAT_HOLD_DURATION_SECONDS`, `PAYMENT_LINK_TTL_SECONDS`, `PAYMENT_CONFIRM_MARGIN_SECONDS`, `SEAT_CLEANUP_INTERVAL_SECONDS`).
  * `DatabaseManager`: quản lý Connection Pool **HikariCP** (`maxSize = 20`) tới SQL Server và chuẩn hóa đọc/ghi `Instant` theo múi giờ **UTC** vào `DATETIME2`.
  * **Script DB (`resources/db/`)**:
    * [cinema_booking_full.sql](cinema-server/src/main/resources/db/cinema_booking_full.sql): **1 file script đầy đủ hợp nhất** cho toàn bộ dự án (idempotent — tự tạo `CinemaBookingDB`, 8 bảng, index, toàn bộ migration mới nhất và dữ liệu mẫu gồm 4 tài khoản khách hàng, 6 phim, 4 phòng chiếu, 10 suất chiếu, 320 ghế và 2 đơn vé mẫu).
    * Các file lẻ cũ vẫn giữ để tham khảo lịch sử phát triển (`cinema_booking_db.sql`, `migration_user_auth.sql`, `migration_bookings_high_fixes.sql`, `migration_payos.sql`, `seed_more_demo_data.sql`).
* **Tầng Truy vấn SQL Server (`repository/`)**:
  * `UserRepository`, `MovieRepository`, `ShowtimeRepository`, `SeatRepository` (giữ ghế *All-or-Nothing* trong SQL Transaction, sắp xếp `seatIds` chống deadlock, đếm ghế đang giữ, gia hạn giữ ghế, thu hồi theo suất chiếu, thống kê theo suất chiếu), `BookingRepository` (lưu `SeatIds` + `HeldByClientId` phục vụ khôi phục khi restart, xuất vé + `QrContent`, `PAID_EXPIRED`, thống kê vé & doanh thu).
* **Lõi Mạng & Giám sát (`network/`, `monitor/`, `gui/`)**:
  * `SocketServer`: mở `SSLServerSocket` (`TLSv1.3`/`TLSv1.2`, cổng `8888`) trên **Virtual Threads (Java 24)**, giới hạn kết nối đồng thời qua `Semaphore(200)`, timeout đọc socket `60s`.
  * `UdpDiscoveryServer`: lắng nghe UDP Broadcast ở cổng `8889` trên Virtual Thread và trả lời cổng TCP + trạng thái TLS cho Client trong LAN.
  * `ClientHandler`: tách 3 vai trò per-client (luồng đọc xử lý ngay `PING`/`RESUME_SESSION`, worker Virtual Thread với `MAX_INFLIGHT_REQUESTS = 16`, và `writerThread` đọc `LinkedBlockingQueue(128)` để ngắt slow client nếu đầy hàng đợi).
  * `ClientSessionRegistry`: quản lý danh sách online, cấp **Session Token** 256-bit, giữ phiên + ghế trong **Grace Period (`30s`)** khi đứt mạng đột ngột (kèm đệm tối đa `16` gói Push), và phát broadcast `SEAT_UPDATED` / `BOOKING_COMPLETED`.
  * `ClientActivityMonitor`: ghi nhận sự kiện kết nối, thao tác gần nhất, ghế đang giữ + đếm ngược còn lại, trạng thái thanh toán và lịch sử thao tác riêng của từng Client (`500` sự kiện toàn cục, `100` sự kiện/Client).
  * `ServerDashboardFrame`: giao diện quản trị thời gian thực ngay trên máy Server (Swing + FlatLaf):
    * 4 thẻ KPI: `Client online` (kèm số phiên chờ reconnect), `Vé đã bán`, `Doanh thu`, `CSDL SQL Server`.
    * Bảng **Client đang kết nối**: hiển thị `Client ID`, `Người dùng`, `Địa chỉ IP`, `Kết nối`, `Thao tác gần nhất`, `Lúc`, `Đang xem suất`, `Ghế đang giữ`, `Còn lại`, `Thanh toán`. Hỗ trợ bấm vào 1 Client để xem tab **Lịch sử Client đang chọn**, click ra vùng trống/bảng khác hoặc nhấn `Esc` để bỏ chọn, và nút **"Giả lập thanh toán"** để chốt vé demo ngay cho đơn đang `Chờ thanh toán` mà không cần chuyển khoản tiền thật.
    * Bảng **Tình trạng ghế theo suất chiếu** và 3 tab nhật ký (*Hoạt động của Client*, *Lịch sử Client đang chọn*, *Nhật ký hệ thống*).
* **Tầng Nghiệp vụ (`service/`)**:
  * `AuthService` & `PasswordHasher`: đăng ký/đăng nhập băm `PBKDF2WithHmacSHA256` (65.536 vòng, salt ngẫu nhiên 16 bytes), rate-limit 5 lần sai / 300s theo Email & IP, chặn đăng ký đè email cũ.
  * `PasswordResetService`: xử lý `FORGOT_PASSWORD` / `RESET_PASSWORD` bằng mã OTP 6 số gửi qua Email (hiệu lực 5 phút, dùng 1 lần, lưu hash SHA-256 trong RAM, sai 5 lần hủy mã, cooldown 60s/email, tối đa 10 lần/giờ/IP).
  * `TicketManager`: kiểm tra tồn tại suất chiếu, giới hạn tối đa `8` ghế/lần/suất (`seat.max.per.hold`), khóa `synchronized` riêng theo từng `showtimeId`, phát broadcast ngoài khóa.
  * `SeatHoldExpirationTask`: chạy nền mỗi `5s` quét `HoldExpiresAt <= now` để thu hồi ghế quá hạn, chuyển đơn chờ thành `EXPIRED` và broadcast.
  * `BookingService`: quy trình đặt vé 2 bước, chống gọi `INIT_PAYMENT` trùng lặp để kéo dài giữ ghế vô thời hạn, khôi phục đơn `PENDING_PAYMENT` từ DB sau restart, hỏi payOS định kỳ (`3s`), xử lý callback/webhook idempotent trong `synchronized(showtimeLock)`, phân loại `PAID_EXPIRED` nếu tiền về sau khi hết hạn giữ ghế, LRU cache 500 đơn hoàn tất, và hỗ trợ `simulatePaymentSuccess(bookingId)` từ Server Dashboard.
  * `NotificationDispatcher`: thread pool 4 worker gửi Email & SMS bất đồng bộ.
* **Tích hợp ngoài (`integration/`)**:
  * `payment/`: `PaymentGateway`, `PayOsGateway` (tạo link + VietQR qua API payOS ký HMAC-SHA256, tra trạng thái `GET /v2/payment-requests/{orderCode}`, hủy link, xác thực chữ ký webhook), `PaymentCallbackServer` (`HttpServer` nhúng cổng `8080`: `/api/payment/payos-return` và `/api/payment/payos-webhook`).
  * `mail/`: `QrCodeGenerator` (ZXing PNG), `EmailService` (Jakarta Mail / Angus Mail SMTP STARTTLS cổng `587` gửi vé điện tử QR inline và OTP đặt lại mật khẩu).
  * `sms/`: `SmsService`, `TwilioSmsService` (Twilio REST API qua `HttpClient`, tự bỏ qua an toàn nếu chưa cấu hình).

### 1.3. Module `cinema-client` (`com.cinema.client`)
* **`config/`**: `ClientConfig` nạp `client.properties` (UDP Discovery, TLS Truststore `classpath:tls/cinema-truststore.p12`, Heartbeat, Exponential Backoff Reconnect).
* **`network/`**:
  * `UdpServerDiscovery`: quét tìm Server trong mạng LAN (broadcast theo từng `NetworkInterface`, `255.255.255.255`, loopback), lọc theo `nonce` và xếp theo RTT nhỏ nhất.
  * `ServerConnection`: kết nối `SSLSocket`/Socket, chờ gói `WELCOME`, gửi lệnh có timeout, dịch `ErrorCode` thành `CinemaException`, heartbeat `PING` mỗi `20s` (lỗi 2 lần liên tiếp kích hoạt reconnect), tự kết nối lại theo Exponential Backoff (`1s → 2s → 4s → 8s → 16s`, tối đa 5 lần) và gửi `RESUME_SESSION`.
  * `ServerListenerThread` & `RequestCallbackRegistry`: đọc luồng nền tách Server Push khỏi Response ghép cặp bằng `requestId` (`CompletableFuture`).
* **`controller/`**: `BookingController` & `ClientEventListener` (điều phối đăng nhập, quên mật khẩu, duyệt phim/suất/ghế, đếm ngược TTL, giữ/nhả ghế, thanh toán, lịch sử đơn, phân biệt ghế do chính mình giữ `isMyHeldSeat`).
* **`gui/` (`gui/components/`)**: giao diện Swing + FlatLaf (*Cinematic Dark Theater*):
  * `MainFrame`, `LoginPanel` (tìm Server LAN qua UDP, đăng nhập/đăng ký, mở `ForgotPasswordDialog`), `BookingPanel` (sơ đồ ghế realtime, `CountdownRing`, `ScreenView`, `SeatView`, `NetworkPanel` theo dõi gói tin & ping, `Toast`), `PaymentDialog` (tạo QR VietQR & tự hoàn tất khi nhận `BOOKING_COMPLETED`), `MyBookingsDialog`, `TicketDialog` (hiển thị ảnh mã QR vé ZXing), `UiUtils`.
  * Toàn bộ cập nhật giao diện từ Server Push được bọc qua `SwingUtilities.invokeLater(...)`; các lệnh mạng chạy nền qua `SwingWorker`.
* **Entry points & E2E**: `ClientGuiApplication` (GUI Swing), `ClientApplication` (console tương tác), `LiveDemoScript` (kịch bản kiểm thử E2E tự động với 2 Client thật).

### 1.4. Mô hình phân quyền hiện tại & Định hướng mở rộng
* Dự án áp dụng mô hình **mọi tài khoản trên Client đều là khách hàng (`CUSTOMER`)**, còn **toàn bộ thao tác giám sát & vận hành rạp đặt trực tiếp trên `ServerDashboardFrame`** (không có màn hình Admin ở phía Client, và dữ liệu mẫu không tạo tài khoản `USR-ADMIN`).
* Ở phía Client vẫn giữ chặt kiểm soát quyền sở hữu: bắt buộc đăng nhập trước khi giữ ghế/đặt vé (`security.require.auth.for.booking=true`), chỉ phiên giữ ghế mới được nhả ghế đó, và `BookingService.ensureBookingOwner` kiểm tra `userId` để không user nào xem/hủy được đơn của user khác.
* **Định hướng mở rộng tiếp theo (nếu cần)**: bổ sung chức năng **CRUD quản lý Phim / Phòng chiếu / Suất chiếu / Hủy vé đã bán** trực tiếp trên `ServerDashboardFrame`, hoặc triển khai **đa Server node** dùng khóa phân tán/Pub-Sub (Redis) nếu mở rộng quy mô lớn.

---

## 2. Sơ đồ Giao tiếp & Luồng hoạt động

### 2.1. Kiến trúc tổng thể & Luồng phụ thuộc giữa các lớp

```mermaid
flowchart LR
    subgraph CLIENT["cinema-client"]
        GUI["ClientGuiApplication (MainFrame / Swing)"]
        CA["ClientApplication (Console)"]
        BC["BookingController + ClientEventListener"]
        SC["ServerConnection (SSLSocket / Heartbeat / Reconnect)"]
        SLT["ServerListenerThread + RequestCallbackRegistry"]
        UDP_C["UdpServerDiscovery"]

        GUI --> BC
        CA --> BC
        BC --> SC
        BC --> UDP_C
        SC --> SLT
        SLT --> RCR["RequestCallbackRegistry"]
    end

    subgraph SHARED["cinema-shared (Serializable Protocol)"]
        MSG["Message, TlsContextFactory, SerializationFilter, DiscoveryProtocol, DTOs"]
    end

    subgraph SERVER["cinema-server"]
        SA["ServerApplication + ServerDashboardFrame"]
        SS["SocketServer (TLS + Virtual Threads + Semaphore)"]
        UDP_S["UdpDiscoveryServer (UDP :8889)"]
        CH["ClientHandler"]
        CSR["ClientSessionRegistry + ClientActivityMonitor"]
        AUTH["AuthService + PasswordHasher + PasswordResetService"]
        TM["TicketManager (synchronized theo showtimeId)"]
        TASK["SeatHoldExpirationTask"]
        BS["BookingService"]
        ND["NotificationDispatcher"]
        PCS["PaymentCallbackServer (HTTP :8080)"]
        PG["PayOsGateway"]
        MAIL["EmailService + QrCodeGenerator"]
        SMS["TwilioSmsService"]
        REPO["Repositories (User, Movie, Showtime, Seat, Booking)"]
        DBM["DatabaseManager (HikariCP)"]

        SA --> DBM
        SA --> SS
        SA --> UDP_S
        SA --> TASK
        SA --> PCS
        SS --> CH
        CH --> CSR
        CH --> AUTH
        CH --> TM
        CH --> BS
        TASK --> TM
        BS --> TM
        BS --> CSR
        BS --> PG
        BS --> ND
        PCS --> PG
        PCS --> BS
        ND --> MAIL
        ND --> SMS
        AUTH --> MAIL
        AUTH --> REPO
        TM --> REPO
        BS --> REPO
        REPO --> DBM
    end

    DB[("SQL Server: CinemaBookingDB")]
    EXT["payOS API / Gmail SMTP / Twilio"]

    UDP_C -- "UDP Broadcast :8889" --> UDP_S
    SC <== "TLS/TCP :8888 (Request/Response + Server Push)" ==> SS
    CLIENT -. "dùng chung" .-> SHARED
    SERVER -. "dùng chung" .-> SHARED
    DBM <--> DB
    PG <--> EXT
    MAIL --> EXT
    SMS --> EXT
```

### 2.2. Luồng hoạt động Đặt vé 2 bước & Đồng bộ Real-time

```mermaid
sequenceDiagram
    actor U as Khách hàng
    participant C as BookingController & ServerConnection
    participant L as ServerListenerThread
    participant H as ClientHandler (Server)
    participant T as TicketManager
    participant B as BookingService
    participant R as ClientSessionRegistry
    participant DB as SQL Server
    participant N as NotificationDispatcher

    U->>C: Quét UDP :8889 -> Kết nối TLS/TCP :8888
    C->>H: Mở SSLSocket (OOS flush trước OIS + SerializationFilter)
    H-->>L: Push WELCOME (clientId, holdTTL=60s)
    L-->>C: Lưu clientId & holdDurationSeconds

    U->>C: LOGIN (email, password)
    C->>H: Request LOGIN
    H->>DB: UserRepository.findByEmail + PBKDF2 verify
    H-->>L: Response AuthResponse (User + sessionToken)
    L-->>C: Hoàn thành Future -> trả User

    U->>C: Chọn suất chiếu -> GET_SEATS(showtimeId)
    C->>H: Request GET_SEATS
    H->>R: setViewingShowtime(clientId, showtimeId)
    H->>DB: SeatRepository.findByShowtimeId
    H-->>C: Danh sách Seat

    U->>C: Chọn ghế B4, B5 -> HOLD_SEATS
    C->>H: Request HOLD_SEATS
    H->>T: holdSeats(showtimeId, [B4, B5], clientId)
    Note over T: synchronized(showtimeLock) - Chống Race Condition
    T->>DB: UPDATE ShowtimeSeats SET Status='HOLDING' WHERE Status='AVAILABLE'
    T->>R: broadcastSeatUpdate (ngoài lock)
    R-->>L: Push SEAT_UPDATED tới mọi Client đang xem suất đó
    H-->>C: Response HoldSeatResponse + bật đếm ngược 60s

    U->>C: Tạo mã QR -> INIT_PAYMENT
    C->>H: Request INIT_PAYMENT -> BookingService
    B->>DB: Tạo Bookings(PENDING_PAYMENT) & Payments(PENDING)
    B-->>C: PaymentInitResponse (checkoutUrl + VietQR)

    alt Khách chuyển khoản payOS thật (Poll 3s / Webhook) HOẶC Admin bấm "Giả lập thanh toán" trên Server
        Note over B,T: synchronized(showtimeLock)
        B->>DB: Chốt Seat='BOOKED', Booking='PAID', sinh Tickets + QrContent
        B->>R: broadcastSeatUpdate(BOOKED)
        B->>N: dispatchBookingConfirmation (Async Thread Pool)
        N-->>U: Gửi Email HTML + ảnh QR & SMS Twilio
        B-->>L: Push BOOKING_COMPLETED -> Client tự mở màn hình vé QR
    end
```

---

## 3. Kỹ thuật Triển khai Cốt lõi & Bảo mật

### 3.1. Các kỹ thuật Lập trình mạng & Đồng bộ hóa cốt lõi
1. **Virtual Threads (Java 24) & Chống Head-of-Line Blocking**:
   - `SocketServer` nhận kết nối bằng `Executors.newThreadPerTaskExecutor(Thread.ofVirtual()...)` kết hợp `Semaphore(200)` giới hạn tải và `setSoTimeout(60_000ms)`.
   - `ClientHandler` tách 3 vai trò per-client: luồng đọc (xử lý `PING`, `RESUME_SESSION` ngay lập tức), worker Virtual Thread (`MAX_INFLIGHT_REQUESTS = 16`) cho tác vụ nặng (SQL/HTTP payOS), và `writerThread` đọc `LinkedBlockingQueue(128)` (ngắt kết nối slow client nếu đầy hàng đợi).
2. **Giao tiếp TCP Song công (Request–Response + Server Push)**:
   - Luôn khởi tạo `ObjectOutputStream` + `flush()` **trước** `ObjectInputStream` để tránh deadlock bắt tay stream; gọi `oos.reset()` trước mỗi lần ghi để tránh rò rỉ bộ nhớ object cache.
   - Client dùng `ServerListenerThread` tách gói Push (`WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`) khỏi gói Response được ghép cặp qua `requestId` (UUID) ↔ `CompletableFuture` trong `RequestCallbackRegistry`.
3. **Chống Tranh chấp ghế (Race Condition) & Deadlock DB**:
   - **Lock Striping theo `showtimeId`**: `TicketManager` dùng `ConcurrentHashMap<String, Object> showtimeLocks` để các suất chiếu khác nhau không chặn lẫn nhau.
   - **Transaction All-or-Nothing + Thứ tự khóa**: `SeatRepository.holdSeatsAtomically` sắp xếp `seatIds` tăng dần trước khi `UPDATE ... WHERE Status = 'AVAILABLE'` trong SQL Transaction — tránh deadlock khi 2 luồng đặt giao nhau.
   - **Chốt chặn tầng DB**: Khóa chính `(ShowtimeId, SeatId)` trên `ShowtimeSeats` và `CONSTRAINT UQ_Tickets_Showtime_Seat UNIQUE (ShowtimeId, SeatId)` trên `Tickets`.
   - **Tách I/O ra khỏi Lock**: Broadcast mạng và gửi Email/SMS luôn thực hiện *ngoài* khối `synchronized(showtimeLock)`.
4. **Phát hiện Half-Open TCP, Tự kết nối lại & Thu hồi ghế TTL**:
   - Client gửi `PING` mỗi `20s` (timeout `5s`), lỗi `2` lần liên tiếp sẽ kích hoạt ngắt và tự kết nối lại theo **Exponential Backoff** (`1s → 2s → 4s → 8s → 16s`) kèm `RESUME_SESSION`.
   - Server giữ phiên + ghế trong **Grace Period `30s`** và đệm tối đa `16` gói Push khi Client rớt mạng bất thường (khác với `LOGOUT` / `DISCONNECT` chủ động sẽ nhả ghế ngay lập tức).
   - `SeatHoldExpirationTask` quét mỗi `5s` thu hồi ghế quá `HoldExpiresAt` về `AVAILABLE`, chuyển đơn chờ thành `EXPIRED` và broadcast.
5. **Thời gian giữ ghế & Hết hạn thanh toán linh hoạt**:
   - Mặc định `seat.hold.duration.seconds=60` (1 phút) trong `application.properties`, đồng thời hỗ trợ ghi đè ngay trong `.env` qua `SEAT_HOLD_DURATION_SECONDS`, `PAYMENT_LINK_TTL_SECONDS`, `PAYMENT_CONFIRM_MARGIN_SECONDS`, `SEAT_CLEANUP_INTERVAL_SECONDS` mà không cần đóng gói lại JAR.

### 3.2. Các lớp Bảo mật đã áp dụng
1. **Mã hóa đường truyền (`TlsContextFactory`)**: Socket TCP sử dụng `SSLServerSocket` / `SSLSocket` với giao thức **`TLSv1.3` / `TLSv1.2`** qua PKCS12 Keystore/Truststore (`certs/cinema-server.p12`, `classpath:tls/cinema-truststore.p12`); kết nối SQL Server bật `encrypt=true` (`db.trustServerCertificate` mặc định `false` trong code, cấu hình qua `DB_TRUST_SERVER_CERTIFICATE` khi dev local).
2. **Chống tấn công Java Deserialization (`SerializationFilter`)**: Gắn `ObjectInputFilter` lên `ObjectInputStream` ở cả Server và Client, chỉ whitelist `com.cinema.shared.*`, kiểu nguyên thủy và tập lớp JDK an toàn tối thiểu (`MAX_DEPTH = 20`, `MAX_ARRAY_LENGTH = 10_000`).
3. **Xác thực & Chống Brute-force (`PasswordHasher`, `AuthService`, `ClientSessionRegistry`)**:
   - Mật khẩu băm **`PBKDF2WithHmacSHA256`** (`65.536` vòng, salt ngẫu nhiên `16` bytes, so sánh constant-time bằng `MessageDigest.isEqual`).
   - Khóa tạm `300s` nếu đăng nhập sai `5` lần liên tiếp theo cả **Email** và **IP**.
   - Session Token ngẫu nhiên `256`-bit (`SecureRandom`), thu hồi ngay khi `LOGOUT`.
4. **Quên mật khẩu an toàn (`PasswordResetService`)**: Mã OTP 6 số chỉ lưu bản băm **SHA-256** trong bộ nhớ, hết hạn sau `5` phút, dùng 1 lần, sai `5` lần hủy mã, cooldown `60s`/email, tối đa `10` lần/giờ/IP, trả thông báo đồng nhất tránh dò email, không ghi OTP hay mật khẩu ra log.
5. **Kiểm soát nghiệp vụ & Thanh toán (`BookingService`, `PayOsGateway`, `PaymentCallbackServer`)**:
   - Bắt buộc đăng nhập mới được giữ ghế/đặt vé, kiểm tra quyền sở hữu đơn (`ensureBookingOwner`), giới hạn tối đa `8` ghế/suất/client, chống gọi `INIT_PAYMENT` lặp lại để kéo dài thời gian giữ ghế.
   - Ký & xác thực webhook payOS bằng **HMAC-SHA256** với `PAYOS_CHECKSUM_KEY`, đối chiếu phương thức và số tiền (`paidAmount == totalAmount`), xử lý callback idempotent và ghi nhận `PAID_EXPIRED` nếu tiền về sau khi hết hạn giữ ghế.
   - Trang `/api/payment/payos-return` escape HTML chống XSS và gắn `X-Content-Type-Options: nosniff`, `Content-Security-Policy`.
6. **Chống SQL Injection & Rò rỉ thông tin**: 100% truy vấn DB dùng `PreparedStatement` tham số hóa; bí mật tách riêng vào `.env`; ngoại lệ hệ thống chỉ ghi chi tiết ở Server và trả thông báo chung cho Client; gói UDP Discovery giới hạn `512` bytes, lọc ký tự điều khiển và kiểm tra `nonce`.

---

## 4. Công nghệ, Thư viện & Bộ Kiểm thử

### 4.1. Công nghệ & Thư viện
| Thành phần / Thư viện | Phiên bản | Module sử dụng | Mục đích |
| :--- | :--- | :--- | :--- |
| **Java (JDK)** | `24` | Toàn bộ | Virtual Threads, TCP/TLS Socket, UDP `DatagramSocket`, `HttpClient`, `HttpServer`, `ObjectInputFilter`, `PBKDF2WithHmacSHA256`, `Mac` (HMAC) |
| **Maven Multi-module** | `3.9+` | Toàn bộ | Quản lý build, đóng gói JAR + `target/lib/` và tách phụ thuộc 3 module |
| **SQL Server JDBC (`mssql-jdbc`)** | `13.2.1.jre11` | `cinema-server` | Kết nối SQL Server (`CinemaBookingDB`) |
| **HikariCP** | `5.1.0` | `cinema-server` | Connection Pool hiệu năng cao |
| **SLF4J (`slf4j-api`, `slf4j-simple`)** | `2.0.13` | `cinema-server` | Logging vận hành Server |
| **Gson** | `2.10.1` | `cinema-server` | Tạo/đọc JSON cho REST API & Webhook payOS |
| **Eclipse Angus Mail** | `2.0.2` | `cinema-server` | Gửi email vé điện tử QR inline và OTP qua SMTP STARTTLS (`587`) |
| **ZXing** (`core`, `javase`) | `3.5.3` | `cinema-server`, `cinema-client` | Sinh ảnh mã QR PNG cho vé và thanh toán |
| **Dotenv Java** | `3.0.0` | `cinema-server` | Nạp thông tin cấu hình bí mật từ `.env` |
| **FlatLaf** | `3.4.1` | `cinema-server`, `cinema-client` | Giao diện Swing tối hiện đại cho cả Client và Server Dashboard |
| **JUnit Jupiter** | `5.10.2` | Toàn bộ (`test`) | Kiểm thử đơn vị, bảo mật, tải đồng thời, TLS, khôi phục phiên và UI |

### 4.2. Hệ thống Kiểm thử tự động (14 lớp Test JUnit 5 + Kịch bản E2E)
* **`cinema-shared`**: `MessageSerializationTest` (serialize/deserialize, `SerializationFilter`, `TlsContextFactory`, `DiscoveryProtocol`).
* **`cinema-server`**:
  * `AppConfigTest`, `CoreAuthAndBookingFlowTest`, `ConcurrencyBookingLoadTest` (100 luồng TCP tranh 1 ghế, đặt chéo không deadlock, tự nhả khi ngắt kết nối/hết TTL).
  * `PaymentAndNotificationIntegrationTest` (cùng `FakePayOsGateway`), `PasswordResetServiceTest`.
  * Bộ test bảo mật & độ ổn định: `CriticalSecurityFixesTest` (`NT-01..04`), `HighSeverityFixesTest` (`C-01..07`), `MediumSeverityFixesTest` (`TB-01..06`), `LowSeverityFixesTest` (`T-01..04`), `NetworkStabilityImprovementsTest` (stream > 3 MB, 220 kết nối Virtual Threads, non-blocking `PING`), `TlsAndSessionReconnectTest` (TLS + chặn plaintext, Session Token, Grace Period, `RESUME_SESSION`, UDP Discovery).
* **`cinema-client`**: `ClientGuiSupportTest`, `ClientNetworkControllerTest` (heartbeat, backoff reconnect, `RESUME_SESSION`, `SESSION_EXPIRED`, UDP Discovery → TLS).
* **Kiểm thử E2E live**: `LiveDemoScript` & `scripts/run-demo-test.ps1` (`-Mode unit | live | all`).

---

## 5. Hướng dẫn Cài đặt, Chạy & Demo trên nhiều máy trong LAN

### 5.1. Cài đặt CSDL & Cấu hình `.env` (trên máy Server)
1. Mở SQL Server Management Studio (SSMS) và chạy **duy nhất file** [cinema_booking_full.sql](cinema-server/src/main/resources/db/cinema_booking_full.sql) (đã bao gồm tạo `CinemaBookingDB`, 8 bảng, migration và dữ liệu mẫu).
   * Tài khoản khách hàng mẫu có sẵn (mật khẩu chung `Demo@123`): `demo1@cinema.vn`, `demo2@cinema.vn`, `huongnv@example.com`, `betr@example.com`.
2. Copy [.env.example](.env.example) thành `.env` ở thư mục gốc và điền:
   * `DB_USERNAME`, `DB_PASSWORD` (và `DB_TRUST_SERVER_CERTIFICATE=true` nếu dùng SQL Server local tự ký).
   * `PAYOS_CLIENT_ID`, `PAYOS_API_KEY`, `PAYOS_CHECKSUM_KEY` (lấy tại `my.payos.vn`).
   * `SMTP_USERNAME`, `SMTP_APP_PASSWORD` (Gmail App Password 16 ký tự để gửi vé QR và OTP quên mật khẩu).
   * *(Tùy chọn)* Thêm `SEAT_HOLD_DURATION_SECONDS`, `PAYMENT_LINK_TTL_SECONDS`, `PAYMENT_CONFIRM_MARGIN_SECONDS`, `SEAT_CLEANUP_INTERVAL_SECONDS` nếu muốn chỉnh thời gian giữ ghế/hết hạn mà không cần build lại JAR.

### 5.2. Build & Chạy kiểm thử
* **Lần đầu tiên** (khi máy có Internet để tải plugin đóng gói JAR/dependencies về `.m2`):
  ```powershell
  chcp 65001; [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
  mvn install -DskipTests
  ```
* **Chạy bộ test JUnit** (từ các lần sau dùng `-o` offline cho nhanh):
  ```powershell
  mvn -o test
  ```

### 5.3. Triển khai Demo nhiều máy trong mạng LAN (1 Server + 2 Client)
**Trên Máy Server** (máy cài SQL Server, `.env` và `certs/`):
1. Mở Firewall một lần (PowerShell **Run as administrator**):
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\mo-tuong-lua-server.ps1
   ```
   *(Mở TCP `8888` và UDP `8889` trong `LocalSubnet`; chạy lại với `-Remove` nếu muốn gỡ rule.)*
2. Chạy Server (kèm giao diện `ServerDashboardFrame`):
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\chay-server.ps1
   ```
   *(Thêm `-Headless` nếu không cần Dashboard. Script tự in các IP LAN của máy Server.)*
3. Đóng gói bản Client mang sang máy khác (tùy chọn nếu máy Client không cài sẵn JDK 24):
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\dong-goi-client.ps1
   ```
   Script tạo thư mục `dist\CinemaClient\` (~60 MB) kèm runtime `jlink` thu gọn (thêm `-NoRuntime` nếu máy Client đã có Java 24+).

**Trên 2 Máy Client:**
1. Nếu dùng bản đóng gói: chép `CinemaClient` vào đường dẫn **không dấu** (ví dụ `C:\CinemaClient`) và mở `Chay-Client.bat`. Hoặc chạy trực tiếp trong IDE lớp `ClientGuiApplication` (giao diện Swing) / `ClientApplication` (console).
2. Trên màn hình đăng nhập, bấm **"Tìm Server trong LAN (UDP)"** (hoặc nhập thủ công IP LAN của máy Server + port `8888`, giữ tick `Mã hóa TLS`) → bấm **Kết nối**.
3. Máy Client 1 đăng nhập `demo1@cinema.vn` (`Demo@123`), Máy Client 2 đăng nhập `demo2@cinema.vn` (`Demo@123`) → chọn cùng một suất chiếu để kiểm chứng giữ ghế realtime và chống Race Condition.

**Demo thanh toán nhanh bằng nút "Giả lập thanh toán" trên Server:**
1. Bên Client: chọn ghế → bấm thanh toán → bấm **"Tạo mã QR"** (`INIT_PAYMENT`) để đơn chuyển sang `Chờ thanh toán`.
2. Bên Server Dashboard: bấm chọn dòng Client có trạng thái `Chờ thanh toán - BK-...` → bấm nút **"Giả lập thanh toán"** ở góc phải phía trên bảng Client → xác nhận.
3. Server chốt vé `PAID`, gửi `SEAT_UPDATED` cho mọi Client và đẩy `BOOKING_COMPLETED` về Client vừa đặt để tự động mở vé điện tử QR mà không cần chuyển khoản thật.

*Nếu không kết nối được giữa các máy trong LAN:* kiểm tra cùng dải mạng Wi-Fi/LAN, đã chạy `mo-tuong-lua-server.ps1`, tắt VPN (hoặc bật *Allow LAN connections*), và đảm bảo Wi-Fi không bật *AP/Client isolation*. Nếu bật `client.tls.verify.hostname=true`, chạy lại [generate-tls-certs.ps1](scripts/generate-tls-certs.ps1) với `-HostIp <IP_LAN_MAY_SERVER>`.

### 5.4. Chức năng Quên mật khẩu (OTP 6 số qua Email)
1. Ở màn hình đăng nhập Client, bấm **"Quên mật khẩu?"** → nhập email thật đã đăng ký → bấm **Gửi mã OTP** (`FORGOT_PASSWORD`).
2. Server sinh mã 6 số, lưu bản băm SHA-256 trong RAM (hiệu lực `5` phút, dùng 1 lần, sai `5` lần hủy mã, cooldown `60s`/email, tối đa `10` lần/giờ/IP) và gửi qua SMTP ở luồng nền `otp-mail-sender`.
3. Nhập mã OTP + mật khẩu mới (`RESET_PASSWORD`) → Server xác thực và cập nhật mật khẩu băm PBKDF2 mới vào SQL Server.
