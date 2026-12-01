# 测试用 curl 包装：把 curl 风格的参数原样转交给 mock-gitee-curl.js。
# 只在 .github/scripts/test-gitee-release.ps1 里通过 GITEE_CURL_EXE 使用。
$mock = Join-Path $PSScriptRoot 'mock-gitee-curl.js'
& node $mock @args
exit $LASTEXITCODE
