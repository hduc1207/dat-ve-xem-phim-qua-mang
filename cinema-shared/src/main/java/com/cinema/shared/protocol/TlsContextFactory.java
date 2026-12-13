package com.cinema.shared.protocol;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Tiện ích khởi tạo {@link SSLContext} và cấu hình giao thức TLS (TLSv1.3 / TLSv1.2)
 * cho cả {@link SSLServerSocket} phía Server và {@link SSLSocket} phía Client (mục 2.2).
 */
public final class TlsContextFactory {

    private static final String DEFAULT_KEYSTORE_TYPE = "PKCS12";
    private static final String CLASSPATH_PREFIX = "classpath:";
    private static final Set<String> PREFERRED_PROTOCOLS = Set.of("TLSv1.3", "TLSv1.2");

    public record TlsServerConfig(
            boolean enabled,
            String keystorePath,
            String keystorePassword,
            String keystoreType
    ) {
        public TlsServerConfig {
            if (keystoreType == null || keystoreType.isBlank()) {
                keystoreType = DEFAULT_KEYSTORE_TYPE;
            }
        }

        public static TlsServerConfig disabled() {
            return new TlsServerConfig(false, null, null, DEFAULT_KEYSTORE_TYPE);
        }
    }

    public record TlsClientConfig(
            boolean enabled,
            String truststorePath,
            String truststorePassword,
            String truststoreType,
            boolean verifyHostname
    ) {
        public TlsClientConfig {
            if (truststoreType == null || truststoreType.isBlank()) {
                truststoreType = DEFAULT_KEYSTORE_TYPE;
            }
        }

        public static TlsClientConfig disabled() {
            return new TlsClientConfig(false, null, null, DEFAULT_KEYSTORE_TYPE, false);
        }
    }

    private TlsContextFactory() {
    }

    public static SSLContext createServerSslContext(TlsServerConfig config) throws IOException {
        if (config == null || !config.enabled()) {
            throw new IllegalArgumentException("Cấu hình TLS Server chưa được bật");
        }
        if (config.keystorePath() == null || config.keystorePath().isBlank()) {
            throw new IOException("Thiếu đường dẫn Keystore TLS phía Server (server.tls.keystore.path)");
        }
        char[] password = config.keystorePassword() != null ? config.keystorePassword().toCharArray() : new char[0];
        try (InputStream is = openResourceStream(config.keystorePath())) {
            KeyStore keyStore = KeyStore.getInstance(config.keystoreType());
            keyStore.load(is, password);

            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, password);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(kmf.getKeyManagers(), null, new SecureRandom());
            return sslContext;
        } catch (GeneralSecurityException e) {
            throw new IOException("Không thể khởi tạo SSLContext cho Server từ keystore '"
                    + config.keystorePath() + "': " + e.getMessage(), e);
        }
    }

    public static SSLContext createClientSslContext(TlsClientConfig config) throws IOException {
        if (config == null || !config.enabled()) {
            throw new IllegalArgumentException("Cấu hình TLS Client chưa được bật");
        }
        if (config.truststorePath() == null || config.truststorePath().isBlank()) {
            throw new IOException("Thiếu đường dẫn Truststore TLS phía Client (client.tls.truststore.path)");
        }
        char[] password = config.truststorePassword() != null ? config.truststorePassword().toCharArray() : new char[0];
        try (InputStream is = openResourceStream(config.truststorePath())) {
            KeyStore trustStore = KeyStore.getInstance(config.truststoreType());
            trustStore.load(is, password);

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trustStore);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());
            return sslContext;
        } catch (GeneralSecurityException e) {
            throw new IOException("Không thể khởi tạo SSLContext cho Client từ truststore '"
                    + config.truststorePath() + "': " + e.getMessage(), e);
        }
    }

    public static void configureServerSocket(SSLServerSocket serverSocket) {
        String[] protocols = selectStrongProtocols(serverSocket.getSupportedProtocols());
        if (protocols.length > 0) {
            serverSocket.setEnabledProtocols(protocols);
        }
    }

    public static void configureClientSocket(SSLSocket socket, boolean verifyHostname) {
        String[] protocols = selectStrongProtocols(socket.getSupportedProtocols());
        if (protocols.length > 0) {
            socket.setEnabledProtocols(protocols);
        }
        if (verifyHostname) {
            SSLParameters params = socket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(params);
        }
    }

    private static String[] selectStrongProtocols(String[] supportedProtocols) {
        List<String> selected = new ArrayList<>();
        if (supportedProtocols != null) {
            for (String protocol : supportedProtocols) {
                if (PREFERRED_PROTOCOLS.contains(protocol)) {
                    selected.add(protocol);
                }
            }
        }
        return selected.toArray(String[]::new);
    }

    static InputStream openResourceStream(String location) throws IOException {
        String trimmed = location.trim();
        if (trimmed.startsWith(CLASSPATH_PREFIX)) {
            String resourceName = trimmed.substring(CLASSPATH_PREFIX.length());
            while (resourceName.startsWith("/")) {
                resourceName = resourceName.substring(1);
            }
            InputStream cpStream = TlsContextFactory.class.getClassLoader().getResourceAsStream(resourceName);
            if (cpStream == null) {
                throw new IOException("Không tìm thấy tài nguyên TLS trong classpath: " + resourceName);
            }
            return cpStream;
        }

        List<Path> candidates = List.of(
                Path.of(trimmed),
                Path.of("..", trimmed),
                Path.of("cinema-server", trimmed),
                Path.of("cinema-client", trimmed)
        );
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Files.newInputStream(candidate);
            }
        }

        // Fallback classpath nếu đường dẫn tương đối trùng resource
        InputStream cpFallback = TlsContextFactory.class.getClassLoader().getResourceAsStream(trimmed);
        if (cpFallback != null) {
            return cpFallback;
        }

        throw new IOException("Không tìm thấy file chứng chỉ TLS tại '" + trimmed
                + "' (đã kiểm tra thư mục hiện tại, thư mục cha và classpath)");
    }
}
