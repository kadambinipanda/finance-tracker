#requires -Version 7.0
param(
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{7,40}$')][string[]]$Commit,
    [ValidatePattern('^[0-9a-fA-F]{64}$')][string]$Approval
)

$ErrorActionPreference = 'Stop'
$privateUrl = 'https://github.com/kadambinipanda/finance-tracker.git'
$publicUrl = 'https://github.com/kadambinipanda/finance-tracker-portfolio.git'
$publicRef = 'refs/heads/main'
$scanner = 'ghcr.io/gitleaks/gitleaks@sha256:c00b6bd0aeb3071cbcb79009cb16a60dd9e0a7c60e2be9ab65d25e6bc8abbb7f'
$source = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$publicFiles = @(
    '.gitignore', '.github/workflows/ci.yml', 'README.md', 'DECISIONS.md', 'docker-compose.yml',
    'backend/.dockerignore', 'backend/.gitattributes', 'backend/.gitignore', 'backend/Dockerfile',
    'backend/.mvn/wrapper/maven-wrapper.properties', 'backend/mvnw', 'backend/mvnw.cmd', 'backend/pom.xml',
    'frontend/.dockerignore', 'frontend/.gitignore', 'frontend/Dockerfile', 'frontend/index.html', 'frontend/nginx.conf',
    'frontend/package.json', 'frontend/package-lock.json', 'frontend/vite.config.js', 'scripts/Backup-Tracker.ps1'
)
$publicSource = '^(?:backend/src/(?:main|test)/(?:java/[A-Za-z0-9_/-]+\.java|resources/(?:application\.properties|db/migration/[A-Za-z0-9_-]+\.sql))|frontend/src/[A-Za-z0-9_./-]+\.(?:js|jsx|css))$'
$sensitiveText = @(
    '(?i)\b[A-Z0-9.-]+\.ts\.net\b',
    '(?i)(?:[A-Z]:[\\/]+Users[\\/]+|/home/)[^\s/\\]+',
    '\b[A-Z]{5}[0-9]{4}[A-Z]\b',
    '\b[2-9][0-9]{3}[ -][0-9]{4}[ -][0-9]{4}\b',
    '["''][0-9]{10,18}["'']',
    '(?i)\b[A-Z0-9._-]+@(?:oksbi|okaxis|okhdfcbank|okicici|ybl|paytm|upi|axl|ibl|sbi|hdfcbank|icici|ikwik|mbk)\b'
)

function Invoke-Git([string]$Repository, [string[]]$Arguments) {
    & git -C $Repository @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Git could not complete $($Arguments[0])." }
}

function Assert-PublishableChanges([string]$Repository, [string[]]$Comparison) {
    $changes = @(Invoke-Git $Repository (@('diff', '--raw', '--no-abbrev', '--no-renames') + $Comparison))
    foreach ($change in $changes) {
        if ($change -cnotmatch '^:(000000|100644|100755) (000000|100644|100755) [0-9a-f]+ [0-9a-f]+ [AMD]\t([A-Za-z0-9_./-]+)$') {
            throw 'A selected change is not a regular, supported text file.'
        }
        $path = $Matches[3]
        if ($path -cnotin $publicFiles -and ($path -cnotmatch $publicSource -or $path -match '/(?:\.|node_modules/|dist/|target/)')) {
            throw "Path is outside the public source list: $path"
        }
    }
    $stats = @(Invoke-Git $Repository (@('diff', '--numstat', '--no-renames', '--no-ext-diff', '--no-textconv') + $Comparison))
    if ($stats -match '^-\t-\t') { throw 'Selected changes include a binary file.' }
}

function Assert-SafeAddedText([string]$Patch, [string[]]$PrivateValues) {
    $path = ''
    $inHunk = $false
    foreach ($line in Get-Content -LiteralPath $Patch -Encoding utf8) {
        if ($line.StartsWith('diff --git ')) { $path = ''; $inHunk = $false; continue }
        if (-not $inHunk -and $line -match '^\+\+\+ b/(.+)$') { $path = $Matches[1]; continue }
        if ($line.StartsWith('@@ ')) { $inHunk = $true; continue }
        if (-not $inHunk -or -not $path -or -not $line.StartsWith('+')) { continue }

        foreach ($value in $PrivateValues) {
            if ($line.Contains($value, [StringComparison]::OrdinalIgnoreCase)) {
                throw "A value from the local private settings was found in $path. Nothing was pushed."
            }
        }
        foreach ($pattern in $sensitiveText) {
            if ($line -cmatch $pattern) { throw "Possible personal or deployment data in $path. Nothing was pushed." }
        }
        foreach ($email in [regex]::Matches($line, '(?i)\b[A-Z0-9._%+-]+@([A-Z0-9.-]+\.[A-Z]{2,})\b')) {
            if ($email.Groups[1].Value -notmatch '^(?:example\.(?:com|net|org|test)|users\.noreply\.github\.com)$') {
                throw "Possible personal email address in $path. Nothing was pushed."
            }
        }
    }
}

if ((Invoke-Git $source @('remote', 'get-url', 'origin')) -ne $privateUrl) {
    throw 'Run this script in the private Finance Tracker checkout.'
}

$selected = foreach ($revision in $Commit) {
    Invoke-Git $source @('rev-parse', '--verify', "$revision^{commit}")
}
if (@($selected | Select-Object -Unique).Count -ne $Commit.Count) { throw 'List each approved commit once.' }

$parents = @{}
foreach ($revision in $selected) {
    $history = ((Invoke-Git $source @('rev-list', '--parents', '-n', '1', $revision)) -split ' ')
    if ($history.Count -ne 2) { throw 'Select ordinary commits in their intended order. Merge and root commits cannot be synced.' }
    $parents[$revision] = $history[1]
    Assert-PublishableChanges $source @($history[1], $revision, '--')
}

$reviewDirectory = Join-Path $source 'backend/target/public-sync'
Invoke-Git $source @('check-ignore', '-q', '--', 'backend/target/public-sync/') | Out-Null
New-Item -ItemType Directory -Path $reviewDirectory -Force | Out-Null
$reviewDirectory = (Resolve-Path -LiteralPath $reviewDirectory).Path
$scratch = Join-Path $reviewDirectory ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $scratch | Out-Null
$checkout = Join-Path $scratch 'public'

try {
    Invoke-Git $source @('clone', '--quiet', '--no-tags', '--single-branch', '--branch', 'main', '--', $publicUrl, $checkout)
    if ((Invoke-Git $checkout @('remote', 'get-url', '--push', 'origin')) -ne $publicUrl) { throw 'Unexpected public push destination.' }
    $base = Invoke-Git $checkout @('rev-parse', 'HEAD')

    $patch = Join-Path $scratch 'selected.patch'
    foreach ($revision in $selected) {
        Invoke-Git $source @('diff', '--no-ext-diff', '--no-textconv', '--no-renames', '--full-index', '--binary',
            "--output=$patch", $parents[$revision], $revision, '--')
        if ((Get-Item -LiteralPath $patch).Length -eq 0) { throw 'A selected commit has no changes to publish.' }
        Invoke-Git $checkout @('apply', '--index', '--whitespace=error', '--', $patch)
    }

    Assert-PublishableChanges $checkout @('--cached', 'HEAD', '--')
    $review = Join-Path $scratch 'review.patch'
    Invoke-Git $checkout @('diff', '--cached', '--check', 'HEAD', '--')
    Invoke-Git $checkout @('diff', '--cached', '--no-ext-diff', '--no-textconv', '--no-renames', '--full-index',
        "--output=$review", 'HEAD', '--')
    if ((Get-Item -LiteralPath $review).Length -eq 0) { throw 'No public changes result from the selected commits.' }

    $privateValues = @(foreach ($file in @('.env', '.env.local', '.env.public-sync')) {
        $settings = Join-Path $source $file
        if (-not (Test-Path -LiteralPath $settings -PathType Leaf)) { continue }
        foreach ($line in Get-Content -LiteralPath $settings -Encoding utf8) {
            if ($line -match '^\s*(?:export\s+)?([A-Z0-9_]*(?:PASSWORD|SECRET|TOKEN|EMAIL|API_KEY|PRIVATE_KEY|FRONTEND_ORIGIN|PRIVATE_TEXT(?:_[0-9]+)?))\s*=\s*(.+)$') {
                $setting = $Matches[2].Trim().Trim('"').Trim("'")
                $values = if ($Matches[1] -eq 'FRONTEND_ORIGIN') { $setting.Split(',') } else { $setting }
                foreach ($value in $values) {
                    $value = $value.Trim()
                    if ($value.Length -ge 6 -and $value -notmatch '^https?://(?:localhost|127\.0\.0\.1)(?::\d+)?$') { $value }
                }
            }
        }
    })
    Assert-SafeAddedText $review $privateValues

    $changed = @(Invoke-Git $checkout @('diff', '--cached', '--name-only', '--diff-filter=AM', 'HEAD', '--'))
    if ($changed.Count) {
        & { foreach ($path in $changed) { "===== $path"; Invoke-Git $checkout @('show', ":$path") } } |
            & docker run --rm -i --network none $scanner stdin --redact=100 --no-banner --no-color
        if ($LASTEXITCODE -ne 0) { throw 'Secret screening did not pass. Nothing was pushed.' }
    }

    $tree = Invoke-Git $checkout @('write-tree')
    $material = [Text.Encoding]::UTF8.GetBytes((@($publicUrl, $publicRef, $base, $tree) + $selected) -join "`n")
    $fingerprint = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($material)).ToLowerInvariant()
    if (-not $Approval) {
        $reviewPath = Join-Path $reviewDirectory "$fingerprint.patch"
        Copy-Item -LiteralPath $review -Destination $reviewPath
        Invoke-Git $checkout @('diff', '--cached', '--stat', 'HEAD', '--')
        Write-Host "Public review patch: $reviewPath"
        $commitArgs = ($selected | ForEach-Object { "'$_'" }) -join ','
        Write-Host "After reviewing the patch, publish with:"
        Write-Host ".\scripts\Sync-PublicPortfolio.ps1 -Commit $commitArgs -Approval $fingerprint"
        return
    }
    if ($fingerprint -ne $Approval) { throw 'This approval no longer matches the selected changes and current public branch. Preview again.' }

    Invoke-Git $checkout @('-c', 'user.name=kadambinipanda', '-c', 'user.email=70250909+kadambinipanda@users.noreply.github.com',
        'commit', '--quiet', '--no-gpg-sign', '-m', 'Sync reviewed Finance Tracker changes')
    $identity = @(Invoke-Git $checkout @('log', '-1', '--format=%an%n%ae%n%cn%n%ce'))
    $expectedIdentity = @('kadambinipanda', '70250909+kadambinipanda@users.noreply.github.com') * 2
    if ((Invoke-Git $checkout @('rev-parse', 'HEAD^{tree}')) -ne $tree -or (Invoke-Git $checkout @('rev-parse', 'HEAD^')) -ne $base) {
        throw 'The candidate commit differs from the approved tree or public base.'
    }
    if (($identity -join "`n") -cne ($expectedIdentity -join "`n")) { throw 'Unexpected public author or committer metadata. Nothing was pushed.' }
    $message = (Invoke-Git $checkout @('log', '-1', '--format=%B')) -join "`n"
    if ($message.TrimEnd() -cne 'Sync reviewed Finance Tracker changes') { throw 'Unexpected public commit message. Nothing was pushed.' }
    $remote = Invoke-Git $checkout @('ls-remote', '--heads', 'origin', $publicRef)
    if (($remote -split '\s+')[0] -ne $base) { throw 'The public branch moved. Preview again.' }
    Invoke-Git $checkout @('push', 'origin', "HEAD:$publicRef")
    $published = Invoke-Git $checkout @('rev-parse', 'HEAD')
    $remote = Invoke-Git $checkout @('ls-remote', '--heads', 'origin', $publicRef)
    if (($remote -split '\s+')[0] -ne $published) { throw 'The push returned successfully, but public main could not be verified.' }
    Write-Host "Published $published to $publicUrl"
} finally {
    $item = Get-Item -LiteralPath $scratch
    if ($item.Parent.FullName -eq $reviewDirectory -and $item.Name -match '^[0-9a-f]{32}$' -and
        -not ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        Remove-Item -LiteralPath $item.FullName -Recurse -Force
    }
}
