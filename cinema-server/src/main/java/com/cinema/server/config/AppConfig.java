package com.cinema.server.config;

import com.cinema.shared.protocol.DiscoveryProtocol;
import com.cinema.shared.protocol.TlsContextFactory;
import io.github.cdimascio.dotenv.Dotenv;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Nạp tập trung cấu hình từ application.properties (resources) và biến môi
 * trường (.env).
 */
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
        // Hỗ trợ chạy từ thư mục gốc project (dat_ve_qua_mang) hoặc từ module con
        // (cinema-server)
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

    // --- Socket Server ---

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

    // --- UDP LAN Discovery (3.5) ---

    public boolean isDiscoveryEnabled() {
        return getBoolProperty("server.discovery.enabled", true);
    }

    public int getDiscoveryUdpPort() {
        return getIntProperty("server.discovery.udp.port", DiscoveryProtocol.DEFAULT_DISCOVERY_PORT);
    }

    public String getDiscoveryServerName() {
        return getProperty("server.discovery.name", "Cinema Booking Server");
    }

    // --- TLS Socket Security (2.2) ---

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

    // --- Seat Hold TTL ---

    public int getSeatHoldDurationSeconds() {
        return getIntProperty("seat.hold.duration.seconds", 300);
    }

    public int getSeatCleanupIntervalSeconds() {
        return getIntProperty("seat.cleanup.interval.seconds", 5);
    }

    public int getMaxSeatsPerHold() {
        return getIntProperty("seat.max.per.hold", 8);
    }

    public boolean isRequireAuthForBooking() {
        return getBoolProperty("security.require.auth.for.booking", true);
    }

    // --- SQL Server ---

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

    // --- SMTP Email ---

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

    // --- Payment ---

    public String getPaymentMode() {
        return getProperty("payment.mode", "MOCK");
    }

    public boolean isMockPaymentEnabled() {
        return "MOCK".equalsIgnoreCase(getPaymentMode());
    }

    public int getPaymentCallbackPort() {
        return getIntProperty("payment.callback.port", 8080);
    }

    public String getVnPayTmnCode() {
        return getSecret("VNPAY_TMN_CODE", "");
    }

    public String getVnPayHashSecret() {
        return getSecret("VNPAY_HASH_SECRET", "");
    }

    public String getVnPayPayUrl() {
        return getSecret("VNPAY_PAY_URL", "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html");
    }

    public String getVnPayApiUrl() {
        return getSecret("VNPAY_API_URL", "https://sandbox.vnpayment.vn/merchant_webapi/api/transaction");
    }

    public String getVnPayReturnUrl() {
        return getSecret("VNPAY_RETURN_URL",
                "http://localhost:" + getPaymentCallbackPort() + "/api/payment/vnpay-return");
    }

    public String getMoMoPartnerCode() {
        return getSecret("MOMO_PARTNER_CODE", "");
    }

    public String getMoMoAccessKey() {
        return getSecret("MOMO_ACCESS_KEY", "");
    }

    public String getMoMoSecretKey() {
        return getSecret("MOMO_SECRET_KEY", "");
    }

    public String getMoMoEndpoint() {
        return getSecret("MOMO_ENDPOINT", "https://test-payment.momo.vn/v2/gateway/api/create");
    }

    public String getMoMoReturnUrl() {
        return getSecret("MOMO_RETURN_URL",
                "http://localhost:" + getPaymentCallbackPort() + "/api/payment/momo-return");
    }

    public String getMoMoIpnUrl() {
        return getSecret("MOMO_IPN_URL",
                "http://localhost:" + getPaymentCallbackPort() + "/api/payment/momo-ipn");
    }

    // --- Twilio SMS ---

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
