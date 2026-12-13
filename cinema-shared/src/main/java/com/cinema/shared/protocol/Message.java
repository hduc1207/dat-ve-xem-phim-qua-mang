package com.cinema.shared.protocol;

import com.cinema.shared.enums.ErrorCode;
import com.cinema.shared.enums.MessageType;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Gói tin giao tiếp chuẩn hóa truyền qua ObjectOutputStream / ObjectInputStream giữa Client và Server.
 */
public class Message implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String requestId;
    private MessageType type;
    private String senderId;
    private boolean success;
    private ErrorCode errorCode;
    private String errorMessage;
    private List<String> errorSeatIds;
    private Object payload;
    private Instant timestamp;

    public Message() {
    }

    private Message(String requestId, MessageType type, String senderId, boolean success,
                    ErrorCode errorCode, String errorMessage, List<String> errorSeatIds, Object payload) {
        this.requestId = requestId;
        this.type = type;
        this.senderId = senderId;
        this.success = success;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.errorSeatIds = errorSeatIds != null ? List.copyOf(errorSeatIds) : Collections.emptyList();
        this.payload = payload;
        this.timestamp = Instant.now();
    }

    /** Tạo gói tin Request từ Client gửi lên Server. */
    public static Message request(MessageType type, String senderId, Object payload) {
        return new Message(
                UUID.randomUUID().toString(),
                type,
                senderId,
                true,
                null,
                null,
                Collections.emptyList(),
                payload
        );
    }

    /** Tạo gói tin Response thành công từ Server trả về đúng requestId của Client. */
    public static Message ok(String requestId, MessageType type, Object payload) {
        return new Message(
                requestId,
                type,
                "SERVER",
                true,
                null,
                null,
                Collections.emptyList(),
                payload
        );
    }

    /** Tạo gói tin Response thất bại kèm ErrorCode để Client tái tạo Exception thống nhất. */
    public static Message error(String requestId, MessageType type, ErrorCode errorCode, String errorMessage) {
        return error(requestId, type, errorCode, errorMessage, Collections.emptyList());
    }

    /** Tạo gói tin Response thất bại kèm danh sách mã ghế xung đột (nếu có). */
    public static Message error(String requestId, MessageType type, ErrorCode errorCode,
                                String errorMessage, List<String> errorSeatIds) {
        return new Message(
                requestId,
                type,
                "SERVER",
                false,
                errorCode != null ? errorCode : ErrorCode.UNKNOWN_ERROR,
                errorMessage,
                errorSeatIds,
                null
        );
    }

    /** Tạo gói tin Server chủ động đẩy xuống Client (Server Push). */
    public static Message push(MessageType type, Object payload) {
        return new Message(
                null,
                type,
                "SERVER",
                true,
                null,
                null,
                Collections.emptyList(),
                payload
        );
    }

    @SuppressWarnings("unchecked")
    public <T> T getPayloadAs(Class<T> clazz) {
        if (payload == null) {
            return null;
        }
        return clazz.cast(payload);
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public MessageType getType() {
        return type;
    }

    public void setType(MessageType type) {
        this.type = type;
    }

    public String getSenderId() {
        return senderId;
    }

    public void setSenderId(String senderId) {
        this.senderId = senderId;
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(ErrorCode errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public List<String> getErrorSeatIds() {
        return errorSeatIds;
    }

    public void setErrorSeatIds(List<String> errorSeatIds) {
        this.errorSeatIds = errorSeatIds != null ? List.copyOf(errorSeatIds) : Collections.emptyList();
    }

    public Object getPayload() {
        return payload;
    }

    public void setPayload(Object payload) {
        this.payload = payload;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Instant timestamp) {
        this.timestamp = timestamp;
    }

    @Override
    public String toString() {
        return "Message{requestId='" + requestId + "', type=" + type
                + ", senderId='" + senderId + "', success=" + success
                + ", errorCode=" + errorCode + "}";
    }
}
