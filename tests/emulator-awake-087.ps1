#requires -Version 5.1
<#
.SYNOPSIS
  0.8.7: "Keep the car awake at home" on a throwaway Android 11 emulator (2560 x 1600, 160 dpi, as the car) against a
  pretend car (tests\fake_vhal.py). Grown from emulator-awake-086.ps1 (kept for 0.8.6).

.DESCRIPTION
    .\tests\emulator-awake-087.ps1        (after .\build.ps1; about 20 minutes)

  New here: no request while the car is in usage mode 2 (one there changes nothing), also not at its "leaving convenience"
  warning; a request at once when it has left mode 2, by itself or because it was locked (an arrival); three requests in vain, then a pause of 5 minutes; the climate the car brings back in mode 2: switched off once
  in the locked, empty car, not with somebody in the seat, put back once when somebody comes or right before the car's
  power-off; a door opened since the start of the hold means no power-off. As before: the headlamp switch, the battery
  floor, the limit, the power-off with its conditions, the laptop's ADB window, an older Parking Comfort hold.
  Home Assistant and its encrypted connection: emulator-ha-087.ps1.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5744,
    [int]$AdbPort = 5197,
    [int]$VhalPort = 40170,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1
if ($EmuPort -in 5566, 5037, 5046, 5041 -or $AdbPort -in 5566, 5037, 5046, 5041) { throw 'Ports 5566, 5046 and 5041 are not for this test.' }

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
foreach ($p in $VhalPort, $ControlPort, ($VhalPort + 7), $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('aw-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_aw_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=2560', 'disk.dataPartition.size=3G',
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
    $o = Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; awake = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Awake { return (App).awake }
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return (Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5) }
function Sets-Since([int]$From) { $s = @((Car).sets); if ($s.Count -le $From) { return @() }; return @($s[$From..($s.Count - 1)]) }
function Set-Text($Sets) { return (@($Sets | Where-Object { $_ } | ForEach-Object { "$($_.name)=$($_.ints -join ',')" }) -join ' ') }
function Climate-Since([int]$From) { return @(Sets-Since $From | Where-Object { $_.name -eq 'climatePower' }) }
# from usage mode 1: how many seconds until the pretend car was back in 2 (the last time it was)
function Gap { $l = @((Car).umLog); if ($l.Count -lt 2 -or $l[-1][1] -ne 2) { return 999 }; return [math]::Round($l[-1][0] - $l[-2][0], 1) }
function Hold-Again { Car-Set 'um=1'; [void](Wait-Until { (Awake).usageMode -eq 1 } 15); App-Set '--ez awakeOn true' }
function Requests-Since([int]$From) { return @(Sets-Since $From | Where-Object { $_.name -eq 'transmitUsageMode' }) }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function OnHome { return ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') }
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
    foreach ($try in 1..10) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy' -and -not (Wait-Tapped $x)) { return $x }
        Start-Sleep 2
    }
    return $x
}
# uiautomator puts a text with quotes in it between apostrophes
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text=(?:"([^"]+)"|''([^'']+)'')') | ForEach-Object { $_.Groups[1].Value + $_.Groups[2].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&' -replace '&#183;', [string][char]0xB7) }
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
    [void](Screen-Text)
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
Say "Carkit keep the car awake (0.8.7) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

# Its own Wi-Fi. By default the Wi-Fi of ALL emulators on a computer comes from one helper (netsimd.exe) that belongs to the
# first one started and is found through %LOCALAPPDATA%\Temp\netsim.ini; with others starting and stopping, the head unit was
# left associated without an address (the Home Assistant part of the 0.8.6 run failed on it). With a folder of its own there,
# this emulator starts a helper of its own.
New-Item -ItemType Directory -Force "$run\Temp" | Out-Null
$keepEnv = $env:TEMP, $env:TMP, $env:TMPDIR, $env:LOCALAPPDATA
$env:TEMP = $env:TMP = $env:TMPDIR = "$run\Temp"; $env:LOCALAPPDATA = $run
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP, $env:TMPDIR, $env:LOCALAPPDATA = $keepEnv
$name = ''
try {
    $fakes += Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\vhal.txt" -RedirectStandardError "$run\vhal-err.txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort")
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend car did not start' }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') {
        if ($sw.Elapsed.TotalMinutes -gt 15 -or $emu.HasExited) { throw 'the emulator did not come up' }
        Start-Sleep 3
    }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', ''), density $((Sh 'wm density').Trim() -replace 'Physical density: ', '')"
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    $g = (Sh "pm grant $Pkg android.permission.DUMP") + (Sh "pm grant $Pkg android.permission.PACKAGE_USAGE_STATS")
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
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
    Check 'the status line: "Holding: car awake since HH:MM - until HH:MM at the latest"; holding (the Home Assistant sensor)' `
        ($a.holding -eq $true -and $a.line -match '^Holding: car awake since \d\d:\d\d .{1,3} until \d\d:\d\d at the latest$' -and $a.usageMode -eq 2) "$($a | ConvertTo-Json -Compress)"

    Say ''
    Say '-- The car leaves usage mode 2 by itself (29 min after entering it on the car, 50 s here): asked again at once'
    $n = @(Requests-Since $from).Count
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/mode2?sec=50&warn=15" -TimeoutSec 5 | Out-Null
    $ok = Wait-Until { (AppLog) -match 'warning \(NOTIFY_INFO popup 1394\)' } 90
    $during = @(Requests-Since $from).Count
    Check 'in mode 2 no request, also not at the car''s "leaving convenience" warning' ($ok -and $during -eq $n -and (AppLog) -match 'warning \(NOTIFY_INFO popup 1394\): it leaves usage mode 2 within about a minute; asking again as soon as it has') "requests $n -> $during"
    $ok = Wait-Until { @(Requests-Since $from).Count -gt $n -and (Car).um -eq 2 } 60
    $gap = Gap
    Check ("back in mode 2 $gap s after the car left it (under 6 s; up to 60 s in 0.8.6)") ($ok -and $gap -lt 6 -and (AppLog) -match 'request: usage mode 2 asked .*, the car left usage mode 2;') "requests $(@(Requests-Since $from).Count)"
    $ok = Wait-Until { @(Requests-Since $from).Count -ge $n + 2 -and (Car).um -eq 2 } 90
    $gap = Gap
    Check ("and the next time as well ($gap s)") ($ok -and $gap -lt 6 -and @(Requests-Since $from).Count -eq $n + 2) "requests $(@(Requests-Since $from).Count)"
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/mode2?sec=0" -TimeoutSec 5 | Out-Null
    Check 'the headlamp switch was set to 0 only once (it reads 0 since)' (@(Sets-Since $from | Where-Object { $_.name -eq 'headlamp' }).Count -eq 1) "sets: $(Set-Text (Sets-Since $from))"

    Say ''
    Say '-- An arrival: plugged in while the car is still in mode 2, then locked'
    App-Set '--ez awakeOn false'
    [void](Wait-Until { (Awake).holding -eq $false } 20)
    Car-Set 'plug=10&um=2&lock=1&carDoor0=1'
    App-Set '--ez awakeOn true'
    Start-Sleep 12
    $n = @((Car).sets).Count
    Car-Set 'plug=18'
    $ok = Wait-Until { (Awake).holding -eq $true } 30
    Start-Sleep 5
    $a = Awake
    Check 'plugged in with a door open, the car in mode 2 by itself: the hold begins, nothing asked and nothing counted as asked' `
        ($ok -and @(Requests-Since $n).Count -eq 0 -and $a.holding -eq $true -and (AppLog) -match 'the car is in usage mode 2 by itself: nothing to ask until it leaves it') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Car-Set 'carDoor0=2'
    Car-Set 'lock=3&um=1'
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 -and (Car).um -eq 2 } 20
    $gap = Gap
    Check ("locked: the car goes to mode 1, and is asked back at once ($gap s)") ($ok -and $gap -lt 6 -and @(Requests-Since $n).Count -eq 1 -and (AppLog) -match 'the car left usage mode 2 \(locked\)') "sets: $(Set-Text (Sets-Since $n))"

    Say ''
    Say '-- The car does not follow: three requests, then a pause of 5 minutes'
    Start-Sleep 32
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/obey?on=0" -TimeoutSec 5 | Out-Null
    $n = @((Car).sets).Count
    Car-Set 'um=1'
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 3 } 40
    Start-Sleep 25
    $a = Awake; $rq = @(Requests-Since $n)
    $span = if ($rq.Count -ge 3) { [math]::Round($rq[2].at - $rq[0].at, 1) } else { 0 }
    Check ("three requests in $span s, then none; `"Not holding just now: the car did not stay awake after 3 requests, asking again at HH:MM`"") `
        ($ok -and $rq.Count -eq 3 -and $span -ge 9 -and $span -le 16 -and $a.line -match '^Not holding just now: the car did not stay awake after 3 requests, asking again at \d\d:\d\d$' -and (AppLog) -match 'after 3 requests in a row: asking again in 5 min') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/obey?on=1" -TimeoutSec 5 | Out-Null
    $n = @((Car).sets).Count
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 -and (Car).um -eq 2 } 330
    Check 'after the pause: asked again, and the car follows' ($ok -and (AppLog) -match 'after a pause of 5 min') "sets: $(Set-Text (Sets-Since $n))"

    Say ''
    Say '-- Ready to drive (usage mode 13): never a request; the headlamp switch back'
    $n = @((Car).sets).Count
    Car-Set 'lock=1'
    Car-Set 'um=13'
    $ok = Wait-Until { (Awake).state -eq 'hold-waiting' } 60
    Start-Sleep 20
    $a = Awake; $new = Sets-Since $n
    Check 'usage mode 13: no request; the headlamp switch back to 3; "no request now: the car is ready to drive"' `
        ($ok -and (Set-Text $new) -match '^(headlamp=3 ?)+$' -and $a.line -match 'no request now: the car is ready to drive \(usage mode 13\)$' -and (Car).values.headlamp -eq 3) "sets: $(Set-Text $new); $($a | ConvertTo-Json -Compress)"
    $n = @((Car).sets).Count
    Car-Set 'um=2'
    $ok = Wait-Until { (Car).values.headlamp -eq 0 } 25
    Start-Sleep 4
    Check 'back to usage mode 2 (switched off again in P): the headlamp switch 0 at once, no request' ($ok -and (Set-Text (Sets-Since $n)) -eq 'headlamp=0') "sets: $(Set-Text (Sets-Since $n))"
    Car-Set 'um=1'
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 -and (Car).um -eq 2 } 25
    Check 'and when it leaves mode 2: asked at once' $ok "sets: $(Set-Text (Sets-Since $n))"

    Say ''
    Say '-- Under the battery floor: let go; the car leaves mode 2; held again only from floor + 2'
    Start-Sleep 3
    $n = @((Car).sets).Count
    Car-Set 'soc=45'
    $ok = Wait-Until { (Awake).holding -eq $false } 30
    $a = Awake
    Check 'battery 45 % under 50 %, the car not locked: released, nothing written, "Letting the car switch off (up to about 35 min): battery below 50 %; not switched off: the car isn''t locked"' `
        ($ok -and @(Sets-Since $n).Count -eq 0 -and $a.line -match '^Letting the car switch off \(up to about 35 min\): battery below 50.{1,2}%; not switched off: the car isn.t locked$' -and (AppLog) -match 'OFF: released \(battery below 50' -and (AppLog) -match 'not switched off: the car isn.t locked; seen: gear P, speed 0\.0 m/s, usage mode 2 \(convenience: awake, not ready\), LockSts 1 \(unlocked\), doors closed') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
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
    Check 'the card shows the holding line, the cost (about 150 W, about 3.6 kWh a day, the headlamp switch off, nothing extra while charging, the wall about 1 W); no "Not tested yet"' `
        ($t -match 'Holding: car awake since \d\d:\d\d .{1,3} until \d\d:\d\d at the latest' -and $t -match 'Costs about 150 W from the car.s battery while held, about 3\.6 kWh a day if held all day; Carkit keeps the headlamp switch off during the hold \(the lamps would add about 90 W at night\)\. Nothing extra while charging; the wall charger draws about 1 W while not charging\.' -and $t -notmatch 'Not tested yet') $t
    Check 'no Parking Comfort wording and none of the old figures (250 W, 6 kWh, 10 %) on the card' ($t -notmatch 'Parking Comfort' -and $t -notmatch '0\.3 %' -and $t -notmatch '250 W' -and $t -notmatch '(?<![\d.])6 kWh' -and $t -notmatch '10 % of the battery') $t
    Shot 'holding-day'
    $x = Scroll-To 'Counts only the time the car is held'
    $t = Texts $x
    Check 'the limit row: "Hold for at most", 2 h, "Counts only the time the car is held with charging stopped"' ($t -match 'Hold for at most' -and $t -match 'Counts only the time the car is held with charging stopped; while it charges nothing extra is used' -and $t -match '\b2.{1,3}h\b') $t
    Shot 'holding-lower-day'
    Night $true; Page 'wifi'
    [void](Scroll-To 'Holding: car awake since')
    Shot 'holding-night'
    [void](Scroll-To 'Counts only the time the car is held')
    Shot 'holding-lower-night'
    Night $false
    App-Set '--es awakeMode always'
    Page 'wifi'
    $x = Scroll-To 'of the battery) a day'
    $t = Texts $x
    Check '"Always at home": the note gives the cost (about 3.6 kWh, about 5-6 % of the battery, a day)' ($t -match 'about 150 W from the car.s battery while held, about 3\.6 kWh \(about 5.6 % of the battery\) a day if held all day' -and $t -notmatch '10 % of the battery') $t
    Shot 'always-day'
    App-Set '--es awakeMode plugged'

    Say ''
    Say '-- The release with the car''s own power-off (BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1)'
    Start-Sleep 3
    $a = Awake
    Check 'the status has the speed (0), the doors (closed) and the lock (1, unlocked) from the car' ($a.speed -eq 0 -and $a.doors -eq 'closed' -and $a.lockSts -eq 1 -and $a.holding -eq $true) "$($a | ConvertTo-Json -Compress)"
    Car-Set 'lock=3'
    $ok = Wait-Until { (Awake).lockSts -eq 3 } 20
    Check 'locked (LockSts 3 in the MCU log): read and logged' ($ok -and (AppLog) -match 'car: LockSts 3 \(locked\) \(MCU log: ') "$((Awake) | ConvertTo-Json -Compress)"
    # a door opened and closed since the hold began: switched off -> no power-off
    Car-Set 'carDoor0=1'
    [void](Wait-Until { (Awake).doors -eq 'open' } 15)
    Car-Set 'carDoor0=2'
    [void](Wait-Until { (Awake).doors -eq 'closed' } 15)
    $n = @((Car).sets).Count
    App-Set '--ez awakeOn false'
    $ok = Wait-Until { (Awake).holding -eq $false } 20
    $a = Awake
    Check 'locked, but a door was opened since the hold began; switched off: no power-off, "...: the switch was turned off; not switched off: a door was opened since the hold began"' `
        ($ok -and @(Sets-Since $n).Count -eq 0 -and $a.line -eq 'Letting the car switch off (up to about 35 min): the switch was turned off; not switched off: a door was opened since the hold began' -and (AppLog) -match 'car: doors open \(driver.s door\)') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    # charging: never
    $n = @((Car).sets).Count
    Hold-Again
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 } 30
    Car-Set 'chargeState=2&powerKw=7.0&currentA=30.4&voltage=230'
    $ok = $ok -and (Wait-Until { (Awake).charging -eq 1 } 20)
    App-Set '--ez awakeOn false'
    $ok = $ok -and (Wait-Until { (Awake).holding -eq $false } 20)
    $a = Awake
    Check 'held again (a new request), then charging; switched off: no power-off, "not switched off: the car is charging"' `
        ($ok -and @(Sets-Since $n | Where-Object { $_.name -eq 'powerOff' }).Count -eq 0 -and $a.powerOffWhyNot -eq 'the car is charging' -and (AppLog) -match 'not switched off: the car is charging; seen: ') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Car-Set 'chargeState=0&powerKw=0&currentA=0'
    # every condition: under the floor -> the power-off once, mode 1, the headlamp switch back right after
    $n = @((Car).sets).Count
    Hold-Again
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 } 30
    Start-Sleep 3
    Check 'held again: a new hold, begun after the door was closed' $ok "sets: $(Set-Text (Sets-Since $n))"
    $n = @((Car).sets).Count
    Car-Set 'soc=45'
    $ok = Wait-Until { @(Sets-Since $n | Where-Object { $_.name -eq 'powerOff' }).Count -ge 1 } 30
    $po = @(Sets-Since $n | Where-Object { $_.name -eq 'powerOff' })
    $a = Awake
    Check 'locked, doors shut and not opened since the hold began, P, speed 0, mode 2, not charging, under the floor: BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1 written once (area 0)' `
        ($ok -and $po.Count -eq 1 -and $po[0].prop -eq 0x21207170 -and $po[0].ints[0] -eq 1 -and $po[0].areaId -eq 0 -and $a.powerOffs -eq 1) "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    $log = AppLog
    Check 'the log: "POWER-OFF: ..." with the conditions it saw' ($log -match 'POWER-OFF: the car.s own power-off written \(BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1\) to end Carkit.s hold \(battery below 50.{1,2}%\); seen: gear P, speed 0\.0 m/s, usage mode 2 \(convenience: awake, not ready\), LockSts 3 \(locked\), doors closed, a door last seen open \d+ min ago, doors read since \d+ (min|h \d+ min) ago, hold began \d+ min ago, last request \d+ min ago, charging no, cable in \(in during the hold\), hold active') (($log -split "`n" | Where-Object { $_ -match 'POWER-OFF|not switched off' } | Select-Object -Last 3) -join ' / ')
    Check 'the status line right away: "Released at HH:MM: switched the car off (battery below 50 %)"' ($a.line -match '^Released at \d\d:\d\d: switched the car off \(battery below 50.{1,2}%\)$' -and $a.holding -eq $false) "$($a | ConvertTo-Json -Compress)"
    $ok = Wait-Until { (Car).um -eq 1 -and (Car).values.headlamp -eq 3 } 40
    $hl = @(Sets-Since $n | Where-Object { $_.name -eq 'headlamp' })
    Check 'the pretend car went to usage mode 1; the headlamp switch back to 3 right after ("after Carkit''s power-off")' ($ok -and $hl.Count -ge 1 -and $hl[-1].ints[0] -eq 3 -and (AppLog) -match 'putting the headlamp switch back to 3 \(the car left usage mode 2 after Carkit.s power-off\)') "sets: $(Set-Text (Sets-Since $n))"
    Start-Sleep 15
    $a = Awake
    Check 'nothing more written (no second power-off, no request); still "Released at HH:MM: switched the car off (battery below 50 %)"' `
        (@(Sets-Since $n | Where-Object { $_.name -eq 'powerOff' }).Count -eq 1 -and @(Requests-Since $n).Count -eq 0 -and $a.line -match '^Released at \d\d:\d\d: switched the car off \(battery below 50') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Page 'wifi'
    $x = Scroll-To 'switched the car off'
    $t = Texts $x
    Check 'the card shows "Released at HH:MM: switched the car off (battery below 50 %)"' ($t -match 'Released at \d\d:\d\d: switched the car off \(battery below 50') $t
    Shot 'released-day'
    Night $true; Page 'wifi'
    [void](Scroll-To 'switched the car off')
    Shot 'released-night'
    Night $false

    Say ''
    Say '-- The climate the car brings back in usage mode 2'
    Car-Set 'climatePower=1'
    $n = @((Car).sets).Count
    Car-Set 'soc=70'
    $ok = Wait-Until { @(Climate-Since $n).Count -ge 1 } 40
    Start-Sleep 4
    $c = @(Climate-Since $n); $a = Awake
    Check 'locked, empty, held by Carkit''s request, the climate on: 0x15200510 = 0 once, area 5; noted' `
        ($ok -and $c.Count -eq 1 -and $c[0].prop -eq 0x15200510 -and $c[0].ints[0] -eq 0 -and $c[0].areaId -eq 5 -and $a.climateOwed -eq $true -and $a.climatePower -eq 0 -and $a.climateLast -match 'is off: the car took it') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Car-Set 'um=1'
    $ok = Wait-Until { (Car).um -eq 2 } 20
    Start-Sleep 12
    Check 'out of mode 2 and back: the car kept the 0, nothing written' ($ok -and @(Climate-Since $n).Count -eq 1 -and (Awake).climateOwed -eq $true) "sets: $(Set-Text (Sets-Since $n))"
    Sh "am force-stop $Pkg" | Out-Null
    Page 'wifi'
    $ok = Wait-Until { $x = App; $x.connected -eq $true -and $x.awake.holding -eq $true } 60
    Check 'Carkit restarted: the note is still there' ($ok -and (Awake).climateOwed -eq $true -and (AppLog) -match 'climate: Carkit switched it off during a hold; it is switched on again once') "$((Awake) | ConvertTo-Json -Compress)"
    [void](Wait-Until { (Awake).usageMode -eq 2 } 90)
    Car-Set 'lock=1'
    Start-Sleep 4
    $before = @(Climate-Since $n).Count
    Car-Set 'carDoor0=1'
    $ok = Wait-Until { @(Climate-Since $n).Count -gt $before } 20
    Start-Sleep 4
    $c = @(Climate-Since $n); $a = Awake
    Check 'unlocked: nothing yet; the driver''s door opens: the climate on again, once (area 5)' `
        ($before -eq 1 -and $ok -and $c.Count -eq 2 -and $c[1].ints[0] -eq 1 -and $c[1].areaId -eq 5 -and $a.climateOwed -eq $false -and $a.climatePower -eq 1) "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    # somebody in the driver's seat of the locked car
    Car-Set 'carDoor0=2&seatDriver=2'
    Car-Set 'lock=3'
    $n = @((Car).sets).Count
    Car-Set 'um=1'
    [void](Wait-Until { (Car).um -eq 2 } 20)
    Start-Sleep 14
    Check 'somebody in the driver''s seat: the climate is left on' (@(Climate-Since $n).Count -eq 0 -and (Awake).climateLast -match 'not switched off: somebody is in the driver.s seat') "$((Awake) | ConvertTo-Json -Compress)"
    # they leave; the hold ends with the power-off: 1 just before it
    $n = @((Car).sets).Count
    Car-Set 'seatDriver=1'
    $ok = Wait-Until { @(Climate-Since $n).Count -ge 1 } 40      # within a minute of the entry: off, noted
    App-Set '--ez awakeOn false'
    [void](Wait-Until { (Awake).holding -eq $false } 20)
    Hold-Again                                                   # the pretend car keeps the 0; the note stays
    Start-Sleep 8
    $ok = $ok -and (Awake).climateOwed -eq $true
    $m = @((Car).sets).Count
    Car-Set 'soc=45'
    $ok = $ok -and (Wait-Until { @(Sets-Since $m | Where-Object { $_.name -eq 'powerOff' }).Count -ge 1 } 30)
    Start-Sleep 2
    Check 'the end of the hold: the climate 1, right after it the power-off; nothing owed any more' ($ok -and (Set-Text (Sets-Since $m)) -match '^climatePower=1 powerOff=1' -and (Awake).climateOwed -eq $false) "sets: $(Set-Text (Sets-Since $m)); $((Awake) | ConvertTo-Json -Compress)"
    [void](Wait-Until { (Car).um -eq 1 } 20)
    Car-Set 'climatePower=0'
    Start-Sleep 3

    Say ''
    Say '-- Unplugged while locked: let go, never the power-off'
    Car-Set 'soc=70'
    $n = @((Car).sets).Count
    $ok = Wait-Until { @(Requests-Since $n).Count -ge 1 -and (Car).um -eq 2 } 40
    Start-Sleep 3
    Check 'at 70 %: held again (from usage mode 1: request, the pretend car back in mode 2)' ($ok -and (Awake).holding -eq $true) "sets: $(Set-Text (Sets-Since $n))"
    $n = @((Car).sets).Count
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'
    $ok = Wait-Until { (Awake).holding -eq $false } 40
    $a = Awake
    Check 'unplugged (locked, doors shut): released, nothing written, "Letting the car switch off (up to about 35 min): unplugged; not switched off: unplugging means someone is at the car"' `
        ($ok -and @(Sets-Since $n).Count -eq 0 -and $a.line -eq 'Letting the car switch off (up to about 35 min): unplugged; not switched off: unplugging means someone is at the car') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Page 'wifi'
    [void](Scroll-To 'Letting the car switch off')
    Shot 'letting-go-day'
    App-Set '--ez awakeOn false --es awakeTestHome '''''
    Car-Set 'um=1'
    [void](Wait-Until { (Car).values.headlamp -eq 3 } 40)

    Say ''
    Say '-- An ADB window opened from this computer holds the car with the switch off; its end releases it with the power-off'
    Car-Set 'plug=18&chargeState=0&powerKw=0&currentA=0&soc=70&lock=3&um=1'
    App-Set '--es awakeTestHome yes'
    Start-Sleep 8
    Check 'plugged in, charging stopped, the switch off and no window: "Off", nothing written' ((Awake).line -eq 'Off' -and (Awake).holding -eq $false) "$((Awake) | ConvertTo-Json -Compress)"
    # A window opened on the home Wi-Fi is closed 60 s after the head unit leaves it (and with it ADB, and this link):
    # the emulator's own Wi-Fi (AndroidWifi, set as the home network above) must be up.
    function Ensure-Wifi {
        if ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') { return }
        Say '      (the emulator''s Wi-Fi was not connected: switched off and on again)'
        Sh 'svc wifi disable' | Out-Null; Start-Sleep 3; Sh 'svc wifi enable' | Out-Null
        [void](Wait-Until { (Sh 'cmd wifi status') -match 'connected to "?AndroidWifi' } 60)
        Start-Sleep 3
    }
    Ensure-Wifi
    Check 'the emulator is on its Wi-Fi (AndroidWifi, the home network here), so the window counts as opened at home' ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') ''
    App-Set '--ez adbTestFresh true'          # "ADB on request" with a first window of 30 min, opened by Carkit itself (not from a laptop)
    Start-Sleep 3
    $r = Sh "content read --uri content://$Pkg.secrets/adb"
    $secret = if ($r -match 'ADB_SECRET=([0-9a-f]{64})') { $Matches[1] } else { '' }
    $ok = Wait-Until { $x = App; $x.adbRequest.mode -eq 'request' -and $x.adbRequest.windowOpen } 20
    Start-Sleep 5
    $a = Awake
    Check 'on request with a window Carkit opened itself (not from a laptop): not held' ($ok -and $secret -and $a.holding -eq $false -and $a.adbWindowUntil -eq 0) "$($a | ConvertTo-Json -Compress)"
    App-Set '--ez adbTestLoopback true'
    $ok = Wait-Until { (App).adbRequest.listening } 20
    $fwdPort = $VhalPort + 7
    Adb forward "tcp:$fwdPort" 'tcp:29090' | Out-Null
    $secretsFile = Join-Path $run 'SECRETS'
    [IO.File]::WriteAllText($secretsFile, "ADB_SECRET=$secret`n", (New-Object Text.UTF8Encoding $false))
    $tool = Join-Path $Root 'tools\adb-open.ps1'
    $n = @((Car).sets).Count
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $o = (& powershell -NoProfile -ExecutionPolicy Bypass -File $tool open -Car 127.0.0.1 -Port $fwdPort -Minutes 45 -Secrets $secretsFile 2>&1 | ForEach-Object { "$_" }) -join ' ' }
    finally { $ErrorActionPreference = $old }
    $ok = Wait-Until { (Awake).holding -eq $true -and @(Requests-Since $n).Count -ge 1 -and (Car).um -eq 2 } 40
    Start-Sleep 3
    $a = Awake
    Check 'opened from this computer (tools\adb-open.ps1 open 45): held with the switch off, the headlamp switch 0 and a request' `
        ($o -match 'open until' -and $ok -and $a.on -eq $false -and (Set-Text (Sets-Since $n)) -match '^headlamp=0 transmitUsageMode=2') "tool: $o; sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    Check 'the status line: "Holding for the laptop''s ADB window until HH:MM"; logged' `
        ($a.line -match '^Holding for the laptop.s ADB window until \d\d:\d\d$' -and $a.adbWindowUntil -gt 0 -and (AppLog) -match 'ON: holding the car awake \(.*for the laptop.s ADB window until \d\d:\d\d') "$($a | ConvertTo-Json -Compress)"
    Page 'wifi'
    [void](Scroll-To 'Holding for the laptop')
    $t = Texts (Screen-Text)
    Check 'the card shows "Holding for the laptop''s ADB window until HH:MM"' ($t -match 'Holding for the laptop.s ADB window until \d\d:\d\d') $t
    Shot 'adb-window-day'
    # The laptop's window ends. Closing it from this computer (or letting it run out) closes ADB, and with it this
    # emulator's link to the pretend car (adb reverse): instead the window is replaced by one opened on the car's
    # screen, which keeps ADB open but is not the laptop's: for keep-awake the laptop's window has ended.
    $n = @((Car).sets).Count
    Sh "am broadcast -n $Receiver -a $Pkg.debug.SET --ei adbWindow 30" | Out-Null
    $ok = Wait-Until { (Awake).holding -eq $false } 40
    Start-Sleep 2
    $a = Awake
    $po = @(Sets-Since $n | Where-Object { $_.name -eq 'powerOff' })
    Check 'the laptop''s window ended: released with the power-off (0x21207170 = 1 once), "Released at HH:MM: switched the car off (the laptop''s ADB window ended)"' `
        ($ok -and $po.Count -eq 1 -and $po[0].ints[0] -eq 1 -and $a.line -match '^Released at \d\d:\d\d: switched the car off \(the laptop.s ADB window ended\)$' -and (AppLog) -match 'OFF: released \(the laptop.s ADB window ended\)') "sets: $(Set-Text (Sets-Since $n)); $($a | ConvertTo-Json -Compress)"
    $ok = Wait-Until { (Car).values.headlamp -eq 3 } 40
    Check 'the pretend car went to usage mode 1 and the headlamp switch back to 3' ($ok -and (Car).um -eq 1) "sets: $(Set-Text (Sets-Since $n))"
    Adb forward --remove "tcp:$fwdPort" | Out-Null
    App-Set '--ez adbTestLoopback false --es adbMode always --es awakeTestHome '''''
    Start-Sleep 3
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
    $other = @($all | Where-Object { -not (($_.name -eq 'transmitUsageMode' -and $_.ints[0] -eq 2) -or $_.name -eq 'headlamp' -or ($_.name -eq 'parkingComfort' -and $_.ints[0] -eq 0) -or ($_.name -eq 'powerOff' -and $_.ints[0] -eq 1) -or ($_.name -eq 'climatePower' -and $_.areaId -eq 5 -and $_.ints[0] -in 0, 1)) })
    $clAll = @($all | Where-Object { $_.name -eq 'climatePower' })
    $pcAll = @($all | Where-Object { $_.name -eq 'parkingComfort' })
    $poAll = @($all | Where-Object { $_.name -eq 'powerOff' })
    Check 'in all of it: nothing written but TRANSMIT_USAGE_MODE = 2, the headlamp switch, the one Parking Comfort 0 of the clean-up the climate (0 and 1, twice each) and the three power-offs 1 (the floor twice, the laptop''s window)' ($other.Count -eq 0 -and $pcAll.Count -eq 1 -and $poAll.Count -eq 3 -and $clAll.Count -eq 4) "other sets: $(Set-Text $other); Parking Comfort sets $($pcAll.Count); power-off sets $($poAll.Count)"
    Check 'the status JSON says off at the end' ((Awake).line -eq 'Off') "$((Awake) | ConvertTo-Json -Compress)"

    $crashes =@((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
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
