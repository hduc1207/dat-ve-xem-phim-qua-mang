param(
    [switch]$NoRuntime
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = Join-Path $root 'cinema-client\target'
$jar = Join-Path $target 'cinema-client-1.0.0-SNAPSHOT.jar'
$lib = Join-Path $target 'lib'
$dist = Join-Path $root 'dist\CinemaClient'

if (-not (Test-Path $jar) -or -not (Test-Path $lib)) {
    throw "Chưa có $jar hoặc thư mục lib\. Hãy build trước: mvn -o install"
}

if (Test-Path $dist) {
    Remove-Item -Recurse -Force $dist
}
New-Item -ItemType Directory -Force (Join-Path $dist 'lib') | Out-Null
Copy-Item $jar (Join-Path $dist 'cinema-client.jar')
Copy-Item (Join-Path $lib '*.jar') (Join-Path $dist 'lib')

$javaCmd = 'java'
if (-not $NoRuntime) {
    $javaHome = $env:JAVA_HOME
    if (-not $javaHome -or -not (Test-Path (Join-Path $javaHome 'bin\jlink.exe'))) {
        throw "Không tìm thấy jlink. Đặt JAVA_HOME trỏ tới JDK 24, hoặc chạy lại với -NoRuntime."
    }
    $modules = 'java.base,java.desktop,java.logging,jdk.charsets,jdk.localedata,jdk.unsupported'
    Write-Host "Đang tạo Java thu gọn bằng jlink ($modules)..."
    $tmpRuntime = Join-Path ([IO.Path]::GetTempPath()) ("cinema-jre-" + [Guid]::NewGuid().ToString('N'))
    & (Join-Path $javaHome 'bin\jlink.exe') --add-modules $modules --strip-debug --no-header-files `
        --no-man-pages --compress zip-6 --output $tmpRuntime
    if ($LASTEXITCODE -ne 0) { throw "jlink thất bại (mã $LASTEXITCODE)" }
    Move-Item $tmpRuntime (Join-Path $dist 'runtime')
    $javaCmd = 'runtime\bin\javaw.exe'
} else {
    $javaCmd = 'javaw'
}

$bat = @"
@echo off
set "APPDIR=%~dp0"
powershell -NoProfile -Command "if (`$env:APPDIR -match '[^\u0000-\u007F]') { exit 1 }"
if errorlevel 1 (
    echo.
    echo  [LOI] Thu muc hien tai co dau tieng Viet, Java khong chay duoc:
    echo        %APPDIR%
    echo  Hay chep ca thu muc CinemaClient sang duong dan KHONG DAU, vi du C:\CinemaClient
    echo  roi bam dup Chay-Client.bat o do.
    echo.
    pause
    exit /b 1
)
cd /d "%APPDIR%"
start "" $javaCmd --enable-native-access=ALL-UNNAMED -jar cinema-client.jar %*
"@
Set-Content -Path (Join-Path $dist 'Chay-Client.bat') -Value $bat -Encoding Default

$size = (Get-ChildItem -Recurse $dist | Measure-Object -Sum Length).Sum / 1MB
Write-Host ("Đã đóng gói: {0} ({1:N1} MB)" -f $dist, $size)
Write-Host "Chép cả thư mục CinemaClient sang máy khác (USB/thư mục chia sẻ) rồi bấm đúp Chay-Client.bat."
