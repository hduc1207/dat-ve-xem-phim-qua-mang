package com.cinema.client.network;

import com.cinema.shared.enums.MessageType;
import com.cinema.shared.exception.NetworkTimeoutException;
import com.cinema.shared.protocol.Message;
import com.cinema.shared.protocol.dto.BookingResultResponse;
import com.cinema.shared.protocol.dto.SeatUpdateEvent;
import com.cinema.shared.protocol.dto.WelcomeEvent;

import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.net.SocketException;
import java.util.function.Consumer;

/**
 * Luồng đọc nền chuyên trách lắng nghe mọi gói tin từ Server gửi về
 * để tách biệt Request-Response với các sự kiện Server Push (WELCOME, SEAT_UPDATED, BOOKING_COMPLETED).
 */
public class ServerListenerThread extends Thread {

    private final ObjectInputStream ois;
    private final RequestCallbackRegistry callbackRegistry;
    private final Consumer<WelcomeEvent> welcomeConsumer;
    private final Consumer<SeatUpdateEvent> seatUpdateConsumer;
    private final Consumer<BookingResultResponse> bookingCompletedConsumer;
    private final Consumer<String> disconnectConsumer;

    private volatile boolean running = true;

    public ServerListenerThread(ObjectInputStream ois,
                                RequestCallbackRegistry callbackRegistry,
                                Consumer<WelcomeEvent> welcomeConsumer,
                                Consumer<SeatUpdateEvent> seatUpdateConsumer,
                                Consumer<BookingResultResponse> bookingCompletedConsumer,
                                Consumer<String> disconnectConsumer) {
        super("client-server-listener");
        setDaemon(true);
        this.ois = ois;
        this.callbackRegistry = callbackRegistry;
        this.welcomeConsumer = welcomeConsumer;
        this.seatUpdateConsumer = seatUpdateConsumer;
        this.bookingCompletedConsumer = bookingCompletedConsumer;
        this.disconnectConsumer = disconnectConsumer;
    }

    public void stopListening() {
        running = false;
        interrupt();
    }

    @Override
    public void run() {
        try {
            while (running) {
                Object obj = ois.readObject();
                if (!(obj instanceof Message msg)) {
                    continue;
                }
                dispatchMessage(msg);
            }
        } catch (EOFException | SocketException e) {
            if (running) {
                handleDisconnect("Mất kết nối tới máy chủ: " + e.getMessage());
            }
        } catch (IOException | ClassNotFoundException e) {
            if (running) {
                handleDisconnect("Lỗi đọc dữ liệu từ máy chủ: " + e.getMessage());
            }
        }
    }

    private void dispatchMessage(Message msg) {
        MessageType type = msg.getType();
        if (type == MessageType.WELCOME) {
            if (!msg.isSuccess()) {
                handleDisconnect(msg.getErrorMessage() != null ? msg.getErrorMessage() : "Server từ chối kết nối");
                return;
            }
            WelcomeEvent welcome = msg.getPayloadAs(WelcomeEvent.class);
            if (welcome != null && welcomeConsumer != null) {
                welcomeConsumer.accept(welcome);
            }
            return;
        }
        if (type == MessageType.SEAT_UPDATED) {
            SeatUpdateEvent event = msg.getPayloadAs(SeatUpdateEvent.class);
            if (event != null && seatUpdateConsumer != null) {
                seatUpdateConsumer.accept(event);
            }
            return;
        }
        if (type == MessageType.BOOKING_COMPLETED) {
            BookingResultResponse result = msg.getPayloadAs(BookingResultResponse.class);
            if (result != null && bookingCompletedConsumer != null) {
                bookingCompletedConsumer.accept(result);
            }
            return;
        }
        callbackRegistry.complete(msg);
    }

    private void handleDisconnect(String reason) {
        running = false;
        callbackRegistry.failAll(new NetworkTimeoutException(reason));
        if (disconnectConsumer != null) {
            disconnectConsumer.accept(reason);
        }
    }
}
