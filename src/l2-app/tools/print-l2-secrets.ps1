<#
.SYNOPSIS
    打印配置 L2（音箱端）发布所需的 GitHub Secrets / Variables 值。
.DESCRIPTION
    Secrets:   L2_SIGN / L2_KEYSTORE_PASSWORD / L2_KEY_PASSWORD / L2_CERT_SHA256
    Variables: L2_KEY_ALIAS
    base64 会自动复制到剪贴板。密钥从本地 r1brain.jks 读取，绝不进 git。
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jksPath = Join-Path $root 'r1brain.jks'
if (-not (Test-Path $jksPath)) { throw "缺少 $jksPath（本地 L2 签名密钥）" }

$propsFile = Join-Path $root 'signing.properties'
$storePass = 'android'; $keyPass = 'android'; $alias = 'r1brain'
if (Test-Path $propsFile) {
    foreach ($line in Get-Content $propsFile) {
        if     ($line -match '^\s*storePassword\s*=\s*(.+)$') { $storePass = $Matches[1].Trim() }
        elseif ($line -match '^\s*keyPassword\s*=\s*(.+)$')   { $keyPass   = $Matches[1].Trim() }
        elseif ($line -match '^\s*keyAlias\s*=\s*(.+)$')      { $alias     = $Matches[1].Trim() }
    }
}

$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path $jksPath).Path))
$certOut = & keytool -list -v -keystore $jksPath -storepass $storePass -alias $alias 2>&1 | Out-String
$sha = ([regex]::Match($certOut, 'SHA256:\s*([0-9A-Fa-f:]+)').Groups[1].Value) -replace ':',''
$sha = $sha.ToLower()

Write-Host ""
Write-Host "===== 复制到 GitHub Secrets / Variables（L2） =====" -ForegroundColor Cyan
Write-Host ""
Write-Host "[Secret] L2_SIGN" -ForegroundColor Yellow
Write-Host $b64
Write-Host ""
Write-Host "[Secret] L2_KEYSTORE_PASSWORD" -ForegroundColor Yellow
Write-Host $storePass
Write-Host ""
Write-Host "[Secret] L2_KEY_PASSWORD" -ForegroundColor Yellow
Write-Host $keyPass
Write-Host ""
Write-Host "[Variable] L2_KEY_ALIAS" -ForegroundColor Yellow
Write-Host $alias
Write-Host ""
Write-Host "[Secret] L2_CERT_SHA256" -ForegroundColor Yellow
Write-Host $sha
Write-Host ""
Write-Host "提示：base64 已复制到剪贴板。" -ForegroundColor Green
Set-Clipboard -Value $b64
