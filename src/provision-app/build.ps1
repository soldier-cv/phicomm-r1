<#
.SYNOPSIS
    编译 + 签名 R1 配网助手（独立手机端 APK），不依赖 Gradle。
.DESCRIPTION
    流水线：aapt2(compile/link 生成 R.java) → javac → d8 → 塞 classes.dex → zipalign → apksigner
#>
[CmdletBinding()]
param(
    # 语义化版本号（如 0.2.0）。不传则读 manifest 里现有的 versionName。
    [string]$Version,
    # 可选签名密钥路径；CI 用临时落盘的 release 签名密钥。默认读本地 signing.properties。
    [string]$Keystore,
    [string]$StorePass,
    [string]$KeyAlias,
    [string]$KeyPass,
    # 跳过同步到一键安装包（CI 用）
    [switch]$NoDist
)

$ErrorActionPreference = 'Stop'

# SDK 路径：CI 用 ANDROID_SDK_ROOT / ANDROID_HOME，本地用 LOCALAPPDATA\Android\Sdk
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
       elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME }
       else { "$env:LOCALAPPDATA\Android\Sdk" }
if (-not (Test-Path $sdk)) { throw "找不到 Android SDK: $sdk（设 ANDROID_SDK_ROOT）" }

# build-tools：优先 36.0.0，否则取目录里最高版本
$btRoot = Join-Path $sdk "build-tools"
$bt = Join-Path $btRoot "36.0.0"
if (-not (Test-Path $bt)) {
    $cand = Get-ChildItem $btRoot -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [version]($_.Name -replace '[^0-9.].*$','') } -ErrorAction SilentlyContinue |
        Select-Object -Last 1
    if ($cand) { $bt = $cand.FullName } else { throw "找不到 build-tools: $btRoot" }
}
# android.jar：优先 android-36，否则最高 platform
$jar = Join-Path $sdk "platforms\android-36\android.jar"
if (-not (Test-Path $jar)) {
    $plat = Get-ChildItem (Join-Path $sdk "platforms") -Directory -ErrorAction SilentlyContinue |
        Sort-Object { [int]($_.Name -replace '[^0-9]','') } -ErrorAction SilentlyContinue |
        Select-Object -Last 1
    if ($plat) { $jar = Join-Path $plat.FullName "android.jar" } else { throw "找不到 android.jar" }
}
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
Write-Host "SDK: $sdk" -ForegroundColor DarkGray
Write-Host "build-tools: $bt" -ForegroundColor DarkGray

# 版本号：优先参数，其次 manifest 的 versionName
$manifestPath = Join-Path $PSScriptRoot "AndroidManifest.xml"
$manifestText = Get-Content $manifestPath -Raw -Encoding UTF8
if (-not $Version) {
    if ($manifestText -match 'android:versionName="([^"]+)"') { $Version = $Matches[1] } else { $Version = '0.1.0' }
}
if ($Version -notmatch '^(\d+)\.(\d+)\.(\d+)$') {
    throw "版本号必须是 <major>.<minor>.<patch>：$Version"
}
# versionCode = major*10000 + minor*100 + patch（单调递增，保证覆盖安装）
$versionCode = ([int]$Matches[1] * 10000) + ([int]$Matches[2] * 100) + [int]$Matches[3]
Write-Host "构建版本: $Version (versionCode=$versionCode)" -ForegroundColor Cyan

foreach ($p in @("$bt\d8.bat", "$bt\aapt2.exe", "$bt\zipalign.exe", "$bt\apksigner.bat", $jar)) {
    if (-not (Test-Path $p)) { throw "缺少构建工具: $p" }
}

$root = $PSScriptRoot
$out  = Join-Path $root "build"
$cls  = Join-Path $out "classes"
$gen  = Join-Path $out "gen"
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $cls | Out-Null
New-Item -ItemType Directory -Force -Path $gen | Out-Null

Write-Host "[1/6] aapt2 compile resources" -ForegroundColor Cyan
$resZip = Join-Path $out "res.zip"
& "$bt\aapt2.exe" compile --dir (Join-Path $root "res") -o $resZip 2>&1 | ForEach-Object { Write-Host "  $_" }
if (-not (Test-Path $resZip)) { throw "aapt2 compile 失败" }

Write-Host "[2/6] aapt2 link（生成 R.java + base.apk）" -ForegroundColor Cyan
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $jar -R $resZip `
    --auto-add-overlay `
    --manifest (Join-Path $root "AndroidManifest.xml") `
    --java $gen `
    --version-code $versionCode --version-name $Version --replace-version `
    --min-sdk-version 22 --target-sdk-version 28 2>&1 | ForEach-Object { Write-Host "  $_" }
if (-not (Test-Path "$out\base.apk")) { throw "aapt2 link 失败" }

Write-Host "[3/6] javac" -ForegroundColor Cyan
$sources = @(Get-ChildItem -Path (Join-Path $root "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$sources += (Get-ChildItem -Path $gen -Recurse -Filter R.java | ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $jar -d $cls $sources 2>&1 |
    Where-Object { $_ -notmatch '已过时|deprecat|warning' } | ForEach-Object { Write-Host "  $_" }
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "[4/6] d8 -> classes.dex" -ForegroundColor Cyan
$classJar = Join-Path $out "classes.jar"
& jar --create --file $classJar -C $cls . 2>&1 | ForEach-Object { Write-Host "  $_" }
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $classJar)) { throw "jar 打包 class 失败" }
& "$bt\d8.bat" --min-api 22 --lib $jar --output $out $classJar 2>&1 | ForEach-Object { Write-Host "  $_" }
if (-not (Test-Path "$out\classes.dex")) { throw "d8 没产出 classes.dex" }

Write-Host "[5/6] 塞入 classes.dex + zipalign" -ForegroundColor Cyan
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$out\base.apk", 'Update')
$entry = $zip.GetEntry("classes.dex")
if ($entry) { $entry.Delete() }
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\classes.dex", "classes.dex") | Out-Null
$zip.Dispose()
& "$bt\zipalign.exe" -f 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "[6/6] 签名" -ForegroundColor Cyan
# 读取本地固定签名配置 signing.properties（gitignored）。签名必须稳定：
# 换签名密钥 = 已装用户无法覆盖升级（INSTALL_FAILED_UPDATE_INCOMPATIBLE）。
$propsFile = Join-Path $root "signing.properties"
$pFile = $null; $pStore = $null; $pAlias = $null; $pKey = $null
if (Test-Path $propsFile) {
    foreach ($line in Get-Content $propsFile) {
        if     ($line -match '^\s*storeFile\s*=\s*(.+)$')     { $pFile  = $Matches[1].Trim() }
        elseif ($line -match '^\s*storePassword\s*=\s*(.+)$') { $pStore = $Matches[1].Trim() }
        elseif ($line -match '^\s*keyAlias\s*=\s*(.+)$')      { $pAlias = $Matches[1].Trim() }
        elseif ($line -match '^\s*keyPassword\s*=\s*(.+)$')   { $pKey   = $Matches[1].Trim() }
    }
}
$ks = if ($Keystore) { $Keystore } elseif ($pFile) { Join-Path $root $pFile } else { Join-Path $root "provision.jks" }
if (-not $StorePass) { $StorePass = if ($pStore) { $pStore } else { 'android' } }
if (-not $KeyAlias)  { $KeyAlias  = if ($pAlias) { $pAlias } else { 'r1provision' } }
if (-not $KeyPass)   { $KeyPass   = if ($pKey)   { $pKey }   else { 'android' } }
if (-not (Test-Path $ks)) {
    throw "缺少签名密钥: $ks。本地请放置 signing.properties + provision.jks；CI 由 Secrets 恢复。"
}
$apk = Join-Path $out "r1provision.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-pass "pass:$StorePass" --ks-key-alias $KeyAlias `
    --key-pass "pass:$KeyPass" --min-sdk-version 22 --out $apk "$out\aligned.apk"
if (-not (Test-Path $apk)) { throw "签名失败" }

$size = [math]::Round((Get-Item $apk).Length / 1KB, 1)
Write-Host ""
Write-Host "产物: $apk  ($size KB)  v$Version" -ForegroundColor Green

# 输出给 CI 读取的版本号
Write-Output "VERSION=$Version"
Write-Output "VERSION_CODE=$versionCode"

if (-not $NoDist) {
    $distApps = Join-Path $repoRoot "一键安装包\apps"
    if (Test-Path (Join-Path $repoRoot "一键安装包")) {
        New-Item -ItemType Directory -Force -Path $distApps | Out-Null
        Copy-Item $apk (Join-Path $distApps "r1provision.apk") -Force
        Write-Host "已同步至一键安装包: $distApps\r1provision.apk" -ForegroundColor Cyan
    }
}
