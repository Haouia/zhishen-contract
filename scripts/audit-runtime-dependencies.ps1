param([string]$EvidenceDirectory = 'verification/phase6-c4', [string]$MavenRepository = '', [string]$ArtifactPath = 'target/contract-site-6.0.0.jar')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$treePath = Join-Path (Join-Path $root $EvidenceDirectory) 'dependency-tree.json'
$outPath = Join-Path (Join-Path $root $EvidenceDirectory) 'dependency-audit.json'
if ($MavenRepository) { $repository = [IO.Path]::GetFullPath((Join-Path $root $MavenRepository)) }
else {
    $repository = (& mvn -q help:evaluate '-Dexpression=settings.localRepository' '-DforceStdout').Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Maven repository unavailable' }
}
if (-not (Test-Path -LiteralPath $repository)) { throw 'Maven repository unavailable' }
$tree = Get-Content -LiteralPath $treePath -Raw | ConvertFrom-Json
$jarPath = Join-Path $root $ArtifactPath
$package = [IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    $packaged = @{}
    foreach ($entry in $package.Entries) {
        if ($entry.FullName -like 'BOOT-INF/lib/*.jar') {
            $stream = $entry.Open()
            try { $packaged[$entry.Name] = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($stream)).ToLowerInvariant() }
            finally { $stream.Dispose() }
        }
    }
} finally { $package.Dispose() }
if ($packaged.Count -eq 0) { throw 'The JAR is not a repackaged Spring Boot artifact' }
$items = [Collections.Generic.List[object]]::new()
function PomLicenses([string]$group, [string]$artifact, [string]$version, [int]$depth = 0) {
    if ($depth -gt 6) { return @() }
    $folder = Join-Path $repository (($group -replace '\.', '/') + '/' + $artifact + '/' + $version)
    $pomPath = Join-Path $folder ($artifact + '-' + $version + '.pom')
    if (-not (Test-Path -LiteralPath $pomPath)) { return @() }
    [xml]$pom = Get-Content -LiteralPath $pomPath -Raw
    $declared = @($pom.DocumentElement.SelectNodes("*[local-name()='licenses']/*[local-name()='license']") | ForEach-Object {
        $name = $_.SelectSingleNode("*[local-name()='name']")
        $url = $_.SelectSingleNode("*[local-name()='url']")
        [ordered]@{ name = if ($name) { $name.InnerText } else { '' }; url = if ($url) { $url.InnerText } else { '' }; source = "$group`:$artifact`:$version" }
    })
    if ($declared.Count -gt 0) { return $declared }
    $parent = $pom.DocumentElement.SelectSingleNode("*[local-name()='parent']")
    if ($parent) {
        $pg = $parent.SelectSingleNode("*[local-name()='groupId']").InnerText
        $pa = $parent.SelectSingleNode("*[local-name()='artifactId']").InnerText
        $pv = $parent.SelectSingleNode("*[local-name()='version']").InnerText
        if ($pv -notmatch '\$\{') { return @(PomLicenses $pg $pa $pv ($depth + 1)) }
    }
    return @()
}
function Visit($node) {
    if ($node.groupId -and $node.groupId -ne 'cn.zhishen') {
        $folder = Join-Path $repository (($node.groupId -replace '\.', '/') + '/' + $node.artifactId + '/' + $node.version)
        $pomPath = Join-Path $folder ($node.artifactId + '-' + $node.version + '.pom')
        $binary = Join-Path $folder ($node.artifactId + '-' + $node.version + '.jar')
        $licenses = @(PomLicenses $node.groupId $node.artifactId $node.version)
        $notice = @(); $licenseFiles = @(); $sha = $null
        if (Test-Path -LiteralPath $binary) {
            $sha = (Get-FileHash -LiteralPath $binary -Algorithm SHA256).Hash.ToLowerInvariant()
            $zip = [IO.Compression.ZipFile]::OpenRead($binary)
            try {
                $licenseFiles = @($zip.Entries | Where-Object { $_.FullName -match '(^|/)(LICENSE|LICENCE)(\.|$)' } | Select-Object -ExpandProperty FullName)
                $notice = @($zip.Entries | Where-Object { $_.FullName -match '(^|/)NOTICE(\.|$)' } | Select-Object -ExpandProperty FullName)
            } finally { $zip.Dispose() }
        }
        $packagedSha = $packaged[($node.artifactId + '-' + $node.version + '.jar')]
        $items.Add([ordered]@{group_id=$node.groupId;artifact_id=$node.artifactId;version=$node.version;scope=$node.scope;license_declarations=$licenses;embedded_license_files=$licenseFiles;embedded_notice_files=$notice;sha256=$sha;packaged=[bool]$packagedSha;packaged_sha256=$packagedSha})
    }
    foreach ($child in $node.children) { Visit $child }
}
Visit $tree
# Spring Boot's repackage goal adds this tool outside the application's dependency tree.
foreach ($name in $packaged.Keys) {
    if ($name -match '^spring-boot-jarmode-tools-(.+)\.jar$') {
        Visit ([pscustomobject]@{ groupId='org.springframework.boot'; artifactId='spring-boot-jarmode-tools'; version=$Matches[1]; scope='packaging-plugin'; children=@() })
    }
}
$known = @{}; foreach ($item in $items) { $known[($item.artifact_id + '-' + $item.version + '.jar')] = $true }
$result = [ordered]@{ generated_at=(Get-Date).ToUniversalTime().ToString('o'); repository=$repository; artifact=$ArtifactPath; artifact_sha256=(Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant(); total=$items.Count; packaged_count=@($items | Where-Object packaged).Count; unknown_packaged=@($packaged.Keys | Where-Object { -not $known[$_] }); packaged_hash_mismatches=@($items | Where-Object { $_.packaged -and $_.sha256 -ne $_.packaged_sha256 } | ForEach-Object { $_.group_id + ':' + $_.artifact_id + ':' + $_.version }); missing_license_declarations=@($items | Where-Object { $_.license_declarations.Count -eq 0 } | ForEach-Object { $_.group_id + ':' + $_.artifact_id + ':' + $_.version }); dependencies=$items }
$result | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $outPath -Encoding utf8
Write-Output "TOTAL=$($result.total) PACKAGED=$($result.packaged_count) MISSING_DECLARATIONS=$($result.missing_license_declarations.Count)"
$result.missing_license_declarations
if ($result.unknown_packaged.Count -gt 0 -or $result.packaged_hash_mismatches.Count -gt 0) { throw 'Packaged dependency audit mismatch' }
