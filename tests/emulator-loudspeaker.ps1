#requires -Version 5.1
<#
.SYNOPSIS
  The Loudspeaker (0.6.0) on a throwaway Android 11 emulator, against a pretend car (tests\fake_vhal.py: gear and
  speed) and a pretend instrument cluster (tests\fake_cluster.py: an SSH server that plays the cluster's side).

.DESCRIPTION
    .\tests\emulator-loudspeaker.ps1         (after .\build.ps1; about 10 minutes)

  What it checks: the page and its controls; Talk on the screen starts a talk (SSH login, the probe, the guard
  started, AVAS paused, aplay fed with 48 kHz 16-bit stereo at the real-time rate) and Stop talking ends it (AVAS
  back); the volume; the car moving ends a talk and a moving car refuses one; the most time; leaving the screen;
  Carkit killed mid-talk (the cluster's guard gives AVAS back by itself); a cluster that stops answering; aplay
  refusing the device; a guard that cannot start (AVAS never paused); "leave AVAS running" when AVAS holds the
  speaker; no microphone permission; the car's connection lost; "Test the outside speaker" and "Turn the warning
  sound back on" (0.6.8; "Check the cluster" and "Give AVAS back now" before); 0.6.8: the echo cancelling on by
  default and in the log, the volume 300 % by default, the page's Sound settings; no crash. What it cannot check: anything about the real cluster, its speaker, the head unit's microphones, or the
  delay. Those are for the car.

  The report goes to dist\carkit-<version>.emulator-loudspeaker.txt (with .log and .png). Its own emulator (console
  port 5582), adb server (5049), pretend car (40014/40015) and pretend cluster (22222/22223); nothing real is
  contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5582,
    [int]$AdbPort = 5049,
    [int]$VhalPort = 40014,
    [int]$ClusterPort = 22222,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1
$ClusterControl = $ClusterPort + 1

if (-not $Apk) {
    $Apk = (Get-ChildItem -LiteralPath (Join-Path $Root 'dist') -Filter 'carkit-*.apk' | Where-Object { $_.Name -notmatch '-wip' } | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
    if (-not $Apk) { throw 'No dist\carkit-*.apk: run .\build.ps1 first.' }
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path
$mainSdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools\adb.exe')) } | Select-Object -First 1
$SdkRoot = @('D:\Android\sdk-extra', $mainSdk) | Where-Object { Test-Path (Join-Path $_ $Image) } | Select-Object -First 1
if (-not $SdkRoot) { throw "No SDK folder with $Image found." }
$emulator = @((Join-Path $SdkRoot 'emulator\emulator.exe'), (Join-Path $mainSdk 'emulator\emulator.exe')) | Where-Object { Test-Path $_ } | Select-Object -First 1
$adb = Join-Path $mainSdk 'platform-tools\adb.exe'
if (-not (Test-Path "$SdkRoot\platform-tools")) { cmd /c mklink /J "$SdkRoot\platform-tools" "$mainSdk\platform-tools" | Out-Null }
$python = (& py -3 -I -c 'import sys; print(sys.executable)').Trim()
foreach ($p in $VhalPort, $ControlPort, $ClusterPort, $ClusterControl, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('ls-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_ls_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=3072', 'disk.dataPartition.size=3G',
  'hw.lcd.width=2560', 'hw.lcd.height=1600', 'hw.lcd.density=160', 'hw.initialOrientation=landscape', 'hw.audioInput=yes', "image.sysdir.1=$Image\", 'tag.id=google_apis', 'target=android-30') |
    Set-Content -Encoding ascii "$avdHome\$avd.avd\config.ini"
$serial = "emulator-$EmuPort"
$env:ANDROID_ADB_SERVER_PORT = "$AdbPort"; $env:ADB_MDNS_AUTO_CONNECT = '0'
$env:ANDROID_SDK_ROOT = $SdkRoot; $env:ANDROID_HOME = $SdkRoot; $env:ANDROID_AVD_HOME = $avdHome; $env:ANDROID_TMP = "$run\tmp"

$report = New-Object 'System.Collections.Generic.List[string]'
$passed = 0; $failed = 0
function Say([string]$Text) { $script:report.Add($Text); Write-Host $Text }
function Check([string]$Name, [bool]$Ok, [string]$Detail = '') {
    if ($Ok) { $script:passed++ } else { $script:failed++ }
    Say ("{0}  {1}{2}" -f $(if ($Ok) { 'PASS' } else { 'FAIL' }), $Name, $(if ($Detail -and -not $Ok) { "`n      $Detail" } else { '' }))
}
function Adb { $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $o = & $adb -s $serial @args 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old }
    return ($o -join "`n") }
function Sh([string]$Command) { return (Adb shell $Command) }
function Wait-Until([scriptblock]$Condition, [int]$Seconds) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) { if (& $Condition) { return $true }; Start-Sleep -Milliseconds 700 }
    return [bool](& $Condition)
}
function App {
    $o = Sh "am broadcast -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; speaker = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
# (not "Ls": that is PowerShell's alias of Get-ChildItem, and an alias wins over a function)
function Spk { return (App).speaker }
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Cl { return Invoke-RestMethod -Uri "http://127.0.0.1:$ClusterControl/state" -TimeoutSec 5 }
function Cl-Post([string]$Path) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ClusterControl$Path" -TimeoutSec 5 | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function Screen-Text {
    foreach ($try in 1..4) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy') { return $x }
        Start-Sleep 2
    }
    return $x
}
function Screen-Find([string]$Text) {
    $x = Screen-Text
    $m = [regex]::Match($x, 'text="' + [regex]::Escape($Text) + '"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $null }
    return @([int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2), [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2))
}
function Screen-Tap([string]$Text) {
    $p = Screen-Find $Text
    if ($null -eq $p) { return $false }
    Sh "input tap $($p[0]) $($p[1])" | Out-Null; Start-Sleep 1
    return $true
}
function Open-Page { Sh "am start -n $Pkg/.MainActivity --es section speaker" | Out-Null; Start-Sleep 2 }
function Wait-State([string]$State, [int]$Seconds = 20) { return (Wait-Until { (Spk).state -eq $State } $Seconds) }
function Talk([bool]$On) { App-Set "--ez speakerTalk $($On.ToString().ToLower())" }
# AVAS as the pretend cluster has it: "active" or "inactive"
function Avas { return (Cl).avas }
function Starts { return [int](Cl).starts }

$fakes = @()
function Start-Fake([string[]]$ArgList, [string]$Name) {
    $p = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\$Name.txt" -RedirectStandardError "$run\$Name-err.txt" -ArgumentList $ArgList
    $script:fakes += $p
    return $p
}
function Start-Vhal {
    $script:vhal = Start-Fake @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort") "vhal-$([guid]::NewGuid().ToString('N').Substring(0,4))"
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend car did not start' }
}
function Stop-Vhal { try { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/quit" -TimeoutSec 5 | Out-Null } catch { }; Start-Sleep 2 }

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Loudspeaker emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    Start-Vhal
    $cluster = Start-Fake @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_cluster.py')`"", '--port', "$ClusterPort", '--control', "$ClusterControl") 'cluster'
    if (-not (Wait-Until { try { [void](Cl); $true } catch { $false } } 20)) { throw 'the pretend cluster did not start (is the cryptography package there for py -3?)' }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 8) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    # never touch an emulator someone else started on the same port: it must be the one made above
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', '')"
    Say "car     tests\fake_vhal.py (gear P, 0 km/h); cluster tests\fake_cluster.py, both through adb reverse"
    Say ''
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Adb reverse 'tcp:2222' "tcp:$ClusterPort" | Out-Null

    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs (with its permissions, RECORD_AUDIO among them)' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    # before the first start: the pretend cluster instead of 198.18.44.2:22, and "on request" ADB left as it is
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es speakerTestHost 127.0.0.1:2222 --es adbMode always" | Out-Null
    Open-Page
    $ok = Wait-Until { (App).connected -eq $true -and (Spk).carKnown -eq $true } 45
    $s = Spk
    Check 'defaults: off, volume 300 % (0.6.8), the echo cancelling on, at most 120 s, AVAS paused while talking, source mic, the microphone permission there, Talk possible in P at 0 km/h' `
        ($ok -and $s.state -eq 'off' -and $s.volume -eq 300 -and $s.echo -eq $true -and $s.maxSec -eq 120 -and $s.stopAvas -eq $true -and $s.source -eq 'mic' -and $s.micPermission -eq $true -and $s.allowed -eq $true -and $s.gear -eq 'P' -and $s.speedKmh -eq 0) ($s | ConvertTo-Json -Compress)
    Check 'nothing touches the cluster before Talk (no connection)' ((Cl).connections -eq 0) "connections $((Cl).connections)"
    $ui = Screen-Text
    Check 'the page: Loudspeaker in the rail, Ready, Talk, Volume 300 %, Longest talk 2:00, the car now (standing still, Talk possible), Sound settings; no "untested"' `
        ($ui -match 'text="Loudspeaker"' -and $ui -match 'text="Ready"' -and $ui -match 'text="Talk"' -and $ui -match 'text="Volume"' -and $ui -match 'text="300.{0,3}%"' -and $ui -match 'Longest talk' -and $ui -match 'text="2:00"' -and $ui -match 'Standing still .{1,3} Talk possible' -and $ui -match 'text="Car sound"' -and $ui -match 'text="The car moves"' -and $ui -notmatch 'text="Volume outside"' -and $ui -match 'text="Sound settings"' -and $ui -notmatch '(?i)untested') ''

    # ---- Talk on the screen
    # While a talk is live, "uiautomator dump" answers "could not get idle state" (seen here: Carkit's own window draws
    # one frame a second then, so it is not Carkit's page that keeps the screen busy). So the button is found before
    # the talk and tapped there again to stop; what the page shows while live is in the screenshot.
    $at = Screen-Find 'Talk'
    $t0 = Get-Date
    if ($at) { Sh "input tap $($at[0]) $($at[1])" | Out-Null }
    $ok = Wait-State 'live' 20
    $startMs = [int]((Get-Date) - $t0).TotalMilliseconds
    Start-Sleep 4
    $c = Cl; $s = Spk
    Check "a tap on Talk: live within $([math]::Round($startMs / 1000, 1)) s; the cluster's guard runs, AVAS paused, aplay fed" `
        ($at -and $ok -and $c.guard -and $c.avas -eq 'inactive' -and $c.marker -and $c.streamActive -and $c.streamBytes -gt 0) "state $($s.state) $($s.stage) $($s.lastError); cluster $(($c | Select-Object avas, guard, marker, streamActive, streamBytes, commands) | ConvertTo-Json -Compress)"
    Check 'the stream is 48 kHz 16-bit stereo at the real-time rate (about 192 000 bytes/s)' ($c.streamRate -gt 150000 -and $c.streamRate -lt 240000 -and $c.lastStream -match '-r 48000 -c 2') "rate $($c.streamRate) B/s over $($c.streamSeconds) s; $($c.lastStream)"
    Check 'the cluster saw the probe, the start, the stream and heartbeats, in that order' (($c.commands -join ',') -match '# carkit-ls:probe,# carkit-ls:start,# carkit-ls:stream(,# carkit-ls:alive)+') ($c.commands -join ',')
    $shot = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-loudspeaker.png")
    Sh 'screencap -p /data/local/tmp/ls.png' | Out-Null; Adb pull /data/local/tmp/ls.png $shot | Out-Null; Sh 'rm -f /data/local/tmp/ls.png' | Out-Null
    App-Set '--ei speakerVolume 40'
    Start-Sleep 2
    $s = Spk
    Check 'the volume changes while talking (40 %), the talk goes on' ($s.volume -eq 40 -and $s.state -eq 'live') "volume $($s.volume), state $($s.state)"
    if ($at) { Sh "input tap $($at[0]) $($at[1])" | Out-Null }
    $ok = Wait-State 'off' 15
    Start-Sleep 1
    $c = Cl; $s = Spk; $ui = Screen-Text
    Check 'a tap on Stop talking ends it: the guard stopped, AVAS active again; the page says so and shows the 40 %' `
        ($ok -and -not $c.guard -and $c.avas -eq 'active' -and -not $c.marker -and $s.avasAfter -eq 'active' -and $s.lastStop -match 'switched off' -and $ui -match 'text="Talk"' -and $ui -match 'Stopped: [^"]*switched off' -and $ui -match 'text="40.{0,3}%"') "state $($s.state), lastStop $($s.lastStop), avasAfter $($s.avasAfter); cluster $(($c | Select-Object avas, guard, guardEnd) | ConvertTo-Json -Compress); screen $((@([regex]::Matches($ui, 'text="[^"]+"') | ForEach-Object { $_.Value }) -join ' ') -replace '^(.{0,800}).*$', '$1')"
    App-Set '--ei speakerVolume 300'
    $log = AppLog
    Check 'the log has the connection (algorithms, host key), the probe, the start, live, the speech chain and the cluster latency (0.8.2), the stop and AVAS back' `
        ($log -match 'sound at the end: speech \d+ % of the time' -and $log -match 'feedback: delay \d+ ms' -and $log -match 'latency at the end: cluster latency \d+ ms' -and $log -match 'way back: ' -and $log -match 'connected to the cluster 127\.0\.0\.1:2222: SSH-2\.0-CarkitFakeCluster_1\.0; curve25519-sha256' -and $log -match 'cluster probe \| alsa: card 0' -and $log -match 'cluster start: exit 0' -and $log -match 'live: 48000 Hz to plughw:0,11' -and $log -match 'cluster stop: exit 0, out: owed=1 \| avasAfter=active') ''

    # ---- 0.8.2: "Measure the echo" (over ADB as the button does): a sweep, then it ends by itself, AVAS back
    App-Set '--ez speakerMeasure true'
    $ok = Wait-State 'live' 20
    $okOff = Wait-State 'off' 25
    Start-Sleep 1
    $c = Cl; $s = Spk; $log = AppLog
    Check 'Measure the echo: live, ends by itself after the sweep, AVAS active again, the result logged' `
        ($ok -and $okOff -and $c.avas -eq 'active' -and -not $c.guard -and $s.avasAfter -eq 'active' -and $s.measureAt -gt 0 -and $log -match 'echo measurement \(sweep -\d+ dBFS' -and $log -match 'the measurement is done') "state $($s.state), measure '$($s.measure)', avasAfter $($s.avasAfter); cluster $(($c | Select-Object avas, guard) | ConvertTo-Json -Compress)"

    # ---- the car moves
    Talk $true
    [void](Wait-State 'live' 20)
    Car-Set 'speed=1.0'      # 3.6 km/h
    $ok = Wait-State 'off' 15
    $s = Spk
    Check 'the car moving (3.6 km/h) ends a talk at once, and AVAS is back' ($ok -and $s.lastStop -match 'the car moves' -and (Avas) -eq 'active') "lastStop $($s.lastStop)"
    $before = Starts
    Talk $true
    Start-Sleep 3
    $s = Spk
    Check 'a moving car refuses Talk: nothing is sent to the cluster' ($s.state -eq 'off' -and $s.refused -eq 'Only while the car stands still' -and (Starts) -eq $before -and $s.allowed -eq $false) "state $($s.state), refused $($s.refused)"
    Car-Set 'speed=0'
    Start-Sleep 1

    # ---- the most time
    App-Set '--ei speakerMaxSec 30'
    Talk $true
    [void](Wait-State 'live' 20)
    $ok = Wait-Until { (Spk).state -eq 'off' } 50
    $s = Spk
    Check 'the most time (30 s) ends a talk, and AVAS is back' ($ok -and $s.lastStop -match 'most time \(30 s\)' -and (Avas) -eq 'active') "lastStop $($s.lastStop)"
    App-Set '--ei speakerMaxSec 120'

    # ---- leaving the screen
    Open-Page
    [void](Screen-Tap 'Talk')
    [void](Wait-State 'live' 20)
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    $ok = Wait-State 'off' 15
    $s = Spk
    Check 'leaving the screen (Home) ends a talk, and AVAS is back' ($ok -and $s.lastStop -match 'the screen was left' -and (Avas) -eq 'active') "lastStop $($s.lastStop)"
    Open-Page

    # ---- Carkit killed mid-talk
    Talk $true
    [void](Wait-State 'live' 20)
    $t0 = Get-Date
    Sh "am force-stop $Pkg" | Out-Null
    $ok = Wait-Until { (Avas) -eq 'active' } 15
    $took = [math]::Round(((Get-Date) - $t0).TotalSeconds, 1)
    $c = Cl
    Check "Carkit killed mid-talk: the cluster's guard ends by itself and AVAS is back ($took s)" ($ok -and -not $c.guard) "guardEnd $($c.guardEnd)"
    Open-Page
    [void](Wait-Until { (App).connected -eq $true -and (Spk).carKnown -eq $true } 45)

    # ---- the cluster stops answering
    Talk $true
    [void](Wait-State 'live' 20)
    Cl-Post '/mode?mute=1'
    $ok = Wait-Until { (Spk).state -eq 'off' } 60
    $s = Spk; $c = Cl
    Check 'a cluster that stops answering: the guard there ends the talk by itself (no heartbeat for 5 s) and gives AVAS back; Carkit sees the stream end, cannot reach it to stop, and says so' `
        ($ok -and $s.lastError -match 'does not answer the heartbeat|player on the cluster ended' -and $c.avas -eq 'active' -and $c.guardEnd -match 'no heartbeat' -and $s.avasAfter -eq 'unknown') "state $($s.state), lastError $($s.lastError), avasAfter $($s.avasAfter); guardEnd $($c.guardEnd)"
    Cl-Post '/mode?mute=0'

    # ---- aplay refuses the device
    Cl-Post '/mode?aplayBusy=1'
    Talk $true
    $ok = Wait-Until { (Spk).state -eq 'off' -and (Spk).talks -ge 1 } 25
    $s = Spk
    Check 'aplay refusing the device: the talk fails with its words, AVAS back' ($ok -and $s.lastError -match 'player on the cluster ended: aplay: .*Device or resource busy' -and (Avas) -eq 'active') "lastError $($s.lastError)"
    Cl-Post '/mode?aplayBusy=0'

    # ---- the guard cannot start
    Cl-Post '/mode?startFail=1'
    $hist = @((Cl).avasHistory).Count
    Talk $true
    $ok = Wait-Until { (Spk).state -eq 'off' } 25
    Start-Sleep 1
    $s = Spk
    Check 'a guard that cannot start: the talk fails, AVAS is never paused' ($ok -and $s.lastError -match 'guard unit did not start' -and @((Cl).avasHistory).Count -eq $hist -and (Avas) -eq 'active') "lastError $($s.lastError)"
    Cl-Post '/mode?startFail=0'

    # ---- "leave AVAS running" while AVAS holds the speaker
    App-Set '--ez speakerStopAvas false'
    Talk $true
    $ok = Wait-Until { (Spk).state -eq 'off' } 25
    $s = Spk
    Check '"Leave AVAS running" (test mode): AVAS is never stopped; with AVAS holding the speaker the talk fails with "busy"' `
        ($ok -and $s.lastError -match 'busy' -and @((Cl).events | Where-Object { $_ -match 'AVAS inactive' }).Count -eq @((Cl).events | Where-Object { $_ -match 'AVAS active' }).Count) "lastError $($s.lastError)"
    App-Set '--ez speakerStopAvas true'

    # ---- no microphone permission
    Sh "pm revoke $Pkg android.permission.RECORD_AUDIO" | Out-Null
    Start-Sleep 3
    Open-Page
    [void](Wait-Until { (App).connected -eq $true } 45)
    $before = Starts
    Talk $true
    Start-Sleep 3
    $s = Spk; $ui = Screen-Text
    Check 'without the microphone permission: refused, nothing sent to the cluster, the page says how to fix it' `
        ($s.state -eq 'off' -and $s.refused -eq 'No permission to use the microphone' -and (Starts) -eq $before -and $ui -match 'may not use the microphone yet') "refused $($s.refused)"
    Sh "pm grant $Pkg android.permission.RECORD_AUDIO" | Out-Null
    Start-Sleep 3
    Open-Page
    [void](Wait-Until { (App).connected -eq $true -and (Spk).carKnown -eq $true } 45)

    # ---- the car's connection lost
    Talk $true
    [void](Wait-State 'live' 20)
    Stop-Vhal
    $ok = Wait-State 'off' 20
    $s = Spk
    Check 'the connection to the car lost: the talk ends, AVAS back' ($ok -and $s.lastStop -match 'connection to the car was lost' -and (Avas) -eq 'active') "lastStop $($s.lastStop)"
    Start-Vhal
    [void](Wait-Until { (App).connected -eq $true -and (Spk).carKnown -eq $true } 60)

    # ---- the two buttons of "If something goes wrong"
    App-Set '--ez speakerCheck true'
    $ok = Wait-Until { (Spk).check -ne 'running' -and (Spk).checkText -ne '' } 20
    $s = Spk
    Check '"Test the outside speaker": looks only (AVAS untouched) and says what it found' ($ok -and $s.check -eq 'ok' -and $s.checkText -match 'the outside speaker is ready' -and $s.probe -match 'ALSA device 11 listed' -and (Avas) -eq 'active') "check $($s.check): $($s.checkText)"
    App-Set '--ez speakerRestore true'
    $ok = Wait-Until { (Spk).check -ne 'running' -and (Spk).checkText -match 'warning sound is' } 20
    Check '"Turn the warning sound back on" asks the cluster and says what the warning sound is' ($ok -and (Spk).checkText -match 'The warning sound is on') (Spk).checkText

    # ---- the page with Sound settings open, day and night, and no crash
    Sh "am start -n $Pkg/.MainActivity --es section speaker --ez open true" | Out-Null; Start-Sleep 2
    # (0.11.0: the car's sound comes first there)
    $ui = ''; foreach ($n in 1..4) { Sh 'input swipe 1500 1300 1500 700 900' | Out-Null; Start-Sleep 1; $ui += Screen-Text }
    Check 'Sound settings: Echo and feedback control, Measure the echo, the microphone (Change), Sound processing, the delay, the two buttons; the extra gain hidden (the control is on); no "Leave running", no "untested"' `
        ($ui -match 'text="Echo and feedback control"' -and $ui -match 'text="Measure the echo"' -and $ui -match 'text="Measure"' -and $ui -match 'not measured by this Carkit yet' -and $ui -match 'text="Microphone"' -and $ui -match 'text="Change' -and $ui -match 'text="Sound processing"' -and $ui -match 'text="Standard"' -and $ui -match 'text="Call"' -and $ui -notmatch 'Extra gain' -and $ui -match 'text="Delay"' -and $ui -match 'text="100.{1,3}ms"' -and $ui -match 'Test the outside speaker' -and $ui -match 'Turn the warning sound back on' -and $ui -notmatch 'Leave running' -and $ui -notmatch '(?i)untested') ''
    $shot2 = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-loudspeaker-settings.png")
    Sh 'screencap -p /data/local/tmp/ls2.png' | Out-Null; Adb pull /data/local/tmp/ls2.png $shot2 | Out-Null; Sh 'rm -f /data/local/tmp/ls2.png' | Out-Null
    # the microphone list (a dialog of the physical microphones)
    foreach ($n in 1..5) { Sh 'input swipe 1500 400 1500 1400 300' | Out-Null }; Start-Sleep 1
    $opened = $false
    foreach ($n in 1..8) {
        # without its last character: Windows PowerShell reads adb's UTF-8 as the console's code page
        $m = [regex]::Match((Screen-Text), 'text="Change[^"]*"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
        $x, $y = 0, 0
        if ($m.Success) { $x = [int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2); $y = [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2) }
        if ($y -gt 250 -and $y -lt 1450) { Sh "input tap $x $y" | Out-Null; Start-Sleep 1; $opened = $true; break }
        Sh 'input swipe 1500 1200 1500 700 900' | Out-Null; Start-Sleep 1
    }
    $ui = Screen-Text
    Check 'Change opens the microphone list: Automatic and the microphones, Cancel' ($opened -and $ui -match 'Automatic \(recommended\)' -and $ui -match 'text="Cancel"') ''
    $shot3 = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-loudspeaker-mic.png")
    Sh 'screencap -p /data/local/tmp/ls3.png' | Out-Null; Adb pull /data/local/tmp/ls3.png $shot3 | Out-Null; Sh 'rm -f /data/local/tmp/ls3.png' | Out-Null
    [void](Screen-Tap 'Cancel')
    Sh 'cmd uimode night yes' | Out-Null; Start-Sleep 4; Sh 'cmd uimode night no' | Out-Null; Start-Sleep 3
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run (day and night included)' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    $c = Cl
    Check 'at the end AVAS is active on the pretend cluster, no guard runs, no marker is left' ($c.avas -eq 'active' -and -not $c.guard -and -not $c.marker) ($c | Select-Object avas, guard, marker | ConvertTo-Json -Compress)
    $log = AppLog
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-loudspeaker.log"), $log + "`n--- the pretend cluster's events`n" + ((Cl).events -join "`n"), (New-Object Text.UTF8Encoding $false))
}
finally {
    foreach ($p in $fakes) { if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car and a pretend cluster: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-loudspeaker.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
