param(
    [switch]$Remove
)

$ErrorActionPreference = 'Stop'
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Cần chạy PowerShell bằng quyền Administrator (chuột phải > Run as administrator).'
}

$rules = @(
    @{ Name = 'Cinema Server TCP 8888 (LAN)'; Protocol = 'TCP'; Port = 8888 },
    @{ Name = 'Cinema Server UDP 8889 (LAN discovery)'; Protocol = 'UDP'; Port = 8889 }
)

foreach ($r in $rules) {
    Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue | Remove-NetFirewallRule
    if (-not $Remove) {
        New-NetFirewallRule -DisplayName $r.Name -Direction Inbound -Action Allow `
            -Protocol $r.Protocol -LocalPort $r.Port -RemoteAddress LocalSubnet -Profile Any | Out-Null
        Write-Host "Đã mở: $($r.Name)"
    } else {
        Write-Host "Đã gỡ: $($r.Name)"
    }
}
