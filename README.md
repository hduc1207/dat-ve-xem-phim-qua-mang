# Hệ Thống Đặt Vé Xem Phim Qua Mạng (Cinema Ticket Booking System)

Dự án Lập trình mạng (Java 24 / Maven Multi-module) áp dụng kiến trúc **Client – Server qua TCP Socket đa luồng**, xử lý đồng bộ hóa tránh tranh chấp ghế (**Race Condition**), lưu trữ trên **SQL Server**, và tích hợp cổng thanh toán trực tuyến, Email vé điện tử mã QR và SMS.

---

## 1. Những gì Project đã có (Hiện trạng)

Dự án được chia thành 3 module Maven trong [pom.xml](pom.xml):

### 1.1. Module `cinema-shared` (`com.cinema.shared`)
Chứa toàn bộ hợp đồng giao tiếp và thực thể dữ liệu dùng chung (`implements Serializable`, `serialVersionUID = 1L`, không phụ thuộc thư viện ngoài):
* **`enums/`**:
  * `MessageType`: `REGISTER`, `LOGIN`, `LOGOUT`, `RESUME_SESSION`, `FORGOT_PASSWORD`, `RESET_PASSWORD`, `GET_MOVIES`, `GET_SHOWTIMES`, `GET_SEATS`, `HOLD_SEATS`, `RELEASE_SEATS`, `INIT_PAYMENT`, `CONFIRM_PAYMENT`, `CHECK_PAYMENT_STATUS`, `CANCEL_BOOKING`, `WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`, `PING`, `PONG`, `DISCONNECT`.
  * `SeatStatus`: `AVAILABLE`, `HOLDING`, `BOOKED`.
  * `SeatType`: `STANDARD` (x1.0), `VIP` (x1.25), `COUPLE` (x2.0).
  * `BookingStatus`: `PENDING_PAYMENT`, `PAID`, `PAID_EXPIRED`, `CANCELLED`, `EXPIRED`, `FAILED`.
  * `PaymentMethod`: `PAYOS` (chuyển khoản VietQR qua payOS).
  * `ErrorCode`: mã lỗi chuẩn hóa (`TICKET_SOLD_OUT`, `SEAT_HOLD_EXPIRED`, `AUTH_FAILED`, `EMAIL_ALREADY_EXISTS`, `UNAUTHORIZED`, `SESSION_EXPIRED`, `NETWORK_TIMEOUT`, ...).
* **`exception/`**: `CinemaException` (gốc), `TicketSoldOutException`, `SeatHoldExpiredException`, `AuthException`, `InvalidBookingException`, `NetworkTimeoutException`.
* **`model/`**: `User` (có `normalizeEmail`), `Movie`, `CinemaRoom`, `Showtime`, `Seat` (có copy constructor tạo snapshot an toàn), `Ticket`.
* **`protocol/` & `protocol/dto/`**: `Message`, `TlsContextFactory` (khởi tạo `SSLContext` PKCS12 cho TLSv1.3/TLSv1.2), `DiscoveryProtocol` (khuôn dạng gói UDP `CINEMA_DISCOVER_V1` / `CINEMA_SERVER_V1` tìm server trong LAN), `SerializationFilter` (`ObjectInputFilter` whitelist chống Deserialization gadget chain, giới hạn depth/arrayLength theo gói) + các DTO `WelcomeEvent`, `LoginRequest`, `RegisterRequest`, `AuthResponse` (kèm `sessionToken`), `ResumeSessionRequest`, `ResumeSessionResponse`, `HoldSeatRequest`, `HoldSeatResponse`, `ReleaseSeatRequest`, `ConfirmBookingRequest`, `PaymentInitResponse`, `BookingResultResponse`, `SeatUpdateEvent`, `ServerStatsSnapshot`.
* **`util/`**: `ConsoleEncoding` (chuẩn hóa `System.out`/`System.err` sang UTF-8 trên Windows).
* **Test**: `MessageSerializationTest`.

### 1.2. Module `cinema-server` (`com.cinema.server`)
* **Khởi chạy & Cấu hình (`config/`, `resources/`)**:
  * `ServerApplication`: điểm vào `main`, lắp ráp toàn bộ hệ thống và shutdown hook, dùng SLF4J logging.
  * `AppConfig`: nạp `application.properties` kết hợp `.env` qua `dotenv-java` (tự tìm ở thư mục gốc hoặc `cinema-server/.env`), cấu hình payOS (`PAYOS_*`, `payment.payos.poll.seconds`), `seat.max.per.hold`, `security.require.auth.for.booking`, `MOMO_RETURN_URL` / `MOMO_IPN_URL`, mặc định `db.trustServerCertificate=false` trong code.
  * `DatabaseManager`: quản lý HikariCP Connection Pool tới SQL Server và chuẩn hóa thời gian UTC (`DATETIME2`).
  * Script DB: `cinema_booking_db.sql` (khởi tạo `CinemaBookingDB` gồm 8 bảng + dữ liệu mẫu tự sinh 128 ghế), `migration_user_auth.sql`, `migration_bookings_high_fixes.sql` và `migration_payos.sql` (cho phép PaymentMethod `PAYOS`; chạy theo đúng thứ tự này, sau cùng là `seed_more_demo_data.sql` nếu cần dữ liệu mẫu).
* **Tầng Truy vấn SQL Server (`repository/`)**:
  * `UserRepository`, `MovieRepository`, `ShowtimeRepository` (có `existsById`), `SeatRepository` (cập nhật giữ ghế *All-or-Nothing* trong Transaction, sắp xếp mã ghế chống deadlock DB, đếm ghế đang giữ, gia hạn giữ ghế, thu hồi theo từng suất chiếu), `BookingRepository` (lưu đơn `SeatIds` + `HeldByClientId` để khôi phục khi restart, xuất vé + QR content, `PAID_EXPIRED`, thống kê doanh thu).
* **Lõi Mạng & Đồng bộ (`network/`, `service/`)**:
  * `SocketServer`: mở `SSLServerSocket` (TLSv1.3/TLSv1.2, port `8888`) hoặc `ServerSocket` theo cấu hình `server.tls.enabled`, chạy trên **Virtual Threads** (Java 24) kết hợp giới hạn kết nối tối đa qua `Semaphore` (mặc định `200`), đặt `setSoTimeout` đọc socket.
  * `UdpDiscoveryServer`: lắng nghe UDP Broadcast ở cổng `8889` (`DatagramSocket` trên Virtual Thread) và phản hồi cổng TCP + trạng thái TLS cho Client trong cùng mạng LAN (mục 3.5).
  * `ClientHandler`: luồng phục vụ riêng từng Client (`ObjectOutputStream` trước `ObjectInputStream`, `ObjectInputFilter`, tách xử lý lệnh nặng sang Virtual Thread để không chặn `PING`, xử lý `RESUME_SESSION` khôi phục phiên từ token, hàng đợi `BlockingQueue` + `writerThread` Virtual Thread chống slow client, ẩn chi tiết lỗi nội bộ).
  * `ClientSessionRegistry`: quản lý phiên online, cấp Session Token khi `LOGIN`/`REGISTER`, giữ phiên tạm thời trong **Grace Period** (`30s`) khi mất kết nối đột ngột (kèm hàng đợi đệm `BOOKING_COMPLETED`), suất chiếu đang xem và broadcast Server Push (`SEAT_UPDATED`, `BOOKING_COMPLETED`).
  * `TicketManager`: kiểm tra tồn tại suất chiếu & giới hạn số ghế giữ tối đa (`maxSeatsPerHold`), khóa `synchronized` riêng theo từng `showtimeId`, sau đó mới broadcast ngoài khóa.
  * `SeatHoldExpirationTask`: luồng định kỳ (mỗi 5s) thu hồi ghế `HOLDING` quá hạn TTL theo từng suất chiếu độc lập.
  * `PasswordHasher` & `AuthService`: băm/kiểm tra mật khẩu chuẩn `PBKDF2WithHmacSHA256`, rate-limit đăng nhập sai theo email & IP, chặn đăng ký đè email cũ.
  * `BookingService`: kiểm tra `payment.mode`, đối chiếu phương thức & số tiền callback, xử lý callback idempotent trong `synchronized(showtimeLock)`, ghi `PAID_EXPIRED` nếu thanh toán trễ sau hết hạn, khôi phục đơn từ DB khi restart, giới hạn LRU cache 500 đơn, kích hoạt thông báo bất đồng bộ.
  * `NotificationDispatcher`: chạy thread pool riêng (4 worker) để gửi Email & SMS không làm nghẽn luồng Socket.
* **Tích hợp ngoài (`integration/`)**:
  * `payment/`: `PaymentGateway`, `PayOsGateway` (tạo link + VietQR, ký HMAC-SHA256, tra trạng thái `GET /v2/payment-requests/{orderCode}`, hủy link, xác thực chữ ký webhook), `PaymentCallbackServer` (`HttpServer` nhúng: trang quay về `/api/payment/payos-return` và webhook `/api/payment/payos-webhook`).
  * `mail/`: `QrCodeGenerator` (ZXing PNG), `EmailService` (Jakarta Mail SMTP TLS gửi hóa đơn HTML kèm ảnh QR inline).
  * `sms/`: `SmsService`, `TwilioSmsService` (Twilio REST API qua `HttpClient`, tự fallback ghi log nếu chưa cấu hình).
* **Tests**: `AppConfigTest`, `ConcurrencyBookingLoadTest` (100 luồng TCP đồng thời tranh 1 ghế, đặt chéo, ngắt kết nối, hết hạn TTL), `CoreAuthAndBookingFlowTest`, `PaymentAndNotificationIntegrationTest`, `CriticalSecurityFixesTest` (NT-01..04), `HighSeverityFixesTest` (C-01..07), `MediumSeverityFixesTest` (TB-01..06), `LowSeverityFixesTest` (T-01..04), `NetworkStabilityImprovementsTest` (stream > 3 MB, 220 Virtual Thread connections, non-blocking `PING`), `TlsAndSessionReconnectTest` (mã hóa TLS, từ chối plaintext, Session Token, Grace Period, `RESUME_SESSION` & UDP LAN Discovery).

### 1.3. Module `cinema-client` (`com.cinema.client`)
* **`config/`**: `ClientConfig` nạp `client.properties` (cấu hình UDP Discovery, TLS truststore, Heartbeat và Exponential Backoff Reconnect).
* **`network/`**:
  * `UdpServerDiscovery`: quét tìm Cinema Server trong mạng LAN (qua địa chỉ broadcast từng card mạng, `255.255.255.255` và loopback) bằng gói UDP kèm `nonce` chống nhầm gói tin.
  * `ServerConnection`: kết nối `SSLSocket`/TCP Socket, chờ gói `WELCOME`, gửi lệnh có timeout, dịch `ErrorCode` thành `CinemaException` chuẩn hóa, tự động kết nối lại với độ trễ tăng dần (`ReconnectConfig`: 1s, 2s, 4s...) và gửi `RESUME_SESSION`.
  * `ServerListenerThread`: luồng đọc nền tách gói Push (`WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`) khỏi phản hồi Request-Response.
  * `RequestCallbackRegistry`: ghép cặp `requestId` ↔ `CompletableFuture<Message>`.
* **`controller/`**:
  * `BookingController`: quản lý trạng thái đăng nhập, tra cứu phim/suất/ghế, giữ ghế + đồng hồ đếm ngược TTL, thanh toán, nhận diện ghế do chính mình giữ (`isMyHeldSeat`).
  * `ClientEventListener`: interface sự kiện sẵn sàng gắn vào GUI.
* **`ui/` (`theme/`, `components/`, `panels/`, `dialogs/`, `CinemaClientFrame`)**: giao diện Swing + FlatLaf (*Cinematic Dark Theater* theo `design-system/cinema-ticket-booking/MASTER.md`), bọc toàn bộ push mạng qua `SwingUtilities.invokeLater(...)` (mục 2.10), xử lý mạng bằng `SwingWorker`, hiển thị sơ đồ ghế realtime + đồng hồ TTL + ảnh mã QR ZXing.
* **`ClientGuiApplication`**: điểm khởi chạy giao diện đồ họa Swing của Client (mục 3.1).
* **`ClientApplication`**: ứng dụng console tương tác phục vụ kiểm thử dòng lệnh.
* **`LiveDemoScript`**: kịch bản kiểm thử E2E tự động mục 1..10 với 2 Client thật.
* **Test**: `ClientNetworkControllerTest`.

### 1.4. Phần chưa dựng (Giai đoạn tiếp theo)
* Giao diện quản trị Server Dashboard (`cinema-server/ui`: theo dõi phòng vé, Client online, doanh thu thời gian thực — mục 3.7).

---

## 2. Sơ đồ Giao tiếp Giữa các File trong Hệ thống

### 2.1. Kiến trúc tổng thể & Luồng phụ thuộc giữa các lớp

```mermaid
flowchart LR
    subgraph CLIENT["cinema-client"]
        CA["ClientApplication (Entry / GUI sau này)"]
        BC["BookingController + ClientEventListener"]
        SC["ServerConnection"]
        SLT["ServerListenerThread"]
        RCR["RequestCallbackRegistry"]

        CA --> BC
        BC --> SC
        SC --> RCR
        SC <--> SLT
        SLT --> RCR
    end

    subgraph SHARED["cinema-shared (Serializable Protocol)"]
        MSG["Message + DTOs + Models + Enums + Exceptions"]
    end

    subgraph SERVER["cinema-server"]
        SA["ServerApplication"]
        SS["SocketServer"]
        CH["ClientHandler (1 Thread / Client)"]
        CSR["ClientSessionRegistry"]
        AUTH["AuthService + PasswordHasher"]
        TM["TicketManager (synchronized theo showtimeId)"]
        TASK["SeatHoldExpirationTask"]
        BS["BookingService"]
        ND["NotificationDispatcher"]
        PCS["PaymentCallbackServer (HTTP :8080)"]
        PG["PaymentGateway (payOS)"]
        MAIL["EmailService + QrCodeGenerator"]
        SMS["TwilioSmsService"]
        REPO["Repositories (User, Movie, Showtime, Seat, Booking)"]
        DBM["DatabaseManager (HikariCP)"]
        CFG["AppConfig (.properties + .env)"]

        SA --> CFG
        SA --> DBM
        SA --> SS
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
        AUTH --> REPO
        TM --> REPO
        BS --> REPO
        REPO --> DBM
    end

    DB[("SQL Server: CinemaBookingDB")]
    EXT["Cổng Thanh toán / SMTP / Twilio"]

    SC <== "TCP Socket :8888 (ObjectInput/OutputStream)" ==> CH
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

    U->>C: Kết nối TCP (127.0.0.1:8888)
    C->>H: Mở Socket (OOS flush trước OIS)
    H-->>L: Push WELCOME (clientId, holdTTL=300s)
    L-->>C: Lưu clientId

    U->>C: LOGIN (email, password)
    C->>H: Request LOGIN
    H->>DB: UserRepository.findByEmail + PBKDF2 verify
    H-->>L: Response AuthResponse (User)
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
    H-->>C: Response HoldSeatResponse + bật đếm ngược 300s

    U->>C: Thanh toán -> INIT_PAYMENT + CONFIRM_PAYMENT / HTTP Callback
    C->>H: Request INIT_PAYMENT -> BookingService
    B->>DB: Tạo Bookings(PENDING_PAYMENT) & Payments(PENDING)
    B-->>C: PaymentInitResponse (URL / QR)
    C->>H: CONFIRM_PAYMENT (hoặc PaymentCallbackServer nhận Return/IPN)
    Note over B,T: synchronized(showtimeLock)
    B->>DB: Chốt Seat='BOOKED', Booking='PAID', sinh Tickets + QrContent
    B->>R: broadcastSeatUpdate(BOOKED)
    B->>N: dispatchBookingConfirmation (Async Thread Pool)
    N-->>U: Gửi Email HTML + ảnh QR & SMS Twilio
    B-->>C: Trả BookingResultResponse (List Ticket)
```

---

## 3. Cơ chế Luồng hoạt động Chi tiết

1. **Khởi tạo Kết nối TLS, Bảo mật Stream & Heartbeat:**
   * Đường truyền Client ↔ Server mặc định mã hóa bằng **TLS (`SSLServerSocket` / `SSLSocket`, TLSv1.3/TLSv1.2)** sử dụng keystore/truststore PKCS12 trong `certs/` (có script [generate-tls-certs.ps1](scripts/generate-tls-certs.ps1) tạo chứng chỉ bằng `keytool`).
   * Cả `ClientHandler` (Server) và `ServerConnection` (Client) đều tạo `ObjectOutputStream` và gọi `flush()` **trước** khi tạo `ObjectInputStream`, sau đó gắn `ObjectInputFilter` (`SerializationFilter`) để chặn Deserialization gadget chain.
   * Mọi lệnh gửi `Message` đều đi qua hàng đợi riêng từng Client + `writerThread` (non-blocking khi broadcast) và gọi `oos.reset()` trước `oos.writeObject(...)`.
   * Phía Server đặt `setSoTimeout` đọc socket (60s) và giới hạn số kết nối theo `server.thread.pool.size` (`200`); phía Client gửi heartbeat `PING` mỗi 20s và tự động ngắt/kích hoạt kết nối lại nếu thất bại 2 lần liên tiếp (phát hiện half-open connection).
   * Ngay khi kết nối xong, Server đẩy gói `WELCOME` chứa `clientId` (`CLI-XXXXXXXX`), giúp Client dùng `BookingController.isMyHeldSeat(seat)` phân biệt ghế do chính mình giữ với ghế của người khác.
2. **Xử lý Đa luồng & Ghép Request–Response bất đồng bộ:**
   * Phía Server, mỗi Client chạy trên **Virtual Threads** (Java 24) với luồng đọc tách riêng khỏi worker pool xử lý lệnh nặng (như gọi HTTP tới payOS) và `writerThread` riêng ghi vào socket, giúp `PING` luôn phản hồi tức thì.
   * Phía Client, `ServerListenerThread` đọc liên tục luồng dữ liệu từ Server: gói Push (`WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`) được chuyển tới `ClientEventListener`, còn gói Response có `requestId` được khớp với `CompletableFuture` trong `RequestCallbackRegistry`.
3. **Khắc phục Tranh chấp (Race Condition) khi Đặt vé 2 bước:**
   * **Bước 1 (`HOLD_SEATS`):** `TicketManager` khóa `synchronized` riêng theo từng `showtimeId` (suất chiếu khác nhau không chặn nhau). `SeatRepository` sắp xếp `seatIds` trước khi cập nhật trong SQL Transaction theo nguyên tắc *All-or-Nothing* (`WHERE Status = 'AVAILABLE'`). Nếu 1 ghế bị người khác nhanh tay hơn, toàn bộ giao dịch rollback và ném `TicketSoldOutException`.
   * **Bước 2 (`INIT_PAYMENT` → `CONFIRM_PAYMENT` / Callback):** `BookingService` kiểm tra ghế vẫn đang `HOLDING` bởi đúng `clientId` và chưa quá hạn, tạo đơn `PENDING_PAYMENT`, sau đó chốt `BOOKED` dưới khóa `showtimeLock` rồi phát sóng `SEAT_UPDATED` ra ngoài khóa.
4. **Tự động Thu hồi Ghế (`TTL` & Rớt mạng / Khôi phục phiên):**
   * `SeatHoldExpirationTask` chạy định kỳ mỗi 5 giây quét `HoldExpiresAt <= now` để trả ghế về `AVAILABLE`, chuyển đơn `PENDING_PAYMENT` tương ứng sang `EXPIRED` và broadcast cho các Client đang xem.
   * Khi Client đóng kết nối có chủ đích (`DISCONNECT`/`LOGOUT`) hoặc chưa đăng nhập, `ClientHandler.cleanup()` hủy phiên và nhả toàn bộ ghế ngay lập tức. Nếu đã đăng nhập (`Session Token`) và bị rớt mạng đột ngột, Server giữ phiên và ghế trong **Grace Period** (`30s`); Client tự động kết nối lại theo **Exponential Backoff** (`1s → 2s → 4s...`) và gửi `RESUME_SESSION` để tiếp tục giao dịch không mất ghế. Nếu hết Grace Period mà Client chưa quay lại, Server tự động giải phóng ghế.
5. **Tách Bất đồng bộ Thanh toán ngoài, Email QR & SMS:**
   * `PaymentCallbackServer` lắng nghe cổng `8080` để nhận trang quay về và webhook từ payOS. Không có địa chỉ public thì Server vẫn biết kết quả nhờ tự hỏi payOS mỗi 3 giây (`BookingService.pollPendingPayments`).
   * Sau khi DB đã commit vé thành công, `NotificationDispatcher` đẩy tác vụ sinh QR (`ZXing`), gửi email (`Jakarta Mail`) và SMS (`Twilio`) sang thread pool riêng để không làm chậm phản hồi TCP.

---

## 4. Các Thư viện và Công nghệ Áp dụng

| Thành phần / Thư viện | Phiên bản | Module sử dụng | Mục đích |
| :--- | :--- | :--- | :--- |
| **Java (JDK)** | `24` | Toàn bộ | Ngôn ngữ nền tảng; tận dụng sẵn `ServerSocket`/`Socket`, `java.net.http.HttpClient`, `com.sun.net.httpserver.HttpServer`, `PBKDF2WithHmacSHA256`, `javax.crypto.Mac` (HMAC-SHA512/256) |
| **Maven Multi-module** | `3.9+` | Toàn bộ | Quản lý build và tách biệt phụ thuộc 3 module |
| **Microsoft SQL Server JDBC** (`mssql-jdbc`) | `13.2.1.jre11` | `cinema-server` | Trình điều khiển kết nối SQL Server (`CinemaBookingDB`) |
| **HikariCP** | `5.1.0` | `cinema-server` | Connection Pool hiệu năng cao cho đa luồng truy vấn DB |
| **SLF4J (`slf4j-api`, `slf4j-simple`)** | `2.0.13` | `cinema-server` | Logging chuẩn cho HikariCP và Server |
| **Gson** | `2.10.1` | `cinema-server` | Parse & tạo payload JSON khi giao tiếp REST API payOS |
| **Eclipse Angus Mail** (`angus-mail` / Jakarta Mail 2.x) | `2.0.2` | `cinema-server` | Gửi email hóa đơn HTML qua SMTP TLS (cổng `587`) |
| **ZXing** (`core`, `javase`) | `3.5.3` | `cinema-server`, `cinema-client` | Sinh ảnh mã QR PNG cho vé điện tử và thanh toán |
| **Dotenv Java** (`dotenv-java`) | `3.0.0` | `cinema-server` | Nạp bí mật từ file `.env` (DB password, SMTP, API Keys) |
| **FlatLaf** | `3.4.1` | `cinema-server`, `cinema-client` | Giao diện Swing phẳng hiện đại (đã khai báo sẵn cho giai đoạn GUI) |
| **JUnit Jupiter** (`junit-jupiter`) | `5.10.2` | Toàn bộ (`test`) | Kiểm thử Serialization, Auth, tích hợp Payment/QR và Load Test 100 luồng TCP |

---

## 5. Hướng dẫn Chạy Nhanh
1. Chạy script [cinema_booking_db.sql](cinema-server/src/main/resources/db/cinema_booking_db.sql) trên SQL Server (`localhost:1433`).
2. Copy [.env.example](.env.example) thành `.env` (ở thư mục gốc hoặc `cinema-server/.env`) và điền `DB_USERNAME`, `DB_PASSWORD` (và thông tin `PAYOS_CLIENT_ID`, `PAYOS_API_KEY`, `PAYOS_CHECKSUM_KEY` lấy ở my.payos.vn, SMTP/Twilio nếu dùng).
3. Chạy kiểm thử toàn bộ project (trên PowerShell nên đặt UTF-8 để hiển thị tiếng Việt có dấu):
   ```powershell
   chcp 65001; [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
   mvn test
   ```
4. Chạy `ServerApplication` trước, sau đó chạy **`ClientGuiApplication`** (giao diện Swing + FlatLaf) hoặc `ClientApplication` (console tương tác). Không cần truyền IP nếu cùng mạng LAN/cùng máy — Client tự quét UDP cổng `8889` để lấy IP/cổng/TLS của Server.
   * *(Lưu ý khi demo 2 máy qua Wi-Fi/LAN)*: mở phép thông cổng **TCP `8888`** và **UDP `8889`** trên Windows Defender Firewall của máy chạy Server; nếu bật `verify.hostname=true`, chạy lại [generate-tls-certs.ps1](scripts/generate-tls-certs.ps1) với `-HostIp <IP_LAN_MAY_SERVER>`.

### 5.1. Chạy nhiều máy trong LAN: 1 máy Server, các máy khác chạy Client
**Máy chạy Server** (máy có SQL Server, file `.env` và `certs/`):
1. Build: `mvn -o install`. Lệnh này sinh `cinema-*/target/<module>.jar` (manifest có sẵn `Main-Class` và `Class-Path`) kèm thư mục `target/lib/`.
2. Mở tường lửa một lần, bằng PowerShell **Run as administrator**:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\mo-tuong-lua-server.ps1
   ```
   Script mở TCP `8888` và UDP `8889`, chỉ nhận kết nối từ cùng mạng con (`LocalSubnet`). Muốn gỡ thì chạy lại với `-Remove`.
3. Chạy Server: `powershell -ExecutionPolicy Bypass -File scripts\chay-server.ps1` (thêm `-Headless` nếu không cần Dashboard). Script in ra các IP LAN của máy để báo cho máy Client.
4. Đóng gói Client: `powershell -ExecutionPolicy Bypass -File scripts\dong-goi-client.ps1`. Script tạo `dist\CinemaClient\` (~60 MB), trong đó có sẵn Java thu gọn tạo bằng `jlink`, nên **máy Client không cần cài Java**. Thêm `-NoRuntime` nếu máy Client đã có Java 24+.

**Máy Client:** chép cả thư mục `CinemaClient` (qua USB hoặc thư mục chia sẻ) vào một **đường dẫn không dấu**, ví dụ `C:\CinemaClient`. Java trên Windows không chạy được trong thư mục có dấu tiếng Việt; khi đó `Chay-Client.bat` sẽ tự báo lỗi. Bấm đúp `Chay-Client.bat`, rồi ở màn hình đăng nhập bấm **"Tìm Server trong LAN (UDP)"**. Nếu không thấy Server, gõ IP của máy Server vào ô Host, cổng `8888`.

*Không kết nối được?* Kiểm tra lần lượt:
* Hai máy phải cùng một mạng Wi-Fi/LAN (cùng dải IP, ví dụ `192.168.1.x`).
* Đã chạy script mở tường lửa trên máy Server chưa.
* VPN (ví dụ Proton VPN) có thể chặn mạng LAN: hãy tắt VPN hoặc bật tùy chọn *Allow LAN connections*.
* Một số Wi-Fi công cộng hoặc Wi-Fi khách bật *AP/Client isolation*, khiến các máy không thấy nhau.

### 5.2. Quên mật khẩu (mã OTP qua email)

Ở màn hình đăng nhập, bấm **"Quên mật khẩu?"**:
1. Nhập email đã đăng ký rồi bấm **Gửi mã OTP**. Client gửi lệnh `FORGOT_PASSWORD` qua kết nối TLS; Server tạo mã 6 số và gửi vào email bằng SMTP (dùng chung cấu hình `SMTP_*` trong `.env` với vé điện tử).
2. Nhập mã OTP và mật khẩu mới, bấm **Đặt lại mật khẩu**. Client gửi `RESET_PASSWORD`; Server kiểm tra mã rồi lưu mật khẩu mới (băm PBKDF2).

Quy tắc an toàn (`PasswordResetService`):
* Mã có hạn 5 phút, chỉ dùng được 1 lần, Server chỉ giữ bản băm SHA-256 của mã trong bộ nhớ.
* Nhập sai 5 lần thì mã bị hủy. Mỗi email phải chờ 60 giây mới xin được mã mới; mỗi IP xin tối đa 10 lần/giờ.
* Email có tài khoản hay không, Server đều trả cùng một câu và gửi mail ở luồng nền, nên không dò được email nào đã đăng ký.
* Nhật ký Server và Dashboard không bao giờ ghi mã OTP hay mật khẩu.
* Nếu chưa điền `SMTP_USERNAME` / `SMTP_APP_PASSWORD` (Gmail cần *App Password*), Server báo rõ cho người dùng là chưa cấu hình gửi email.
