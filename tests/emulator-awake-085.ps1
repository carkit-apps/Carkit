#requires -Version 5.1
<#
.SYNOPSIS
  0.8.5: "Keep the car awake at home" by the usage-mode request (TRANSMIT_USAGE_MODE 0x2140764e = 2), on a throwaway
  Android 11 emulator (2560 x 1600, 160 dpi, as the car) against a pretend car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-awake-085.ps1        (after .\build.ps1; about 12 minutes)

  The pretend car answers a set of TRANSMIT_USAGE_MODE = 2 the way the EX5 did: its usage mode (in the
  MCU log) moves from 1 to 2. What it checks: off by default; while charging no request; when charging stops the
  headlamp switch 0, then the request; the status line "Holding: car awake since HH:MM - next request HH:MM"; the log
  has the usage mode before and after; repeats (every 60 s here, set over ADB for the test; 20 min on the car); the
  car's "leaving convenience" warning (NOTIFY_INFO 1394) asks at once; usage mode 13 (ready): no request, the headlamp
  switch back; under the battery floor: let go, nothing written, "Letting the car switch off (up to about 40 min)"; the
  car leaves mode 2: the headlamp switch back; unplugged: let go; a Parking Comfort hold left by 0.8.0-0.8.4 (pretended
  over ADB): 0 once; in all of it nothing written but the request (= 2), the headlamp switch and that one Parking
  Comfort 0. Screenshots of the card holding, by day and by night, and the "Always at home" note.

  Writes dist\carkit-<version>.awake-<name>.png and dist\carkit-<version>.emulator-awake.txt (with .log). Its own
  emulator (console port 5706), adb server (5171) and pretend car (40110/40111); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5706,
    [int]$AdbPort = 5171,
    [int]$VhalPort = 40110,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1
if ($EmuPort -in 5566, 5046, 5041 -or $AdbPort -in 5566, 5046, 5041) { throw 'Ports 5566, 5046 and 5041 are not for this test.' }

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
$run = Join-Path $base ('aw-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_aw_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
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
function Sh([string]$Command) { return (Adb shell $Command) }
function Wait-Until([scriptblock]$Condition, [int]$Seconds) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) { if (& $Condition) { return $true }; Start-Sleep -Milliseconds 700 }
    return [bool](& $Condition)
}
function App {
    $o = Sh "am broadcast -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; awake = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Awake { return (App).awake }
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return (Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5) }
function Sets-Since([int]$From) { $s = @((Car).sets); if ($s.Count -le $From) { return @() }; return @($s[$From..($s.Count - 1)]) }
function Set-Text($Sets) { return (@($Sets | Where-Object { $_ } | ForEach-Object { "$($_.name)=$($_.ints -join ',')" }) -join ' ') }
function Requests-Since([int]$From) { return @(Sets-Since $From | Where-Object { $_.name -eq 'transmitUsageMode' }) }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function OnHome { return ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') }
function Screen-Text {
    foreach ($try in 1..10) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy') { return $x }
        Start-Sleep 2
    }
    return $x
}
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text="([^"]+)"') | ForEach-Object { $_.Groups[1].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&' -replace '&#183;', [string][char]0xB7) }
function Page([string]$Section) { Sh "am start -W -n $Pkg/.MainActivity --es section $Section" | Out-Null; Start-Sleep 3 }
function Night([bool]$On) { Sh "cmd uimode night $(if ($On) { 'yes' } else { 'no' })" | Out-Null; Start-Sleep 4 }
function Scroll-To([string]$Like) {
    foreach ($try in 1..8) {
        $x = Screen-Text
        if ((Texts $x) -like "*$Like*") { return $x }
        Sh 'input swipe 1500 1300 1500 700 600' | Out-Null
        Start-Sleep 1
    }
    return (Screen-Text)
}
$shots = @()
function Shot([string]$Name) {
    $file = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.awake-$Name.png")
    Sh 'screencap -p /data/local/tmp/sc.png' | Out-Null
    Adb pull /data/local/tmp/sc.png $file | Out-Null
    Sh 'rm -f /data/local/tmp/sc.png' | Out-Null
    $script:shots += $file
    Say "        shot $file"
}

$fakes = @()
$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit keep the car awake (0.8.5, usage-mode request) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    $fakes += Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\vhal.txt" -RedirectStandardError "$run\vhal-err.txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort")
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend car did not start' }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') {
        if ($sw.Elapsed.TotalMinutes -gt 8 -or $emu.HasExited) { throw 'the emulator did not come up' }
        Start-Sleep 3
    }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', ''), density $((Sh 'wm density').Trim() -replace 'Physical density: ', '')"
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    $g = (Sh "pm grant $Pkg android.permission.DUMP") + (Sh "pm grant $Pkg android.permission.PACKAGE_USAGE_STATS")
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    # the woken-up-to-charge car: usage mode 1, charging, headlamp switch on Auto
    Car-Set 'um=1&plug=18&chargeState=2&soc=70&powerKw=7.0&currentA=30.4&voltage=230'
    Page 'wifi'
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check 'the app runs and is connected to the pretend car' $ok ''
    App-Set '--ez wifiOn true --es wifiHome AndroidWifi --ez homeAllowOpenForTest true'
    # At home is Wi-Fi at home's check, tested by its own tests; here the tests-only stand-in, so that a fresh emulator
    # that joins (or does not join) its open "AndroidWifi" in time does not decide the result (it joined,
    # and the check still said "not at home" right after the settings were written).
    App-Set '--es awakeTestHome yes'
    Say 'home    NOT the real home check: awakeTestHome=yes (tests only) stands in'

    Say ''
    Say '-- Off by default; switched on while charging'
    $a = Awake
    Check 'off by default ("Off"), "While plugged in", at most 2 h' ($a.on -eq $false -and $a.line -eq 'Off' -and $a.mode -eq 'plugged' -and $a.capHours -eq 2) "$($a | ConvertTo-Json -Compress)"
    App-Set '--ei awakeTestRepeatSec 60'
    $from = @((Car).sets).Count
    App-Set '--ez awakeOn true'
    $ok = Wait-Until { (Awake).state -eq 'charging' } 30
    Start-Sleep 10
    $a = Awake
    Check 'charging (charge state 2): no request, "Not holding yet: the car stays awake while it charges; ..."' `
        ($ok -and @(Sets-Since $from).Count -eq 0 -and $a.line -eq 'Not holding yet: the car stays awake while it charges; the hold starts when charging stops') "sets: $(Set-Text (Sets-Since $from)); $($a | ConvertTo-Json -Compress)"

    Say ''
    Say '-- Charging stops (charge state 0): the hold starts'
    Car-Set 'chargeState=0&powerKw=0&currentA=0'
    $ok = Wait-Until { @(Requests-Since $from).Count -ge 1 } 30
    $t0 = Get-Date
    $new = Sets-Since $from
    Check 'the headlamp switch 0 first, then TRANSMIT_USAGE_MODE = 2; nothing else' ($ok -and (Set-Text $new) -eq 'headlamp=0 transmitUsageMode=2') "sets: $(Set-Text $new)"
    $ok = Wait-Until { (Car).um -eq 2 -and (AppLog) -match 'after the request: usage mode 2' } 60
    $a = Awake
    Check 'the pretend car moved to usage mode 2; Carkit read it from the MCU log and logged before and after' `
        ($ok -and (AppLog) -match 'request: usage mode 2 asked \(TRANSMIT_USAGE_MODE 0x2140764e = 2\), the hold starts; usage mode before: 1 \(inactive') "$($a | ConvertTo-Json -Compress)"
    Check 'the status line: "Holding: car awake since HH:MM - next request HH:MM"; holding (the Home Assistant sensor)' `
        ($a.holding -eq $true -and $a.line -match '^Holding: car awake since \d\d:\d\d .{1,3} next request \d\d:\d\d$' -and $a.usageMode -eq 2) "$($a | ConvertTo-Json -Compress)"

    Say ''
    Say '-- Repeats (every 60 s for this test; 20 min on the car)'
    $ok = Wait-Until { @(Requests-Since $from).Count -ge 3 } 150
    $span = ((Get-Date) - $t0).TotalSeconds
    Check ('two more requests, about a minute apart (the third {0:N0} s after the first)' -f $span) ($ok -and $span -ge 110 -and $span -le 150 -and (AppLog) -match 'every 1 min while the hold is wanted') "requests $(@(Requests-Since $from).Count)"
    Check 'the headlamp switch was set to 0 only once (it reads 0 since)' (@(Sets-Since $from | Where-Object { $_.name -eq 'headlamp' }).Count -eq 1) "sets: $(Set-Text (Sets-Since $from))"

    Say ''
    Say '-- The car''s "leaving convenience" warning (NOTIFY_INFO popup 1394)'
    App-Set '--ei awakeTestRepeatSec 600'
    $n = @(Requests-Since $from).Count
    [void](Wait-Until { @(Requests-Since $from).Count -gt $n } 70)       # the one already planned
    Start-Sleep 62
    $n = @(Requests-Since $from).Count
    Car-Set 'notifyInfo=1394,1,0,0'
    $ok = Wait-Until { @(Requests-Since $from).Count -gt $n } 20
    Car-Set 'notifyInfo=1394,0,0,0'
    Check 'a request at once, "the car''s "leaving convenience" warning"' ($ok -and (AppLog) -match 'warning \(NOTIFY_INFO popup 1394\): asking again at once' -and (AppLog) -match 'request: usage mode 2 asked .*the car''s "leaving convenience" warning') "requests $(@(Requests-Since $from).Count)"

    Say ''
    Say '-- Ready to drive (usage mode 13): never a request; the headlamp switch back'
    App-Set '--ei awakeTestRepeatSec 30'
    $n = @((Car).sets).Count
    Car-Set 'um=13'
    $ok = Wait-Until { (Awake).state -eq 'hold-waiting' } 60
    Start-Sleep 70
    $a = Awake; $new = Sets-Since $n
    Check 'usage mode 13 for 70 s with a request due every 30 s: none; the headlamp switch back to 3; "no request now: the car is ready to drive"' `
        ($ok -and (Set-Text $new) -match '^(headlamp=3 ?)+$' -and $a.line -match 'no request now: the car is ready to drive \(usage mode 13\)$' -and (Car).values.headlamp -eq 3) "sets: $(Set-Text $new); $($a | ConvertTo-Json -Compress)"
    $n = @((Car).sets).Count
    Car-Set 'um=2'
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 } 25
    Check 'back to usage mode 2 (switched off again in P): at once the headlamp switch 0 and a request ("the car was switched off again")' ($ok -and (Set-Text (Sets-Since $n)) -match '^headlamp=0 transmitUsageMode=2' -and (AppLog) -match 'the car was switched off again \(usage mode 2\)') "sets: $(Set-Text (Sets-Since $n))"
    App-Set '--ei awakeTestRepeatSec 600'

    Say ''
    Say '-- Under the battery floor: let go; the car leaves mode 2; held again only from floor + 2'
    Start-Sleep 3
    $n = @((Car).sets).Count
    Car-Set 'soc=45'
    $ok = Wait-Until { (Awake).holding -eq $false } 30
    $a = Awake
    Check 'battery 45 % under 50 %: released, nothing written, "Letting the car switch off (up to about 40 min): battery below 50 %"' `
        ($ok -and @(Sets-Since $n).Count -eq 0 -and $a.line -match '^Letting the car switch off \(up to about 40 min\): battery below 50' -and (AppLog) -match 'OFF: released \(battery below 50') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Car-Set 'um=1'
    $ok = Wait-Until { (Car).values.headlamp -eq 3 } 60
    $a = Awake
    Check 'the car leaves mode 2 (usage mode 1): the headlamp switch back to 3, "Released at HH:MM: battery below 50 %"' ($ok -and $a.line -match '^Released at \d\d:\d\d: battery below 50' -and (Set-Text (Sets-Since $n)) -eq 'headlamp=3') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Car-Set 'soc=51'
    Start-Sleep 15
    Check 'at 51 % (under floor + 2): not held again' (@(Requests-Since $n).Count -eq 0 -and (Awake).holding -eq $false) "$((Awake) | ConvertTo-Json -Compress)"
    Car-Set 'soc=70'
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 } 30
    Check 'at 70 %: held again (headlamp switch 0, request)' ($ok -and (Awake).holding -eq $true) "sets: $(Set-Text (Sets-Since $n))"

    Say ''
    Say '-- The card, holding (2560 x 1600 at 160 dpi), by day and by night'
    Page 'wifi'
    $x = Scroll-To 'Holding: car awake since'
    $t = Texts $x
    Check 'the card shows the holding line, the cost (about 250 W, about 6 kWh a day, the wall about 1 W) and "Not tested yet"' `
        ($t -match 'Holding: car awake since \d\d:\d\d .{1,3} next request \d\d:\d\d' -and $t -match 'about 250 W from the car.s battery while held, about 6 kWh a day if held all day; the wall charger then draws about 1 W' -and $t -match 'Not tested yet') $t
    Check 'no Parking Comfort wording on the card' ($t -notmatch 'Parking Comfort' -and $t -notmatch '0\.3 %') $t
    Shot 'holding-day'
    $x = Scroll-To 'Counted from when the hold began'
    $t = Texts $x
    Check 'the limit row: "Hold for at most", 2 h, counted in both modes' ($t -match 'Hold for at most' -and $t -match 'Counted from when the hold began, or from when charging last stopped' -and $t -match '\b2.{1,3}h\b') $t
    Shot 'holding-lower-day'
    Night $true; Page 'wifi'
    [void](Scroll-To 'Holding: car awake since')
    Shot 'holding-night'
    [void](Scroll-To 'Counted from when the hold began')
    Shot 'holding-lower-night'
    Night $false
    App-Set '--es awakeMode always'
    Page 'wifi'
    $x = Scroll-To 'about 10 % of the battery'
    $t = Texts $x
    Check '"Always at home": the note gives the cost (about 6 kWh, about 10 % of the battery, a day)' ($t -match 'about 6 kWh \(about 10 % of the battery\) a day') $t
    Shot 'always-day'
    App-Set '--es awakeMode plugged'

    Say ''
    Say '-- Unplugged: let go'
    $n = @((Car).sets).Count
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'
    $ok = Wait-Until { (Awake).holding -eq $false } 40
    $a = Awake
    Check 'unplugged: released, nothing written, "Letting the car switch off (up to about 40 min): unplugged"' ($ok -and @(Sets-Since $n).Count -eq 0 -and $a.line -eq 'Letting the car switch off (up to about 40 min): unplugged') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Page 'wifi'
    [void](Scroll-To 'Letting the car switch off')
    Shot 'letting-go-day'
    App-Set '--ez awakeOn false --ei awakeTestRepeatSec 0 --es awakeTestHome '''''
    Car-Set 'um=1'
    [void](Wait-Until { (Car).values.headlamp -eq 3 } 40)

    Say ''
    Say '-- A Parking Comfort hold left by 0.8.0-0.8.4 (pretended over ADB)'
    Car-Set 'parkingComfort=1&headlamp=0'
    App-Set '--ei awakeTestLegacy 3'
    $n = @((Car).sets).Count
    Sh "am force-stop $Pkg" | Out-Null
    Page 'wifi'
    $ok = Wait-Until { (Car).values.parkingComfort -eq 0 } 60
    Start-Sleep 20
    $pcSets = @(Sets-Since $n | Where-Object { $_.name -eq 'parkingComfort' })
    Check 'Parking Comfort 1 left from the older Carkit: 0 written once (the Camping check said not on), and the owed headlamp value 3 put back' `
        ($ok -and $pcSets.Count -eq 1 -and $pcSets[0].ints[0] -eq 0 -and (Car).values.headlamp -eq 3 -and (AppLog) -match 'left from the older Carkit.s hold: set to 0 once') "sets: $(Set-Text (Sets-Since $n))"
    Car-Set 'parkingComfort=1'
    Start-Sleep 15
    Check 'Parking Comfort 1 again (someone else): not written again' (@(Sets-Since $n | Where-Object { $_.name -eq 'parkingComfort' }).Count -eq 1) "sets: $(Set-Text (Sets-Since $n))"

    $all = Sets-Since $from
    $other = @($all | Where-Object { -not (($_.name -eq 'transmitUsageMode' -and $_.ints[0] -eq 2) -or $_.name -eq 'headlamp' -or ($_.name -eq 'parkingComfort' -and $_.ints[0] -eq 0)) })
    $pcAll = @($all | Where-Object { $_.name -eq 'parkingComfort' })
    Check 'in all of it: nothing written but TRANSMIT_USAGE_MODE = 2, the headlamp switch and the one Parking Comfort 0 of the clean-up' ($other.Count -eq 0 -and $pcAll.Count -eq 1) "other sets: $(Set-Text $other); Parking Comfort sets $($pcAll.Count)"
    Check 'the status JSON says off at the end' ((Awake).line -eq 'Off') "$((Awake) | ConvertTo-Json -Compress)"
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-awake.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
}
finally {
    foreach ($p in $fakes) { if ($p -and -not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-awake.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
