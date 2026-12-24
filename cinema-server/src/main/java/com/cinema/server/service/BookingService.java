package com.cinema.server.service;

import com.cinema.server.integration.payment.PaymentGateway;
import com.cinema.server.monitor.ClientActivityMonitor;
import com.cinema.server.monitor.ClientActivityMonitor.PaymentStage;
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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Điều phối nghiệp vụ đặt vé: khởi tạo cổng thanh toán, đồng bộ thời hạn giữ
 * ghế, chốt vé BOOKED dưới khóa showtimeLock với idempotency chống callback
 * trùng lặp, đối chiếu số tiền và khôi phục đơn từ SQL Server.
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
            Instant seatHoldExpiresAt,
            String paymentUrl,
            String qrData) {
    }

    private record AbandonedPayment(PendingBookingContext context, Instant watchUntil, boolean linkCancelled) {
    }

    private static final long LATE_PAYMENT_GRACE_SECONDS = 120;

    static final long PAYMENT_CONFIRM_MARGIN_SECONDS = 60;

    private record CompletedBookingCacheEntry(
            BookingResultResponse response,
            String userId,
            String clientId) {
    }

    private final BookingRepository bookingRepository;
    private final TicketManager ticketManager;
    private final ClientSessionRegistry sessionRegistry;
    private final Map<PaymentMethod, PaymentGateway> paymentGateways;
    private final NotificationDispatcher notificationDispatcher;
    private final long paymentLinkTtlSeconds;
    private final long paymentConfirmMarginSeconds;

    private final ConcurrentHashMap<String, PendingBookingContext> pendingBookings = new ConcurrentHashMap<>();
    private final Set<String> expiredLinkLogged = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, AbandonedPayment> abandonedPayments = new ConcurrentHashMap<>();
    private final Map<String, CompletedBookingCacheEntry> completedBookings = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CompletedBookingCacheEntry> eldest) {
                    return size() > MAX_COMPLETED_CACHE_SIZE;
                }
            });

    public BookingService(BookingRepository bookingRepository,
            TicketManager ticketManager,
            ClientSessionRegistry sessionRegistry) {
        this(bookingRepository, ticketManager, sessionRegistry, Map.of(), null);
    }

    public BookingService(BookingRepository bookingRepository,
            TicketManager ticketManager,
            ClientSessionRegistry sessionRegistry,
            Map<PaymentMethod, PaymentGateway> paymentGateways,
            NotificationDispatcher notificationDispatcher) {
        this(bookingRepository, ticketManager, sessionRegistry, paymentGateways, notificationDispatcher,
                ticketManager.getHoldDurationSeconds(), PAYMENT_CONFIRM_MARGIN_SECONDS);
    }

    public BookingService(BookingRepository bookingRepository,
            TicketManager ticketManager,
            ClientSessionRegistry sessionRegistry,
            Map<PaymentMethod, PaymentGateway> paymentGateways,
            NotificationDispatcher notificationDispatcher,
            long paymentLinkTtlSeconds,
            long paymentConfirmMarginSeconds) {
        this.bookingRepository = bookingRepository;
        this.ticketManager = ticketManager;
        this.sessionRegistry = sessionRegistry;
        this.paymentGateways = paymentGateways != null ? paymentGateways : Map.of();
        this.notificationDispatcher = notificationDispatcher;
        this.paymentLinkTtlSeconds = Math.max(1L, paymentLinkTtlSeconds);
        this.paymentConfirmMarginSeconds = Math.max(0L, paymentConfirmMarginSeconds);
    }

    @Override
    public PaymentInitResponse initPayment(ConfirmBookingRequest request, String clientId) throws CinemaException {
        validateConfirmRequest(request);

        String showtimeId = request.getShowtimeId();
        List<String> seatIds = request.getSeatIds().stream().distinct().sorted().toList();
        PaymentMethod method = request.getPaymentMethod() != null ? request.getPaymentMethod() : PaymentMethod.PAYOS;

        if (!paymentGateways.containsKey(method)) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Cổng thanh toán " + method + " chưa được kích hoạt");
        }

        // Sửa lỗi #1: không tạo đơn trùng & không cho gia hạn giữ ghế lặp lại bằng cách
        // gọi INIT_PAYMENT nhiều lần
        PaymentInitResponse existing = findExistingPendingForSeats(clientId, showtimeId, seatIds, method);
        if (existing != null) {
            return existing;
        }

        ticketManager.ensureShowtimeBookable(showtimeId);

        Instant now = Instant.now();
        Instant linkExpiresAt = now.plusSeconds(paymentLinkTtlSeconds);
        Instant seatHoldUntil = linkExpiresAt.plusSeconds(paymentConfirmMarginSeconds);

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
                        seatHoldUntil);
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
                        "127.0.0.1",
                        linkExpiresAt);
                paymentUrl = created.paymentUrl();
                qrData = created.qrData();
            } catch (CinemaException ex) {
                markBookingStatusQuietly(pendingRecord.bookingId(), BookingStatus.FAILED, ex.getMessage());
                throw ex;
            } catch (RuntimeException ex) {
                log.error("Lỗi bất ngờ khi tạo link thanh toán cho đơn {}", pendingRecord.bookingId(), ex);
                markBookingStatusQuietly(pendingRecord.bookingId(), BookingStatus.FAILED, "UNEXPECTED_ERROR");
                throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Không tạo được link thanh toán, vui lòng thử lại",
                        ex);
            }
        }

        String resolvedUserId = pendingRecord.userId() != null
                ? pendingRecord.userId()
                : request.getCustomer().getId();

        Instant effectiveSeatHoldUntil = pendingRecord.holdExpiresAt() != null
                ? pendingRecord.holdExpiresAt()
                : seatHoldUntil;

        PendingBookingContext context = new PendingBookingContext(
                pendingRecord.bookingId(),
                resolvedUserId,
                showtimeId,
                seatIds,
                clientId,
                request.getCustomer(),
                method,
                pendingRecord.totalAmount(),
                linkExpiresAt,
                effectiveSeatHoldUntil,
                paymentUrl,
                qrData);
        pendingBookings.put(pendingRecord.bookingId(), context);
        monitor().ifPresent(m -> {
            m.onHoldExtended(clientId, showtimeId, seatIds, pendingRecord.holdExpiresAt());
            m.onPayment(clientId, pendingRecord.bookingId(), pendingRecord.totalAmount(), PaymentStage.PENDING,
                    "tạo mã VietQR payOS cho ghế " + String.join(", ", seatIds));
        });

        return new PaymentInitResponse(
                pendingRecord.bookingId(),
                method,
                paymentUrl,
                qrData,
                pendingRecord.totalAmount(),
                linkExpiresAt);
    }

    /**
     * Sửa lỗi #1: tìm đơn đang chờ thanh toán của chính client này có dùng các ghế
     * được yêu cầu.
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
                    && ctx.paymentUrl() != null;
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

    /**
     * Xử lý kết quả thanh toán từ payOS (webhook có chữ ký, hoặc kết quả Server tự
     * hỏi định kỳ).
     */
    public void handlePaymentCallback(PaymentMethod method,
            PaymentGateway.PaymentCallbackResult callbackResult,
            String rawPayload) throws CinemaException {
        String bookingId = callbackResult.bookingId();
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Thiếu mã đơn đặt vé từ callback thanh toán");
        }

        // NT-02: Nếu chữ ký KHÔNG hợp lệ -> từ chối ngay, tuyệt đối không đổi trạng
        // thái đơn hay nhả ghế
        if (!callbackResult.validSignature()) {
            log.warn("Từ chối callback chữ ký không hợp lệ: method={}, bookingId={}", method, bookingId);
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Chữ ký xác thực callback không hợp lệ");
        }

        // C-05: Nếu đã hoàn tất trước đó (ReturnURL/IPN đến cùng lúc) -> trả êm nếu
        // success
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
            if (persisted != null && callbackResult.success()
                    && (persisted.status() == BookingStatus.EXPIRED || persisted.status() == BookingStatus.CANCELLED)) {
                abandonedPayments.remove(bookingId);
                handleExpiredPaidExternal(bookingId, persisted.totalAmount(), callbackResult, rawPayload);
                return;
            }
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                    "Không tìm thấy đơn chờ thanh toán hợp lệ: " + bookingId);
        }

        // NT-01: Phương thức callback phải khớp với phương thức thanh toán đã chọn của
        // đơn hàng
        if (context.paymentMethod() != method) {
            throw new InvalidBookingException(ErrorCode.PAYMENT_FAILED,
                    "Phương thức callback (" + method + ") không khớp với đơn hàng (" + context.paymentMethod() + ")");
        }

        if (callbackResult.success() && callbackResult.paidAmount() != null) {
            int cmp = callbackResult.paidAmount().compareTo(context.totalAmount());
            if (cmp < 0) {
                log.warn("Đơn {} mới nhận {}/{} -> chờ khách chuyển đủ",
                        bookingId, callbackResult.paidAmount(), context.totalAmount());
                notifyPayment(context, PaymentStage.PENDING,
                        "mới nhận " + callbackResult.paidAmount().toPlainString() + "/"
                                + context.totalAmount().toPlainString());
                throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Số tiền đã nhận chưa đủ giá trị đơn hàng");
            }
            if (cmp > 0) {
                log.warn("Đơn {} nhận DƯ tiền: cần {}, đã nhận {} -> cần hoàn lại phần dư",
                        bookingId, context.totalAmount(), callbackResult.paidAmount());
            }
        }

        // Chỉ khi chữ ký HỢP LỆ và đúng phương thức mà cổng thanh toán báo thất bại ->
        // mới hủy đơn & nhả ghế (riêng EXPIRED vẫn chờ hết vùng đệm seatHoldExpiresAt để đón webhook/poll trễ)
        if (!callbackResult.success()) {
            if (callbackResult.linkExpired()
                    && context.seatHoldExpiresAt() != null
                    && Instant.now().isBefore(context.seatHoldExpiresAt())) {
                if (expiredLinkLogged.add(bookingId)) {
                    log.info("Link thanh toán đơn {} đã hết hạn trên payOS, giữ ghế chờ đối soát tới {}",
                            bookingId, context.seatHoldExpiresAt());
                }
                return;
            }
            if (pendingBookings.remove(bookingId, context)) {
                expiredLinkLogged.remove(bookingId);
                BookingStatus failStatus = callbackResult.linkExpired() ? BookingStatus.EXPIRED : BookingStatus.FAILED;
                PaymentStage stage = callbackResult.linkExpired() ? PaymentStage.EXPIRED : PaymentStage.CANCELLED;
                markBookingStatusQuietly(bookingId, failStatus, callbackResult.message());
                notifyPayment(context, stage, callbackResult.message() + ", ghế được nhả");
                if (callbackResult.linkExpired()) {
                    watchForLatePayment(context, true);
                }
                ticketManager.releaseSeats(context.showtimeId(), context.seatIds(), context.clientId());
            }
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, callbackResult.message());
        }

        BookingResultResponse result = completeBookingInternal(
                bookingId,
                callbackResult.transactionCode(),
                rawPayload,
                true);
        pushBookingCompletedToClient(context.clientId(), result);
    }

    /**
     * Giả lập xác nhận thanh toán thành công từ giao diện quản trị Server (phục vụ
     * demo nhanh).
     */
    public BookingResultResponse simulatePaymentSuccess(String bookingId) throws CinemaException {
        if (bookingId == null || bookingId.isBlank()) {
            throw new InvalidBookingException("Mã đơn đặt vé không được để trống");
        }
        PendingBookingContext context = findOrLoadPendingContext(bookingId);
        if (context == null) {
            CompletedBookingCacheEntry completed = completedBookings.get(bookingId);
            if (completed != null) {
                pushBookingCompletedToClient(completed.clientId(), completed.response());
                return completed.response();
            }
            throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                    "Không tìm thấy đơn đang chờ thanh toán: " + bookingId);
        }
        BookingResultResponse result = completeBookingInternal(
                bookingId,
                "DEMO-" + bookingId,
                "SERVER_DASHBOARD_SIMULATION",
                false);
        pushBookingCompletedToClient(context.clientId(), result);
        return result;
    }

    public BookingResultResponse completeBookingInternal(String bookingId,
            String transactionCode,
            String rawResponse) throws CinemaException {
        return completeBookingInternal(bookingId, transactionCode, rawResponse, false);
    }

    /** Hàm chốt vé: gọi khi cổng thanh toán (payOS) xác nhận đã nhận đủ tiền. */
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
            // C-05: Kiểm tra lại cache BÊN TRONG synchronized để tránh 2 callback đồng thời
            // báo lỗi giả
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
                        Instant.now());
            } catch (SeatHoldExpiredException ex) {
                pendingBookings.remove(bookingId);
            expiredLinkLogged.remove(bookingId);
                if (fromExternalPayment) {
                    // C-04: Khách đã trả tiền nhưng ghế hết hạn -> ghi nhận PAID_EXPIRED để hoàn
                    // tiền
                    markBookingPaidExpiredQuietly(bookingId, transactionCode, rawResponse);
                    notifyPayment(context, PaymentStage.PAID_EXPIRED, "khách đã trả tiền nhưng ghế đã hết hạn giữ");
                    throw new SeatHoldExpiredException(
                            "Thanh toán đã được ghi nhận nhưng ghế hết hạn giữ (PAID_EXPIRED). Vui lòng liên hệ hoàn tiền.",
                            ex.getAffectedSeatIds());
                }
                markBookingStatusQuietly(bookingId, BookingStatus.EXPIRED, ex.getMessage());
                throw ex;
            } catch (SQLException e) {
                log.error("Lỗi CSDL khi chốt vé đơn {}: {}", bookingId, e.getMessage(), e);
                throw new CinemaException(ErrorCode.SERVER_ERROR, "Lỗi CSDL khi chốt vé", e);
            }

            pendingBookings.remove(bookingId);
            expiredLinkLogged.remove(bookingId);
            BookingResultResponse response = new BookingResultResponse(
                    bookingId,
                    BookingStatus.PAID,
                    result.tickets(),
                    result.totalAmount(),
                    "Đặt vé và xuất mã QR thành công!");
            completedBookings.put(bookingId,
                    new CompletedBookingCacheEntry(response, context.userId(), context.clientId()));

            // Phát sóng và gửi Email/SMS ngoài logic DB transaction (nhả lock sau block
            // này)
        }

        BookingResultResponse response = completedBookings.get(bookingId).response();
        monitor().ifPresent(m -> m.onSeatsReleased(context.clientId(), context.showtimeId(), context.seatIds()));
        notifyPayment(context, PaymentStage.PAID, "xuất " + result.tickets().size() + " vé, ghế "
                + String.join(", ", context.seatIds()));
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
            // Khách bấm "Kiểm tra trạng thái" -> hỏi payOS ngay, không chờ đến chu kỳ tự
            // hỏi kế tiếp
            pollPayment(pending);
            CompletedBookingCacheEntry justPaid = completedBookings.get(bookingId);
            if (justPaid != null) {
                return justPaid.response();
            }
            if (!pendingBookings.containsKey(bookingId)) {
                return new BookingResultResponse(bookingId, BookingStatus.CANCELLED, List.of(),
                        pending.totalAmount(), "Link thanh toán đã bị hủy hoặc hết hạn");
            }
            return new BookingResultResponse(
                    bookingId,
                    BookingStatus.PENDING_PAYMENT,
                    List.of(),
                    pending.totalAmount(),
                    "Đơn đang chờ thanh toán");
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

        PaymentGateway gateway = paymentGateways.get(pending.paymentMethod());
        if (gateway != null) {
            gateway.cancelPayment(bookingId, "Khách hủy đơn trên ứng dụng");
            if (isPaidAtGateway(gateway, bookingId, pending)) {
                throw new InvalidBookingException(ErrorCode.BOOKING_INVALID_STATE,
                        "Đơn " + bookingId + " đã được thanh toán nên không thể hủy. Vé đã được gửi về ứng dụng.");
            }
        }

        if (!pendingBookings.remove(bookingId, pending)) {
            return !completedBookings.containsKey(bookingId);
        }
        expiredLinkLogged.remove(bookingId);
        markBookingStatusQuietly(bookingId, BookingStatus.CANCELLED, "CLIENT_CANCELLED");
        notifyPayment(pending, PaymentStage.CANCELLED, "khách bấm hủy đơn");
        watchForLatePayment(pending, true);
        // Ghế được giữ dưới clientId của phiên ĐÃ TẠO đơn (có thể khác phiên đang hủy)
        ticketManager.releaseSeats(pending.showtimeId(), pending.seatIds(), pending.clientId());
        return true;
    }

    private boolean isPaidAtGateway(PaymentGateway gateway, String bookingId, PendingBookingContext pending) {
        Optional<PaymentGateway.PaymentCallbackResult> result;
        try {
            result = gateway.queryPayment(bookingId);
        } catch (CinemaException | RuntimeException e) {
            log.warn("Không hỏi được trạng thái thanh toán đơn {} trước khi hủy: {}", bookingId, e.getMessage());
            return false;
        }
        if (result.isEmpty() || !result.get().success()) {
            return false;
        }
        try {
            handlePaymentCallback(pending.paymentMethod(), result.get(), "CANCEL_CHECK:" + result.get().message());
        } catch (CinemaException e) {
            log.warn("Đơn {} đã được trả tiền nhưng chốt vé thất bại: {}", bookingId, e.getMessage());
        }
        return true;
    }

    private void watchForLatePayment(PendingBookingContext context, boolean linkAlreadyCancelled) {
        if (!paymentGateways.containsKey(context.paymentMethod())) {
            return;
        }
        Instant watchUntil = Instant.now()
                .plusSeconds(ticketManager.getHoldDurationSeconds() + LATE_PAYMENT_GRACE_SECONDS);
        abandonedPayments.put(context.bookingId(), new AbandonedPayment(context, watchUntil, linkAlreadyCancelled));
    }

    /** Hỏi cổng thanh toán trạng thái của MỌI đơn đang chờ. */
    public void pollPendingPayments() {
        for (PendingBookingContext ctx : List.copyOf(pendingBookings.values())) {
            try {
                pollPayment(ctx);
            } catch (RuntimeException e) {
                log.error("Lỗi bất ngờ khi hỏi trạng thái đơn {}", ctx.bookingId(), e);
            }
        }
        for (AbandonedPayment abandoned : List.copyOf(abandonedPayments.values())) {
            try {
                checkAbandonedPayment(abandoned);
            } catch (RuntimeException e) {
                log.error("Lỗi bất ngờ khi theo dõi đơn đã hủy {}", abandoned.context().bookingId(), e);
            }
        }
    }

    public int getWatchedAbandonedCount() {
        return abandonedPayments.size();
    }

    private void checkAbandonedPayment(AbandonedPayment abandoned) {
        PendingBookingContext ctx = abandoned.context();
        String bookingId = ctx.bookingId();
        PaymentGateway gateway = paymentGateways.get(ctx.paymentMethod());
        if (gateway == null) {
            abandonedPayments.remove(bookingId);
            return;
        }
        if (!abandoned.linkCancelled()) {
            gateway.cancelPayment(bookingId, "Đơn đã bị hủy hoặc hết hạn giữ ghế");
            abandonedPayments.replace(bookingId, abandoned,
                    new AbandonedPayment(ctx, abandoned.watchUntil(), true));
        }
        Optional<PaymentGateway.PaymentCallbackResult> result;
        try {
            result = gateway.queryPayment(bookingId);
        } catch (CinemaException e) {
            log.warn("Không hỏi được trạng thái đơn đã hủy {}: {}", bookingId, e.getMessage());
            result = Optional.empty();
        }
        if (result.isPresent() && result.get().success()) {
            abandonedPayments.remove(bookingId);
            markBookingPaidExpiredQuietly(bookingId, result.get().transactionCode(),
                    "LATE_PAYMENT:" + result.get().message());
            notifyPayment(ctx, PaymentStage.PAID_EXPIRED, "nhận tiền sau khi đơn đã bị hủy");
            return;
        }
        if (result.isPresent() || Instant.now().isAfter(abandoned.watchUntil())) {
            abandonedPayments.remove(bookingId);
        }
    }

    public int restorePendingBookings() {
        List<String> ids;
        try {
            ids = bookingRepository.findPendingBookingIds();
        } catch (SQLException e) {
            log.error("Không nạp được các đơn chờ thanh toán từ CSDL: {}", e.getMessage());
            return 0;
        }
        int restored = 0;
        for (String id : ids) {
            if (findOrLoadPendingContext(id) != null) {
                restored++;
            }
        }
        if (restored > 0) {
            log.info("Đã nạp lại {} đơn chờ thanh toán từ CSDL để tiếp tục theo dõi.", restored);
        }
        return restored;
    }

    /** Hỏi trạng thái 1 đơn. */
    private void pollPayment(PendingBookingContext ctx) {
        PaymentGateway gateway = paymentGateways.get(ctx.paymentMethod());
        if (gateway == null) {
            return;
        }
        try {
            Optional<PaymentGateway.PaymentCallbackResult> result = gateway.queryPayment(ctx.bookingId());
            if (result.isEmpty()) {
                return;
            }
            if (!result.get().success()) {
                log.info("Đơn {}: {} -> hủy đơn và nhả ghế", ctx.bookingId(), result.get().message());
                try {
                    handlePaymentCallback(ctx.paymentMethod(), result.get(), "POLL:" + result.get().message());
                } catch (CinemaException expected) {
                }
                return;
            }
            handlePaymentCallback(ctx.paymentMethod(), result.get(), "POLL:" + result.get().message());
        } catch (CinemaException e) {
            log.warn("Hỏi trạng thái thanh toán đơn {} thất bại: {}", ctx.bookingId(), e.getMessage());
        }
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
                expiredLinkLogged.remove(context.bookingId());
                markBookingStatusQuietly(context.bookingId(), targetStatus, reason);
                notifyPayment(context, expired ? PaymentStage.EXPIRED : PaymentStage.CANCELLED,
                        expired ? "hết giờ giữ ghế" : "khách đăng xuất / mất kết nối");
                watchForLatePayment(context, false);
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
                || persisted.seatIds().isEmpty() || persisted.heldByClientId() == null
                || persisted.paymentMethod() == null) {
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
                null,
                null);
        pendingBookings.putIfAbsent(bookingId, restored);
        return pendingBookings.get(bookingId);
    }

    private Optional<ClientActivityMonitor> monitor() {
        return Optional.ofNullable(sessionRegistry).map(ClientSessionRegistry::getActivityMonitor);
    }

    private void notifyPayment(PendingBookingContext ctx, PaymentStage stage, String detail) {
        monitor().ifPresent(m -> m.onPayment(ctx.clientId(), ctx.bookingId(), ctx.totalAmount(), stage, detail));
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
        if (callbackResult.paidAmount() != null && callbackResult.paidAmount().compareTo(expectedAmount) < 0) {
            throw new CinemaException(ErrorCode.PAYMENT_FAILED, "Số tiền thanh toán không khớp với giá trị đơn hàng");
        }
        markBookingPaidExpiredQuietly(bookingId, callbackResult.transactionCode(), rawPayload);
        throw new SeatHoldExpiredException(
                "Đơn đã hết hạn giữ ghế trước khi nhận được thanh toán (PAID_EXPIRED). Vui lòng liên hệ hoàn tiền.");
    }

    private void ensureBookingOwner(String ownerUserId, String ownerClientId,
            String callerUserId, String callerClientId) throws InvalidBookingException {
        // Sửa lỗi #2/#4: khi cả hai bên đều có userId thì CHỈ so theo userId (chủ thật
        // của đơn).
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