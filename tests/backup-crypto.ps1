$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
if($env:RUN_BACKUP_TESTS -ne 'true'){throw 'Set RUN_BACKUP_TESTS=true for synthetic file tests'}
$tool=Join-Path $root 'scripts/protect-backup.ps1'
$run=Join-Path $root ('.runtime/p4-crypto-'+[guid]::NewGuid().ToString('N'))
$secrets=Join-Path $run 'secrets';$files=Join-Path $run 'files'
New-Item -ItemType Directory -Path $secrets,$files -Force | Out-Null
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($sid);$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
Set-Acl -LiteralPath $secrets -AclObject $acl
Set-Acl -LiteralPath $files -AclObject $acl
$key=Join-Path $secrets 'key.txt';$wrongKey=Join-Path $secrets 'wrong.txt';$weakKey=Join-Path $secrets 'weak.txt'
$publicKey=Join-Path $secrets 'public.txt'
[IO.File]::WriteAllText($key,[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
[IO.File]::WriteAllText($wrongKey,[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
[IO.File]::WriteAllText($weakKey,'not-a-backup-key')
[IO.File]::WriteAllText($publicKey,[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
$publicAcl=Get-Acl -LiteralPath $publicKey
$publicAcl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new('S-1-1-0'),'Read','Allow'))
Set-Acl -LiteralPath $publicKey -AclObject $publicAcl
$plain=Join-Path $files 'fixture.bin';$cipher=Join-Path $files 'backup.gpg';$restored=Join-Path $files 'restored.bin'
$payload=[Text.Encoding]::UTF8.GetBytes("FICTIONAL_CONTRACT_BACKUP`n虚构合同及人工记录`n")+[byte[]](0..255)
[IO.File]::WriteAllBytes($plain,$payload)
$steps=[Collections.Generic.List[string]]::new()
function MustReject([string]$name,[scriptblock]$action,[string]$output){
    $rejected=$false;try{& $action}catch{$rejected=$true}
    if(-not $rejected -or (Test-Path -LiteralPath $output)){throw "Expected rejection without output: $name"}
    if(@(Get-ChildItem -LiteralPath $files -Filter '*.partial-*').Count -gt 0){throw 'Partial plaintext/ciphertext leaked'}
    $steps.Add($name)
}
try{
    $consoleEncoding=[Console]::OutputEncoding
    try{
        [Console]::OutputEncoding=[Text.Encoding]::GetEncoding(936)
        & $tool -Mode Encrypt -InputFile $plain -OutputFile $cipher -PassphraseFile $key -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN | Out-Null
    }finally{[Console]::OutputEncoding=$consoleEncoding}
    $steps.Add('Unicode paths work with a non-UTF8 parent console')
    if(-not (Test-Path -LiteralPath ($cipher+'.json'))){throw 'Missing completed backup manifest'}
    if([Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes($cipher)).Contains('FICTIONAL_CONTRACT_BACKUP')){throw 'Plaintext marker in encrypted artifact'}
    $steps.Add('AES256 encrypted artifact and manifest created')
    & $tool -Mode Decrypt -InputFile $cipher -OutputFile $restored -PassphraseFile $key -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN | Out-Null
    if((Get-FileHash -LiteralPath $plain).Hash -ne (Get-FileHash -LiteralPath $restored).Hash){throw 'Binary round trip changed bytes'}
    $steps.Add('Binary and Unicode bytes restored exactly')
    MustReject 'Wrong key rejected without plaintext' {& $tool -Mode Decrypt -InputFile $cipher -OutputFile (Join-Path $files 'wrong.bin') -PassphraseFile $wrongKey -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN} (Join-Path $files 'wrong.bin')
    MustReject 'Weak key format rejected' {& $tool -Mode Encrypt -InputFile $plain -OutputFile (Join-Path $files 'weak.gpg') -PassphraseFile $weakKey -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN} (Join-Path $files 'weak.gpg')
    MustReject 'Key readable by Everyone rejected' {& $tool -Mode Encrypt -InputFile $plain -OutputFile (Join-Path $files 'public.gpg') -PassphraseFile $publicKey -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN} (Join-Path $files 'public.gpg')
    $rejected=$false;try{& $tool -Mode Decrypt -InputFile $cipher -OutputFile $restored -PassphraseFile $key -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN}catch{$rejected=$true}
    if(-not $rejected -or (Get-FileHash -LiteralPath $plain).Hash -ne (Get-FileHash -LiteralPath $restored).Hash){throw 'Existing output overwritten'}
    $steps.Add('Existing output preserved')
    $tampered=Join-Path $files 'tampered.gpg';$bytes=[IO.File]::ReadAllBytes($cipher);$bytes[-1]=$bytes[-1] -bxor 1;[IO.File]::WriteAllBytes($tampered,$bytes)
    $manifest=Get-Content -LiteralPath ($cipher+'.json') -Raw|ConvertFrom-Json
    $manifest.ciphertext_sha256=(Get-FileHash -LiteralPath $tampered -Algorithm SHA256).Hash.ToLowerInvariant()
    $manifest|ConvertTo-Json|Set-Content -LiteralPath ($tampered+'.json') -Encoding utf8
    MustReject 'GnuPG integrity rejects altered ciphertext even with changed outer digest' {& $tool -Mode Decrypt -InputFile $tampered -OutputFile (Join-Path $files 'tampered.bin') -PassphraseFile $key -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN} (Join-Path $files 'tampered.bin')
    $manifest=Get-Content -LiteralPath ($cipher+'.json') -Raw|ConvertFrom-Json;$manifest.plaintext_sha256='0'*64
    $manifest|ConvertTo-Json|Set-Content -LiteralPath ($cipher+'.json') -Encoding utf8
    MustReject 'Plaintext digest mismatch rejected before publishing output' {& $tool -Mode Decrypt -InputFile $cipher -OutputFile (Join-Path $files 'digest.bin') -PassphraseFile $key -KeyId 'synthetic-v1' -GpgPath $env:GPG_BIN} (Join-Path $files 'digest.bin')
    $result=[ordered]@{verified_at=(Get-Date).ToUniversalTime().ToString('o');input='synthetic binary and Unicode only';result='PASS';passed=$steps.Count;steps=@($steps)}
}catch{$result=[ordered]@{verified_at=(Get-Date).ToUniversalTime().ToString('o');result='FAIL';passed=$steps.Count;steps=@($steps);error=$_.Exception.GetType().Name};throw}
finally{
    foreach($file in @($plain,$restored,$key,$wrongKey,$weakKey,$publicKey)){if(Test-Path -LiteralPath $file){Remove-Item -LiteralPath $file}}
    $evidence=Join-Path $root 'verification/p4';New-Item -ItemType Directory -Force -Path $evidence|Out-Null
    $result|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $evidence 'backup-crypto.json') -Encoding utf8
}
Write-Output "PASS_BACKUP_CRYPTO=$($steps.Count)"
