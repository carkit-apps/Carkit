#requires -Version 5.1
<#
.SYNOPSIS
  Runs the built Carkit APK on a throwaway Android 11 emulator against a pretend car, and checks the charge limit
  end to end: what the app reads, when it sends "stop AC charging", and when it must not.

.DESCRIPTION
    .\tests\emulator.ps1                 (after .\build.ps1; takes about 50 minutes)

  The pretend car is tests\fake_vhal.py: the same gRPC service the car has on localhost:40004, running on this
  computer and reached from the emulator through "adb reverse". The script changes the car's values (battery,
  plug, charging power) and reads back every "set" the app sent.

  What it proves:
    - the app connects, asks for all values and shows them;
    - nothing is sent while not plugged in, and nothing while the limit is switched off;
    - a wake-up alarm is planned while charging toward the limit, and fires;
    - the stop goes out exactly once when the battery crosses the limit while plugged in and charging on AC, and it
      is the AC charging switch (557872747) set to 0, byte for byte what Google's protobuf library writes;
    - charging started again by hand is left alone, also across a restart of the device; the service comes back
      by itself after that restart; a new plug-in is stopped again;
    - "full charge every N days" and "charge to 100 % next time" let a charge run to 100 % and record its date;
    - the app survives the car's service being absent, says so on the screen, and reconnects when it is back;
    - the app works for a second Android user (the car runs its apps as user 10).
  And since 0.3.0:
    - Keep ADB open: "only on the home Wi-Fi" as an upgrade from 0.4.0 keeps it (a fresh 0.5.0 install is "on request"; the emulator's "AndroidWifi" named home); says so when the
      permission is missing; with it, undoes adb_enabled = 0 from the shell (the link drops and comes back); stops
      after the cap when something keeps changing it; does nothing in the mode "off"; on a network that is not home
      sets adb_enabled = 0 (the link drops) and back home 1 again; in the mode "always" never 0; works from a second
      user; and after a restart that leaves ADB off (persist.sys.usb.config=none, the port in persist.adb.tcp.port,
      as on the car) it is what brings ADB back;
    - ambient light: with sunrise and sunset times given over ADB, "on from sunset to sunrise" switches the light
      on inside the window (0x21207164 = 1) and off at its end (= 0), byte for byte; nothing more after a change by
      hand (also across a display sleep and an app restart); "off" once on a new day; "on when the headlamps come
      on" switches it on with HEADLIGHTS_STATE = 1 and off again when they go off outside the window; 2 (daytime
      running lights) does not count;
    - night mode by sunrise and sunset: the pretend car gets CUSTOM_DAY_TIME (0x21407201) and CUSTOM_NIGHT_TIME
      (0x21407202) as today's sunrise and sunset in HHMM, once; when another app changes them afterwards Carkit
      stops and says so in the log and on the card;
    - Wi-Fi at home: with the emulator's own network as "home", the plug-in takes the Wi-Fi lock and the wake lock,
      the unplug lets go, an unknown name does nothing, and Wi-Fi switched off is switched on by the app; Wi-Fi
      switched off while plugged in at home (as the car's power service does when the driver leaves) is switched on
      again and reconnects; "keep Wi-Fi on at home even when not plugged in" holds the Wi-Fi lock without the plug
      but no wake lock (the wake lock only while plugged in), and lets go when switched off;
    - ADB rescue: the Dealer visit switch is off by default and the USB socket mode (557872680) is never written;
      switched on it is set to 0 once and confirmed from the car's answer, with a reminder in the notifications;
      put back by the car it is set again; "Back to USB sticks" sets 1 and the reminder goes; a car that ignores
      the set gets 3 tries and NOT CONFIRMED.
  And since 0.4.0:
    - Keep ADB open when Android hides the Wi-Fi's name (background location taken away, the service started from
      the background as at the car's boot): "cannot be told", ADB is never closed for it (held for more than the
      60 s grace), logged once, and the card names the missing grant; Wi-Fi really switched off: ADB closed after
      the 60 s grace, not before; another network's name: closed at once (the 0.3.0 check above);
    - the Home Assistant bridge, against tests\fake_broker.py (a small MQTT broker on this computer, which the
      emulator reaches as 10.0.2.2): off by default with nothing of it running (no process, service, thread or
      connection; also right after a restart); switched on: its own process ":ha", the broker's CONNECT (client id,
      user, clean session, keep-alive, the last will), discovery configs and retained states, the rounding (a change
      below the step is not published), no queue while the broker is down and only the latest state after it, a
      retained (stale) command refused, Home Assistant's restart announced again, commands checked, the trip summary
      once after a drive away from home, the last will when the bridge's process crashes while the rest of Carkit
      carries on, not connecting while the Wi-Fi's name is hidden, TLS with its own CA (and refused without), the
      password never in a log, the status or on the screen, and switched off: every retained config emptied and the
      process gone.

  What it cannot prove: anything about the real car. The property numbers, what the car does with the stop, and
  whether an alarm can wake the head unit are only known once tried there. For ADB in particular:
  the emulator's adbd hands its network port to the emulator's own pipe, so whether 5566 answers on the car after
  Carkit's write is only known from the car's log.

  The report is written to dist\carkit-<version>.emulator.txt, with the app's own log (.emulator.log) and a
  picture of the screen (.emulator.png) beside it.

  Uses its own emulator (console port 5578), its own adb server (port 5047) and ports 40004/40005 (the pretend
  car) and 18830 to 18833 (the pretend brokers) on this computer. The emulator's files are created under
  D:\Temp\carkit-emu and deleted at the end.
#>
param(
    [string]$Apk,
    [string]$SdkRoot,
    [int]$EmuPort = 5578,
    [int]$AdbPort = 5047,
    [int]$VhalPort = 40004,
    [int]$ControlPort = 40005,
    [int]$BrokerPort = 18830,       # the pretend MQTT broker; +1 its control, +2 and +3 the same with TLS
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"

if (-not $Apk) {
    $Apk = (Get-ChildItem -LiteralPath (Join-Path $Root 'dist') -Filter 'carkit-*.apk' | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
    if (-not $Apk) { throw 'No dist\carkit-*.apk: run .\build.ps1 first.' }
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path
$mainSdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools\adb.exe')) } | Select-Object -First 1
if (-not $mainSdk) { throw 'No Android SDK with platform-tools found.' }
if (-not $SdkRoot) {
    $SdkRoot = @('D:\Android\sdk-extra', $mainSdk) | Where-Object { Test-Path (Join-Path $_ $Image) } | Select-Object -First 1
    if (-not $SdkRoot) { throw "No SDK folder with $Image found; pass -SdkRoot." }
}
$emulator = @((Join-Path $SdkRoot 'emulator\emulator.exe'), (Join-Path $mainSdk 'emulator\emulator.exe')) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $emulator) { throw 'emulator.exe not found.' }
$adb = Join-Path $mainSdk 'platform-tools\adb.exe'
if (-not (Test-Path "$SdkRoot\platform-tools")) { cmd /c mklink /J "$SdkRoot\platform-tools" "$mainSdk\platform-tools" | Out-Null }
$python = (& py -3 -I -c 'import sys; print(sys.executable)').Trim()
if (-not (Test-Path -LiteralPath $python)) { throw 'Python 3 (py -3) is needed for the pretend car, with the grpcio and protobuf packages.' }
foreach ($p in $VhalPort, $ControlPort, $BrokerPort, ($BrokerPort + 1), ($BrokerPort + 2), ($BrokerPort + 3)) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ([guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
# The car's screen: 2560x1600 at 160 dpi.
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=3072', 'disk.dataPartition.size=3G',
  'hw.lcd.width=2560', 'hw.lcd.height=1600', 'hw.lcd.density=160', 'hw.initialOrientation=landscape', "image.sysdir.1=$Image\", 'tag.id=google_apis', 'target=android-30') |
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
# Device commands use no double quotes: Windows PowerShell drops them on the way to adb.
function Sh([string]$Command) { return (Adb shell $Command) }
# The same with a time limit: after the second Android user is removed, an adb shell call was seen never to return
# (twice, in the same place) although the device answered other calls. Such a call is ended after $Seconds.
function Sh-Timed([string]$Command, [int]$Seconds = 60) {
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = $adb; $psi.Arguments = "-s $serial shell `"$Command`""
    $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true; $psi.CreateNoWindow = $true
    $p = [Diagnostics.Process]::Start($psi)
    $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
    if (-not $p.WaitForExit($Seconds * 1000)) { try { $p.Kill() } catch { }; Write-Host "      (an adb call did not return within $Seconds s and was ended: $Command)"; return '' }
    $p.WaitForExit()
    return ($out.Result + $err.Result).TrimEnd()
}
function Wait-Boot([int]$Minutes = 8) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') {
        if ($sw.Elapsed.TotalMinutes -gt $Minutes) { throw 'the emulator did not come up' }
        if ($script:emu -and $script:emu.HasExited) {
            throw "the emulator ended by itself (exit code $($script:emu.ExitCode)): " + ((Get-Content -LiteralPath "$run\emulator-out.txt", "$run\emulator-err.txt" -Tail 6 -ErrorAction SilentlyContinue) -join ' / ')
        }
        Start-Sleep 3
    }
}
function Wait-Until([scriptblock]$Condition, [int]$Seconds) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) {
        if (& $Condition) { return $true }
        Start-Sleep -Milliseconds 1500
    }
    return [bool](& $Condition)
}
# The app's status, as `am broadcast ... debug.STATUS` gives it.
function App([int]$User = -1) {
    $u = if ($User -ge 0) { "--user $User " } else { '' }
    $o = Sh-Timed "am broadcast $u-n $Receiver -a $Pkg.debug.STATUS" 60
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; raw = $o } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
$ComfortText = 'Rapid cooling when driving off'      # on the Comfort page only
$HaEntities = 28                    # what Carkit announces to Home Assistant
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car { return Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5 }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car-Reset { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/reset" -TimeoutSec 5 | Out-Null; $script:SetsAside = 0 }
# The car's sets so far, less those set aside (0.5.0: the re-stops of the 2 % hysteresis, so that the counts below stay as they were)
$script:SetsAside = 0
function Sets { return @((Car).sets).Count - $script:SetsAside }
# The app's own log, read the way it will be read on the car: through its read-only provider, without root.
function AppLog([int]$User = -1) {
    $u = if ($User -ge 0) { "--user $User " } else { '' }
    return (Sh "content read $u--uri content://$Pkg.logs/carkit.log")
}
# What is on the screen, as text. uiautomator wants a moment in which nothing on the screen changes: a few tries.
function Screen-Text {
    foreach ($try in 1..4) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy') { return $x }
        Start-Sleep 2
    }
    return $x
}
# The app as text: every section of the rail (but Activity), each with all its "About" and "How to fix" parts
# opened, and scrolled down until its end. Then back to the Overview, as the app opens.
function Screen-All {
    $all = ''
    foreach ($section in 'overview', 'charge', 'aa', 'wifi', 'adb', 'lights', 'ha', 'settings') {   # 0.7.0: aa and wifi are two pages
        Sh "am start -n $Pkg/.MainActivity --es section $section --ez open true" | Out-Null; Start-Sleep 2
        $last = Screen-Text; $all += "`n" + $last
        # (slow swipes of 800 pixels in the content, right of the rail: no fling, so nothing is skipped between two looks)
        foreach ($i in 1..8) {
            Sh 'input swipe 1500 1300 1500 500 1500' | Out-Null; Start-Sleep 1
            $now = Screen-Text
            if ($now -eq $last) { break }      # the end of the section
            $all += "`n" + $now; $last = $now
        }
    }
    Sh "am start -n $Pkg/.MainActivity --es section overview --ez open false" | Out-Null; Start-Sleep 1
    return $all
}
# The centre of the first view on the screen whose text is $Text (uiautomator bounds), or $null.
function Screen-Find([string]$Text) {
    $x = Screen-Text
    $m = [regex]::Match($x, 'text="' + [regex]::Escape($Text) + '"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $null }
    return @([int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2), [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2))
}
function Screen-Tap([string]$Text) {
    $p = Screen-Find $Text
    if ($null -eq $p) { return $false }
    Sh "input tap $($p[0]) $($p[1])" | Out-Null; Start-Sleep 2
    return $true
}
function Link { return (Adb get-state).Trim() }
# The emulator's Wi-Fi sometimes loses its pretend access point ("beacon loss") and does not come back by itself.
# "Only on the home Wi-Fi" would then close ADB after a minute, and with it this test's link: so it is put back first.
function Ensure-Wifi {
    if ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') { return }
    Say '      (the emulator''s Wi-Fi had dropped: switched off and on again)'
    Sh 'svc wifi disable' | Out-Null; Start-Sleep 3; Sh 'svc wifi enable' | Out-Null
    [void](Wait-Until { (Sh 'cmd wifi status') -match 'connected to "?AndroidWifi' } 45)
    Start-Sleep 3
}
# Is Carkit's wake lock held now? Only the list of the wake locks held counts: dumpsys power on this image also
# prints a history of every wake lock taken and let go.
function WakeLockHeld {
    $held = $false; $in = $false
    foreach ($line in ((Sh 'dumpsys power') -split "`n")) {
        if ($line -match '^\s*Wake Locks: size=') { $in = $true; continue }
        if ($in -and ($line.Trim() -eq '' -or $line -match '^\s*Suspend Blockers')) { break }
        if ($in -and $line -match 'carkit:wifi-home') { $held = $true }
    }
    return $held
}
function AdbEnabled { return (Sh 'settings get global adb_enabled').Trim() }
# The sets of the ambient light (0x21207164) the pretend car received.
function AmbientSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'ambient' }) }
# The sets of the day and night times (0x21407201, 0x21407202) the pretend car received.
function NightSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'customDayTime' -or $_.name -eq 'customNightTime' }) }
$Charging = 'chargeState=2&powerKw=6.9&currentA=30&voltage=230&acSwitch=1'    # 0.8.4: charging is the car's charge state 2
# Unplugged long enough for the app to count the plug-in as over (it wants 10 s of "not connected").
function Unplug { Car-Set 'plug=10&powerKw=0&currentA=0&voltage=0'; Start-Sleep 16 }
$fake = $null
function Start-Car {
    $script:fake = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\fake-$([guid]::NewGuid().ToString('N').Substring(0,4)).txt" -RedirectStandardError "$run\fake-err-$([guid]::NewGuid().ToString('N').Substring(0,4)).txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort")
    if (-not (Wait-Until { try { [void](Car); $true } catch { $false } } 20)) { throw 'the pretend car did not start (are grpcio and protobuf installed for py -3?)' }
}
function Stop-Car {
    try { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/quit" -TimeoutSec 5 | Out-Null } catch { }
    if ($script:fake -and -not $script:fake.WaitForExit(8000)) { Stop-Process -Id $script:fake.Id -Force }
    $script:fake = $null
}

# ---- the pretend MQTT broker (Home Assistant's Mosquitto stands in nowhere: nothing real is contacted)
$HaSecret = 'test-only-' + [guid]::NewGuid().ToString('N').Substring(0, 8)     # a password made up for this run
$brokers = @{}
function Start-Broker([int]$Port, [string[]]$More = @()) {
    $script:brokers[$Port] = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\broker-$Port.txt" -RedirectStandardError "$run\broker-$Port-err.txt" `
        -ArgumentList (@('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_broker.py')`"", '--port', "$Port", '--control', "$($Port + 1)", '--user', 'carkit', '--password', $HaSecret) + $More)
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$($Port + 1)/clients" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend broker did not start' }
}
function Stop-Broker([int]$Port) {
    try { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$($Port + 1)/quit" -TimeoutSec 5 | Out-Null } catch { }
    $b = $script:brokers[$Port]
    if ($b -and -not $b.WaitForExit(8000)) { Stop-Process -Id $b.Id -Force }
    $script:brokers.Remove($Port)
}
function Broker([string]$Path, [int]$Port = $BrokerPort) { return Invoke-RestMethod -Uri "http://127.0.0.1:$($Port + 1)$Path" -TimeoutSec 5 }
function Broker-Post([string]$Path, [int]$Port = $BrokerPort) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$($Port + 1)$Path" -TimeoutSec 5 | Out-Null }
function Broker-Publish([string]$Topic, [string]$Payload, [int]$Retain = 0) {
    Broker-Post "/publish?topic=$([uri]::EscapeDataString($Topic))&payload=$([uri]::EscapeDataString($Payload))&retain=$Retain"
}
# (Windows PowerShell hands a JSON array back as ONE object: piping it through ForEach-Object unrolls it into its
# messages; without that, Count is 1 and a Where-Object lets the whole log through.)
function Broker-Since([int]$Index) { $r = Broker "/log?since=$Index"; return @($r | ForEach-Object { $_ }) }
function Broker-Index { return @(Broker-Since 0).Count }
function Retained([int]$Port = $BrokerPort) { $h = @{}; (Broker '/retained' $Port).PSObject.Properties | ForEach-Object { $h[$_.Name] = $_.Value }; return $h }
# What was published on one topic since a point in the broker's log, from Carkit (not the test's own publishes).
function Pubs([int]$Index, [string]$Topic) { return @(Broker-Since $Index | Where-Object { $_.topic -eq $Topic -and $_.from -like 'carkit-ex5*' }) }
function HaLog { return (Sh "content read --uri content://$Pkg.logs/carkit-ha.log") }
function MainPid { foreach ($l in ((Sh 'ps -A -o PID,NAME') -split "`n")) { if ($l -match '^\s*(\d+)\s+dev\.ex5\.carkit\s*$') { return $Matches[1] } }; return '' }
function HaPid { foreach ($l in ((Sh 'ps -A -o PID,NAME') -split "`n")) { if ($l -match '^\s*(\d+)\s+dev\.ex5\.carkit:ha\s*$') { return $Matches[1] } }; return '' }
# Everything of the bridge that could be running: its process, its service, a thread of it in the main process,
# an open connection to the broker's port. All empty = nothing of it runs.
function Ha-Traces {
    $main = MainPid
    $threads = if ($main) { @((Sh "cat /proc/$main/task/*/comm") -split "`n" | Where-Object { $_ -match 'carkit-ha' }) } else { @() }
    $port = '{0:X4}' -f $BrokerPort
    $tcp = @((Sh 'cat /proc/net/tcp /proc/net/tcp6') -split "`n" | Where-Object { $_ -match ":$port\s+01\s" })
    $svc = @((Sh "dumpsys activity services $Pkg") -split "`n" | Where-Object { $_ -match 'HaService' })
    return [pscustomobject]@{ haProcess = (HaPid); threads = ($threads -join ','); connections = $tcp.Count; service = ($svc.Count -gt 0); mainPid = $main }
}
function Ha-Nothing($t) { return (-not $t.haProcess -and -not $t.threads -and $t.connections -eq 0 -and -not $t.service) }

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-audio -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
try {
    Start-Car
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Wait-Boot
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', '') at $((Sh 'wm density').Trim() -replace 'Physical density: ', '') dpi"
    Say "car     tests\fake_vhal.py on this computer, port $VhalPort, reached through adb reverse"
    Say ''
    Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null

    # ---- install and first start
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    # "Keep ADB open" "only on the home Wi-Fi" (the 0.4.0 default) would close ADB (and this test's link) on the
    # emulator's network: so that network is named home before the app first starts. It is an open network, which
    # is never home on the car: allowed here for the test (homeAllowOpenForTest), and checked without it below.
    [void](Wait-Until { (Sh 'cmd wifi status') -match 'connected to "?AndroidWifi' } 90)
    # (a fresh install leaves ADB to the car, 0.5.0 to 0.10.1 "ADB on request"; the checks below were written for "only on the home Wi-Fi", which
    # is what an upgrade from 0.4.0 keeps: so that mode is chosen here. The fresh default is checked in the 0.5.0 part.)
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es wifiHome AndroidWifi --ez homeAllowOpenForTest true --es adbMode home" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    $a = App; $c = Car
    Check 'the app starts its service and connects to the car''s vehicle service' ($ok -and $a.service) "status: $($a | ConvertTo-Json -Compress)"
    Check 'it opened the property stream, asked for all values, and names itself to the car (client_id carkit_...)' `
        ($c.streams -ge 1 -and $c.sendAllCalls -ge 1 -and @($c.clients | Where-Object { $_.client_id -like 'carkit_*' -and $_.session_id }).Count -ge 1) "streams $($c.streams), sendAll $($c.sendAllCalls), clients $($c.clients | ConvertTo-Json -Compress)"
    Check 'it reads what the car sends (battery 80 %, plug 10 = not connected)' ($a.soc -eq 80 -and $a.plug -eq 10 -and $a.state -eq 'off') "soc $($a.soc), plug $($a.plug), state $($a.state)"
    Check 'the defaults are: off (0.10.0), limit 98 %, full charge every 30 days, the stop really sent (0.7.0), and the battery capacity the car''s own (0.7.2: 48.176 kWh at 80 % = 60.22 kWh, no setting)' (-not $a.enabled -and $a.limit -eq 98 -and $a.fullDays -eq 30 -and -not $a.fullNext -and $null -eq $a.packKwh -and $a.capacityFrom -eq 'live' -and [math]::Abs($a.capacityKwh - 60.22) -lt 0.02 -and $a.sendStop -eq $true) "$($a | ConvertTo-Json -Compress)"
    App-Set '--ez enabled true'; Start-Sleep 3      # off in a new install: the charge checks below run with it on
    $ui = Screen-Text
    Check 'the app opens on the Overview: the battery strip ("Stops at 98 %"), a tile per page in the menu, and "Connected to the car"' `
        ($ui -match 'Stops at 98' -and $ui -match 'Home Wi-Fi' -and $ui -match 'Android Auto' -and $ui -match 'Home Assistant' -and $ui -match 'Car appearance' -and $ui -match 'Connected to the car') ''
    $shot = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator.png")
    Sh 'screencap -p /data/local/tmp/carkit.png' | Out-Null; Adb pull /data/local/tmp/carkit.png $shot | Out-Null; Sh 'rm -f /data/local/tmp/carkit.png' | Out-Null
    # The rail and the tiles: a tap on "Charging" in the rail opens the charge limit's controls, a tap on a tile its section.
    $tapped = Screen-Tap 'Charging'
    $ui = Screen-Text
    Check 'a tap on "Charging" in the rail opens the charge limit with its sub-settings (0.7.0: the test mode behind "More")' `
        ($tapped -and $ui -match 'Stop at' -and $ui -match 'Charge to 100\W{1,3}every' -and $ui -match 'Charge to 100\W{1,3}next time' -and $ui -match 'More' -and $ui -match 'Stop charging now') ''
    Sh "am start -n $Pkg/.MainActivity --es section overview" | Out-Null; Start-Sleep 2
    $tapped = Screen-Tap 'Home Assistant'      # (the rail's item comes first in the dump; the tile is the second)
    $ui = Screen-Text
    $tile = $tapped -and $ui -match 'MQTT server'
    Sh "am start -n $Pkg/.MainActivity --es section overview" | Out-Null; Start-Sleep 2
    $tapped = Screen-Tap 'Comfort'             # 0.7.0: one tile per page; the rail item comes first (the public build has no Trip meter page)
    $ui = Screen-Text
    Check 'a tap on a rail item or on a tile opens its page (Home Assistant, Comfort)' ($tile -and $tapped -and $ui -match $ComfortText) ''
    # Day and night: the screen follows the car's light/dark mode without a crash.
    Sh 'cmd uimode night yes' | Out-Null; Start-Sleep 4
    $ui = Screen-Text
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    $dark = (Sh 'cmd uimode night').Trim()
    Sh 'cmd uimode night no' | Out-Null; Start-Sleep 4
    $ui2 = Screen-Text
    Check 'night mode and back to day: the app follows without a crash and keeps its section and texts' `
        ($dark -match 'yes' -and $ui -match $ComfortText -and $ui2 -match $ComfortText -and $crashes.Count -eq 0 -and (Sh "pidof $Pkg").Trim() -match '^\d+') "uimode: $dark; $(($crashes | Select-Object -First 3) -join ' / ')"
    Sh "am start -n $Pkg/.MainActivity --es section overview --ez open false" | Out-Null; Start-Sleep 1
    $t = Ha-Traces; $a = App
    Check 'the Home Assistant bridge is off by default, and nothing of it runs: no ":ha" process, no HaService, no carkit-ha thread, no connection' `
        ($a.ha.on -eq $false -and $a.ha.state -eq 'off' -and (Ha-Nothing $t) -and $t.mainPid) "$($t | ConvertTo-Json -Compress); ha $($a.ha | ConvertTo-Json -Compress)"

    # ---- nothing while not plugged in
    Car-Set "soc=99&$Charging"          # the plug stays "not connected"
    Start-Sleep 30
    $a = App
    Check 'not plugged in, battery 99 %, values that look like charging: nothing is sent' ((Sets) -eq 0 -and $a.state -eq 'unplugged') "sets $(Sets), state $($a.state)"

    # ---- nothing while switched off
    App-Set '--ez enabled false'
    Car-Set 'plug=18'
    Start-Sleep 30
    $a = App
    Check 'limit switched off, plugged in and charging at 99 %: nothing is sent' ((Sets) -eq 0 -and $a.state -eq 'off' -and $a.plugged -and $a.charging) "sets $(Sets), state $($a.state)"
    Unplug
    App-Set '--ez enabled true'

    # ---- charging toward the limit: an alarm is planned and fires; no stop yet
    Car-Set "soc=97.8&plug=18&chargeState=2&powerKw=11&currentA=16&voltage=400&acSwitch=1"
    $ok = Wait-Until { (App).state -eq 'charging-to-limit' } 20
    $a = App
    Check 'plugged in and charging at 97.8 %: waiting for the limit, with an estimate of the time left' ($ok -and $a.etaMs -gt 0 -and $a.etaMs -lt 120000 -and (Sets) -eq 0) "state $($a.state), etaMs $($a.etaMs), sets $(Sets)"
    $ok = Wait-Until { (AppLog) -match 'alarm "eta" set for' -and (AppLog) -match 'alarm "recheck" set for' } 15
    Check 'wake-up alarms are planned (one before the limit should be reached, one every 15 minutes)' ($ok -and (Sh 'dumpsys alarm') -match [regex]::Escape($Pkg)) ''
    $ok = Wait-Until { (AppLog) -match 'alarm "eta" fired' } 100
    $detail = ''
    if (-not $ok) {      # what Android itself says about the alarm and its queues of broadcasts
        $detail = (@((AppLog) -split "`n" | Select-Object -Last 4) + @('device time ' + (Sh 'date').Trim()) +
            @((Sh 'dumpsys alarm') -split "`n" | Where-Object { $_ -match 'carkit' } | Select-Object -First 8) +
            @((Sh 'dumpsys activity broadcasts') -split "`n" | Where-Object { $_ -match 'Active Ordered Broadcast|Pending broadcast|mPendingBroadcast|carkit' } | Select-Object -First 12) |
            ForEach-Object { "$_".Trim() }) -join "`n      "
    }
    Check 'the alarm before the limit fires and the app notes how late it was' $ok $detail
    Check 'still nothing sent below the limit' ((Sets) -eq 0) "sets $(Sets)"

    # ---- at the limit with the stop switched off (0.7.0: "Test mode: don't stop"; the default is now to send it): logged, nothing sent
    App-Set '--ez chargeSendStop false'
    Car-Set 'soc=98'
    $ok = Wait-Until { (App).state -eq 'would-stop' } 45
    Start-Sleep 10
    $a = App
    Check 'battery reaches 98 % in test mode (the stop switched off): nothing is sent, the log says it WOULD stop' `
        ($ok -and (Sets) -eq 0 -and $a.state -eq 'would-stop' -and (AppLog) -match 'Carkit WOULD send the stop now .*Not sent: the test mode is on') "sets $(Sets), state $($a.state)"

    # ---- the stop, exactly once (switched on: the rest of the charge checks run with it)
    App-Set '--ez chargeSendStop true'
    $ok = Wait-Until { (Sets) -ge 1 } 45
    $s = @((Car).sets)
    Check '"really send the stop" switched on at 98 %, plugged in and charging: one stop is sent' ($ok -and $s.Count -eq 1) "sets $($s.Count)"
    if ($s.Count -ge 1) {
        Check 'the stop is the AC charging switch (557872747) set to 0, as Google''s protobuf library writes it' `
            ($s[0].prop -eq 557872747 -and @($s[0].ints).Count -eq 1 -and $s[0].ints[0] -eq 0 -and @($s[0].floats).Count -eq 0 -and $s[0].areaId -eq 0 -and $s[0].hex -eq '0a0908ebec818a022a0100') ($s[0] | ConvertTo-Json -Compress)
    } else { Check 'the stop is the AC charging switch (557872747) set to 0' $false 'no set was received' }
    Start-Sleep 30
    $a = App
    Check 'no second stop; the app shows "stopped" and saw the car stop charging (judged by the charge state, not by the switch)' ((Sets) -eq 1 -and $a.state -eq 'stopped' -and $a.stopsSent -eq 1 -and -not $a.charging -and (AppLog) -match 'the car stopped charging \(switch .*\): charge state 0') "sets $(Sets), state $($a.state)"
    Check 'the alarms are cancelled once the stop is out' ((AppLog) -match 'alarm "recheck" cancelled') ''

    # ---- charging again after the stop at 98.6 % (at or above the limit - 2 %): stopped again (0.5.0, the 2 % hysteresis;
    #      0.4.0 left it alone as "started by hand")
    Car-Set "soc=98.6&$Charging"
    $ok = Wait-Until { (Sets) -ge 2 } 45
    Start-Sleep 10
    $s = @((Car).sets)
    Check 'charging again after the stop at 98.6 % (at or above the limit - 2 %): stopped again, once, logged as re-stop 1 of at most 5' `
        ($ok -and $s.Count -eq 2 -and $s[1].prop -eq 557872747 -and $s[1].ints[0] -eq 0 -and (AppLog) -match 'STOP sent again \(re-stop 1 of at most 5' -and (AppLog) -notmatch 'started by hand') "sets $($s.Count)"
    $script:SetsAside = 1

    Adb reboot | Out-Null
    Start-Sleep 10
    Adb wait-for-device | Out-Null; Wait-Boot
    $ok = Wait-Until { (App).service -eq $true } 150       # nobody opens the app: the start must come from the boot
    Check 'after a restart of the device the service starts by itself' ($ok -and (AppLog) -match 'woken by android.intent.action.BOOT_COMPLETED') "status: $((App).raw)"
    Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
    $ok = Wait-Until { $x = App; $x.connected -eq $true } 75
    Start-Sleep 35
    $a = App
    Check 'and the stop is remembered: still "stopped", nothing sent at the start (the values the car had are not new ones)' ($ok -and (Sets) -eq 1 -and $a.state -eq 'stopped' -and -not $a.charging) "connected $($a.connected), sets $(Sets), state $($a.state)"
    $t = Ha-Traces
    Check 'after the restart, with the Home Assistant bridge off: nothing of it was started at boot (no ":ha" process, no HaService, no thread, no connection)' (Ha-Nothing $t) ($t | ConvertTo-Json -Compress)

    # ---- a new plug-in is stopped again
    Unplug
    Car-Set "soc=98.2&plug=18&$Charging"
    $ok = Wait-Until { (Sets) -ge 2 } 45
    Start-Sleep 10
    Check 'unplugged and plugged in again above the limit: stopped again, once' ($ok -and (Sets) -eq 2) "sets $(Sets)"

    # ---- full charge every N days
    Unplug
    App-Set '--ei lastFullDaysAgo 31'
    Car-Set "soc=97.5&plug=18&$Charging"
    Start-Sleep 5
    Car-Set 'soc=98.5'
    Start-Sleep 40
    $a = App
    Check 'last 100 % was 31 days ago: this charge is not stopped at 98.5 %' ((Sets) -eq 2 -and $a.state -eq 'to-full' -and $a.exempt -eq 'due') "sets $(Sets), state $($a.state), exempt $($a.exempt)"
    $before = [long](App).lastFullAt
    Car-Set 'soc=100'
    $ok = Wait-Until { [long](App).lastFullAt -gt $before + 86400000 } 40
    Start-Sleep 20
    $a = App
    Check 'it runs to 100 %, the date of the full charge is recorded, and it is still not stopped' ($ok -and (Sets) -eq 2 -and $a.exempt -eq 'full') "lastFullAt $($a.lastFullAt), sets $(Sets), exempt $($a.exempt)"

    # ---- charge to 100 % next time
    Unplug
    Car-Set 'soc=96'
    App-Set '--ez fullNext true'
    Car-Set "plug=18&$Charging"
    Start-Sleep 5
    Car-Set 'soc=98.5'
    Start-Sleep 40
    $a = App
    Check '"charge to 100 % next time" on: this charge is not stopped at 98.5 %' ((Sets) -eq 2 -and $a.exempt -eq 'once' -and $a.fullNext) "sets $(Sets), exempt $($a.exempt), fullNext $($a.fullNext)"
    $before = [long](App).lastFullAt
    Car-Set 'soc=100'
    $ok = Wait-Until { $x = App; [long]$x.lastFullAt -gt $before -and -not $x.fullNext } 40
    Check 'at 100 % the one-time choice switches itself off and the date is recorded' ($ok -and (Sets) -eq 2) "$((App) | ConvertTo-Json -Compress)"
    Unplug
    Car-Set "soc=98.5&plug=18&$Charging"
    $ok = Wait-Until { (Sets) -ge 3 } 45
    Check 'the plug-in after that is stopped at the limit again' ($ok -and (Sets) -eq 3) "sets $(Sets)"
    Unplug
    Car-Set 'soc=60'

    # ==== 0.3.0: Keep ADB open ====
    Say ''
    Say '-- Keep ADB open'
    Ensure-Wifi
    [void](Wait-Until { (App).adb.where -eq 'home' } 20)
    $a = App
    Check 'Keep ADB open is in the mode "only on the home Wi-Fi" (chosen at the first start, as an upgrade from 0.4.0 keeps it; a fresh install is "off", checked in the 0.5.0 part), has the permission (install -g), is on the home Wi-Fi ("AndroidWifi", named before the first start) and sees adb_enabled = 1, and the log says which checks passed (name, password)' `
        ($a.adb.mode -eq 'home' -and $a.adb.where -eq 'home' -and $a.adb.network -eq 'AndroidWifi' -and $a.adb.permission -and $a.adb.adbEnabled -eq 1 -and $a.adb.state -eq 'on' -and (AppLog) -match 'connected to "AndroidWifi": name: yes; password: no, but open networks are allowed for a test') "$($a.adb | ConvertTo-Json -Compress)"
    # Without the permission: it says so (status and card) and leaves the setting alone.
    Sh "pm revoke $Pkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
    [void](Wait-Until { $x = App; $x.service -eq $true -and $x.adb.permission -eq $false } 60)
    Sh 'settings put global adb_enabled 2' | Out-Null      # 2: still "on" for Android (adbd keeps running), but not 1
    Start-Sleep 8
    Sh "am start -W -n $Pkg/.MainActivity --es section adb" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    $a = App
    Check 'permission taken away: status and card say "Permission missing" with the pm grant command, and adb_enabled is left at 2' `
        ($a.adb.permission -eq $false -and $a.adb.state -eq 'no-permission' -and (AdbEnabled) -eq '2' -and $ui -match 'Permission missing' -and $ui -match 'pm grant --user 0 dev\.ex5\.carkit android\.permission\.WRITE_SECURE_SETTINGS' -and (AppLog) -match 'has not been given') `
        "adb $($a.adb | ConvertTo-Json -Compress), adb_enabled $(AdbEnabled), card shows it: $($ui -match 'Permission missing')"
    Sh 'settings put global adb_enabled 1' | Out-Null
    Sh "pm grant $Pkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
    Start-Sleep 3

    # With it: the shell switches ADB off, the link drops, the app switches it on again and the link comes back.
    $before = ([regex]::Matches((AppLog), 'adb_enabled set to 1')).Count
    Adb shell 'settings put global adb_enabled 0' | Out-Null
    $dropped = Wait-Until { (Link) -ne 'device' } 12
    $back = Wait-Until { (Link) -eq 'device' } 90
    Start-Sleep 3
    $after = if ($back) { ([regex]::Matches((AppLog), 'adb_enabled set to 1')).Count } else { -1 }
    Check 'adb_enabled set to 0 from the shell: the ADB link drops, Carkit switches it back to 1 after 2 s, and the link comes back' `
        ($dropped -and $back -and (AdbEnabled) -eq '1' -and $after -eq $before + 1) "dropped $dropped, back $back, adb_enabled $(if ($back) { AdbEnabled }), writes $before -> $after"
    if (-not $back) { throw 'the ADB link did not come back: the remaining checks cannot run' }
    # adbd was restarted, and with it went the adb reverse that lets the app reach the pretend car: set up again.
    Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
    [void](Wait-Until { (App).connected -eq $true } 90)
    $log = AppLog
    Check 'the log has the change, the write and what was found 5 s later (adb_enabled, the port, the USB properties)' `
        ($log -match 'adb_enabled changed to 0; persist\.sys\.usb\.config=' -and $log -match 'adb_enabled set to 1 \(\d+(st|nd|rd|th) time in a row; at most 10\)' -and $log -match '5 s after switching it on: adb_enabled=1, 127\.0\.0\.1:\d+') ''

    # As on the car: the screen goes off and adb_enabled is reset meanwhile, with no restart.
    Ensure-Wifi
    Sh 'input keyevent KEYCODE_SLEEP' | Out-Null
    $screenOff = Wait-Until { (AppLog) -match 'screen off; adb_enabled=1' } 20
    Adb shell 'settings put global adb_enabled 0' | Out-Null
    $dropped = Wait-Until { (Link) -ne 'device' } 12
    $back = Wait-Until { (Link) -eq 'device' } 90
    Start-Sleep 3
    if ($back) {
        Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
        Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null; Sh 'wm dismiss-keyguard' | Out-Null
        [void](Wait-Until { (App).connected -eq $true } 90)
    }
    $log = if ($back) { AppLog } else { '' }
    Check 'the screen goes off, then adb_enabled is reset (as on the car): logged as a RESET with the time, how long after Carkit set it and since when the screen is off, and set back to 1' `
        ($screenOff -and $dropped -and $back -and (AdbEnabled) -eq '1' -and $log -match 'RESET at \d\d:\d\d:\d\d: adb_enabled went from 1 to 0 \(noticed by Android''s notice\); Carkit had set it to 1 at \d\d:\d\d:\d\d, [^;]+ before; screen off since \d\d:\d\d:\d\d \([^)]+\); the head unit has been up [^(]+\(no restart in between\)') `
        "screen off logged $screenOff, dropped $dropped, back $back; $((($log -split "`n") | Where-Object { $_ -match 'RESET|screen ' } | Select-Object -Last 3) -join ' / ')"
    if (-not $back) { throw 'the ADB link did not come back: the remaining checks cannot run' }
    Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null

    # A fight: something sets it again and again. Here 2 (adbd keeps running, so the link stays); the cap is 3 for the test.
    App-Set '--ei adbMaxForTest 3 --es adbMode off'
    App-Set '--es adbMode home'           # a change of mode starts the count anew
    Start-Sleep 2
    $linkKept = $true
    foreach ($i in 1..6) {
        Sh 'settings put global adb_enabled 2' | Out-Null
        Start-Sleep 6
        if ((Link) -ne 'device') { $linkKept = $false; [void](Wait-Until { (Link) -eq 'device' } 60); break }
    }
    $a = App
    Check 'something keeps setting it (6 times): Carkit switches it back 3 times (the test''s cap), then STOPS and leaves it, and says so' `
        ($linkKept -and $a.adb.gaveUp -and $a.adb.sinceStart -eq 3 -and $a.adb.state -eq 'gave-up' -and (AdbEnabled) -eq '2' -and (AppLog) -match 'STOPPED: something keeps switching adb_enabled off \(Carkit has changed it back 3 times') `
        "link kept $linkKept, adb $($a.adb | ConvertTo-Json -Compress), adb_enabled $(AdbEnabled)"
    Sh 'settings put global adb_enabled 1' | Out-Null
    App-Set '--ei adbMaxForTest 0 --es adbMode off'
    Start-Sleep 2
    $w = ([regex]::Matches((AppLog), 'adb_enabled set to 1')).Count
    Sh 'settings put global adb_enabled 2' | Out-Null
    Start-Sleep 10
    $a = App
    Check 'mode "off": adb_enabled set to 2 is left at 2, nothing written' ((AdbEnabled) -eq '2' -and $a.adb.state -eq 'off' -and ([regex]::Matches((AppLog), 'adb_enabled set to 1')).Count -eq $w) "adb_enabled $(AdbEnabled), state $($a.adb.state)"
    Sh 'settings put global adb_enabled 1' | Out-Null
    App-Set '--es adbMode home'
    Start-Sleep 5

    # Away: the app is made to see the emulator's network as not home, as when the car joins another network. ADB
    # closes, and with it this link; so the app itself (test only) puts home back as it was after 45 s, and ADB opens
    # again. Played two ways: another name; a network without a password.
    function Away-And-Back([string]$Extras) {
        Ensure-Wifi
        App-Set "$Extras --ei adbTestHomeBackSec 45"
        $d = Wait-Until { (Link) -ne 'device' } 25
        $b = Wait-Until { (Link) -eq 'device' } 150
        Start-Sleep 3
        if ($b) {
            Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
            [void](Wait-Until { (App).connected -eq $true } 90)
        }
        return @{ dropped = $d; back = $b; log = $(if ($b) { AppLog } else { '' }) }
    }
    function Away-Detail($r) {
        "dropped $($r.dropped), back $($r.back), adb_enabled $(if ($r.back) { AdbEnabled }); $((($r.log -split "`n") | Where-Object { $_ -match 'home|set to 0|test:' } | Select-Object -Last 6) -join ' / ')"
    }
    $r = Away-And-Back '--es wifiHome nosuchnet'
    Check 'mode "only on the home Wi-Fi", connected to a network that is not home: adb_enabled set to 0 at once (not counted) and the link drops; back on the home Wi-Fi: set to 1 and the link comes back' `
        ($r.dropped -and $r.back -and (AdbEnabled) -eq '1' -and $r.log -match 'connected to "AndroidWifi", which is not the home Wi-Fi "nosuchnet": ADB is closed' -and
         $r.log -match 'adb_enabled set to 0 \(away from the home Wi-Fi "nosuchnet"; not counted\)' -and $r.log -match 'on the home Wi-Fi "AndroidWifi" again \(connected to "AndroidWifi"' -and
         $r.log -match 'adb_enabled set to 1 \(on the home Wi-Fi "AndroidWifi" again; not counted\)') (Away-Detail $r)
    if (-not $r.back) { throw 'the ADB link did not come back after "away": the remaining checks cannot run' }
    $r = Away-And-Back '--ez homeAllowOpenForTest false'
    Check 'the home name on an open network (the emulator''s is open; allowed for the test until now): not home, ADB closed; allowed again: open again' `
        ($r.dropped -and $r.back -and (AdbEnabled) -eq '1' -and $r.log -match 'password: NO \(an open network\): not home, whatever its name: ADB is closed') (Away-Detail $r)
    if (-not $r.back) { throw 'the ADB link did not come back: the remaining checks cannot run' }
    # ---- 0.4.0: the Wi-Fi's name hidden from Carkit, as on the car
    # Without background location Android 11 hides the connected Wi-Fi's name from an app with no screen in front.
    # A service started from the background (as at the car's boot) gets no "while in use" location either: so the
    # app is ended and started again from the background, with no screen of it in front.
    Say ''
    Say '-- Keep ADB open when Android hides the Wi-Fi''s name (0.4.0)'
    Ensure-Wifi
    $zeros = ([regex]::Matches((AppLog), 'adb_enabled set to 0')).Count
    Sh "pm revoke $Pkg android.permission.ACCESS_BACKGROUND_LOCATION" | Out-Null      # (Android ends the app for this)
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    Sh "am force-stop $Pkg" | Out-Null
    # Android's AppOps keeps an app counted as "in front" for a settle time after it left the screen (5 s on this
    # image: "dumpsys appops" showed the first look of a run that waited 2 s counted as [top-s]), and the name stays
    # readable that long; the car's boot has no such past. So wait that out first.
    Start-Sleep 15
    App-Set '--es adbMode home'                                                       # starts the service from the background
    $hidden = Wait-Until { $x = App; $x.service -eq $true -and $x.adb.where -eq 'unknown' } 60
    $a = App
    Check 'background location taken away, no screen of Carkit in front: the name is hidden (network ""), Carkit sees a Wi-Fi but cannot tell whether it is home: "unknown", ADB left as it is' `
        ($hidden -and $a.adb.network -eq '' -and $a.adb.backgroundLocation -eq $false -and $a.adb.state -eq 'unknown' -and (AdbEnabled) -eq '1' -and (AppLog) -match 'cannot be told, so ADB is left exactly as it is \(adb_enabled=1\); it is not closed for this') `
        "$($a.adb | ConvertTo-Json -Compress)"
    $held = $true; $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt 100) { if ((Link) -ne 'device' -or (AdbEnabled) -ne '1') { $held = $false; break }; Start-Sleep 5 }
    $a = App; $log = AppLog
    Check 'the name stays hidden for 100 s, more than the 60 s grace: ADB is never closed (adb_enabled 1 throughout, the link stays), and it is logged once' `
        ($held -and $a.adb.where -eq 'unknown' -and ([regex]::Matches($log, 'cannot be told, so ADB is left exactly as it is')).Count -eq 1 -and ([regex]::Matches($log, 'adb_enabled set to 0')).Count -eq $zeros) `
        "held $held, where $($a.adb.where), told $(([regex]::Matches($log, 'cannot be told, so ADB is left exactly as it is')).Count) times, zeros $zeros -> $(([regex]::Matches($log, 'adb_enabled set to 0')).Count)"
    # Wi-Fi really gone (switched off): the 60 s grace, then closed. The app itself (test only) switches Wi-Fi on and
    # the mode to "always" after 120 s, because ADB closed is this test's way back in closed.
    App-Set '--ei adbTestRescueSec 120'
    Start-Sleep 2
    $sw = [Diagnostics.Stopwatch]::StartNew()
    Sh 'svc wifi disable' | Out-Null
    $dropped = Wait-Until { (Link) -ne 'device' } 100
    $dropAt = [int]$sw.Elapsed.TotalSeconds
    $back = Wait-Until { (Link) -eq 'device' } 150
    Start-Sleep 3
    if ($back) {
        Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
        [void](Wait-Until { (App).connected -eq $true } 90)
    }
    $log = if ($back) { AppLog } else { '' }
    Check "Wi-Fi switched off (its name hidden before): ADB is closed after the 60 s grace, not before (the link dropped $dropAt s after); the test's rescue brings it back" `
        ($dropped -and $dropAt -ge 55 -and $dropAt -le 80 -and $back -and $log -match 'not on the home Wi-Fi "AndroidWifi" for 60 s' -and $log -match 'adb_enabled set to 0 \(away from the home Wi-Fi "AndroidWifi"; not counted\)' -and $log -match 'test: Wi-Fi switched on, mode "always"') `
        "dropped $dropped after $dropAt s, back $back; $((($log -split "`n") | Where-Object { $_ -match 'home Wi-Fi|set to 0|test:|cannot be told' } | Select-Object -Last 5) -join ' / ')"
    if (-not $back) { throw 'the ADB link did not come back after Wi-Fi was switched off: the remaining checks cannot run' }
    Ensure-Wifi
    Sh "am start -W -n $Pkg/.MainActivity --es section adb" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    Check 'the ADB page says background location is missing, with its pm grant command (0.7.0: the list of all three is under "Details")' `
        ($ui -match 'Background location permission missing' -and $ui -match 'pm grant --user 0 dev\.ex5\.carkit android\.permission\.ACCESS_BACKGROUND_LOCATION') ''
    Sh "pm grant $Pkg android.permission.ACCESS_BACKGROUND_LOCATION" | Out-Null
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    App-Set '--es adbMode home'
    $ok = Wait-Until { $x = (App).adb; $x.where -eq 'home' -and $x.network -eq 'AndroidWifi' -and $x.backgroundLocation -eq $true } 60
    Check 'background location given again: with no screen of Carkit in front the name is read ("AndroidWifi"), home again' $ok "$((App).adb | ConvertTo-Json -Compress)"
    # (another network's name closes ADB at once: the first "away" check above)

    # Always: the same change does not close it.
    $zeros = ([regex]::Matches((AppLog), 'adb_enabled set to 0')).Count
    App-Set '--es adbMode always'
    Start-Sleep 2
    App-Set '--es wifiHome nosuchnet'
    Start-Sleep 12
    $a = App
    Check 'mode "always": on a network that is not home ADB stays open; Carkit never writes 0' `
        ((Link) -eq 'device' -and (AdbEnabled) -eq '1' -and $a.adb.mode -eq 'always' -and ([regex]::Matches((AppLog), 'adb_enabled set to 0')).Count -eq $zeros) "adb_enabled $(AdbEnabled), $($a.adb | ConvertTo-Json -Compress)"
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    $missing = @('On home Wi-Fi', 'Always', 'no password', 'Looked at when the screen goes on or off and every 5 minutes', '2 seconds later', 'USB cable to a computer', 'Use the USB socket for a cable to a computer') | Where-Object { $ui -notmatch [regex]::Escape($_) }
    Check 'the ADB page shows the modes, why (no password on ADB), the extra looks, and the USB cable card (0.7.2 labels)' `
        ($missing.Count -eq 0) "not on the screen: $($missing -join ' / ')"    # The rest of the test runs in the mode "always": the Wi-Fi checks change the home name.

    # ==== 0.3.0: ambient light ====
    Say ''
    Say '-- Ambient light (sunrise and sunset times given to the app over ADB instead of the sun)'
    $a = App
    Check 'both ambient functions are off by default, and nothing was sent' ($a.ambient.window -eq $false -and $a.ambient.headlamps -eq $false -and @(AmbientSets).Count -eq 0) "$($a.ambient | ConvertTo-Json -Compress)"
    Car-Set 'ambient=0&headlights=0'
    App-Set '--es ambientTestIn set:-60,rise:45 --ez ambientWindow true'
    $ok = Wait-Until { @(AmbientSets).Count -ge 1 } 20
    Start-Sleep 3
    $s = @(AmbientSets); $a = App
    Check '"on from sunset to sunrise" switched on inside the window (the sunset was 60 s ago), light off: switched on, once' `
        ($ok -and $s.Count -eq 1 -and $s[0].ints[0] -eq 1 -and $a.ambient.known -and $a.ambient.day -eq $false -and [long]$a.ambient.nextAt -gt 0 -and (AppLog) -match 'ambient light switched ON: (the settings were changed|the times changed), inside the sunset-to-sunrise window') `
        "sets $($s.Count), $($a.ambient | ConvertTo-Json -Compress)"
    if ($s.Count -ge 1) {
        Check 'the write is 0x21207164 (555774308) = 1, area 0, as Google''s protobuf library writes it' `
            ($s[0].prop -eq 555774308 -and @($s[0].ints).Count -eq 1 -and $s[0].areaId -eq 0 -and $s[0].hex -eq '0a0908e4e28189022a0102') ($s[0] | ConvertTo-Json -Compress)
    } else { Check 'the write is 0x21207164 = 1' $false 'no set was received' }
    $ok = Wait-Until { @(AmbientSets).Count -ge 2 } 75
    Start-Sleep 5
    $s = @(AmbientSets)
    Check 'at the window''s end (the sunrise, an exact alarm): switched off, once' ($ok -and $s.Count -eq 2 -and $s[1].ints[0] -eq 0 -and (AppLog) -match 'ambient light switched OFF: the window''s end \(sunrise\), outside the sunset-to-sunrise window') "sets $($s.Count)"
    if ($s.Count -ge 2) {
        Check 'that write is 0x21207164 = 0, byte for byte' ($s[1].prop -eq 555774308 -and $s[1].hex -eq '0a0908e4e28189022a0100') ($s[1] | ConvertTo-Json -Compress)
    } else { Check 'that write is 0x21207164 = 0' $false 'no set was received' }
    Start-Sleep 30                          # past the moment in which a change counts as the car's reaction to the write
    Car-Set 'ambient=1'                    # switched on by hand during the day
    Start-Sleep 4
    Sh 'input keyevent KEYCODE_SLEEP' | Out-Null; Start-Sleep 4; Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Start-Sleep 20
    $a = App
    Check 'switched on by hand outside the window, then the display sleeps and wakes: left alone (no write)' `
        (@(AmbientSets).Count -eq 2 -and $a.ambient.manual -and (AppLog) -match 'switched by hand \(or by another app\): left alone until' -and (AppLog) -match 'the display woke up: outside the sunset-to-sunrise window .*left alone: changed by hand at') "sets $(@(AmbientSets).Count), $($a.ambient | ConvertTo-Json -Compress)"
    Sh "am force-stop $Pkg" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null
    [void](Wait-Until { $x = App; $x.connected -eq $true -and $x.ambient.lamp -eq 1 } 45)
    Start-Sleep 20
    Check 'the app ended and started again the same day: still left alone (what was changed by hand is remembered)' (@(AmbientSets).Count -eq 2 -and (App).ambient.manual) "sets $(@(AmbientSets).Count)"
    # A new day while the light is on (as at a head-unit start in the morning): switched off once.
    App-Set '--es ambientTestIn set:-600,rise:-30,set:3600'
    $ok = Wait-Until { @(AmbientSets).Count -ge 3 } 30
    Start-Sleep 5
    $s = @(AmbientSets)
    Check 'a new day with the light on: what was done by hand is forgotten and it is switched off once' ($ok -and $s.Count -eq 3 -and $s[2].ints[0] -eq 0) "sets $($s.Count)"
    # "On when the headlamps come on" (HEADLIGHTS_STATE 0x11400E00).
    App-Set '--ez ambientHeadlamps true'
    Start-Sleep 5
    Car-Set 'headlights=1'
    $ok = Wait-Until { @(AmbientSets).Count -ge 4 } 20
    Start-Sleep 3
    $s = @(AmbientSets); $a = App
    Check '"on when the headlamps come on" on, outside the window: the headlamps come on (1) and the light is switched on, once' `
        ($ok -and $s.Count -eq 4 -and $s[3].ints[0] -eq 1 -and $a.ambient.headlights -eq 1 -and $a.ambient.onByHeadlamps -and (AppLog) -match 'ambient light switched ON: the headlamps came on, the headlamps are on') "sets $($s.Count), $($a.ambient | ConvertTo-Json -Compress)"
    Start-Sleep 5
    Car-Set 'headlights=0'
    $ok = Wait-Until { @(AmbientSets).Count -ge 5 } 20
    Start-Sleep 3
    $s = @(AmbientSets)
    Check 'the headlamps go off outside the window: the light Carkit had switched on for them is switched off, once, and logged' `
        ($ok -and $s.Count -eq 5 -and $s[4].ints[0] -eq 0 -and (AppLog) -match 'ambient light switched OFF: the headlamps went off \(Carkit had switched it on for them\), outside the window') "sets $($s.Count)"
    Car-Set 'headlights=2'                  # daytime running lights: do not count as the headlamps
    Start-Sleep 8
    Check 'daytime running lights (2) do not count as the headlamps: nothing sent' (@(AmbientSets).Count -eq 5) "sets $(@(AmbientSets).Count)"
    App-Set '--ez ambientWindow false --ez ambientHeadlamps false --ez ambientTestClear true'
    Start-Sleep 2
    Car-Set 'ambient=0&headlights=0'

    # ==== 0.3.0: night mode by sunrise and sunset ====
    Say ''
    Say '-- Night mode by sunrise and sunset (the car''s CUSTOM_DAY_TIME and CUSTOM_NIGHT_TIME; the place typed in: 52.37, 4.90)'
    $a = App
    Check 'off by default, nothing sent; the app reads the pretend car''s times (day 07:00, night 19:00) and finds no Custom Profiles' `
        ($a.night.on -eq $false -and @(NightSets).Count -eq 0 -and $a.night.carDay -eq 700 -and $a.night.carNight -eq 1900 -and -not $a.night.otherApp) "$($a.night | ConvertTo-Json -Compress)"
    App-Set '--es ambientPlace 52.37,4.90 --ez nightOn true'
    $ok = Wait-Until { @(NightSets).Count -ge 2 } 30
    Start-Sleep 5
    $s = @(NightSets); $a = App; $c = Car
    # today's sunrise and sunset (as the app computed them) in the emulator's local time, as HHMM
    $tz = (Sh 'date +%z').Trim(); $offMin = 0
    if ($tz -match '^([+-])(\d\d)(\d\d)$') { $offMin = ([int]$Matches[2] * 60 + [int]$Matches[3]) * $(if ($Matches[1] -eq '-') { -1 } else { 1 }) }
    $hhmm = { param($ms) $m = [long][math]::Floor(([double]$ms / 60000 + $offMin) % 1440); if ($m -lt 0) { $m += 1440 }; [int]([math]::Floor($m / 60) * 100 + $m % 60) }
    $rise = if ($a.ambient.sunriseToday) { & $hhmm $a.ambient.sunriseToday } else { -1 }
    $set = if ($a.ambient.sunsetToday) { & $hhmm $a.ambient.sunsetToday } else { -1 }
    Check 'switched on: the day and night times are written once, as today''s sunrise and sunset (HHMM, local time), and the car has them' `
        ($ok -and $s.Count -eq 2 -and $s[0].prop -eq 557871617 -and $s[1].prop -eq 557871618 -and $s[0].ints[0] -eq $rise -and $s[1].ints[0] -eq $set -and
         $a.night.wantedDay -eq $rise -and $a.night.wantedNight -eq $set -and $c.values.customDayTime -eq $rise -and $c.values.customNightTime -eq $set -and
         (AppLog) -match 'night mode times written: day starts at \d\d:\d\d, night starts at \d\d:\d\d') `
        "sets $($s.Count) ($(($s | ForEach-Object { "$($_.prop)=$($_.ints[0])" }) -join ', ')), sunrise $rise, sunset $set (date +%z $tz), place $($a.ambient.place), $($a.night | ConvertTo-Json -Compress)"
    Say "      (place in use: $($a.ambient.place); written $($a.night.wantedDay) / $($a.night.wantedNight))"
    Sh 'input keyevent KEYCODE_SLEEP' | Out-Null; Start-Sleep 4; Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Start-Sleep 8
    Check 'the display sleeps and wakes: the car''s times are already right, nothing written again' (@(NightSets).Count -eq 2 -and (AppLog) -match 'the display woke up: the car''s times are already') "sets $(@(NightSets).Count)"
    Car-Set 'customDayTime=630'             # another app (as Custom Profiles would) writes its own time
    $ok = Wait-Until { (App).night.stopped -eq $true } 20
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    $a = App
    Check 'another app changes the day time afterwards: Carkit stops, says "another app sets these times" in the log and on the card, and writes nothing' `
        ($ok -and @(NightSets).Count -eq 2 -and (AppLog) -match 'STOPPED: another app sets these times' -and $ui -match 'another app sets these times') "sets $(@(NightSets).Count), $($a.night | ConvertTo-Json -Compress), card shows it: $($ui -match 'another app sets these times')"
    Sh 'input keyevent KEYCODE_SLEEP' | Out-Null; Start-Sleep 4; Sh 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Start-Sleep 8
    Check 'stopped: the next look (the display waking) writes nothing' (@(NightSets).Count -eq 2 -and (App).night.stopped) "sets $(@(NightSets).Count)"
    App-Set "--ez nightOn false --es ambientPlace ''"      # (two single quotes: an empty text on the device)
    Start-Sleep 2
    Car-Reset

    # ==== 0.3.0: Wi-Fi while charging at home ====
    Say ''
    Say '-- Wi-Fi while charging at home (the emulator''s network is "AndroidWifi")'
    $a = App
    Check 'Wi-Fi at home is off by default (both switches)' ($a.wifi.on -eq $false -and $a.wifi.always -eq $false -and $a.wifi.state -eq 'off') "$($a.wifi | ConvertTo-Json -Compress)"
    App-Set '--ez wifiOn true --es wifiHome AndroidWifi'
    Start-Sleep 2
    Car-Set "plug=18&$Charging"
    $ok = Wait-Until { (App).wifi.holding -eq $true } 40
    $a = App; $power = WakeLockHeld; $wifiDump = Sh 'dumpsys wifi'
    Check 'plugged in at home: the Wi-Fi lock (high performance) and a partial wake lock are taken, and logged' `
        ($ok -and $a.wifi.state -eq 'home' -and $a.wifi.wifiLock -and $a.wifi.wakeLock -and $power -and (AppLog) -match 'home: .*Wi-Fi lock and partial wake lock taken') `
        "$($a.wifi | ConvertTo-Json -Compress); wake lock in dumpsys power: $($power); Wi-Fi lock in dumpsys wifi: $($wifiDump -match 'carkit:home')"
    Check 'Android lists the Wi-Fi lock' ($wifiDump -match 'carkit:home') ''
    # What the car does when the driver leaves (usage mode 2 to 1): its power service switches Wi-Fi off.
    $before = @((AppLog) -split "`n" | Where-Object { $_ -match 'Wi-Fi switched on again \(' }).Count
    Sh 'svc wifi disable' | Out-Null
    $ok = Wait-Until { $x = (App).wifi; $x.wifiEnabled -eq $true -and $x.connected -eq 'AndroidWifi' -and @((AppLog) -split "`n" | Where-Object { $_ -match 'Wi-Fi switched on again \(' }).Count -gt $before } 60
    $a = App
    Check 'plugged in at home, Wi-Fi switched off by something else (as the car''s power service does): switched on again, reconnected, still held' `
        ($ok -and $a.wifi.holding -and $a.wifi.wakeLock -and (AppLog) -match 'on the car the power service does this at each change of the display.s power state' -and (AppLog) -match 'asked to reconnect to "AndroidWifi"') "$($a.wifi | ConvertTo-Json -Compress)"
    Unplug
    $ok = Wait-Until { (App).wifi.holding -eq $false } 20
    $p = $true; [void](Wait-Until { $script:p = (WakeLockHeld); -not $script:p } 10)
    $a = App; $l = (AppLog) -match 'unplugged: Wi-Fi lock and wake lock let go'
    Check 'unplugged: both are let go' ($ok -and -not $a.wifi.wifiLock -and -not $a.wifi.wakeLock -and -not $p -and $l) "wake lock still in dumpsys power: $p; log line: $l; $($a.wifi | ConvertTo-Json -Compress)"
    App-Set '--es wifiHome nosuchnet'
    Start-Sleep 2
    Car-Set "plug=18&$Charging"
    $ok = Wait-Until { (App).wifi.state -eq 'away' } 40
    Start-Sleep 3
    $a = App
    Check 'plugged in where the home network is not seen: nothing is held, nothing switched' ($ok -and -not $a.wifi.holding -and -not $a.wifi.wakeLock -and $a.wifi.wifiEnabled -and (AppLog) -match '"nosuchnet" was not seen') "$($a.wifi | ConvertTo-Json -Compress)"
    Unplug
    Sh 'svc wifi disable' | Out-Null
    [void](Wait-Until { (App).wifi.wifiEnabled -eq $false } 20)
    App-Set '--es wifiHome AndroidWifi'
    Start-Sleep 2
    Car-Set "plug=18&$Charging"
    $ok = Wait-Until { $x = (App).wifi; $x.holding -eq $true -and $x.wifiEnabled -eq $true } 60
    $a = App
    Check 'Wi-Fi off at the plug-in: Carkit may switch it on (target SDK 28, no root), finds home and holds' ($ok -and (AppLog) -match 'Wi-Fi is off, switching it on to look') "$($a.wifi | ConvertTo-Json -Compress)"
    Unplug
    App-Set '--ez wifiOn false --es wifiHome HomeWiFi'
    Start-Sleep 2
    Sh 'svc wifi enable' | Out-Null
    [void](Wait-Until { (App).wifi.wifiEnabled -eq $true } 30)
    Start-Sleep 10
    # "Keep Wi-Fi on at home even when not plugged in"
    App-Set '--ez wifiAlways true --es wifiHome AndroidWifi'
    $ok = Wait-Until { (App).wifi.holding -eq $true } 40
    $a = App
    Check '"keep Wi-Fi on at home even when not plugged in" switched on, not plugged in: home is found, the Wi-Fi lock is taken, no wake lock (the car may power off)' `
        ($ok -and -not $a.wifi.plugged -and $a.wifi.always -and $a.wifi.wifiLock -and -not $a.wifi.wakeLock -and -not (WakeLockHeld) -and (AppLog) -match 'no wake lock without the plug') "$($a.wifi | ConvertTo-Json -Compress)"
    Car-Set "plug=18&$Charging"
    $ok = Wait-Until { (App).wifi.wakeLock -eq $true } 20
    Check 'plugged in: the wake lock is added' ($ok -and (WakeLockHeld)) "$((App).wifi | ConvertTo-Json -Compress)"
    Unplug
    $a = App
    Check 'unplugged again: still kept on (Wi-Fi lock), the wake lock let go, and the log says why' ($a.wifi.holding -and $a.wifi.wifiLock -and -not $a.wifi.wakeLock -and (AppLog) -match 'unplugged: Wi-Fi is still kept on') "$($a.wifi | ConvertTo-Json -Compress)"
    App-Set '--ez wifiAlways false --ez wifiOn false --es wifiHome HomeWiFi'   # (0.7.0 turns "always" alone into on + always)
    $ok = Wait-Until { (App).wifi.holding -eq $false } 20
    $p = $true; [void](Wait-Until { $script:p = (WakeLockHeld); -not $script:p } 10)
    $l = (AppLog) -match 'switched off: Wi-Fi lock and wake lock let go'
    Check 'switched off: everything is let go' ($ok -and -not (App).wifi.wifiLock -and -not $p -and $l) "wake lock still in dumpsys power: $p; log line: $l; $((App).wifi | ConvertTo-Json -Compress)"
    Car-Reset

    # ==== 0.3.0: ADB rescue (the Dealer visit switch: the car's USB socket mode, 0 = ADB cable, 1 = USB sticks) ====
    Say ''
    Say '-- ADB rescue: Dealer visit (the pretend car takes a set of the USB socket mode, as the other settings)'
    Start-Sleep 3
    $a = App
    $usbSets = @(@((Car).sets) | Where-Object { $_.name -eq 'usbMode' })
    Check 'Dealer visit is off by default: the USB socket was never written during the whole run' ($a.rescue.dealerVisit -eq $false -and $a.rescue.state -eq 'off' -and $usbSets.Count -eq 0 -and (AppLog) -notmatch 'writing the USB socket mode') "$($a.rescue | ConvertTo-Json -Compress)"
    App-Set '--ez dealerVisit true'
    $ok = Wait-Until { (App).rescue.state -eq 'confirmed' } 20
    $a = App; $car = Car
    $usbSets = @(@($car.sets) | Where-Object { $_.name -eq 'usbMode' })
    $notes = Sh 'dumpsys notification --noredact'
    Check 'switched on: the USB socket is set to 0 (ADB cable), area 0, once, and read back from the car: confirmed' `
        ($ok -and $car.values.usbMode -eq 0 -and $usbSets.Count -eq 1 -and $usbSets[0].ints[0] -eq 0 -and $usbSets[0].areaId -eq 0 -and (AppLog) -match 'confirmed: the car reports the USB socket in ADB cable \(0\) mode') `
        "car usbMode $($car.values.usbMode); sets $(($usbSets | ForEach-Object { "$($_.ints[0])@$($_.areaId)" }) -join ', '); $($a.rescue | ConvertTo-Json -Compress)"
    Check 'while on: a reminder stays in the notifications, with a "Back to USB sticks" button' ($notes -match 'Dealer visit: USB socket in ADB cable mode' -and $notes -match 'USB sticks do not work' -and $notes -match 'Back to USB sticks') ''
    Sh "am start -W -n $Pkg/.MainActivity --es section overview" | Out-Null; Start-Sleep 3
    $ov = Screen-Text
    Sh "am start -W -n $Pkg/.MainActivity --es section adb" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    $missing = @('USB cable to a computer', 'Use the USB socket for a cable to a computer', 'The car confirms cable mode', 'Not tested yet') | Where-Object { $ui -notmatch [regex]::Escape($_) }
    if ($ov -notmatch [regex]::Escape("USB sticks don't work")) { $missing += 'the Overview banner' }
    Check '0.7.0: the Overview warns that USB sticks don''t work; the ADB page''s USB cable row says confirmed and "Not tested yet"' ($missing.Count -eq 0) "not on the screen: $($missing -join ' / ')"
    Car-Set 'usbMode=1'                        # something else puts it back (the car's own setting)
    $ok = Wait-Until { $x = (App).rescue; $x.state -eq 'confirmed' -and $x.writes -eq 2 } 20
    Check 'something else puts the socket back to USB sticks while on: set to ADB cable again and logged' ($ok -and (Car).values.usbMode -eq 0 -and (AppLog) -match 'changed to USB sticks \(1\) by something else while Dealer visit is on') "$((App).rescue | ConvertTo-Json -Compress)"
    App-Set '--ez dealerBack true'
    $ok = Wait-Until { (App).rescue.state -eq 'off' } 20
    Start-Sleep 2
    $a = App; $car = Car
    $notes = Sh 'dumpsys notification --noredact'
    Check '"Back to USB sticks": the socket is set to 1, the car confirms, the switch is off and the reminder is gone' `
        ($ok -and $car.values.usbMode -eq 1 -and -not $a.rescue.dealerVisit -and -not $a.rescue.backOwed -and (AppLog) -match 'back on USB sticks \(1\); Carkit leaves it alone' -and $notes -notmatch 'Dealer visit: USB socket in ADB cable mode' -and $notes -notmatch 'USB sticks do not work') `
        "car usbMode $($car.values.usbMode); reminder still there: $($notes -match 'USB sticks do not work'); $($a.rescue | ConvertTo-Json -Compress)"
    $n = @(@((Car).sets) | Where-Object { $_.name -eq 'usbMode' }).Count
    Car-Set 'usbMode=0'; Start-Sleep 3; Car-Set 'usbMode=1'; Start-Sleep 3
    Check 'off again: the socket changing is left alone' (@(@((Car).sets) | Where-Object { $_.name -eq 'usbMode' }).Count -eq $n) ''
    # A car that does not take the write: three tries, then NOT CONFIRMED.
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/obey?on=0" -TimeoutSec 5 | Out-Null
    App-Set '--ez dealerVisit true'
    $ok = Wait-Until { (App).rescue.state -eq 'not-confirmed' } 40
    $a = App
    Check 'a car that does not take it: written 3 times, then NOT CONFIRMED on the card and in the log, and left' `
        ($ok -and $a.rescue.writes -eq 3 -and (AppLog) -match 'NOT CONFIRMED: the USB socket was written 3 times') "$($a.rescue | ConvertTo-Json -Compress)"
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/obey?on=1" -TimeoutSec 5 | Out-Null
    App-Set '--ez dealerVisit false'
    $ok = Wait-Until { (App).rescue.state -eq 'off' } 20
    Check 'switched off: back to USB sticks (the socket was still 1)' ($ok -and (Car).values.usbMode -eq 1 -and -not (App).rescue.backOwed) "$((App).rescue | ConvertTo-Json -Compress)"
    Car-Reset

    # ==== 0.4.0: the Home Assistant bridge ====
    Say ''
    Say '-- Home Assistant bridge (tests\fake_broker.py on this computer, reached from the emulator as 10.0.2.2)'
    Car-Reset
    Start-Broker $BrokerPort
    Ensure-Wifi
    App-Set '--es wifiHome AndroidWifi --ez homeAllowOpenForTest true'
    Start-Sleep 2
    $mainPid = MainPid
    $t = Ha-Traces
    Check 'off (all run long until now): nothing of it runs, and the broker has seen no one' ((Ha-Nothing $t) -and @((Broker '/clients').connects).Count -eq 0) ($t | ConvertTo-Json -Compress)

    # A wrong password first: the broker refuses, the bridge waits and tries again.
    # (0.5.0: voltage and current are off by default; switched on here so that these checks see every entity)
    App-Set "--es haHost 10.0.2.2 --ei haPort $BrokerPort --es haUser carkit --es haPass wrong-password --es haSensorOn charge_voltage,charge_current --ez haOn true"
    $ok = Wait-Until { (App).ha.state -eq 'waiting' } 45
    Check 'switched on with a wrong password: the broker refuses (CONNACK 4), the bridge says so (check the user name and password) and waits before trying again' `
        ($ok -and (HaLog) -match 'refused: wrong user name or password' -and (HaLog) -match 'check the user name, password' -and (HaLog) -match 'trying again in') "$((App).ha | ConvertTo-Json -Compress)"
    App-Set "--es haPass $HaSecret"
    $ok = Wait-Until { (App).ha.state -eq 'connected' } 45
    Start-Sleep 3
    $a = App; $c = @((Broker '/clients').connects) | Select-Object -Last 1; $t = Ha-Traces
    Check 'the right password: connected over the emulator''s Wi-Fi to 10.0.2.2, at once (a new password means a new connection, not the back-off)' $ok "$($a.ha | ConvertTo-Json -Compress)"
    Check 'the CONNECT: client id carkit-ex5, user carkit with a password, clean session (nothing kept for it), keep-alive 60 s, last will carkit/ex5/status = offline, QoS 1, retained' `
        ($c.clientId -eq 'carkit-ex5' -and $c.user -eq 'carkit' -and $c.passwordGiven -and $c.cleanSession -and $c.keepAlive -eq 60 -and $c.will.topic -eq 'carkit/ex5/status' -and $c.will.payload -eq 'offline' -and $c.will.qos -eq 1 -and $c.will.retain) ($c | ConvertTo-Json -Compress)
    Check 'it runs in its own process (dev.ex5.carkit:ha) beside the main one, which is the same process as before' `
        ($t.haProcess -and $t.haProcess -ne $t.mainPid -and $t.mainPid -eq $mainPid -and $a.ha.pid -eq [int]$t.haProcess -and $t.service) ($t | ConvertTo-Json -Compress)
    $r = Retained
    $configs = @($r.Keys | Where-Object { $_ -like 'homeassistant/*/carkit_ex5/*/config' })
    $bad = @($configs | Where-Object { $j = $r[$_] | ConvertFrom-Json; -not ($j.availability_topic -eq 'carkit/ex5/status' -and $j.unique_id -like 'carkit_ex5_*' -and $j.device.identifiers[0] -eq 'carkit_ex5') })
    Check "discovery: one retained config per entity ($($configs.Count)), each with a stable unique id, the availability topic and the one device; online retained" `
        ($configs.Count -eq $HaEntities -and $bad.Count -eq 0 -and $r['carkit/ex5/status'] -eq 'online') "configs $($configs.Count), without availability/unique id/device: $($bad -join ', ')"
    $soc = $r['homeassistant/sensor/carkit_ex5/soc/config'] | ConvertFrom-Json
    $lim = $r['homeassistant/number/carkit_ex5/charge_limit/config'] | ConvertFrom-Json
    $stop = $r['homeassistant/binary_sensor/carkit_ex5/charge_send_stop/config'] | ConvertFrom-Json
    Check 'units and classes (battery: %, battery class, measurement), the charge limit a number from 50 to 100 with a command topic, "really send the stop" read-only' `
        ($soc.unit_of_measurement -eq '%' -and $soc.device_class -eq 'battery' -and $soc.state_class -eq 'measurement' -and $lim.min -eq 50 -and $lim.max -eq 100 -and $lim.command_topic -eq 'carkit/ex5/cmd/charge_limit' -and -not $stop.command_topic) ''
    $want = @{ soc = '80.0'; battery_energy = '48.2'; range = '430'; outside_temperature = '25.0'; gear = 'P'; doors = 'OFF'; locks = 'OFF'; plugged = 'OFF'; charging = 'OFF'; headlights = 'OFF'; charge_limit = "$($a.limit)"; charge_send_stop = $(if ($a.sendStop) { 'OFF' } else { 'ON' }) }
    $wrong = @($want.Keys | Where-Object { $r["carkit/ex5/state/$_"] -ne $want[$_] } | ForEach-Object { "$_=$($r["carkit/ex5/state/$_"]) (not $($want[$_]))" })
    Check 'the states are retained and rounded as the car sends them (80 %, 48176 Wh = 48.2 kWh, 430 km, 25 degrees, P, doors closed, locked, not plugged in)' ($wrong.Count -eq 0) ($wrong -join ', ')
    $o = @((Broker '/clients').open)
    Check 'it listens for commands and for Home Assistant''s restart (carkit/ex5/cmd/+, homeassistant/status)' ($o.Count -eq 1 -and @($o[0].subs) -contains 'carkit/ex5/cmd/+' -and @($o[0].subs) -contains 'homeassistant/status') ($o | ConvertTo-Json -Compress)

    # Event-based, rounded, published only when the rounded value changes.
    $n = Broker-Index
    Car-Set 'plug=18&chargeState=2&acSwitch=1&powerKw=6.93&currentA=15.96&voltage=230.4&outsideTemp=20.3'
    [void](Wait-Until { (Retained)['carkit/ex5/state/charge_power'] -eq '6.9' -and (Retained)['carkit/ex5/state/charging'] -eq 'ON' } 30)
    Car-Set 'powerKw=6.94&voltage=229.6&outsideTemp=20.6&rangeKm=430.4&soc=80.04'; Start-Sleep 3
    Car-Set 'powerKw=6.96&outsideTemp=21.3&soc=80.06&rangeKm=431.6'
    [void](Wait-Until { (Retained)['carkit/ex5/state/soc'] -eq '80.1' } 20); Start-Sleep 2
    [void](Wait-Until { (Retained)['carkit/ex5/state/charge_power'] -eq '7.0' } 40)     # 0.5.0: the charging numbers at most once per 30 s
    $p = @{}; foreach ($k in 'charge_power', 'charge_voltage', 'charge_current', 'outside_temperature', 'soc', 'range', 'plugged', 'charging') { $p[$k] = (@(Pubs $n "carkit/ex5/state/$k") | ForEach-Object { $_.payload }) -join ',' }
    Check 'rounding, event by event: power 6.93 -> 6.9, 6.94 nothing, 6.96 -> 7.0 (30 s later: the limit for the noisy charging numbers); voltage 230.4 -> 230, 229.6 nothing; temperature 20.3 -> 20.5, 20.6 nothing, 21.3 -> 21.5; battery 80.04 nothing, 80.06 -> 80.1; range 430.4 nothing, 431.6 -> 432' `
        ($p.charge_power -eq '6.9,7.0' -and $p.charge_voltage -eq '230' -and $p.charge_current -eq '16.0' -and $p.outside_temperature -eq '20.5,21.5' -and $p.soc -eq '80.1' -and $p.range -eq '432' -and $p.plugged -eq 'ON' -and $p.charging -eq 'ON') `
        (($p.Keys | ForEach-Object { "$_=[$($p[$_])]" }) -join ' ')
    $allRetained = @(Broker-Since $n | Where-Object { $_.from -like 'carkit-ex5*' -and $_.topic -like 'carkit/ex5/state/*' -and (-not $_.retain -or $_.qos -ne 1) })
    Check 'every state message is retained, QoS 1' ($allRetained.Count -eq 0) ($allRetained | ConvertTo-Json -Compress)

    # No queue: the broker goes away; the car changes; a stale retained command waits on the broker; the broker comes back.
    Broker-Post '/down'
    $ok = Wait-Until { (App).ha.state -eq 'waiting' } 30
    $n = Broker-Index
    Car-Set 'soc=79&powerKw=5.0'; Start-Sleep 2; Car-Set 'soc=78&powerKw=4.0'; Start-Sleep 2; Car-Set 'soc=77.5&powerKw=3.33'
    Broker-Publish 'carkit/ex5/cmd/ambient_headlamps' 'ON' 1
    $headlampsBefore = (App).ambient.headlamps
    Start-Sleep 3
    Broker-Post '/up'
    $back = Wait-Until { (App).ha.state -eq 'connected' } 120
    Start-Sleep 4
    $soc = @(Pubs $n 'carkit/ex5/state/soc'); $pw = @(Pubs $n 'carkit/ex5/state/charge_power')
    $states = @(Broker-Since $n | Where-Object { $_.from -like 'carkit-ex5*' -and $_.topic -like 'carkit/ex5/state/*' })
    $twice = @($states | Group-Object topic | Where-Object { $_.Count -gt 1 } | ForEach-Object { $_.Name })
    Check 'broker down while the battery went 79, 78, 77.5 %: nothing was kept; back, the full state once, retained, with only the latest values (77.5 %, 3.3 kW)' `
        ($ok -and $back -and $soc.Count -eq 1 -and $soc[0].payload -eq '77.5' -and $soc[0].retain -and $pw.Count -eq 1 -and $pw[0].payload -eq '3.3' -and $states.Count -ge 20 -and $twice.Count -eq 0 -and (Retained)['carkit/ex5/status'] -eq 'online') `
        "down seen $ok, back $back; soc $(($soc | ForEach-Object { $_.payload }) -join ','); power $(($pw | ForEach-Object { $_.payload }) -join ','); state messages $($states.Count), twice: $($twice -join ', ')"
    Check 'a retained command found on the broker at the connection (a stale one) is refused, not applied' `
        ((App).ambient.headlamps -eq $headlampsBefore -and (HaLog) -match 'REFUSED: ambient_headlamps = "ON": a retained command') "headlamps $((App).ambient.headlamps)"
    Broker-Publish 'carkit/ex5/cmd/ambient_headlamps' '' 1

    # Home Assistant restarts: its birth message has everything announced again.
    $n = Broker-Index
    Broker-Publish 'homeassistant/status' 'online'
    [void](Wait-Until { @(Broker-Since $n | Where-Object { $_.topic -like 'homeassistant/*/carkit_ex5/*/config' }).Count -ge $HaEntities } 20)
    Start-Sleep 2
    # (every one now on the broker: entities announced later, once their first value came, count too; an empty config removes an entity that is off by default)
    $all = @((Retained).Keys | Where-Object { $_ -like 'homeassistant/*/carkit_ex5/*/config' }); $again = @(Broker-Since $n | Where-Object { $_.topic -like 'homeassistant/*/carkit_ex5/*/config' -and $_.payload -ne '' } | ForEach-Object { $_.topic } | Sort-Object -Unique)
    Check 'Home Assistant restarted ("online" on homeassistant/status): every config and state is published again' `
        ($all.Count -ge $HaEntities -and $again.Count -eq $all.Count -and @(Pubs $n 'carkit/ex5/state/soc').Count -eq 1) "configs $($again.Count) of $($all.Count), soc $(@(Pubs $n 'carkit/ex5/state/soc').Count)"

    # Commands: only Carkit's own settings, each checked.
    $before = App
    Broker-Publish 'carkit/ex5/cmd/night_rule' 'ON'
    Broker-Publish 'carkit/ex5/cmd/charge_limit' '85'
    $ok = Wait-Until { $x = App; $x.night.on -eq $true -and $x.limit -eq 85 } 20
    [void](Wait-Until { $x = Retained; $x['carkit/ex5/state/night_rule'] -eq 'ON' -and $x['carkit/ex5/state/charge_limit'] -eq '85' } 15)
    $r = Retained
    Check 'commands from Home Assistant: night mode rule ON, charge limit 85: applied as the card would, and the new states come back' `
        ($ok -and $r['carkit/ex5/state/night_rule'] -eq 'ON' -and $r['carkit/ex5/state/charge_limit'] -eq '85' -and (AppLog) -match 'Home Assistant set: charge_limit = 85') "night $((App).night.on), limit $((App).limit)"
    $rej = (App).ha.rejected
    Broker-Publish 'carkit/ex5/cmd/charge_limit' '120'
    Broker-Publish 'carkit/ex5/cmd/charge_limit' '85.5'
    Broker-Publish 'carkit/ex5/cmd/ambient_window' 'maybe'
    Broker-Publish 'carkit/ex5/cmd/charge_send_stop' 'OFF'
    Broker-Publish 'carkit/ex5/cmd/soc' '50'
    Broker-Publish 'carkit/ex5/cmd/no_such_thing' 'ON'
    Start-Sleep 4
    $a = App
    Check 'bad commands are refused (limit 120, 85.5; a switch "maybe") and the rest ignored ("really send the stop", the battery, unknown topics): nothing changes' `
        ($a.limit -eq 85 -and $a.ambient.window -eq $before.ambient.window -and $a.sendStop -eq $before.sendStop -and $a.ha.rejected -eq $rej + 3 -and (HaLog) -match 'charge_send_stop ignored \(no such command\)') "limit $($a.limit), rejected $($a.ha.rejected) (was $rej), sendStop $($a.sendStop)"
    App-Set '--ez nightOn false --ei limit 98'
    $ok = Wait-Until { $x = Retained; $x['carkit/ex5/state/night_rule'] -eq 'OFF' -and $x['carkit/ex5/state/charge_limit'] -eq '98' } 20
    Check 'a change made in Carkit (here over ADB, as on the card) shows in Home Assistant at once' $ok ''

    # The trip: the car leaves P at home, drives away (out of the home Wi-Fi), comes back.
    Car-Set 'plug=10&powerKw=0&currentA=0&voltage=0&soc=77.5&batteryWh=46600&odometer=3132&speed=0'
    Start-Sleep 12
    $n = Broker-Index
    $tripStart = Get-Date
    Car-Set 'gear=8&gearSelection=8'
    [void](Wait-Until { (Retained)['carkit/ex5/state/gear'] -eq 'D' } 15)
    App-Set '--es wifiHome nosuchnet'          # the home Wi-Fi out of reach
    $ok = Wait-Until { (App).ha.state -eq 'not-home' } 30
    Start-Sleep 2
    $bye = @(Broker-Since $n | Where-Object { $_.topic -eq 'carkit/ex5/status' })
    Check 'away from the home Wi-Fi: the bridge says "offline" itself (retained) and disconnects politely (no last will)' `
        ($ok -and $bye.Count -eq 1 -and $bye[0].payload -eq 'offline' -and $bye[0].from -eq 'carkit-ex5' -and $bye[0].retain -and @((Broker '/clients').open).Count -eq 0) ($bye | ConvertTo-Json -Compress)
    $m = Broker-Index
    Car-Set 'speed=15&odometer=3140'; Start-Sleep 2; Car-Set 'odometer=3150.6&soc=75.2&batteryWh=45300'; Start-Sleep 2; Car-Set 'speed=0'
    Car-Set 'gear=4&gearSelection=4'
    Start-Sleep 3
    Check 'while away nothing is published (no queue)' (@(Broker-Since $m | Where-Object { $_.from -like 'carkit-ex5*' }).Count -eq 0) ''
    App-Set '--es wifiHome AndroidWifi'
    $ok = Wait-Until { (App).ha.state -eq 'connected' } 60
    [void](Wait-Until { @(Pubs $m 'carkit/ex5/event/trip').Count -ge 1 } 15)
    $ev = @(Pubs $m 'carkit/ex5/event/trip')
    $j = $null; if ($ev.Count) { try { $j = $ev[0].payload | ConvertFrom-Json } catch { } }
    Check 'home again: ONE trip summary (QoS 1, not retained) with real times, 18.6 km, battery 77.5 -> 75.2 % (2.3 % used), 1.3 kWh, and the state of now (75.2 %, P)' `
        ($ok -and $ev.Count -eq 1 -and -not $ev[0].retain -and $ev[0].qos -eq 1 -and $j.event_type -eq 'trip' -and $j.distance_km -eq 18.6 -and $j.soc_start -eq 77.5 -and $j.soc_end -eq 75.2 -and $j.soc_used -eq 2.3 -and $j.energy_used_kwh -eq 1.3 -and $j.legs -eq 1 -and
         ([datetime]$j.start) -ge $tripStart.AddMinutes(-1) -and ([datetime]$j.end) -gt ([datetime]$j.start) -and (Retained)['carkit/ex5/state/soc'] -eq '75.2' -and (Retained)['carkit/ex5/state/gear'] -eq 'P') `
        "connected $ok; events $($ev.Count): $(($ev | ForEach-Object { $_.payload }) -join ' | ')"
    App-Set '--es wifiHome nosuchnet'; [void](Wait-Until { (App).ha.state -eq 'not-home' } 30)
    $m = Broker-Index
    App-Set '--es wifiHome AndroidWifi'; [void](Wait-Until { (App).ha.state -eq 'connected' } 60); Start-Sleep 3
    Check 'the next connection without a drive: no second summary' (@(Pubs $m 'carkit/ex5/event/trip').Count -eq 0) ''
    Car-Set 'gear=2&gearSelection=2'; Start-Sleep 2; Car-Set 'odometer=3150.7'; Car-Set 'gear=4&gearSelection=4'; Start-Sleep 3
    Check 'moved in the driveway while connected (R and back to P): no summary' (@(Pubs $m 'carkit/ex5/event/trip').Count -eq 0) ''

    # A crash of the bridge's process: the broker publishes its last will; the rest of Carkit carries on; it comes back.
    $n = Broker-Index; $mainPid = MainPid; $haPid = HaPid
    App-Set '--ez haTestCrash true'
    $will = Wait-Until { @(Broker-Since $n | Where-Object { $_.from -eq 'carkit-ex5 (will)' -and $_.topic -eq 'carkit/ex5/status' -and $_.payload -eq 'offline' -and $_.retain }).Count -ge 1 } 20
    $again = Wait-Until { $h = HaPid; $h -and $h -ne $haPid -and (App).ha.state -eq 'connected' } 60
    Start-Sleep 3
    $crash = Sh 'logcat -d -b crash'
    Sh 'settings put global adb_enabled 2' | Out-Null
    $kept = Wait-Until { (AdbEnabled) -eq '1' } 20
    $a = App
    Check 'the bridge''s process crashes (on purpose): the broker publishes the last will "offline" (retained) at once' $will ''
    Check 'the main process carries on (same pid; Keep ADB open still switches adb_enabled back), Android starts the bridge again, it reconnects and says "online"' `
        ($again -and (MainPid) -eq $mainPid -and $kept -and $a.ha.deaths -eq 1 -and (Retained)['carkit/ex5/status'] -eq 'online' -and (AppLog) -match 'the bridge''s process ENDED unexpectedly' -and $crash -match 'Process: dev\.ex5\.carkit:ha' -and $crash -notmatch 'Process: dev\.ex5\.carkit,') `
        "main $mainPid -> $(MainPid), ha $haPid -> $(HaPid), adb kept $kept, deaths $($a.ha.deaths)"
    Sh 'logcat -b crash -c' | Out-Null        # (the crash on purpose is not one the later checks look for)

    # The name of the Wi-Fi hidden (background location taken away, started from the background): not connected.
    Sh "pm revoke $Pkg android.permission.ACCESS_BACKGROUND_LOCATION" | Out-Null
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    Sh "am force-stop $Pkg" | Out-Null
    Start-Sleep 15                                # (AppOps' settle time, as above)
    App-Set '--ez adbCheck true'
    $ok = Wait-Until { (App).ha.state -eq 'home-unknown' } 60
    Start-Sleep 5
    Check 'with the Wi-Fi''s name hidden the bridge cannot tell home from elsewhere: it does not connect' ($ok -and @((Broker '/clients').open).Count -eq 0 -and (HaLog) -match 'whether this is the home Wi-Fi cannot be told: not connecting') "$((App).ha | ConvertTo-Json -Compress)"
    Sh "pm grant $Pkg android.permission.ACCESS_BACKGROUND_LOCATION" | Out-Null
    $sw = [Diagnostics.Stopwatch]::StartNew(); $temp = 20
    $ok = Wait-Until { $script:temp += 1; Car-Set "outsideTemp=$script:temp"; (App).ha.state -eq 'connected' } 90
    Check "background location given again: the bridge looks again as the car's values come in, and connects ($([int]$sw.Elapsed.TotalSeconds) s)" $ok "$((App).ha | ConvertTo-Json -Compress)"

    # The card, and the password nowhere.
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null; Start-Sleep 3
    $ui = Screen-All
    $missing = @('Home Assistant', 'Connected', 'MQTT server', 'type to change', 'Topic prefix', 'Discovery prefix', 'Encrypted connection', 'What Carkit shares') | Where-Object { $ui -notmatch [regex]::Escape($_) }
    Check 'the page (0.7.0 labels): the switch, the MQTT server''s settings, the state ("Connected"), the saved password (never shown) and what is shared' ($missing.Count -eq 0) "not on the screen: $($missing -join ' / ')"
    $raw = (App) | ConvertTo-Json -Depth 5 -Compress
    $places = @(); if ((AppLog) -match [regex]::Escape($HaSecret)) { $places += 'carkit.log' }; if ((HaLog) -match [regex]::Escape($HaSecret)) { $places += 'carkit-ha.log' }
    if ($raw -match [regex]::Escape($HaSecret)) { $places += 'status' }; if ($ui -match [regex]::Escape($HaSecret)) { $places += 'screen' }
    if ((Sh 'logcat -d') -match [regex]::Escape($HaSecret)) { $places += 'logcat' }
    Check 'the password is in no log, not in the status and not on the screen (the status says only "password": true)' ($places.Count -eq 0 -and $raw -match '"password":true') "found in: $($places -join ', ')"
    Sh 'input keyevent KEYCODE_HOME' | Out-Null

    # TLS, with the broker's own CA given (as PEM, here over ADB in base64), and refused without it.
    $ossl = @('C:\Program Files\Git\mingw64\bin\openssl.exe', 'C:\Program Files\Git\usr\bin\openssl.exe', (Get-Command openssl -ErrorAction SilentlyContinue).Source) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
    if ($ossl) {
        $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        & $ossl req -x509 -newkey rsa:2048 -nodes -keyout "$run\tls-key.pem" -out "$run\tls-cert.pem" -days 2 -subj '/CN=carkit test broker' -addext 'subjectAltName=IP:10.0.2.2' -addext 'basicConstraints=critical,CA:TRUE' 2>&1 | Out-Null
        $ErrorActionPreference = $old
        Start-Broker ($BrokerPort + 2) @('--tls-cert', "`"$run\tls-cert.pem`"", '--tls-key', "`"$run\tls-key.pem`"")
        $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$run\tls-cert.pem"))
        App-Set "--ez haTls true --ei haPort $($BrokerPort + 2) --es haCaB64 $b64"
        $ok = Wait-Until { $x = (App).ha; $x.state -eq 'connected' -and $x.tls -and $x.ca } 45
        Check 'TLS (a broker with a certificate of its own CA, made for this run): with that CA given, connected over TLS, the certificate checked against 10.0.2.2' `
            ($ok -and @((Retained ($BrokerPort + 2)).Keys | Where-Object { $_ -like 'homeassistant/*/config' }).Count -eq $HaEntities) "$((App).ha | ConvertTo-Json -Compress)"
        App-Set "--es haCaB64 ''"
        $ok = Wait-Until { $x = (App).ha; $x.state -eq 'waiting' -and $x.lastError -match 'encrypted' } 45
        Check 'TLS without that CA (Android''s own CAs only): the certificate is refused and nothing is sent' $ok "$((App).ha | ConvertTo-Json -Compress)"
        App-Set "--ez haTls false --ei haPort $BrokerPort"
        [void](Wait-Until { (App).ha.state -eq 'connected' } 60)
        Stop-Broker ($BrokerPort + 2)
    } else { Say '      note: no openssl found: TLS not checked' }

    # Switched off: everything retained is emptied, the process ends.
    $n = Broker-Index
    App-Set '--ez haOn false'
    $ok = Wait-Until { $x = (App).ha; $x.on -eq $false -and $x.state -eq 'off' -and -not (HaPid) } 40
    Start-Sleep 3
    $left = @((Retained).Keys | Where-Object { $_ -like 'carkit/*' -or $_ -like 'homeassistant/*/carkit_ex5/*' })
    $emptied = @(Broker-Since $n | Where-Object { $_.topic -like 'homeassistant/*/carkit_ex5/*/config' -and $_.payload -eq '' -and $_.retain })
    $wills = @(Broker-Since $n | Where-Object { $_.from -like '*(will)' })
    $t = Ha-Traces
    Check 'switched off: every config emptied (retained), the states and the availability too, nothing of Carkit left on the broker; a polite DISCONNECT (no will); the process gone and nothing of it left' `
        ($ok -and $emptied.Count -ge $HaEntities -and $left.Count -eq 0 -and $wills.Count -eq 0 -and (Ha-Nothing $t) -and (App).ha.lastStop -eq 'cleaned' -and (Broker '/clients').notes.text -contains 'carkit-ex5 disconnected (DISCONNECT)') `
        "off and gone $ok (on $((App).ha.on), state $((App).ha.state)), emptied $($emptied.Count), left: $($left -join ', '), wills $($wills.Count), traces $($t | ConvertTo-Json -Compress), lastStop $((App).ha.lastStop)"
    App-Set '--es wifiHome HomeWiFi'
    Stop-Broker $BrokerPort
    Car-Reset

    # ---- the car's service is absent
    Stop-Car
    $ok = Wait-Until { (App).connected -eq $false } 45
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null; Start-Sleep 3
    $a = App; $ui = Screen-Text
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'the car''s service gone: the app keeps running and says so on the screen (0.7.0: a banner, "Carkit can''t reach the car''s systems right now")' `
        ($ok -and $a.service -and $a.state -eq 'no-vhal' -and $ui -match 'reach the car' -and (Sh "pidof $Pkg").Trim() -match '^\d+' -and $crashes.Count -eq 0) "state $($a.state); $(($crashes | Select-Object -First 5) -join ' / ')"
    Start-Car
    $ok = Wait-Until { (App).connected -eq $true } 90
    Check 'the service back: the app reconnects by itself and sends nothing' ($ok -and (Sets) -eq 0) "connected $((App).connected), sets $(Sets)"

    # ==== 0.5.0 (logic): Wi-Fi at home after a refusal, ADB on request, its migration and secret, the AA setting ====
    # (Everything here runs against the pretend car and pretend phone; nothing of it was tried on the car.)
    Say ''
    Say '-- 0.5.0: Wi-Fi at home keeps watching after a refused switch-on'
    Car-Reset
    Ensure-Wifi
    App-Set '--es adbMode always'                # Wi-Fi goes off below: "always" keeps this test's link
    App-Set '--ez wifiOn true --es wifiHome AndroidWifi --ez homeAllowOpenForTest true'
    Car-Set "plug=18&$Charging"
    [void](Wait-Until { (App).wifi.holding } 45)
    Sh "appops set $Pkg CHANGE_WIFI_STATE ignore" | Out-Null       # the system refuses Carkit's setWifiEnabled from here
    Sh 'svc wifi disable' | Out-Null
    $ok = Wait-Until { (App).wifi.state -eq 'cannot-switch-wifi-on' } 90
    $w = (App).wifi
    Check 'plugged in at home, Wi-Fi switched off, and the system refuses to switch it on: "cannot switch Wi-Fi on", and it keeps watching (not "nothing more until the next plug-in")' `
        ($ok -and (AppLog) -match 'keeps watching' -and $w.refusedReason -ne '') ($w | ConvertTo-Json -Compress)
    Sh 'svc wifi enable' | Out-Null               # someone else switches it on (on the car: by hand, 08:02:05)
    $ok = Wait-Until { $x = (App).wifi; $x.state -eq 'home' -and $x.holding } 90
    Check 'Wi-Fi switched on by someone else: back on the home network it is held again, without a new plug-in (08:02:12 held nothing in 0.4.0)' `
        $ok "$((App).wifi | ConvertTo-Json -Compress)"
    Sh "appops set $Pkg CHANGE_WIFI_STATE allow" | Out-Null
    Unplug
    App-Set '--ez wifiOn false'
    Ensure-Wifi

    Say ''
    Say '-- 0.5.0: ADB on request: the migration, the secret over ADB, the protocol from this computer (tools\adb-open.ps1)'
    App-Set '--ez adbTestFresh true'
    Start-Sleep 5
    $a = App
    Check 'a fresh install (0.10.2): ADB is left to the car: the mode "off", no window, ADB still open 5 s later' `
        ($a.adbRequest.mode -eq 'off' -and -not $a.adbRequest.windowOpen -and (AdbEnabled) -eq '1') ($a.adbRequest | ConvertTo-Json -Compress)
    App-Set '--es adbMode request'
    Start-Sleep 5
    $a = App
    Check '"When Carstick asks" chosen before any computer fetched the secret: a first window of 30 min (so that one can), ADB kept open for it' `
        ($a.adbRequest.mode -eq 'request' -and $a.adbRequest.windowOpen -and $a.adbRequest.until -gt ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() + 25 * 60000) -and (AdbEnabled) -eq '1') ($a.adbRequest | ConvertTo-Json -Compress)
    App-Set '--ez adbTestPretend040 true'
    Start-Sleep 2
    $a = App
    Check 'an upgrade from 0.4.0 in the mode "only on the home Wi-Fi": stays in it (ADB as before), the switch waits for the first fetch of the secret' `
        ($a.adb.mode -eq 'home' -and $a.adbRequest.migrationPending -and (AdbEnabled) -eq '1') "adb $($a.adb.mode); $($a.adbRequest | ConvertTo-Json -Compress)"
    $r = Sh "su 1000 content read --uri content://$Pkg.secrets/adb 2>&1"
    Start-Sleep 1
    Check 'the secret''s provider refuses another uid (here the system, uid 1000, which does hold DUMP): no secret, logged, the migration still waits' `
        ($r -notmatch 'ADB_SECRET=' -and (AppLog) -match 'uid 1000, which is neither root nor the ADB shell: REFUSED' -and (App).adbRequest.migrationPending) ($r -replace '\s+', ' ')
    $r = Sh "content read --uri content://$Pkg.secrets/adb"
    $secret = if ($r -match 'ADB_SECRET=([0-9a-f]{64})') { $Matches[1] } else { '' }
    $ok = Wait-Until { $x = App; $x.adbRequest.mode -eq 'request' -and $x.adbRequest.windowOpen } 20
    $a = App
    Check 'the ADB shell reads the secret (ADB_SECRET=<64 hex>); the fetch is recorded, and the upgrade switches to "ADB on request" with a first window' `
        ($secret -and $ok -and -not $a.adbRequest.migrationPending -and $a.adbRequest.fetchedAt -gt 0 -and (AdbEnabled) -eq '1') ($a.adbRequest | ConvertTo-Json -Compress)
    App-Set '--ez adbTestLoopback true'
    $ok = Wait-Until { (App).adbRequest.listening } 20
    $fwdPort = $BrokerPort + 20
    Adb forward "tcp:$fwdPort" 'tcp:29090' | Out-Null
    $secretsFile = Join-Path $run 'SECRETS'
    [IO.File]::WriteAllText($secretsFile, "ADB_SECRET=$secret`n", (New-Object Text.UTF8Encoding $false))
    $tool = Join-Path $Root 'tools\adb-open.ps1'
    function Gate([string]$Op, [int]$Minutes = 30, [string]$File = $secretsFile) {
        $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
        try { $o = & powershell -NoProfile -ExecutionPolicy Bypass -File $tool $Op -Car 127.0.0.1 -Port $fwdPort -Minutes $Minutes -Secrets $File 2>&1 | ForEach-Object { "$_" } }
        finally { $ErrorActionPreference = $old }
        return ($o -join ' ')
    }
    $s = Gate 'status'
    Check 'the request port listens (here also on 127.0.0.1, a test hook, reached through adb forward); "status" answers with the window' `
        ($ok -and $s -match 'ADB window open until') "$s; $((App).adbRequest | ConvertTo-Json -Compress)"
    $t0 = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $o = Gate 'open' 45
    $u1 = (App).adbRequest.until
    $e = Gate 'extend' 90
    $u2 = (App).adbRequest.until
    Check 'open 45 min, then extend to 90 min: the window follows, ADB stays open, each request logged' `
        ($o -match 'open until' -and [math]::Abs($u1 - ($t0 + 45 * 60000)) -lt 30000 -and [math]::Abs($u2 - ($t0 + 90 * 60000)) -lt 30000 -and (AdbEnabled) -eq '1' -and (AppLog) -match 'request extend 90 min from') "open: $o; extend: $e; until $u1 then $u2"
    $bad = Join-Path $run 'SECRETS-wrong'
    [IO.File]::WriteAllText($bad, "ADB_SECRET=$('0' * 64)`n", (New-Object Text.UTF8Encoding $false))
    $w = Gate 'open' 30 $bad
    Check 'a wrong key: refused with the short text "wrong key", the window unchanged, the secret never in the log' `
        ($w -match 'Refused: wrong key' -and (App).adbRequest.until -eq $u2 -and (AppLog) -notmatch $secret) $w
    App-Set '--ei adbTestRescueSec 25'            # "close" closes ADB, and with it this link: Carkit itself opens it again after 25 s
    $c = Gate 'close'
    Start-Sleep 10
    $back = Wait-Until { (Link) -eq 'device' -and (AdbEnabled) -eq '1' } 120
    Check 'close from this computer: "No ADB window open", ADB closed at once (and brought back by the test''s rescue)' `
        ($c -match 'No ADB window open' -and $back -and (AppLog) -match 'request close from' -and (AppLog) -match 'adb_enabled set to 0') $c
    Adb forward --remove "tcp:$fwdPort" | Out-Null
    App-Set '--ez adbTestLoopback false --es adbMode always'
    # adbd was restarted by the close, and with it went the adb reverse that lets the app reach the pretend car: set up again.
    Adb reverse "tcp:40004" "tcp:$VhalPort" | Out-Null
    [void](Wait-Until { (App).connected -eq $true } 60)

    Say ''
    Say '-- 0.5.0: Android Auto and the home Wi-Fi: use_for_projection (the emulator has no projection service: the automatic start can only be seen asking)'
    $homeLat = '52.0000'; $homeLon = '4.0000'
    Sh 'settings put global use_for_projection 1' | Out-Null
    App-Set "--ez aaRule true --es aaHome `"$homeLat,$homeLon`""
    Car-Set 'gear=4'
    Adb emu geo fix $homeLon $homeLat | Out-Null
    [void](Wait-Until { (App).aa.atHome -eq $true } 30)
    Sh 'input keyevent 223' | Out-Null            # the screen off: the driver leaves
    $ok = Wait-Until { (Sh 'settings get global use_for_projection').Trim() -eq '0' } 20
    Check 'the driver leaves at home in P (the screen goes off), the rule on: use_for_projection = 0, so the next start joins the home Wi-Fi; the write is logged with its reason' `
        ($ok -and (AppLog) -match 'use_for_projection 1 -> 0: the screen went off') "$((App).aa | ConvertTo-Json -Compress)"
    Sh 'input keyevent 224' | Out-Null
    Adb emu geo fix '4.0000' '52.0500' | Out-Null  # about 5.6 km away
    [void](Wait-Until { (App).aa.atHome -eq $false } 30)
    Check 'away from home: use_for_projection back to 1 at once (a start away from home always brings Android Auto)' `
        ((Sh 'settings get global use_for_projection').Trim() -eq '1') "$((App).aa | ConvertTo-Json -Compress)"
    Adb emu geo fix $homeLon $homeLat | Out-Null
    [void](Wait-Until { (App).aa.atHome -eq $true } 30)
    Sh 'settings put global use_for_projection 0' | Out-Null      # as the car's own Wi-Fi switch leaves it
    Start-Sleep 2
    Car-Set 'gear=8'
    $ok = Wait-Until { (Sh 'settings get global use_for_projection').Trim() -eq '1' -and (AppLog) -match 'the projection service cannot be reached' } 30
    $n = Sh 'dumpsys notification --noredact'
    Check 'leaving P with the setting at 0 and no hotspot: back to 1 at once and the projection service asked (here: not on this device, logged); no notification (fully automatic)' `
        ($ok -and $n -notmatch 'Android Auto did not start' -and (AppLog) -match 'use_for_projection 0 -> 1: left P' -and (App).aa.tries -ge 1) "$((App).aa | ConvertTo-Json -Compress)"
    $t = (App).aa.tries
    Start-Sleep 25
    $a = App
    Check 'after 25 s: no more than one further try (20 s, then 40 s, 80 s; none at all when Bluetooth says no phone is connected), and still no notification' `
        ($a.aa.tries -le ($t + 1) -and $a.aa.tries -le 3 -and (Sh 'dumpsys notification --noredact') -notmatch 'Android Auto did not start') "tries $t then $($a.aa.tries); $($a.aa | ConvertTo-Json -Compress)"
    Car-Set 'gear=4'
    Sh 'settings put global use_for_projection 1' | Out-Null

    # "Start Android Auto": the big button in the Wi-Fi & Android Auto section and "Start" on the Overview's
    # Android Auto tile. The emulator has no projection service: the call is attempted and the failure shown in plain words.
    Sh 'settings put global use_for_projection 0' | Out-Null
    Sh "am start -n $Pkg/.MainActivity --es section aa" | Out-Null; Start-Sleep 3
    $tapped = Screen-Tap 'Start Android Auto'
    $ok = Wait-Until { (App).aa.button -eq 'failed' } 20
    $a = App; $ui = Screen-Text
    Check '"Start Android Auto" on the Android Auto page: use_for_projection set to 1, the panel''s call attempted (logged), and the row says why it failed here ("not on this device"), untested on the car' `
        ($tapped -and $ok -and (Sh 'settings get global use_for_projection').Trim() -eq '1' -and (AppLog) -match 'Start Android Auto \(the card\): the same call as the Android Auto icon' -and $a.aa.buttonText -match 'projection service is not on this device' -and $ui -match 'not on this device') "tapped $tapped; $($a.aa | ConvertTo-Json -Compress)"
    Check '"Use home Wi-Fi now" shows only while the radio is taken by Android Auto: here, on Wi-Fi, it is not on the page' `
        ($a.aa.radio -eq 'wifi' -and $ui -notmatch 'Use home Wi-Fi now') "radio $($a.aa.radio)"
    Sh "am start -n $Pkg/.MainActivity --es section overview" | Out-Null; Start-Sleep 3
    $n0 = ([regex]::Matches((AppLog), 'Start Android Auto \(the card\)')).Count
    $tapped = Screen-Tap 'Start'
    $ok = Wait-Until { ([regex]::Matches((AppLog), 'Start Android Auto \(the card\)')).Count -gt $n0 -and (App).aa.button -eq 'failed' } 20
    $ui = Screen-Text
    Check '"Start" on the Overview''s Android Auto tile does the same, and the tile shows the outcome' ($tapped -and $ok -and $ui -match 'not on this device') "tapped $tapped"
    Sh 'settings put global use_for_projection 1' | Out-Null
    App-Set '--ez aaRule false'
    Car-Reset

    # ---- a second Android user (the car runs its apps as user 10)
    Sh "am force-stop $Pkg" | Out-Null
    $r = Sh 'pm create-user car'
    $uid = if ($r -match 'id (\d+)') { [int]$Matches[1] } else { -1 }
    if ($uid -gt 0) {
        Sh "am switch-user $uid" | Out-Null
        [void](Wait-Until { (Sh 'am get-current-user').Trim() -eq "$uid" } 120)
        Start-Sleep 30
        Sh "pm install-existing --user $uid $Pkg" | Out-Null
        Car-Reset
        # This user has accepted nothing yet (every Android user is asked for itself): nothing may run until then.
        Sh "am start --user $uid -W -n $Pkg/.MainActivity" | Out-Null; Start-Sleep 5
        Check "as Android user $uid, before the terms are accepted: nothing runs" (-not (App $uid).service) "status: $(App $uid | ConvertTo-Json -Compress)"
        Sh "am broadcast --user $uid --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
        # The mode "always" before the first start: this user's copy has its own settings (home "HomeWiFi").
        Sh "am broadcast --user $uid --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
        Sh "am start --user $uid -W -n $Pkg/.MainActivity" | Out-Null
        # (a new user's first screen may sit in front of the app: this starts the service all the same)
        # ("really send the stop" too: this user's copy has it off, the default)
        Sh "am broadcast --user $uid --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --ez enabled true --ez chargeSendStop true" | Out-Null
        $ok = Wait-Until { $x = App $uid; $x.connected -eq $true -and $x.soc -eq 80 } 75
        $a = App $uid
        Check "as Android user $uid (the car uses user 10): the app starts, connects and reads the car" ($ok -and $a.service -and $a.sendStop) "status: $($a | ConvertTo-Json -Compress)"
        Car-Set "soc=98.4&plug=18&$Charging"
        $ok = Wait-Until { (Sets) -ge 1 } 45
        Start-Sleep 8
        Check "as user $uid`: the stop goes out once" ($ok -and (Sets) -eq 1) "sets $(Sets)"
        # Keep ADB open from the second user (the copy for user 0 was ended above and stays ended).
        $a = App $uid
        Sh 'settings put global adb_enabled 2' | Out-Null
        $ok = Wait-Until { (AdbEnabled) -eq '1' } 30
        Check "as user $uid`: the permission given once counts for this user too, and Keep ADB open switches adb_enabled back to 1 from here" `
            ($ok -and $a.adb.permission -and (AppLog $uid) -match 'adb_enabled set to 1') "permission $($a.adb.permission), adb_enabled $(AdbEnabled)"
        Sh 'settings put global adb_enabled 1' | Out-Null
    } else { Check 'a second Android user could be created on the emulator' $false $r }

    # ---- the app's own log, kept beside the report
    $logCopy = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator.log")
    $text = AppLog
    $listing = Sh "content query --uri content://$Pkg.logs"
    if ($uid -gt 0) { $text = "--- Android user 0`n$text`n--- Android user $uid`n" + (AppLog $uid) }
    $text += "`n--- the Home Assistant bridge's process (carkit-ha.log), Android user 0`n" + (HaLog)
    [IO.File]::WriteAllText($logCopy, $text, (New-Object Text.UTF8Encoding $false))
    Check 'the app wrote its log (every value it saw, every decision), and ADB can read it without root' `
        ($text -match 'STOP sent: AC charging switch = 0' -and $text -match 'car: battery 98' -and $text -match 'plug-in over \(unplugged\)' -and $listing -match 'name=carkit\.log') "listing: $listing"
    $r = Sh "content read --uri content://$Pkg.logs/../shared_prefs/charge.xml 2>&1"
    Check 'that way gives the log files and nothing else of the app' ($r -notmatch '<map>|<boolean|<int ') $r

    # ---- last, because ADB may not come back: a restart that leaves ADB off, as the car's restart does
    Say ''
    Say '-- Keep ADB open across a restart that switches ADB off (as the car''s does)'
    if ($uid -gt 0) {
        Sh 'am switch-user 0' | Out-Null
        [void](Wait-Until { (Sh 'am get-current-user').Trim() -eq '0' } 120)
        Sh "pm remove-user $uid" | Out-Null
    }
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null      # (the copy for user 0 was ended above: started again so the boot reaches it)
    [void](Wait-Until { (App).service -eq $true } 30)
    Adb root | Out-Null
    [void](Wait-Until { (Link) -eq 'device' -and (Sh 'id -u').Trim() -eq '0' } 60)
    # The car after the stick: ADB's network port in persist.adb.tcp.port; after a restart persist.sys.usb.config has
    # no "adb", so Android starts with adb_enabled = 0 and ADB's service stopped. Only Carkit can bring it back here.
    Sh 'setprop persist.adb.tcp.port 5566' | Out-Null
    Sh 'setprop persist.sys.usb.config none' | Out-Null
    Sh 'sync' | Out-Null
    Adb reboot | Out-Null
    Start-Sleep 15
    $back = Wait-Until { (Link) -eq 'device' } 300
    if ($back) {
        Wait-Boot
        Start-Sleep 25                     # the 5 s and 20 s looks after the write
        $log = AppLog
        $lines = @($log -split "`n"); $from = 0
        for ($i = 0; $i -lt $lines.Count; $i++) { if ($lines[$i] -match 'woken by android\.intent\.action\.BOOT_COMPLETED') { $from = $i } }
        $new = ($lines | Select-Object -Skip $from) -join "`n"
        $all = Sh 'logcat -d -b all'
        $ctl = @($all -split "`n" | Where-Object { $_ -match "ctl\.start for 'adbd' from pid \d+ \(system_server\)" })
        $tcp = @($all -split "`n" | Where-Object { $_ -match 'adbd listening on tcp:5566' })
        Check 'after the restart ADB came back, and it was Carkit: it found adb_enabled = 0 at its start and set it to 1' `
            ($new -match 'started: always, first start of the app since the head unit started; adb_enabled=0' -and $new -match 'adb_enabled set to 1 \(1st time in a row' -and (AdbEnabled) -eq '1') `
            (($new -split "`n" | Where-Object { $_ -match '\badb\b' } | Select-Object -First 6) -join "`n      ")
        Check 'Android started ADB''s service on that write and it opened port 5566 (adbd running in Carkit''s look 5 s later; adbd: listening on tcp:5566)' `
            ($new -match '5 s after switching it on: adb_enabled=1, .*init\.svc\.adbd=\[running\]' -and $tcp.Count -ge 1) "init's ctl.start lines from system_server $($ctl.Count), listening lines $($tcp.Count)"
        # Carkit cannot write system properties (no permission for it); Android's own UsbDeviceManager adds "adb" to
        # persist.sys.usb.config when adb_enabled becomes 1. Written down, not checked.
        Say "      note: persist.sys.usb.config after Carkit's adb_enabled = 1: [$((Sh 'getprop persist.sys.usb.config').Trim())] (was none; Android's UsbDeviceManager adds adb itself)"
        $answers = if ($new -match 'NO LISTENER|does NOT answer') { 'does NOT answer (the emulator''s adbd hands its port to the emulator''s own pipe, so this says nothing about the car)' } else { 'answers' }
        Say "      note: the app's own look at 127.0.0.1:5566 on the emulator: $answers"
        [IO.File]::AppendAllText($logCopy, "`n--- Android user 0, after the restart that switched ADB off`n$new`n", (New-Object Text.UTF8Encoding $false))
    } else {
        Check 'after a restart that switches ADB off, Carkit brings ADB back' $false 'the emulator''s ADB did not come back within 5 minutes'
    }
}
finally {
    Stop-Car
    foreach ($p in @($brokers.Keys)) { Stop-Broker $p }
    Adb emu kill | Out-Null
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}

Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    # (the emulator's files can stay locked for a few seconds after it ended)
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
    if (Test-Path -LiteralPath $run) { Write-Host "could not delete $run" }
}
if ($failed) { exit 1 }
