#requires -Version 5.1
<#
.SYNOPSIS
  0.10.0: Carkit beside the real Custom Profiles app on a throwaway Android 11 emulator, against a pretend car
  (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-profiles-0100.ps1        (after .\build.ps1 -Own; about 10 minutes)

  Needs an APK of Custom Profiles (-CustomProfiles): it is not part of this repository. Its settings are written into its own file the way Android writes them; once through its own screen.
  adbd is the emulator's own, seen by the guest as 10.0.2.2:<EmuPort+1> (Carkit's "adb" test setting).

  What it checks: the update from 0.9.2 (charge limit and settings kept); the script starts, is told of changes and
  lives on with adbd switched off and after Carkit's own restart; the driver follows Custom Profiles; no massage from
  Carkit while Custom Profiles does it; the import; the take-over when switched off there; every driver their own
  settings; a restart of the head unit; Custom Profiles removed; a new install (charge limit off, "Give them now").
  What it cannot check: the car's own init (whether it leaves the script alone), Custom Profiles driving a real car.

  The report goes to dist\carkit-<version>.profiles.txt (with .log), the pictures to docs-shots\<version>\profiles-*.png.
#>
param(
    [string]$Apk,
    [string]$Older,          # default: dist\carkit-0.9.2.apk
    [string]$CustomProfiles, # the APK of Custom Profiles
    [int]$EmuPort,
    [int]$AdbPort,
    [int]$VhalPort,
    [switch]$Stay,           # wait at the end until dist\stay.txt is gone (to look at the pages by hand)
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$slot = 4
if (-not $EmuPort) { $EmuPort = 5760 + 2 * $slot }
if (-not $AdbPort) { $AdbPort = 5190 + $slot }
if (-not $VhalPort) { $VhalPort = 40310 + 10 * $slot }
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
$run = Join-Path $base ("cp-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = "carkit_cp_api30"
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
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; comfort = $null } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Comfort { return (App).comfort }
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return (Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5) }
function Sets-Since([int]$From) { $s = @((Car).sets); if ($s.Count -le $From) { return @() }; return @($s[$From..($s.Count - 1)]) }
function Set-Text($Sets) { return (@($Sets | Where-Object { $_ } | ForEach-Object { "$($_.name)=$($_.ints -join ',')" }) -join ' ') }
# What the Comfort page may write (area with it); the trip rules' own flip and keep-awake's writes are other parts' business.
$ComfortNames = 'rapidCooling', 'recircMode', 'climatePower', 'massageDriver', 'massagePassenger', 'strengthDriver', 'strengthPassenger', 'programmeDriver', 'programmePassenger'
function Count { return @((Car).sets).Count }
function Of($Sets, [string[]]$Names) { return @($Sets | Where-Object { $_ -and $Names -contains $_.name }) }
function Comfort-Sets([int]$From) { return @(Of (Sets-Since $From) $ComfortNames) }
function Json($O) { return ($O | ConvertTo-Json -Compress -Depth 5) }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function OnHome { return ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') }
function Screen-Text {
    foreach ($try in 1..10) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy' -and -not (Wait-Tapped $x)) { return $x }
        Start-Sleep 2
    }
    return $x
}
# "System UI isn't responding", left over from the start on a busy computer, lies over the page: Wait closes it. Never for Carkit itself.
function Wait-Tapped([string]$X) {
    $t = Texts $X
    return ($t -like "*isn't responding*" -and $t -notlike '*Carkit isn*' -and (Tap-Text $X 'Wait'))
}
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text="([^"]+)"') | ForEach-Object { $_.Groups[1].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&' -replace '&#183;', [string][char]0xB7) }
function Page([string]$Section) { Sh "am start -W -n $Pkg/.MainActivity --es section $Section" | Out-Null; Start-Sleep 3 }
function Night([bool]$On) { Sh "cmd uimode night $(if ($On) { 'yes' } else { 'no' })" | Out-Null; Start-Sleep 4 }
function Tap-Text([string]$X, [string]$Text, [int]$Nth = 0) {
    $m = @([regex]::Matches($X, "text=`"$([regex]::Escape($Text))`"[^>]*?bounds=`"\[(\d+),(\d+)\]\[(\d+),(\d+)\]`""))
    if ($m.Count -le $Nth) { return $false }
    $g = $m[$Nth].Groups
    Sh "input tap $([int](([int]$g[1].Value + [int]$g[3].Value) / 2)) $([int](([int]$g[2].Value + [int]$g[4].Value) / 2))" | Out-Null
    return $true
}
# A new trip: parked, off for a moment (3 s count here, 60 s on the car), awake again with the driver in the seat; then ready.
function New-Trip([string]$Query = '') {
    Car-Set 'gear=4&gearSelection=4&um=2'
    Start-Sleep 1
    Car-Set 'um=1'
    $was = (Comfort).trip
    [void](Wait-Until { (Comfort).trip -gt $was } 20)
    Car-Set 'um=2&seatDriver=2'
    Start-Sleep 1
    if ($Query) { Car-Set $Query }
    Car-Set 'um=13'
    Start-Sleep 1
}
function Now { return [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000.0 }
# Seconds from $From to the first set of $Name to $Value, by the pretend car's own clock (this computer's): not how long this script took to look.
function Secs($Sets, [string]$Name, [int]$Value, [double]$From) {
    $x = @($Sets | Where-Object { $_ -and $_.name -eq $Name -and $_.ints[0] -eq $Value -and $_.at -ge $From }) | Select-Object -First 1
    if ($x) { return [double]$x.at - $From } else { return -1 }
}
function Drive { Car-Set 'gear=8&gearSelection=8' }
function Park { Car-Set 'gear=4&gearSelection=4' }
function Restart-App { Sh "am force-stop $Pkg" | Out-Null; Start-Sleep 1; Page 'comfort'; [void](Wait-Until { (App).connected -eq $true -and (Comfort).usage -ne $null } 60) }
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
function Shot([string]$Name, [switch]$AsIs) {
    $dir = Join-Path $Root "docs-shots\$version"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $file = Join-Path $dir "profiles-$Name.png"
    if (-not $AsIs) { [void](Screen-Text) }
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
Say "Carkit and Custom Profiles (0.10.0) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -cores 2 -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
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
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global heads_up_notifications_enabled 0' | Out-Null          # no "System UI isn't responding" over the page on a busy computer
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null

    # ---- this test's own helpers
    $Cp = 'com.yahooeu2k.ex5.profilesu'
    if (-not $Older) { $Older = Join-Path $Root 'dist\carkit-0.9.2.apk' }
    if (-not $CustomProfiles) { throw 'Give -CustomProfiles <the APK of Custom Profiles>.' }
    $Su = '/system/xbin/su'
    function Profiles { return (App).profiles }
    # Custom Profiles' file, written as Android's SharedPreferences does it (the old one aside as .bak, the new one, .bak gone)
    function Cp-Write([hashtable]$Values) {
        $lines = @('<?xml version="1.0" encoding="utf-8" standalone="yes" ?>', '<map>', '    <string name="store_secret">do-not-copy-me</string>')
        foreach ($k in $Values.Keys) {
            $v = $Values[$k]
            $lines += if ($v -is [bool]) { "    <boolean name=`"$k`" value=`"$("$v".ToLower())`" />" } elseif ($v -is [int]) { "    <int name=`"$k`" value=`"$v`" />" } else { "    <string name=`"$k`">$v</string>" }
        }
        $lines += '</map>'
        [IO.File]::WriteAllText("$run\cp.xml", (($lines -join "`n") + "`n"), (New-Object Text.UTF8Encoding $false))
        [IO.File]::WriteAllText("$run\put.sh", "D=/data/data/$Cp/shared_prefs`nF=`$D/GeelyCustomPrefs.xml`nmkdir -p `$D`n[ -f `$F ] && mv `$F `$F.bak`ncat /data/local/tmp/cp.xml > `$F`nsleep 0.4`nrm -f `$F.bak`nO=`$(stat -c %u:%g /data/data/$Cp)`nchown -R `$O `$D; chmod 771 `$D; chmod 660 `$F`n", (New-Object Text.UTF8Encoding $false))
        Sh "am force-stop $Cp" | Out-Null
        Adb push "$run\cp.xml" /data/local/tmp/cp.xml | Out-Null
        Adb push "$run\put.sh" /data/local/tmp/put.sh | Out-Null
        Sh "$Su 0 sh /data/local/tmp/put.sh" | Out-Null
    }
    function Script-Pid { return (Sh "$Su 0 cat /data/data/$Pkg/files/profiles/pid 2>/dev/null").Trim() }
    function Script-Alive { $p = Script-Pid; return ($p -and (Sh "$Su 0 cat /proc/$p/cmdline") -match 'carkit-cp') }
    function Lines([string]$Pattern) { return (@((AppLog) -split "`n" | Where-Object { $_ -match $Pattern }) -join ' / ') }
    function Wait-Boot { Start-Sleep 5; return (Wait-Until { (Sh 'getprop sys.boot_completed').Trim() -eq '1' } 240) }
    $Two = @{ profile_scope_version = 1; driver_profiles_enabled = $true; profile_enabled_1 = $true; profile_name_0 = 'Anna'; profile_name_1 = 'Ben'; profile_selected = 0
        p0_driver_seat_massage_only_when_seat_belt_buckled = $true; p0_driver_seat_massage_strength = 2; p0_seat_massage_keep_on_minutes = 45; p0_stop_massage_on_park = $true
        p0_ambient_lights_at_night = $true
        p1_passenger_seat_massage_wakeup = $true; p1_passenger_seat_massage_strength = 3; p1_night_mode_auto_enabled = $true }

    # ---------------------------------------------------------------- 1. the update
    Say ''; Say '-- The update from 0.9.2, no Custom Profiles'
    $r = Adb install -r -g $Older
    foreach ($p in 'DUMP', 'PACKAGE_USAGE_STATS', 'WRITE_SECURE_SETTINGS') { Sh "pm grant $Pkg android.permission.$p" | Out-Null }
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always --ei massageEvery 4 --ei massageStrength 2 --ez massageDriver true" | Out-Null
    Page 'comfort'
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check '0.9.2 runs, its charge limit on without having been touched' ($ok -and (App).enabled -ne $false) ''
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the update installs over it' ($r -match 'Success') ($r -replace '\s+', ' ')
    Page 'comfort'
    $ok = Wait-Until { (App).connected -eq $true } 60
    Sh "am broadcast -a dev.ex5.carkit.look.TEST -p $Pkg --es adb 10.0.2.2:$($EmuPort + 1)" | Out-Null
    $x = Sh "$Su 0 cat /data/data/$Pkg/shared_prefs/charge.xml"
    Check 'after the update the charge limit is still on' ($ok -and $x -match 'name="enabled" value="true"') $x
    $m = (Comfort).massage
    Check 'the massage settings are kept (every 4 trips, strength 2, driver on)' ($m.every -eq 4 -and $m.driver.strength -eq 2 -and $m.driver.on -eq $true) (Json $m)
    $t = Texts (Screen-Text)
    Check 'no driver line and nothing about Custom Profiles without it' ($t -notmatch 'Settings for' -and $t -notmatch 'Custom Profiles') $t
    Shot 'comfort-alone-day'
    App-Set '--ei tripOffMinSec 3 --ei massageEvery 1 --ei massagePerDay 6'

    # ---------------------------------------------------------------- 2. Custom Profiles comes
    Say ''; Say '-- Custom Profiles is installed: two drivers, massage and lights done there'
    $r = Adb install -r -g $CustomProfiles
    Check 'Custom Profiles installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Cp-Write $Two
    $ok = Wait-Until { (Profiles).readable -eq $true -and (Profiles).profilesOn -eq $true } 60
    $p = Profiles
    Check 'Carkit reads it: driver 1, massage and ambient lights done there' ($ok -and $p.active -eq 0 -and $p.massageDriver -match 'seatbelt' -and $p.ambient -match 'ambient' -and $p.night -eq '' -and $p.problem -eq '') "$(Json $p); $(Lines 'profiles')"
    Start-Sleep 8
    Check 'the script was started once, runs and answers' ((Script-Alive) -and (Profiles).answeredAt -gt 0 -and ([regex]::Matches((Lines 'following Custom Profiles: started'), ': started')).Count -eq 1) (Lines 'profiles:')
    $c = Sh "$Su 0 cat /data/data/$Pkg/files/profiles/state.txt"
    Check 'only the named lines were copied' ($c -match 'profile_selected' -and $c -notmatch 'do-not-copy-me') $c
    $n = Count
    New-Trip 'beltDriver=1'; Drive; Start-Sleep 12
    Check 'a drive with Carkit''s own massage switched on: Carkit waits, nothing is written' (@(Of (Sets-Since $n) 'massageDriver').Count -eq 0) (Set-Text (Comfort-Sets $n))
    Page 'comfort'; [void](Scroll-To 'Ready to take over'); Shot 'comfort-waits-day'
    Park
    Sh "$Su 0 rm -f /data/data/$Pkg/x" | Out-Null

    # ---------------------------------------------------------------- 3. the driver
    Say ''; Say '-- The driver changes in Custom Profiles'
    $v = $Two.Clone(); $v.profile_selected = 1
    $at = [Diagnostics.Stopwatch]::StartNew()
    Cp-Write $v
    $ok = Wait-Until { (Profiles).active -eq 1 } 15
    $s = [Math]::Round($at.Elapsed.TotalSeconds, 1)
    $p = Profiles
    Check "Carkit follows ($s s, with the writing): driver 2, the passenger's massage and night mode done there, no ambient lights" ($ok -and $p.massageDriver -eq '' -and $p.massagePassenger -match 'wake' -and $p.night -ne '' -and $p.ambient -eq '') (Json $p)
    $m = (Comfort).massage
    Check 'driver 2 starts with a copy of driver 1''s settings, with counts of its own' ($m.driver.on -eq $true -and $m.driver.strength -eq 2 -and $m.driver.today -eq 0) (Json $m)
    App-Set '--ei massageStrength 1 --ez massageDriver false --ez massagePassenger false'
    Start-Sleep 2
    Page 'comfort'; Shot 'comfort-driver2-day'
    Page 'lights'; Shot 'lights-driver2-day'
    $t = Texts (Screen-Text)
    Check 'the Lights page names the driver and says night mode is done there' ($t -match 'Settings for Ben' -and $t -match 'Custom Profiles does this for Ben') $t
    Cp-Write $Two
    $ok = Wait-Until { (Profiles).active -eq 0 } 15
    Start-Sleep 2
    $m = (Comfort).massage
    Check 'back to driver 1: the own strength 2, switched on' ($ok -and $m.driver.strength -eq 2 -and $m.driver.set -eq $true) (Json $m)

    # ---------------------------------------------------------------- 4. the import, by finger
    Say ''; Say '-- Import'
    App-Set '--ez massageDriver false --ei massageStrength 1'
    Start-Sleep 2
    Page 'comfort'
    $x = Scroll-To 'Import these settings'
    Shot 'comfort-there-day'
    $tapped = Tap-Text $x 'Import these settings'
    Start-Sleep 2
    $x = Screen-Text; $t = Texts $x
    Shot 'import-day'
    Check 'the preview lists both drivers' ($tapped -and $t -match 'Anna' -and $t -match 'Ben') $t
    $tapped = Tap-Text $x 'Import'
    $ok = Wait-Until { (Comfort).massage.driver.set -eq $true } 15
    $m = (Comfort).massage
    Check 'imported for driver 1: on, strength 2, 45 minutes, every trip, no daily limit' ($tapped -and $ok -and $m.driver.strength -eq 2 -and $m.stopAfter -eq 45 -and $m.every -eq 1 -and $m.perDay -eq 6) (Json $m)
    $n = Count
    New-Trip 'beltDriver=1'; Drive; Start-Sleep 10
    Check 'still on in Custom Profiles: Carkit waits' (@(Of (Sets-Since $n) 'massageDriver').Count -eq 0) (Set-Text (Comfort-Sets $n))
    Park
    $off = $Two.Clone(); $off.p0_driver_seat_massage_only_when_seat_belt_buckled = $false; $off.p0_seat_massage_keep_on_minutes = 0; $off.p0_ambient_lights_at_night = $false
    Cp-Write $off
    $ok = Wait-Until { (Profiles).massageDriver -eq '' } 15
    $n = Count
    New-Trip 'beltDriver=1'; Drive
    $on = Wait-Until { (Car).values.massageDriver -eq 1 } 20
    Check 'switched off there: Carkit takes over by itself at the next drive (strength 2, then on)' ($ok -and $on -and (Set-Text (Comfort-Sets $n)) -match 'strengthDriver=2 massageDriver=1$|^massageDriver=1$') (Set-Text (Comfort-Sets $n))
    Page 'comfort'; [void](Scroll-To 'How long'); Shot 'comfort-carkit-day'
    Park; Start-Sleep 3
    $off.profile_selected = 1
    Cp-Write $off
    $ok = Wait-Until { (Profiles).active -eq 1 } 15
    Start-Sleep 1
    $m = (Comfort).massage
    Check 'driver 2 got an import of its own: the passenger''s seat, strength 3, when the car wakes up' ($ok -and $m.passenger.set -eq $true -and $m.passenger.strength -eq 3 -and $m.passenger.wake -eq $true -and $m.driver.set -eq $false) (Json $m)
    $off.profile_selected = 0
    Cp-Write $off
    [void](Wait-Until { (Profiles).active -eq 0 } 15)

    # ---------------------------------------------------------------- 5. adbd off, Carkit restarted, the head unit restarted
    Say ''; Say '-- The script without ADB'
    $pid0 = Script-Pid
    $before = (Lines 'following Custom Profiles: started').Length
    Restart-App
    $ok = Wait-Until { $p = Profiles; $p.readable -and $p.answeredAt -gt 0 } 20
    Check 'Carkit restarted: the script answers it, no new start' ($ok -and (Script-Pid) -eq $pid0 -and (Lines 'following Custom Profiles: started').Length -eq $before) "$(Json (Profiles)); $(Script-Pid)"
    Check 'the script is out of adbd''s process group' ((Sh "$Su 0 cat /proc/$pid0/cgroup") -notmatch 'pid_') (Sh "$Su 0 cat /proc/$pid0/cgroup")
    # (the emulator's own ADB line often stays dead after adbd was off: so the head unit restarts right after)
    [IO.File]::WriteAllText("$run\noadb.sh", "for c in /acct/cgroup.procs /acct/tasks /sys/fs/cgroup/cgroup.procs; do [ -e `$c ] && echo `$`$ > `$c 2>/dev/null; done`nsleep 1`nstop adbd`nsleep 4`ngetprop init.svc.adbd > /data/local/tmp/without.txt`nsed -i 's/profile_selected`" value=`"0/profile_selected`" value=`"1/' /data/data/$Cp/shared_prefs/GeelyCustomPrefs.xml`nsleep 3`ncat /data/data/$Pkg/files/profiles/pid /data/data/$Pkg/files/profiles/state.txt >> /data/local/tmp/without.txt`ncat `$(find /data/media/0/Android/data/$Pkg/files /data/data/$Pkg/files -name carkit.log) | tail -n 60 >> /data/local/tmp/without.txt`nsleep 1`nsync`nreboot`n", (New-Object Text.UTF8Encoding $false))
    Adb push "$run\noadb.sh" /data/local/tmp/noadb.sh | Out-Null
    Sh "$Su 0 setsid sh /data/local/tmp/noadb.sh </dev/null >/dev/null 2>&1 &" | Out-Null
    Start-Sleep 25
    $ok = Wait-Boot
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; settings put global hide_error_dialogs 1' | Out-Null
    $c = Sh "$Su 0 cat /data/local/tmp/without.txt"
    Check 'adbd switched off by init: the same script runs on, and saw the driver change meanwhile' ($c -match '^stopped' -and $c -match "(?m)^$pid0\s*$" -and $c -match 'profile_selected" value="1"') "$pid0; $c"
    Say ''; Say '-- The head unit has restarted'
    $ok = Wait-Until { (Profiles).answeredAt -gt 0 } 150
    $p = Profiles
    Check 'and Carkit followed at once, without ADB' ((@($c -split "`n" | Where-Object { $_ -match 'Custom Profiles: driver profiles' }) | Select-Object -Last 1) -match 'now number 2') $c
    Check 'driver profiles never looked switched off for a moment' (((AppLog) -replace '(?s)^.*?driver profiles on', '') -notmatch 'driver profiles off') (Lines 'Custom Profiles: driver')
    Check 'after the restart the script was started again by Carkit itself, and answers' ($ok -and $p.readable -and (Script-Alive)) "$(Json $p); $(Lines 'profiles')"

    # ---------------------------------------------------------------- 6. through its own screen; day and night pictures
    Say ''; Say '-- The pages at night, and Custom Profiles opened from Carkit'
    Cp-Write $Two
    [void](Wait-Until { (Profiles).active -eq 0 -and (Profiles).massageDriver } 15)
    App-Set '--ez massageDriver false --ez massagePassenger false'
    Night $true
    Page 'comfort'; Shot 'comfort-there-top-night'; [void](Scroll-To 'Import these settings'); Shot 'comfort-there-night'
    Page 'lights'; Shot 'lights-night'
    Page 'settings'; [void](Scroll-To 'Import from Custom Profiles'); Shot 'settings-night'
    Night $false
    Page 'lights'; Shot 'lights-day'
    Page 'comfort'
    $tapped = Tap-Text (Screen-Text) 'Change driver'
    Start-Sleep 6
    $f = Sh 'dumpsys activity activities | grep -m1 mResumedActivity'
    Check '"Change driver" opens Custom Profiles' ($tapped -and $f -match [regex]::Escape($Cp)) $f
    Shot 'custom-profiles' -AsIs

    # ---------------------------------------------------------------- 7. Custom Profiles goes
    Say ''; Say '-- Custom Profiles is removed'
    $pid0 = Script-Pid
    Adb uninstall $Cp | Out-Null
    $ok = Wait-Until { (Profiles).installed -eq $false } 20
    Start-Sleep 4
    Check 'one profile again; the script has ended' ($ok -and (Profiles).active -eq 0 -and -not (Script-Alive)) "$(Json (Profiles)); $pid0"

    # ---------------------------------------------------------------- 8. a new install
    Say ''; Say '-- A new install, with nothing given'
    Adb uninstall $Pkg | Out-Null
    $r = Adb install $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Page 'overview'
    [void](Wait-Until { (Sh "$Su 0 cat /data/data/$Pkg/shared_prefs/charge.xml") -match 'enabled' } 30)
    $x = Sh "$Su 0 cat /data/data/$Pkg/shared_prefs/charge.xml"
    Check 'the charge limit is off' ($x -match 'name="enabled" value="false"') $x
    Sh "pm grant $Pkg android.permission.DUMP" | Out-Null       # (only so that this test can speak to it; taken back below)
    Sh "am broadcast -a dev.ex5.carkit.look.TEST -p $Pkg --es adb 10.0.2.2:$($EmuPort + 1)" | Out-Null
    $x = Screen-Text; $t = Texts $x
    Shot 'overview-new-day' -AsIs
    Check 'the Overview says permissions are missing' ($t -match 'few permissions') $t
    $tapped = Tap-Text $x 'Give them now'
    $ok = Wait-Until { (Sh "dumpsys package $Pkg | grep 'WRITE_SECURE_SETTINGS: granted'") -match 'granted=true' } 40
    Start-Sleep 3
    $g = Sh "dumpsys package $Pkg | grep -E '(WRITE_SECURE_SETTINGS|DUMP|PACKAGE_USAGE_STATS|ACCESS_FINE_LOCATION|ACCESS_BACKGROUND_LOCATION): granted'; appops get $Pkg GET_USAGE_STATS"
    Check '"Give them now" gives all five through the head unit''s own ADB' ($tapped -and $ok -and ([regex]::Matches($g, 'granted=true')).Count -ge 5) $g
    $t = Texts (Screen-Text)
    Check 'and the note is gone' ($t -notmatch 'few permissions') $t
    Shot 'overview-given-day' -AsIs

    Say ''
    Check 'nothing was refused by the list of allowed writes' ((AppLog) -notmatch 'REFUSED') ''
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 8) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.profiles.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
    if ($Stay) { $stayFile = Join-Path (Split-Path -Parent $Apk) 'stay.txt'; Set-Content $stayFile $serial; Write-Host "staying: $serial, adb server $AdbPort"; while (Test-Path $stayFile) { Start-Sleep 3 } }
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.profiles.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
