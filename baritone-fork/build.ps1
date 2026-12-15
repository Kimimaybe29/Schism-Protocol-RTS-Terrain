param(
    [string]$Checkout = "",
    [string]$JavaHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$upstream = 'https://github.com/cabaletta/baritone.git'
$tag = 'v1.20.0'
$pinned = '25111daedf1d59e6a8dfb5a3e61885cdb8d953df'
$repo = Split-Path -Parent $PSScriptRoot
$patch = Join-Path $PSScriptRoot 'session-navigation.patch'
if (!$Checkout) {
    $Checkout = Join-Path (Split-Path -Parent $repo) 'Schismata-Baritone-Source'
}
$Checkout = [IO.Path]::GetFullPath($Checkout)
if (!$JavaHome -or !(Test-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe'))) {
    throw 'Set JAVA_HOME to a Java 25 JDK, or pass -JavaHome.'
}
$env:JAVA_HOME = $JavaHome
$gitCommand = Get-Command git.exe -ErrorAction SilentlyContinue
$git = if ($gitCommand) { $gitCommand.Source } else { 'C:\Program Files\Git\cmd\git.exe' }
if (!(Test-Path -LiteralPath $git)) { throw 'Git for Windows is required.' }
$env:PATH = (Join-Path $JavaHome 'bin') + ';' + (Split-Path -Parent $git) + ';' + $env:PATH

function GitChecked([string[]] $Items) {
    & $git @Items
    if ($LASTEXITCODE -ne 0) { throw "Git command failed ($LASTEXITCODE)." }
}

if (!(Test-Path -LiteralPath $Checkout)) {
    GitChecked @('clone', '--depth', '1', '--branch', $tag, $upstream, $Checkout)
}
Push-Location -LiteralPath $Checkout
try {
    $locked = (GitChecked @('rev-parse', "$tag^{commit}")).Trim()
    if ($locked -ne $pinned) { throw "Unexpected Baritone tag commit: $locked" }

    & $git apply --reverse --check --whitespace=nowarn $patch 2>$null
    if ($LASTEXITCODE -ne 0) {
        $head = (GitChecked @('rev-parse', 'HEAD')).Trim()
        if ($head -ne $pinned -or @(GitChecked @('status', '--porcelain', '--untracked-files=no')).Count) {
            throw 'Checkout has different changes. Use a fresh -Checkout path; no files were overwritten.'
        }
        GitChecked @('apply', '--check', '--whitespace=nowarn', $patch)
        GitChecked @('apply', '--whitespace=nowarn', $patch)
    }

    & .\gradlew.bat :fabric:remapJar -Pavailable_loaders=fabric --no-daemon --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Baritone Fabric build failed.' }
    $candidate = Get-ChildItem -LiteralPath 'fabric/build/libs' -Filter 'baritone-fabric-*.jar' |
        Where-Object Name -NotMatch '-dev' | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if (!$candidate) { throw 'Fabric build produced no release JAR.' }
    $entries = & (Join-Path $JavaHome 'bin/jar.exe') tf $candidate.FullName
    if ($LASTEXITCODE -ne 0 -or 'baritone/SchismataSession.class' -notin $entries -or
        'LICENSE-Baritone.txt' -notin $entries -or ($entries -match '^META-INF/jars/nether-pathfinder.*\.jar
        throw 'Not the expected modified Baritone Fabric JAR.'
    }
    $lib = Join-Path $repo 'libs'
    [void][IO.Directory]::CreateDirectory($lib)
    $target = Join-Path $lib 'baritone-schismata-fabric.jar'
    Copy-Item -LiteralPath $candidate.FullName -Destination $target
    Get-FileHash -Algorithm SHA256 -LiteralPath $target
} finally {
    Pop-Location
}
)) {
        throw 'Not the expected modified Baritone Fabric JAR.'
    }
    $lib = Join-Path $repo 'libs'
    [void][IO.Directory]::CreateDirectory($lib)
    $target = Join-Path $lib 'baritone-schismata-fabric.jar'
    Copy-Item -LiteralPath $candidate.FullName -Destination $target
    Get-FileHash -Algorithm SHA256 -LiteralPath $target
} finally {
    Pop-Location
}
