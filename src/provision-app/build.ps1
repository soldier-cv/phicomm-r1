<#
.SYNOPSIS
    编译 + 签名 R1 配网助手（独立手机端 APK），不依赖 Gradle。
.DESCRIPTION
    流水线：aapt2(compile/link 生成 R.java) → javac → d8 → 塞 classes.dex → zipalign → apksigner
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$bt  = "$sdk\build-tools\36.0.0"
$jar = "$sdk\platforms\android-36\android.jar"
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent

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
$ks = Join-Path $root "provision.jks"
if (-not (Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -alias r1provision -keyalg RSA -keysize 2048 `
        -validity 10000 -storepass android -keypass android -dname "CN=r1provision, O=r1" 2>&1 |
        Select-Object -First 1 | ForEach-Object { Write-Host "  $_" }
}
$apk = Join-Path $out "r1provision.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --min-sdk-version 22 --out $apk "$out\aligned.apk"
if (-not (Test-Path $apk)) { throw "签名失败" }

$size = [math]::Round((Get-Item $apk).Length / 1KB, 1)
Write-Host ""
Write-Host "产物: $apk  ($size KB)" -ForegroundColor Green

$distApps = Join-Path $repoRoot "一键安装包\apps"
if (Test-Path (Join-Path $repoRoot "一键安装包")) {
    New-Item -ItemType Directory -Force -Path $distApps | Out-Null
    Copy-Item $apk (Join-Path $distApps "r1provision.apk") -Force
    Write-Host "已同步至一键安装包: $distApps\r1provision.apk" -ForegroundColor Cyan
}
