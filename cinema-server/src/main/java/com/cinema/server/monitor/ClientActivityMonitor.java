package com.cinema.server.monitor;

import com.cinema.server.network.ClientSessionRegistry;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class ClientActivityMonitor implements ClientSessionRegistry.SessionListener {

    private static final int MAX_EVENTS = 500;
    private static final int MAX_EVENTS_PER_CLIENT = 100;
    private static final int MAX_CLIENTS = 300;

    public enum Kind { CONNECTION, ACTION, SEAT, PAYMENT, ERROR }

    public enum PaymentStage {
        PENDING("Chờ thanh toán"),
        PAID("Đã thanh toán"),
        CANCELLED("Đã hủy"),
        EXPIRED("Hết hạn"),
        FAILED("Thất bại"),
        PAID_EXPIRED("Trả muộn - cần hoàn tiền");

        private final String label;

        PaymentStage(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record ActivityEvent(Instant at, String clientId, String user, Kind kind, String text) {
    }

    public record PaymentInfo(String bookingId, BigDecimal amount, PaymentStage stage, Instant updatedAt) {
    }

    public record HeldSeats(String showtimeId, List<String> seatIds, Instant expiresAt) {
    }

    public record ClientView(String clientId, String user, Instant connectedAt,
                             String lastAction, Instant lastActionAt, boolean lastActionFailed,
                             List<HeldSeats> holds, PaymentInfo payment) {

        public Instant earliestHoldExpiry() {
            return holds.stream().map(HeldSeats::expiresAt).filter(e -> e != null).min(Instant::compareTo).orElse(null);
        }

        public int heldSeatCount() {
            return holds.stream().mapToInt(h -> h.seatIds().size()).sum();
        }
    }

    private static final class ClientState {
        String user;
        Instant connectedAt;
        String lastAction;
        Instant lastActionAt;
        boolean lastActionFailed;
        PaymentInfo payment;
        final Map<String, Map<String, Instant>> holds = new TreeMap<>();
        final Deque<ActivityEvent> history = new ArrayDeque<>();
    }

    private final Map<String, ClientState> clients = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ClientState> eldest) {
            return size() > MAX_CLIENTS;
        }
    };
    private final Deque<ActivityEvent> events = new ArrayDeque<>();
    private final List<Consumer<ActivityEvent>> listeners = new CopyOnWriteArrayList<>();

    public void addListener(Consumer<ActivityEvent> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    @Override
    public void onClientConnected(String clientId, String remoteAddress) {
        synchronized (this) {
            ClientState s = state(clientId);
            s.connectedAt = Instant.now();
        }
        record(clientId, Kind.CONNECTION, "Kết nối từ " + remoteAddress);
    }

    @Override
    public void onClientDisconnected(String clientId) {
        record(clientId, Kind.CONNECTION, "Ngắt kết nối");
    }

    @Override
    public void onSessionDetached(String clientId, long gracePeriodMillis) {
        record(clientId, Kind.CONNECTION, "Mất kết nối tạm, chờ kết nối lại " + gracePeriodMillis / 1000 + "s");
    }

    @Override
    public void onSessionResumed(String clientId, String remoteAddress) {
        record(clientId, Kind.CONNECTION, "Đã kết nối lại từ " + remoteAddress);
    }

    public void recordAction(String clientId, String user, String action, String error) {
        if (clientId == null || action == null) {
            return;
        }
        String text = error == null ? action : action + " -> LỖI: " + error;
        synchronized (this) {
            ClientState s = state(clientId);
            s.user = user;
            s.lastAction = text;
            s.lastActionAt = Instant.now();
            s.lastActionFailed = error != null;
        }
        record(clientId, error == null ? Kind.ACTION : Kind.ERROR, text);
    }

    public void onSeatsHeld(String clientId, String showtimeId, Collection<String> seatIds, Instant expiresAt) {
        synchronized (this) {
            Map<String, Instant> seats = state(clientId).holds.computeIfAbsent(showtimeId, k -> new TreeMap<>());
            seatIds.forEach(id -> seats.put(id, expiresAt));
        }
    }

    public void onHoldExtended(String clientId, String showtimeId, Collection<String> seatIds, Instant newExpiry) {
        onSeatsHeld(clientId, showtimeId, seatIds, newExpiry);
    }

    public void onSeatsReleased(String clientId, String showtimeId, Collection<String> seatIds) {
        synchronized (this) {
            ClientState s = clients.get(clientId);
            if (s == null) {
                return;
            }
            Map<String, Instant> seats = s.holds.get(showtimeId);
            if (seats != null) {
                seatIds.forEach(seats::remove);
                if (seats.isEmpty()) {
                    s.holds.remove(showtimeId);
                }
            }
        }
    }

    public void onAllSeatsReleased(String clientId, String reason) {
        List<String> released = new ArrayList<>();
        synchronized (this) {
            ClientState s = clients.get(clientId);
            if (s == null || s.holds.isEmpty()) {
                return;
            }
            s.holds.forEach((showtime, seats) -> released.add(String.join(", ", seats.keySet()) + " (" + showtime + ")"));
            s.holds.clear();
        }
        record(clientId, Kind.SEAT, "Nhả ghế " + String.join("; ", released) + " do " + reason);
    }

    public void expireHolds(Instant now) {
        Map<String, List<String>> expiredByClient = new LinkedHashMap<>();
        synchronized (this) {
            for (Map.Entry<String, ClientState> entry : clients.entrySet()) {
                List<String> expired = new ArrayList<>();
                var showtimeIt = entry.getValue().holds.entrySet().iterator();
                while (showtimeIt.hasNext()) {
                    var showtime = showtimeIt.next();
                    var seatIt = showtime.getValue().entrySet().iterator();
                    TreeSet<String> seats = new TreeSet<>();
                    while (seatIt.hasNext()) {
                        var seat = seatIt.next();
                        if (seat.getValue() != null && !seat.getValue().isAfter(now)) {
                            seats.add(seat.getKey());
                            seatIt.remove();
                        }
                    }
                    if (!seats.isEmpty()) {
                        expired.add(String.join(", ", seats) + " (" + showtime.getKey() + ")");
                    }
                    if (showtime.getValue().isEmpty()) {
                        showtimeIt.remove();
                    }
                }
                if (!expired.isEmpty()) {
                    expiredByClient.put(entry.getKey(), expired);
                }
            }
        }
        expiredByClient.forEach((clientId, seats) ->
                record(clientId, Kind.SEAT, "Hết giờ giữ ghế " + String.join("; ", seats) + " -> ghế được nhả"));
    }

    public void onPayment(String clientId, String bookingId, BigDecimal amount, PaymentStage stage, String detail) {
        if (clientId == null || bookingId == null) {
            return;
        }
        synchronized (this) {
            state(clientId).payment = new PaymentInfo(bookingId, amount, stage, Instant.now());
        }
        String text = stage.label() + " đơn " + bookingId + (detail != null && !detail.isBlank() ? " - " + detail : "");
        record(clientId, Kind.PAYMENT, text);
    }

    public synchronized ClientView view(String clientId) {
        ClientState s = clients.get(clientId);
        if (s == null) {
            return new ClientView(clientId, null, null, null, null, false, List.of(), null);
        }
        List<HeldSeats> holds = new ArrayList<>();
        s.holds.forEach((showtime, seats) -> {
            Instant earliest = seats.values().stream().filter(e -> e != null).min(Instant::compareTo).orElse(null);
            holds.add(new HeldSeats(showtime, List.copyOf(seats.keySet()), earliest));
        });
        return new ClientView(clientId, s.user, s.connectedAt, s.lastAction, s.lastActionAt,
                s.lastActionFailed, List.copyOf(holds), s.payment);
    }

    public synchronized List<ActivityEvent> recentEvents(int limit) {
        return tail(events, limit);
    }

    public synchronized List<ActivityEvent> history(String clientId, int limit) {
        ClientState s = clients.get(clientId);
        return s == null ? List.of() : tail(s.history, limit);
    }

    private void record(String clientId, Kind kind, String text) {
        ActivityEvent event;
        synchronized (this) {
            ClientState s = state(clientId);
            event = new ActivityEvent(Instant.now(), clientId, s.user, kind, text);
            push(events, event, MAX_EVENTS);
            push(s.history, event, MAX_EVENTS_PER_CLIENT);
        }
        for (Consumer<ActivityEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private ClientState state(String clientId) {
        return clients.computeIfAbsent(clientId, k -> new ClientState());
    }

    private static void push(Deque<ActivityEvent> deque, ActivityEvent event, int max) {
        deque.addLast(event);
        while (deque.size() > max) {
            deque.removeFirst();
        }
    }

    private static List<ActivityEvent> tail(Deque<ActivityEvent> deque, int limit) {
        List<ActivityEvent> all = new ArrayList<>(deque);
        return all.subList(Math.max(0, all.size() - limit), all.size());
    }
}
