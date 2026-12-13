package com.cinema.shared.util;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Đảm bảo luồng {@code System.out} và {@code System.err} sử dụng bảng mã UTF-8
 * trên Windows (tránh lỗi thay ký tự tiếng Việt thành '?' khi code page mặc định là CP437/CP1252).
 */
public final class ConsoleEncoding {

    private ConsoleEncoding() {
    }

    public static void ensureUtf8() {
        if (!StandardCharsets.UTF_8.equals(System.out.charset())) {
            System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        }
        if (!StandardCharsets.UTF_8.equals(System.err.charset())) {
            System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
        }
    }
}
