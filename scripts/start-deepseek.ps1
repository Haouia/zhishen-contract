param([switch]$Build)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $root
if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
    throw 'Missing DEEPSEEK_API_KEY. Configure it locally; do not place the key in source files.'
}
$env:REVIEW_PROVIDER = 'http'
$env:REVIEW_EXTERNAL_ENABLED = 'true'
$env:MODEL_ENDPOINT = 'https://api.deepseek.com/chat/completions'
$env:MODEL_NAME = 'deepseek-flash'
$env:MODEL_API_KEY = $env:DEEPSEEK_API_KEY
$env:MODEL_ALLOW_LOCAL_HTTP = 'false'
if ([string]::IsNullOrWhiteSpace($env:MODEL_CONNECT_TIMEOUT)) { $env:MODEL_CONNECT_TIMEOUT = '5s' }
if ([string]::IsNullOrWhiteSpace($env:MODEL_DEADLINE)) { $env:MODEL_DEADLINE = '60s' }
if ([string]::IsNullOrWhiteSpace($env:MODEL_MAX_TOKENS)) { $env:MODEL_MAX_TOKENS = '8192' }
& (Join-Path $PSScriptRoot 'check-deepseek-config.ps1')
& (Join-Path $PSScriptRoot 'start.ps1') -Build:$Build
exit $LASTEXITCODE
