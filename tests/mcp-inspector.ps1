param([string]$Base='http://127.0.0.1:18086')
$ErrorActionPreference='Stop'
if($Base -notmatch '^http://127\.0\.0\.1:\d+$'){throw 'Only a local acceptance server is allowed'}
if(!$env:DEMO_PASSWORD){throw 'Set DEMO_PASSWORD for the isolated Demo instance'}
$root=(Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$jar=(Resolve-Path (Join-Path $root 'mcp-bridge\target\mcp-bridge-1.0.0.jar')).Path
$previousCache=$env:npm_config_cache
$env:npm_config_cache=Join-Path $root '.runtime\npm-cache'
$session=New-Object Microsoft.PowerShell.Commands.WebRequestSession
$grant=$null
try{
    $login=Invoke-RestMethod -Uri "$Base/api/login" -Method Post -ContentType application/json -Body (@{username='demo';password=$env:DEMO_PASSWORD}|ConvertTo-Json -Compress) -WebSession $session -Headers @{Origin=$Base}
    $body=@{client_label='Inspector local acceptance';purpose='Fictional Demo six tools';tools=@('search_contracts','read_contract_version','get_review_result','list_review_tasks','compare_versions','read_legal_source');scope=@{};metadata_only=$false;body_enabled=$true;reports_enabled=$true}|ConvertTo-Json -Depth 5 -Compress
    $grant=Invoke-RestMethod -Uri "$Base/api/mcp/authorizations" -Method Post -ContentType application/json -Body $body -WebSession $session -Headers @{Origin=$Base;'X-CSRF-Token'=$login.csrf}
    function CallTool([string]$name,[string[]]$toolArgs=@()){
        $cliArgs=@('--offline','-y','@modelcontextprotocol/inspector@2.12.0','--cli','java','-jar',$jar,'-e',"MCP_TOKEN=$($grant.token)",'-e',"MCP_BASE_URL=$Base",'--method','tools/call','--tool-name',$name,'--format','json')
        foreach($argument in $toolArgs){$cliArgs+=@('--tool-arg',$argument)}
        $previousPreference=$ErrorActionPreference
        $ErrorActionPreference='Continue'
        try{$lines=@(& npx @cliArgs 2>&1);$code=$LASTEXITCODE}finally{$ErrorActionPreference=$previousPreference}
        $json=$lines|ForEach-Object {"$_"}|Where-Object {$_ -match '^\s*\{'}|Select-Object -Last 1
        if(!$json){throw "Inspector returned no JSON for $name"}
        $result=$json|ConvertFrom-Json
        if($name -eq 'read_legal_source'){
            if($code -ne 5 -or $result.error.code -ne 'tool_is_error'){throw "Inspector legal call differed: exit=$code response=$json"}
        }elseif($code -ne 0){throw "Inspector failed for $name"}
        return $result
    }
    $search=CallTool 'search_contracts'
    if($search.result.isError -or $search.result.structuredContent.total -ne 4){throw 'search_contracts did not return Demo contracts'}
    $contract=$search.result.structuredContent.items|Where-Object latest_version_no -eq 2|Select-Object -First 1
    if(!$contract){throw 'Two-version Demo contract missing'}
    $cid=$contract.contract_id
    foreach($item in @(
        @{name='read_contract_version';args=@("contract_id=$cid",'version_no=1')},
        @{name='get_review_result';args=@("contract_id=$cid")},
        @{name='list_review_tasks';args=@()},
        @{name='compare_versions';args=@("contract_id=$cid",'base_version_no=1','target_version_no=2')}
    )){
        $result=CallTool $item.name $item.args
        if($result.result.isError){throw "$($item.name) returned an error"}
    }
    $legal=CallTool 'read_legal_source' @('source_id=1')
    if($legal.error.code -ne 'tool_is_error'){throw 'Legal tool did not return an error'}
    Write-Output 'INSPECTOR_2.12.0_OK tools_called=6 demo_success=5 legal_unavailable=1'
}finally{
    if($grant){Invoke-RestMethod -Uri "$Base/api/mcp/authorizations/$($grant.id)" -Method Delete -WebSession $session -Headers @{Origin=$Base;'X-CSRF-Token'=$login.csrf}|Out-Null}
    if($null -eq $previousCache){Remove-Item Env:npm_config_cache -ErrorAction SilentlyContinue}else{$env:npm_config_cache=$previousCache}
}
