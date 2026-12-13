param(
    [string]$HostIp = "127.0.0.1",
    [string]$Password = "cinema-dev-tls-2026"
)

$ErrorActionPreference = "Stop"

New-Item -ItemType Directory -Force -Path "certs", "cinema-client/src/main/resources/tls" | Out-Null
Remove-Item -ErrorAction SilentlyContinue "certs/cinema-server.p12", "certs/cinema-server.cer", "certs/cinema-truststore.p12", "cinema-client/src/main/resources/tls/cinema-truststore.p12"

$san = "SAN=DNS:localhost,IP:127.0.0.1"
if ($HostIp -and $HostIp -ne "127.0.0.1") {
    $san = "$san,IP:$HostIp"
}

Write-Host "Dang tao Keystore TLS cho Server ($san)..."
keytool -genkeypair `
    -alias cinema-server `
    -keyalg RSA `
    -keysize 2048 `
    -sigalg SHA256withRSA `
    -validity 3650 `
    -storetype PKCS12 `
    -keystore "certs/cinema-server.p12" `
    -storepass $Password `
    -keypass $Password `
    -dname "CN=localhost, OU=CinemaBooking, O=HAU-NetworkProgramming, L=HaNoi, C=VN" `
    -ext $san

Write-Host "Dang xuat chung chi cong khai va tao Truststore cho Client..."
keytool -exportcert `
    -alias cinema-server `
    -keystore "certs/cinema-server.p12" `
    -storepass $Password `
    -rfc `
    -file "certs/cinema-server.cer"

keytool -importcert -noprompt `
    -alias cinema-server `
    -file "certs/cinema-server.cer" `
    -storetype PKCS12 `
    -keystore "certs/cinema-truststore.p12" `
    -storepass $Password

Copy-Item "certs/cinema-truststore.p12" "cinema-client/src/main/resources/tls/cinema-truststore.p12" -Force
Write-Host "Hoan tat! Keystore: certs/cinema-server.p12 | Truststore: certs/cinema-truststore.p12 & cinema-client/src/main/resources/tls/cinema-truststore.p12"
