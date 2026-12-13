$ErrorActionPreference = 'Stop'

function Read-EnvFile([string] $Path) {
    if (-not (Test-Path $Path)) { return }
    foreach ($line in Get-Content $Path) {
        $text = $line.Trim()
        if (-not $text -or $text.StartsWith('#')) { continue }
        if ($text -match '^(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $name = $Matches[1]
            $value = $Matches[2].Trim()
            if (($value.StartsWith("'") -and $value.EndsWith("'")) -or
                ($value.StartsWith('"') -and $value.EndsWith('"'))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
            [Environment]::SetEnvironmentVariable($name, $value, 'Process')
        }
    }
}

Read-EnvFile $env:GITEE_ENV_FILE
if (-not $env:GH_TOKEN -and $env:GH_TOKEN_FILE -and (Test-Path $env:GH_TOKEN_FILE)) {
    $env:GH_TOKEN = (Get-Content $env:GH_TOKEN_FILE -Raw).Trim()
}

$tag = $env:CI_COMMIT_TAG
if (-not $tag) { $tag = $env:tag }
if (-not $tag) { $tag = $env:deploy_tag }
if (-not $tag) { $tag = $env:DEPLOY_TAG }
if (-not $tag) { throw '没有收到 tag，拒绝执行 Gitee Release 同步' }

$repo = if ($env:CI_REPO) { $env:CI_REPO } else { 'soldier-cv/phicomm-r1' }
$owner = if ($env:GITEE_OWNER) { $env:GITEE_OWNER } else { 'huaxudong' }
$giteeRepo = 'phicomm-r1'
if (-not $env:GITEE_TOKEN) { throw 'GITEE_TOKEN 未配置，拒绝执行 Gitee Release 同步' }
if (-not $env:GH_TOKEN) { throw 'GH_TOKEN 未配置，无法读取 GitHub Release 附件' }

if ($tag.StartsWith('provision-', [StringComparison]::OrdinalIgnoreCase)) {
    $prefix = 'provision-'
    $manifestName = 'latest.json'
    $apkPrefix = 'r1provision-'
    $releaseName = "R1 配网助手 $tag"
} elseif ($tag.StartsWith('l2-', [StringComparison]::OrdinalIgnoreCase)) {
    $prefix = 'l2-'
    $manifestName = 'latest-l2.json'
    $apkPrefix = 'r1brain-'
    $releaseName = "R1 音箱端 L2 $tag"
} else {
    Write-Host "跳过未归属产品线的 tag: $tag"
    exit 0
}

$headers = @{
    Authorization = "Bearer $($env:GH_TOKEN)"
    Accept = 'application/vnd.github+json'
    'User-Agent' = 'phicomm-r1-woodpecker-sync'
}
$releaseUrl = "https://api.github.com/repos/$repo/releases/tags/$([uri]::EscapeDataString($tag))"
$waitSeconds = if ($env:GITEE_WAIT_ASSETS_SECONDS) { [int]$env:GITEE_WAIT_ASSETS_SECONDS } else { 3600 }
$deadline = [DateTime]::UtcNow.AddSeconds($waitSeconds)
$release = $null
$manifestAsset = @()
$apkAssets = @()
while ($true) {
    try {
        $release = Invoke-RestMethod -Uri $releaseUrl -Headers $headers -TimeoutSec 60
    } catch {
        if ($_.Exception.Response -and $_.Exception.Response.StatusCode.value__ -eq 404) {
            Write-Host "GitHub 没有 $tag 对应的 Release，跳过同步（不是故障）"
            exit 0
        }
        if ([DateTime]::UtcNow -ge $deadline) { throw }
        Start-Sleep -Seconds 15
        continue
    }

    $assets = @($release.assets | Where-Object {
        $_.name -eq $manifestName -or $_.name.StartsWith($apkPrefix, [StringComparison]::OrdinalIgnoreCase)
    })
    $manifestAsset = @($assets | Where-Object { $_.name -eq $manifestName -and [int64]$_.size -gt 0 })
    $apkAssets = @($assets | Where-Object {
        $_.name.StartsWith($apkPrefix, [StringComparison]::OrdinalIgnoreCase) -and [int64]$_.size -gt 0
    })
    if ($manifestAsset.Count -eq 1 -and $apkAssets.Count -eq 1) { break }
    if ([DateTime]::UtcNow -ge $deadline) {
        throw "$tag 在 $waitSeconds 秒内没有准备好唯一的 $manifestName 与 APK 附件"
    }
    Write-Host "$tag 的 GitHub 附件尚未全部就绪，15 秒后重试"
    Start-Sleep -Seconds 15
}

$tmp = Join-Path ([IO.Path]::GetTempPath()) ("phicomm-r1-gitee-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmp | Out-Null
try {
    $downloaded = @()
    foreach ($asset in @($manifestAsset) + @($apkAssets)) {
        $path = Join-Path $tmp $asset.name
        Invoke-WebRequest -Uri $asset.browser_download_url -Headers $headers -OutFile $path -TimeoutSec 900
        if (-not (Test-Path $path) -or (Get-Item $path).Length -le 0) {
            throw "GitHub 附件下载后为空: $($asset.name)"
        }
        $downloaded += $path
    }

    $manifestPath = Join-Path $tmp $manifestName
    $apkPath = Join-Path $tmp $apkAssets[0].name
    # 保留版本数从 gitee.env 读取（Read-EnvFile 已加载），默认 5；非法值回落 5，避免误清历史
    $keep = 5
    if ($env:GITEE_KEEP_RELEASES -match '^\d+$' -and [int]$env:GITEE_KEEP_RELEASES -gt 0) {
        $keep = [int]$env:GITEE_KEEP_RELEASES
    } else {
        Write-Host "GITEE_KEEP_RELEASES 未配置或非法（值='$env:GITEE_KEEP_RELEASES'），使用默认 5"
    }
    Write-Host "本产品线（前缀 $prefix）保留最近 $keep 个版本"
    & (Join-Path $PSScriptRoot '../github/scripts/gitee-release.ps1') `
        -Owner $owner -Repo $giteeRepo -Tag $tag -TagPrefixes $prefix `
        -ReleaseName $releaseName -Body ([string]$release.body) `
        -ManifestPath $manifestPath -ManifestName $manifestName `
        -Assets $apkPath -KeepReleases $keep
    if ($LASTEXITCODE -ne 0) { throw "仓库内 Gitee Release 脚本失败，退出码 $LASTEXITCODE" }
} finally {
    Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}
