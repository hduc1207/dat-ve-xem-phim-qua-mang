# ĐIỂM YẾU CẦN KHẮC PHỤC VÀ HƯỚNG PHÁT TRIỂN

**Ứng dụng Hệ thống Đặt vé (Ticket Booking System) qua mạng**  
**Môn học:** Lập trình mạng

| Mục | Nội dung |
| :--- | :--- |
| **Dự án** | `dat_ve_qua_mang` (`cinema-shared`, `cinema-server`, `cinema-client`) |
| **Góc độ đánh giá** | Lập trình mạng: giao thức, socket, đa luồng, kết nối, bảo mật đường truyền |
| **Hình thức** | Đọc và phân tích mã nguồn |
| **Ngày thực hiện** | 05/12/2026 |

---

## MỤC LỤC

1. [Tổng quan](#1-tổng-quan)
   * 1.1. [Bảng tổng hợp điểm yếu](#11-bảng-tổng-hợp-điểm-yếu)
2. [Chi tiết các điểm yếu cần khắc phục](#2-chi-tiết-các-điểm-yếu-cần-khắc-phục)
   * 2.1. [Kết nối bị đứt sau khi truyền khoảng 2 MB dữ liệu](#21-kết-nối-bị-đứt-sau-khi-truyền-khoảng-2-mb-dữ-liệu)
   * 2.2. [Không mã hóa đường truyền](#22-không-mã-hóa-đường-truyền)
   * 2.3. [Phiên làm việc gắn chặt với kết nối TCP, không có cơ chế kết nối lại](#23-phiên-làm-việc-gắn-chặt-với-kết-nối-tcp-không-có-cơ-chế-kết-nối-lại)
   * 2.4. [Client không phát hiện được khi server mất kết nối đột ngột](#24-client-không-phát-hiện-được-khi-server-mất-kết-nối-đột-ngột)
   * 2.5. [Giao thức phụ thuộc hoàn toàn vào Java Serialization](#25-giao-thức-phụ-thuộc-hoàn-toàn-vào-java-serialization)
   * 2.6. [Mô hình mỗi client hai luồng, giới hạn số người dùng thấp](#26-mô-hình-mỗi-client-hai-luồng-giới-hạn-số-người-dùng-thấp)
   * 2.7. [Yêu cầu của một client được xử lý tuần tự](#27-yêu-cầu-của-một-client-được-xử-lý-tuần-tự)
   * 2.8. [Callback thanh toán chỉ hoạt động trên máy cá nhân](#28-callback-thanh-toán-chỉ-hoạt-động-trên-máy-cá-nhân)
   * 2.9. [Chỉ chạy được một server](#29-chỉ-chạy-được-một-server)
   * 2.10. [Sự kiện push chạy trên luồng mạng của client](#210-sự-kiện-push-chạy-trên-luồng-mạng-của-client)
3. [Hướng phát triển](#3-hướng-phát-triển)
   * 3.1. [Xây dựng giao diện Swing cho client](#31-xây-dựng-giao-diện-swing-cho-client)
   * 3.2. [Tự thiết kế giao thức truyền tin](#32-tự-thiết-kế-giao-thức-truyền-tin)
   * 3.3. [Kết nối lại và khôi phục phiên](#33-kết-nối-lại-và-khôi-phục-phiên)
   * 3.4. [Mã hóa đường truyền bằng TLS](#34-mã-hóa-đường-truyền-bằng-tls)
   * 3.5. [Tìm server trong mạng LAN bằng UDP](#35-tìm-server-trong-mạng-lan-bằng-udp)
   * 3.6. [Nâng khả năng chịu tải](#36-nâng-khả-năng-chịu-tải)
   * 3.7. [Trang quản trị theo thời gian thực](#37-trang-quản-trị-theo-thời-gian-thực)
   * 3.8. [Tính năng mở rộng khác](#38-tính-năng-mở-rộng-khác)
4. [Kế hoạch thực hiện đề xuất](#4-kế-hoạch-thực-hiện-đề-xuất)
5. [Ghi chú](#5-ghi-chú)

---

## 1. Tổng quan

Tài liệu này tổng hợp các điểm yếu còn tồn tại trong phần giao tiếp mạng của hệ thống đặt vé và đề xuất hướng phát triển tiếp theo. Nội dung tập trung vào các vấn đề thuộc phạm vi môn Lập trình mạng: cách thiết kế giao thức, cách quản lý kết nối TCP, mô hình đa luồng và an toàn đường truyền.

Phiên bản hiện tại đã xử lý tốt nhiều điểm quan trọng: tạo `ObjectOutputStream` trước `ObjectInputStream` để tránh treo khi khởi tạo, gọi `reset()` trước mỗi lần gửi, ghép cặp yêu cầu và phản hồi bằng `requestId`, tách luồng đọc nền ở client, dùng hàng đợi gửi riêng cho từng client ở server, có timeout và heartbeat. Các điểm yếu dưới đây là những phần còn thiếu hoặc chưa đúng.

### 1.1. Bảng tổng hợp điểm yếu

| STT | Mức độ | Điểm yếu |
| :---: | :---: | :--- |
| 1 | **Cao** | Kết nối bị đứt sau khi truyền khoảng 2 MB dữ liệu |
| 2 | **Cao** | Không mã hóa đường truyền |
| 3 | **Cao** | Phiên làm việc gắn chặt với kết nối TCP, không có cơ chế kết nối lại |
| 4 | **Trung bình** | Client không phát hiện được khi server mất kết nối đột ngột |
| 5 | **Trung bình** | Giao thức phụ thuộc hoàn toàn vào Java Serialization |
| 6 | **Trung bình** | Mô hình mỗi client hai luồng, giới hạn số người dùng thấp |
| 7 | **Trung bình** | Yêu cầu của một client được xử lý tuần tự |
| 8 | **Trung bình** | Callback thanh toán chỉ hoạt động trên máy cá nhân |
| 9 | **Thấp** | Chỉ chạy được một server |
| 10 | **Thấp** | Sự kiện push chạy trên luồng mạng của client |

> **Lưu ý về mức độ:** 
> * **Mức Cao:** Lỗi làm hệ thống chạy sai hoặc lộ dữ liệu, cần sửa trước khi demo. 
> * **Mức Trung bình:** Ảnh hưởng tới độ ổn định và trải nghiệm. 
> * **Mức Thấp:** Giới hạn về thiết kế, nên ghi nhận trong báo cáo.

---

## 2. Chi tiết các điểm yếu cần khắc phục

### 2.1. Kết nối bị đứt sau khi truyền khoảng 2 MB dữ liệu
* **Mức độ:** Cao
* **Vị trí:** `cinema-shared/.../protocol/SerializationFilter.java` (dòng 14 và 55)
* **Mô tả:**
  * Bộ lọc `ObjectInputFilter` từ chối gói tin khi `filterInfo.streamBytes()` vượt quá 2 MB. Tuy nhiên `streamBytes()` không phải kích thước của một gói tin mà là tổng số byte đã đọc từ khi luồng được mở. Bộ lọc được gắn ở cả server (`ClientHandler`) và client (`ServerConnection`).
  * Phía client nhận sơ đồ ghế và các gói `SEAT_UPDATED` có dung lượng khá lớn, nên khi người dùng ngồi xem một suất chiếu có nhiều người thao tác, tổng dữ liệu nhận được sẽ chạm mốc 2 MB sau một thời gian. Từ lúc đó mọi gói tin mới đều bị từ chối và kết nối hỏng.
  * Các test hiện có không phát hiện được lỗi này vì mỗi test chỉ gửi vài gói tin.
* **Cách khắc phục:**
  * Bỏ điều kiện `streamBytes` hoặc nâng giới hạn lên rất cao, chỉ giữ các giới hạn `depth`, `references`, `arrayLength`.
  * **Cách triệt để:** Tự đóng khung gói tin (mỗi gói có 4 byte độ dài ở đầu) và giới hạn kích thước theo từng gói (xem mục 3.2).
  * Bổ sung test gửi liên tục nhiều gói tin lớn trên cùng một kết nối.

### 2.2. Không mã hóa đường truyền
* **Mức độ:** Cao
* **Vị trí:** `SocketServer.java`, `ServerConnection.java`
* **Mô tả:**
  * Client và server giao tiếp qua TCP thường. Toàn bộ dữ liệu, kể cả email và mật khẩu trong lệnh `LOGIN`, đi qua mạng ở dạng rõ. Dùng Wireshark bắt gói trên cùng mạng LAN là đọc được.
* **Cách khắc phục:**
  * Chuyển sang `SSLServerSocket` và `SSLSocket`, tạo chứng chỉ bằng `keytool`.
  * Client cấu hình truststore chứa chứng chỉ của server.

### 2.3. Phiên làm việc gắn chặt với kết nối TCP, không có cơ chế kết nối lại
* **Mức độ:** Cao
* **Vị trí:** `ClientHandler.java` (`cleanup`), `ServerConnection.java`
* **Mô tả:**
  * Mỗi lần kết nối, server cấp một `clientId` mới. Khi kết nối bị đứt, dù chỉ trong một giây do mạng chập chờn, server sẽ hủy phiên, nhả toàn bộ ghế đang giữ và hủy đơn đang chờ thanh toán.
  * Phía client không tự kết nối lại. Người dùng phải khởi động lại thao tác từ đầu và có thể mất ghế đã chọn.
* **Cách khắc phục:**
  * Server cấp session token khi đăng nhập. Khi client kết nối lại và gửi kèm token, server gắn kết nối mới vào phiên cũ.
  * Khi mất kết nối, server chờ một khoảng thời gian ngắn (ví dụ 30 giây) rồi mới nhả ghế.
  * Client tự động kết nối lại với thời gian chờ tăng dần (1s, 2s, 4s...).

### 2.4. Client không phát hiện được khi server mất kết nối đột ngột
* **Mức độ:** Trung bình
* **Vị trí:** `ServerConnection.java` (`startHeartbeat`)
* **Mô tả:**
  * Client gửi `PING` mỗi 20 giây, nhưng khi `PING` thất bại thì lỗi bị bỏ qua (`catch (CinemaException ignored)`).
  * Nếu máy chủ mất điện hoặc bị rút dây mạng, phía client không nhận được gói `FIN` nào nên vẫn tưởng kết nối còn sống. Đây là tình trạng *half-open connection* của TCP. Người dùng chỉ biết khi thao tác tiếp và bị timeout.
* **Cách khắc phục:**
  * Đếm số lần `PING` thất bại liên tiếp. Nếu vượt quá 2 hoặc 3 lần thì chủ động đóng kết nối, báo cho giao diện và kích hoạt kết nối lại.

### 2.5. Giao thức phụ thuộc hoàn toàn vào Java Serialization
* **Mức độ:** Trung bình
* **Vị trí:** `Message.java` và toàn bộ gói `protocol`
* **Mô tả:**
  * Dữ liệu được gửi bằng `ObjectOutputStream`. Cách này nhanh để làm nhưng có một số hạn chế:
    * Chỉ client viết bằng Java mới giao tiếp được, không thể làm client web hoặc mobile.
    * Không đọc được nội dung gói tin bằng Wireshark, khó gỡ lỗi.
    * Thay đổi một lớp model là client cũ không còn tương thích.
    * Java Serialization có lịch sử nhiều lỗ hổng bảo mật, phải duy trì bộ lọc cẩn thận.
    * Không thể hiện được phần kiến thức cốt lõi của môn học là tự đóng khung gói tin trên luồng byte TCP.
* **Cách khắc phục:**
  * Tự thiết kế giao thức: mỗi gói gồm 4 byte độ dài và phần thân là JSON, đọc ghi bằng `DataInputStream` và `DataOutputStream`. Chi tiết ở mục 3.2.

### 2.6. Mô hình mỗi client hai luồng, giới hạn số người dùng thấp
* **Mức độ:** Trung bình
* **Vị trí:** `SocketServer.java`, `ClientHandler.java`, `application.properties`
* **Mô tả:**
  * Mỗi kết nối dùng một luồng đọc trong thread pool và một luồng ghi tạo riêng. Với cấu hình `server.thread.pool.size=50`, server chỉ phục vụ tối đa 50 client cùng lúc, nhưng thực tế dùng khoảng 100 luồng.
* **Cách khắc phục:**
  * Chuyển sang virtual threads (`Executors.newVirtualThreadPerTaskExecutor()`), có sẵn từ Java 21. Cách này thay đổi ít code nhất.
  * Hoặc chuyển sang Java NIO với `Selector` để một luồng quản lý nhiều kết nối.
  * Viết load test để đo số kết nối tối đa trước và sau khi thay đổi.

### 2.7. Yêu cầu của một client được xử lý tuần tự
* **Mức độ:** Trung bình
* **Vị trí:** `ClientHandler.java` (vòng lặp `run`)
* **Mô tả:**
  * Luồng đọc vừa nhận vừa xử lý yêu cầu. Lệnh `INIT_PAYMENT` với MoMo có thể gọi HTTP mất tới 15 giây. Trong thời gian đó `PING` và các lệnh khác của cùng client phải chờ, `PING` phía client hết thời gian 5 giây và bị coi là thất bại.
* **Cách khắc phục:**
  * Đưa các lệnh chậm (gọi cổng thanh toán, truy vấn nặng) sang thread pool riêng. Luồng đọc chỉ nhận gói và chuyển đi, kết quả trả về qua hàng đợi gửi với đúng `requestId`.

### 2.8. Callback thanh toán chỉ hoạt động trên máy cá nhân
* **Mức độ:** Trung bình
* **Vị trí:** `PaymentCallbackServer.java`, `AppConfig.java`
* **Mô tả:**
  * Server HTTP nhận callback chạy ở cổng 8080, các URL trả về mặc định là `http://localhost:8080/...`. VNPay và MoMo gọi IPN từ máy chủ của họ trên Internet nên không tới được địa chỉ này. Kết nối cũng không dùng HTTPS.
* **Cách khắc phục:**
  * **Khi demo:** Dùng ngrok hoặc Cloudflare Tunnel để có địa chỉ công khai, cấu hình địa chỉ đó trong file `.env`.
  * **Khi triển khai:** Đặt sau reverse proxy (Nginx) có chứng chỉ HTTPS.

### 2.9. Chỉ chạy được một server
* **Mức độ:** Thấp
* **Vị trí:** `TicketManager.java`
* **Mô tả:**
  * Khóa `synchronized` theo suất chiếu chỉ có tác dụng trong một JVM. Nếu chạy hai server song song để chia tải, cơ chế chống tranh ghế chỉ còn dựa vào điều kiện trong câu lệnh SQL. Việc phát cập nhật ghế cũng chỉ tới các client nối vào cùng server.
* **Cách khắc phục:**
  * Với phạm vi môn học, chấp nhận một server và ghi rõ giới hạn này trong báo cáo.
  * Nếu muốn mở rộng: dùng khóa ở tầng CSDL (`UPDLOCK`, `ROWLOCK`) và một kênh publish/subscribe (ví dụ Redis) để đồng bộ sự kiện giữa các server.

### 2.10. Sự kiện push chạy trên luồng mạng của client
* **Mức độ:** Thấp
* **Vị trí:** `ServerListenerThread.java`
* **Mô tả:**
  * Các hàm xử lý `SEAT_UPDATED` và `BOOKING_COMPLETED` được gọi ngay trên luồng đọc socket. Khi làm giao diện Swing, nếu cập nhật giao diện trực tiếp ở đây sẽ vi phạm quy tắc luồng của Swing; nếu xử lý chậm sẽ làm trễ các phản hồi khác.
* **Cách khắc phục:**
  * Trong giao diện, bọc mọi thao tác cập nhật bằng `SwingUtilities.invokeLater(...)`.

---

## 3. Hướng phát triển

Các hướng dưới đây được sắp xếp từ dễ đến khó. Ba hướng đầu (giao diện, giao thức tự thiết kế, kết nối lại) nên ưu tiên vì vừa hoàn thiện sản phẩm vừa thể hiện rõ kiến thức của môn học.

### 3.1. Xây dựng giao diện Swing cho client
* Màn hình đăng nhập, danh sách phim, suất chiếu và sơ đồ ghế.
* Sơ đồ ghế đổi màu ngay khi nhận `SEAT_UPDATED`, có đồng hồ đếm ngược thời gian giữ ghế.
* Hiển thị trạng thái kết nối (đang kết nối, mất kết nối, đang kết nối lại).

### 3.2. Tự thiết kế giao thức truyền tin
* Mỗi gói tin gồm 4 byte độ dài (`int`) và phần thân JSON mã hóa UTF-8.
* Phần thân có các trường: `version`, `type`, `requestId`, `payload`, `error`.
* Đọc ghi bằng `DataInputStream.readInt()` + `readFully()` và `DataOutputStream.writeInt()` + `write()`; giới hạn kích thước tối đa mỗi gói (ví dụ 1 MB).
* Viết tài liệu mô tả giao thức (danh sách lệnh, cấu trúc gói, mã lỗi). Đây là phần thể hiện rõ nhất kiến thức lập trình mạng.

### 3.3. Kết nối lại và khôi phục phiên
* Session token cấp khi đăng nhập, gửi lại khi kết nối lại.
* Server giữ phiên thêm một khoảng thời gian sau khi mất kết nối.
* Client kết nối lại tự động với thời gian chờ tăng dần.

### 3.4. Mã hóa đường truyền bằng TLS
* Dùng `SSLServerSocket` và `SSLSocket`, chứng chỉ tạo bằng `keytool`.
* Chụp Wireshark trước và sau khi bật TLS để đưa vào báo cáo.

### 3.5. Tìm server trong mạng LAN bằng UDP
* Client gửi gói UDP broadcast hoặc multicast hỏi địa chỉ server.
* Server lắng nghe bằng `DatagramSocket` hoặc `MulticastSocket` và trả về IP, cổng TCP.
* Giúp dự án sử dụng cả TCP và UDP, người dùng không cần nhập địa chỉ IP bằng tay.

### 3.6. Nâng khả năng chịu tải
* Chuyển sang virtual threads hoặc NIO `Selector`.
* Viết công cụ load test mô phỏng vài trăm client, đo thời gian phản hồi và số kết nối tối đa, đưa kết quả vào báo cáo.

### 3.7. Trang quản trị theo thời gian thực
* Hiển thị số client đang online, ghế đang được giữ ở từng suất chiếu, doanh thu trong ngày.
* Dữ liệu được server đẩy xuống liên tục, tận dụng cơ chế push đã có.

### 3.8. Tính năng mở rộng khác
* Chat hỗ trợ khách hàng giữa client và nhân viên qua cùng kết nối TCP.
* Thông báo khi suất chiếu sắp bắt đầu hoặc khi ghế mình quan tâm được nhả ra.
* Ghi log lưu lượng mạng (số gói, số byte theo từng loại lệnh) để phân tích.

---

## 4. Kế hoạch thực hiện đề xuất

| Giai đoạn | Công việc | Kết quả |
| :--- | :--- | :--- |
| **Giai đoạn 1** | Sửa lỗi giới hạn 2 MB (mục 2.1), xử lý `PING` thất bại (mục 2.4), tách lệnh chậm khỏi luồng đọc (mục 2.7) | Kết nối ổn định khi dùng lâu |
| **Giai đoạn 2** | Làm giao diện Swing (mục 3.1), bổ sung kết nối lại và session token (mục 2.3, 3.3) | Ứng dụng dùng được hoàn chỉnh, chịu được mạng chập chờn |
| **Giai đoạn 3** | Tự thiết kế giao thức JSON có độ dài (mục 3.2), bật TLS (mục 3.4) | Giao thức rõ ràng, đường truyền được mã hóa |
| **Giai đoạn 4** | UDP tìm server (mục 3.5), virtual threads và load test (mục 3.6), trang quản trị (mục 3.7) | Các tính năng mở rộng, có số liệu đo đạc |

---

## 5. Ghi chú

* Đánh giá dựa trên việc đọc mã nguồn, chưa chạy thử trên hệ thống thật.
* Lỗi giới hạn 2 MB được suy ra từ cách Java tính `streamBytes()`. Nên viết một test gửi liên tục nhiều gói tin trên cùng một kết nối để xác nhận trước khi sửa.
* Tài liệu không bao gồm các vấn đề về giao diện người dùng vì phần này chưa được xây dựng.