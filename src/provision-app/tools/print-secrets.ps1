<#
.SYNOPSIS
    打印配置到 GitHub 所需的 Secrets / Variables 值（从本地签名文件读取，密钥不进 git）。
.DESCRIPTION
    在 GitHub 仓库 Settings → Secrets and variables → Actions 里按下表填写：
      Secrets:   R1_SIGN / PROVISION_KEYSTORE_PASSWORD /
                 PROVISION_KEY_PASSWORD / PROVISION_CERT_SHA256
      Variables: PROVISION_KEY_ALIAS
    可选 Secrets: GITEE_TOKEN（Gitee 私人令牌，配了才同步镜像）
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent

$propsPath = Join-Path $root 'signing.properties'
$jksPath   = Join-Path $root 'provision.jks'
$b64Path   = Join-Path $root 'signing.b64'

if (-not (Test-Path $propsPath)) { throw "缺少 $propsPath（本地签名配置，已被 .gitignore）" }
if (-not (Test-Path $jksPath))   { throw "缺少 $jksPath" }

$props = @{}
foreach ($line in Get-Content $propsPath) {
    if ($line -match '^\s*([^=]+?)\s*=\s*(.*)$') { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
}
$storePass = $props['storePassword']
$keyPass   = if ($props['keyPassword']) { $props['keyPassword'] } else { $storePass }
$alias     = if ($props['keyAlias']) { $props['keyAlias'] } else { 'r1provision' }
$storeFile = $props['storeFile']

# base64 以磁盘上实际存在的 jks 为准，避免与 signing.b64 过期不一致
$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path $jksPath).Path))

# 证书 SHA-256（去掉冒号，转小写，便于和 apksigner 输出比对）
$certOut = & keytool -list -v -keystore $jksPath -storepass $storePass -alias $alias 2>&1 | Out-String
$sha = ([regex]::Match($certOut, 'SHA256:\s*([0-9A-Fa-f:]+)').Groups[1].Value) -replace ':',''
$sha = $sha.ToLower()

Write-Host ""
Write-Host "===== 复制到 GitHub Secrets / Variables =====" -ForegroundColor Cyan
Write-Host ""
Write-Host "[Secret] R1_SIGN" -ForegroundColor Yellow
Write-Host $b64
Write-Host ""
Write-Host "[Secret] PROVISION_KEYSTORE_PASSWORD" -ForegroundColor Yellow
Write-Host $storePass
Write-Host ""
Write-Host "[Secret] PROVISION_KEY_PASSWORD" -ForegroundColor Yellow
Write-Host $keyPass
Write-Host ""
Write-Host "[Variable] PROVISION_KEY_ALIAS" -ForegroundColor Yellow
Write-Host $alias
Write-Host ""
Write-Host "[Secret] PROVISION_CERT_SHA256" -ForegroundColor Yellow
Write-Host $sha
Write-Host ""
Write-Host "[可选 Secret] GITEE_TOKEN —— 你自己的 Gitee 私人令牌（不在此打印）" -ForegroundColor DarkGray
Write-Host ""
Write-Host "提示：base64 已同时复制到剪贴板。" -ForegroundColor Green
Set-Clipboard -Value $b64
