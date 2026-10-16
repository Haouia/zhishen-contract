$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$treePath = Join-Path $root 'verification/phase6-c4/dependency-tree.json'
$outPath = Join-Path $root 'verification/phase6-c4/dependency-audit.json'
$repository = (& mvn -q help:evaluate '-Dexpression=settings.localRepository' '-DforceStdout').Trim()
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $repository)) { throw 'Maven repository unavailable' }
$tree = Get-Content -LiteralPath $treePath -Raw | ConvertFrom-Json
$jarPath = Join-Path $root 'target/contract-site-6.0.0.jar'
$package = [IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    $packaged = @{}
    foreach ($entry in $package.Entries) {
        if ($entry.FullName -like 'BOOT-INF/lib/*.jar') { $packaged[$entry.Name] = $true }
    }
} finally { $package.Dispose() }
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
        $items.Add([ordered]@{group_id=$node.groupId;artifact_id=$node.artifactId;version=$node.version;scope=$node.scope;license_declarations=$licenses;embedded_license_files=$licenseFiles;embedded_notice_files=$notice;sha256=$sha;packaged=[bool]$packaged[($node.artifactId + '-' + $node.version + '.jar')]})
    }
    foreach ($child in $node.children) { Visit $child }
}
Visit $tree
$result = [ordered]@{ generated_at=(Get-Date).ToUniversalTime().ToString('o'); repository=$repository; total=$items.Count; packaged_count=@($items | Where-Object packaged).Count; missing_license_declarations=@($items | Where-Object { $_.license_declarations.Count -eq 0 } | ForEach-Object { $_.group_id + ':' + $_.artifact_id + ':' + $_.version }); dependencies=$items }
$result | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $outPath -Encoding utf8
Write-Output "TOTAL=$($result.total) PACKAGED=$($result.packaged_count) MISSING_DECLARATIONS=$($result.missing_license_declarations.Count)"
$result.missing_license_declarations
