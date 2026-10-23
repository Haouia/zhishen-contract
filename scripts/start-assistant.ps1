param([switch]$Build)
$ErrorActionPreference='Stop'
$required=@('DB_URL','DB_USER','DB_PASSWORD','APP_PILOT_CLIENT_ID','APP_PILOT_ADMIN_USERNAME','APP_PILOT_ADMIN_PASSWORD','APP_PILOT_REVIEW_APPROVAL_FILE','APP_PILOT_REVIEW_APPROVAL_SHA256','APP_AI_VALIDATION_FILE','APP_AI_VALIDATION_SHA256','APP_PILOT_MODEL_JOURNAL','APP_PILOT_DELETION_JOURNAL','APP_PUBLIC_ORIGIN','MODEL_INPUT_PRICE_PER_MILLION','MODEL_OUTPUT_PRICE_PER_MILLION')
foreach($name in $required){if([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))){throw ('Missing required assistant setting: '+$name)}}
if(-not $env:APP_PUBLIC_ORIGIN.StartsWith('https://')){throw 'A configured HTTPS proxy is required'}
foreach($pair in @(@('APP_PILOT_REVIEW_APPROVAL_FILE','APP_PILOT_REVIEW_APPROVAL_SHA256'),@('APP_AI_VALIDATION_FILE','APP_AI_VALIDATION_SHA256'))){
    $file=[Environment]::GetEnvironmentVariable($pair[0])
    if(-not [IO.Path]::IsPathRooted($file) -or (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant() -cne [Environment]::GetEnvironmentVariable($pair[1])){throw ('Pinned approval mismatch: '+$pair[0])}
}
$env:APP_PILOT_ENABLED='true'
$env:APP_PILOT_REVIEW_ENABLED='true'
$env:APP_PILOT_CONTRACT_CATEGORY='技术服务'
$env:DEMO_ENABLED='false'
$env:SESSION_SECURE='true'
$env:MODEL_COST_ENABLED='true'
& (Join-Path $PSScriptRoot 'start-deepseek.ps1') -Build:$Build
exit $LASTEXITCODE
