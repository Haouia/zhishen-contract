param(
    [Parameter(Mandatory)][ValidateSet('Encrypt','Decrypt')][string]$Mode,
    [Parameter(Mandatory)][string]$InputFile,
    [Parameter(Mandatory)][string]$OutputFile,
    [Parameter(Mandatory)][string]$PassphraseFile,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9][A-Za-z0-9_-]{2,63}$')][string]$KeyId,
    [string]$GpgPath='gpg'
)
$ErrorActionPreference='Stop'
if(-not $IsWindows){throw 'This operational script requires PowerShell 7 on Windows; other hosts need separate acceptance'}
$root=Split-Path $PSScriptRoot -Parent
$inputPath=(Resolve-Path -LiteralPath $InputFile).Path
$keyPath=(Resolve-Path -LiteralPath $PassphraseFile).Path
$outputPath=[IO.Path]::GetFullPath($OutputFile)
$parent=Split-Path $outputPath -Parent
if(-not (Test-Path -LiteralPath $parent -PathType Container)){throw 'Output directory must already exist'}
if((Test-Path -LiteralPath $outputPath) -or ($Mode -eq 'Encrypt' -and (Test-Path -LiteralPath ($outputPath+'.json')))){throw 'Preserve existing backup/output'}
if($keyPath.Equals($inputPath,[StringComparison]::OrdinalIgnoreCase) -or $keyPath.StartsWith($parent+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Keep the key outside backup and restore directories'}
if([IO.File]::ReadAllText($keyPath).Trim() -notmatch '^[A-Fa-f0-9]{64}$'){throw 'Backup key must contain 32 random bytes encoded as 64 hexadecimal characters'}
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
function AssertPrivate([string]$path){
    foreach($rule in (Get-Acl -LiteralPath $path).Access){
        $identity=$rule.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value
        if($rule.AccessControlType -eq 'Allow' -and ($rule.FileSystemRights -band [Security.AccessControl.FileSystemRights]::ReadData) -ne 0 -and $identity -notin @($sid.Value,'S-1-5-18','S-1-5-32-544')){throw 'Key and plaintext directories must allow read access only to the operator, SYSTEM or Administrators'}
    }
}
AssertPrivate $keyPath
if($Mode -eq 'Decrypt'){AssertPrivate $parent}
$gpg=(Get-Command $GpgPath -CommandType Application -ErrorAction Stop).Source
$version=@(& $gpg --version)[0]
if($LASTEXITCODE -ne 0 -or $version -notmatch '^gpg \(GnuPG\) 2\.'){throw 'GnuPG 2.x is required'}
$cygpath=Join-Path (Split-Path $gpg -Parent) 'cygpath.exe'
function GpgFile([string]$path){
    if(Test-Path -LiteralPath $cygpath){
        $start=[Diagnostics.ProcessStartInfo]::new($cygpath);$start.UseShellExecute=$false;$start.CreateNoWindow=$true
        $start.RedirectStandardOutput=$true;$start.StandardOutputEncoding=[Text.UTF8Encoding]::new($false)
        foreach($argument in @('-a','-u','--',$path)){$start.ArgumentList.Add($argument)}
        $process=[Diagnostics.Process]::Start($start)
        try{
            $converted=$process.StandardOutput.ReadToEnd().TrimEnd("`r","`n");$process.WaitForExit()
            if($process.ExitCode -ne 0 -or -not $converted.StartsWith('/') -or $converted.Contains("`n")){throw 'MSYS path conversion failed'}
            return $converted
        }finally{$process.Dispose()}
    }
    return $path
}
if($Mode -eq 'Decrypt'){
    $manifest=Get-Content -LiteralPath ($inputPath+'.json') -Raw|ConvertFrom-Json
    if($manifest.format -ne 'openpgp-symmetric-v1' -or $manifest.key_id -cne $KeyId -or $manifest.cipher -ne 'AES256' -or $manifest.plaintext_sha256 -notmatch '^[a-f0-9]{64}$'){throw 'Invalid backup manifest or key identifier'}
    if((Get-FileHash -LiteralPath $inputPath -Algorithm SHA256).Hash.ToLowerInvariant() -cne $manifest.ciphertext_sha256){throw 'Encrypted backup digest mismatch'}
}
$gpgHome=Join-Path $root '.runtime/backup-gpg'
if(-not (Test-Path -LiteralPath $gpgHome)){
    New-Item -ItemType Directory -Path $gpgHome|Out-Null
    $acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($sid);$acl.SetAccessRuleProtection($true,$false)
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
    Set-Acl -LiteralPath $gpgHome -AclObject $acl
}
AssertPrivate $gpgHome
$suffix=[guid]::NewGuid().ToString('N');$partial=$outputPath+'.partial-'+$suffix;$log=Join-Path $gpgHome ($suffix+'.log')
$arguments=@('--no-options','--homedir',(GpgFile $gpgHome),'--batch','--no-tty','--pinentry-mode','loopback','--no-symkey-cache','--passphrase-file',(GpgFile $keyPath),'--output',(GpgFile $partial))
if($Mode -eq 'Encrypt'){$arguments+=@('--symmetric','--cipher-algo','AES256','--s2k-digest-algo','SHA256','--s2k-mode','3','--s2k-count','65011712','--force-mdc','--compress-algo','none',(GpgFile $inputPath))}
else{$arguments+=@('--decrypt',(GpgFile $inputPath))}
$published=$false
try{
    & $gpg @arguments *> $log
    if($LASTEXITCODE -ne 0){
        $gpgExit=$LASTEXITCODE;$errors=Join-Path $gpgHome 'errors';New-Item -ItemType Directory -Force -Path $errors|Out-Null
        Move-Item -LiteralPath $log -Destination (Join-Path $errors ($suffix+'.log'))
        throw "BACKUP_CRYPTO_FAILED: mode=$Mode exit=$gpgExit private_diagnostic=$suffix"
    }
    $digest=(Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash.ToLowerInvariant()
    if($Mode -eq 'Decrypt' -and $digest -cne $manifest.plaintext_sha256){throw 'Decrypted backup digest mismatch'}
    Move-Item -LiteralPath $partial -Destination $outputPath
    $published=$true
    if($Mode -eq 'Encrypt'){
        [ordered]@{format='openpgp-symmetric-v1';created_at=(Get-Date).ToUniversalTime().ToString('o');cipher='AES256';gpg_version=$version;key_id=$KeyId;plaintext_sha256=(Get-FileHash -LiteralPath $inputPath -Algorithm SHA256).Hash.ToLowerInvariant();ciphertext_sha256=$digest;bytes=(Get-Item -LiteralPath $outputPath).Length}|ConvertTo-Json|Set-Content -LiteralPath ($outputPath+'.json') -Encoding utf8
    }
    [pscustomobject]@{mode=$Mode;output=$outputPath;sha256=$digest;key_id=$KeyId}
}catch{
    if($published -and (Test-Path -LiteralPath $outputPath)){Remove-Item -LiteralPath $outputPath}
    throw
}finally{
    foreach($temporary in @($partial,$log)){if(Test-Path -LiteralPath $temporary){Remove-Item -LiteralPath $temporary}}
}
