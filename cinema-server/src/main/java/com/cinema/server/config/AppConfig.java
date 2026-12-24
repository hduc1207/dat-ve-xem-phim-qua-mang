package com.cinema.server.config;

import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.TlsContextFactory;
import io.github.cdimascio.dotenv.Dotenv;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Nạp tập trung cấu hình từ application.properties (resources) và biến môi trường (.env). */
public class AppConfig {

    private static final String PROPERTIES_FILE = "application.properties";

    private final Properties properties;
    private final Dotenv dotenv;

    public AppConfig() {
        this.properties = loadProperties();
        this.dotenv = loadDotenv();
    }

    public AppConfig(Properties customProperties) {
        this.properties = customProperties != null ? customProperties : new Properties();
        this.dotenv = loadDotenv();
    }

    private Properties loadProperties() {
        Properties props = new Properties();
        try (InputStream is = AppConfig.class.getClassLoader().getResourceAsStream(PROPERTIES_FILE)) {
            if (is == null) {
                throw new IllegalStateException("Không tìm thấy file cấu hình " + PROPERTIES_FILE + " trong classpath");
            }
            props.load(is);
        } catch (IOException e) {
            throw new IllegalStateException("Lỗi khi đọc file " + PROPERTIES_FILE, e);
        }
        return props;
    }

    private Dotenv loadDotenv() {
        // Hỗ trợ chạy từ thư mục gốc project (dat_ve_qua_mang) hoặc từ module con (cinema-server)
        String directory = ".";
        if (!Files.exists(Path.of(".env")) && Files.exists(Path.of("cinema-server", ".env"))) {
            directory = "cinema-server";
        }
        return Dotenv.configure()
                .directory(directory)
                .ignoreIfMalformed()
                .ignoreIfMissing()
                .load();
    }

    private String getProperty(String key, String defaultValue) {
        return properties.getProperty(key, defaultValue).trim();
    }

    private int getIntProperty(String key, int defaultValue) {
        String raw = properties.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return Integer.parseInt(raw.trim());
    }

    private boolean getBoolProperty(String key, boolean defaultValue) {
        String raw = properties.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(raw.trim());
    }

    private String getSecret(String key, String defaultValue) {
        String value = dotenv.get(key);
        if (value == null || value.isBlank()) {
            value = System.getenv(key);
        }
        return (value == null || value.isBlank()) ? defaultValue : value.trim();
    }

    private String requireSecret(String key) {
        String value = getSecret(key, null);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Thiếu biến môi trường bắt buộc '" + key + "' trong file .env hoặc System Env");
        }
        return value;
    }

    public String getServerHost() {
        return getProperty("server.host", "0.0.0.0");
    }

    public int getServerPort() {
        return getIntProperty("server.port", 8888);
    }

    public int getServerThreadPoolSize() {
        return getIntProperty("server.thread.pool.size", 200);
    }

    public int getClientReadTimeoutSeconds() {
        return getIntProperty("server.client.read.timeout.seconds", 60);
    }

    public int getSessionReconnectGraceSeconds() {
        return getIntProperty("server.session.reconnect.grace.seconds", 30);
    }

    public boolean isDiscoveryEnabled() {
        return getBoolProperty("server.discovery.enabled", true);
    }

    public int getDiscoveryUdpPort() {
        return getIntProperty("server.discovery.udp.port", DiscoveryProtocol.DEFAULT_DISCOVERY_PORT);
    }

    public String getDiscoveryServerName() {
        return getProperty("server.discovery.name", "Cinema Booking Server");
    }

    public boolean isTlsEnabled() {
        String envOverride = getSecret("TLS_ENABLED", "");
        if (!envOverride.isBlank()) {
            return Boolean.parseBoolean(envOverride);
        }
        return getBoolProperty("server.tls.enabled", false);
    }

    public String getTlsKeystorePath() {
        return getSecret("TLS_KEYSTORE_PATH", getProperty("server.tls.keystore.path", "certs/cinema-server.p12"));
    }

    public String getTlsKeystorePassword() {
        return getSecret("TLS_KEYSTORE_PASSWORD", getProperty("server.tls.keystore.password", ""));
    }

    public String getTlsKeystoreType() {
        return getProperty("server.tls.keystore.type", "PKCS12");
    }

    public TlsContextFactory.TlsServerConfig getTlsServerConfig() {
        return new TlsContextFactory.TlsServerConfig(
                isTlsEnabled(),
                getTlsKeystorePath(),
                getTlsKeystorePassword(),
                getTlsKeystoreType()
        );
    }

    private int getIntSecretOrProperty(String envKey, String propKey, int defaultValue) {
        String envOverride = getSecret(envKey, "");
        if (!envOverride.isBlank()) {
            return Integer.parseInt(envOverride);
        }
        return getIntProperty(propKey, defaultValue);
    }

    public int getSeatHoldDurationSeconds() {
        return Math.max(1, getIntSecretOrProperty("SEAT_HOLD_DURATION_SECONDS", "seat.hold.duration.seconds", 300));
    }

    public int getSeatCleanupIntervalSeconds() {
        return Math.max(1, getIntSecretOrProperty("SEAT_CLEANUP_INTERVAL_SECONDS", "seat.cleanup.interval.seconds", 5));
    }

    public int getPaymentLinkTtlSeconds() {
        String envOverride = getSecret("PAYMENT_LINK_TTL_SECONDS", "");
        if (!envOverride.isBlank()) {
            return Math.max(1, Integer.parseInt(envOverride));
        }
        String rawProp = properties.getProperty("payment.link.ttl.seconds");
        if (rawProp != null && !rawProp.isBlank()) {
            return Math.max(1, Integer.parseInt(rawProp.trim()));
        }
        return getSeatHoldDurationSeconds();
    }

    public int getPaymentConfirmMarginSeconds() {
        return Math.max(0, getIntSecretOrProperty(
                "PAYMENT_CONFIRM_MARGIN_SECONDS", "payment.confirm.margin.seconds", 60));
    }

    public int getMaxSeatsPerHold() {
        return getIntProperty("seat.max.per.hold", 8);
    }

    public boolean isRequireAuthForBooking() {
        return getBoolProperty("security.require.auth.for.booking", true);
    }

    public String getDbHost() {
        return getProperty("db.host", "localhost");
    }

    public int getDbPort() {
        return getIntProperty("db.port", 1433);
    }

    public String getDbName() {
        return getProperty("db.name", "CinemaBookingDB");
    }

    public boolean isDbEncrypt() {
        return getBoolProperty("db.encrypt", true);
    }

    public boolean isDbTrustServerCertificate() {
        String envOverride = getSecret("DB_TRUST_SERVER_CERTIFICATE", "");
        if (!envOverride.isBlank()) {
            return Boolean.parseBoolean(envOverride);
        }
        // T-02: Mặc định false để bảo vệ xác thực chứng chỉ TLS khi triển khai thật
        return getBoolProperty("db.trustServerCertificate", false);
    }

    public int getDbPoolMaxSize() {
        return getIntProperty("db.pool.maxSize", 20);
    }

    public String getDbJdbcUrl() {
        return String.format(
                "jdbc:sqlserver://%s:%d;databaseName=%s;encrypt=%s;trustServerCertificate=%s;",
                getDbHost(),
                getDbPort(),
                getDbName(),
                isDbEncrypt(),
                isDbTrustServerCertificate());
    }

    public String getDbUsername() {
        return requireSecret("DB_USERNAME");
    }

    public String getDbPassword() {
        return requireSecret("DB_PASSWORD");
    }

    public String getSmtpHost() {
        return getProperty("smtp.host", "smtp.gmail.com");
    }

    public int getSmtpPort() {
        return getIntProperty("smtp.port", 587);
    }

    public boolean isSmtpAuth() {
        return getBoolProperty("smtp.auth", true);
    }

    public boolean isSmtpStartTls() {
        return getBoolProperty("smtp.starttls", true);
    }

    public String getSmtpUsername() {
        return getSecret("SMTP_USERNAME", "");
    }

    public String getSmtpAppPassword() {
        return getSecret("SMTP_APP_PASSWORD", "");
    }

    public String getSmtpFromName() {
        return getSecret("SMTP_FROM_NAME", "Cinema Ticket System");
    }

    public int getPaymentCallbackPort() {
        return getIntProperty("payment.callback.port", 8080);
    }

    public String getPayOsClientId() {
        return getSecret("PAYOS_CLIENT_ID", "");
    }

    public String getPayOsApiKey() {
        return getSecret("PAYOS_API_KEY", "");
    }

    public String getPayOsChecksumKey() {
        return getSecret("PAYOS_CHECKSUM_KEY", "");
    }

    public String getPayOsBaseUrl() {
        return getSecret("PAYOS_BASE_URL", "https://api-merchant.payos.vn");
    }

    public String getPayOsReturnUrl() {
        return getSecret("PAYOS_RETURN_URL",
                "http://localhost:" + getPaymentCallbackPort() + "/api/payment/payos-return");
    }

    public String getPayOsCancelUrl() {
        return getSecret("PAYOS_CANCEL_URL",
                "http://localhost:" + getPaymentCallbackPort() + "/api/payment/payos-return");
    }

    public int getPayOsPollIntervalSeconds() {
        return getIntProperty("payment.payos.poll.seconds", 3);
    }

    public String getTwilioAccountSid() {
        return getSecret("TWILIO_ACCOUNT_SID", "");
    }

    public String getTwilioAuthToken() {
        return getSecret("TWILIO_AUTH_TOKEN", "");
    }

    public String getTwilioFromNumber() {
        return getSecret("TWILIO_FROM_NUMBER", "");
    }
}
