package com.cinema.client;

import com.cinema.client.controller.BookingController;
import com.cinema.client.gui.UiUtils;
import com.cinema.client.network.ServerConnection;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.model.Seat;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientGuiSupportTest {

    @Test
    void shouldNotTreatExpiredHoldAsMyHeldSeat() {
        ServerConnection stubConn = new ServerConnection() {
            @Override
            public String getClientId() {
                return "CLI-TEST01";
            }
        };
        try (BookingController controller = new BookingController(stubConn)) {
            Seat active = new Seat("A1", "ST-01", "A", 0, 0, SeatType.STANDARD,
                    BigDecimal.valueOf(90000), SeatStatus.HOLDING, "CLI-TEST01", Instant.now().plusSeconds(120));
            Seat expired = new Seat("A2", "ST-01", "A", 0, 1, SeatType.STANDARD,
                    BigDecimal.valueOf(90000), SeatStatus.HOLDING, "CLI-TEST01", Instant.now().minusSeconds(1));

            assertTrue(controller.isMyHeldSeat(active));
            assertFalse(controller.isMyHeldSeat(expired));
        }
    }

    /** Sửa lỗi #6: đồng hồ Client chậm 10 phút so với Server -> vẫn xét hạn giữ ghế theo giờ Server. */
    @Test
    void shouldUseServerClockWhenClientClockIsBehind() throws Exception {
        ServerConnection stubConn = new ServerConnection() {
            @Override
            public String getClientId() {
                return "CLI-TEST01";
            }

            @Override
            public Message sendRequest(MessageType type, Object payload) {
                Message res = Message.ok(null, type, Boolean.TRUE);
                res.setTimestamp(Instant.now().plusSeconds(600)); // Server nhanh hơn 10 phút
                return res;
            }
        };
        try (BookingController controller = new BookingController(stubConn)) {
            controller.ping();
            long offsetSeconds = controller.getClockOffsetMillis() / 1000;
            assertTrue(offsetSeconds >= 595 && offsetSeconds <= 605, "offset=" + offsetSeconds);

            // Theo giờ Client ghế còn 2 phút, nhưng theo giờ Server ghế đã hết hạn 8 phút trước
            Seat seat = new Seat("A1", "ST-01", "A", 0, 0, SeatType.STANDARD,
                    BigDecimal.valueOf(90000), SeatStatus.HOLDING, "CLI-TEST01", Instant.now().plusSeconds(120));
            assertFalse(controller.isMyHeldSeat(seat));
        }
    }

    /** Sửa lỗi #3: giữ ghế 2 lần -> đồng hồ đếm theo hạn SỚM NHẤT, không phải lần giữ mới nhất. */
    @Test
    void shouldCountDownToEarliestHoldExpiry() throws Exception {
        Instant firstExpiry = Instant.now().plusSeconds(100);
        Instant secondExpiry = Instant.now().plusSeconds(300);
        Deque<Instant> expiries = new ArrayDeque<>(List.of(firstExpiry, secondExpiry));
        ServerConnection stubConn = new ServerConnection() {
            @Override
            public String getClientId() {
                return "CLI-TEST01";
            }

            @Override
            public Message sendRequest(MessageType type, Object payload) {
                HoldSeatResponse r = new HoldSeatResponse("ST-01", List.of(), expiries.poll(), BigDecimal.ZERO);
                return Message.ok(null, type, r);
            }
        };
        try (BookingController controller = new BookingController(stubConn)) {
            controller.holdSeats("ST-01", List.of("A1"));
            controller.holdSeats("ST-01", List.of("A2"));
            assertEquals(firstExpiry, controller.getHoldExpiresAt());
        }
    }

    @Test
    void shouldFormatMoneyAndRenderQr() {
        assertEquals("90.000 đ", UiUtils.money(BigDecimal.valueOf(90000)));
        assertEquals("0 đ", UiUtils.money(null));
        assertNotNull(UiUtils.qrIcon("TICKET-123", 120));
        assertNull(UiUtils.qrIcon("  ", 120));
    }
}
