# Gitee 发行版附件同步（Gitee 免费仓库附件总配额 1GB）。
#
# 做四件事，缺一不可：
#   1. 建/复用当前 tag 的发行版；
#   2. 先清理更早发行版的附件（保留当前 + 上一版），跳过源码 zip/tar.gz；
#   3. 上传先小后大，单个附件失败不中断其余，最后统一报错；
#   4. 复核附件名/大小，并检查总容量是否逼近 1GB。
#
# 为什么必须清理：Gitee 免费仓库附件总容量 1GB、单附件 100MB。
# 旧附件被清掉后，客户端手里过期的下载地址会 404 —— 客户端侧必须能重新查清单并回退
# GitHub（见 src/provision-app/src/com/r1/provision/Updater.java）。
#
# 用法：
#   $env:GITEE_TOKEN = '...'
#   pwsh -File .github/scripts/gitee-release.ps1 -Owner huaxudong -Repo phicomm-r1 `
#     -Tag provision-v0.0.0-test -TagPrefixes provision- `
#     -ReleaseName "R1 配网助手 provision-v0.0.0-test" -Body "v0.0.0-test" `
#     -ManifestPath publish/latest-gitee.json -ManifestName latest.json `
#     -Assets publish/r1provision-v0.0.0-test.apk
#
#   -DryRun 只打印计划，不写 Gitee。

[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Owner,
    [Parameter(Mandatory)] [string] $Repo,
    [Parameter(Mandatory)] [string] $Tag,
    # 同一仓库里有 L2 与配网两条产品线：只清理同前缀的旧版本，别把另一条线的包删了。
    # 配网传 @('provision-')，L2 传 @('l2-')；不要用裸 'v'，那会把配网历史 tag 卷进来。
    [Parameter(Mandatory)] [string[]] $TagPrefixes,
    [Parameter(Mandatory)] [string] $ReleaseName,
    [string] $Body = '',
    [Parameter(Mandatory)] [string] $ManifestPath,
    [string] $ManifestName = 'latest.json',
    [string[]] $Assets = @(),
    # 保留的发行版数量（含当前版本）。2 = 当前 + 上一版。
    [int] $KeepReleases = 2,
    # Gitee 免费仓库附件总配额 1GB；留出余量，超过就报错而不是等 Gitee 拒绝写入。
    [int] $MaxTotalMB = 900,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'

$script:token = $env:GITEE_TOKEN
# 本地回归测试（mock curl）时给所有日志加 [MOCK] 前缀，避免假版本号混进发版日志被误判串版。
# 判定依据：测试脚本必然设置 GITEE_CURL_EXE 指向 mock curl；生产 CI 不设这个变量。
$script:logPrefix = if ($env:GITEE_CURL_EXE) { '[MOCK] ' } else { '' }
function Log([string] $msg) { Write-Host "$script:logPrefix$msg" }
if ([string]::IsNullOrWhiteSpace($script:token)) {
    Write-Host '::warning::未配置 GITEE_TOKEN，跳过 Gitee 镜像'
    exit 0
}

$script:api = "https://gitee.com/api/v5/repos/$Owner/$Repo"
$script:failures = New-Object System.Collections.Generic.List[string]
# 测试钩子：允许用本地 mock 替换 curl（CI 实际运行时仍是系统 curl）。
$script:curl = if ($env:GITEE_CURL_EXE) {
    $env:GITEE_CURL_EXE
} elseif ($IsWindows -or $env:OS -eq 'Windows_NT') {
    'curl.exe'
} else {
    'curl'
}

function Write-Step([string] $text) {
    Write-Host "$script:logPrefix==> $text" -ForegroundColor Cyan
}

function ApiUrl([string] $path) {
    $sep = if ($path.Contains('?')) { '&' } else { '?' }
    return "$script:api$path${sep}access_token=$script:token"
}

function Mask-Secret([string] $text) {
    if ([string]::IsNullOrEmpty($text) -or [string]::IsNullOrEmpty($script:token)) { return $text }
    return $text.Replace($script:token, '***')
}

# 用 -o 落文件 + -w 取状态码：curl 在 HTTP 4xx/5xx 时退出码仍是 0，不能只看退出码。
function Invoke-Api {
    param(
        [string] $Method,
        [string] $Path,
        [string[]] $Form = @(),
        [int] $MaxTime = 120
    )
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("gitee-" + [guid]::NewGuid().ToString('N') + '.out')
    $curlArgs = @('-sS', '--connect-timeout', '30', '--max-time', "$MaxTime",
        '-o', $tmp, '-w', '%{http_code}', '-X', $Method) + $Form + @(ApiUrl $Path)
    $codeText = (& $script:curl @curlArgs 2>&1 | Out-String).Trim()
    $curlExit = $LASTEXITCODE
    $body = if (Test-Path $tmp) { Get-Content $tmp -Raw -Encoding UTF8 } else { '' }
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    if ($curlExit -ne 0) {
        $detail = Mask-Secret ($(if ($body.Trim()) { $body.Trim() } else { $codeText }))
        throw "curl 失败（退出码 $curlExit）：$detail"
    }
    $code = 0
    [void][int]::TryParse($codeText, [ref]$code)
    if ($code -eq 0) { throw "拿不到 HTTP 状态码：$(Mask-Secret $codeText)" }
    return [pscustomobject]@{ Code = $code; Body = $body }
}

function ConvertFrom-JsonSafe([string] $text) {
    if ([string]::IsNullOrWhiteSpace($text)) { return $null }
    try { return $text | ConvertFrom-Json } catch { return $null }
}

function Get-Releases {
    $all = @()
    for ($page = 1; $page -le 5; $page++) {
        $resp = Invoke-Api GET "/releases?per_page=100&page=$page&direction=desc"
        if ($resp.Code -ne 200) { throw "拉取 Gitee 发行版失败 HTTP $($resp.Code)：$($resp.Body.Trim())" }
        $arr = @(ConvertFrom-JsonSafe $resp.Body)
        if ($arr.Count -eq 0) { break }
        $all += $arr
        if ($arr.Count -lt 100) { break }
    }
    return $all
}

function Get-Attachments([long] $releaseId) {
    $resp = Invoke-Api GET "/releases/$releaseId/attach_files?per_page=100&direction=desc"
    if ($resp.Code -eq 404) { return @() }
    if ($resp.Code -ne 200) {
        throw "拉取发行版 $releaseId 的附件失败 HTTP $($resp.Code)：$($resp.Body.Trim())"
    }
    return @(ConvertFrom-JsonSafe $resp.Body)
}

function Get-ReleaseByTag([string] $tag) {
    $resp = Invoke-Api GET "/releases/tags/$tag"
    if ($resp.Code -ne 200) { return $null }
    return ConvertFrom-JsonSafe $resp.Body
}

function Ensure-Release {
    if ($DryRun) {
        Log "  [DryRun] 将创建/复用发行版 $Tag"
        return [pscustomobject]@{ id = 0; tag_name = $Tag }
    }
    # Gitee 强制要求 Release 描述非空；GitHub 侧 Release 常无 body（如 provision-v0.1.7），
    # 直接透传空串会得到 400「发行版的描述不能为空」。空 body 时用发行版名兜底。
    $bodyText = if ([string]::IsNullOrWhiteSpace($Body)) { "$ReleaseName ($Tag)" } else { $Body }
    $resp = Invoke-Api POST '/releases' -Form @(
        '-F', "access_token=$script:token",
        '-F', "tag_name=$Tag",
        '-F', 'target_commitish=main',
        '-F', "name=$ReleaseName",
        '-F', "body=$bodyText",
        '-F', 'prerelease=false'
    )
    $created = if ($resp.Code -ge 200 -and $resp.Code -lt 300) { ConvertFrom-JsonSafe $resp.Body } else { $null }
    if ($created -and $created.id) {
        Log "  已创建发行版 $Tag (id=$($created.id))"
        return $created
    }
    $existing = Get-ReleaseByTag $Tag
    if ($existing -and $existing.id) {
        Log "  复用已有发行版 $Tag (id=$($existing.id))"
        return $existing
    }
    throw "创建/查找 Gitee 发行版 $Tag 失败：HTTP $($resp.Code) $($resp.Body.Trim())"
}

# Gitee 的「源码 zip/tar.gz」不是我们要管的产物，删除时跳过。
function Test-SourceArchive([string] $name) {
    if ([string]::IsNullOrWhiteSpace($name)) { return $false }
    $escapedRepo = [regex]::Escape($Repo)
    return $name -match "(?i)^($escapedRepo|source|src)[-_].*\.(zip|tar\.gz|tgz)$"
}

function Remove-Attachment([long] $releaseId, [long] $assetId, [string] $name) {
    if ($DryRun) {
        Log "  [DryRun] 将删除旧附件 $name (release=$releaseId, asset=$assetId)"
        return
    }
    $resp = Invoke-Api DELETE "/releases/$releaseId/attach_files/$assetId" -MaxTime 60
    if ($resp.Code -lt 200 -or $resp.Code -ge 300) {
        throw "删除附件 $name 失败 HTTP $($resp.Code)：$($resp.Body.Trim())"
    }
    Log "  已删除旧附件 $name (release=$releaseId)"
}

function Send-Attachment([long] $releaseId, [string] $path, [string] $uploadName) {
    $full = (Resolve-Path $path).Path.Replace('\', '/')
    if ($DryRun) {
        Log "  [DryRun] 将上传 $uploadName（$([math]::Round((Get-Item $path).Length / 1KB, 1)) KB）"
        return
    }
    $resp = Invoke-Api POST "/releases/$releaseId/attach_files" -MaxTime 900 -Form @(
        '-F', "access_token=$script:token",
        '-F', "file=@$full;filename=$uploadName;type=application/octet-stream"
    )
    if ($resp.Code -lt 200 -or $resp.Code -ge 300) {
        throw "上传 $uploadName 失败 HTTP $($resp.Code)：$($resp.Body.Trim())"
    }
    $asset = ConvertFrom-JsonSafe $resp.Body
    if (-not $asset -or -not $asset.browser_download_url) {
        throw "上传 $uploadName 后没有拿到下载地址：$($resp.Body.Trim())"
    }
    Log "  已上传 $uploadName -> $($asset.browser_download_url)"
}

# ---------- 1. 当前发行版 ----------

Write-Step "准备 Gitee 发行版 $Tag（$Repo）"
$release = Ensure-Release
$releaseId = [long]$release.id
if (-not $DryRun -and $releaseId -le 0) { throw '拿不到 Gitee Release id' }

# ---------- 2. 保留当前 + 上一版，清理更早的附件 ----------

Write-Step "清理更早发行版的附件（保留 $KeepReleases 个版本，跳过源码包）"
$releases = @(Get-Releases)
# 只在同一条产品线内保留：L2 发版不能清掉配网 App 的上一版，反之亦然。
$index = 0
$line = @($releases | Where-Object {
        $lineTag = [string]$_.tag_name
        $matched = $false
        foreach ($prefix in $TagPrefixes) {
            if ($lineTag.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
                $matched = $true
                break
            }
        }
        $matched
    } | ForEach-Object {
        # 按 tag 版本号排序，而不是 created_at：重建旧版时 created_at 会变新，
        # 按时间排会把真正的「上一版」挤掉。
        $verText = '0.0.0'
        if ([string]$_.tag_name -match '(\d+)\.(\d+)\.(\d+)$') {
            $verText = "$($Matches[1]).$($Matches[2]).$($Matches[3])"
        }
        $obj = $_ | Add-Member -NotePropertyName _ver -NotePropertyValue ([version]$verText) -PassThru -Force
        $obj | Add-Member -NotePropertyName _order -NotePropertyValue $index -PassThru -Force
        $index++
    })
$ordered = @($line | Sort-Object -Property @{
        Expression = { $_._ver }
        Descending = $true
    }, @{
        Expression = { try { [datetime]$_.created_at } catch { [datetime]::MinValue } }
        Descending = $true
    }, @{
        Expression = { [int]$_._order }
        Descending = $false
    })

$keep = @()
if ($releaseId -gt 0) { $keep += $releaseId }
foreach ($r in $ordered) {
    if ($keep.Count -ge $KeepReleases) { break }
    if ($r.id -and ($keep -notcontains [long]$r.id)) { $keep += [long]$r.id }
}

$pruned = 0
foreach ($r in $ordered) {
    $rid = [long]$r.id
    if ($keep -contains $rid) { continue }
    try {
        $releaseAssets = @(Get-Attachments $rid)
    } catch {
        $script:failures.Add("列附件失败（release=$rid）：$($_.Exception.Message)")
        continue
    }
    foreach ($a in $releaseAssets) {
        $name = [string]$a.name
        if (Test-SourceArchive $name) {
            Log "  保留源码包 $name"
            continue
        }
        try {
            Remove-Attachment $rid ([long]$a.id) $name
            $pruned++
        } catch {
            $script:failures.Add("删除附件 $name 失败（release=$rid）：$($_.Exception.Message)")
        }
    }
}
Log "  本轮清理附件数：$pruned（保留 release: $($keep -join ', ')）"

# ---------- 3. 收集待上传文件 ----------

$uploads = @()
if (-not (Test-Path $ManifestPath)) { throw "清单文件不存在: $ManifestPath" }
$uploads += [pscustomobject]@{ Path = $ManifestPath; Name = $ManifestName }
foreach ($a in $Assets) {
    if (-not (Test-Path $a)) { throw "待上传附件不存在: $a" }
    $uploads += [pscustomobject]@{ Path = $a; Name = (Split-Path $a -Leaf) }
}

# 同一次发版重跑时，先删同名旧附件，避免客户端拿到旧内容。
if (-not $DryRun) {
    $existing = @(Get-Attachments $releaseId)
    foreach ($u in $uploads) {
        foreach ($e in $existing) {
            if ([string]$e.name -eq $u.Name) {
                try { Remove-Attachment $releaseId ([long]$e.id) $u.Name }
                catch { $script:failures.Add("清理同名附件 $($u.Name) 失败：$($_.Exception.Message)") }
            }
        }
    }
}

# ---------- 4. 先小后大上传；单个失败继续 ----------

Write-Step "上传发行版附件（先小后大，失败继续）"
$orderedUploads = @($uploads | Sort-Object -Property @{ Expression = { (Get-Item $_.Path).Length } })
$uploaded = 0
foreach ($u in $orderedUploads) {
    try {
        Send-Attachment $releaseId $u.Path $u.Name
        $uploaded++
    } catch {
        $script:failures.Add("上传 $($u.Name) 失败：$($_.Exception.Message)")
    }
}
Log "  上传成功 $uploaded / $($uploads.Count)"

# ---------- 5. 复核附件与配额 ----------

if (-not $DryRun) {
    Write-Step '复核 Gitee 附件与总容量'
    $final = @(Get-Attachments $releaseId)
    foreach ($u in $uploads) {
        $hit = @($final | Where-Object { [string]$_.name -eq $u.Name })
        if ($hit.Count -ne 1) {
            # 0 = 上传失败/被删；>1 = 重跑留下同名重复。两种都不允许发版。
            $script:failures.Add("复核失败：发行版 $Tag 上 $($u.Name) 期望 1 份，实际 $($hit.Count) 份")
            continue
        }
        $expected = (Get-Item $u.Path).Length
        $actual = [long]$hit[0].size
        if ($actual -gt 0 -and $actual -ne $expected) {
            $script:failures.Add("复核失败：$($u.Name) 大小 $actual != 本地 $expected")
        }
        $downloadUrl = [string]$hit[0].browser_download_url
        if (-not $downloadUrl.StartsWith('https://gitee.com/')) {
            $script:failures.Add("复核失败：$($u.Name) 下载地址不可用：$downloadUrl")
        }
    }

    $totalBytes = [int64]0
    $after = @(Get-Releases)
    foreach ($r in $after) {
        $rid = [long]$r.id
        $releaseAssets = @()
        if ($null -ne $r.assets) { $releaseAssets = @($r.assets) }
        else {
            try { $releaseAssets = @(Get-Attachments $rid) } catch { continue }
        }
        foreach ($a in $releaseAssets) { $totalBytes += [int64]$a.size }
    }
    $totalMB = [math]::Round($totalBytes / 1MB, 1)
    Log "  Gitee 附件总容量：$totalMB MB（上限 $MaxTotalMB MB）"
    if ($totalBytes -gt [int64]$MaxTotalMB * 1MB) {
        $script:failures.Add("Gitee 附件总容量 $totalMB MB 超过 $MaxTotalMB MB，请减少保留版本或清理旧附件")
    } elseif ($totalBytes -gt [int64]$MaxTotalMB * 0.9 * 1MB) {
        Write-Host "::warning::Gitee 附件总容量已接近上限（$totalMB MB / $MaxTotalMB MB）"
    }
}

# ---------- 6. 统一报错 ----------

if ($script:failures.Count -gt 0) {
    $lines = $script:failures | ForEach-Object { "  - $_" }
    Write-Host "::error::Gitee 附件同步失败，版本 $Tag 的发行版不完整"
    throw ("Gitee 发布未完全成功（GitHub Release 不受影响）：`n" + ($lines -join "`n"))
}

Write-Step "Gitee 同步完成：$Tag"
