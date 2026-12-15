param(
    [Parameter(Mandatory=$true)][string]$ProtocolJar,
    [string]$BaritoneJar,
    [string]$FabricServerSource='D:\26.3',
    [string]$JavaHome='C:\Program Files\Zulu\zulu-25',
    [int]$Port=25575,
    [switch]$ManualLaunch,
    [switch]$ExistingServer,
    [string]$IasJar,
    [string[]]$ExtraClientMods
)
$ErrorActionPreference='Stop'
if($ExistingServer){$Port=25565}
$repo=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$java=Join-Path $JavaHome 'bin/java.exe'
$javac=Join-Path $JavaHome 'bin/javac.exe'
$jar=Join-Path $JavaHome 'bin/jar.exe'
$launcher='fabric-server-mc.26.3-loader.0.20.1-launcher.1.1.2.jar'
$root=(New-Item -ItemType Directory -Force -Path (Join-Path $repo ('build/smoke-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff')))).FullName
$world=(New-Item -ItemType Directory -Path (Join-Path $root 'server')).FullName
$game=(New-Item -ItemType Directory -Path (Join-Path $root 'client')).FullName
$signals=(New-Item -ItemType Directory -Path (Join-Path $root 'signals')).FullName
$tmp=(New-Item -ItemType Directory -Path (Join-Path $game 'tmp')).FullName
$classes=(New-Item -ItemType Directory -Path (Join-Path $root 'classes')).FullName
$protocol=(Resolve-Path -LiteralPath $ProtocolJar).Path
$bars=@()
if($BaritoneJar){$bars+= (Resolve-Path -LiteralPath $BaritoneJar).Path}
if($IasJar){
    $ias=(Resolve-Path -LiteralPath $IasJar).Path
    if((Get-FileHash -LiteralPath $ias).Hash -ne '208513E19E1A05C8F8C9927994479F9C300E6EC359A5E5D7DB1AB1ED845A0947'){
        throw 'Expected the published IAS 9.0.8+26.3 Fabric JAR for the login UI test.'
    }
    $bars+=$ias
}
$assets=(Join-Path $env:USERPROFILE '.gradle/caches/fabric-loom/assets').Replace('\','/')
foreach($extra in $ExtraClientMods) { $bars+=(Resolve-Path -LiteralPath $extra).Path }
$oldJava=$env:JAVA_HOME
$env:JAVA_HOME=$JavaHome
$oldAudio=$env:ALSOFT_DRIVERS
$env:ALSOFT_DRIVERS='null'
$server=$null
$client=$null

function Wait-Until([scriptblock]$Predicate,[int]$Seconds,[string]$Failure) {
    $deadline=[DateTime]::UtcNow.AddSeconds($Seconds)
    while(-not (& $Predicate)) {
        if([DateTime]::UtcNow -gt $deadline){throw $Failure}
        Start-Sleep -Milliseconds 250
    }
}

function LogHas([string]$Path,[string]$Pattern) {
    if(!(Test-Path -LiteralPath $Path)){return $false}
    return [bool](Select-String -LiteralPath $Path -Pattern $Pattern -Quiet)
}

try {
    Write-Output "Test output: $root"
    Push-Location -LiteralPath $repo
    try {
        & .\gradlew.bat --offline --console=plain --max-workers=2 -I (Join-Path $PSScriptRoot 'export.gradle') "-Dschism.smoke.out=$root" ':fabric:exportSmokeClassPath'
        if($LASTEXITCODE -ne 0){throw 'Could not export Fabric test classpath'}
    } finally { Pop-Location }
    $cp=(Get-Content -LiteralPath (Join-Path $root 'classpath.txt') -Raw).Trim()
    $all=(@($cp,$protocol)+$bars)-join ';'
    $compile=Join-Path $root 'compile.args'
    ('-proc:none -classpath "'+$all.Replace('\','/')+'" -d "'+$classes.Replace('\','/')+'" "'+(Join-Path $PSScriptRoot 'SingleClientSmoke.java').Replace('\','/')+'"') | Set-Content -LiteralPath $compile -Encoding ascii
    & $javac "@$compile"
    if($LASTEXITCODE -ne 0){throw 'Smoke compile failed'}
    '{"schemaVersion":1,"id":"schismsmoke","version":"1.0.0","environment":"client","entrypoints":{"fabric-client-gametest":["schism.smoke.SingleClientSmoke"]}}' |
        Set-Content -LiteralPath (Join-Path $classes 'fabric.mod.json') -Encoding ascii
    $testMod=Join-Path $root 'smoke.jar'
    & $jar cf $testMod -C $classes .
    if($LASTEXITCODE -ne 0){throw 'Smoke packaging failed'}

    if($ExistingServer) {
        $actual=(Resolve-Path -LiteralPath $FabricServerSource).Path
        if(! (LogHas (Join-Path $actual 'server.properties') '^online-mode=false$')) {throw 'The existing server is not configured for offline test identities.'}
        if(! (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)) {
            $si=[Diagnostics.ProcessStartInfo]::new($java)
            $si.WorkingDirectory=$actual
            $si.UseShellExecute=$false
            $si.CreateNoWindow=$true
            $si.RedirectStandardInput=$true
            foreach($arg in '-Xmx2G','-jar',("./"+$launcher),'-nogui'){$si.ArgumentList.Add($arg)}
            $server=[Diagnostics.Process]::Start($si)
            Wait-Until {
                if($server.HasExited){throw "Actual server exited: $($server.ExitCode)"}
                [bool](Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
            } 120 'Existing server did not boot'
            Write-Output "Started original Fabric server for this run (PID $($server.Id))."
        } else { Write-Output 'Reusing existing localhost 25565 listener; it will not be stopped by the test.' }
    } else {
    # A read-only copy of the launcher and runtime caches. Never copy the user's world, whitelist, ops, or properties.
    Copy-Item -LiteralPath (Join-Path $FabricServerSource $launcher) -Destination $world
    foreach($cache in 'libraries','versions','.fabric') {
        $source=Join-Path $FabricServerSource $cache
        if(Test-Path -LiteralPath $source){Copy-Item -LiteralPath $source -Destination $world -Recurse}
    }
    $existingEula=Join-Path $FabricServerSource 'eula.txt'
    if(-not (LogHas $existingEula '^eula=true$')){throw 'Existing launcher has no acknowledged EULA'}
    Copy-Item -LiteralPath $existingEula -Destination $world
    @"
server-ip=127.0.0.1
server-port=$Port
online-mode=false
white-list=false
enforce-secure-profile=false
level-name=smoke-world
level-seed=20261215
level-type=minecraft:normal
max-players=5
gamemode=survival
difficulty=easy
spawn-protection=0
view-distance=6
simulation-distance=6
motd=Schismata isolated test
"@ | Set-Content -LiteralPath (Join-Path $world 'server.properties') -Encoding ascii
    $si=[Diagnostics.ProcessStartInfo]::new($java)
    $si.WorkingDirectory=$world
    $si.UseShellExecute=$false
    $si.CreateNoWindow=$true
    $si.RedirectStandardInput=$true
    foreach($arg in '-Xmx2G','-XX:ActiveProcessorCount=4','-jar',("./"+$launcher),'-nogui'){$si.ArgumentList.Add($arg)}
    $server=[Diagnostics.Process]::Start($si)
    $serverLog=Join-Path $world 'logs/latest.log'
    Wait-Until {
        if($server.HasExited){throw "Fixture server exited: $($server.ExitCode)"}
        LogHas $serverLog 'Done \('
    } 120 'Isolated server did not boot'
    }

    @"
commonProperties
	fabric.development=true
	fabric.defaultModDistributionNamespace=official
	fabric.defaultMixinRemapType=static
"@ | Set-Content -LiteralPath (Join-Path $game 'launch.cfg') -Encoding ascii
    @"
version:5023
onboardAccessibility:false
lang:en_us
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
enableVsync:false
maxFps:60
soundCategory_master:0.0
"@ | Set-Content -LiteralPath (Join-Path $game 'options.txt') -Encoding ascii
    $withTests=($all+';'+$testMod).Replace('\','/')
    $signalUnix=$signals.Replace('\','/')
    @"
-Xms256m -Xmx3G -XX:ActiveProcessorCount=4 --enable-native-access=ALL-UNNAMED
-Duser.home=. -Djava.io.tmpdir=tmp -Dorg.lwjgl.system.SharedLibraryExtractPath=tmp
-Dfabric.dli.env=client -Dfabric.dli.config=launch.cfg
-Dfabric.dli.main=net.fabricmc.loader.impl.launch.knot.KnotClient
-Dfabric.client.gametest -Dfabric.client.gametest.modid=schismsmoke
-Dschism.smoke.port=$Port -Dschism.smoke.existing=$($ExistingServer.IsPresent) -Dschism.smoke.ias=$([bool]$IasJar) -Dschism.smoke.signals="$signalUnix"
-classpath "$withTests"
net.fabricmc.devlaunchinjector.Main
--gameDir . --version 26.3 --assetIndex 26.3-34 --assetsDir "$assets" --accessToken 0 --username SchismSmoke --width 1024 --height 640 --offlineDeveloperMode
"@ | Set-Content -LiteralPath (Join-Path $game 'run.args') -Encoding ascii
    $out=Join-Path $game 'out.log'
    $err=Join-Path $game 'err.log'
    if($ManualLaunch) {
        $client=Start-Process -FilePath $java -WindowStyle Hidden -WorkingDirectory $game -ArgumentList '@run.args' -RedirectStandardOutput $out -RedirectStandardError $err -PassThru
    } else {
        $helper=Join-Path $root 'loom-run.ps1'
        @'
param($Repo,$TestMod,$Baritone,$Game,$Signals,$Port,$LoomInit,$Existing,$Ias)
Set-Location -LiteralPath $Repo
& .\gradlew.bat --no-daemon --offline --console=plain --max-workers=2 -I $LoomInit "-Dschism.smoke.game=$Game" "-Dschism.smoke.testMod=$TestMod" "-Dschism.smoke.baritone=$Baritone" "-Dschism.smoke.signals=$Signals" "-Dschism.smoke.port=$Port" "-Dschism.smoke.existing=$Existing" "-Dschism.smoke.ias=$Ias" ':fabric:runClient'
exit $LASTEXITCODE
'@ | Set-Content -LiteralPath $helper -Encoding utf8
        $ps=(Get-Process -Id $PID).Path
        $loomOptions=@('-NoLogo','-NoProfile','-File',$helper,$repo,$testMod,($bars -join [IO.Path]::PathSeparator),$game,$signals,[string]$Port,(Join-Path $PSScriptRoot 'loom.gradle'),[string]$ExistingServer.IsPresent,[string][bool]$IasJar) | ForEach-Object{'"'+$_+'"'}
        $client=Start-Process -FilePath $ps -WindowStyle Hidden -WorkingDirectory $game -ArgumentList ($loomOptions -join ' ') -RedirectStandardOutput $out -RedirectStandardError $err -PassThru
    }
    Write-Output "Client launcher PID $($client.Id)"
    function ClientSignal([string]$Name){
        if(Test-Path -LiteralPath (Join-Path $signals 'failed')){throw (Get-Content -Raw -LiteralPath (Join-Path $signals 'failed'))}
        if($client.HasExited -and !(Test-Path -LiteralPath (Join-Path $signals $Name))){throw "Single-client smoke exited: $($client.ExitCode)"}
        Test-Path -LiteralPath (Join-Path $signals $Name)
    }
    if($ExistingServer) {
        Wait-Until {ClientSignal 'done'} 210 'Original-server validation did not produce results'
        if(!$client.WaitForExit(45000) -or $client.ExitCode -ne 0){throw 'Original-server validation did not exit cleanly'}
        Get-Content -LiteralPath $out | Select-String 'SCHISM SMOKE'
        exit 0
    }
    Wait-Until {ClientSignal 'joined'} 180 'Players did not connect'
    $server.StandardInput.WriteLine('forceload add -16 -16 47 15')
    $server.StandardInput.Flush()
    Start-Sleep -Seconds 2
    foreach($command in @(
        'fill -5 183 -7 29 183 7 minecraft:stone',
        'fill -5 184 -7 29 186 7 minecraft:air',
        'fill 12 184 -4 12 185 -2 minecraft:stone',
        'setblock 22 184 3 minecraft:dirt',
        'setblock 16 184 0 minecraft:dirt',
        'tp SchismataOne 0.5 184 3.5 -90 0',
        'tp SchismataTwo 0.5 184 -2.5 -90 0',
        'tp SchismataView 3.5 184 0.5 -90 0',
        'say SCHISM_FIXTURE_PLACED'
    )) {$server.StandardInput.WriteLine($command)}
    $server.StandardInput.Flush()
    Wait-Until {LogHas $serverLog 'SCHISM_FIXTURE_PLACED'} 20 'Did not place fixture'
    Set-Content -LiteralPath (Join-Path $signals 'placed') -Value 'true'
    Wait-Until {ClientSignal 'verify-server'} 180 'No confirmed movement and mining'
    foreach($command in @(
        'data get entity SchismataOne Pos',
        'data get entity SchismataTwo Pos',
        'data get entity SchismataView Pos',
        'execute if block 16 184 0 minecraft:air if entity @a[name=SchismataView,x=13,y=183,z=0,dx=3,dy=2,dz=1] run say SCHISM_FOREGROUND_VERIFIED',
        'execute if block 22 184 3 minecraft:air run say SCHISM_MINING_VERIFIED',
        'execute if entity @a[name=SchismataOne,x=19,y=183,z=3,dx=3,dy=2,dz=1] if entity @a[name=SchismataTwo,x=22,y=183,z=-3,dx=2,dy=2,dz=1] run say SCHISM_POSITIONS_VERIFIED'
    )) {$server.StandardInput.WriteLine($command)}
    $server.StandardInput.Flush()
    Wait-Until { (LogHas $serverLog 'SCHISM_MINING_VERIFIED') -and (LogHas $serverLog 'SCHISM_POSITIONS_VERIFIED') -and (LogHas $serverLog 'SCHISM_FOREGROUND_VERIFIED') } 20 'Server did not confirm positions and mining'
    Set-Content -LiteralPath (Join-Path $signals 'verified-server') -Value 'confirmed'
    Wait-Until {ClientSignal 'prepare-combat'} 60 'Did not reach typed combat smoke'
    foreach($command in @(
        'setblock 16 184 2 minecraft:dirt',
        'setblock 18 184 2 minecraft:dirt',
        'setblock 17 184 4 minecraft:sand',
        'summon minecraft:husk 18.5 184 0.5 {NoAI:1b,Health:1.0f,PersistenceRequired:1b,Tags:["schism_test_hostile"]}',
        'summon minecraft:sheep 18.5 184 -2.5 {NoAI:1b,Health:1.0f,PersistenceRequired:1b,Tags:["schism_test_sheep"]}',
        'summon minecraft:sheep 20.5 184 -2.5 {NoAI:1b,Health:1.0f,PersistenceRequired:1b,Tags:["schism_test_sheep"]}',
        'summon minecraft:cow 19.5 184 -4.5 {NoAI:1b,PersistenceRequired:1b,Tags:["schism_test_untargeted"]}',
        'damage SchismataView 2 minecraft:generic',
        'say SCHISM_COMBAT_PLACED'
    )) {$server.StandardInput.WriteLine($command)}
    $server.StandardInput.Flush()
    Wait-Until {LogHas $serverLog 'SCHISM_COMBAT_PLACED'} 20 'Did not place combat fixture'
    Set-Content -LiteralPath (Join-Path $signals 'combat-placed') -Value 'true'
    Wait-Until {ClientSignal 'verify-combat'} 120 'Did not complete typed combat and mining'
    $server.StandardInput.WriteLine('execute unless entity @e[tag=schism_test_hostile] unless entity @e[tag=schism_test_sheep] if entity @e[tag=schism_test_untargeted] if block 16 184 2 minecraft:air if block 18 184 2 minecraft:air if block 17 184 4 minecraft:sand run say SCHISM_TYPED_ORDERS_VERIFIED')
    $server.StandardInput.Flush()
    Wait-Until {LogHas $serverLog 'SCHISM_TYPED_ORDERS_VERIFIED'} 16 'Server did not confirm typed attack/mining or preserved non-targets'
    Set-Content -LiteralPath (Join-Path $signals 'combat-verified') -Value 'true'
    Wait-Until {ClientSignal 'prepare-terrain'} 60 'Did not reach remote-terrain smoke'
    $server.StandardInput.WriteLine('forceload add 288 -16 367 15')
    $server.StandardInput.Flush()
    Start-Sleep -Seconds 2
    foreach($command in @(
        'fill 291 183 -9 360 183 9 minecraft:stone',
        'fill 291 184 -9 360 186 9 minecraft:air',
        'setblock 322 183 2 minecraft:gold_block',
        'fill 309 194 -5 333 194 5 minecraft:stone',
        'tp SchismataTwo 319.5 184 0.5 -90 0',
        'say SCHISM_TERRAIN_PLACED'
    )) {$server.StandardInput.WriteLine($command)}
    $server.StandardInput.Flush()
    Wait-Until {LogHas $serverLog 'SCHISM_TERRAIN_PLACED'} 20 'Could not place remote terrain fixture'
    Set-Content -LiteralPath (Join-Path $signals 'terrain-placed') -Value 'true'
    Wait-Until {ClientSignal 'verify-terrain'} 105 'Did not complete remote terrain smoke'
    foreach($command in @(
        'data get entity SchismataTwo Pos',
        'execute if entity @a[name=SchismataOne,x=19,y=183,z=3,dx=4,dy=2,dz=1] if entity @a[name=SchismataTwo,x=337,y=183,z=0,dx=4,dy=2,dz=1] run say SCHISM_TERRAIN_VERIFIED'
    )) {$server.StandardInput.WriteLine($command)}
    $server.StandardInput.Flush()
    Wait-Until {LogHas $serverLog 'SCHISM_TERRAIN_VERIFIED'} 20 'Server did not confirm unchanged foreground and moving donor'
    Set-Content -LiteralPath (Join-Path $signals 'terrain-verified') -Value 'true'
    if(!($ExtraClientMods | Where-Object { $_ -and (Split-Path -Leaf $_) -match '^(voxy|sodium|distanthorizons|selective)' })) {
        Wait-Until {ClientSignal 'prepare-cave'} 42 'Did not reach cave/layer fixture'
        foreach($command in @(
            'fill 309 167 -8 337 167 8 minecraft:lime_concrete',
            'fill 309 168 -8 337 184 8 minecraft:air',
            'fill 309 172 -8 337 173 8 minecraft:red_concrete',
            'fill 331 168 -5 331 171 5 minecraft:blue_concrete',
            'fill 330 167 -5 330 167 5 minecraft:sea_lantern',
            'tp SchismataTwo 321.5 168 0.5 -90 0',
            'say SCHISM_CAVE_PLACED'
        )) {$server.StandardInput.WriteLine($command)}
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_CAVE_PLACED'} 16 'Could not place cave fixture'
        Set-Content -LiteralPath (Join-Path $signals 'cave-placed') -Value 'true'
        Wait-Until {ClientSignal 'prepare-batch'} 150 'Did not complete cave/layer fixture'
        foreach($command in @(
            'fill 17 183 1 38 183 5 minecraft:stone',
            'fill 17 184 1 38 188 5 minecraft:air',
            'setblock 22 183 3 minecraft:dirt',
            'setblock 28 183 3 minecraft:dirt',
            'setblock 34 183 3 minecraft:dirt',
            'setblock 29 183 4 minecraft:sandstone',
            'tp SchismataOne 20.5 184 3.5 -90 0',
            'say SCHISM_BATCH_PLACED'
        )) {$server.StandardInput.WriteLine($command)}
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_BATCH_PLACED'} 16 'Could not place embedded targets'
        Set-Content -LiteralPath (Join-Path $signals 'batch-placed') -Value 'true'
        Wait-Until {ClientSignal 'verify-batch'} 82 'Batch did not break all distant targets'
        $server.StandardInput.WriteLine('execute if block 22 183 3 minecraft:air if block 28 183 3 minecraft:air if block 34 183 3 minecraft:air if block 29 183 4 minecraft:sandstone if block 33 183 4 minecraft:stone run say SCHISM_LONG_BATCH_VERIFIED')
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_LONG_BATCH_VERIFIED'} 16 'Server did not confirm all and only matching embedded blocks'
        Set-Content -LiteralPath (Join-Path $signals 'batch-verified') -Value 'true'
        Wait-Until {ClientSignal 'prepare-ordinary'} 30 'Did not reach simple mine regression'
        foreach($command in @(
            'fill 17 183 1 38 183 5 minecraft:stone',
            'fill 17 184 1 38 188 5 minecraft:air',
            'setblock 33 184 4 minecraft:oak_slab',
            'setblock 33 184 5 minecraft:cobblestone',
            'tp SchismataOne 23.5 184 3.5 -90 0',
            'say SCHISM_ORDINARY_PLACED'
        )) {$server.StandardInput.WriteLine($command)}
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_ORDINARY_PLACED'} 16 'Could not place exact single-target fixture'
        Set-Content -LiteralPath (Join-Path $signals 'ordinary-placed') -Value 'true'
        Wait-Until {ClientSignal 'verify-ordinary'} 65 'Ordinary mining target did not complete'
        $server.StandardInput.WriteLine('execute if block 33 184 4 minecraft:air if block 33 184 5 minecraft:cobblestone run say SCHISM_ORDINARY_VERIFIED')
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_ORDINARY_VERIFIED'} 16 'Server did not confirm the exact single target'
        Set-Content -LiteralPath (Join-Path $signals 'ordinary-verified') -Value 'true'
        Wait-Until {ClientSignal 'prepare-blueprint'} 25 'Did not reach blueprint fixture'
        foreach($command in @(
            'fill 17 183 0 40 183 7 minecraft:stone',
            'fill 17 184 0 40 189 7 minecraft:air',
            'setblock 32 184 5 minecraft:gold_block',
            'item replace entity SchismataOne hotbar.0 with minecraft:cobblestone 4',
            'tp SchismataOne 20.5 184 3.5 -90 0',
            'say SCHISM_BLUEPRINT_PLACED'
        )) {$server.StandardInput.WriteLine($command)}
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_BLUEPRINT_PLACED'} 16 'Could not set up the blueprint fixture'
        Set-Content -LiteralPath (Join-Path $signals 'blueprint-placed') -Value 'true'
        Wait-Until {ClientSignal 'verify-blueprint-preview'} 40 'No blueprint preview'
        $server.StandardInput.WriteLine('execute if block 31 184 3 minecraft:air if block 33 184 3 minecraft:air if block 32 184 5 minecraft:gold_block run say SCHISM_BLUEPRINT_GHOST_VERIFIED')
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_BLUEPRINT_GHOST_VERIFIED'} 16 'Preview unexpectedly changed the world'
        Set-Content -LiteralPath (Join-Path $signals 'blueprint-preview-verified') -Value 'true'
        Wait-Until {ClientSignal 'verify-blueprint-built'} 65 'Physical construction did not complete'
        $server.StandardInput.WriteLine('execute if block 31 184 3 minecraft:cobblestone if block 33 184 3 minecraft:cobblestone if block 32 184 5 minecraft:gold_block run say SCHISM_BLUEPRINT_BUILD_VERIFIED')
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_BLUEPRINT_BUILD_VERIFIED'} 16 'Server did not confirm physical construction'
        Set-Content -LiteralPath (Join-Path $signals 'blueprint-built-verified') -Value 'true'
        Wait-Until {ClientSignal 'verify-blueprint-removed'} 58 'Physical dismantling did not complete'
        $server.StandardInput.WriteLine('execute if block 31 184 3 minecraft:air if block 33 184 3 minecraft:air if block 32 184 5 minecraft:gold_block run say SCHISM_BLUEPRINT_REMOVE_VERIFIED')
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_BLUEPRINT_REMOVE_VERIFIED'} 16 'Server did not confirm exact dismantling'
        Set-Content -LiteralPath (Join-Path $signals 'blueprint-removed-verified') -Value 'true'
    }
    if($ExtraClientMods | Where-Object { $_ -and (Split-Path -Leaf $_) -match '^(voxy|distanthorizons)' }) {
        Wait-Until {ClientSignal 'prove-lod'} 65 'LOD proof warmup expired'
        $server.StandardInput.WriteLine('forceload add 560 -16 607 15')
        $server.StandardInput.Flush()
        Start-Sleep -Seconds 2
        foreach($command in 'fill 563 104 -4 595 104 4 minecraft:stone','tp SchismataOne 570 105 0','tp SchismataTwo 580 105 0','tp SchismataView 590 105 0','say SCHISM_LOD_ACTORS_MOVED') {
            $server.StandardInput.WriteLine($command)
        }
        $server.StandardInput.Flush()
        Wait-Until {LogHas $serverLog 'SCHISM_LOD_ACTORS_MOVED'} 20 'Could not move the test actors away from camera'
        Set-Content -LiteralPath (Join-Path $signals 'lod-moved') -Value 'true'
    }
    Wait-Until {ClientSignal 'done'} 45 'No normal shutdown marker'
    if(!$client.WaitForExit(45000)){throw 'Client test did not exit normally'}
    if($client.ExitCode -ne 0){throw "Client exited after test: $($client.ExitCode)"}
    Get-Content -LiteralPath $serverLog | Select-String 'entity data|SCHISM_.*VERIFIED'
    Get-Content -LiteralPath $out | Select-String 'SCHISM SMOKE|SchismPicture'
} finally {
    if($client -and !$client.HasExited){$client.Kill($true);$client.WaitForExit()}
    if($server -and !$server.HasExited){
        $server.StandardInput.WriteLine('stop');$server.StandardInput.Flush()
        if(!$server.WaitForExit(30000)){$server.Kill();$server.WaitForExit()}
    }
    $env:JAVA_HOME=$oldJava
    $env:ALSOFT_DRIVERS=$oldAudio
}
