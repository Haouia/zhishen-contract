function Read-DeletionJournal([string]$File,[string]$ClientId,[string]$InstanceId){
    if(-not [IO.Path]::IsPathRooted($File) -or -not(Test-Path -LiteralPath $File -PathType Leaf)){throw 'Deletion journal is missing'}
    $item=Get-Item -LiteralPath $File
    if(($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $item.Length -gt 67108864){throw 'Deletion journal file is invalid'}
    $bytes=[IO.File]::ReadAllBytes($File);$utf8=[Text.UTF8Encoding]::new($false,$true);$body=$utf8.GetString($bytes)
    if($body.Length -and -not $body.EndsWith("`n")){throw 'Deletion journal has an incomplete record'}
    $sequence=[long]0;$previous='0'*64;$prefixes=@{([long]0)=$previous}
    $deleted=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $fields=@('format','client_id','instance_id','sequence','previous_sha256','contract_recovery_id','recorded_at','reason')
    $lines=$body.Split("`n")
    for($index=0;$index -lt $lines.Length-1;$index++){
        $line=$lines[$index];$document=[Text.Json.JsonDocument]::Parse($line)
        try{
            $row=$document.RootElement
            if($row.ValueKind -ne [Text.Json.JsonValueKind]::Object){throw 'Deletion journal record must be an object'}
            $names=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            foreach($property in $row.EnumerateObject()){
                if(-not $names.Add($property.Name) -or $property.Name -cnotin $fields){throw 'Deletion journal fields are invalid'}
                if($property.Name -cne 'sequence' -and $property.Value.ValueKind -ne [Text.Json.JsonValueKind]::String){throw 'Deletion journal value is invalid'}
            }
            if($names.Count -ne $fields.Count -or $row.GetProperty('sequence').GetInt64() -ne $sequence+1 -or $sequence -ge 100000){throw 'Deletion journal sequence is invalid'}
            if($row.GetProperty('format').GetString() -cne 'pilot-deletion-journal-v1' -or $row.GetProperty('client_id').GetString() -cne $ClientId -or $row.GetProperty('instance_id').GetString() -cne $InstanceId -or $row.GetProperty('previous_sha256').GetString() -cne $previous -or $row.GetProperty('reason').GetString() -cnotin @('manual','retention')){throw 'Deletion journal scope or chain is invalid'}
            $identity=$row.GetProperty('contract_recovery_id').GetString()
            if(([guid]::ParseExact($identity,'D')).ToString() -cne $identity){throw 'Deletion journal contract identity is invalid'}
            $recorded=$row.GetProperty('recorded_at').GetString()
            if($recorded -notmatch '^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$' -or [DateTimeOffset]::Parse($recorded,[Globalization.CultureInfo]::InvariantCulture) -gt [DateTimeOffset]::UtcNow.AddMinutes(5)){throw 'Deletion journal clock is invalid'}
            $null=$deleted.Add($identity);$sequence++
            $previous=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($utf8.GetBytes($line))).ToLowerInvariant()
            $prefixes[$sequence]=$previous
        }finally{$document.Dispose()}
    }
    return @{sequence=$sequence;sha256=$previous;prefixes=$prefixes;deleted=@($deleted);file_sha256=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()}
}
