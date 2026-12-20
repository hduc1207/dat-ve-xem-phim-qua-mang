param(
    [switch]$Headless
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'cinema-server\target\cinema-server-1.0.0-SNAPSHOT.jar'
if (-not (Test-Path $jar)) {
    throw "Chưa có $jar. Hãy build trước: mvn -o install"
}

$java = 'java'
if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $java = Join-Path $env:JAVA_HOME 'bin\java.exe'
}

Write-Host 'Địa chỉ IPv4 của máy này (Client gõ một trong các IP cùng mạng, cổng 8888):'
Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
    ForEach-Object { Write-Host ("  {0,-15} ({1})" -f $_.IPAddress, $_.InterfaceAlias) }

Set-Location $root
$javaArgs = @('--enable-native-access=ALL-UNNAMED', '-jar', 'cinema-server\target\cinema-server-1.0.0-SNAPSHOT.jar')
if ($Headless) { $javaArgs += '--headless' }
& $java @javaArgs
