param([int]$SourcePort=13316,[int]$RestorePort=13317,[string]$MysqlHome='C:\Program Files\MySQL\MySQL Server 8.0')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if ($env:TEST_DB_URL -notmatch '^jdbc:mysql://(127\.0\.0\.1|localhost):\d+/zhishen_test(?:\?.*)?$') { throw 'TEST_DB_URL must target local zhishen_test' }
if (-not $env:DB_USER -or -not $env:DB_PASSWORD) { throw 'Missing isolated test database credentials' }
$mysql=Join-Path $MysqlHome 'bin/mysql.exe'
$dump=Join-Path $MysqlHome 'bin/mysqldump.exe'
$backupDir=Join-Path $root '.runtime/c4-backup'
New-Item -ItemType Directory -Force -Path $backupDir | Out-Null
$backupFile=Join-Path $backupDir ('zhishen_test-docx-'+(Get-Date -Format 'yyyyMMdd-HHmmss')+'.sql')
$restoreDb='zhishen_restore_c4_'+(Get-Date -Format 'yyyyMMddHHmmss')
function SourceQuery([string]$sql) {
    $env:MYSQL_PWD=$env:DB_PASSWORD
    try {
        $value=@(& $mysql --protocol=tcp -h 127.0.0.1 -P $SourcePort -u $env:DB_USER --batch --skip-column-names -e $sql)
        if ($LASTEXITCODE -ne 0) { throw 'Source query failed' }
        return $value
    } finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
}
function RestoreQuery([string]$sql) {
    $value=@(& $mysql --protocol=tcp -h 127.0.0.1 -P $RestorePort -u root --batch --skip-column-names -e $sql)
    if ($LASTEXITCODE -ne 0) { throw 'Isolated restore query failed' }
    return $value
}
$identity=@(RestoreQuery 'SELECT @@port,@@datadir')
if ($identity[0] -notmatch "^$RestorePort\s+.*mysql-c4-restore") { throw 'Restore connection is not the isolated C4 instance' }
$tables=@(SourceQuery "SELECT table_name FROM information_schema.tables WHERE table_schema='zhishen_test' AND table_type='BASE TABLE' ORDER BY table_name")
$sourceFiles=@(SourceQuery 'SELECT version_id, SHA2(content,256) FROM zhishen_test.contract_files ORDER BY version_id')
if ($sourceFiles.Count -lt 2) { throw 'At least two DOCX source BLOBs required for the recovery drill' }
$env:MYSQL_PWD=$env:DB_PASSWORD
try {
    & $dump --protocol=tcp -h 127.0.0.1 -P $SourcePort -u $env:DB_USER --single-transaction --routines --events --triggers --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file=$backupFile zhishen_test
    if ($LASTEXITCODE -ne 0) { throw 'Backup failed' }
} finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
$created=$false
try {
    RestoreQuery "CREATE DATABASE $restoreDb CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci" | Out-Null
    $created=$true
    $path=$backupFile.Replace([char]92,[char]47)
    & $mysql --protocol=tcp -h 127.0.0.1 -P $RestorePort -u root $restoreDb -e "source $path"
    if ($LASTEXITCODE -ne 0) { throw 'Restore import failed' }
    $restoredTables=@(RestoreQuery "SELECT table_name FROM information_schema.tables WHERE table_schema='$restoreDb' AND table_type='BASE TABLE' ORDER BY table_name")
    $mismatches=@()
    $totalRows=0
    foreach ($table in $tables) {
        $sourceCount=[long](SourceQuery "SELECT COUNT(*) FROM zhishen_test.$table")[0]
        $restoredCount=[long](RestoreQuery "SELECT COUNT(*) FROM $restoreDb.$table")[0]
        $sourceChecksum=((SourceQuery "CHECKSUM TABLE zhishen_test.$table")[0] -split '\s+')[-1]
        $restoredChecksum=((RestoreQuery "CHECKSUM TABLE $restoreDb.$table")[0] -split '\s+')[-1]
        $totalRows+=$sourceCount
        if ($sourceCount -ne $restoredCount -or $sourceChecksum -ne $restoredChecksum) { $mismatches+=$table }
    }
    $restoredFiles=@(RestoreQuery "SELECT version_id, SHA2(content,256) FROM $restoreDb.contract_files ORDER BY version_id")
    $flyway=(RestoreQuery "SELECT MAX(CAST(version AS UNSIGNED)) FROM $restoreDb.flyway_schema_history WHERE success=1")[0]
    $result=[ordered]@{
        verified_at=(Get-Date).ToUniversalTime().ToString('o'); source='zhishen_test on 127.0.0.1:'+ $SourcePort
        restore_instance='127.0.0.1:'+ $RestorePort; backup_file=$backupFile
        backup_sha256=(Get-FileHash -LiteralPath $backupFile -Algorithm SHA256).Hash.ToLowerInvariant()
        backup_bytes=(Get-Item -LiteralPath $backupFile).Length
        source_tables=$tables.Count; restored_tables=$restoredTables.Count; total_rows=$totalRows
        docx_blob_rows=$sourceFiles.Count; docx_blob_hashes_match=(@(Compare-Object $sourceFiles $restoredFiles).Count -eq 0)
        flyway_version=$flyway; mismatched_tables=$mismatches; result='FAIL'
    }
    if ($tables.Count -eq $restoredTables.Count -and $mismatches.Count -eq 0 -and $result.docx_blob_hashes_match -and $flyway -eq '9') { $result.result='PASS' }
    $out=Join-Path $root 'verification/phase6-c4/backup-restore.json'
    $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $out -Encoding utf8
    Write-Output "RESULT=$($result.result) TABLES=$($result.source_tables) ROWS=$($result.total_rows) DOCX_BLOBS=$($result.docx_blob_rows) BACKUP_SHA256=$($result.backup_sha256)"
    if ($result.result -ne 'PASS') { throw 'Recovery verification mismatch' }
} finally {
    if ($created) { RestoreQuery "DROP DATABASE $restoreDb" | Out-Null }
}
