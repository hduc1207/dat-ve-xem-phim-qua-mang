package com.cinema.client;

import com.cinema.client.config.ClientConfig;
import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.util.ConsoleEncoding;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Kịch bản kiểm thử End-to-End tự động chạy trực tiếp vào ServerApplication + SQL Server thật,
 * kiểm chứng toàn bộ các mục 1..10 trên menu Client cùng luồng tranh ghế & Server Push 2 Client.
 */
public class LiveDemoScript {

    static {
        ConsoleEncoding.ensureUtf8();
    }

    public static void main(String[] args) {
        ClientConfig config = new ClientConfig();
        String host = args.length > 0 ? args[0] : config.getServerHost();
        int port = args.length > 1 ? Integer.parseInt(args[1]) : config.getServerPort();
        boolean useTls = config.isTlsEnabled();

        System.out.println("============================================================");
        System.out.println("   KỊCH BẢN TEST E2E LIVE (MỤC 1 -> 10 + 2 CLIENT PUSH)    ");
        System.out.println("============================================================");

        try {
            if (args.length == 0 && config.isDiscoveryEnabled()) {
                System.out.println("[0/10] Đang dò Server trong mạng LAN qua UDP cổng " + config.getDiscoveryUdpPort() + "...");
                List<DiscoveryProtocol.DiscoveredServer> found = BookingController.discoverLanServers(
                        config.getDiscoveryUdpPort(),
                        config.getDiscoveryTimeoutMs(),
                        config.isDiscoveryIncludeLoopback());
                assertCondition(!found.isEmpty(), "Không tìm thấy Server nào qua UDP LAN Discovery (hãy kiểm tra ServerApplication đã chạy chưa)");
                DiscoveryProtocol.DiscoveredServer chosen = found.get(0);
                host = chosen.host();
                port = chosen.tcpPort();
                useTls = chosen.tlsEnabled();
                System.out.println("  [PASS] UDP Discovery -> " + chosen);
            }

            String suffix = String.valueOf(System.currentTimeMillis());
            String email1 = "script1." + suffix + "@cinema.vn";
            String email2 = "script2." + suffix + "@cinema.vn";
            String pass = "Demo@123";

            BlockingQueue<SeatUpdateEvent> client2PushQueue = new LinkedBlockingQueue<>();

            try (BookingController client1 = new BookingController(config.createServerConnection(useTls));
                 BookingController client2 = new BookingController(config.createServerConnection(useTls))) {

                client2.addListener(new ClientEventListener() {
                    @Override
                    public void onSeatsUpdated(SeatUpdateEvent event) {
                        client2PushQueue.offer(event);
                    }
                });

                client1.connect(host, port);
                client2.connect(host, port);
                System.out.printf("  [PASS] Kết nối TLS=%s tới %s:%d | Client1=%s | Client2=%s%n",
                        client1.isTlsEnabled() ? "ON" : "OFF", host, port,
                        client1.getClientId(), client2.getClientId());

                // Mục 1: Đăng ký tài khoản mới (REGISTER)
                User u1 = client1.register("Script Demo 1", email1, "0901110001", pass);
                assertCondition(u1 != null && client1.getSessionToken() != null, "REGISTER không cấp User/Token");
                System.out.println("[1/10 PASS] REGISTER tài khoản " + email1 + " (lưu dbo.Users + nhận Session Token)");

                // Mục 3 & 2: Đăng xuất (LOGOUT) rồi Đăng nhập lại (LOGIN)
                client1.logout();
                assertCondition(client1.getCurrentUser() == null && client1.getSessionToken() == null, "LOGOUT chưa xóa phiên");
                User loggedIn = client1.login(email1, pass);
                assertCondition(loggedIn != null && client1.getSessionToken() != null, "LOGIN thất bại");
                System.out.println("[2&3/10 PASS] LOGOUT và LOGIN lại thành công cho " + email1);

                // Client 2 cũng đăng ký tài khoản riêng để giả lập người dùng thứ 2
                client2.register("Script Demo 2", email2, "0902220002", pass);

                // Mục 4 & 5: Duyệt phim, suất chiếu & sơ đồ ghế
                List<Movie> movies = client1.getMovies();
                assertCondition(!movies.isEmpty(), "Danh sách phim trong DB đang rỗng");

                String chosenShowtimeId = null;
                List<String> freeSeats = List.of();
                for (Movie m : movies) {
                    List<Showtime> showtimes = client1.getShowtimes(m.getId());
                    for (Showtime st : showtimes) {
                        List<Seat> seats = client1.getSeats(st.getId());
                        List<String> avail = seats.stream()
                                .filter(s -> s.getStatus() == SeatStatus.AVAILABLE)
                                .map(Seat::getSeatId)
                                .toList();
                        if (avail.size() >= 3) {
                            chosenShowtimeId = st.getId();
                            freeSeats = avail;
                            break;
                        }
                    }
                    if (chosenShowtimeId != null) {
                        break;
                    }
                }
                assertCondition(chosenShowtimeId != null && freeSeats.size() >= 3,
                        "Không tìm thấy suất chiếu nào còn ít nhất 3 ghế AVAILABLE để test");

                // Client 2 cũng mở sơ đồ ghế cùng suất chiếu để nhận Server Push
                client2.getSeats(chosenShowtimeId);
                client2PushQueue.clear();

                String seatA = freeSeats.get(0);
                String seatB = freeSeats.get(1);
                String seatC = freeSeats.get(2);
                System.out.printf("[4&5/10 PASS] Chọn suất %s | 3 ghế trống dùng test: %s, %s, %s%n",
                        chosenShowtimeId, seatA, seatB, seatC);

                // Mục 6: Giữ 2 ghế (seatA, seatB) -> kiểm tra Push sang Client 2 & chống tranh ghế
                HoldSeatResponse hold1 = client1.holdSeats(chosenShowtimeId, List.of(seatA, seatB));
                assertCondition(hold1.getHeldSeats().size() == 2, "HOLD_SEATS phải giữ đủ 2 ghế");
                SeatUpdateEvent pushHold = awaitPushForSeat(client2PushQueue, chosenShowtimeId, seatA, SeatStatus.HOLDING);
                assertCondition(pushHold != null, "Client 2 không nhận được push SEAT_UPDATED khi Client 1 giữ ghế");

                boolean conflictBlocked = false;
                try {
                    client2.holdSeats(chosenShowtimeId, List.of(seatA));
                } catch (TicketSoldOutException ex) {
                    conflictBlocked = (ex.getErrorCode() == ErrorCode.TICKET_SOLD_OUT);
                }
                assertCondition(conflictBlocked, "Client 2 phải bị chặn TICKET_SOLD_OUT khi tranh ghế " + seatA);
                System.out.printf("[6/10 PASS] HOLD_SEATS (%s, %s) + Client 2 nhận push HOLDING + chặn tranh ghế%n",
                        seatA, seatB);

                // Mục 7: Nhả bớt seatB
                boolean released = client1.releaseSeats(chosenShowtimeId, List.of(seatB));
                assertCondition(released, "RELEASE_SEATS thất bại với " + seatB);
                SeatUpdateEvent pushRelease = awaitPushForSeat(client2PushQueue, chosenShowtimeId, seatB, SeatStatus.AVAILABLE);
                assertCondition(pushRelease != null, "Client 2 không nhận được push AVAILABLE khi nhả " + seatB);
                System.out.println("[7/10 PASS] RELEASE_SEATS (" + seatB + ") + đồng bộ trạng thái AVAILABLE");

                // Mục 8 (tạo đơn chờ) & Mục 9 (kiểm tra PENDING_PAYMENT + Hủy đơn)
                client1.holdSeats(chosenShowtimeId, List.of(seatC));
                PaymentInitResponse pendingOrder = client1.initPayment(
                        chosenShowtimeId, List.of(seatC), u1, PaymentMethod.MOCK);
                BookingResultResponse pendingStatus = client1.checkPaymentStatus(pendingOrder.getBookingId());
                assertCondition(pendingStatus.getStatus() == BookingStatus.PENDING_PAYMENT,
                        "Trạng thái đơn mới tạo phải là PENDING_PAYMENT");

                boolean cancelled = client1.cancelBooking(pendingOrder.getBookingId());
                assertCondition(cancelled, "CANCEL_BOOKING thất bại với đơn " + pendingOrder.getBookingId());
                BookingResultResponse cancelledStatus = client1.checkPaymentStatus(pendingOrder.getBookingId());
                assertCondition(cancelledStatus.getStatus() == BookingStatus.CANCELLED,
                        "Trạng thái sau hủy phải là CANCELLED");
                System.out.println("[9/10 PASS] CHECK_PAYMENT_STATUS + CANCEL_BOOKING (" + pendingOrder.getBookingId()
                        + " -> CANCELLED, ghế " + seatC + " tự nhả)");

                // Mục 8 (thanh toán chốt vé thật cho seatA) & kiểm tra PAID qua Mục 9
                PaymentInitResponse payOrder = client1.initPayment(
                        chosenShowtimeId, List.of(seatA), u1, PaymentMethod.MOCK);
                BookingResultResponse paidResult = client1.confirmMockPayment(payOrder.getBookingId());
                assertCondition(paidResult.getStatus() == BookingStatus.PAID && paidResult.getTickets().size() == 1,
                        "CONFIRM_PAYMENT thất bại hoặc không sinh vé");
                Ticket issuedTicket = paidResult.getTickets().get(0);
                SeatUpdateEvent pushBooked = awaitPushForSeat(client2PushQueue, chosenShowtimeId, seatA, SeatStatus.BOOKED);
                assertCondition(pushBooked != null, "Client 2 không nhận được push BOOKED sau thanh toán");

                BookingResultResponse verifiedPaid = client1.checkPaymentStatus(payOrder.getBookingId());
                assertCondition(verifiedPaid.getStatus() == BookingStatus.PAID, "Kiểm tra lại đơn đã thanh toán thất bại");
                System.out.printf("[8/10 PASS] Thanh toán MOCK thành công đơn %s | Vé=%s | QR=%s%n",
                        payOrder.getBookingId(), issuedTicket.getTicketCode(), issuedTicket.getQrContent());

                // Mục 10: PING -> PONG
                assertCondition(client1.ping(), "PING thất bại");
                System.out.println("[10/10 PASS] PING -> PONG & DISCONNECT hoàn tất");
            }

            System.out.println("============================================================");
            System.out.println("  KẾT QUẢ E2E LIVE: TOÀN BỘ 10 BƯỚC ĐỀU PASS!              ");
            System.out.println("============================================================");
        } catch (Throwable ex) {
            System.err.println("\n[FAIL] Kịch bản test E2E thất bại: " + ex.getMessage());
            if (ex instanceof CinemaException ce) {
                System.err.println("  ErrorCode: " + ce.getErrorCode());
            }
            System.exit(1);
        }
    }

    private static SeatUpdateEvent awaitPushForSeat(BlockingQueue<SeatUpdateEvent> queue,
                                                      String showtimeId,
                                                      String seatId,
                                                      SeatStatus expectedStatus) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            long waitMs = Math.max(50L, deadline - System.currentTimeMillis());
            SeatUpdateEvent event = queue.poll(waitMs, TimeUnit.MILLISECONDS);
            if (event == null || !showtimeId.equals(event.getShowtimeId()) || event.getUpdatedSeats() == null) {
                continue;
            }
            boolean matched = event.getUpdatedSeats().stream()
                    .anyMatch(s -> seatId.equals(s.getSeatId()) && s.getStatus() == expectedStatus);
            if (matched) {
                return event;
            }
        }
        return null;
    }

    private static void assertCondition(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
