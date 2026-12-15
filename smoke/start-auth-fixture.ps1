param(
    [string]$FabricServerSource='D:\26.3',
    [string]$JavaHome='C:\Program Files\Zulu\zulu-25',
    [int]$Port=25576
)
$ErrorActionPreference='Stop'
if($Port -eq 25565){throw 'Use a separate local port; do not start this fixture on the original server port.'}
if(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) {
    throw "Port $Port already has a server; nothing was changed."
}

$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$fixture=(New-Item -ItemType Directory -Path (Join-Path $repo ('build/auth-fixture-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff')))).FullName
$launcher='fabric-server-mc.26.3-loader.0.20.1-launcher.1.1.2.jar'
Copy-Item -LiteralPath (Join-Path $FabricServerSource $launcher) -Destination $fixture
foreach($name in '.fabric','libraries','versions') {
    $seed=Join-Path $FabricServerSource $name
    if(Test-Path -LiteralPath $seed){Copy-Item -LiteralPath $seed -Destination $fixture -Recurse}
}
$eula=Join-Path $FabricServerSource 'eula.txt'
if(!(Select-String -LiteralPath $eula -Pattern '^eula=true$' -Quiet)){
    throw 'The source test server has no acknowledged EULA.'
}
Copy-Item -LiteralPath $eula -Destination $fixture
@"
server-ip=127.0.0.1
server-port=$Port
online-mode=true
enforce-secure-profile=true
level-name=schismata-auth
level-seed=20261215
max-players=4
view-distance=6
simulation-distance=5
motd=Schismata private online account verification
"@ | Set-Content -LiteralPath (Join-Path $fixture 'server.properties') -Encoding ascii
Write-Output "Private online-mode fixture: 127.0.0.1:$Port"
Write-Output "Save and exit with the server console command: stop"
Push-Location -LiteralPath $fixture
try {
    & (Join-Path $JavaHome 'bin/java.exe') -Xmx2G -jar "./$launcher" -nogui
    if($LASTEXITCODE){throw "Auth fixture launcher exited with $LASTEXITCODE"}
} finally {
    Pop-Location
}
