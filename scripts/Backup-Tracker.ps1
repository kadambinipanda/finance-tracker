param(
    [Parameter(Mandatory = $true)][string]$Destination,
    [string]$ComposeFile = (Join-Path $PSScriptRoot '../docker-compose.yml'),
    [switch]$VerifyRestore
)

$ErrorActionPreference = 'Stop'

function Invoke-Docker([string[]]$Arguments) {
    & docker @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Docker failed while running $($Arguments[0])." }
}

$compose = (Resolve-Path -LiteralPath $ComposeFile).Path
$directory = (Resolve-Path -LiteralPath $Destination).Path
if (!(Test-Path -LiteralPath $directory -PathType Container)) { throw 'Choose an existing backup directory.' }
$suffix = [Guid]::NewGuid().ToString('N').Substring(0, 12)
$temporary = "/tmp/tracker-$suffix.dump"
$archive = Join-Path $directory "finance-$(Get-Date -Format 'yyyyMMdd-HHmmss')-$suffix.dump"
$container = (Invoke-Docker -Arguments @('compose','-f',$compose,'ps','-q','db')).Trim()
if (!$container) { throw 'Start the Finance Tracker database first.' }

try {
    Invoke-Docker -Arguments @('exec',$container,'pg_dump','-U','finance','-d','finance','-Fc','-f',$temporary)
    Invoke-Docker -Arguments @('cp',"${container}:$temporary",$archive)
} finally {
    & docker exec $container rm -f -- $temporary | Out-Null
}

if ($VerifyRestore) {
    $restore = "tracker-restore-$suffix"
    $started = $false
    try {
        Invoke-Docker -Arguments @('run','--rm','-d','--name',$restore,'--network','none','-e','POSTGRES_HOST_AUTH_METHOD=trust','postgres:16') | Out-Null
        $started = $true
        $ready = $false
        for ($attempt = 0; $attempt -lt 30; $attempt++) {
            & docker exec $restore pg_isready -q -h 127.0.0.1 -U postgres
            if ($LASTEXITCODE -eq 0) { $ready = $true; break }
            Start-Sleep -Seconds 1
        }
        if (!$ready) { throw 'The isolated restore database did not start.' }
        Invoke-Docker -Arguments @('cp',$archive,"${restore}:/tmp/finance.dump")
        Invoke-Docker -Arguments @('exec',$restore,'pg_restore','-U','postgres','-d','postgres','--no-owner','--no-acl','--exit-on-error','/tmp/finance.dump')
        Invoke-Docker -Arguments @('exec',$restore,'psql','-U','postgres','-d','postgres','-v','ON_ERROR_STOP=1','-Atc','SELECT count(*) FROM users') | Out-Null
        'Verified the backup by restoring it to an isolated PostgreSQL container.'
    } finally {
        if ($started) { & docker stop $restore | Out-Null }
    }
}

"Saved backup to $archive"
