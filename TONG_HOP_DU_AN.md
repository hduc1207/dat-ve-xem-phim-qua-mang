# TỔNG HỢP DỰ ÁN: HỆ THỐNG ĐẶT VÉ XEM PHIM QUA MẠNG (`dat_ve_qua_mang`)

> **Phạm vi tài liệu:** Tổng hợp toàn bộ các thành phần đã xây dựng, các bài toán kỹ thuật đã giải quyết, kỹ thuật lập trình mạng/đồng bộ/bảo mật và công nghệ áp dụng trong dự án tính đến phiên bản hiện tại.

---

## 1. Tổng quan & Kiến trúc hệ thống

Dự án áp dụng kiến trúc **Client – Server đa module Maven** trên nền **Java 24**, giao tiếp song công qua **TCP/TLS Socket** kết hợp **UDP LAN Discovery**, đồng bộ trạng thái vé theo thời gian thực (**Server Push**) và lưu trữ bền vững trên **Microsoft SQL Server (`CinemaBookingDB`)**.

```mermaid
flowchart LR
    subgraph CLIENT["Module cinema-client"]
        CA["ClientApplication (Menu Console) / LiveDemoScript"]
        BC["BookingController + ClientEventListener"]
        SC["ServerConnection (SSLSocket / Heartbeat / Backoff Reconnect)"]
        SLT["ServerListenerThread + RequestCallbackRegistry"]
        UDP_C["UdpServerDiscovery"]

        CA --> BC
        BC --> SC
        BC --> UDP_C
        SC --> SLT
    end

    subgraph SHARED["Module cinema-shared"]
        PROTO["Message, TlsContextFactory, SerializationFilter, DiscoveryProtocol"]
        DTO["Models, Enums, Exceptions, Protocol DTOs"]
        UTIL["ConsoleEncoding"]
    end

    subgraph SERVER["Module cinema-server"]
        SA["ServerApplication + AppConfig (.env + application.properties)"]
        SS["SocketServer (SSLServerSocket + Virtual Threads + Semaphore)"]
        CH["ClientHandler + ClientSessionRegistry (Token + Grace Period)"]
        UDP_S["UdpDiscoveryServer (UDP:8889)"]
        BIZ["AuthService, TicketManager, BookingService, SeatHoldExpirationTask"]
        PAY["PaymentCallbackServer (HTTP:8080) + payOS"]
        NOTI["NotificationDispatcher + EmailService (QR) + TwilioSmsService"]
        DB[("SQL Server (HikariCP)\nCinemaBookingDB")]

        SS --> CH
        CH --> BIZ
        BIZ --> DB
        PAY --> BIZ
        BIZ --> NOTI
        CH --> DB
    end

    UDP_C -- "UDP Broadcast :8889" --> UDP_S
    SC <-- "TLS 1.3/1.2 TCP :8888\n(Request/Response + Server Push)" --> SS
    CLIENT -.-> SHARED
    SERVER -.-> SHARED
```

---

## 2. Toàn bộ những gì Project đã xây dựng được

### 2.1. Module dùng chung (`cinema-shared`)
* **Hợp đồng thông điệp & Lỗi chuẩn hóa (`enums/`, `exception/`, `protocol/`):**
  * `Message` (`requestId`, `type`, `senderId`, `success`, `errorCode`, `errorMessage`, `errorSeatIds`, `payload`, `timestamp`) hỗ trợ 3 luồng: `Request`, `Response` (OK/Error), và `Push`.
  * `MessageType` (19 loại lệnh): nhóm xác thực & phiên (`REGISTER`, `LOGIN`, `LOGOUT`, `RESUME_SESSION`), tra cứu (`GET_MOVIES`, `GET_SHOWTIMES`, `GET_SEATS`), đặt vé 2 bước (`HOLD_SEATS`, `RELEASE_SEATS`, `INIT_PAYMENT`, `CONFIRM_PAYMENT`, `CHECK_PAYMENT_STATUS`, `CANCEL_BOOKING`), Server Push (`WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`), và hệ thống (`PING`, `PONG`, `DISCONNECT`).
  * `ErrorCode` & phân cấp `CinemaException`: `TicketSoldOutException`, `SeatHoldExpiredException`, `AuthException`, `InvalidBookingException`, `NetworkTimeoutException`.
* **Thực thể & DTO (`model/`, `protocol/dto/`):** `User` (tự chuẩn hóa email), `Movie`, `CinemaRoom`, `Showtime`, `Seat` (có copy constructor chống rò rỉ tham chiếu khi broadcast), `Ticket`, cùng bộ DTO (`WelcomeEvent`, `LoginRequest`, `RegisterRequest`, `AuthResponse` kèm `sessionToken`, `ResumeSessionRequest`, `ResumeSessionResponse`, `HoldSeatRequest`, `HoldSeatResponse`, `ReleaseSeatRequest`, `ConfirmBookingRequest`, `PaymentInitResponse`, `BookingResultResponse`, `SeatUpdateEvent`, `ServerStatsSnapshot`).
* **Hạ tầng bảo mật & khám phá mạng dùng chung:**
  * `TlsContextFactory`: nạp Keystore/Truststore PKCS12 từ đường dẫn hệ thống hoặc `classpath:`, ép dùng `TLSv1.3` / `TLSv1.2`.
  * `SerializationFilter`: bộ lọc `ObjectInputFilter` kiểm tra danh sách lớp cho phép trước khi deserialize.
  * `DiscoveryProtocol`: khuôn dạng gói tin UDP tìm Server trong mạng LAN kèm `nonce` xác thực và kiểm tra biên cổng/dữ liệu.
  * `ConsoleEncoding`: chuẩn hóa luồng `System.out` / `System.err` sang `UTF-8` trên Windows.

### 2.2. Module máy chủ (`cinema-server`)
* **Cấu hình & Quản lý CSDL (`config/`, `resources/db/`):**
  * `AppConfig`: nạp cấu hình từ `application.properties` kết hợp biến bí mật trong `.env` (qua `dotenv-java`), hỗ trợ ghi đè `TLS_*`, `DB_TRUST_SERVER_CERTIFICATE`, URL cổng thanh toán public.
  * `DatabaseManager`: quản lý Connection Pool **HikariCP**, chuẩn hóa đọc/ghi `Instant` theo múi giờ **UTC** vào `DATETIME2`.
  * Lược đồ **SQL Server 8 bảng** (`Users`, `Movies`, `CinemaRooms`, `Showtimes`, `ShowtimeSeats`, `Bookings`, `Tickets`, `Payments`) trong `cinema_booking_db.sql`, kèm 3 script migration (`migration_user_auth.sql`, `migration_bookings_high_fixes.sql`, `migration_payos.sql`) và script dữ liệu mẫu idempotent (`seed_more_demo_data.sql` tổng cộng 320 ghế qua 10 suất chiếu, tài khoản demo, đơn/vé mẫu).
* **Tầng mạng Socket TCP/TLS & UDP Discovery (`network/`):**
  * `SocketServer`: mở `SSLServerSocket` (mặc định bật TLS cổng `8888`) trên **Virtual Threads**, giới hạn kết nối đồng thời (`Semaphore(200)`), timeout đọc socket `60s`.
  * `ClientHandler`: xử lý giao tiếp song công mỗi Client (luồng đọc + worker Virtual Thread + `writerThread` đọc hàng đợi riêng).
  * `ClientSessionRegistry`: quản lý danh sách online, cấp **Session Token** 256-bit, giữ phiên & ghế trong **Grace Period** (`30s`) khi đứt mạng, đệm tối đa `16` gói `BOOKING_COMPLETED` lúc client đang mất kết nối, khôi phục phiên qua `RESUME_SESSION` và phát broadcast `SEAT_UPDATED`.
  * `UdpDiscoveryServer`: lắng nghe UDP cổng `8889` trên Virtual Thread và trả lời địa chỉ cổng TCP + trạng thái TLS cho Client trong LAN.
* **Tầng nghiệp vụ & Truy vấn (`service/`, `repository/`):**
  * `AuthService` & `PasswordHasher`: đăng ký/đăng nhập băm mật khẩu `PBKDF2WithHmacSHA256`, rate-limit 5 lần sai / 300s theo cả Email và IP.
  * `TicketManager` & `SeatHoldExpirationTask`: giữ/nhả ghế đồng bộ theo suất chiếu, giới hạn tối đa `8` ghế/lần giữ (`seat.max.per.hold`), tự động thu hồi ghế hết hạn TTL (`300s`, quét mỗi `5s`).
  * `BookingService` & `BookingRepository`: quy trình đặt vé 2 bước, khôi phục đơn `PENDING_PAYMENT` từ SQL Server sau restart, xử lý callback idempotent, phân loại trạng thái `PAID_EXPIRED` nếu tiền về sau khi hết hạn giữ ghế, LRU cache 500 đơn hoàn tất.
* **Tích hợp thanh toán & Thông báo (`integration/`):**
  * `PaymentCallbackServer`: `HttpServer` nhúng cổng `8080` phục vụ trang quay về `/api/payment/payos-return` và webhook `/api/payment/payos-webhook` của payOS.
  * `PayOsGateway`: tạo link thanh toán + mã VietQR (ký HMAC-SHA256), Server tự hỏi trạng thái định kỳ, hủy link khi hủy đơn, xác thực chữ ký webhook.
  * `NotificationDispatcher`, `EmailService` (gửi hóa đơn HTML kèm ảnh QR PNG inline), `QrCodeGenerator` (ZXing), `TwilioSmsService`.

### 2.3. Module máy khách (`cinema-client`)
* **Tầng cấu hình & mạng (`config/`, `network/`):**
  * `ClientConfig` & `client.properties`: cấu hình UDP Discovery, TLS Truststore (`classpath:tls/cinema-truststore.p12`), Heartbeat và Exponential Backoff Reconnect.
  * `UdpServerDiscovery`: quét đa card mạng (`NetworkInterface` broadcast + `255.255.255.255` + loopback), sắp xếp theo RTT.
  * `ServerConnection`, `ServerListenerThread`, `RequestCallbackRegistry`: kết nối `SSLSocket`, tách luồng đọc push realtime, ghép cặp request-response qua `requestId`, heartbeat `PING` mỗi `20s`, phát hiện kết nối half-open sau `2` lần lỗi liên tiếp và tự kết nối lại theo **Exponential Backoff** (`1s → 2s → 4s → 8s → 16s`) + gửi `RESUME_SESSION`.
* **Tầng điều phối & Giao diện Console Demo (`controller/`, `ClientApplication`, `LiveDemoScript`):**
  * `BookingController` & `ClientEventListener`: lớp điều phối trung tâm sẵn sàng gắn trực tiếp vào Swing UI sau này, kèm bộ đếm ngược TTL giữ ghế.
  * `ClientApplication`: menu console tương tác đầy đủ chức năng `0..10` (đăng ký/đăng nhập/đăng xuất, duyệt phim/suất, vẽ sơ đồ ghế realtime, giữ/nhả ghế, thanh toán, quản lý/hủy đơn, kiểm tra `PING` + UDP LAN).
  * `LiveDemoScript` & `scripts/run-demo-test.ps1`: kịch bản kiểm thử E2E tự động toàn bộ mục `1..10` với 2 Client thật nối vào Server + SQL Server.

---

## 3. Các bài toán cốt lõi & Kỹ thuật giải quyết

| Bài toán trong hệ thống | Giải pháp & Kỹ thuật đã áp dụng | Vị trí cài đặt tiêu biểu |
| :--- | :--- | :--- |
| **1. Tranh chấp ghế đồng thời (Race Condition) & Deadlock DB** | • Khóa `synchronized` riêng theo từng `showtimeId` (`ConcurrentHashMap` lock) để các suất khác nhau chạy song song.<br>• Cập nhật SQL Transaction **All-or-Nothing** (`WHERE Status = 'AVAILABLE'`), sắp xếp `seatIds` tăng dần trước khi `UPDATE` để chống deadlock.<br>• Ràng buộc tầng cuối `UNIQUE (ShowtimeId, SeatId)` trên bảng `dbo.Tickets`.<br>• Broadcast `SEAT_UPDATED` thực hiện **ngoài** khối `synchronized`. | `TicketManager.java`<br>`SeatRepository.java`<br>`BookingRepository.java`<br>`cinema_booking_db.sql` |
| **2. Phục vụ nhiều Client & Chống nghẽn đầu hàng (Head-of-Line Blocking)** | • Dùng **Virtual Threads (Java 24)** + `Semaphore(200)` thay cho platform thread pool cố định.<br>• Tách riêng 3 vai trò per-client: luồng đọc (xử lý `PING` & `RESUME_SESSION` ngay lập tức), worker Virtual Thread (`MAX_INFLIGHT_REQUESTS = 16`) cho lệnh nặng như HTTP Payment, và `writerThread` đọc `LinkedBlockingQueue(128)` (ngắt slow client nếu queue đầy). | `SocketServer.java`<br>`ClientHandler.java` |
| **3. Giao tiếp TCP song công (Request-Response + Server Push)** | • Khởi tạo `ObjectOutputStream` + `flush()` **trước** `ObjectInputStream` để tránh treo khi mở stream.<br>• Gọi `oos.reset()` trước mỗi lần ghi tránh phình RAM/lỗi tham chiếu.<br>• Dùng `requestId` (UUID) + `CompletableFuture` (`RequestCallbackRegistry`) và `ServerListenerThread` tách gói Push (`WELCOME`, `SEAT_UPDATED`, `BOOKING_COMPLETED`). | `ClientHandler.java`<br>`ServerConnection.java`<br>`ServerListenerThread.java`<br>`RequestCallbackRegistry.java` |
| **4. Nghe lén đường truyền & Tấn công Deserialization** | • Mã hóa toàn bộ kết nối bằng **TLS (`SSLServerSocket` / `SSLSocket`, TLSv1.3/TLSv1.2)** với PKCS12 Keystore/Truststore tạo bởi `keytool` (`scripts/generate-tls-certs.ps1`).<br>• Gắn `ObjectInputFilter` (`SerializationFilter`) whitelist lớp hợp lệ, giới hạn `MAX_DEPTH = 20`, `MAX_ARRAY_LENGTH = 10_000`; gỡ bộ đếm tích lũy `streamBytes`/`references` để truyền dữ liệu dài hạn (> 3 MB) không bị rớt kết nối. | `TlsContextFactory.java`<br>`SerializationFilter.java`<br>`SocketServer.java`<br>`ServerConnection.java` |
| **5. Mất kết nối nửa mở (Half-Open TCP) & Đứt mạng chập chờn** | • Client gửi heartbeat `PING` mỗi `20s` (timeout `5s`), đếm `2` lần lỗi liên tiếp để phát hiện Server chết đột ngột.<br>• Server cấp **Session Token** 256-bit khi đăng nhập; khi mất kết nối bất thường giữ phiên + ghế trong **Grace Period** `30s` và đệm Push gửi lỡ.<br>• Client tự kết nối lại theo **Exponential Backoff** (`1s → 2s → 4s → 8s → 16s`) và gửi `RESUME_SESSION` gắn lại `clientId` cũ. | `ClientSessionRegistry.java`<br>`ClientHandler.java`<br>`ServerConnection.java`<br>`ReconnectConfig.java` |
| **6. Khám phá Server tự động trong mạng LAN (Zero-Config)** | • Thiết kế giao thức UDP text gọn (`CINEMA_DISCOVER_V1|<nonce>` và `CINEMA_SERVER_V1|<nonce>|<tcpPort>|<tls>|<name>`).<br>• Client quét qua toàn bộ broadcast address từng `NetworkInterface`, `255.255.255.255` và loopback, lọc theo `nonce` và chọn server có RTT nhỏ nhất. | `DiscoveryProtocol.java`<br>`UdpDiscoveryServer.java`<br>`UdpServerDiscovery.java` |
| **7. An toàn xác thực & Giao dịch cổng thanh toán** | • Băm mật khẩu `PBKDF2WithHmacSHA256` (65.536 vòng, salt ngẫu nhiên 16 byte), khóa đăng nhập sai 5 lần / 5 phút.<br>• Ký/kiểm tra HMAC-SHA512 (VNPay) và HMAC-SHA256 (MoMo) bằng `MessageDigest.isEqual` (constant-time), đối chiếu phương thức thanh toán & tổng tiền, chống callback trùng (idempotent), xử lý `PAID_EXPIRED`.<br>• Escape HTML + Security Headers chống XSS trên HTTP Callback Server. | `AuthService.java`<br>`PasswordHasher.java`<br>`VnPayGateway.java`<br>`MoMoGateway.java`<br>`BookingService.java`<br>`PaymentCallbackServer.java` |
| **8. Thu hồi ghế quá hạn & Tác vụ nền không block Socket** | • `SeatHoldExpirationTask` quét định kỳ `5s` theo từng suất chiếu có ghế quá hạn (`HoldExpiresAt <= now`).<br>• `NotificationDispatcher` chạy `FixedThreadPool(4)` độc lập để tạo ảnh QR, gửi Email SMTP TLS và gọi Twilio SMS bất đồng bộ. | `SeatHoldExpirationTask.java`<br>`NotificationDispatcher.java` |
| **9. Hiển thị tiếng Việt UTF-8 trên Windows Console / PowerShell** | • Ép `System.out`/`System.err` sang `UTF-8` trước khi SLF4J nạp logger (`ConsoleEncoding`).<br>• Cấu hình `-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8` cho `maven-surefire-plugin` và dùng `chcp 65001` trong `run-demo-test.ps1` (ASCII thuần để tương thích PowerShell 5.1). | `ConsoleEncoding.java`<br>`pom.xml`<br>`scripts/run-demo-test.ps1` |
| **10. Quên mật khẩu bằng OTP qua email** | • Thêm 2 lệnh giao thức `FORGOT_PASSWORD` / `RESET_PASSWORD`; Server gửi mã 6 số (`SecureRandom`) qua SMTP ở luồng nền (Virtual Thread).<br>• Mã hết hạn sau 5 phút, dùng 1 lần, chỉ lưu bản băm SHA-256, so sánh constant-time; sai 5 lần hủy mã; chờ 60 giây mới xin lại; tối đa 10 lần/giờ mỗi IP.<br>• Trả cùng một câu cho mọi email để không lộ email đã đăng ký; không ghi OTP/mật khẩu vào nhật ký. | `PasswordResetService.java`<br>`AuthService.java`<br>`EmailService.java`<br>`ClientHandler.java`<br>`ForgotPasswordDialog.java` |

---

## 4. Công nghệ, Thư viện & Chuẩn giao thức áp dụng

| Nhóm | Công nghệ / Thư viện | Phiên bản | Vai trò trong dự án |
| :--- | :--- | :--- | :--- |
| **Nền tảng & Build** | Java JDK & Maven Multi-module | `JDK 24` / `Maven 3.9+` | Virtual Threads, TCP/TLS (`SSLServerSocket`/`SSLSocket`), UDP (`DatagramSocket`), `HttpClient`, `com.sun.net.httpserver.HttpServer`, `ObjectInputFilter`, `PBKDF2WithHmacSHA256`, `Mac` (HMAC) |
| **CSDL & Pool** | SQL Server + `mssql-jdbc` + HikariCP | `13.2.1.jre11` / `5.1.0` | Lưu trữ giao dịch ACID, connection pooling hiệu năng cao, chuẩn hóa UTC |
| **Cấu hình & Log** | `dotenv-java` + `slf4j-api` / `slf4j-simple` | `3.0.0` / `2.0.13` | Tách thông số cấu hình (`application.properties`, `client.properties`) khỏi bí mật (`.env`) và ghi log vận hành |
| **JSON & Web API** | Gson | `2.10.1` | Tạo/đọc JSON khi gọi REST API payOS và đọc webhook |
| **Email & QR Code** | Eclipse Angus Mail (Jakarta Mail) + ZXing | `2.0.2` / `3.5.3` | Gửi email vé HTML qua SMTP STARTTLS (587) kèm ảnh mã QR PNG nhúng inline |
| **UI Dependency (chuẩn bị)** | FlatLaf | `3.4.1` | Khai báo sẵn trong `pom.xml` cho giai đoạn dựng Swing GUI |
| **Kiểm thử** | JUnit Jupiter | `5.10.2` | Kiểm thử đơn vị, bảo mật, tải đồng thời, TLS, khôi phục phiên và UDP Discovery |

---

## 5. Hệ thống kiểm thử đã xây dựng

Dự án đã có **11 lớp test JUnit 5** trên 3 module cùng **1 bộ script E2E live**:

* **`cinema-shared`:**
  * `MessageSerializationTest`: kiểm thử serialize/deserialize `Message`, DTO khôi phục phiên, lọc `SerializationFilter`, khởi tạo `SSLContext`, đóng/mở gói tin `DiscoveryProtocol`.
* **`cinema-server`:**
  * `AppConfigTest`: kiểm tra cấu hình mặc định (cổng, TTL, Grace Period, TLS, UDP Discovery).
  * `CoreAuthAndBookingFlowTest`: luồng đầu-cuối `WELCOME → REGISTER → LOGIN → GET_SEATS → HOLD_SEATS → INIT_PAYMENT → CONFIRM_PAYMENT → Push`.
  * `ConcurrencyBookingLoadTest`: **100 luồng TCP đồng thời tranh 1 ghế**, đặt chéo nhiều ghế không deadlock, tự nhả ghế khi ngắt kết nối, hết hạn TTL.
  * `PaymentAndNotificationIntegrationTest`: luồng thanh toán cổng ngoài, webhook callback & sinh vé QR.
  * `CriticalSecurityFixesTest` (`NT-01..04`): chặn thanh toán MOCK khi tắt chế độ MOCK, bảo vệ chữ ký callback, bảo mật DB/secret, lọc Deserialization.
  * `HighSeverityFixesTest` (`C-01..07`): chống chiếm tài khoản guest, kiểm tra quyền sở hữu đơn, giới hạn số ghế giữ, xử lý `PAID_EXPIRED`, idempotency callback, đối chiếu số tiền, khôi phục đơn sau restart.
  * `MediumSeverityFixesTest` (`TB-01..06`): kiểm tra tồn tại suất chiếu, giới hạn kết nối + read timeout, hàng đợi gửi riêng chống slow client, đồng bộ hủy đơn, ẩn chi tiết lỗi nội bộ, rate-limit login.
  * `LowSeverityFixesTest` (`T-01..04`): chuẩn hóa email, `trustServerCertificate`, cấu hình URL động MoMo, trả lỗi thiếu `MessageType` và kiểm tra HMAC constant-time.
  * `NetworkStabilityImprovementsTest`: truyền liên tục **> 3 MB** trên 1 socket, **220 kết nối Virtual Threads** đồng thời, `INIT_PAYMENT` chậm không chặn `PING`.
  * `TlsAndSessionReconnectTest`: giao tiếp TLS + chặn plaintext, Session Token + Grace Period `30s` + đệm Push + `RESUME_SESSION`, hết hạn Grace Period & hủy token khi `LOGOUT`, và phản hồi `UdpDiscoveryServer`.
* **`cinema-client`:**
  * `ClientNetworkControllerTest`: `BookingController` nhận `WELCOME`/`SEAT_UPDATED`, dịch `CinemaException`, timeout, phát hiện chết qua Heartbeat, kết nối lại qua TLS + Exponential Backoff + `RESUME_SESSION`, xử lý `SESSION_EXPIRED`, và `UdpServerDiscovery` → kết nối TLS.
* **Kịch bản E2E trực tiếp với SQL Server thật:**
  * `LiveDemoScript` + `scripts/run-demo-test.ps1` (`-Mode unit | live | all`): chạy tự động mục `1..10` và kiểm tra tranh ghế + realtime Push giữa 2 Client kết nối vào `ServerApplication`.

---

## 6. Phần định hướng mở rộng tiếp theo (theo `diem_yeu.md`)

Các hạng mục hiện chưa dựng thuộc giai đoạn tiếp theo sau kiểm tra tiến độ:
1. **Giao diện Swing cho Client (mục 3.1) & Server Dashboard thời gian thực (mục 3.7)** (lưu ý bọc cập nhật UI trong `SwingUtilities.invokeLater(...)` theo mục 2.10).
2. **Tự thiết kế giao thức đóng khung 4 byte độ dài + JSON UTF-8 (mục 2.5 / 3.2)** bằng `DataInputStream` / `DataOutputStream` thay thế Java Serialization để hỗ trợ đa ngôn ngữ và dễ phân tích trên Wireshark.
3. **Hạ tầng public callback thanh toán khi demo Internet thật (mục 2.8)** qua ngrok / Cloudflare Tunnel hoặc Reverse Proxy HTTPS.
4. **Mở rộng đa Server (mục 2.9)** nếu cần chia tải nhiều node JVM (dùng khóa tầng DB + Pub/Sub như Redis).
