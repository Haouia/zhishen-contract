param([string]$EvidenceDirectory='verification/p3-journal')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
. (Join-Path $root 'scripts/read-deletion-journal.ps1')
$run=Join-Path $root ('.runtime/deletion-parser-'+[guid]::NewGuid().ToString('N'));New-Item -ItemType Directory $run|Out-Null
$file=Join-Path $run 'records.jsonl';$instance=[guid]::NewGuid().ToString();$contract=[guid]::NewGuid().ToString()
$utf8=[Text.UTF8Encoding]::new($false);$steps=[Collections.Generic.List[string]]::new()
function Record{
    return [ordered]@{format='pilot-deletion-journal-v1';client_id='client-a';instance_id=$instance;sequence=1;previous_sha256=('0'*64);contract_recovery_id=$contract;recorded_at=([DateTimeOffset]::UtcNow.AddMinutes(-1).ToString('yyyy-MM-ddTHH:mm:ss.fffffff')+'00Z');reason='manual'}
}
function WriteRecord($value){[IO.File]::WriteAllText($file,($value|ConvertTo-Json -Compress)+"`n",$utf8)}
function Reject([string]$name,[scriptblock]$prepare){
    & $prepare;$rejected=$false;try{$null=Read-DeletionJournal $file 'client-a' $instance}catch{$rejected=$true}
    if(-not $rejected){throw "Parser accepted $name"};$steps.Add($name)
}
try{
    WriteRecord (Record);$state=Read-DeletionJournal $file 'client-a' $instance
    if($state.sequence -ne 1 -or $state.deleted.Count -ne 1 -or $state.deleted[0] -cne $contract -or $state.prefixes[[long]0] -cne ('0'*64)){throw 'Valid journal parsed incorrectly'}
    $steps.Add('valid exact-byte hash chain and nanosecond timestamp')
    Reject 'missing file' {Remove-Item -LiteralPath $file}
    Reject 'incomplete record' {WriteRecord (Record);$bytes=[IO.File]::ReadAllBytes($file);[IO.File]::WriteAllBytes($file,$bytes[0..($bytes.Length-2)])}
    Reject 'wrong client' {$row=Record;$row.client_id='client-b';WriteRecord $row}
    Reject 'wrong instance' {$row=Record;$row.instance_id=[guid]::NewGuid().ToString();WriteRecord $row}
    Reject 'sequence gap' {$row=Record;$row.sequence=2;WriteRecord $row}
    Reject 'wrong predecessor' {$row=Record;$row.previous_sha256='a'*64;WriteRecord $row}
    Reject 'unknown field' {$row=Record;$row.extra='ignored';WriteRecord $row}
    Reject 'duplicate field' {WriteRecord (Record);$body=[IO.File]::ReadAllText($file);[IO.File]::WriteAllText($file,$body.Replace('"format":','"format":"duplicate","format":'),$utf8)}
    Reject 'future clock' {$row=Record;$row.recorded_at='2099-01-01T00:00:00Z';WriteRecord $row}
    Reject 'numeric contract ID' {$row=Record;$row.contract_recovery_id='1';WriteRecord $row}
    Reject 'invalid UTF8' {[IO.File]::WriteAllBytes($file,[byte[]]@(255,10))}
    $output=Join-Path $root $EvidenceDirectory;New-Item -ItemType Directory -Force $output|Out-Null
    [ordered]@{verified_at=[DateTimeOffset]::UtcNow.ToString('o');result='PASS';passed=$steps.Count;steps=@($steps);network_calls=0}|ConvertTo-Json -Depth 4|Set-Content -LiteralPath (Join-Path $output 'parser-tests.json') -Encoding utf8
    Write-Host "DELETION_PARSER_TESTS_PASS=$($steps.Count)"
}finally{if(Test-Path -LiteralPath $file){Remove-Item -LiteralPath $file};Remove-Item -LiteralPath $run}
