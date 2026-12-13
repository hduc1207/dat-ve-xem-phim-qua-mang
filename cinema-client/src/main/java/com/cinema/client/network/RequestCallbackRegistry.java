package com.cinema.client.network;

import com.cinema.shared.protocol.Message;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ghép cặp gói tin Request và Response theo requestId khi nhiều luồng hoặc Push
 * dùng chung một kết nối TCP Socket.
 */
public class RequestCallbackRegistry {

    private final ConcurrentHashMap<String, CompletableFuture<Message>> pendingRequests = new ConcurrentHashMap<>();

    public CompletableFuture<Message> register(String requestId) {
        CompletableFuture<Message> future = new CompletableFuture<>();
        pendingRequests.put(requestId, future);
        return future;
    }

    public boolean complete(Message response) {
        if (response == null || response.getRequestId() == null) {
            return false;
        }
        CompletableFuture<Message> future = pendingRequests.remove(response.getRequestId());
        if (future != null) {
            future.complete(response);
            return true;
        }
        return false;
    }

    public void remove(String requestId) {
        if (requestId != null) {
            pendingRequests.remove(requestId);
        }
    }

    public void failAll(Throwable cause) {
        for (String key : pendingRequests.keySet()) {
            CompletableFuture<Message> future = pendingRequests.remove(key);
            if (future != null && !future.isDone()) {
                future.completeExceptionally(cause);
            }
        }
    }
}
