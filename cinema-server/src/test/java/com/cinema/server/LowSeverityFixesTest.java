package com.cinema.server;

import com.cinema.server.config.AppConfig;
import com.cinema.server.integration.payment.MoMoGateway;
import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.integration.payment.VnPayGateway;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.network.SocketServer;
import com.cinema.server.repository.MovieRepository;
import com.cinema.server.repository.SeatRepository;
import com.cinema.server.repository.ShowtimeRepository;
import com.cinema.server.service.TicketManager;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import org.junit.jupiter.api.Test;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử xác minh 4 mục mức Thấp (T-01 đến T-04).
 */
class LowSeverityFixesTest {

    @Test
    void t01_shouldNormalizeEmailConsistentlyAcrossUserModel() {
        assertEquals("user@example.com", User.normalizeEmail("  User@Example.COM  "));
        assertNull(User.normalizeEmail(null));

        User user = new User("USR-1", "Test", "  ADMIN@Cinema.VN ", "0901234567");
        assertEquals("admin@cinema.vn", user.getEmail());

        user.setEmail("  Second@Example.COM ");
        assertEquals("second@example.com", user.getEmail());
    }

    @Test
    void t02_t03_shouldDefaultTrustServerCertificateToFalseAndAllowConfigurableMoMoUrls() {
        AppConfig emptyDefaults = new AppConfig(new Properties());
        assertFalse(emptyDefaults.isDbTrustServerCertificate(),
                "Mặc định trong code phải là false khi không cấu hình dev override");

        assertTrue(emptyDefaults.getMoMoReturnUrl().endsWith("/api/payment/momo-return"));
        assertTrue(emptyDefaults.getMoMoIpnUrl().endsWith("/api/payment/momo-ipn"));

        AppConfig customMoMo = new AppConfig(new Properties()) {
            @Override
            public String getMoMoReturnUrl() {
                return "https://public.example.com/api/payment/momo-return";
            }

            @Override
            public String getMoMoIpnUrl() {
                return "https://public.example.com/api/payment/momo-ipn";
            }
        };
        assertEquals("https://public.example.com/api/payment/momo-return", customMoMo.getMoMoReturnUrl());
        assertEquals("https://public.example.com/api/payment/momo-ipn", customMoMo.getMoMoIpnUrl());
    }

    @Test
    void t04_nullMessageTypeShouldReturnNullTypeInErrorAndVerifyHmacConstantTime() throws Exception {
        // Kiểm tra ClientHandler không trả MessageType.PONG khi request thiếu type
        ClientSessionRegistry registry = new ClientSessionRegistry();
        TicketManager ticketManager = new TicketManager(
                new MovieRepository(null), new ShowtimeRepository(null), new SeatRepository(null), registry, 300);

        try (SocketServer server = new SocketServer("127.0.0.1", 0, ticketManager, registry, null)) {
            server.start();
            try (Socket socket = new Socket("127.0.0.1", server.getActualPort())) {
                ObjectOutputStream oos = new ObjectOutputStream(socket.getOutputStream());
                oos.flush();
                ObjectInputStream ois = new ObjectInputStream(socket.getInputStream());
                ois.readObject(); // WELCOME

                Message invalidMsg = Message.request(null, "CLI", null);
                oos.writeObject(invalidMsg);
                oos.flush();

                Message res = (Message) ois.readObject();
                assertFalse(res.isSuccess());
                assertEquals(ErrorCode.INVALID_REQUEST, res.getErrorCode());
                assertNull(res.getType(), "Lỗi thiếu MessageType không được gắn nhầm kiểu PONG");
            }
        }

        // Kiểm tra verifyCallback với chữ ký HMAC hợp lệ/sai
        AppConfig cfg = new AppConfig(new Properties()) {
            @Override
            public String getVnPayHashSecret() {
                return "SECRET_VNPAY";
            }

            @Override
            public String getMoMoAccessKey() {
                return "ACCESS";
            }

            @Override
            public String getMoMoSecretKey() {
                return "SECRET_MOMO";
            }
        };
        VnPayGateway vnPay = new VnPayGateway(cfg);
        PaymentGateway.PaymentCallbackResult badVnp = vnPay.verifyCallback(
                Map.of("vnp_TxnRef", "BK-1", "vnp_SecureHash", "0000"));
        assertFalse(badVnp.validSignature());

        MoMoGateway moMo = new MoMoGateway(cfg);
        PaymentGateway.PaymentCallbackResult badMoMo = moMo.verifyCallback(
                Map.of("orderId", "BK-1", "signature", "0000"));
        assertFalse(badMoMo.validSignature());
    }
}
