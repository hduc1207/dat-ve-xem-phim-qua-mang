package com.cinema.client.config;

import com.cinema.client.network.ReconnectConfig;
import com.cinema.client.network.ServerConnection;
import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.TlsContextFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Nạp cấu hình kết nối TLS, Heartbeat và Auto-Reconnect cho Cinema Client từ {@code client.properties}
 * và biến môi trường hệ thống.
 */
public class ClientConfig {

    private static final String PROPERTIES_FILE = "client.properties";
    private final Properties properties;

    public ClientConfig() {
        this.properties = loadProperties();
    }

    public ClientConfig(Properties customProperties) {
        this.properties = customProperties != null ? customProperties : new Properties();
    }

    private Properties loadProperties() {
        Properties props = new Properties();
        try (InputStream is = ClientConfig.class.getClassLoader().getResourceAsStream(PROPERTIES_FILE)) {
            if (is != null) {
                props.load(is);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Lỗi khi đọc file " + PROPERTIES_FILE, e);
        }
        return props;
    }

    public String getServerHost() {
        return getProperty("server.host", "127.0.0.1");
    }

    public int getServerPort() {
        return getIntProperty("server.port", 8888);
    }

    public long getHeartbeatIntervalMs() {
        return getLongProperty("client.heartbeat.interval.ms", 20_000L);
    }

    public long getHeartbeatTimeoutMs() {
        return getLongProperty("client.heartbeat.timeout.ms", 5_000L);
    }

    public int getHeartbeatMaxFailures() {
        return getIntProperty("client.heartbeat.max.failures", 2);
    }

    public ReconnectConfig getReconnectConfig() {
        boolean enabled = getBoolProperty("client.reconnect.enabled", true);
        if (!enabled) {
            return ReconnectConfig.disabled();
        }
        int maxAttempts = getIntProperty("client.reconnect.max.attempts", 5);
        long initialDelay = getLongProperty("client.reconnect.initial.delay.ms", 1_000L);
        double multiplier = getDoubleProperty("client.reconnect.backoff.multiplier", 2.0);
        long maxDelay = getLongProperty("client.reconnect.max.delay.ms", 16_000L);
        return new ReconnectConfig(true, maxAttempts, initialDelay, multiplier, maxDelay);
    }

    public boolean isTlsEnabled() {
        String envOverride = System.getenv("TLS_ENABLED");
        if (envOverride != null && !envOverride.isBlank()) {
            return Boolean.parseBoolean(envOverride.trim());
        }
        return getBoolProperty("client.tls.enabled", false);
    }

    public String getTruststorePath() {
        String envPath = System.getenv("TLS_TRUSTSTORE_PATH");
        if (envPath != null && !envPath.isBlank()) {
            return envPath.trim();
        }
        return getProperty("client.tls.truststore.path", "classpath:tls/cinema-truststore.p12");
    }

    public String getTruststorePassword() {
        String envPass = System.getenv("TLS_TRUSTSTORE_PASSWORD");
        if (envPass != null && !envPass.isBlank()) {
            return envPass.trim();
        }
        return getProperty("client.tls.truststore.password", "");
    }

    public String getTruststoreType() {
        return getProperty("client.tls.truststore.type", "PKCS12");
    }

    public boolean isVerifyHostname() {
        return getBoolProperty("client.tls.verify.hostname", false);
    }

    public TlsContextFactory.TlsClientConfig getTlsClientConfig() {
        return new TlsContextFactory.TlsClientConfig(
                isTlsEnabled(),
                getTruststorePath(),
                getTruststorePassword(),
                getTruststoreType(),
                isVerifyHostname()
        );
    }

    public boolean isDiscoveryEnabled() {
        return getBoolProperty("client.discovery.enabled", true);
    }

    public int getDiscoveryUdpPort() {
        return getIntProperty("client.discovery.udp.port", DiscoveryProtocol.DEFAULT_DISCOVERY_PORT);
    }

    public long getDiscoveryTimeoutMs() {
        return getLongProperty("client.discovery.timeout.ms", 1_500L);
    }

    public boolean isDiscoveryIncludeLoopback() {
        return getBoolProperty("client.discovery.include.loopback", true);
    }

    public ServerConnection createServerConnection() {
        return createServerConnection(isTlsEnabled());
    }

    public ServerConnection createServerConnection(boolean useTls) {
        TlsContextFactory.TlsClientConfig tlsCfg = useTls
                ? getTlsClientConfig()
                : TlsContextFactory.TlsClientConfig.disabled();
        return new ServerConnection(
                getHeartbeatIntervalMs(),
                getHeartbeatTimeoutMs(),
                getHeartbeatMaxFailures(),
                tlsCfg,
                getReconnectConfig()
        );
    }

    private String getProperty(String key, String defaultValue) {
        String val = properties.getProperty(key);
        return (val == null || val.isBlank()) ? defaultValue : val.trim();
    }

    private int getIntProperty(String key, int defaultValue) {
        String raw = properties.getProperty(key);
        return (raw == null || raw.isBlank()) ? defaultValue : Integer.parseInt(raw.trim());
    }

    private long getLongProperty(String key, long defaultValue) {
        String raw = properties.getProperty(key);
        return (raw == null || raw.isBlank()) ? defaultValue : Long.parseLong(raw.trim());
    }

    private double getDoubleProperty(String key, double defaultValue) {
        String raw = properties.getProperty(key);
        return (raw == null || raw.isBlank()) ? defaultValue : Double.parseDouble(raw.trim());
    }

    private boolean getBoolProperty(String key, boolean defaultValue) {
        String raw = properties.getProperty(key);
        return (raw == null || raw.isBlank()) ? defaultValue : Boolean.parseBoolean(raw.trim());
    }
}
