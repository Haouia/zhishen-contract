param([Parameter(Mandatory)][string]$Directory)
$ErrorActionPreference='Stop'
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../.runtime'))+[IO.Path]::DirectorySeparatorChar
$directory=[IO.Path]::GetFullPath($Directory)
if(-not $directory.StartsWith($root,[StringComparison]::OrdinalIgnoreCase) -or (Test-Path -LiteralPath $directory)){throw 'A new directory below the ignored test runtime is required'}
New-Item -ItemType Directory -Path $directory -Force|Out-Null
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User
$acl=[Security.AccessControl.DirectorySecurity]::new();$acl.SetOwner($sid);$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
Set-Acl -LiteralPath $directory -AclObject $acl
$key=[Security.Cryptography.RSA]::Create(2048)
try{
    $request=[Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=localhost',$key,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new();$san.AddDnsName('localhost');$san.AddIpAddress([Net.IPAddress]::Loopback)
    $request.CertificateExtensions.Add($san.Build())
    $certificate=$request.CreateSelfSigned([DateTimeOffset]::UtcNow.AddMinutes(-5),[DateTimeOffset]::UtcNow.AddDays(1))
    try{
        [IO.File]::WriteAllText((Join-Path $directory 'localhost.crt'),$certificate.ExportCertificatePem(),[Text.UTF8Encoding]::new($false))
        [IO.File]::WriteAllText((Join-Path $directory 'localhost.key'),$key.ExportPkcs8PrivateKeyPem(),[Text.UTF8Encoding]::new($false))
    }finally{$certificate.Dispose()}
}finally{$key.Dispose()}
