param([string]$EvidenceDirectory='verification/p0-p3')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
$evidence=Join-Path $root $EvidenceDirectory
$audit=Get-Content -LiteralPath (Join-Path $evidence 'dependency-audit.json') -Raw | ConvertFrom-Json
$artifact=Join-Path $root $audit.artifact
if((Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant() -ne $audit.artifact_sha256){throw 'Artifact changed after audit'}
$output=Join-Path $evidence 'third-party-notices'
if(Test-Path -LiteralPath $output){
    $previous=Get-Content -LiteralPath (Join-Path $output 'manifest.json') -Raw | ConvertFrom-Json
    if($previous.artifact_sha256 -ne $audit.artifact_sha256){throw 'Preserve existing notices; use a new evidence directory for another artifact'}
}
New-Item -ItemType Directory -Force -Path $output | Out-Null
$cache=Join-Path $root '.runtime/p0-p3-license-sources'
New-Item -ItemType Directory -Force -Path $cache | Out-Null
$common=Join-Path $output 'common'
New-Item -ItemType Directory -Force -Path $common | Out-Null
$licenseSources=@(
    @{name='Apache-2.0.txt';url='https://raw.githubusercontent.com/spdx/license-list-data/main/text/Apache-2.0.txt'},
    @{name='EPL-2.0.txt';url='https://raw.githubusercontent.com/spdx/license-list-data/main/text/EPL-2.0.txt'},
    @{name='LGPL-2.1.txt';url='https://raw.githubusercontent.com/spdx/license-list-data/main/text/LGPL-2.1-only.txt'}
)
foreach($source in $licenseSources){
    $target=Join-Path $common $source.name
    Invoke-WebRequest -Uri $source.url -OutFile $target -TimeoutSec 30
    $source.sha256=(Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
}
$rows=[Collections.Generic.List[object]]::new()
foreach($item in $audit.dependencies | Where-Object packaged){
    $coordinate=$item.group_id+':'+$item.artifact_id+':'+$item.version
    $relative=$item.group_id+'/'+$item.artifact_id+'/'+$item.version
    $folder=Join-Path $output $relative
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $binary=Join-Path $audit.repository ($item.group_id.Replace('.','/')+'/'+$item.artifact_id+'/'+$item.version+'/'+$item.artifact_id+'-'+$item.version+'.jar')
    if((Get-FileHash -LiteralPath $binary -Algorithm SHA256).Hash.ToLowerInvariant() -ne $item.packaged_sha256){throw "Binary mismatch: $coordinate"}
    $files=[Collections.Generic.List[string]]::new()
    $zip=[IO.Compression.ZipFile]::OpenRead($binary)
    try{
        foreach($entry in $zip.Entries | Where-Object {$_.FullName -match '(^|/)(LICENSE|LICENCE|COPYING|NOTICE|DEPENDENCIES)([._-][^/]*)?$'}){
            $target=[IO.Path]::GetFullPath((Join-Path $folder $entry.FullName))
            if(-not $target.StartsWith([IO.Path]::GetFullPath($folder)+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Unsafe archive path'}
            New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
            $inputStream=$entry.Open();$fileStream=[IO.File]::Create($target)
            try{$inputStream.CopyTo($fileStream)}finally{$fileStream.Dispose();$inputStream.Dispose()}
            $files.Add($entry.FullName)
        }
    }finally{$zip.Dispose()}
    $sourceUrl=$null;$sourceSha=$null;$headerSource=$null
    if(@($files | Where-Object {$_ -match '(^|/)(LICENSE|LICENCE|COPYING)([._-]|$)'}).Count -eq 0){
        $name=$item.artifact_id+'-'+$item.version+'-sources.jar'
        $sourceUrl='https://repo.maven.apache.org/maven2/'+$item.group_id.Replace('.','/')+'/'+$item.artifact_id+'/'+$item.version+'/'+$name
        $sourceJar=Join-Path $cache $name
        if(-not (Test-Path -LiteralPath $sourceJar)){Invoke-WebRequest -Uri $sourceUrl -OutFile $sourceJar -TimeoutSec 30}
        $sourceSha=(Get-FileHash -LiteralPath $sourceJar -Algorithm SHA256).Hash.ToLowerInvariant()
        $zip=[IO.Compression.ZipFile]::OpenRead($sourceJar)
        try{
            foreach($entry in $zip.Entries | Where-Object {$_.FullName -like '*.java'}){
                $reader=[IO.StreamReader]::new($entry.Open());try{$text=$reader.ReadToEnd()}finally{$reader.Dispose()}
                $header=[regex]::Matches($text,'(?s)/\*.*?\*/') | Where-Object {$_.Value -match 'Copyright|Licensed under|This software is the work'} | Select-Object -First 1
                if($header){
                    $header.Value | Set-Content -LiteralPath (Join-Path $folder 'SOURCE-HEADER.txt') -Encoding utf8
                    $files.Add('SOURCE-HEADER.txt');$headerSource=$entry.FullName;break
                }
            }
        }finally{$zip.Dispose()}
        if(-not $headerSource){throw "No upstream license or attribution header: $coordinate"}
    }
    $rows.Add([ordered]@{coordinate=$coordinate;jar_sha256=$item.packaged_sha256;directory=$relative;licenses=$item.license_declarations;files=@($files);source_url=$sourceUrl;source_sha256=$sourceSha;header_source=$headerSource})
}
$manifest=[ordered]@{generated_at=(Get-Date).ToUniversalTime().ToString('o');artifact_sha256=$audit.artifact_sha256;runtime_artifacts=$rows.Count;common_licenses=$licenseSources;artifacts=$rows}
$lines=@('# Third-party license and notice materials','',('Artifact SHA-256: `'+$audit.artifact_sha256+'`'),'',
    'This inventory preserves upstream embedded notices and representative source attribution headers. Shared full Apache-2.0, EPL-2.0 and LGPL-2.1 texts are in common/. Determine alternative or combined requirements from the original upstream terms; this index does not select a licensing option.',
    '','Redistribution approval is pending. Review MySQL Connector/J GPLv2 plus Universal FOSS Exception, license choices, source availability obligations and the application ownership/license before delivering binaries to a customer. Hosting and binary redistribution must be assessed for the actual business model.','',
    '| Component | Declared licenses | Original files |','| --- | --- | --- |')
foreach($row in $rows){$names=($row.licenses | ForEach-Object name) -join '; ';$lines+='| `'+$row.coordinate+'` | '+$names+' | [files]('+ $row.directory +'/) |'}
$lines | Set-Content -LiteralPath (Join-Path $output 'THIRD-PARTY-NOTICES.md') -Encoding utf8
$manifest.files=@(Get-ChildItem -LiteralPath $output -Recurse -File | Where-Object {$_.Name -ne 'manifest.json'} | ForEach-Object {
    [ordered]@{path=[IO.Path]::GetRelativePath($output,$_.FullName).Replace('\','/');sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
})
$manifest | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $output 'manifest.json') -Encoding utf8
Write-Output "RUNTIME_ARTIFACTS=$($rows.Count) NOTICE_FILES=$((@($rows | ForEach-Object files)).Count)"
