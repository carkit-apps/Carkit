#requires -Version 5.1
<#
.SYNOPSIS
  0.6.1: "Stop charging" (the desktop icon, its toggle to "Resume charging"), "Unlock again to stop charging" (0.8.0: "Press unlock twice on the key") and
  "Stop charging when a door opens", on a throwaway Android 11 emulator against a pretend car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-stopcharging.ps1        (after .\build.ps1; about 9 minutes)

  What it checks: the second launcher icon and the app shortcut; DzB's "Charging" tile's tap (CHARGE_BUTTON with
  "who"; 0.7.5: the small "Charging" app and its switch are gone, and so are their checks); STOP_CHARGING_ONLY
  (stops, and tapped again does not resume); the icon with the car not plugged in, plugged in and
  charging (the AC switch 0 sent, the plug-in held), tapped again (the AC switch 1, charging back, the limit's rules
  again), and again (stopped); the unlock press from MCU log lines (and a lock press that does not count); a door
  opening before and after the gain (0.6.2: the EX5's door vector 0x214174A3 and the tailgate status 0x214073BC, with
  DOOR_POS left at 0); the unplug ending it; the Charging page; a car that leaves the door vector out of "send all
  values" (asked once more, then logged); no crash. What it cannot check: the real car's answer to the two writes,
  its MCU log and its door signal on the gRPC service, the launcher of the car.

  The report goes to dist\carkit-<version>.emulator-stopcharging.txt (with .log and .png). Its own emulator (console
  port 5586), adb server (5051) and pretend car (40024/40025); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5586,
    [int]$AdbPort = 5051,
    [int]$VhalPort = 40024,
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
$run = Join-Path $base ('sc-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_sc_api30'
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
    $o = Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; speaker = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
# "... isn't responding", from the start on a busy computer, lies over the page: Wait closes it. Never for Carkit itself.
function Wait-Tapped([string]$X) {
    if ($X -notmatch "isn(&apos;|')t responding" -or $X -match "Carkit isn(&apos;|')t") { return $false }
    $m = [regex]::Match($X, 'text="Wait"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $false }
    $g = $m.Groups; Sh "input tap $([int](([int]$g[1].Value + [int]$g[3].Value) / 2)) $([int](([int]$g[2].Value + [int]$g[4].Value) / 2))" | Out-Null
    Start-Sleep 1
    return $true
}
function Screen-Text {
    foreach ($try in 1..4) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy' -and -not (Wait-Tapped $x)) { return $x }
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
function AcSets { return @(@((Car).sets) | Where-Object { $_.name -eq 'acSwitch' }) }
function Icon { Sh "am start -n $Pkg/.StopChargingActivity" | Out-Null }
function TileTap {
    # as DzB Patch's "Charging" tile starts it: explicit, action CHARGE_BUTTON, extra "who"
    Sh "am start -a dev.ex5.carkit.CHARGE_BUTTON -n $Pkg/.StopChargingActivity --es who 'the Charging tile on the DzB desktop'" | Out-Null
}
function Own { $q = Sh 'cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER --brief dev.ex5.carkit'; $m = [regex]::Match($q, 'ChargingButton(\w+)'); if ($m.Success) { $m.Groups[1].Value } else { '' } }
function Notice {
    # Carkit's one notification (the service's, id 1), as dumpsys shows it
    $d = Sh 'dumpsys notification --noredact'
    $m = [regex]::Match($d, 'NotificationRecord\([^\n]*pkg=dev\.ex5\.carkit[\s\S]*?(?=NotificationRecord\(|\z)')
    if ($m.Success) { $m.Value } else { '' }
}
$script:tick = 3000000
function Mcu-Press([int]$Sts = 1, [int]$Trig = 1) {
    # the two lines of an unlock press, as the car's MCU writes them, in two overlapping windows
    $t = Get-Date -Format 'MM-dd HH:mm:ss'
    $script:tick = [long]([DateTimeOffset]::Now.ToUnixTimeMilliseconds() % 1000000000)    # ms, as the car's MCU tick (0.8.0: the debounce and the window go by it)
    $a = "$t $($script:tick):PWR:DBG:[InputMsgChange_0]UM=2,CM=0,HvBatt=0,Disp=880,DrvrPf=0,Door=2,Chrg=0,ChgStsUB_Tri=0,LockSts=$Sts,LockTrig=$Trig,Vstd=0"
    $a1 = "$t $($script:tick):PWR:DBG:[InputMsgChange_1]Apupdate=No,Noti=0"
    $b = "$t $($script:tick + 31):GWAVM:DBG:PAS_Byte225=3"
    $p = "$t $($script:tick - 500):PWR:DBG:[Period]UM=2"
    Car-Set ("mcuLog=" + [uri]::EscapeDataString("`n$p`r`n$a`r`n$a1`r`n"))
    Start-Sleep -Milliseconds 400
    Car-Set ("mcuLog=" + [uri]::EscapeDataString("`n$a`r`n$a1`r`n$b`r`n"))
}

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Stop charging emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 15) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', '')"
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator (not Play services:
    # without them nine apps put a notification above Carkit's, whose button is tapped here)
    Sh 'for p in com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global hide_error_dialogs 1' | Out-Null
    Say "car     tests\fake_vhal.py through adb reverse (parked, not plugged in, doors closed and locked; door vector and tailgate as the EX5's)"
    Say ''
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null

    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section charge" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    Check 'the app runs and is connected to the pretend car' $ok ''

    Say ''
    Say '-- The charging button: Carkit''s entry in the Apps list (0.7.4: its icon and label show the state, a tap acts on it)'
    $q2 = Sh 'cmd package query-activities -a dev.ex5.carkit.CHARGE_BUTTON --brief dev.ex5.carkit'
    $q3 = Sh 'cmd package query-activities -a dev.ex5.carkit.STOP_CHARGING_ONLY --brief dev.ex5.carkit'
    $q4 = Sh 'cmd package query-activities -a dev.ex5.carkit.STOP_CHARGING --brief dev.ex5.carkit'
    Check 'StopChargingActivity answers CHARGE_BUTTON (DzB''s tile) and STOP_CHARGING_ONLY, not the old toggle action' ($q2 -match '\.StopChargingActivity' -and $q3 -match '\.StopChargingActivity' -and $q4 -notmatch '\.StopChargingActivity') "button: $($q2 -replace '\s+', ' ') / only: $($q3 -replace '\s+', ' ') / old: $($q4 -replace '\s+', ' ')"
    $ok = Wait-Until { (Own) -eq 'Unplugged' } 15
    $q = Sh 'cmd package query-activities -a android.intent.action.MAIN -c android.intent.category.LAUNCHER --brief dev.ex5.carkit'
    Check 'two launcher entries: Carkit and one charging button, "Not plugged in" (ChargingButtonUnplugged)' ($ok -and $q -match '\.MainActivity' -and @([regex]::Matches($q, 'ChargingButton\w+')).Count -eq 1) ($q -replace '\s+', ' ')
    $sc = Sh 'cmd shortcut get-shortcuts --user 0 --flags 255 dev.ex5.carkit 2>/dev/null; dumpsys shortcut dev.ex5.carkit'
    Check 'the app shortcut "Stop charging" is declared (a long press on Carkit''s icon, where the launcher supports it)' ($sc -match 'stop_charging') (($sc -split "`n" | Select-Object -First 5) -join ' / ')
    $a = App
    Check 'defaults: "Press unlock twice on the key" ON, "Stop charging when a door opens" OFF (driver and front passenger, 1 %), the charging notification ON; no "helper" block (0.7.5)' `
        ($a.unlock.on -eq $true -and $a.door.on -eq $false -and $a.door.doors -eq 3 -and $a.door.minGainPct -eq 1 -and $a.noticeOn -eq $true -and $null -eq $a.helper) "unlock $($a.unlock | ConvertTo-Json -Compress); door $($a.door | ConvertTo-Json -Compress); noticeOn $($a.noticeOn); helper $($a.helper | ConvertTo-Json -Compress)"
    Check 'not plugged in: the notification is the plain one' ((Notice) -match 'android.title=String \(Carkit\)') ((Notice) -replace '\s+', ' ')
    $nt = Notice
    Check 'not plugged in: Flyme''s top-bar icon is sent hidden (flag_status_icon_id 7406, hide true)' `
        ($nt -match 'flag_status_icon_notification=Boolean \(true\)' -and $nt -match 'flag_status_icon_id=Integer \(7406\)' -and $nt -match 'flag_status_icon_hide=Boolean \(true\)') (([regex]::Matches($nt, 'flag_status_icon_\w+=[^\n]{0,60}') | ForEach-Object Value) -join '; ')

    Icon
    $ok = Wait-Until { (App).lastManual -ne '' } 15
    $a = App
    $top = Sh 'dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity"'
    Check 'not plugged in: a tap sends nothing and answers "Not plugged in"; it leaves no screen behind' `
        ($ok -and $a.lastManual -eq 'not-plugged' -and @(AcSets).Count -eq 0 -and (AppLog) -match 'charging button \(Carkit''s charging shortcut\): nothing sent, the car is not plugged in' -and $top -notmatch 'StopChargingActivity') "lastManual $($a.lastManual), sets $(@(AcSets).Count); top $top"

    App-Set '--ez enabled true'      # the limit is off on a new install since 0.11.6
    Car-Set 'plug=18&chargeState=2&soc=70&powerKw=7.0&currentA=30.4&voltage=230'
    $ok = Wait-Until { (Own) -eq 'Charging' -and (Notice) -match 'android.title=String \(Charging .{1,3} 70 %' } 15
    $nt = Notice
    Check 'plugged in and charging: the entry reads "Stop charging"; the notification "Charging - 70 % -> 98 %", "7.0 kW", button "Stop charging"' `
        ($ok -and $nt -match 'android.title=String \(Charging .{1,3} 70 % .{1,3} 98 %\)' -and $nt -match 'android.text=String \(7.0 kW' -and $nt -match 'Stop charging') "own $(Own); $($nt -replace '\s+', ' ')"
    Check 'charging: Flyme''s top-bar icon is shown (hide false, a 64 px bitmap, its text says what a tap does)' `
        ($nt -match 'flag_status_icon_hide=Boolean \(false\)' -and $nt -match 'flag_status_icon_icon=Icon[^\n]*BITMAP' -and $nt -match 'flag_status_icon_describe=String \(Charging [^\n]*tap: Stop charging\)') (([regex]::Matches($nt, 'flag_status_icon_\w+=[^\n]{0,80}') | ForEach-Object Value) -join '; ')
    Icon
    $ok = Wait-Until { @(AcSets).Count -ge 1 } 15
    Start-Sleep 3
    $s = @(AcSets); $a = App
    Check 'charging: a tap sends the AC switch = 0 once, the plug-in is held as "manual-stop", and logged' `
        ($ok -and $s.Count -eq 1 -and $s[0].ints[0] -eq 0 -and $a.state -eq 'manual-stop' -and $a.lastManual -eq 'sent' -and $a.manualStopBy -match 'charging shortcut' -and $a.canResume -eq $true -and (AppLog) -match 'MANUAL STOP sent \(Carkit''s charging shortcut\)') `
        "sets $($s.Count), state $($a.state), lastManual $($a.lastManual), by $($a.manualStopBy)"
    Car-Set 'powerKw=7.0&currentA=30.4'     # 0.8.4: the car sends its old values again (at a shutdown)
    Start-Sleep 4
    $a = App
    Check '0.8.4: the old power and current sent again while the charge state is 25: still stopped by hand, not "charging"' `
        ($a.state -eq 'manual-stop' -and -not $a.charging -and $a.chargeState -eq 25 -and $a.chargingFrom -eq 'charge state' -and (AppLog) -notmatch 'charging started again after the manual stop') `
        "state $($a.state), charging $($a.charging), chargeState $($a.chargeState), from $($a.chargingFrom)"
    $ok = Wait-Until { (Own) -eq 'Stopped' -and (Notice) -match 'charging stopped at 70 %' } 15
    $nt = Notice
    Check 'stopped by hand below the limit: the entry reads "Start charging"; the notification "Plugged in - charging stopped at 70 %", button "Start charging"' `
        ($ok -and $nt -match 'android.title=String \(Plugged in .{1,3} charging stopped at 70 %\)' -and $nt -match 'Start charging') "own $(Own); $($nt -replace '\s+', ' ')"
    $shot = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-stopcharging.png")
    Sh "am start -n $Pkg/.MainActivity --es section charge" | Out-Null; Start-Sleep 3
    Sh 'input swipe 1500 1300 1500 300 800' | Out-Null; Start-Sleep 2
    $ui = Screen-Text
    Sh 'screencap -p /data/local/tmp/sc.png' | Out-Null; Adb pull /data/local/tmp/sc.png $shot | Out-Null; Sh 'rm -f /data/local/tmp/sc.png' | Out-Null
    Check 'the Charging page: "Stopped by you (...) at", Resume charging, the top-bar icon switch (and no small-app switch), the unlock and door switches' `
        ($ui -match 'Stopped by you \(Carkit(&apos;|'')s charging shortcut\) at' -and $ui -match 'text="Resume charging"' -and $ui -match 'text="Charging icon in the top bar"' -and $ui -notmatch 'Charging button on the home screen' -and $ui -notmatch 'small (&quot;|")Charging' -and $ui -match 'Also stop charging when' -and $ui -match 'Press unlock twice on the key' -and $ui -match 'text="A door opens"') `
        ((@([regex]::Matches($ui, 'text="[^"]+"') | ForEach-Object { $_.Value }) -join ' ') -replace '^(.{0,1500}).*$', '$1')
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    Start-Sleep 70
    Check 'the limit does nothing more on a stopped plug-in (no second write a minute later)' (@(AcSets).Count -eq 1 -and (App).state -eq 'manual-stop') "sets $(@(AcSets).Count)"

    $tapped = $false
    foreach ($try in 1..5) {
        Sh 'cmd statusbar expand-notifications' | Out-Null; Start-Sleep 3
        $tapped = Screen-Tap 'Start charging'
        if (-not $tapped) { $tapped = Screen-Tap 'START CHARGING' }
        if ($tapped) { break }
    }
    $ok = Wait-Until { @(AcSets).Count -ge 2 } 15
    $ok2 = Wait-Until { (AppLog) -match 'charging again after the resume' } 30
    Sh 'cmd statusbar collapse' | Out-Null
    $s = @(AcSets); $a = App
    Check 'the notification''s "Start charging": the AC switch = 1, the car charges again, the limit''s rules apply again' `
        ($tapped -and $ok -and $ok2 -and $s[1].ints[0] -eq 1 -and $a.lastManual -eq 'resumed' -and $a.manualStopAt -eq 0 -and $a.state -eq 'charging-to-limit' -and (AppLog) -match 'RESUME sent \(the charging notification''s "Start charging"\)') `
        "tapped $tapped, sets $($s.Count), state $($a.state), lastManual $($a.lastManual)"
    $ok = Wait-Until { (Own) -eq 'Charging' -and (Notice) -match 'Stop charging' } 15
    Check 'and the entry and the notification read "Stop charging" again' $ok "own $(Own)"
    Icon
    $ok = Wait-Until { @(AcSets).Count -ge 3 } 15
    Start-Sleep 2
    Check 'a tap on the entry: stopped again' ($ok -and @(AcSets)[2].ints[0] -eq 0 -and (App).state -eq 'manual-stop') "sets $(@(AcSets).Count)"
    App-Set '--ei limit 70'
    $ok = Wait-Until { (Own) -eq 'Charged' -and (Notice) -match 'Charged to 70 %' } 15
    $nt = Notice
    $n = @(AcSets).Count
    Icon
    [void](Wait-Until { (AppLog) -match 'charging button \(Carkit''s charging shortcut\): nothing sent, the battery is at 70' } 15)
    Start-Sleep 2
    Check 'limit 70 %, stopped at 70 %: "Charged", the notification "Charged to 70 %" without a button; a tap starts nothing ("Already at the 70 % limit")' `
        ($ok -and $nt -match 'android.title=String \(Charged to 70 %\)' -and $nt -notmatch 'Start charging' -and @(AcSets).Count -eq $n -and (App).lastManual -eq 'at-limit') "own $(Own), sets $(@(AcSets).Count) (was $n), lastManual $((App).lastManual); $($nt -replace '\s+', ' ')"
    App-Set '--ei limit 98'
    App-Set '--ez chargeResume true'
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 20)
    Start-Sleep 7

    Say ''
    Say '-- DzB''s "Charging" tile''s tap (DzB Patch: CHARGE_BUTTON, extra "who"; no DzB on this emulator)'
    $n = @(AcSets).Count
    TileTap
    $ok = Wait-Until { @(AcSets).Count -gt $n } 15
    Start-Sleep 2
    $s = @(AcSets); $a = App
    $top = Sh 'dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity"'
    Check 'charging: the tile''s tap sends the AC switch = 0 once, held as "manual-stop" by the tile (its "who"); no screen left behind' `
        ($ok -and $s.Count -eq $n + 1 -and $s[-1].ints[0] -eq 0 -and $a.state -eq 'manual-stop' -and $a.manualStopBy -match 'Charging tile on the DzB desktop' -and $top -notmatch 'StopChargingActivity') `
        "sets $($s.Count) (was $n), state $($a.state), by $($a.manualStopBy); top $top"
    $ok = Wait-Until { (Own) -eq 'Stopped' } 20
    Check 'and Carkit''s entry now reads "Start charging" (ChargingButtonStopped)' $ok "own $(Own)"
    TileTap
    $ok = Wait-Until { @(AcSets).Count -gt $n + 1 } 15
    Start-Sleep 2
    Check 'tapped again: started (the AC switch = 1)' ($ok -and @(AcSets)[-1].ints[0] -eq 1 -and (App).lastManual -eq 'resumed') "sets $(@(AcSets).Count)"
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 30)

    Say ''
    Say '-- STOP_CHARGING_ONLY (the pinned shortcut''s request; up to 0.7.4 also the 1.0 small app''s): a stop only'
    $n = @(AcSets).Count
    Sh 'am start -a dev.ex5.carkit.STOP_CHARGING_ONLY -p dev.ex5.carkit' | Out-Null
    $ok = Wait-Until { @(AcSets).Count -gt $n } 15
    Start-Sleep 3
    Sh 'am start -a dev.ex5.carkit.STOP_CHARGING_ONLY -p dev.ex5.carkit' | Out-Null
    $ok2 = Wait-Until { (AppLog) -match 'manual stop \(the "Stop charging" icon on the DzB desktop\): not sent' } 15
    Start-Sleep 2
    Check 'charging: stopped; tapped again: nothing sent ("already stopped"), never a start' ($ok -and $ok2 -and @(AcSets).Count -eq $n + 1 -and (App).lastManual -eq 'already') "sets $(@(AcSets).Count) (was $n), lastManual $((App).lastManual)"

    Say ''
    Say '-- What is shown, forced by the debug extra (display only: nothing is sent)'
    $n = @(AcSets).Count
    $seen = @()
    foreach ($st in 'charging', 'stopped', 'charged', 'idle', 'unplugged', 'unknown') {
        App-Set "--es buttonShow $st"
        $want = $st.Substring(0, 1).ToUpper() + $st.Substring(1)
        $ok = Wait-Until { (Own) -eq $want } 20
        $seen += "$st=$(Own)$(if ($ok) { '' } else { ' (NOT)' })"
    }
    Check 'each state swaps Carkit''s entry to its own icon and label' (($seen -join ' ') -notmatch 'NOT') ($seen -join ', ')
    App-Set '--es buttonShow nopower'
    $ok = Wait-Until { (Notice) -match 'android.title=String \(Plugged in .{1,3} no power from the socket\)' } 15
    Check 'the socket without power: the notification "Plugged in - no power from the socket", no button' ($ok -and (Notice) -notmatch 'Start charging|Stop charging') ((Notice) -replace '\s+', ' ')
    App-Set '--ez noticeOn false'
    $ok = Wait-Until { (Notice) -match 'android.title=String \(Carkit\)' } 15
    Check '"Charging icon in the top bar" off: the plain notification while plugged in' $ok ((Notice) -replace '\s+', ' ')
    App-Set '--ez noticeOn true'
    App-Set '--es buttonShow car'
    $ok = Wait-Until { (Own) -eq 'Stopped' -and (Notice) -match 'charging stopped at' } 20
    Check 'back to the car''s own state ("Start charging"), and nothing was sent meanwhile' ($ok -and @(AcSets).Count -eq $n) "own $(Own), sets $(@(AcSets).Count) (was $n)"

    App-Set '--ez chargeResume true'
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 20)
    Start-Sleep 7

    Say ''
    Say '-- "Press unlock twice on the key" (0.8.7: each press by its own line, only LockTrig 1 is the key; DOOR_LOCK as the car sends it: 1, no time stamp)'
    Car-Set 'lockFL=1&lockFR=1&lockRL=1&lockRR=1'      # the EX5's never-sent default (the fake sends no time stamp)
    Start-Sleep 5
    $n = @(AcSets).Count
    # the lock was looked at 2 s later, when the car was unlocked again
    Mcu-Press -Sts 3 -Trig 1
    Start-Sleep -Milliseconds 1300                    # (1.5 s is also Carkit's shortest time between two presses)
    Mcu-Press -Sts 1 -Trig 1                          # unlocks it: the first press
    Start-Sleep 6
    Check 'a lock and 1.5 s later one unlock do not stop charging: one press counted' (@(AcSets).Count -eq $n -and (AppLog) -match 'not a press of unlock: the car locked \(its own LockSts 3' -and (AppLog) -match 'first press counted \(unlocked by its own LockSts 1') "sets $(@(AcSets).Count) (was $n); $((AppLog) -split "`n" | Where-Object { $_ -match ' unlock: ' } | Select-Object -Last 6)"
    Start-Sleep 12
    Mcu-Press -Sts 1 -Trig 9                          # the car unlocks because somebody comes near: twice, no key
    Start-Sleep 3
    Mcu-Press -Sts 1 -Trig 9
    Start-Sleep 4
    Check 'unlocked twice without the key (LockTrig 9): not counted' (@(AcSets).Count -eq $n -and (AppLog) -match 'the car unlocked without the key.s button') "sets $(@(AcSets).Count) (was $n)"
    Start-Sleep 12                                    # more than 10 s: the next is a first press again
    Mcu-Press -Sts 1 -Trig 1
    Start-Sleep 4
    Check 'a press 22 s later is a first press again: nothing sent' (@(AcSets).Count -eq $n) "sets $(@(AcSets).Count) (was $n)"
    Mcu-Press -Sts 1 -Trig 1                          # the second, 4 s after
    $ok = Wait-Until { @(AcSets).Count -gt $n } 15
    $a = App
    Check 'unlocked, charging: the second press within 10 s stops charging (DOOR_LOCK''s stamp-0 "locked" ignored)' `
        ($ok -and @(AcSets)[-1].ints[0] -eq 0 -and $a.state -eq 'manual-stop' -and (AppLog) -match 'PRESS found' -and (AppLog) -match 'second press' -and (AppLog) -match 'no time stamp') "presses $($a.unlock.presses), sets $(@(AcSets).Count), $($a.unlock | ConvertTo-Json -Compress)"
    App-Set '--ez chargeResume true'
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 20)
    Start-Sleep 7
    $n = @(AcSets).Count
    Mcu-Press -Sts 1 -Trig 1
    Start-Sleep 3
    Mcu-Press -Sts 3 -Trig 1                          # unlock, then a lock press, then unlock: the count began again
    Start-Sleep 2
    Mcu-Press -Sts 1 -Trig 1
    Start-Sleep 5
    Check 'unlock, lock, unlock do not stop charging: the lock clears the count' (@(AcSets).Count -eq $n -and (AppLog) -match 'the count starts again') "sets $(@(AcSets).Count) (was $n)"
    App-Set '--ez unlockOn false'
    Start-Sleep 6
    Mcu-Press
    Start-Sleep 3
    Mcu-Press
    Start-Sleep 6
    Check 'switched off: the MCU log is not looked at, nothing is sent' (@(AcSets).Count -eq $n) "sets $(@(AcSets).Count)"
    App-Set '--ez unlockOn true'

    Say ''
    Say '-- "Stop charging when a door opens" (0.6.2: the door vector 0x214174A3, the tailgate 0x214073BC)'
    $lg = AppLog
    Check 'the doors'' state was read at the start (the answer to "send all values"): carState and trunkStatus logged as first values' `
        ($lg -match 'car: 0x214174a3 \(carState\) = \[2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0\] \(first value\)' -and $lg -match 'car: 0x214073bc \(trunkStatus\) = \[1\] \(first value\)') ''
    App-Set '--ez doorOn true --ei doorMask 1 --ef doorGainPct 1.0'
    Start-Sleep 2
    $base = (App).door.base
    Car-Set "soc=$([double]$base + 0.5)"
    Start-Sleep 2
    Car-Set 'carDoor0=1'
    Start-Sleep 4
    Check "the driver's door (index 0 = 1) opens after 0.5 % gained (from $base %): not stopped" (@(AcSets).Count -eq $n -and (AppLog) -match 'driver''s door opened: only 0\.5 % gained') "sets $(@(AcSets).Count)"
    Car-Set 'carDoor0=2&carDoor1=1'
    Start-Sleep 2
    Car-Set "soc=$([double]$base + 1.5)&carDoor1=2"
    Start-Sleep 2
    Car-Set 'carDoor1=1'
    Start-Sleep 3
    Check 'the front passenger''s door (index 1, not chosen) does not stop it' (@(AcSets).Count -eq $n -and (AppLog) -match 'front passenger''s door opened: not one of the chosen doors') "sets $(@(AcSets).Count)"
    Car-Set 'carDoor4=1'
    Start-Sleep 3
    Check 'the bonnet (index 4) is not a door: nothing logged as opened, nothing sent' (@(AcSets).Count -eq $n -and (AppLog) -notmatch 'bonnet') "sets $(@(AcSets).Count)"
    Car-Set 'carDoor4=2&carDoor0=0'
    Start-Sleep 2
    Car-Set 'carDoor0=1'
    Start-Sleep 3
    Check 'the driver''s door from unknown (0) to open does not count' (@(AcSets).Count -eq $n -and (AppLog) -match 'driver''s door unknown -> open') "sets $(@(AcSets).Count)"
    Car-Set 'carDoor0=2'
    Start-Sleep 2
    Car-Set 'doorFL=1'
    Start-Sleep 3
    $lg = AppLog
    Check 'DOOR_POS does count once it reads above 0 (fallback): its first value above 0 turns it on' (@(AcSets).Count -gt $n -and $lg -match 'DOOR_POS \(0x16400B00\) reads above 0 for the first time') "sets $(@(AcSets).Count)"
    Check 'every door property change is logged raw: the vector, and DOOR_POS with its area as in 0.6.1' `
        ($lg -match 'car: 0x214174a3 \(carState\) = \[1, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0\] \(was \[2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0\]\)' -and $lg -match 'car: 0x16400b00 \(doorPos\) area 0x1 = \[1\] \(was \[0\]\)') ''
    # (the DOOR_POS fallback has stopped charging: resume, then the vector alone again)
    Car-Set 'doorFL=0'
    App-Set '--ez chargeResume true'
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 20)
    Start-Sleep 7
    $n = @(AcSets).Count
    Car-Set "soc=$([double]$base + 3.0)"
    Start-Sleep 2
    Car-Set 'carDoor0=2'
    Start-Sleep 2
    Car-Set 'carDoor0=1'
    $ok = Wait-Until { @(AcSets).Count -gt $n } 10
    $a = App
    Check "the driver's door (index 0, closed -> open) after 1 % gained since the resume: stopped, and the card says by what" ($ok -and @(AcSets)[-1].ints[0] -eq 0 -and $a.state -eq 'manual-stop' -and $a.manualStopBy -eq "the driver's door opening") "by $($a.manualStopBy), state $($a.state)"
    Car-Set 'carDoor0=2&carDoor1=2'
    App-Set '--ez chargeResume true'
    [void](Wait-Until { (App).state -eq 'charging-to-limit' } 20)
    Start-Sleep 7

    App-Set '--ez doorOn true --ei doorMask 16 --ef doorGainPct 0'
    Start-Sleep 2
    $n = @(AcSets).Count
    Car-Set 'trunk=2'
    $ok = Wait-Until { @(AcSets).Count -gt $n } 10
    Start-Sleep 1
    Car-Set 'trunk=5&carDoor5=1'
    Start-Sleep 3
    $a = App
    Check 'the boot: the tailgate status 1 -> 2 (moving up) stops it once; the vector following (index 5 = 1) is the same opening' `
        ($ok -and @(AcSets).Count -eq $n + 1 -and @(AcSets)[-1].ints[0] -eq 0 -and $a.manualStopBy -eq 'the boot opening' -and (AppLog) -match 'car: 0x214073bc \(trunkStatus\) = \[2\] \(was \[1\]\)') "sets $(@(AcSets).Count) (was $n), by $($a.manualStopBy)"
    Car-Set 'trunk=6'
    Start-Sleep 1
    Car-Set 'trunk=1&carDoor5=2'
    Start-Sleep 2
    Check 'the boot closing (6, then 1 and index 5 = 2) is logged and sends nothing' (@(AcSets).Count -eq $n + 1 -and (AppLog) -match 'boot open -> closed') "sets $(@(AcSets).Count)"
    App-Set '--ez doorOn true --ei doorMask 1 --ef doorGainPct 1.0'

    Say ''
    Say '-- The unplug'
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'
    $ok = Wait-Until { (AppLog) -match 'plug-in over \(unplugged\), it had been stopped by hand' } 30
    $a = App
    Check 'unplugged: the stop by hand is over, nothing left to resume' ($ok -and $a.manualStopAt -eq 0 -and $a.canResume -eq $false -and $a.state -eq 'unplugged') "state $($a.state)"
    Icon
    [void](Wait-Until { (App).lastManualAt -gt $a.lastManualAt } 10)
    Check 'a tap now says "Not plugged in" again' ((App).lastManual -eq 'not-plugged') (App).lastManual
    $ok = Wait-Until { (Own) -eq 'Unplugged' -and (Notice) -match 'android.title=String \(Carkit\)' } 15
    Check 'unplugged: the entry reads "Not plugged in", the notification is the plain one again' $ok "own $(Own); $((Notice) -replace '\s+', ' ')"

    Say ''
    Say '-- A car that sends the door vector only on a change (left out of "send all values")'
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/quiet?names=carState,trunk" -TimeoutSec 5 | Out-Null
    $sa = (Car).sendAllCalls
    Sh "am force-stop $Pkg" | Out-Null
    Start-Sleep 1
    Sh "am start -W -n $Pkg/.MainActivity --es section charge" | Out-Null
    $ok = Wait-Until { (AppLog) -match 'still no value of 0x214174a3 \(carState\) 30 s after the connection' } 60
    $lg = AppLog
    Check 'no door vector 8 s after the connection: "send all values" asked once more and logged; after 30 s "still no value" logged' `
        ($ok -and $lg -match 'no value of 0x214174a3 \(carState\) since the connection 8 s ago: asking the car for all current values once more' -and (Car).sendAllCalls -ge $sa + 2) "sendAll $((Car).sendAllCalls) (was $sa)"
    App-Set '--ez doorOn true --ei doorMask 1 --ef doorGainPct 0'
    Car-Set 'plug=18&chargeState=2&powerKw=7.0&currentA=30.4'
    Start-Sleep 8
    $n = @(AcSets).Count
    Car-Set 'carDoor0=1'
    Start-Sleep 4
    Check 'the first door change after such a start is the doors'' state, not an opening' (@(AcSets).Count -eq $n -and (App).door.seen -match "driver's door open") "sets $(@(AcSets).Count) (was $n), seen $((App).door.seen)"
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/quiet?names=" -TimeoutSec 5 | Out-Null

    Sh 'cmd uimode night yes' | Out-Null; Start-Sleep 3; Sh 'cmd uimode night no' | Out-Null; Start-Sleep 2
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-stopcharging.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-stopcharging.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
