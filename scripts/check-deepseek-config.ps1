param()
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
    throw 'Missing DEEPSEEK_API_KEY. Configure it locally; the value is never printed.'
}
$endpointText = if ([string]::IsNullOrWhiteSpace($env:MODEL_ENDPOINT)) { 'https://api.deepseek.com/chat/completions' } else { $env:MODEL_ENDPOINT }
$model = if ([string]::IsNullOrWhiteSpace($env:MODEL_NAME)) { 'deepseek-flash' } else { $env:MODEL_NAME }
$maxTokensText = if ([string]::IsNullOrWhiteSpace($env:MODEL_MAX_TOKENS)) { '8192' } else { $env:MODEL_MAX_TOKENS }

try { $endpoint = [Uri]$endpointText } catch { throw 'MODEL_ENDPOINT is not a valid URI.' }
if ($endpoint.Scheme -ne 'https' -or $endpoint.Host -ne 'api.deepseek.com' -or
    ($endpoint.Port -ne 443) -or $endpoint.Query -or $endpoint.Fragment -or
    @('/chat/completions','/v1/chat/completions') -notcontains $endpoint.AbsolutePath) {
    throw 'DeepSeek endpoint must be https://api.deepseek.com/chat/completions (or /v1/chat/completions).'
}
if ($model -ne 'deepseek-flash') { throw 'MODEL_NAME must be deepseek-flash for this dedicated DeepSeek V4.1 Flash route.' }
$maxTokens = 0
if (-not [int]::TryParse($maxTokensText,[ref]$maxTokens) -or $maxTokens -lt 8192 -or $maxTokens -gt 16384) {
    throw 'MODEL_MAX_TOKENS must be an integer from 8192 through 16384.'
}

Write-Output ('DEEPSEEK_PREFLIGHT_OK host={0} model={1} maxTokens={2} key=present' -f $endpoint.Host,$model,$maxTokens)
