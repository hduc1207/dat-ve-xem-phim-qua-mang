param(
    [ValidateSet("all", "unit", "live")]
    [string]$Mode = "all",
    [string]$ServerHost = "",
    [int]$ServerPort = 0
)

$ErrorActionPreference = "Stop"

# Bat UTF-8 cho console PowerShell khi hien thi log tieng Viet tu Java/Maven
chcp 65001 | Out-Null
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot

try {
    if ($Mode -eq "all" -or $Mode -eq "unit") {
        Write-Host "============================================================" -ForegroundColor Cyan
        Write-Host " [1/2] CHAY BO KIEM THU TU DONG (mvn test - 3 MODULES)       " -ForegroundColor Cyan
        Write-Host "============================================================" -ForegroundColor Cyan
        & mvn test
        if ($LASTEXITCODE -ne 0) {
            throw "mvn test failed with exit code $LASTEXITCODE"
        }
        Write-Host "[OK] All unit and integration tests PASSED!" -ForegroundColor Green
    }

    if ($Mode -eq "all" -or $Mode -eq "live") {
        Write-Host ""
        Write-Host "============================================================" -ForegroundColor Cyan
        Write-Host " [2/2] CHAY KICH BAN E2E LIVE VAO SERVER (MUC 1 -> 10)      " -ForegroundColor Cyan
        Write-Host "============================================================" -ForegroundColor Cyan

        if ($Mode -eq "all" -and -not $ServerHost) {
            $checkPort = if ($ServerPort -gt 0) { $ServerPort } else { 8888 }
            $tcpOpen = $false
            try {
                $probe = New-Object System.Net.Sockets.TcpClient
                $iar = $probe.BeginConnect("127.0.0.1", $checkPort, $null, $null)
                if ($iar.AsyncWaitHandle.WaitOne(800, $false)) {
                    $probe.EndConnect($iar)
                    $tcpOpen = $true
                }
                $probe.Close()
            } catch {
                $tcpOpen = $false
            }

            if (-not $tcpOpen) {
                Write-Host "[INFO] Chua thay ServerApplication chay tai 127.0.0.1:$checkPort." -ForegroundColor Yellow
                Write-Host "  Hay bat ServerApplication (tren may nay hoac may LAN) roi chay:" -ForegroundColor Yellow
                Write-Host "    powershell -ExecutionPolicy Bypass -File .\scripts\run-demo-test.ps1 -Mode live" -ForegroundColor White
                exit 0
            }
        }

        & mvn -q -pl cinema-client -am compile
        if ($LASTEXITCODE -ne 0) {
            throw "cinema-client compile failed with exit code $LASTEXITCODE"
        }

        $classpath = "cinema-client/target/classes;cinema-shared/target/classes"
        $javaArgs = @(
            "-Dfile.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            "-cp", $classpath,
            "com.cinema.client.LiveDemoScript"
        )
        if ($ServerHost) {
            $javaArgs += $ServerHost
            if ($ServerPort -gt 0) {
                $javaArgs += [string]$ServerPort
            }
        }

        & java @javaArgs
        if ($LASTEXITCODE -ne 0) {
            throw "LiveDemoScript failed with exit code $LASTEXITCODE"
        }
    }
} finally {
    Pop-Location
}
