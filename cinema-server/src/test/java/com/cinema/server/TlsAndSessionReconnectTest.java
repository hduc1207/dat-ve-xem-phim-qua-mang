package com.cinema.server;

import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.network.UdpDiscoveryServer;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.repository.UserRepository;
import com.cinema.server.service.AuthService;
import com.cinema.server.service.PasswordHasher;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Showtime;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.SerializationFilter;
import com.cinema.shared.protocol.TlsContextFactory;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.ResumeSessionRequest;
import com.cinema.shared.protocol.dto.ResumeSessionResponse;
import com.cinema.shared.protocol.dto.WelcomeEvent;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử xác minh cụm lỗi mức Cao còn lại trong diem_yeu.md:
 * - Mục 2.2: Mã hóa đường truyền bằng TLS (SSLServerSocket / SSLSocket).
 * - Mục 2.3: Session Token, giữ ghế khi đứt kết nối tạm thời (Grace Period) và
 * RESUME_SESSION.
 */
class TlsAndSessionReconnectTest {

    private static final String TLS_PASS = "cinema-dev-tls-2026";

    @Test
    void fix22_shouldEncryptTrafficOverTlsAndRejectPlaintextClients() throws Exception {
        InMemoryUserRepo userRepo = new InMemoryUserRepo();
        PasswordHasher hasher = new PasswordHasher();
        userRepo.createUser("Nguyen TLS", "tls@cinema.vn", "0901112222", hasher.hash("secret123"), "CUSTOMER");

        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new InMemoryShowtimeRepo(), new InMemorySeatRepo(), registry, 300);
        AuthService authService = new AuthService(userRepo, hasher);

        TlsContextFactory.TlsServerConfig serverTls = new TlsContextFactory.TlsServerConfig(
                true, "certs/cinema-server.p12", TLS_PASS, "PKCS12");
        TlsContextFactory.TlsClientConfig clientTls = new TlsContextFactory.TlsClientConfig(
                true, "certs/cinema-truststore.p12", TLS_PASS, "PKCS12", true);

        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, null, authService, true, 50, 10_000, 30_000L, serverTls)) {
            server.start();
            assertTrue(server.isTlsEnabled());
            int port = server.getActualPort();

            // 1. Kết nối bằng SSLSocket tin cậy truststore -> handshake TLSv1.3 / TLSv1.2
            // thành công
            SSLContext sslCtx = TlsContextFactory.createClientSslContext(clientTls);
            try (SSLSocket sslSocket = (SSLSocket) sslCtx.getSocketFactory().createSocket("127.0.0.1", port)) {
                TlsContextFactory.configureClientSocket(sslSocket, true);
                sslSocket.startHandshake();
                String protocol = sslSocket.getSession().getProtocol();
                assertTrue("TLSv1.3".equals(protocol) || "TLSv1.2".equals(protocol),
                        "Phải đàm phán giao thức TLS an toàn, thực tế: " + protocol);

                ObjectOutputStream oos = new ObjectOutputStream(sslSocket.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(sslSocket.getInputStream());
                ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());

                Message welcome = (Message) ois.readObject();
                assertEquals(MessageType.WELCOME, welcome.getType());

                oos.reset();
                oos.writeObject(Message.request(MessageType.LOGIN, "TLS",
                        new LoginRequest("tls@cinema.vn", "secret123")));
                oos.flush();

                Message loginRes = (Message) ois.readObject();
                assertTrue(loginRes.isSuccess());
                AuthResponse auth = loginRes.getPayloadAs(AuthResponse.class);
                assertNotNull(auth.getSessionToken());
            }

            // 2. Kết nối TCP thường (không TLS) gửi byte rác/ObjectStream phải thất bại
            try (Socket plainSocket = new Socket("127.0.0.1", port)) {
                plainSocket.setSoTimeout(1500);
                assertThrows(IOException.class, () -> {
                    ObjectOutputStream plainOut = new ObjectOutputStream(plainSocket.getOutputStream());
                    plainOut.flush();
                    ObjectInputStream plainIn = new ObjectInputStream(plainSocket.getInputStream());
                    plainIn.readObject();
                });
            }
        }
    }

    @Test
    void fix23_shouldPreserveHeldSeatsDuringGracePeriodResumeSessionAndFlushBufferedPush() throws Exception {
        InMemoryUserRepo userRepo = new InMemoryUserRepo();
        PasswordHasher hasher = new PasswordHasher();
        userRepo.createUser("Nguyen A", "a@cinema.vn", "0901234567", hasher.hash("secret123"), "CUSTOMER");
        userRepo.createUser("Tran B", "b@cinema.vn", "0907654321", hasher.hash("secret123"), "CUSTOMER");

        InMemorySeatRepo seatRepo = new InMemorySeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new InMemoryShowtimeRepo(), seatRepo, registry, 300);
        AuthService authService = new AuthService(userRepo, hasher);

        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, null, authService,
                true, 50, 10_000, 5_000L, TlsContextFactory.TlsServerConfig.disabled())) {
            server.start();
            int port = server.getActualPort();

            String originalClientId;
            String sessionToken;

            // Kết nối 1: đăng nhập, xem suất chiếu, giữ ghế A1 rồi cắt kết nối đột ngột
            // (không gửi DISCONNECT)
            Socket s1 = new Socket("127.0.0.1", port);
            ObjectOutputStream oos1 = new ObjectOutputStream(s1.getOutputStream());
            oos1.flush();
            ObjectInputStream ois1 = new ObjectInputStream(s1.getInputStream());
            WelcomeEvent w1 = ((Message) ois1.readObject()).getPayloadAs(WelcomeEvent.class);
            originalClientId = w1.getClientId();

            oos1.writeObject(Message.request(MessageType.LOGIN, originalClientId,
                    new LoginRequest("a@cinema.vn", "secret123")));
            oos1.flush();
            AuthResponse authRes = ((Message) ois1.readObject()).getPayloadAs(AuthResponse.class);
            sessionToken = authRes.getSessionToken();
            assertNotNull(sessionToken);

            oos1.writeObject(Message.request(MessageType.GET_SEATS, originalClientId, "ST-01"));
            oos1.flush();
            assertTrue(((Message) ois1.readObject()).isSuccess());

            oos1.writeObject(Message.request(MessageType.HOLD_SEATS, originalClientId,
                    new HoldSeatRequest("ST-01", List.of("A1"))));
            oos1.flush();
            assertTrue(((Message) ois1.readObject()).isSuccess());

            // Đứt mạng đột ngột
            s1.close();

            // Chờ server chuyển phiên sang trạng thái DETACHED
            long waitDeadline = System.currentTimeMillis() + 2000;
            while (registry.getDetachedSessionCount() == 0 && System.currentTimeMillis() < waitDeadline) {
                Thread.sleep(20);
            }
            assertEquals(1, registry.getDetachedSessionCount());
            assertEquals(SeatStatus.HOLDING, seatRepo.getSeat("A1").getStatus());
            assertEquals(originalClientId, seatRepo.getSeat("A1").getHeldByClientId());

            // Người khác không thể cướp ghế A1 trong thời gian Grace Period
            try (Socket sOther = new Socket("127.0.0.1", port)) {
                ObjectOutputStream oosO = new ObjectOutputStream(sOther.getOutputStream());
                oosO.flush();
                ObjectInputStream oisO = new ObjectInputStream(sOther.getInputStream());
                oisO.readObject(); // WELCOME
                oosO.writeObject(Message.request(MessageType.LOGIN, "O", new LoginRequest("b@cinema.vn", "secret123")));
                oosO.flush();
                assertTrue(((Message) oisO.readObject()).isSuccess());

                oosO.writeObject(
                        Message.request(MessageType.HOLD_SEATS, "O", new HoldSeatRequest("ST-01", List.of("A1"))));
                oosO.flush();
                Message stealRes = (Message) oisO.readObject();
                assertFalse(stealRes.isSuccess());
                assertEquals(ErrorCode.TICKET_SOLD_OUT, stealRes.getErrorCode());

                // sOther đóng kết nối có chủ đích nên không nằm lại ở trạng thái detached
                oosO.writeObject(Message.request(MessageType.DISCONNECT, "O", null));
                oosO.flush();
            }

            // Giả lập Server đẩy push BOOKING_COMPLETED đúng lúc client đang mất kết nối
            BookingResultResponse bufferedResult = new BookingResultResponse(
                    "BK-DETACHED", BookingStatus.PAID, List.of(), BigDecimal.valueOf(90000), "PAID");
            assertTrue(registry.sendToClient(originalClientId,
                    Message.push(MessageType.BOOKING_COMPLETED, bufferedResult)));

            // Kết nối 2: mở socket mới -> RESUME_SESSION bằng token cũ
            try (Socket s2 = new Socket("127.0.0.1", port)) {
                ObjectOutputStream oos2 = new ObjectOutputStream(s2.getOutputStream());
                oos2.flush();
                ObjectInputStream ois2 = new ObjectInputStream(s2.getInputStream());

                WelcomeEvent w2 = ((Message) ois2.readObject()).getPayloadAs(WelcomeEvent.class);
                assertNotEquals(originalClientId, w2.getClientId());

                oos2.writeObject(Message.request(MessageType.RESUME_SESSION, w2.getClientId(),
                        new ResumeSessionRequest(sessionToken, "ST-01")));
                oos2.flush();

                Message resumeMsg = (Message) ois2.readObject();
                assertTrue(resumeMsg.isSuccess());
                ResumeSessionResponse resumed = resumeMsg.getPayloadAs(ResumeSessionResponse.class);
                assertEquals(originalClientId, resumed.getClientId());
                assertEquals("a@cinema.vn", resumed.getUser().getEmail());
                assertEquals(0, registry.getDetachedSessionCount());

                // Nhận được gói BOOKING_COMPLETED đã được đệm trong thời gian rớt mạng
                Message flushedPush = (Message) ois2.readObject();
                assertEquals(MessageType.BOOKING_COMPLETED, flushedPush.getType());
                assertEquals("BK-DETACHED", flushedPush.getPayloadAs(BookingResultResponse.class).getBookingId());

                // Có thể tiếp tục giữ thêm ghế A2 với đúng originalClientId đã khôi phục
                oos2.writeObject(Message.request(MessageType.HOLD_SEATS, originalClientId,
                        new HoldSeatRequest("ST-01", List.of("A2"))));
                oos2.flush();
                Message holdA2 = (Message) ois2.readObject();
                assertTrue(holdA2.isSuccess());
                assertEquals(originalClientId, seatRepo.getSeat("A2").getHeldByClientId());
            }
        }
    }

    @Test
    void fix23_shouldReleaseSeatsAndExpireTokenWhenGracePeriodExpiresOrAfterExplicitLogout() throws Exception {
        InMemoryUserRepo userRepo = new InMemoryUserRepo();
        PasswordHasher hasher = new PasswordHasher();
        userRepo.createUser("Nguyen Exp", "exp@cinema.vn", "0901234567", hasher.hash("secret123"), "CUSTOMER");

        InMemorySeatRepo seatRepo = new InMemorySeatRepo();
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new InMemoryShowtimeRepo(), seatRepo, registry, 300);
        AuthService authService = new AuthService(userRepo, hasher);

        // Grace period ngắn 250ms để kiểm tra tự thu hồi
        try (SocketServer server = new SocketServer(
                "127.0.0.1", 0, ticketManager, registry, null, authService,
                true, 50, 10_000, 250L, TlsContextFactory.TlsServerConfig.disabled())) {
            server.start();
            int port = server.getActualPort();

            String expiredToken;
            Socket s1 = new Socket("127.0.0.1", port);
            ObjectOutputStream oos1 = new ObjectOutputStream(s1.getOutputStream());
            oos1.flush();
            ObjectInputStream ois1 = new ObjectInputStream(s1.getInputStream());
            ois1.readObject(); // WELCOME

            oos1.writeObject(Message.request(MessageType.LOGIN, "C1", new LoginRequest("exp@cinema.vn", "secret123")));
            oos1.flush();
            expiredToken = ((Message) ois1.readObject()).getPayloadAs(AuthResponse.class).getSessionToken();

            oos1.writeObject(
                    Message.request(MessageType.HOLD_SEATS, "C1", new HoldSeatRequest("ST-01", List.of("A1"))));
            oos1.flush();
            assertTrue(((Message) ois1.readObject()).isSuccess());
            s1.close();

            // Chờ quá grace period 250ms -> ghế A1 tự động được trả lại AVAILABLE
            boolean released = false;
            long deadline = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < deadline) {
                if (seatRepo.getSeat("A1").getStatus() == SeatStatus.AVAILABLE) {
                    released = true;
                    break;
                }
                Thread.sleep(25);
            }
            assertTrue(released, "Sau khi hết Grace Period, ghế phải tự nhả");

            // Thử RESUME_SESSION bằng token cũ -> SESSION_EXPIRED
            try (Socket s2 = new Socket("127.0.0.1", port)) {
                ObjectOutputStream oos2 = new ObjectOutputStream(s2.getOutputStream());
                oos2.flush();
                ObjectInputStream ois2 = new ObjectInputStream(s2.getInputStream());
                ois2.readObject(); // WELCOME

                oos2.writeObject(Message.request(MessageType.RESUME_SESSION, "C2",
                        new ResumeSessionRequest(expiredToken, "ST-01")));
                oos2.flush();
                Message resumeErr = (Message) ois2.readObject();
                assertFalse(resumeErr.isSuccess());
                assertEquals(ErrorCode.SESSION_EXPIRED, resumeErr.getErrorCode());

                // Kiểm tra thêm: đăng nhập rồi LOGOUT chủ động -> token bị hủy ngay lập tức
                oos2.writeObject(
                        Message.request(MessageType.LOGIN, "C2", new LoginRequest("exp@cinema.vn", "secret123")));
                oos2.flush();
                String loggedOutToken = ((Message) ois2.readObject()).getPayloadAs(AuthResponse.class)
                        .getSessionToken();

                oos2.writeObject(Message.request(MessageType.LOGOUT, "C2", null));
                oos2.flush();
                assertTrue(((Message) ois2.readObject()).isSuccess());

                oos2.writeObject(Message.request(MessageType.RESUME_SESSION, "C2",
                        new ResumeSessionRequest(loggedOutToken, null)));
                oos2.flush();
                Message afterLogout = (Message) ois2.readObject();
                assertFalse(afterLogout.isSuccess());
                assertEquals(ErrorCode.SESSION_EXPIRED, afterLogout.getErrorCode());
            }
        }
    }

    @Test
    void fix35_shouldRespondToUdpLanDiscoveryProbeWithServerPortAndTlsStatus() throws Exception {
        try (UdpDiscoveryServer discoveryServer = new UdpDiscoveryServer(
                "127.0.0.1", 0, 8888, true, "RapDemo-LAN")) {
            discoveryServer.start();
            assertTrue(discoveryServer.isRunning());
            int udpPort = discoveryServer.getActualPort();

            try (DatagramSocket clientUdp = new DatagramSocket()) {
                clientUdp.setSoTimeout(2000);
                InetAddress target = InetAddress.getByName("127.0.0.1");

                // Gửi gói rác trước -> server không được crash
                byte[] garbage = "HELLO_UNKNOWN".getBytes();
                clientUdp.send(new DatagramPacket(garbage, garbage.length, target, udpPort));

                // Gửi gói discovery hợp lệ
                byte[] probe = DiscoveryProtocol.buildDiscoverRequest("nonce99");
                clientUdp.send(new DatagramPacket(probe, probe.length, target, udpPort));

                byte[] buf = new byte[DiscoveryProtocol.MAX_PACKET_BYTES];
                DatagramPacket reply = new DatagramPacket(buf, buf.length);
                clientUdp.receive(reply);

                DiscoveryProtocol.DiscoveredServer server = DiscoveryProtocol.parseOfferResponse(
                        reply.getData(), reply.getLength(), "nonce99", reply.getAddress().getHostAddress(), 1);
                assertNotNull(server);
                assertEquals("127.0.0.1", server.host());
                assertEquals(8888, server.tcpPort());
                assertTrue(server.tlsEnabled());
                assertEquals("RapDemo-LAN", server.serverName());
            }
        }
    }

    // --- In-memory test repositories ---

    private static final class InMemoryUserRepo extends UserRepository {
        private final Map<String, UserRecord> byEmail = new ConcurrentHashMap<>();

        InMemoryUserRepo() {
            super(null);
        }

        @Override
        public Optional<UserRecord> findByEmail(String email) {
            return Optional.ofNullable(byEmail.get(User.normalizeEmail(email)));
        }

        @Override
        public User createUser(String fullName, String email, String phone, String passwordHash, String role) {
            String normalized = User.normalizeEmail(email);
            User user = new User("USR-" + (byEmail.size() + 1), fullName, normalized, phone, role);
            byEmail.put(normalized, new UserRecord(user, passwordHash));
            return user;
        }

        @Override
        public User activateGuestAccount(String userId, String fullName, String phone, String passwordHash) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class InMemoryShowtimeRepo extends ShowtimeRepository {
        InMemoryShowtimeRepo() {
            super(null);
        }

        @Override
        public boolean existsById(String showtimeId) {
            return "ST-01".equals(showtimeId);
        }

        @Override
        public List<Showtime> findByMovieId(String movieId) {
            return List.of(new Showtime("ST-01", movieId, "Dune 2", "ROOM-1", "Phòng 1",
                    LocalDateTime.now().plusHours(2), BigDecimal.valueOf(90000)));
        }
    }

    private static final class InMemorySeatRepo extends SeatRepository {
        private final Map<String, Seat> seats = new ConcurrentHashMap<>();

        InMemorySeatRepo() {
            super(null);
            seats.put("A1", new Seat("A1", "ST-01", "A", 0, 0, SeatType.STANDARD,
                    BigDecimal.valueOf(90000), SeatStatus.AVAILABLE, null, null));
            seats.put("A2", new Seat("A2", "ST-01", "A", 0, 1, SeatType.STANDARD,
                    BigDecimal.valueOf(90000), SeatStatus.AVAILABLE, null, null));
        }

        Seat getSeat(String id) {
            return seats.get(id);
        }

        @Override
        public List<Seat> findByShowtimeId(String showtimeId) {
            return seats.values().stream().map(Seat::new).toList();
        }

        @Override
        public int countActiveHoldsByClient(String showtimeId, String clientId) {
            return (int) seats.values().stream()
                    .filter(s -> s.getStatus() == SeatStatus.HOLDING && clientId.equals(s.getHeldByClientId()))
                    .count();
        }

        @Override
        public List<Seat> holdSeatsAtomically(String showtimeId, List<String> seatIds, String clientId, Instant expiresAt)
                throws com.cinema.shared.exception.TicketSoldOutException {
            for (String id : seatIds) {
                Seat s = seats.get(id);
                if (s == null || s.getStatus() != SeatStatus.AVAILABLE) {
                    throw new com.cinema.shared.exception.TicketSoldOutException("Ghế đã có người giữ: " + id, List.of(id));
                }
            }
            return seatIds.stream().map(id -> {
                Seat s = seats.get(id);
                s.setStatus(SeatStatus.HOLDING);
                s.setHeldByClientId(clientId);
                s.setHoldExpiresAt(expiresAt);
                return new Seat(s);
            }).toList();
        }

        @Override
        public List<Seat> releaseSeatsHeldByClientForShowtime(String clientId, String showtimeId) {
            return seats.values().stream()
                    .filter(s -> s.getStatus() == SeatStatus.HOLDING && clientId.equals(s.getHeldByClientId()))
                    .map(s -> {
                        s.setStatus(SeatStatus.AVAILABLE);
                        s.setHeldByClientId(null);
                        s.setHoldExpiresAt(null);
                        return new Seat(s);
                    }).toList();
        }

        @Override
        public Map<String, List<Seat>> releaseSeatsHeldByClient(String clientId) {
            List<Seat> released = releaseSeatsHeldByClientForShowtime(clientId, "ST-01");
            return released.isEmpty() ? Map.of() : Map.of("ST-01", released);
        }
    }
}
