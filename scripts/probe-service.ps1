param(
    [Parameter(Mandatory)][uri]$Origin,
    [Parameter(Mandatory)][string[]]$DataDirectory,
    [ValidateRange(1,[long]::MaxValue)][long]$MinimumFreeBytes=5GB,
    [ValidateRange(0,100)][int]$MinimumFreePercent=10,
    [ValidateRange(1,60)][int]$TimeoutSeconds=15,
    [switch]$SyntheticTest
)
$ErrorActionPreference='Stop'
$local=$Origin.Host -in @('localhost','127.0.0.1','[::1]')
if(-not $Origin.IsAbsoluteUri -or $Origin.UserInfo -or $Origin.Query -or $Origin.Fragment -or $Origin.AbsolutePath -ne '/' -or
    ($Origin.Scheme -ne 'https' -and -not($SyntheticTest -and $local -and $Origin.Scheme -eq 'http'))){throw 'An explicit HTTPS origin is required; synthetic HTTP is loopback-only'}
$handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false
$client=[Net.Http.HttpClient]::new($handler);$client.Timeout=[TimeSpan]::FromSeconds($TimeoutSeconds);$client.MaxResponseContentBufferSize=1024
$checks=[Collections.Generic.List[object]]::new();$timer=[Diagnostics.Stopwatch]::StartNew()
try{
    foreach($name in @('live','ready')){
        $response=$null;$status='critical';$code='PROBE_FAILED'
        try{
            $response=$client.GetAsync([uri]::new($Origin,"api/health/$name")).GetAwaiter().GetResult()
            $json=$response.Content.ReadAsStringAsync().GetAwaiter().GetResult()|ConvertFrom-Json
            if([int]$response.StatusCode -eq 200 -and $json.status -ceq 'UP'){$status='healthy';$code='UP'}else{$code='SERVICE_NOT_READY'}
        }catch{}finally{if($response){$response.Dispose()}}
        $checks.Add([ordered]@{name=$name;status=$status;code=$code})
    }
    foreach($directory in $DataDirectory){
        $status='critical';$code='DISK_CHECK_FAILED';$freeBytes=$null;$freePercent=$null;$driveName=$null
        try{
            $path=(Get-Item -LiteralPath $directory -ErrorAction Stop).FullName
            if(-not(Test-Path -LiteralPath $path -PathType Container) -or $path.StartsWith('\\')){throw 'A local data directory is required'}
            $drive=[IO.DriveInfo]::new([IO.Path]::GetPathRoot($path));$driveName=$drive.Name
            $freeBytes=$drive.AvailableFreeSpace;$freePercent=[Math]::Round(100*$freeBytes/$drive.TotalSize,2)
            if($freeBytes -lt $MinimumFreeBytes -or $freePercent -lt $MinimumFreePercent){$code='DISK_SPACE_LOW'}else{$status='healthy';$code='SPACE_AVAILABLE'}
        }catch{}
        $checks.Add([ordered]@{name='disk';status=$status;code=$code;drive=$driveName;free_bytes=$freeBytes;free_percent=$freePercent})
    }
}finally{$client.Dispose()}
$critical=@($checks|Where-Object {$_.status -eq 'critical'}).Count -gt 0
[ordered]@{checked_at=[DateTimeOffset]::UtcNow.ToString('o');status=$(if($critical){'critical'}else{'healthy'});elapsed_ms=$timer.ElapsedMilliseconds;checks=$checks}|ConvertTo-Json -Depth 5 -Compress -EscapeHandling EscapeNonAscii
if($critical){exit 2}else{exit 0}
