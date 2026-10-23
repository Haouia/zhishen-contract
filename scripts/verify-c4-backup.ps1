param([int]$SourcePort=13316,[int]$RestorePort=13317,[string]$MysqlHome='C:\Program Files\MySQL\MySQL Server 8.0',[string]$EvidenceDirectory='verification/phase6-c4',[string]$EncryptionPassphraseFile='',[string]$BackupKeyId='',[string]$GpgPath='gpg')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if ($env:TEST_DB_URL -notmatch '^jdbc:mysql://(127\.0\.0\.1|localhost):(\d+)/zhishen_test(?:\?.*)?$') { throw 'TEST_DB_URL must target local zhishen_test' }
if ($SourcePort -ne [int]$Matches[2] -or $SourcePort -eq $RestorePort) { throw 'Source and isolated restore ports must match the explicit test configuration' }
if (-not $env:DB_USER -or -not $env:DB_PASSWORD) { throw 'Missing isolated test database credentials' }
if ($EncryptionPassphraseFile -and $BackupKeyId -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]{2,63}$') { throw 'Explicit backup key identifier required' }
$mysql=Join-Path $MysqlHome 'bin/mysql.exe'
$dump=Join-Path $MysqlHome 'bin/mysqldump.exe'
# P0 §2.1.3 保护：源实例必须是专用测试实例，禁止把业务实例(13316 / .runtime-v6\mysql)当作备份演练源
. (Join-Path $PSScriptRoot 'protect-business-instance.ps1')
$srcIdentity = Get-MySqlInstanceIdentity -Host 127.0.0.1 -Port $SourcePort -User $env:DB_USER -Password $env:DB_PASSWORD -MySqlBin $mysql
Assert-NotBusinessInstance -ServerUuid $srcIdentity.ServerUuid -DataDir $srcIdentity.DataDir -Port $srcIdentity.Port -Context 'C4 backup/restore drill source'
$backupDir=Join-Path $root '.runtime/c4-backup'
New-Item -ItemType Directory -Force -Path $backupDir | Out-Null
$backupFile=Join-Path $backupDir ('zhishen_test-docx-'+(Get-Date -Format 'yyyyMMdd-HHmmss')+'.sql')
$restoreDb='zhishen_restore_c4_'+(Get-Date -Format 'yyyyMMddHHmmss')
function SourceQuery([string]$sql) {
    $env:MYSQL_PWD=$env:DB_PASSWORD
    try {
        $value=@(& $mysql --no-defaults --protocol=tcp -h 127.0.0.1 -P $SourcePort -u $env:DB_USER --batch --skip-column-names -e $sql)
        if ($LASTEXITCODE -ne 0) { throw 'Source query failed' }
        return $value
    } finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
}
function RestoreQuery([string]$sql) {
    $value=@(& $mysql --no-defaults --protocol=tcp -h 127.0.0.1 -P $RestorePort -u root --batch --skip-column-names -e $sql)
    if ($LASTEXITCODE -ne 0) { throw 'Isolated restore query failed' }
    return $value
}
$identity=@(RestoreQuery 'SELECT @@port,@@datadir')
if ($identity[0] -notmatch "^$RestorePort\s+.*mysql-c4-restore") { throw 'Restore connection is not the isolated C4 instance' }
$tables=@(SourceQuery "SELECT table_name FROM information_schema.tables WHERE table_schema='zhishen_test' AND table_type='BASE TABLE' ORDER BY table_name")
$sourceVersion=@(SourceQuery 'SELECT MAX(CAST(version AS UNSIGNED)) FROM zhishen_test.flyway_schema_history WHERE success=1')[0]
$sourceFiles=@(SourceQuery 'SELECT version_id, SHA2(content,256) FROM zhishen_test.contract_files ORDER BY version_id')
if ($sourceFiles.Count -lt 2) { throw 'At least two DOCX source BLOBs required for the recovery drill' }
$created=$false
$watch=[Diagnostics.Stopwatch]::StartNew()
$dumpFile=$backupFile;$restoreFile=$backupFile;$crypto=$null;$privateWork=$null
if ($EncryptionPassphraseFile) {
    $privateWork=Join-Path $root ('.runtime/backup-restore-work/'+[guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $privateWork -Force | Out-Null
    $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($sid);$acl.SetAccessRuleProtection($true,$false)
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
    Set-Acl -LiteralPath $privateWork -AclObject $acl
    $dumpFile=Join-Path $privateWork 'dump.sql';$restoreFile=Join-Path $privateWork 'restored.sql'
    $backupFile+='.gpg'
}
try {
    $env:MYSQL_PWD=$env:DB_PASSWORD
    try {
        & $dump --no-defaults --protocol=tcp -h 127.0.0.1 -P $SourcePort -u $env:DB_USER --single-transaction --routines --events --triggers --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file=$dumpFile zhishen_test
        if ($LASTEXITCODE -ne 0) { throw 'Backup failed' }
    } finally { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue }
    if ($EncryptionPassphraseFile) {
        & (Join-Path $PSScriptRoot 'protect-backup.ps1') -Mode Encrypt -InputFile $dumpFile -OutputFile $backupFile -PassphraseFile $EncryptionPassphraseFile -KeyId $BackupKeyId -GpgPath $GpgPath | Out-Null
        $crypto=Get-Content -LiteralPath ($backupFile+'.json') -Raw | ConvertFrom-Json
        Remove-Item -LiteralPath $dumpFile
        & (Join-Path $PSScriptRoot 'protect-backup.ps1') -Mode Decrypt -InputFile $backupFile -OutputFile $restoreFile -PassphraseFile $EncryptionPassphraseFile -KeyId $BackupKeyId -GpgPath $GpgPath | Out-Null
    }
    RestoreQuery "CREATE DATABASE $restoreDb CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci" | Out-Null
    $created=$true
    $path=$restoreFile.Replace([char]92,[char]47)
    & $mysql --no-defaults --protocol=tcp -h 127.0.0.1 -P $RestorePort -u root $restoreDb -e "source $path"
    if ($LASTEXITCODE -ne 0) { throw 'Restore import failed' }
    $restoredTables=@(RestoreQuery "SELECT table_name FROM information_schema.tables WHERE table_schema='$restoreDb' AND table_type='BASE TABLE' ORDER BY table_name")
    $mismatches=@()
    $checks=@()
    $totalRows=0
    foreach ($table in $tables) {
        $sourceCount=[long](@(SourceQuery "SELECT COUNT(*) FROM zhishen_test.$table")[0])
        $restoredCount=[long](@(RestoreQuery "SELECT COUNT(*) FROM $restoreDb.$table")[0])
        $sourceChecksum=(@(SourceQuery "CHECKSUM TABLE zhishen_test.$table")[0] -split '\s+')[-1]
        $restoredChecksum=(@(RestoreQuery "CHECKSUM TABLE $restoreDb.$table")[0] -split '\s+')[-1]
        $totalRows+=$sourceCount
        $checks+=[ordered]@{table=$table;source_count=$sourceCount;restored_count=$restoredCount;source_checksum=$sourceChecksum;restored_checksum=$restoredChecksum}
        if ($sourceCount -ne $restoredCount -or $sourceChecksum -ne $restoredChecksum) { $mismatches+=$table }
    }
    $restoredFiles=@(RestoreQuery "SELECT version_id, SHA2(content,256) FROM $restoreDb.contract_files ORDER BY version_id")
    $flyway=@(RestoreQuery "SELECT MAX(CAST(version AS UNSIGNED)) FROM $restoreDb.flyway_schema_history WHERE success=1")[0]
    $approved=[long](@(RestoreQuery "SELECT COUNT(*) FROM $restoreDb.tasks WHERE status='approved' AND decision<>''")[0])
    $activeMembers=[long](@(RestoreQuery "SELECT COUNT(*) FROM $restoreDb.contract_members WHERE active=1")[0])
    if ($EncryptionPassphraseFile) { foreach($file in @($dumpFile,$restoreFile)) { if(Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file } } }
    $result=[ordered]@{
        verified_at=(Get-Date).ToUniversalTime().ToString('o'); source='zhishen_test on 127.0.0.1:'+ $SourcePort
        restore_instance='127.0.0.1:'+ $RestorePort; backup_file=$backupFile
        backup_sha256=(Get-FileHash -LiteralPath $backupFile -Algorithm SHA256).Hash.ToLowerInvariant()
        backup_bytes=(Get-Item -LiteralPath $backupFile).Length
        source_tables=$tables.Count; restored_tables=$restoredTables.Count; total_rows=$totalRows
        docx_blob_rows=$sourceFiles.Count; docx_blob_hashes_match=(@(Compare-Object $sourceFiles $restoredFiles).Count -eq 0)
        source_flyway_version=$sourceVersion; flyway_version=$flyway; table_checks=$checks; mismatched_tables=$mismatches; result='FAIL'
        encrypted=[bool]$EncryptionPassphraseFile; encryption=if($crypto){@{format=$crypto.format;cipher=$crypto.cipher;key_id=$crypto.key_id;gpg_version=$crypto.gpg_version}}else{$null}
        plaintext_removed=([bool]$EncryptionPassphraseFile -and -not (Test-Path -LiteralPath $dumpFile) -and -not (Test-Path -LiteralPath $restoreFile))
        restored_approved_reviews=$approved; restored_active_members=$activeMembers; elapsed_seconds=[Math]::Round($watch.Elapsed.TotalSeconds,3)
    }
    if ($tables.Count -eq $restoredTables.Count -and $mismatches.Count -eq 0 -and $result.docx_blob_hashes_match -and $flyway -eq $sourceVersion) { $result.result='PASS' }
    $out=Join-Path (Join-Path $root $EvidenceDirectory) 'backup-restore.json'
    $result | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $out -Encoding utf8
    Write-Output "RESULT=$($result.result) TABLES=$($result.source_tables) ROWS=$($result.total_rows) DOCX_BLOBS=$($result.docx_blob_rows) BACKUP_SHA256=$($result.backup_sha256)"
    if ($result.result -ne 'PASS') { throw 'Recovery verification mismatch' }
} finally {
    try { if ($created) { RestoreQuery "DROP DATABASE $restoreDb" | Out-Null } }
    finally {
        if ($privateWork) {
            foreach($file in @($dumpFile,$restoreFile)) { if(Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file } }
            if(@(Get-ChildItem -LiteralPath $privateWork -Force).Count -eq 0) { Remove-Item -LiteralPath $privateWork }
        }
    }
}
