# 升级链路回归测试：桌面 JVM 直接编译运行，不需要 Android 设备、不联网。
#
#   用法：pwsh -NoProfile -File .\src\provision-app\tools\test-updater.ps1
#
# 覆盖：版本比较、清单解析、发行版按版本挑选、附件地址可信性、哈希/大小校验，
# 以及「昨天下载的旧包不能当今天的新包装回去」这一真实事故场景。
$ErrorActionPreference = 'Stop'

$appRoot = Split-Path $PSScriptRoot -Parent
$testRoot = Join-Path $PSScriptRoot 'test'
$out = Join-Path $PSScriptRoot 'build-test'

if (-not (Get-Command javac -ErrorAction SilentlyContinue)) {
    throw '找不到 javac，请安装 JDK 8+（CI 用 actions/setup-java）'
}

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null

$sources = @(
    (Join-Path $appRoot 'src/com/r1/provision/UpdaterCore.java'),
    (Join-Path $testRoot 'com/r1/provision/UpdaterCoreTest.java')
)
$sources += (Get-ChildItem (Join-Path $testRoot 'org/json') -Filter *.java | ForEach-Object { $_.FullName })

Write-Host "编译升级链路测试..." -ForegroundColor Cyan
& javac -encoding UTF-8 -source 8 -target 8 -d $out $sources 2>&1 |
    Where-Object { $_ -notmatch '已过时|deprecat|warning' } | ForEach-Object { Write-Host "  $_" }
if ($LASTEXITCODE -ne 0) { throw 'javac 失败' }

Write-Host "运行升级链路测试..." -ForegroundColor Cyan
& java -cp $out com.r1.provision.UpdaterCoreTest
if ($LASTEXITCODE -ne 0) { throw '升级链路测试失败' }

Remove-Item $out -Recurse -Force
