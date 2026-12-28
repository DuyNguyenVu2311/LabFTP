#Requires -RunAsAdministrator
# Chạy bằng PowerShell với quyền Administrator trên MÁY CHỦ (Máy A) trước khi demo 2-3 máy LAN.
# Mở cổng TCP 2121 (Control) và 2122-2140 (Data PASV) cho các máy cùng mạng LAN.
# 100.64.0.0/10 là dải địa chỉ của VPN Tailscale, để máy ở mạng khác vào được qua Internet.

$ruleName = "LabFTP Server (TCP 2121-2140)"

# Xóa luật cũ cùng tên để chạy lại nhiều lần không bị trùng
Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue | Remove-NetFirewallRule
New-NetFirewallRule -DisplayName $ruleName `
    -Direction Inbound `
    -Protocol TCP `
    -LocalPort 2121-2140 `
    -Profile Private `
    -RemoteAddress LocalSubnet, 100.64.0.0/10 `
    -Action Allow `
    -ErrorAction Stop | Out-Null
Write-Host "Da mo cong TCP 2121-2140 (mang Private, chi may cung mang LAN hoac cung VPN Tailscale)."

# Luật trên chỉ có tác dụng khi mạng là Private; ở mạng Public, Windows thường có sẵn luật chặn java.exe
foreach ($net in Get-NetConnectionProfile | Where-Object NetworkCategory -eq "Public") {
    Write-Host ""
    Write-Host "Mang '$($net.Name)' ($($net.InterfaceAlias)) dang la Public nen may khac CHUA ket noi duoc."
    Write-Host "Chi chuyen sang Private neu ban tin tuong mang nay."
    if ((Read-Host "Chuyen sang Private? (y/n)") -eq "y") {
        Set-NetConnectionProfile -InterfaceIndex $net.InterfaceIndex -NetworkCategory Private -ErrorAction Stop
        Write-Host "Da chuyen. Sau khi demo, tra lai bang lenh:"
        Write-Host "  Set-NetConnectionProfile -InterfaceIndex $($net.InterfaceIndex) -NetworkCategory Public"
    }
}

Write-Host ""
Write-Host "Sau khi bao ve do an, xoa luat nay bang lenh:"
Write-Host "  Remove-NetFirewallRule -DisplayName '$ruleName'"
