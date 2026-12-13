package com.cinema.shared;

import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.SeatStatus;
import com.cinema.shared.enums.SeatType;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.SerializationFilter;
import com.cinema.shared.protocol.TlsContextFactory;
import com.cinema.shared.protocol.dto.AuthResponse;
import com.cinema.shared.protocol.dto.HoldSeatRequest;
import com.cinema.shared.protocol.dto.HoldSeatResponse;
import com.cinema.shared.protocol.dto.ResumeSessionRequest;
import com.cinema.shared.protocol.dto.ResumeSessionResponse;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.PriorityQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageSerializationTest {

    @Test
    void shouldSerializeAndDeserializeHoldSeatMessage() throws Exception {
        HoldSeatRequest requestDto = new HoldSeatRequest("ST-01", List.of("B4", "B5"));
        Message request = Message.request(MessageType.HOLD_SEATS, "CLIENT-1", requestDto);

        Message restoredRequest = roundTrip(request);
        assertEquals(MessageType.HOLD_SEATS, restoredRequest.getType());
        assertEquals("CLIENT-1", restoredRequest.getSenderId());
        assertTrue(restoredRequest.isSuccess());

        HoldSeatRequest restoredDto = restoredRequest.getPayloadAs(HoldSeatRequest.class);
        assertNotNull(restoredDto);
        assertEquals("ST-01", restoredDto.getShowtimeId());
        assertEquals(List.of("B4", "B5"), restoredDto.getSeatIds());
    }

    @Test
    void shouldSerializeAndDeserializeHoldSeatResponseAndError() throws Exception {
        Seat seat = new Seat("B4", "ST-01", "B", 1, 3, SeatType.VIP,
                BigDecimal.valueOf(100000), SeatStatus.HOLDING, "CLIENT-1", Instant.now().plusSeconds(300));
        HoldSeatResponse responseDto = new HoldSeatResponse(
                "ST-01", List.of(seat), seat.getHoldExpiresAt(), BigDecimal.valueOf(100000));
        Message okMsg = Message.ok("REQ-1", MessageType.HOLD_SEATS, responseDto);

        Message restoredOk = roundTrip(okMsg);
        HoldSeatResponse restoredRes = restoredOk.getPayloadAs(HoldSeatResponse.class);
        assertEquals(1, restoredRes.getHeldSeats().size());
        assertEquals(SeatStatus.HOLDING, restoredRes.getHeldSeats().get(0).getStatus());

        Message errMsg = Message.error("REQ-2", MessageType.HOLD_SEATS,
                ErrorCode.TICKET_SOLD_OUT, "Ghế B4 đã có người đặt", List.of("B4"));
        Message restoredErr = roundTrip(errMsg);
        assertFalse(restoredErr.isSuccess());
        assertEquals(ErrorCode.TICKET_SOLD_OUT, restoredErr.getErrorCode());
        assertEquals(List.of("B4"), restoredErr.getErrorSeatIds());
    }

    @Test
    void shouldRejectUntrustedClassesWhenUsingProtocolFilter() throws Exception {
        PriorityQueue<String> untrusted = new PriorityQueue<>();
        untrusted.add("payload");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(untrusted);
        }

        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());
            assertThrows(InvalidClassException.class, ois::readObject);
        }
    }

    @Test
    void shouldSerializeAndDeserializeSessionResumeMessagesAndLoadTlsContext() throws Exception {
        User user = new User("USR-9", "Tran B", "b@cinema.vn", "0909998888");
        AuthResponse auth = new AuthResponse(user, "CLI-ORIG", "TOKEN-ABC-123");
        Message authRestored = roundTrip(Message.ok("REQ-AUTH", MessageType.LOGIN, auth));
        AuthResponse authDto = authRestored.getPayloadAs(AuthResponse.class);
        assertEquals("CLI-ORIG", authDto.getSessionClientId());
        assertEquals("TOKEN-ABC-123", authDto.getSessionToken());

        Message resumeReq = Message.request(MessageType.RESUME_SESSION, "CLI-TEMP",
                new ResumeSessionRequest("TOKEN-ABC-123", "ST-02"));
        ResumeSessionRequest reqDto = roundTrip(resumeReq).getPayloadAs(ResumeSessionRequest.class);
        assertEquals("TOKEN-ABC-123", reqDto.getSessionToken());
        assertEquals("ST-02", reqDto.getLastShowtimeId());

        Message resumeRes = Message.ok(resumeReq.getRequestId(), MessageType.RESUME_SESSION,
                new ResumeSessionResponse("CLI-ORIG", "TOKEN-ABC-123", user, "ST-02"));
        ResumeSessionResponse resDto = roundTrip(resumeRes).getPayloadAs(ResumeSessionResponse.class);
        assertEquals("CLI-ORIG", resDto.getClientId());
        assertEquals("b@cinema.vn", resDto.getUser().getEmail());

        SSLContext serverCtx = TlsContextFactory.createServerSslContext(
                new TlsContextFactory.TlsServerConfig(true, "certs/cinema-server.p12", "cinema-dev-tls-2026", "PKCS12"));
        SSLContext clientCtx = TlsContextFactory.createClientSslContext(
                new TlsContextFactory.TlsClientConfig(true, "certs/cinema-truststore.p12", "cinema-dev-tls-2026", "PKCS12", true));
        assertNotNull(serverCtx);
        assertNotNull(clientCtx);
    }

    @Test
    void shouldEncodeAndValidateUdpDiscoveryPacketsSafely() {
        byte[] reqBytes = DiscoveryProtocol.buildDiscoverRequest("abc12345");
        DiscoveryProtocol.DiscoverRequest req = DiscoveryProtocol.parseDiscoverRequest(reqBytes, reqBytes.length);
        assertNotNull(req);
        assertEquals("abc12345", req.nonce());

        byte[] resBytes = DiscoveryProtocol.buildOfferResponse("abc12345", 8888, true, "RapDemo|Hanoi");
        DiscoveryProtocol.DiscoveredServer offered = DiscoveryProtocol.parseOfferResponse(
                resBytes, resBytes.length, "abc12345", "192.168.1.10", 4);
        assertNotNull(offered);
        assertEquals("192.168.1.10", offered.host());
        assertEquals(8888, offered.tcpPort());
        assertTrue(offered.tlsEnabled());
        assertEquals("RapDemo-Hanoi", offered.serverName());

        // Từ chối khi nonce không khớp hoặc port ngoài phạm vi
        assertEquals(null, DiscoveryProtocol.parseOfferResponse(
                resBytes, resBytes.length, "wrong-nonce", "192.168.1.10", 4));
        byte[] garbage = "RANDOM_PACKET".getBytes();
        assertEquals(null, DiscoveryProtocol.parseDiscoverRequest(garbage, garbage.length));
    }

    private Message roundTrip(Message original) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(original);
        }
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            ois.setObjectInputFilter(SerializationFilter.createProtocolFilter());
            return (Message) ois.readObject();
        }
    }
}
