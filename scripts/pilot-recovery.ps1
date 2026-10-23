param(
    [Parameter(Mandatory)][ValidateSet('Backup','ExportSecurityState','Restore','Reconcile')][string]$Mode,
    [Parameter(Mandatory)][string]$ConfigurationFile,
    [string]$BackupFile='', [string]$SecurityStateFile='',
    [string]$MinimumSecurityTimestamp='', [string]$RecoveryReference='',
    [string]$DeletionJournalFile='', [string]$ExpectedDeletionJournalSha256='', [string]$DeletionCheckpointTimestamp='',
    [string]$ModelJournalFile='', [string]$ExpectedModelJournalSha256='', [string]$ModelCheckpointTimestamp=''
)
$ErrorActionPreference='Stop'
if(-not $IsWindows){throw 'This recovery workflow requires separately accepted Windows/PowerShell 7 tooling'}
$root=Split-Path $PSScriptRoot -Parent
. (Join-Path $PSScriptRoot 'read-deletion-journal.ps1')
. (Join-Path $PSScriptRoot 'protect-business-instance.ps1')
$configurationFullPath=(Resolve-Path -LiteralPath $ConfigurationFile).Path
$config=Get-Content -LiteralPath $configurationFullPath -Raw|ConvertFrom-Json
if($config.environment -notin @('synthetic-test','production') -or $config.client_id -notmatch '^[a-z0-9][a-z0-9_-]{2,39}$' -or $config.expected_schema_version -lt 13){throw 'Invalid recovery configuration'}
[guid]$instance=$config.pilot_instance_id
$connection=if($Mode -in @('Backup','ExportSecurityState')){$config.source}else{$config.restore}
if($connection.host -notin @('127.0.0.1','localhost') -or $connection.port -lt 1 -or $connection.port -gt 65535 -or $connection.database -notmatch '^[A-Za-z0-9_]{1,64}$'){throw 'Explicit local database connection required'}
[guid]$serverUuid=$connection.server_uuid
if($Mode -in @('Restore','Reconcile')){
    if($connection.database -notmatch '^zhishen_restore_[a-z0-9_]{1,40}$' -or $config.restore.server_uuid -eq $config.source.server_uuid){throw 'Recovery must use a new isolated database on another explicitly identified instance'}
    $databaseUser=$env:RESTORE_DB_USER;$databasePassword=$env:RESTORE_DB_PASSWORD
    Assert-NotBusinessInstance -ServerUuid $connection.server_uuid -DataDir '' -Port $connection.port -Context ('recovery '+$Mode)
}else{$databaseUser=$env:DB_USER;$databasePassword=$env:DB_PASSWORD}
if(-not $databaseUser -or ($config.environment -eq 'production' -and [string]::IsNullOrEmpty($databasePassword))){throw 'Separate database credentials are required in the environment'}
$mysql=(Get-Command $config.mysql_bin -CommandType Application).Source
$dump=(Get-Command $config.mysqldump_bin -CommandType Application).Source
$operatorSid=[Security.Principal.WindowsIdentity]::GetCurrent().User
function PrivateDirectory([string]$directory){
    if(-not(Test-Path -LiteralPath $directory)){
        New-Item -ItemType Directory -Path $directory -Force|Out-Null
        $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($operatorSid);$acl.SetAccessRuleProtection($true,$false)
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($operatorSid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'));Set-Acl -LiteralPath $directory -AclObject $acl
    }
    foreach($rule in (Get-Acl -LiteralPath $directory).Access){
        $sid=$rule.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value
        if($rule.AccessControlType -eq 'Allow' -and ($rule.FileSystemRights -band [Security.AccessControl.FileSystemRights]::ReadData) -ne 0 -and $sid -notin @($operatorSid.Value,'S-1-5-18','S-1-5-32-544')){throw 'Recovery directories must have restricted read permissions'}
    }
}
$work=Join-Path $root ('.runtime/pilot-recovery-work/'+[guid]::NewGuid().ToString('N'));PrivateDirectory $work
$nativeLog=Join-Path $work 'mysql-error.log';$sqlFile=Join-Path $work 'snapshot.sql';$stateFile=Join-Path $work 'security.json'
$created=$false;$completed=$false
$clientArgs=@('--no-defaults','--protocol=TCP','-h',$connection.host,'-P',[string]$connection.port,'-u',$databaseUser,'--default-character-set=utf8mb4')
function Query([string]$statement,[switch]$ServerOnly){
    $previousPassword=$env:MYSQL_PWD;$env:MYSQL_PWD=$databasePassword
    try{
        $arguments=$clientArgs+@('--batch','--raw','--skip-column-names');if(-not $ServerOnly){$arguments+=@($connection.database)}
        $rows=@($statement | & $mysql @arguments 2> $nativeLog)
        if($LASTEXITCODE -ne 0){throw 'RECOVERY_SQL_FAILED'}
        return $rows
    }finally{if($null -eq $previousPassword){Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue}else{$env:MYSQL_PWD=$previousPassword}}
}
function Marker{
    $rows=@(Query "SELECT JSON_OBJECT('client_id',client_id,'instance_id',instance_id,'recovery_state',recovery_state) FROM pilot_instance WHERE id=1")
    if($rows.Count -ne 1){throw 'Pilot instance marker missing'}
    $marker=$rows[0]|ConvertFrom-Json
    if($marker.client_id -cne $config.client_id -or $marker.instance_id -ine $instance.ToString()){throw 'Pilot customer or instance identifier mismatch'}
    $version=[int](@(Query 'SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1')[0])
    if($version -ne $config.expected_schema_version){throw 'Candidate database migration version differs from the approved configuration'}
    return $marker
}
function Encrypt([string]$file,[string]$kind){
    $directory=[IO.Path]::GetFullPath($config.backup_directory)
    if($config.environment -eq 'synthetic-test' -and -not $directory.StartsWith((Join-Path $root '.runtime')+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Synthetic artifacts must remain in the ignored workspace runtime directory'}
    PrivateDirectory $directory
    $output=Join-Path $directory ($config.client_id+'-'+$kind+'-'+(Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')+'-'+[guid]::NewGuid().ToString('N')+'.gpg')
    & (Join-Path $PSScriptRoot 'protect-backup.ps1') -Mode Encrypt -InputFile $file -OutputFile $output -PassphraseFile $config.passphrase_file -KeyId $config.key_id -GpgPath $config.gpg_bin|Out-Null
    return $output
}
function Decrypt([string]$file,[string]$output){
    & (Join-Path $PSScriptRoot 'protect-backup.ps1') -Mode Decrypt -InputFile $file -OutputFile $output -PassphraseFile $config.passphrase_file -KeyId $config.key_id -GpgPath $config.gpg_bin|Out-Null
}
function ImportSnapshot{
    $start=[Diagnostics.ProcessStartInfo]::new($mysql);$start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    $start.StandardOutputEncoding=[Text.UTF8Encoding]::new($false);$start.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    foreach($argument in ($clientArgs+@($connection.database))){$start.ArgumentList.Add($argument)}
    $start.Environment['MYSQL_PWD']=[string]$databasePassword;$process=[Diagnostics.Process]::Start($start)
    try{
        $file=[IO.File]::OpenRead($sqlFile);try{$file.CopyTo($process.StandardInput.BaseStream)}finally{$file.Dispose();$process.StandardInput.Close()}
        $null=$process.StandardOutput.ReadToEnd();$errorText=$process.StandardError.ReadToEnd();$process.WaitForExit()
        if($process.ExitCode -ne 0){$errorText|Set-Content -LiteralPath $nativeLog -Encoding utf8;throw 'RECOVERY_IMPORT_FAILED'}
    }finally{if(-not $process.HasExited){$process.Kill($true)};$process.Dispose()}
}
function ModelReconciliation{
    if(-not $ModelJournalFile -or $ExpectedModelJournalSha256 -cnotmatch '^[0-9a-f]{64}$' -or -not $ModelCheckpointTimestamp){throw 'A pinned independent model checkpoint is required'}
    if(-not $DeletionJournalFile -or $ExpectedDeletionJournalSha256 -cnotmatch '^[0-9a-f]{64}$' -or -not $DeletionCheckpointTimestamp){throw 'A pinned independent deletion checkpoint is required'}
    if(-not [IO.Path]::IsPathRooted([string]$config.candidate_jar) -or $config.candidate_sha256 -cnotmatch '^[0-9a-f]{64}$'){throw 'An explicitly pinned candidate JAR is required for model recovery'}
    $candidate=(Resolve-Path -LiteralPath $config.candidate_jar).Path
    if((Get-FileHash -LiteralPath $candidate -Algorithm SHA256).Hash.ToLowerInvariant() -cne $config.candidate_sha256){throw 'Recovery candidate artifact digest differs from the approved configuration'}
    if($SecurityStateFile){Decrypt $SecurityStateFile $stateFile}
    $java=(Get-Command $(if($env:JAVA_BIN){$env:JAVA_BIN}else{'java'}) -CommandType Application).Source
    $start=[Diagnostics.ProcessStartInfo]::new($java);$start.UseShellExecute=$false;$start.CreateNoWindow=$true;$start.WorkingDirectory=$work
    $start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true;$start.StandardOutputEncoding=[Text.UTF8Encoding]::new($false);$start.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    foreach($name in @('LOADER_PATH','LOADER_HOME','LOADER_MAIN','LOADER_ARGS','LOADER_CONFIG_LOCATION','LOADER_SYSTEM','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS')){$start.Environment.Remove($name)|Out-Null}
    $diagnostic=Join-Path $work 'model-recovery-error.log'
    $arguments=@('-Duser.timezone=UTC','-Dloader.main=cn.zhishen.contracts.ModelRecoveryTool','-cp',$candidate,'org.springframework.boot.loader.launch.PropertiesLauncher',
        '--configuration',$configurationFullPath,'--artifact',$candidate,'--model-journal',$ModelJournalFile,'--model-sha',$ExpectedModelJournalSha256,'--model-at',$ModelCheckpointTimestamp,
        '--deletion-journal',$DeletionJournalFile,'--deletion-sha',$ExpectedDeletionJournalSha256,'--deletion-at',$DeletionCheckpointTimestamp,
        '--minimum',$MinimumSecurityTimestamp,'--reference',$RecoveryReference,'--diagnostic',$diagnostic)
    if($SecurityStateFile){$arguments+=@('--security',$stateFile)}
    foreach($argument in $arguments){$start.ArgumentList.Add($argument)}
    $process=[Diagnostics.Process]::Start($start)
    try{
        $output=$process.StandardOutput.ReadToEndAsync();$errorOutput=$process.StandardError.ReadToEndAsync()
        if(-not $process.WaitForExit(90000)){$process.Kill($true);$process.WaitForExit();throw 'MODEL_RECOVERY_TIMEOUT: inspect quarantine and operation state before retrying'}
        $message=$errorOutput.GetAwaiter().GetResult();$encoded=$output.GetAwaiter().GetResult()
        if($process.ExitCode -ne 0){throw "Model reconciliation rejected: $message"}
        return $encoded|ConvertFrom-Json
    }finally{
        if(-not $process.HasExited){$process.Kill($true)};$process.Dispose()
        if(Test-Path -LiteralPath $diagnostic){Copy-Item -LiteralPath $diagnostic -Destination $nativeLog -Force;Remove-Item -LiteralPath $diagnostic}
    }
}
try{
    $identity=@(Query 'SELECT @@server_uuid,@@port' -ServerOnly)
    if($identity.Count -ne 1 -or $identity[0] -ine ($serverUuid.ToString()+"`t"+$connection.port)){throw 'Database server identity differs from the explicit recovery configuration'}
    if($Mode -in @('Backup','ExportSecurityState')){
        $marker=Marker;if($marker.recovery_state -ne 'ready'){throw 'Source pilot must be in ready state'}
    }
    switch($Mode){
        'Backup'{
            $unexpected=[long](@(Query "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='$($connection.database)')+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='$($connection.database)')+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='$($connection.database)')+(SELECT COUNT(*) FROM information_schema.views WHERE table_schema='$($connection.database)')")[0])
            if($unexpected -ne 0){throw 'Unexpected database objects require a reviewed backup strategy'}
            $previousPassword=$env:MYSQL_PWD;$env:MYSQL_PWD=$databasePassword
            try{
                & $dump @clientArgs --single-transaction --skip-lock-tables --skip-triggers --no-tablespaces --hex-blob --set-gtid-purged=OFF "--result-file=$sqlFile" $connection.database 2>$nativeLog
                if($LASTEXITCODE -ne 0){throw 'RECOVERY_BACKUP_FAILED'}
            }finally{if($null -eq $previousPassword){Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue}else{$env:MYSQL_PWD=$previousPassword}}
            [IO.File]::AppendAllText($sqlFile,"`nUPDATE pilot_instance SET recovery_state='required';`nDELETE FROM sessions;`n",[Text.UTF8Encoding]::new($false))
            $artifact=Encrypt $sqlFile 'backup'
            $result=[ordered]@{mode=$Mode;environment=$config.environment;artifact=$artifact;recovery_state='required';schema_version=$config.expected_schema_version;pilot_instance_id=$instance.ToString()}
        }
        'ExportSecurityState'{
            $rows=@(Query "SELECT JSON_OBJECT('format','pilot-recovery-allowlist-v1','client_id',client_id,'instance_id',instance_id,'captured_at',DATE_FORMAT(UTC_TIMESTAMP(6),'%Y-%m-%dT%H:%i:%s.%fZ'),'contract_ids',COALESCE((SELECT JSON_ARRAYAGG(id) FROM contracts),JSON_ARRAY())) FROM pilot_instance WHERE id=1")
            if($rows.Count -ne 1){throw 'A consistent security checkpoint could not be captured'}
            $rows[0]|Set-Content -LiteralPath $stateFile -Encoding utf8
            $state=$rows[0]|ConvertFrom-Json;$artifact=Encrypt $stateFile 'security'
            $result=[ordered]@{mode=$Mode;environment=$config.environment;artifact=$artifact;captured_at=$state.captured_at;remaining_contracts=@($state.contract_ids).Count;pilot_instance_id=$instance.ToString()}
        }
        'Restore'{
            if(-not $BackupFile){throw 'Explicit encrypted backup required'}
            if([long](@(Query "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='$($connection.database)'" -ServerOnly)[0]) -ne 0){throw 'Refuse to overwrite an existing restore database'}
            Decrypt $BackupFile $sqlFile
            Query "CREATE DATABASE $($connection.database) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci" -ServerOnly|Out-Null;$created=$true
            ImportSnapshot
            $marker=Marker;if($marker.recovery_state -ne 'required'){throw 'Backup lacks the required recovery quarantine marker'}
            if([long](@(Query 'SELECT COUNT(*) FROM sessions')[0]) -ne 0){throw 'Backup must not restore usable sessions'}
            $result=[ordered]@{mode=$Mode;environment=$config.environment;database=$connection.database;recovery_state='required';schema_version=$config.expected_schema_version;pilot_instance_id=$instance.ToString()}
        }
        'Reconcile'{
            if($config.expected_schema_version -ge 18){$result=ModelReconciliation;break}
            if($config.expected_schema_version -eq 17){throw 'MODEL_RECOVERY_REQUIRES_V18_CANDIDATE'}
            if(($config.expected_schema_version -lt 16 -and -not $SecurityStateFile) -or $RecoveryReference -notmatch '^[A-Za-z0-9][A-Za-z0-9_-]{5,79}$' -or $MinimumSecurityTimestamp -notmatch '^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$'){throw 'A current security checkpoint, UTC cutoff and explicit recovery approval reference are required'}
            $marker=Marker;if($marker.recovery_state -ne 'required'){throw 'Only a quarantined restored database may be reconciled'}
            $minimum=[DateTimeOffset]::Parse($MinimumSecurityTimestamp,[Globalization.CultureInfo]::InvariantCulture)
            $state=$null;$ids=@();$journal=$null
            if($SecurityStateFile){
            Decrypt $SecurityStateFile $stateFile;$json=Get-Content -LiteralPath $stateFile -Raw;$state=$json|ConvertFrom-Json
            $document=[Text.Json.JsonDocument]::Parse($json)
            try{$state.captured_at=$document.RootElement.GetProperty('captured_at').GetString()}finally{$document.Dispose()}
            if($state.format -ne 'pilot-recovery-allowlist-v1' -or $state.client_id -cne $config.client_id -or $state.instance_id -ine $instance.ToString() -or $state.contract_ids -isnot [Array] -or $state.captured_at -notmatch '^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$'){throw 'Security checkpoint scope or format mismatch'}
            $captured=[DateTimeOffset]::Parse($state.captured_at,[Globalization.CultureInfo]::InvariantCulture);$minimum=[DateTimeOffset]::Parse($MinimumSecurityTimestamp,[Globalization.CultureInfo]::InvariantCulture)
            if($captured -lt $minimum -or $captured -gt [DateTimeOffset]::UtcNow.AddMinutes(5)){throw 'Security checkpoint is stale or its clock is invalid'}
            $ids=@($state.contract_ids|ForEach-Object{if($_ -isnot [long] -and $_ -isnot [int]){throw 'Contract identifiers must be integers'};if($_ -lt 1){throw 'Contract identifiers must be positive'};[long]$_}|Sort-Object -Unique)
            if($ids.Count -gt 100000){throw 'Checkpoint exceeds the accepted pilot size'}
            }
            if($config.expected_schema_version -ge 16){
                if(-not $DeletionJournalFile -or $ExpectedDeletionJournalSha256 -cnotmatch '^[0-9a-f]{64}$' -or $DeletionCheckpointTimestamp -notmatch '^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$'){throw 'A pinned independent deletion checkpoint is required'}
                $verified=[DateTimeOffset]::Parse($DeletionCheckpointTimestamp,[Globalization.CultureInfo]::InvariantCulture)
                if($verified -lt $minimum -or $verified -gt [DateTimeOffset]::UtcNow.AddMinutes(5)){throw 'Deletion checkpoint is stale or its clock is invalid'}
                $journal=Read-DeletionJournal $DeletionJournalFile $config.client_id $instance.ToString()
                if($journal.file_sha256 -cne $ExpectedDeletionJournalSha256){throw 'Deletion journal differs from the approved checkpoint digest'}
                $head=(@(Query "SELECT JSON_OBJECT('sequence',deletion_sequence,'sha256',deletion_sha256) FROM pilot_instance WHERE id=1")[0])|ConvertFrom-Json
                if($journal.prefixes[[long]$head.sequence] -cne $head.sha256){throw 'Deletion journal does not extend the backup checkpoint'}
            }
            if([long](@(Query 'SELECT (SELECT COUNT(*) FROM review_requests)+(SELECT COUNT(*) FROM review_attempts)+(SELECT COUNT(*) FROM model_daily_usage)+(SELECT COUNT(*) FROM model_cost_ledger)+(SELECT COUNT(*) FROM model_bill_records)')[0]) -ne 0){throw 'MODEL_LEDGER_RECONCILIATION_REQUIRED: preserve quarantine until AI request/billing recovery has been accepted'}
            $before=[long](@(Query 'SELECT COUNT(*) FROM contracts')[0]);$disabled=[long](@(Query 'SELECT COUNT(*) FROM users')[0])
            $grants=[long](@(Query 'SELECT COUNT(*) FROM contract_members WHERE active=1')[0]);$pending=[long](@(Query "SELECT COUNT(*) FROM tasks WHERE status='pending'")[0])
            $predicate=if($state){if($ids.Count){'id NOT IN ('+($ids -join ',')+')'}else{'1=1'}}else{'1=0'}
            if($journal -and $journal.deleted.Count){$predicate+=' OR recovery_id IN ('+(($journal.deleted|ForEach-Object{"'$_'"}) -join ',')+')'}
            $journalHead=if($journal){"UPDATE pilot_instance SET deletion_sequence=$($journal.sequence),deletion_sha256='$($journal.sha256)' WHERE id=1;"}else{''}
            $cancelledPassword=[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(16)).ToLowerInvariant()+'$'+[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
            $invitationCleanup=if([int]$config.expected_schema_version -ge 14){'UPDATE user_invitations SET revoked_at=UTC_TIMESTAMP() WHERE consumed_at IS NULL AND revoked_at IS NULL;'}else{''}
            # Recheck under the transaction lock; the V12 CHECK rejects a losing operator before business rows change.
            Query "START TRANSACTION; UPDATE pilot_instance SET recovery_state=IF(recovery_state='required','required','conflict') WHERE id=1; DELETE FROM contracts WHERE $predicate; $journalHead DELETE FROM sessions; UPDATE users SET active=0,credential_reset_required=1,password='$cancelledPassword'; $invitationCleanup UPDATE contract_members SET active=0,revoked_by=NULL,revoked_at=UTC_TIMESTAMP() WHERE active=1; UPDATE contracts SET status='draft',updated_at=UTC_TIMESTAMP() WHERE status='in_review'; UPDATE tasks SET status='cancelled',decision='Recovery quarantine: $RecoveryReference',completed_at=UTC_TIMESTAMP() WHERE status='pending'; UPDATE pilot_instance SET recovery_state='reconciled',recovery_reference='$RecoveryReference',reconciled_at=UTC_TIMESTAMP() WHERE id=1; INSERT INTO audit(user_id,action,target,created_at) VALUES(NULL,'Recovery security reconciliation','$RecoveryReference',UTC_TIMESTAMP()); COMMIT;"|Out-Null
            $after=[long](@(Query 'SELECT COUNT(*) FROM contracts')[0])
            $result=[ordered]@{mode=$Mode;environment=$config.environment;database=$connection.database;recovery_state='reconciled';removed_contracts=$before-$after;disabled_users=$disabled;revoked_members=$grants;cancelled_tasks=$pending;security_captured_at=$state.captured_at;deletion_journal_sha256=$journal.file_sha256;deletion_sequence=$journal.sequence;recovery_reference=$RecoveryReference}
        }
    }
    $completed=$true;$result|ConvertTo-Json -Depth 6 -Compress -EscapeHandling EscapeNonAscii
}catch{
    if(Test-Path -LiteralPath $nativeLog){$errors=Join-Path $root '.runtime/pilot-recovery-errors';PrivateDirectory $errors;Copy-Item -LiteralPath $nativeLog -Destination (Join-Path $errors ([guid]::NewGuid().ToString('N')+'.log'))}
    throw
}finally{
    try{if($created -and -not $completed){Query "DROP DATABASE $($connection.database)" -ServerOnly|Out-Null}}
    finally{foreach($file in @($nativeLog,$sqlFile,$stateFile)){if(Test-Path -LiteralPath $file){Remove-Item -LiteralPath $file}};if(@(Get-ChildItem -LiteralPath $work -Force).Count -eq 0){Remove-Item -LiteralPath $work}}
}
