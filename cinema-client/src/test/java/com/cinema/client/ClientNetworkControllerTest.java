package com.cinema.client;

import com.cinema.client.controller.BookingController;
import com.cinema.client.controller.ClientEventListener;
import com.cinema.client.network.ReconnectConfig;
import com.cinema.client.network.ServerConnection;
import com.cinema.client.network.UdpServerDiscovery;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.exception.AuthException;
import com.cinema.shared.exception.NetworkTimeoutException;
import com.cinema.shared.exception.TicketSoldOutException;
import com.cinema.shared.model.Movie;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.TlsContextFactory;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.LoginRequest;
import com.cinema.shared.protocol.dto.ResumeSessionRequest;
import com.cinema.shared.protocol.dto.ResumeSessionResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.protocol.dto.WelcomeEvent;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientNetworkControllerTest {

    @Test
    void shouldConnectReceiveWelcomeHandleRequestsPushAndTranslateExceptions() throws Exception {
        try (ServerSocket mockServer = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                try (Socket client = mockServer.accept()) {
                    ObjectOutputStream oos = new ObjectOutputStream(client.getOutputStream());
                    oos.flush();
                    ObjectInputStream ois = new ObjectInputStream(client.getInputStream());

                    // 1. Gửi WELCOME ngay khi kết nối
                    oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent("CLI-CLIENT01", 300)));
                    oos.flush();

                    while (true) {
                        Message req = (Message) ois.readObject();
                        if (req.getType() == MessageType.DISCONNECT) {
                            break;
                        }
                        switch (req.getType()) {
                            case LOGIN -> {
                                LoginRequest login = req.getPayloadAs(LoginRequest.class);
                                if ("ok@example.com".equals(login.getEmail())) {
                                    User u = new User("USR-1", "Nguyen A", "ok@example.com", "0901234567");
                                    oos.reset();
                                    oos.writeObject(Message.ok(req.getRequestId(), MessageType.LOGIN,
                                            new AuthResponse(u, "CLI-CLIENT01")));
                                } else {
                                    oos.reset();
                                    oos.writeObject(Message.error(req.getRequestId(), MessageType.LOGIN,
                                            ErrorCode.AUTH_FAILED, "Sai mật khẩu"));
                                }
                                oos.flush();
                            }
                            case GET_MOVIES -> {
                                oos.reset();
                                oos.writeObject(Message.ok(req.getRequestId(), MessageType.GET_MOVIES,
                                        List.of(new Movie("MOV-01", "Dune 2", "Sci-Fi", 166, "T13", null, "Desc"))));
                                oos.flush();
                            }
                            case HOLD_SEATS -> {
                                HoldSeatRequest holdReq = req.getPayloadAs(HoldSeatRequest.class);
                                if (holdReq.getSeatIds().contains("B5")) {
                                    oos.reset();
                                    oos.writeObject(Message.error(req.getRequestId(), MessageType.HOLD_SEATS,
                                            ErrorCode.TICKET_SOLD_OUT, "Ghế B5 đã bán", List.of("B5")));
                                    oos.flush();
                                } else {
                                    Seat held = new Seat("A1", "ST-01", "A", 0, 0, SeatType.STANDARD,
                                            BigDecimal.valueOf(90000), SeatStatus.HOLDING,
                                            "CLI-CLIENT01", Instant.now().plusSeconds(300));
                                    oos.reset();
                                    oos.writeObject(Message.ok(req.getRequestId(), MessageType.HOLD_SEATS,
                                            new HoldSeatResponse("ST-01", List.of(held),
                                                    held.getHoldExpiresAt(), BigDecimal.valueOf(90000))));
                                    oos.flush();

                                    // Đẩy thêm một gói SEAT_UPDATED push
                                    Seat pushedSeat = new Seat("A2", "ST-01", "A", 0, 1, SeatType.STANDARD,
                                            BigDecimal.valueOf(90000), SeatStatus.BOOKED, null, null);
                                    oos.reset();
                                    oos.writeObject(Message.push(MessageType.SEAT_UPDATED,
                                            new SeatUpdateEvent("ST-01", List.of(pushedSeat))));
                                    oos.flush();
                                }
                            }
                            default -> {
                                // Không phản hồi PING để test timeout trên một case riêng nếu cần
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }, "mock-cinema-server");
            serverThread.setDaemon(true);
            serverThread.start();

            BlockingQueue<SeatUpdateEvent> pushQueue = new LinkedBlockingQueue<>();
            try (BookingController controller = new BookingController()) {
                controller.addListener(new ClientEventListener() {
                    @Override
                    public void onSeatsUpdated(SeatUpdateEvent event) {
                        pushQueue.offer(event);
                    }
                });

                controller.connect("127.0.0.1", mockServer.getLocalPort());
                assertTrue(controller.isConnected());
                assertEquals("CLI-CLIENT01", controller.getClientId());

                // Sai mật khẩu -> AuthException
                assertThrows(AuthException.class, () -> controller.login("bad@example.com", "123456"));

                // Đúng mật khẩu -> User
                User user = controller.login("ok@example.com", "123456");
                assertEquals("Nguyen A", user.getFullName());

                // Lấy danh sách phim
                List<Movie> movies = controller.getMovies();
                assertEquals(1, movies.size());

                // Giữ ghế đã bán -> TicketSoldOutException
                TicketSoldOutException soldOut = assertThrows(TicketSoldOutException.class,
                        () -> controller.holdSeats("ST-01", List.of("B5")));
                assertEquals(List.of("B5"), soldOut.getAffectedSeatIds());

                // Giữ ghế hợp lệ -> nhận diện isMyHeldSeat & nhận Push SEAT_UPDATED
                HoldSeatResponse holdRes = controller.holdSeats("ST-01", List.of("A1"));
                assertTrue(controller.isMyHeldSeat(holdRes.getHeldSeats().get(0)));

                SeatUpdateEvent push = pushQueue.poll(3, TimeUnit.SECONDS);
                assertNotNull(push);
                assertEquals("A2", push.getUpdatedSeats().get(0).getSeatId());
                assertFalse(controller.isMyHeldSeat(push.getUpdatedSeats().get(0)));
            }
        }
    }

    @Test
    void shouldThrowNetworkTimeoutWhenServerDoesNotReplyInTime() throws Exception {
        try (ServerSocket silentServer = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                try (Socket client = silentServer.accept()) {
                    ObjectOutputStream oos = new ObjectOutputStream(client.getOutputStream());
                    oos.flush();
                    ObjectInputStream ois = new ObjectInputStream(client.getInputStream());
                    oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent("CLI-TIMEOUT", 300)));
                    oos.flush();
                    // Đọc request rồi im lặng không trả lời
                    ois.readObject();
                    Thread.sleep(2000);
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            try (ServerConnection conn = new ServerConnection()) {
                conn.connect("127.0.0.1", silentServer.getLocalPort());
                assertThrows(NetworkTimeoutException.class,
                        () -> conn.sendRequest(MessageType.PING, null, 200));
            }
        }
    }

    @Test
    void shouldDetectDeadServerViaConsecutiveHeartbeatPingFailures() throws Exception {
        try (ServerSocket halfOpenServer = new ServerSocket(0)) {
            CountDownLatch keepAliveSocket = new CountDownLatch(1);
            Thread serverThread = new Thread(() -> {
                try (Socket client = halfOpenServer.accept()) {
                    ObjectOutputStream oos = new ObjectOutputStream(client.getOutputStream());
                    oos.flush();
                    ObjectInputStream ois = new ObjectInputStream(client.getInputStream());
                    oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent("CLI-HB", 300)));
                    oos.flush();
                    // Đọc request nhưng không bao giờ trả lời PING (mô phỏng server bị treo / đứt mạng nửa mở)
                    keepAliveSocket.await(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            CountDownLatch disconnectedLatch = new CountDownLatch(1);
            AtomicReference<String> reasonRef = new AtomicReference<>();
            AtomicInteger disconnectCount = new AtomicInteger();

            // Heartbeat mỗi 100ms, timeout 100ms, ngắt kết nối sau 2 lần PING lỗi liên tiếp
            try (ServerConnection conn = new ServerConnection(100, 100, 2)) {
                conn.setPushHandler(new ServerConnection.PushHandler() {
                    @Override
                    public void onDisconnected(String reason) {
                        disconnectCount.incrementAndGet();
                        reasonRef.set(reason);
                        disconnectedLatch.countDown();
                    }
                });

                conn.connect("127.0.0.1", halfOpenServer.getLocalPort());
                assertTrue(conn.isConnected());

                assertTrue(disconnectedLatch.await(3, TimeUnit.SECONDS),
                        "Client phải phát hiện mất kết nối sau khi PING lỗi liên tiếp");
                assertFalse(conn.isConnected());
                assertEquals(1, disconnectCount.get());
                assertNotNull(reasonRef.get());
            } finally {
                keepAliveSocket.countDown();
            }
        }
    }

    @Test
    void shouldConnectOverTlsAutoReconnectWithExponentialBackoffAndResumeSession() throws Exception {
        TlsContextFactory.TlsServerConfig serverTls = new TlsContextFactory.TlsServerConfig(
                true, "certs/cinema-server.p12", "cinema-dev-tls-2026", "PKCS12");
        TlsContextFactory.TlsClientConfig clientTls = new TlsContextFactory.TlsClientConfig(
                true, "classpath:tls/cinema-truststore.p12", "cinema-dev-tls-2026", "PKCS12", true);

        SSLContext serverCtx = TlsContextFactory.createServerSslContext(serverTls);
        User user = new User("USR-TLS-1", "Nguyen TLS", "tls@example.com", "0901234567");
        CountDownLatch dropFirstConnectionLatch = new CountDownLatch(1);
        AtomicInteger acceptedCount = new AtomicInteger();

        try (SSLServerSocket tlsServer = (SSLServerSocket) serverCtx.getServerSocketFactory().createServerSocket(0)) {
            TlsContextFactory.configureServerSocket(tlsServer);
            Thread serverThread = new Thread(() -> {
                while (!tlsServer.isClosed()) {
                    try {
                        Socket client = tlsServer.accept();
                        int connIndex = acceptedCount.incrementAndGet();
                        Thread connThread = new Thread(() -> {
                            try (Socket s = client) {
                                ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
                                oos.flush();
                                ObjectInputStream ois = new ObjectInputStream(s.getInputStream());

                                String welcomeId = connIndex == 1 ? "CLI-ORIG" : "CLI-TEMP-" + connIndex;
                                oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent(welcomeId, 300)));
                                oos.flush();

                                while (!s.isClosed()) {
                                    Message req = (Message) ois.readObject();
                                    if (req.getType() == MessageType.DISCONNECT) {
                                        break;
                                    }
                                    switch (req.getType()) {
                                        case LOGIN -> {
                                            oos.reset();
                                            oos.writeObject(Message.ok(req.getRequestId(), MessageType.LOGIN,
                                                    new AuthResponse(user, "CLI-ORIG", "TOK-XYZ")));
                                            oos.flush();
                                            // Sau khi client nhận AuthResponse, ngắt đột ngột socket #1
                                            if (connIndex == 1) {
                                                dropFirstConnectionLatch.await(3, TimeUnit.SECONDS);
                                                s.close();
                                                return;
                                            }
                                        }
                                        case RESUME_SESSION -> {
                                            ResumeSessionRequest resumeReq = req.getPayloadAs(ResumeSessionRequest.class);
                                            assertEquals("TOK-XYZ", resumeReq.getSessionToken());
                                            oos.reset();
                                            oos.writeObject(Message.ok(req.getRequestId(), MessageType.RESUME_SESSION,
                                                    new ResumeSessionResponse("CLI-ORIG", "TOK-XYZ", user, null)));
                                            oos.flush();
                                        }
                                        case GET_MOVIES -> {
                                            oos.reset();
                                            oos.writeObject(Message.ok(req.getRequestId(), MessageType.GET_MOVIES,
                                                    List.of(new Movie("MOV-TLS", "Interstellar", "Sci-Fi", 169, "T13", null, "Space"))));
                                            oos.flush();
                                        }
                                        case PING -> {
                                            oos.reset();
                                            oos.writeObject(Message.ok(req.getRequestId(), MessageType.PONG, "PONG"));
                                            oos.flush();
                                        }
                                        default -> {
                                        }
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        });
                        connThread.setDaemon(true);
                        connThread.start();
                    } catch (Exception ignored) {
                        break;
                    }
                }
            }, "mock-tls-reconnect-server");
            serverThread.setDaemon(true);
            serverThread.start();

            CountDownLatch disconnectedLatch = new CountDownLatch(1);
            CountDownLatch reconnectingLatch = new CountDownLatch(1);
            CountDownLatch reconnectedLatch = new CountDownLatch(1);
            AtomicReference<String> resumedClientId = new AtomicReference<>();

            ServerConnection conn = new ServerConnection(
                    10_000, 2_000, 2, clientTls, ReconnectConfig.of(50L, 400L, 4));
            try (BookingController controller = new BookingController(conn)) {
                controller.addListener(new ClientEventListener() {
                    @Override
                    public void onDisconnected(String reason) {
                        disconnectedLatch.countDown();
                    }

                    @Override
                    public void onReconnecting(int attempt, int maxAttempts, long delayMillis) {
                        reconnectingLatch.countDown();
                    }

                    @Override
                    public void onReconnected(String clientId, User restoredUser) {
                        resumedClientId.set(clientId);
                        reconnectedLatch.countDown();
                    }
                });

                controller.connect("127.0.0.1", tlsServer.getLocalPort());
                assertTrue(controller.isTlsEnabled());
                assertEquals("CLI-ORIG", controller.getClientId());

                User loggedIn = controller.login("tls@example.com", "secret");
                assertEquals("Nguyen TLS", loggedIn.getFullName());
                assertEquals("TOK-XYZ", controller.getSessionToken());

                // Đánh sập kết nối đầu tiên -> Client phải tự động reconnect qua TLS và RESUME_SESSION
                dropFirstConnectionLatch.countDown();

                assertTrue(disconnectedLatch.await(3, TimeUnit.SECONDS));
                assertTrue(reconnectingLatch.await(3, TimeUnit.SECONDS));
                assertTrue(reconnectedLatch.await(5, TimeUnit.SECONDS), "Client phải tự động kết nối lại thành công");
                assertEquals("CLI-ORIG", resumedClientId.get());
                assertEquals("CLI-ORIG", controller.getClientId());
                assertNotNull(controller.getCurrentUser());

                List<Movie> movies = controller.getMovies();
                assertEquals(1, movies.size());
                assertEquals("MOV-TLS", movies.get(0).getId());
            }
        }
    }

    @Test
    void shouldNotifySessionExpiredWhenServerRejectsResumeToken() throws Exception {
        User user = new User("USR-EX", "Nguyen Exp", "exp@example.com", "0901234567");
        CountDownLatch dropFirstConn = new CountDownLatch(1);
        AtomicInteger connIdx = new AtomicInteger();

        try (ServerSocket server = new ServerSocket(0)) {
            Thread serverThread = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket client = server.accept();
                        int idx = connIdx.incrementAndGet();
                        Thread t = new Thread(() -> {
                            try (Socket s = client) {
                                ObjectOutputStream oos = new ObjectOutputStream(s.getOutputStream());
                                oos.flush();
                                ObjectInputStream ois = new ObjectInputStream(s.getInputStream());
                                oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent("CLI-" + idx, 300)));
                                oos.flush();

                                while (!s.isClosed()) {
                                    Message req = (Message) ois.readObject();
                                    if (req.getType() == MessageType.DISCONNECT) {
                                        break;
                                    }
                                    if (req.getType() == MessageType.LOGIN) {
                                        oos.reset();
                                        oos.writeObject(Message.ok(req.getRequestId(), MessageType.LOGIN,
                                                new AuthResponse(user, "CLI-1", "EXPIRED-TOK")));
                                        oos.flush();
                                        dropFirstConn.await(3, TimeUnit.SECONDS);
                                        s.close();
                                        return;
                                    }
                                    if (req.getType() == MessageType.RESUME_SESSION) {
                                        oos.reset();
                                        oos.writeObject(Message.error(req.getRequestId(), MessageType.RESUME_SESSION,
                                                ErrorCode.SESSION_EXPIRED, "Phiên đã hết hạn"));
                                        oos.flush();
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        });
                        t.setDaemon(true);
                        t.start();
                    } catch (Exception ignored) {
                        break;
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            CountDownLatch expiredLatch = new CountDownLatch(1);
            ServerConnection conn = new ServerConnection(
                    10_000, 2_000, 2,
                    TlsContextFactory.TlsClientConfig.disabled(),
                    ReconnectConfig.of(40L, 200L, 3));
            try (BookingController controller = new BookingController(conn)) {
                controller.addListener(new ClientEventListener() {
                    @Override
                    public void onSessionExpired(String reason) {
                        expiredLatch.countDown();
                    }
                });

                controller.connect("127.0.0.1", server.getLocalPort());
                controller.login("exp@example.com", "secret");
                dropFirstConn.countDown();

                assertTrue(expiredLatch.await(4, TimeUnit.SECONDS),
                        "Phải thông báo onSessionExpired khi Server từ chối token");
                assertTrue(controller.isConnected());
                assertNull(controller.getCurrentUser());
                assertNull(controller.getSessionToken());
            }
        }
    }

    @Test
    void shouldDiscoverServerOverUdpAndConnectOverTls() throws Exception {
        TlsContextFactory.TlsServerConfig serverTls = new TlsContextFactory.TlsServerConfig(
                true, "certs/cinema-server.p12", "cinema-dev-tls-2026", "PKCS12");
        TlsContextFactory.TlsClientConfig clientTls = new TlsContextFactory.TlsClientConfig(
                true, "classpath:tls/cinema-truststore.p12", "cinema-dev-tls-2026", "PKCS12", true);
        SSLContext serverCtx = TlsContextFactory.createServerSslContext(serverTls);

        try (SSLServerSocket tlsTcpServer = (SSLServerSocket) serverCtx.getServerSocketFactory().createServerSocket(0);
             DatagramSocket udpResponder = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            TlsContextFactory.configureServerSocket(tlsTcpServer);
            int tcpPort = tlsTcpServer.getLocalPort();
            int udpPort = udpResponder.getLocalPort();

            Thread tcpThread = new Thread(() -> {
                try (Socket client = tlsTcpServer.accept()) {
                    ObjectOutputStream oos = new ObjectOutputStream(client.getOutputStream());
                    oos.flush();
                    ObjectInputStream ois = new ObjectInputStream(client.getInputStream());
                    oos.writeObject(Message.push(MessageType.WELCOME, new WelcomeEvent("CLI-UDP-TLS", 300)));
                    oos.flush();
                    Message req = (Message) ois.readObject();
                    if (req.getType() == MessageType.PING) {
                        oos.reset();
                        oos.writeObject(Message.ok(req.getRequestId(), MessageType.PONG, "PONG"));
                        oos.flush();
                    }
                } catch (Exception ignored) {
                }
            });
            tcpThread.setDaemon(true);
            tcpThread.start();

            Thread udpThread = new Thread(() -> {
                byte[] buf = new byte[DiscoveryProtocol.MAX_PACKET_BYTES];
                while (!udpResponder.isClosed()) {
                    try {
                        DatagramPacket reqPacket = new DatagramPacket(buf, buf.length);
                        udpResponder.receive(reqPacket);
                        DiscoveryProtocol.DiscoverRequest parsed =
                                DiscoveryProtocol.parseDiscoverRequest(reqPacket.getData(), reqPacket.getLength());
                        if (parsed == null) {
                            continue;
                        }
                        // Gửi trước một gói sai nonce để đảm bảo Client lọc đúng gói hợp lệ
                        byte[] wrongNonce = DiscoveryProtocol.buildOfferResponse(
                                "WRONG", 9999, false, "Fake");
                        udpResponder.send(new DatagramPacket(
                                wrongNonce, wrongNonce.length, reqPacket.getSocketAddress()));

                        byte[] validOffer = DiscoveryProtocol.buildOfferResponse(
                                parsed.nonce(), tcpPort, true, "Cinema LAN Server");
                        udpResponder.send(new DatagramPacket(
                                validOffer, validOffer.length, reqPacket.getSocketAddress()));
                    } catch (Exception ignored) {
                        break;
                    }
                }
            });
            udpThread.setDaemon(true);
            udpThread.start();

            UdpServerDiscovery discovery = new UdpServerDiscovery();
            var foundOpt = discovery.discoverFirst(udpPort, 1500L, true);
            assertTrue(foundOpt.isPresent(), "Phải tìm thấy Server qua UDP Discovery");

            DiscoveryProtocol.DiscoveredServer server = foundOpt.get();
            assertEquals("127.0.0.1", server.host());
            assertEquals(tcpPort, server.tcpPort());
            assertTrue(server.tlsEnabled());
            assertEquals("Cinema LAN Server", server.serverName());

            // Dùng kết quả vừa dò được qua UDP để kết nối trực tiếp bằng TLS
            try (BookingController controller = new BookingController(
                    new ServerConnection(clientTls, ReconnectConfig.disabled()))) {
                controller.connect(server.host(), server.tcpPort());
                assertTrue(controller.isConnected());
                assertTrue(controller.ping());
                assertEquals("CLI-UDP-TLS", controller.getClientId());
            }
        }
    }
}
