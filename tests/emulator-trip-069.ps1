#requires -Version 5.1
<#
.SYNOPSIS
  0.6.9: "End a trip when the car turns off", on a throwaway Android 11 emulator against a pretend car
  (tests\fake_vhal.py, which plays the car as found: the usage mode only in the MCU log, the vehicle
  service's own usage mode 0x2140741C stuck at 1; the flip of TRIP_FUNC_AUTO_RESET_OPTION 0x214072A9 to 1 makes it
  start a new Current Trip, as the test chooses; a write of TRIP_FUNC_RESET would only be recorded, and fails the test).

.DESCRIPTION
    .\tests\emulator-trip-069.ps1        (after .\build.ps1; about 18 minutes)

  What it checks: the usage mode is taken from the MCU log (not from the stuck 0x2140741C); off by default (a
  switch-off and a drive write nothing, but Carkit's own "This drive" starts again); switched on, a drive, 66 s out of
  "ready" and the next drive start give one flip (0x214072A9 = 1) about 5 s after "ready" and the put-back (= 3) about
  2 s later, CONFIRMED by the Current Trip going to 0, the Tripmeter untouched; a stop of 10 s writes nothing; Carkit
  force-stopped and started again while driving writes nothing; Carkit started while the car stands, with the MCU's
  own count over a minute, owes a new drive; a head unit that was off for 10 minutes owes one; "New trip now" at usage
  mode 2 flips, at usage mode 1 is refused; a car that does nothing on the flip gives NOT CONFIRMED after 6 minutes;
  never a write of TRIP_FUNC_RESET (the Tripmeter); the Current Trip page and its Overview tile; no crash. What it
  cannot check: the real car (whether the flip starts a new Current Trip there is unproven).

  The report goes to dist\carkit-<version>.emulator-trip.txt (with .log and .png). Its own emulator (console port
  5622), adb server (5067) and pretend car (40054/40055); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5622,
    [int]$AdbPort = 5067,
    [int]$VhalPort = 40054,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1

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
foreach ($p in $VhalPort, $ControlPort, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('trip-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_trip_api30'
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
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function Screen-Text {
    foreach ($try in 1..4) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        # a slow emulator's own "System UI isn't responding" dialog covers the app: answer "Wait" and look again
        $anr = [regex]::Match($x, 'text="Wait"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
        if ($x -match "isn.t responding" -and $anr.Success) {
            Sh "input tap $([int](([int]$anr.Groups[1].Value + [int]$anr.Groups[3].Value) / 2)) $([int](([int]$anr.Groups[2].Value + [int]$anr.Groups[4].Value) / 2))" | Out-Null
            Start-Sleep 3
            continue
        }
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

function Car { return Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5 }
function TripSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'tripAutoOption' -and $_.ints[0] -eq 1 }) }
function OptionSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'tripAutoOption' }) }
function TripmeterSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'tripReset' }) }
function Trip { return (App).trip }
function Um([int]$U) { Car-Set "um=$U" }
function Moved([double]$Km, [int]$Sec) {
    $v = (Car).values
    Car-Set ("tripCur={0}&tripSub={1}&tripCurS={2}&tripSubS={3}" -f ([double]$v.tripCur + $Km).ToString([Globalization.CultureInfo]::InvariantCulture), ([double]$v.tripSub + $Km).ToString([Globalization.CultureInfo]::InvariantCulture), ([int]$v.tripCurS + $Sec), ([int]$v.tripSubS + $Sec))
}

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Current Trip (0.6.9) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    Start-Vhal
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 8) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', '')"
    Say "car     tests\fake_vhal.py through adb reverse (awake, MCU usage mode 2; Current Trip 7.5 km / 14 min, Tripmeter 3139.8 km)"
    Say ''
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null

    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section trip" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    Check 'the app runs and is connected to the pretend car' $ok ''
    Um 2
    $ok = Wait-Until { $t = Trip; $t.usage -eq 2 -and $t.currentKm -eq 7.5 -and $t.tripmeterKm -eq 3139.8 -and $t.serviceUsage -eq '3' } 30
    $t = Trip
    Check 'the status: off by default, a minute, the flip puts back 3, the usage mode from the MCU log (2), and beside it the vehicle service''s own (0x2140751C = 3, the same mode)' `
        ($ok -and $t.on -eq $false -and $t.offMinSec -eq 60 -and $t.restoreOption -eq 3 -and $t.usageFrom -match 'PWR|TRIP' -and $t.serviceUsage -eq '3' -and $t.owed -eq $false) ($t | ConvertTo-Json -Compress)
    Check 'the vehicle service''s usage mode is logged beside the MCU log''s' ((AppLog) -match 'usage mode of the vehicle service \(0x2140751c\) = 3 = 2 .*first value; the MCU log says') ''

    Say ''
    Say '-- Off by default'
    Um 13; Start-Sleep 3; Moved 0.3 60; Um 2
    Start-Sleep 66
    $lg = AppLog
    Check 'out of "ready" for more than a minute: a new drive owed and logged ("only Carkit''s own figures")' `
        ((Trip).owed -eq $true -and $lg -match 'new drive owed: .*\(switched off: only Carkit.s own figures\)') ''
    Um 13
    Start-Sleep 12
    $t = Trip
    Check 'the drive start writes nothing while the switch is off; the owed drive is used for "This drive" only' `
        (@(TripSets).Count -eq 0 -and $t.owed -eq $false -and $t.driveSince -gt 0 -and (AppLog) -match 'switched off, nothing written') "sets $(@(TripSets).Count) $($t | ConvertTo-Json -Compress)"
    Moved 1.2 180
    Start-Sleep 3
    Check 'Carkit''s "This drive" counts the Current Trip''s rise (1.2 km, 3 min)' ([math]::Abs((Trip).driveKm - 1.2) -lt 0.05 -and (Trip).driveS -eq 180) ((Trip) | ConvertTo-Json -Compress)

    Say ''
    Say '-- Switched on'
    App-Set '--ez tripOn true'
    [void](Wait-Until { (Trip).on -eq $true } 10)
    Check 'the switch over ADB: on, and logged' ((Trip).on -eq $true -and (AppLog) -match 'setting: "End a trip when the car turns off" ON') ''
    Um 2
    Start-Sleep 66
    Check 'out of "ready" for 66 s: a new drive owed' ((Trip).owed -eq $true) ((Trip) | ConvertTo-Json -Compress)
    Um 13
    $t0 = Get-Date
    $ok = Wait-Until { @(TripSets).Count -ge 1 } 15
    $after = ((Get-Date) - $t0).TotalSeconds
    $ok2 = Wait-Until { (Trip).confirmed -ge 1 } 30
    Start-Sleep 2
    Start-Sleep 3
    $s = @(OptionSets); $t = Trip; $lg = AppLog; $c = Car
    Check "the drive start: one flip 0x214072A9 = 1 about 5 s later (here $([math]::Round($after,1)) s), then = 3 (put back)" `
        ($ok -and $s.Count -eq 2 -and $s[0].ints[0] -eq 1 -and $s[1].ints[0] -eq 3 -and $after -ge 4 -and $after -le 10 -and $null -eq $t.restoreOwed) "sets $($s.Count) $($s | ConvertTo-Json -Compress)"
    Check 'the flip is logged and CONFIRMED (the Current Trip at 0); the Tripmeter untouched, never a TRIP_FUNC_RESET' `
        ($ok2 -and $lg -match 'WRITE 0x214072a9 \(TRIP_FUNC_AUTO_RESET_OPTION\) = 1' -and $lg -match 'new Current Trip CONFIRMED' -and $t.owed -eq $false -and $t.flips -eq 1 -and $c.values.tripCur -eq 0 -and $c.values.tripSub -gt 3000 -and @(TripmeterSets).Count -eq 0) ($t | ConvertTo-Json -Compress)

    Say ''
    Say '-- What must not split a trip'
    Moved 0.4 100
    Start-Sleep 2
    Um 2; Start-Sleep 10; Um 13
    Start-Sleep 12
    Check 'a stop of 10 s: no write, logged as not a switch-off' (@(TripSets).Count -eq 1 -and (Trip).owed -eq $false -and (AppLog) -match 'ready again after \d+ s: shorter than 60') "sets $(@(TripSets).Count)"
    Sh "am force-stop $Pkg" | Out-Null
    Start-Sleep 3
    Sh "am start -W -n $Pkg/.MainActivity --es section trip" | Out-Null
    [void](Wait-Until { (App).connected -eq $true } 45)
    Start-Sleep 12
    Check 'Carkit force-stopped and started again while driving (the MCU window still holds the stop before): no write, logged as a restart' `
        (@(TripSets).Count -eq 1 -and (Trip).owed -eq $false -and (Trip).usage -eq 13 -and (AppLog) -match 'restarted after \d+ s: not a switch-off, the trip goes on') "sets $(@(TripSets).Count) $((Trip) | ConvertTo-Json -Compress)"

    Say ''
    Say '-- Carkit started while the car stands: the MCU''s own count'
    Um 2
    Sh "am force-stop $Pkg" | Out-Null
    Start-Sleep 70
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/mcutick?sec=5" -TimeoutSec 5 | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section trip" | Out-Null
    [void](Wait-Until { (App).connected -eq $true } 45)
    $ok = Wait-Until { (Trip).owed -eq $true } 20
    Check 'a TRIP line saying more than a minute out of driving: a new drive owed ("the MCU counts")' ($ok -and (Trip).owedWhy -match 'the MCU counts') ((Trip) | ConvertTo-Json -Compress)
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/mcutick?sec=30" -TimeoutSec 5 | Out-Null
    Moved 0.5 60
    Um 13
    $ok = Wait-Until { (Trip).confirmed -ge 2 } 40
    Check 'and the drive start flips: two flips in all, both CONFIRMED' ($ok -and @(TripSets).Count -eq 2) "sets $(@(TripSets).Count), $((Trip) | ConvertTo-Json -Compress)"

    Say ''
    Say '-- A head unit that was off (the car powers the whole screen off when it is abandoned)'
    Moved 0.6 90
    Sh "am force-stop $Pkg" | Out-Null
    Start-Sleep 2
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --ei tripTestLastAliveAgoSec 600" | Out-Null
    Start-Sleep 1
    Um 2
    Sh "am start -W -n $Pkg/.MainActivity --es section trip" | Out-Null
    [void](Wait-Until { (App).connected -eq $true } 45)
    $ok = Wait-Until { (Trip).owed -eq $true } 10
    Check 'started after 10 minutes without a sign of life: a new drive owed ("the head unit was off ... the car was switched off")' ($ok -and (AppLog) -match 'the head unit was off from .* \(10 min\): the car was switched off') ((Trip) | ConvertTo-Json -Compress)
    Um 13
    $ok = Wait-Until { (Trip).confirmed -ge 3 } 40
    Check 'and the drive start flips: three flips in all, all CONFIRMED' ($ok -and @(TripSets).Count -eq 3) "sets $(@(TripSets).Count), $((Trip) | ConvertTo-Json -Compress)"

    Say ''
    Say '-- "New trip now"'
    Moved 3.2 400
    Start-Sleep 2
    Um 2
    Start-Sleep 2
    App-Set '--ez tripNow true'
    $ok = Wait-Until { (Trip).confirmed -ge 4 } 40
    Check 'with the car on but not ready (usage mode 2, where 0.6.7 refused): flipped at once and CONFIRMED' ($ok -and @(TripSets).Count -eq 4 -and (Trip).lastNow -match 'sent' -and (AppLog) -match 'ADB \(debug.SET tripNow\)') "sets $(@(TripSets).Count), lastNow $((Trip).lastNow)"
    Um 1
    Start-Sleep 2
    App-Set '--ez tripNow true'
    Start-Sleep 4
    Check 'while switched off (usage mode 1): refused, nothing sent' (@(TripSets).Count -eq 4 -and (Trip).lastNow -match 'not sent: the car is switched off') "lastNow $((Trip).lastNow)"
    Um 2

    Say ''
    Say '-- A car that does nothing on the flip'
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/trip?does=nothing" -TimeoutSec 5 | Out-Null
    Moved 1.1 200
    Start-Sleep 2
    App-Set '--ez tripNow true'
    $ok = Wait-Until { (Trip).notConfirmed -ge 1 } 420
    Check 'the Current Trip goes on: NOT CONFIRMED after 6 minutes, logged; the option put back all the same' `
        ($ok -and (Trip).lastResult -match 'NOT CONFIRMED' -and (AppLog) -match 'NOT CONFIRMED' -and @(OptionSets).Count -eq 10 -and (@(OptionSets)[-1]).ints[0] -eq 3) ((Trip) | ConvertTo-Json -Compress)
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/trip?does=current" -TimeoutSec 5 | Out-Null
    Check 'never a write of TRIP_FUNC_RESET (0x212072A8, the Tripmeter) in the whole run' (@(TripmeterSets).Count -eq 0) "$(@(TripmeterSets).Count) sets"

    Say ''
    Say '-- The page and the Overview tile'
    $shot = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-trip.png")
    Sh "am start -n $Pkg/.MainActivity --es section trip --ez open true" | Out-Null; Start-Sleep 4
    $ui = Screen-Text
    Sh 'screencap -p /data/local/tmp/sc.png' | Out-Null; Adb pull /data/local/tmp/sc.png $shot | Out-Null; Sh 'rm -f /data/local/tmp/sc.png' | Out-Null
    Check 'the Trip meter page (0.7.1): the switch "New trip each time you drive", "Now" with "This drive", "New trip now"' `
        ($ui -match 'text="New trip each time you drive"' -and $ui -match 'text="New trip now"' -and $ui -match 'text="Start a new trip now"' -and $ui -match 'This drive \(since') `
        ((@([regex]::Matches($ui, 'text="[^"]+"') | ForEach-Object { $_.Value }) -join ' ') -replace '^(.{0,900}).*$', '$1')
    Sh "am start -n $Pkg/.MainActivity --es section overview" | Out-Null; Start-Sleep 3
    # (the left rail says "Trip meter" too: the tile is the one furthest right)
    $ms = @([regex]::Matches((Screen-Text), 'text="Trip meter"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'))
    $ok = $ms.Count -ge 2
    if ($ok) {
        $m = $ms | Sort-Object { [int]$_.Groups[1].Value } | Select-Object -Last 1
        Sh "input tap $([int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2)) $([int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2))" | Out-Null
    }
    Start-Sleep 2
    $ui2 = Screen-Text
    Check 'the Overview has a "Trip meter" tile, and it opens the page' ($ok -and $ui2 -match 'text="New trip each time you drive"') ''
    Sh 'input keyevent KEYCODE_HOME' | Out-Null

    Sh 'cmd uimode night yes' | Out-Null; Start-Sleep 3; Sh 'cmd uimode night no' | Out-Null; Start-Sleep 2
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-trip.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
}
finally {
    foreach ($p in $fakes) { if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-trip.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
