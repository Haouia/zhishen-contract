param([string]$EvidenceDirectory = 'verification/phase6-c4')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$evidence = Join-Path $root $EvidenceDirectory
$auditPath = Join-Path $evidence 'dependency-audit.json'
$outPath = Join-Path $evidence 'osv-scan.json'
$detailsPath = Join-Path $evidence 'osv-advisories.json'
$audit = Get-Content -LiteralPath $auditPath -Raw | ConvertFrom-Json
$queries = @($audit.dependencies | ForEach-Object {
    @{ package = @{ ecosystem = 'Maven'; name = ($_.group_id + ':' + $_.artifact_id) }; version = $_.version }
})
$payload = @{ queries = $queries } | ConvertTo-Json -Depth 8 -Compress
$response = Invoke-RestMethod -Uri 'https://api.osv.dev/v1/querybatch' -Method Post -ContentType 'application/json' -Body $payload -TimeoutSec 60
if ($response.results.Count -ne $queries.Count) { throw 'OSV response count mismatch' }
$findings = [Collections.Generic.List[object]]::new()
for ($i = 0; $i -lt $queries.Count; $i++) {
    $ids = @($response.results[$i].vulns | ForEach-Object id | Sort-Object -Unique)
    if ($ids.Count -gt 0) {
        $findings.Add([ordered]@{ package = $queries[$i].package.name; version = $queries[$i].version; advisory_count = $ids.Count; advisory_ids = $ids })
    }
}
$result = [ordered]@{
    scanned_at = (Get-Date).ToUniversalTime().ToString('o')
    source = 'https://api.osv.dev/v1/querybatch'
    packages_scanned = $queries.Count
    packages_with_advisories = $findings.Count
    total_package_advisory_matches = [int](($findings | ForEach-Object { $_.advisory_count } | Measure-Object -Sum).Sum)
    findings = $findings
}
$uniqueIds = @($findings | ForEach-Object { $_.advisory_ids } | Sort-Object -Unique)
$details = [Collections.Generic.List[object]]::new()
foreach ($id in $uniqueIds) {
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        try { $advisory = Invoke-RestMethod -Uri "https://api.osv.dev/v1/vulns/$id" -TimeoutSec 20; break }
        catch { if ($attempt -eq 3) { throw }; Start-Sleep -Seconds $attempt }
    }
    $details.Add([ordered]@{
        id = $id
        severity = $advisory.database_specific.severity
        summary = $advisory.summary
        published = $advisory.published
        modified = $advisory.modified
        url = "https://osv.dev/vulnerability/$id"
        fixed_versions = @($advisory.affected | ForEach-Object { $_.ranges } | ForEach-Object { $_.events } | Where-Object fixed | ForEach-Object fixed | Sort-Object -Unique)
    })
}
$result | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $outPath -Encoding utf8
@{ retrieved_at=(Get-Date).ToUniversalTime().ToString('o'); advisory_count=$details.Count; advisories=$details } | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $detailsPath -Encoding utf8
Write-Output "SCANNED=$($result.packages_scanned) AFFECTED_PACKAGES=$($result.packages_with_advisories) MATCHES=$($result.total_package_advisory_matches)"
$findings | ForEach-Object { Write-Output "$($_.package):$($_.version)=$($_.advisory_count)" }
$details | Group-Object { $_['severity'] } | ForEach-Object { Write-Output "SEVERITY_$($_.Name)=$($_.Count)" }
