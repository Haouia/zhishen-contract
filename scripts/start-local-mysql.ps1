param([string]$MysqlHome='C:\Program Files\MySQL\MySQL Server 8.0')
$ErrorActionPreference = 'Stop'
$workspace = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$data = Join-Path $workspace '.runtime-v6/mysql'
if (-not (Test-Path -LiteralPath (Join-Path $data 'auto.cnf'))) {
    throw 'No existing local MySQL data directory. Follow README to configure your own MySQL. This script will not initialize data.'
}
$exe = Join-Path $MysqlHome 'bin/mysqld.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw "mysqld not found in $MysqlHome" }
Write-Host 'Starting the existing isolated MySQL on 127.0.0.1:13316; press Ctrl+C to stop. No init-file is applied.'
& $exe --no-defaults "--basedir=$MysqlHome" "--datadir=$data" --bind-address=127.0.0.1 --port=13316 --mysqlx=0 --tls-version=TLSv1.2,TLSv1.3 --skip-log-bin --console
exit $LASTEXITCODE
