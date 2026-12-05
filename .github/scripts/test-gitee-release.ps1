# Gitee 发布脚本的本地回归测试（不连 Gitee、不需要令牌）。
#
#   pwsh -NoProfile -File .github/scripts/test-gitee-release.ps1
#
# 用 mock curl 模拟 Gitee 发行版 API，验证：
#   - 同产品线只保留当前 + 上一版，另一条产品线（L2）不受影响；
#   - 源码 zip 不删；
#   - 上传先小后大（latest.json 在 APK 前）；
#   - 附件名/大小复核通过；
#   - 重跑同一 tag 不会留下同名重复附件。
$ErrorActionPreference = 'Stop'

$here = $PSScriptRoot
$releaseScript = Join-Path $here 'gitee-release.ps1'

$work = Join-Path ([System.IO.Path]::GetTempPath()) ('gitee-release-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $work | Out-Null

$checks = 0
function Assert([bool] $ok, [string] $what) {
    $script:checks++
    if (-not $ok) { throw "FAIL: $what" }
}

function Write-Bytes([string] $path, [int] $bytes) {
    $buf = New-Object byte[] $bytes
    for ($i = 0; $i -lt $bytes; $i++) { $buf[$i] = [byte](($i * 17) % 251) }
    [System.IO.File]::WriteAllBytes($path, $buf)
}

try {
    $manifest = Join-Path $work 'latest-gitee.json'
    $apk = Join-Path $work 'r1provision-v0.0.0-test.apk'
    Set-Content -Path $manifest -Value '{"version":"0.0.0-test"}' -Encoding UTF8 -NoNewline
    Write-Bytes $apk 20000

    # 初始状态：两条产品线交错，并带一个源码 zip。
    $state = [ordered]@{
        calls    = @()
        releases = @(
            [ordered]@{
                id = 90; tag_name = 'provision-v0.3.0'; created_at = '2026-11-20T00:00:00Z'; prerelease = $false
                assets = @(
                    [ordered]@{ id = 901; name = 'latest.json'; size = 20; browser_download_url = 'https://gitee.com/example/repo/releases/download/provision-v0.3.0/latest.json' },
                    [ordered]@{ id = 902; name = 'r1provision-v0.3.0.apk'; size = 19000; browser_download_url = 'https://gitee.com/example/repo/releases/download/provision-v0.3.0/r1provision-v0.3.0.apk' }
                )
            },
            [ordered]@{
                id = 80; tag_name = 'provision-v0.2.0'; created_at = '2026-11-29T00:00:00Z'; prerelease = $false
                assets = @(
                    [ordered]@{ id = 801; name = 'latest.json'; size = 20; browser_download_url = 'https://gitee.com/example/repo/releases/download/provision-v0.2.0/latest.json' },
                    [ordered]@{ id = 802; name = 'r1provision-v0.2.0.apk'; size = 18000; browser_download_url = 'https://gitee.com/example/repo/releases/download/provision-v0.2.0/r1provision-v0.2.0.apk' },
                    [ordered]@{ id = 803; name = 'example-repo-v0.2.0.zip'; size = 500; browser_download_url = 'https://gitee.com/example/repo/archive/provision-v0.2.0.zip' }
                )
            },
            [ordered]@{
                id = 70; tag_name = 'l2-v0.5.0'; created_at = '2026-11-28T00:00:00Z'; prerelease = $false
                assets = @(
                    [ordered]@{ id = 701; name = 'r1brain-v0.5.0.apk'; size = 260000; browser_download_url = 'https://gitee.com/example/repo/releases/download/l2-v0.5.0/r1brain-v0.5.0.apk' }
                )
            },
            [ordered]@{
                id = 65; tag_name = 'v0.5.1'; created_at = '2026-11-26T00:00:00Z'; prerelease = $false
                assets = @(
                    [ordered]@{ id = 651; name = 'r1brain-v0.5.1.apk'; size = 250000; browser_download_url = 'https://gitee.com/example/repo/releases/download/v0.5.1/r1brain-v0.5.1.apk' }
                )
            },
            [ordered]@{
                id = 60; tag_name = 'provision-v0.1.0'; created_at = '2026-11-27T00:00:00Z'; prerelease = $false
                assets = @(
                    [ordered]@{ id = 601; name = 'r1provision-v0.1.0.apk'; size = 17000; browser_download_url = 'https://gitee.com/example/repo/releases/download/provision-v0.1.0/r1provision-v0.1.0.apk' }
                )
            }
        )
    }
    $statePath = Join-Path $work 'state.json'
    $state | ConvertTo-Json -Depth 8 | Set-Content -Path $statePath -Encoding UTF8

    $curlMock = Join-Path $here 'test/curl-mock.ps1'

    $env:GITEE_TOKEN = 'unit-test-placeholder'
    $env:GITEE_CURL_EXE = $curlMock
    $env:MOCK_GITEE_STATE = $statePath

    $releaseArgs = @{
        Owner        = 'example'
        Repo         = 'example-repo'
        Tag          = 'provision-v0.0.0-test'
        TagPrefixes  = @('provision-')
        ReleaseName  = 'R1 配网助手 provision-v0.0.0-test'
        Body         = 'v0.0.0-test'
        ManifestPath = $manifest
        ManifestName = 'latest.json'
        Assets       = @($apk)
    }
    & $releaseScript @releaseArgs

    function Read-State { Get-Content $statePath -Raw -Encoding UTF8 | ConvertFrom-Json }
    function Release($s, [string] $tag) {
        $hit = @($s.releases | Where-Object { $_.tag_name -eq $tag })
        if ($hit.Count -eq 0) { throw "state 里没有发行版: $tag" }
        return $hit[0]
    }

    $s = Read-State
    $current = Release $s 'provision-v0.0.0-test'
    Assert ($null -ne $current) '创建了当前发行版'
    Assert (@($current.assets).Count -eq 2) '当前发行版有 2 个附件'
    Assert (@($current.assets | Where-Object { $_.name -eq 'latest.json' }).Count -eq 1) '当前发行版含 latest.json'
    Assert (@($current.assets | Where-Object { $_.name -eq 'r1provision-v0.0.0-test.apk' }).Count -eq 1) '当前发行版含 APK'
    Assert ((@($current.assets | Where-Object { $_.name -eq 'r1provision-v0.0.0-test.apk' })[0].size) -eq 20000) 'APK 大小复核通过'

    # 版本排序验证：v0.2.0 的 created_at 比 v0.3.0 新，但「上一版」必须按版本号算。
    $previous = Release $s 'provision-v0.3.0'
    Assert (@($previous.assets).Count -eq 2) '上一版按版本号保留（不被 created_at 顶掉）'

    $old = Release $s 'provision-v0.2.0'
    Assert (@($old.assets).Count -eq 1) '更早版本的普通附件已清理'
    Assert (@($old.assets)[0].name -eq 'example-repo-v0.2.0.zip') '源码 zip 不删'

    $oldest = Release $s 'provision-v0.1.0'
    Assert (@($oldest.assets).Count -eq 0) '最旧版本附件清空'

    $l2 = Release $s 'l2-v0.5.0'
    Assert (@($l2.assets).Count -eq 1) 'L2 发版的附件不受配网清理影响'

    $posts = @($s.calls | Where-Object { $_.method -eq 'POST' -and $_.path -like '*/attach_files' })
    Assert ($posts.Count -eq 2) '本次上传 2 个附件'
    $firstFile = @($posts[0].forms | Where-Object { $_ -like 'file=*' })[0]
    $secondFile = @($posts[1].forms | Where-Object { $_ -like 'file=*' })[0]
    Assert ($firstFile -like '*filename=latest.json*') '先上传小文件 latest.json'
    Assert ($secondFile -like '*filename=r1provision-v0.0.0-test.apk*') '后上传大文件 APK'

    # 重跑同一 tag：不能留下同名重复附件。
    & $releaseScript @releaseArgs
    $s2 = Read-State
    $current2 = Release $s2 'provision-v0.0.0-test'
    Assert (@($current2.assets).Count -eq 2) '重跑后仍是 2 个附件（无同名重复）'
    Assert (@($s2.releases).Count -eq 6) '重跑没有重复创建发行版'

    # L2 早期用过裸 v0.x tag：清理策略要把它们算进 L2 产品线，但别动配网发行版。
    $l2Manifest = Join-Path $work 'latest-l2-gitee.json'
    Set-Content -Path $l2Manifest -Value '{"version":"0.6.0-test"}' -Encoding UTF8 -NoNewline
    $l2Apk = Join-Path $work 'r1brain-v0.6.0.apk'
    Write-Bytes $l2Apk 30000
    $l2Args = @{
        Owner        = 'example'
        Repo         = 'example-repo'
        Tag          = 'l2-v0.6.0'
        TagPrefixes  = @('l2-')
        ReleaseName  = 'R1 音箱端 L2 l2-v0.6.0'
        Body         = 'v0.6.0'
        ManifestPath = $l2Manifest
        ManifestName = 'latest-l2.json'
        Assets       = @($l2Apk)
    }
    & $releaseScript @l2Args
    $s3 = Read-State
    Assert (@((Release $s3 'l2-v0.6.0').assets).Count -eq 2) 'L2 当前版本附件上传成功'
    Assert (@((Release $s3 'l2-v0.5.0').assets).Count -eq 1) 'L2 上一版附件保留'
    Assert (@((Release $s3 'v0.5.1').assets).Count -eq 1) '裸 v0.x tag 不属于 L2 线，不被清理'
    Assert (@((Release $s3 'provision-v0.0.0-test').assets).Count -eq 2) 'L2 发版不影响配网发行版'

    # 上传失败必须让脚本失败（去掉 continue-on-error 后 CI 步骤才会变红）。
    $failState = Join-Path $work 'fail-state.json'
    '{"calls":[],"releases":[]}' | Set-Content -Path $failState -Encoding UTF8
    $env:MOCK_GITEE_STATE = $failState
    $env:MOCK_FAIL_UPLOAD = 'latest.json'
    $failed = $false
    try {
        & $releaseScript @releaseArgs
    } catch {
        $failed = $true
    }
    Assert $failed '附件上传失败时脚本必须报错（让 CI 变红）'
    Remove-Item Env:MOCK_FAIL_UPLOAD -ErrorAction SilentlyContinue

    Write-Host "[MOCK] test-gitee-release: OK ($checks checks)" -ForegroundColor Green
}
finally {
    Remove-Item Env:GITEE_TOKEN -ErrorAction SilentlyContinue
    Remove-Item Env:GITEE_CURL_EXE -ErrorAction SilentlyContinue
    Remove-Item Env:MOCK_GITEE_STATE -ErrorAction SilentlyContinue
    Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
}
