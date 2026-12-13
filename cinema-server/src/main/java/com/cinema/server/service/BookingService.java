package com.cinema.server.service;

import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.network.ClientHandler;
import com.cinema.server.network.ClientSessionRegistry;
import com.cinema.server.repository.BookingRepository;
import com.cinema.shared.enums.BookingStatus;
import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;
import com.cinema.shared.enums.PaymentMethod;
import com.cinema.shared.exception.CinemaException;
import com.cinema.shared.exception.InvalidBookingException;
import com.cinema.shared.exception.SeatHoldExpiredException;
import com.cinema.shared.model.Seat;
import com.cinema.shared.model.Ticket;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.BookingSummary;
import com.cinema.shared.protocol.dto.ConfirmBookingRequest;
import com.cinema.shared.protocol.dto.PaymentInitResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Điều phối nghiệp vụ đặt vé:
 * khởi tạo cổng thanh toán, đồng bộ thời hạn giữ ghế, chốt vé BOOKED dưới khóa showtimeLock
 * với idempotency chống callback trùng lặp, đối chiếu số tiền và khôi phục đơn từ SQL Server.
 */
public class BookingService implements ClientHandler.BookingCommandDelegate, TicketManager.SeatLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private static final int MAX_COMPLETED_CACHE_SIZE = 500;

    private record PendingBookingContext(
            String bookingId,
            String userId,
            String showtimeId,
            List<String> seatIds,
            String clientId,
            User customer,
            PaymentMethod paymentMethod,
            BigDecimal totalAmount,
            Instant holdExpiresAt,
            String paymentUrl,
            String qrData
    ) {
    }

    private record CompletedBookingCacheEntry(
            BookingResultResponse response,
            String userId,
            String clientId
    ) {
    }

    private final BookingRepository bookingRepository;
    private final TicketManager ticketManager;
    private final ClientSessionRegistry sessionRegistry;
    private final Map<PaymentMethod, PaymentGateway> paymentGateways;
    private final NotificationDispatcher notificationDispatcher;
    private final boolean mockPaymentEnabled;

    private final ConcurrentHashMap<String, PendingBookingContext> pendingBookings = new ConcurrentHashMap<>();
    private final Map<String, CompletedBookingCacheEntry> completedBookings = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CompletedBookingCacheEntry> eldest) {
                    return size() > MAX_COMPLETED_CACHE_SIZE;
                }
            }
    );

    public BookingService(BookingRepository bookingRepository,
                          TicketManager ticketManager,
                          ClientSessionRegistry sessionRegistry) {
        this(bookingRepository, ticketManager, sessionRegistry, Map.of(), null, true);
    }

    public BookingService(BookingRepository bookingRepository,
                          TicketManager ticketManager,
                          ClientSessionRegistry sessionRegistry,
                          Map<PaymentMethod, PaymentGateway> paymentGateways,
                          NotificationDispatcher notificationDispatcher) {
        this(bookingRepository, ticketManager, sessionRegistry, paymentGateways, notificationDispatcher,
                paymentGateways != null && paymentGateways.containsKey(PaymentMethod.MOCK));
    }

    public BookingService(BookingRepository bookingRepository,
                          TicketManager ticketManager,
                          ClientSessionRegistry sessionRegistry,
                          Map<PaymentMethod, PaymentGateway> paymentGateways,
                          NotificationDispatcher notificationDispatcher,
                          boolean mockPaymentEnabled) {
        this.bookingRepository = bookingRepository;
        this.ticketManager = ticketManager;
        this.sessionRegistry = sessionRegistry;
        this.paymentGateways = paymentGateways != null ? paymentGateways : Map.of();
        this.notificationDispatcher = notificationDispatcher;
        this.mockPaymentEnabled = mockPaymentEnabled;
    }

    @Override
    public PaymentInitResponse initPayment(ConfirmBookingRequest request, String clientId) throws CinemaException {
        validateConfirmRequest(request);

        String showtimeId = request.getShowtimeId();
        List<String> seatIds = request.getSeatIds().stream().distinct().sorted().toList();
        PaymentMethod method = request.getPaymentMethod() != null ? request.getPaymentMethod() : PaymentMethod.MOCK;

        if (method == PaymentMethod.MOCK && !mockPaymentEnabled) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Thanh toán giả lập (MOCK) đã bị tắt trên máy chủ");
        }
        if (method != PaymentMethod.MOCK && !paymentGateways.containsKey(method)) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Cổng thanh toán " + method + " chưa được kích hoạt");
        }

        // Sửa lỗi #1: không tạo đơn trùng & không cho gia hạn giữ ghế lặp lại bằng cách gọi INIT_PAYMENT nhiều lần
        PaymentInitResponse existing = findExistingPendingForSeats(clientId, showtimeId, seatIds, method);
        if (existing != null) {
            return existing;
        }

        Instant now = Instant.now();
        Instant extendedExpiry = now.plusSeconds(ticketManager.getHoldDurationSeconds());

        BookingRepository.PendingBookingRecord pendingRecord;
        synchronized (ticketManager.getShowtimeLock(showtimeId)) {
            try {
                pendingRecord = bookingRepository.createPendingBooking(
                        showtimeId,
                        seatIds,
                        clientId,
                        request.getCustomer(),
                        method,
                        now,
                        extendedExpiry
                );
            } catch (SQLException e) {
                log.error("Lỗi CSDL khi khởi tạo đơn đặt vé (showtimeId={}, clientId={}): {}",
                        showtimeId, clientId, e.getMessage(), e);
                throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi khởi tạo đơn đặt vé", e);
            }
        }

        String paymentUrl = null;
        String qrData = "PAY|" + method.name() + "|" + pendingRecord.bookingId() + "|" + pendingRecord.totalAmount();

        PaymentGateway gateway = paymentGateways.get(method);
        if (gateway != null) {
            try {
                PaymentGateway.PaymentCreationResult created = gateway.createPayment(
                        pendingRecord.bookingId(),
                        pendingRecord.totalAmount(),
                        "Thanh toan ve xem phim " + pendingRecord.bookingId(),
                        "127.0.0.1"
                );
                paymentUrl = created.paymentUrl();
                qrData = created.qrData();
            } catch (CinemaException ex) {
                markBookingStatusQuietly(pendingRecord.bookingId(), BookingStatus.FAILED, ex.getMessage());
                throw ex;
            }
        }

        String resolvedUserId = pendingRecord.userId() != null
                ? pendingRecord.userId()
                : request.getCustomer().getId();

        PendingBookingContext context = new PendingBookingContext(
                pendingRecord.bookingId(),
                resolvedUserId,
                showtimeId,
                seatIds,
                clientId,
                request.getCustomer(),
                method,
                pendingRecord.totalAmount(),
                pendingRecord.holdExpiresAt(),
                paymentUrl,
                qrData
        );
        pendingBookings.put(pendingRecord.bookingId(), context);

        return new PaymentInitResponse(
                pendingRecord.bookingId(),
                method,
                paymentUrl,
                qrData,
                pendingRecord.totalAmount(),
                pendingRecord.holdExpiresAt()
        );
    }

    /**
     * Sửa lỗi #1: tìm đơn đang chờ thanh toán của chính client này có dùng các ghế được yêu cầu.
     * - Trùng đúng bộ ghế + cùng phương thức  -> trả lại đơn cũ (không tạo đơn mới, KHÔNG gia hạn giữ ghế).
     * - Chỉ trùng một phần / khác phương thức -> từ chối, yêu cầu hủy đơn cũ trước.
     * Nhờ vậy client không thể gọi INIT_PAYMENT liên tục để giữ ghế vô thời hạn.
     */
    private PaymentInitResponse findExistingPendingForSeats(String clientId, String showtimeId,
                                                            List<String> seatIds, PaymentMethod method)
            throws InvalidBookingException {
        for (PendingBookingContext ctx : pendingBookings.values()) {
            if (!ctx.clientId().equals(clientId) || !ctx.showtimeId().equals(showtimeId)) {
                continue;
            }
            boolean overlaps = ctx.seatIds().stream().anyMatch(seatIds::contains);
            if (!overlaps) {
                continue;
            }
            boolean sameRequest = ctx.seatIds().equals(seatIds) && ctx.paymentMethod() == method
                    && (method == PaymentMethod.MOCK || ctx.paymentUrl() != null);
            if (sameRequest) {
                String qr = ctx.qrData() != null ? ctx.qrData()
                        : "PAY|" + method.name() + "|" + ctx.bookingId() + "|" + ctx.totalAmount();
                return new PaymentInitResponse(ctx.bookingId(), method, ctx.paymentUrl(), qr,
                        ctx.totalAmount(), ctx.holdExpiresAt());
            }
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                    "Ghế " + ctx.seatIds() + " đang nằm trong đơn " + ctx.bookingId()
                            + " chờ thanh toán. Vui lòng hủy đơn đó trước khi tạo đơn mới.");
        }
        return null;
    }

    @Override
    public BookingResultResponse confirmPayment(String bookingId, String clientId) throws CinemaException {
        return confirmPayment(bookingId, clientId, null);
    }

    @Override
    public BookingResultResponse confirmPayment(String bookingId, String clientId, String userId)
            throws CinemaException {
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Mã đơn đặt vé không được để trống");
        }
        CompletedBookingCacheEntry cached = completedBookings.get(bookingId);
        if (cached != null) {
            ensureBookingOwner(cached.userId(), cached.clientId(), userId, clientId);
            return cached.response();
        }

        PendingBookingContext context = findOrLoadPendingContext(bookingId);
        if (context == null) {
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                    "Không tìm thấy đơn chờ thanh toán '" + bookingId + "' hoặc đơn đã hết hạn");
        }
        ensureBookingOwner(context.userId(), context.clientId(), userId, clientId);
        if (!mockPaymentEnabled || context.paymentMethod() != PaymentMethod.MOCK) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Đơn thanh toán qua " + context.paymentMethod() + " phải được xác nhận qua cổng thanh toán");
        }

        return completeBookingInternal(bookingId, "MOCK-" + bookingId, "CONFIRMED_MOCK", false);
    }

    /**
     * Xử lý callback / IPN từ PaymentCallbackServer (VNPay, MoMo, hoặc Mock URL).
     */
    public void handlePaymentCallback(PaymentMethod method,
                                      PaymentGateway.PaymentCallbackResult callbackResult,
                                      String rawPayload) throws CinemaException {
        String bookingId = callbackResult.bookingId();
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Thiếu mã đơn đặt vé từ callback thanh toán");
        }

        // NT-02: Nếu chữ ký KHÔNG hợp lệ -> từ chối ngay, tuyệt đối không đổi trạng thái đơn hay nhả ghế
        if (!callbackResult.validSignature()) {
            log.warn("Từ chối callback chữ ký không hợp lệ: method={}, bookingId={}", method, bookingId);
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Chữ ký xác thực callback không hợp lệ");
        }

        // NT-01: Nếu chế độ MOCK đã tắt, không cho callback MOCK chốt đơn
        if (method == PaymentMethod.MOCK && !mockPaymentEnabled) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED, "Cổng thanh toán MOCK đang tắt");
        }

        // C-05: Nếu đã hoàn tất trước đó (ReturnURL/IPN đến cùng lúc) -> trả êm nếu success
        CompletedBookingCacheEntry cachedCompleted = completedBookings.get(bookingId);
        if (cachedCompleted != null) {
            if (callbackResult.success()) {
                return;
            }
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE, "Đơn hàng đã thanh toán trước đó");
        }

        // C-07: Tìm trong RAM hoặc khôi phục từ SQL Server nếu vừa khởi động lại
        PendingBookingContext context = findOrLoadPendingContext(bookingId);
        if (context == null) {
            BookingRepository.PersistedBookingRecord persisted = loadPersistedBookingQuietly(bookingId);
            if (persisted != null && persisted.status() == BookingStatus.PAID && callbackResult.success()) {
                return;
            }
            if (persisted != null && persisted.status() == BookingStatus.EXPIRED && callbackResult.success()) {
                handleExpiredPaidExternal(bookingId, persisted.totalAmount(), callbackResult, rawPayload);
                return;
            }
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                    "Không tìm thấy đơn chờ thanh toán hợp lệ: " + bookingId);
        }

        // NT-01: Phương thức callback phải khớp với phương thức thanh toán đã chọn của đơn hàng
        if (context.paymentMethod() != method) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Phương thức callback (" + method + ") không khớp với đơn hàng (" + context.paymentMethod() + ")");
        }

        // C-06: Đối chiếu số tiền trong callback với tổng tiền đơn hàng
        if (callbackResult.success() && callbackResult.paidAmount() != null
                && callbackResult.paidAmount().compareTo(context.totalAmount()) != 0) {
            log.warn("Phát hiện lệch số tiền callback đơn {}: expected={}, actual={}",
                    bookingId, context.totalAmount(), callbackResult.paidAmount());
            if (pendingBookings.remove(bookingId, context)) {
                markBookingStatusQuietly(bookingId, BookingStatus.FAILED, "AMOUNT_MISMATCH");
                ticketManager.releaseSeats(context.showtimeId(), context.seatIds(), context.clientId());
            }
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Số tiền thanh toán không khớp với giá trị đơn hàng");
        }

        // Chỉ khi chữ ký HỢP LỆ và đúng phương thức mà cổng thanh toán báo thất bại -> mới hủy đơn & nhả ghế
        if (!callbackResult.success()) {
            if (pendingBookings.remove(bookingId, context)) {
                markBookingStatusQuietly(bookingId, BookingStatus.FAILED, callbackResult.message());
                ticketManager.releaseSeats(context.showtimeId(), context.seatIds(), context.clientId());
            }
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, callbackResult.message());
        }

        BookingResultResponse result = completeBookingInternal(
                bookingId,
                callbackResult.transactionCode(),
                rawPayload,
                true
        );
        pushBookingCompletedToClient(context.clientId(), result);
    }

    public BookingResultResponse completeBookingInternal(String bookingId,
                                                         String transactionCode,
                                                         String rawResponse) throws CinemaException {
        return completeBookingInternal(bookingId, transactionCode, rawResponse, false);
    }

    /**
     * Hàm chốt vé dùng chung cho cả thanh toán giả lập (MOCK) và webhook cổng thanh toán ngoài (VNPay/MoMo).
     */
    public BookingResultResponse completeBookingInternal(String bookingId,
                                                         String transactionCode,
                                                         String rawResponse,
                                                         boolean fromExternalPayment) throws CinemaException {
        PendingBookingContext context = findOrLoadPendingContext(bookingId);
        if (context == null) {
            CompletedBookingCacheEntry completed = completedBookings.get(bookingId);
            if (completed != null) {
                return completed.response();
            }
            throw new SeatHoldExpiredException("Đơn đặt vé đã hết hạn giữ ghế hoặc đã bị hủy: " + bookingId);
        }

        BookingRepository.BookingConfirmationResult result;
        synchronized (ticketManager.getShowtimeLock(context.showtimeId())) {
            // C-05: Kiểm tra lại cache BÊN TRONG synchronized để tránh 2 callback đồng thời báo lỗi giả
            CompletedBookingCacheEntry alreadyDone = completedBookings.get(bookingId);
            if (alreadyDone != null) {
                return alreadyDone.response();
            }

            try {
                result = bookingRepository.confirmBookingPaid(
                        bookingId,
                        context.showtimeId(),
                        context.seatIds(),
                        context.clientId(),
                        transactionCode,
                        rawResponse,
                        Instant.now()
                );
            } catch (SeatHoldExpiredException ex) {
                pendingBookings.remove(bookingId);
                if (fromExternalPayment) {
                    // C-04: Khách đã trả tiền nhưng ghế hết hạn -> ghi nhận PAID_EXPIRED để hoàn tiền
                    markBookingPaidExpiredQuietly(bookingId, transactionCode, rawResponse);
                    throw new SeatHoldExpiredException(
                            "Thanh toán đã được ghi nhận nhưng ghế hết hạn giữ (PAID_EXPIRED). Vui lòng liên hệ hoàn tiền.",
                            ex.getAffectedSeatIds()
                    );
                }
                markBookingStatusQuietly(bookingId, BookingStatus.EXPIRED, ex.getMessage());
                throw ex;
            } catch (SQLException e) {
                log.error("Lỗi CSDL khi chốt vé đơn {}: {}", bookingId, e.getMessage(), e);
                throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi chốt vé", e);
            }

            pendingBookings.remove(bookingId);
            BookingResultResponse response = new BookingResultResponse(
                    bookingId,
                    BookingStatus.PAID,
                    result.tickets(),
                    result.totalAmount(),
                    "Đặt vé và xuất mã QR thành công!"
            );
            completedBookings.put(bookingId,
                    new CompletedBookingCacheEntry(response, context.userId(), context.clientId()));

            // Phát sóng và gửi Email/SMS ngoài logic DB transaction (nhả lock sau block này)
        }

        BookingResultResponse response = completedBookings.get(bookingId).response();
        sessionRegistry.broadcastSeatUpdate(context.showtimeId(), result.bookedSeats());
        if (notificationDispatcher != null) {
            notificationDispatcher.dispatchBookingConfirmation(context.customer(), response);
        }
        return response;
    }

    public BookingResultResponse checkPaymentStatus(String bookingId, String clientId) throws CinemaException {
        return checkPaymentStatus(bookingId, clientId, null);
    }

    @Override
    public BookingResultResponse checkPaymentStatus(String bookingId, String clientId, String userId)
            throws CinemaException {
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Mã đơn đặt vé không được để trống");
        }

        // C-02: Kiểm tra quyền sở hữu ở tất cả các nhánh
        CompletedBookingCacheEntry cached = completedBookings.get(bookingId);
        if (cached != null) {
            ensureBookingOwner(cached.userId(), cached.clientId(), userId, clientId);
            return cached.response();
        }

        PendingBookingContext pending = pendingBookings.get(bookingId);
        if (pending != null) {
            ensureBookingOwner(pending.userId(), pending.clientId(), userId, clientId);
            return new BookingResultResponse(
                    bookingId,
                    BookingStatus.PENDING_PAYMENT,
                    List.of(),
                    pending.totalAmount(),
                    "Đơn đang chờ thanh toán"
            );
        }

        try {
            BookingRepository.PersistedBookingRecord snapshot = bookingRepository.findBookingSnapshot(bookingId);
            if (snapshot != null) {
                ensureBookingOwner(snapshot.userId(), snapshot.heldByClientId(), userId, clientId);
                if (snapshot.status() == BookingStatus.PAID) {
                    var tickets = bookingRepository.findTicketsByBookingId(bookingId);
                    return new BookingResultResponse(
                            bookingId, BookingStatus.PAID, tickets, snapshot.totalAmount(), "Đã thanh toán");
                }
                return new BookingResultResponse(
                        bookingId, snapshot.status(), List.of(), snapshot.totalAmount(),
                        "Trạng thái đơn: " + snapshot.status());
            }

            // Fallback cho trường hợp test in-memory chưa override findBookingSnapshot
            var tickets = bookingRepository.findTicketsByBookingId(bookingId);
            if (!tickets.isEmpty()) {
                BigDecimal total = tickets.stream()
                        .map(t -> t.getFinalPrice() != null ? t.getFinalPrice() : BigDecimal.ZERO)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                return new BookingResultResponse(bookingId, BookingStatus.PAID, tickets, total, "Đã thanh toán");
            }
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi kiểm tra trạng thái đơn", e);
        }

        throw new InvalidBookingException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy đơn đặt vé: " + bookingId);
    }

    @Override
    public boolean cancelBooking(String bookingId, String clientId) throws CinemaException {
        return cancelBooking(bookingId, clientId, null);
    }

    @Override
    public boolean cancelBooking(String bookingId, String clientId, String userId) throws CinemaException {
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Mã đơn đặt vé không được để trống");
        }
        PendingBookingContext pending = findOrLoadPendingContext(bookingId);
        if (pending == null) {
            return false;
        }
        ensureBookingOwner(pending.userId(), pending.clientId(), userId, clientId);

        pendingBookings.remove(bookingId);
        markBookingStatusQuietly(bookingId, BookingStatus.CANCELLED, "CLIENT_CANCELLED");
        // Ghế được giữ dưới clientId của phiên ĐÃ TẠO đơn (có thể khác phiên đang hủy)
        ticketManager.releaseSeats(pending.showtimeId(), pending.seatIds(), pending.clientId());
        return true;
    }

    @Override
    public List<BookingSummary> getMyBookings(String userId) throws CinemaException {
        try {
            return bookingRepository.findBookingsByUser(userId);
        } catch (SQLException e) {
            throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi tải danh sách đơn", e);
        }
    }

    @Override
    public void onSeatsReleased(String showtimeId, List<Seat> releasedSeats, boolean expired) {
        if (releasedSeats == null || releasedSeats.isEmpty()) {
            return;
        }
        Set<String> releasedSeatIds = releasedSeats.stream()
                .map(Seat::getSeatId)
                .collect(java.util.stream.Collectors.toSet());

        BookingStatus targetStatus = expired ? BookingStatus.EXPIRED : BookingStatus.CANCELLED;
        String reason = expired ? "HOLD_EXPIRED" : "CLIENT_DISCONNECTED";

        for (PendingBookingContext context : pendingBookings.values()) {
            if (!context.showtimeId().equals(showtimeId)) {
                continue;
            }
            boolean overlaps = context.seatIds().stream().anyMatch(releasedSeatIds::contains);
            if (overlaps && pendingBookings.remove(context.bookingId(), context)) {
                markBookingStatusQuietly(context.bookingId(), targetStatus, reason);
            }
        }
    }

    public void pushBookingCompletedToClient(String clientId, BookingResultResponse result) {
        sessionRegistry.sendToClient(clientId, Message.push(MessageType.BOOKING_COMPLETED, result));
    }

    private PendingBookingContext findOrLoadPendingContext(String bookingId) {
        PendingBookingContext inMem = pendingBookings.get(bookingId);
        if (inMem != null) {
            return inMem;
        }
        BookingRepository.PersistedBookingRecord persisted = loadPersistedBookingQuietly(bookingId);
        if (persisted == null || persisted.status() != BookingStatus.PENDING_PAYMENT
                || persisted.seatIds().isEmpty() || persisted.heldByClientId() == null) {
            return null;
        }
        PendingBookingContext restored = new PendingBookingContext(
                persisted.bookingId(),
                persisted.userId(),
                persisted.showtimeId(),
                persisted.seatIds(),
                persisted.heldByClientId(),
                persisted.customer(),
                persisted.paymentMethod(),
                persisted.totalAmount(),
                null,
                null,
                null
        );
        pendingBookings.putIfAbsent(bookingId, restored);
        return pendingBookings.get(bookingId);
    }

    private BookingRepository.PersistedBookingRecord loadPersistedBookingQuietly(String bookingId) {
        try {
            return bookingRepository.findBookingSnapshot(bookingId);
        } catch (SQLException e) {
            log.error("Lỗi tải thông tin đơn {} từ DB: {}", bookingId, e.getMessage());
            return null;
        }
    }

    private void handleExpiredPaidExternal(String bookingId,
                                          BigDecimal expectedAmount,
                                          PaymentGateway.PaymentCallbackResult callbackResult,
                                          String rawPayload) throws CinemaException {
        if (callbackResult.paidAmount() != null && callbackResult.paidAmount().compareTo(expectedAmount) != 0) {
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Số tiền thanh toán không khớp với giá trị đơn hàng");
        }
        markBookingPaidExpiredQuietly(bookingId, callbackResult.transactionCode(), rawPayload);
        throw new SeatHoldExpiredException(
                "Đơn đã hết hạn giữ ghế trước khi nhận được thanh toán (PAID_EXPIRED). Vui lòng liên hệ hoàn tiền.");
    }

    private void ensureBookingOwner(String ownerUserId, String ownerClientId,
                                    String callerUserId, String callerClientId) throws InvalidBookingException {
        // Sửa lỗi #2/#4: khi cả hai bên đều có userId thì CHỈ so theo userId (chủ thật của đơn).
        //  - Người khác đăng nhập trên cùng kết nối (cùng clientId) không xem/hủy được đơn của người trước.
        //  - Chủ đơn đăng nhập ở phiên/máy khác vẫn thao tác được với đơn của mình.
        if (ownerUserId != null && callerUserId != null) {
            if (!ownerUserId.equals(callerUserId)) {
                throw new InvalidBookingException(ErrorCode.UNAUTHORIZED, "Bạn không có quyền với đơn đặt vé này");
            }
            return;
        }
        // Chưa đăng nhập / đơn cũ không có userId: dùng clientId như trước
        boolean matchesClient = ownerClientId != null && callerClientId != null && ownerClientId.equals(callerClientId);
        if (!matchesClient) {
            throw new InvalidBookingException(ErrorCode.UNAUTHORIZED, "Bạn không có quyền với đơn đặt vé này");
        }
    }

    private void markBookingPaidExpiredQuietly(String bookingId, String transactionCode, String rawPayload) {
        try {
            bookingRepository.markBookingPaidExpired(bookingId, transactionCode, rawPayload, Instant.now());
            log.warn("CẢNH BÁO C-04: Đơn {} đã chuyển sang PAID_EXPIRED (cần hoàn tiền cho khách).", bookingId);
        } catch (SQLException e) {
            log.error("Lỗi ghi PAID_EXPIRED cho đơn {}: {}", bookingId, e.getMessage());
        }
    }

    private void markBookingStatusQuietly(String bookingId, BookingStatus status, String reason) {
        try {
            bookingRepository.updateBookingFailedOrCancelled(bookingId, status, reason);
        } catch (SQLException e) {
            log.error("Lỗi cập nhật trạng thái đơn {}: {}", bookingId, e.getMessage());
        }
    }

    private void validateConfirmRequest(ConfirmBookingRequest request) throws InvalidBookingException {
        if (request == null) {
            throw new InvalidBookingException("Thiếu thông tin xác nhận đặt vé");
        }
        if (request.getShowtimeId() == null || request.getShowtimeId().isBlank()) {
            throw new InvalidBookingException("Mã suất chiếu không hợp lệ");
        }
        if (request.getSeatIds() == null || request.getSeatIds().isEmpty()) {
            throw new InvalidBookingException("Danh sách ghế không được rỗng");
        }
        User customer = request.getCustomer();
        if (customer == null
                || isBlank(customer.getFullName())
                || isBlank(customer.getEmail())
                || isBlank(customer.getPhone())) {
            throw new InvalidBookingException("Vui lòng đăng nhập hoặc nhập đủ họ tên, email, số điện thoại");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}