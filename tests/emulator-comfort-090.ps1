#requires -Version 5.1
<#
.SYNOPSIS
  0.9.0: the Comfort page (rapid cooling when driving off, the climate off when the car has been left, seat massage now
  and then) on a throwaway Android 11 emulator (2560 x 1600, 160 dpi, as the car) against a pretend car
  (tests\fake_vhal.py). Grown from emulator-awake-086.ps1.

.DESCRIPTION
    .\tests\emulator-comfort-090.ps1                   all four parts, one after the other on one emulator
    .\tests\emulator-comfort-090.ps1 -Part massage     one part; each part has its own emulator and ports, so parts can
                                                       run at the same time (3 GB of memory each)

  cool     off by default; switched on a minute into a drive: nothing; a door opened in a 45 degree car (usage mode 2):
           nothing; driving off at 41.5: Rapid Cooling 1 once, recirculation 1; one low reading: goes on; low for 60 s: 0,
           recirculation back; switched off by the driver: left off, also after P and D; Carkit restarted in the middle of
           a drive, then parked: switched off by Carkit; already on by hand: left alone.
  leave    locked with the key, climate on: 0 once after 30 s; not with Parking Comfort, nap mode, somebody in the seat or
           a door open; not when the car does it itself; from keep-awake's own request on, that one writes.
  massage  an empty passenger's seat; both limits; P stops it; P and D in the same trip; a restart keeps the counters;
           programme, strength, on in that order; "Start now" by a tap, and when it can't be used.
  pages    the page and the Overview by day and by night (screenshots), the texts.
  In every part: every write of the Comfort part is on its list, none is to a window, and no crash.

  Writes dist\carkit-<version>.comfort-<part>.txt (with .log) and the screenshots to docs-shots\<version> (not in git).
  Nothing real is contacted.
#>
param(
    [string]$Apk,
    [ValidateSet('all', 'cool', 'leave', 'massage', 'pages')][string]$Part = 'all',
    [int]$EmuPort,
    [int]$AdbPort,
    [int]$VhalPort,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$slot = @{ all = 0; cool = 0; leave = 1; massage = 2; pages = 3 }[$Part]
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
$run = Join-Path $base ("co-$Part-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = "carkit_co_$($Part)_api30"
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
    $file = Join-Path $dir "comfort-$Name.png"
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
Say "Carkit Comfort (0.9.0) emulator check, part $Part, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    $g = (Sh "pm grant $Pkg android.permission.DUMP") + (Sh "pm grant $Pkg android.permission.PACKAGE_USAGE_STATS")
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global heads_up_notifications_enabled 0' | Out-Null          # no "System UI isn't responding" over the page on a busy computer
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Car-Set 'um=2'
    Page 'comfort'
    [void](Screen-Text)
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check 'the app runs and is connected to the pretend car' $ok ''
    App-Set '--ei tripOffMinSec 3'          # a switch-off counts from 3 s here (60 s on the car)
    $first = Count
    $all = { param($p) $Part -eq 'all' -or $Part -eq $p }

    if (& $all 'cool') {
        Say ''
        Say '-- Rapid cooling when driving off'
        $c = (Comfort).cool
        Check 'off by default: 35 to 26 degrees, at most 10 min, no recirculation' ($c.on -eq $false -and $c.start -eq 35 -and $c.stop -eq 26 -and $c.maxMin -eq 10 -and $c.recirculate -eq $false -and $c.line -eq 'Off') (Json $c)
        $n = Count
        New-Trip 'cabinTemp=41.5&climatePower=1&fan=5&fanAll=5&beltDriver=0'
        Drive
        Start-Sleep 64          # past the minute in which driving off counts
        App-Set '--ez coolOn true --ez coolRecirc true'
        Start-Sleep 8
        $c = (Comfort).cool
        Check 'switched on more than a minute after driving off in a hot car: nothing starts in this trip' (@(Comfort-Sets $n).Count -eq 0 -and $c.state -ne 'running') "sets: $(Set-Text (Comfort-Sets $n)); $(Json $c)"
        Park; Car-Set 'um=2'; Start-Sleep 1; Car-Set 'um=1&seatDriver=1'; Start-Sleep 5

        $n = Count
        Car-Set 'um=2&carDoor0=1&cabinTemp=45&seatDriver=2'          # the door opened, somebody leans in and takes something
        Start-Sleep 12
        $c = (Comfort).cool
        Check 'a door opened in a 45 degree car, somebody on the seat (usage mode 2, P): nothing, "Waiting for your next drive"' (@(Comfort-Sets $n).Count -eq 0 -and $c.line -eq 'Waiting for your next drive') "sets: $(Set-Text (Comfort-Sets $n)); $(Json $c)"
        Car-Set 'carDoor0=2&um=1&seatDriver=1'
        Start-Sleep 2

        $n = Count
        New-Trip 'cabinTemp=41.5'
        Start-Sleep 6
        Check 'ready to drive, still in P: nothing' (@(Comfort-Sets $n).Count -eq 0) "sets: $(Set-Text (Comfort-Sets $n))"
        Drive
        $ok = Wait-Until { (Comfort).cool.state -eq 'running' } 20
        Start-Sleep 2
        $s = @(Comfort-Sets $n)
        Check 'in D at 41.5 degrees: Rapid Cooling (0x21207677) = 1 once, then recirculation (0x25407673 area 1) = 1' `
            ($ok -and (Set-Text $s) -eq 'rapidCooling=1 recircMode=1' -and $s[0].prop -eq 0x21207677 -and $s[0].areaId -eq 0 -and $s[1].areaId -eq 1) "sets: $(Set-Text $s); $(Json (Comfort).cool)"
        Page 'comfort'
        $t = Texts (Screen-Text)
        Check 'the page: "Cooling: 41.5 C now - until 26 C, or HH:MM at the latest"' ($t -match 'Cooling: 41\.5.{1,3}C now .{1,3} until 26.{1,3}C, or \d\d:\d\d at the latest') $t
        Shot 'cooling-day'
        Car-Set 'cabinTemp=21.8'; Start-Sleep 8
        Car-Set 'cabinTemp=29'; Start-Sleep 4
        Check 'one low reading (21.8 for 8 s, the sensor in cold air): it goes on' ((Comfort).cool.state -eq 'running' -and (Set-Text (Comfort-Sets $n)) -eq 'rapidCooling=1 recircMode=1') "sets: $(Set-Text (Comfort-Sets $n))"
        $t0 = Now
        Car-Set 'cabinTemp=25.5'
        $ok = Wait-Until { (Comfort).cool.state -eq 'done' } 100
        Start-Sleep 3
        $sec = Secs (Comfort-Sets $n) 'rapidCooling' 0 $t0
        Check ('at 25.5 degrees for a minute in a row ({0:N0} s): Rapid Cooling 0, recirculation back to 0' -f $sec) ($ok -and $sec -ge 58 -and $sec -le 80 -and (Set-Text (Comfort-Sets $n)) -eq 'rapidCooling=1 recircMode=1 rapidCooling=0 recircMode=0') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).cool)"
        $log = AppLog
        $lines = @($log -split "`n" | Where-Object { $_ -match 'climate at \d+ s' })
        Check "the climate's values in the log every 10 s while it ran ($($lines.Count) lines), each write with the value before" ($lines.Count -ge 7 -and $log -match 'write .*= 1, before: 0; ' -and $log -match 'write .*= 0, before: 1; ') (($lines | Select-Object -First 2) -join ' / ')
        Say "        $($lines | Select-Object -Last 1)"

        $n = Count
        New-Trip 'cabinTemp=39'
        Drive
        $ok = Wait-Until { (Comfort).cool.state -eq 'running' } 20
        Start-Sleep 2
        Car-Set 'rapidCooling=0'          # the driver's tap on the climate screen
        $ok = $ok -and (Wait-Until { (Comfort).cool.state -eq 'done' } 10)
        Park; Start-Sleep 3; Drive; Start-Sleep 12
        $c = (Comfort).cool
        Check 'the driver switches it off: left off for this trip, also after P and D; recirculation back' ($ok -and (Set-Text (Comfort-Sets $n)) -eq 'rapidCooling=1 recircMode=1 recircMode=0' -and $c.line -match '^Switched off by you or by the car') "sets: $(Set-Text (Comfort-Sets $n)); $(Json $c)"

        $n = Count
        New-Trip 'cabinTemp=39'
        Drive
        $ok = Wait-Until { (Comfort).cool.state -eq 'running' } 20
        Start-Sleep 2
        Restart-App
        Start-Sleep 5
        $s1 = Set-Text (Comfort-Sets $n)
        $ok = $ok -and (Comfort).cool.state -eq 'running'
        Park; Car-Set 'um=2'
        $ok2 = Wait-Until { (Car).values.rapidCooling -eq 0 -and (Car).values.recircMode -eq 0 } 30
        Check 'Carkit restarted in the middle of a drive: still its own, nothing written again; parked and switched off (usage mode 2): 0 after 10 s, recirculation back' `
            ($ok -and $s1 -eq 'rapidCooling=1 recircMode=1' -and $ok2 -and (Set-Text (Comfort-Sets $n)) -eq 'rapidCooling=1 recircMode=1 rapidCooling=0 recircMode=0') "before: $s1; sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).cool)"

        $n = Count
        New-Trip 'cabinTemp=39&rapidCooling=1'
        Drive
        Start-Sleep 6
        $c = (Comfort).cool
        Park; Car-Set 'um=2'; Start-Sleep 14
        Check 'on already by hand before D: left alone, also when the drive ends' (@(Comfort-Sets $n).Count -eq 0 -and $c.line -match 'left to you') "sets: $(Set-Text (Comfort-Sets $n)); $(Json $c)"

        $n = Count
        New-Trip 'cabinTemp=34.5'
        Drive
        $ok = Wait-Until { (Comfort).cool.state -eq 'done' } 75
        Check 'driving off at 34.5 degrees: not needed, said after a minute' ($ok -and @(Comfort-Sets $n).Count -eq 0 -and (Comfort).cool.line -match '^Not needed: the cabin was 34\.5') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).cool)"
        App-Set '--ez coolOn false --ez coolRecirc false'
        Park; Car-Set 'um=2&rapidCooling=0&cabinTemp=24'; Start-Sleep 1; Car-Set 'um=1&seatDriver=1'; Start-Sleep 5
    }

    if ($false) {        # [LEAVE] not in use since 0.9.1 (see comfort\ComfortModule); before: if (& $all 'leave') {
        Say ''
        Say '-- The climate off when the car has been left'
        $left = 'um=2&gear=4&gearSelection=4&seatDriver=1&seatPassenger=1&climatePower=1&acOn=1&fan=3&fanAll=3&lock=1&trig=1'
        $n = Count
        Car-Set $left; Start-Sleep 2
        $l = (Comfort).leave
        Check 'off by default' ($l.on -eq $false -and $l.line -eq 'Off') (Json $l)
        App-Set '--ez leaveOn true'; Start-Sleep 2
        Start-Sleep 35
        Check 'on, the climate running in an unlocked empty car: nothing; "Ready: looks when you lock the car"' (@(Comfort-Sets $n).Count -eq 0 -and (Comfort).leave.line -match '^Ready: looks when you lock the car') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).leave)"
        Page 'comfort'
        [void](Screen-Text)          # before the lock: reading the screen can take longer than the 30 s on a busy computer
        $t0 = Now
        Car-Set 'lock=3&trig=1'
        Start-Sleep 1
        $t = (Comfort).leave.line
        Shot 'leave-counting-day' -AsIs
        Check 'locked with the key: "Locked with the climate on - off in N s"' ($t -match 'Locked with the climate on .{1,3} off in \d+') $t
        $ok = Wait-Until { (Car).values.climatePower -eq 0 } 60
        Start-Sleep 7
        $s = @(Comfort-Sets $n)
        $sec = Secs $s 'climatePower' 0 $t0
        Check ('30 s later ({0:N0} s): the climate''s power (0x15200510 area 5) = 0, once; "last time, HH:MM: switched off"' -f $sec) `
            ($ok -and $sec -ge 29 -and $sec -le 45 -and (Set-Text $s) -eq 'climatePower=0' -and $s[0].areaId -eq 5 -and (Comfort).leave.line -match 'last time, \d\d:\d\d: switched off$') "sets: $(Set-Text $s); $(Json (Comfort).leave)"

        function Not-Off([string]$Name, [string]$Before, [string]$Why, [string]$After) {
            Car-Set $left; Start-Sleep 1
            if ($Before) { Car-Set $Before; Start-Sleep 1 }
            $n = Count
            Car-Set 'lock=3&trig=9'
            Start-Sleep 37
            $l = (Comfort).leave
            Check $Name (@(Comfort-Sets $n).Count -eq 0 -and ($l.line -match $Why)) "sets: $(Set-Text (Comfort-Sets $n)); $(Json $l)"
            Car-Set 'lock=1&trig=1'
            if ($After) { Car-Set $After }
            Start-Sleep 1
        }
        Not-Off 'Parking Comfort on: left on, and the page says why' 'parkingComfort=1' 'left on: Parking Comfort or Camping is on$' 'parkingComfort=0'
        Not-Off 'nap mode on: left on' 'nap=1' 'left on: nap mode is on$' 'nap=0'
        Not-Off 'somebody in the passenger''s seat: left on' 'seatPassenger=2' '(left on: somebody may be in the passenger.s seat|last time, .*left on: somebody may be)' 'seatPassenger=1'
        Not-Off 'the boot open: left on' 'trunk=5' 'left on: open: boot$' 'trunk=1'

        $n = Count
        Car-Set $left; Start-Sleep 1
        Car-Set 'lock=3&trig=1'; Start-Sleep 1
        Car-Set 'climatePower=0&fan=0&fanAll=0&um=1'          # what the EX5 does by itself, 0.2 s after its own switch-off
        Start-Sleep 5
        Car-Set 'um=2&climatePower=1'                         # and a climate started from the phone in the locked car
        Start-Sleep 35
        Check 'the car switched it off itself: nothing; a climate started later in the locked car is left alone' (@(Comfort-Sets $n).Count -eq 0 -and (AppLog) -match 'nothing to do: the car switched its climate off itself') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).leave)"
        Car-Set 'lock=1&trig=1&climatePower=0'; Start-Sleep 1

        # "Keep the car awake at home" (0.8.7) looks after the climate that its own request brings back; before that request the
        # car is on by itself and this one still counts: one writer, never none
        App-Set '--es awakeTestHome yes --ei awakeTestRepeatSec 600'
        Car-Set $left; Start-Sleep 1
        Car-Set 'plug=18&chargeState=0&soc=70&powerKw=0&currentA=0'
        App-Set '--ez awakeOn true'
        $ok = Wait-Until { (App).awake.holding -eq $true } 60
        $n = Count
        $before = (AppLog).Length
        Car-Set 'lock=3&trig=1'
        $off = Wait-Until { @(Of (Sets-Since $n) 'climatePower').Count -ge 1 } 60
        Start-Sleep 5
        $log = (AppLog).Substring($before)
        $mine = @($log -split "`n" | Where-Object { $_ -match '\| comfort: write ' })
        Check 'held by "Keep the car awake at home" with the car still on by itself (no request yet): locked with the climate on, 0 once, by this function' `
            ($ok -and $off -and $mine.Count -eq 1 -and @(Of (Sets-Since $n) 'climatePower').Count -eq 1 -and @(Of (Sets-Since $n) 'transmitUsageMode').Count -eq 0) "holding $ok; sets: $(Set-Text (Sets-Since $n)); $(Json (Comfort).leave)"

        Car-Set 'lock=1&trig=1&climatePower=1&acOn=1&fan=3'; Start-Sleep 2
        $n = Count
        $before = (AppLog).Length
        Car-Set 'lock=3&trig=1'; Start-Sleep 1
        Car-Set 'um=1'                                        # the car goes off by itself, as at every lock; Carkit asks it back, with its climate
        $off = Wait-Until { @(Of (Sets-Since $n) 'climatePower').Count -ge 1 } 90
        Start-Sleep 40
        $log = (AppLog).Substring($before)
        $mine = @($log -split "`n" | Where-Object { $_ -match '\| comfort: write ' })
        $s = Set-Text (Sets-Since $n)
        Check 'locked, the car goes off by itself and keep-awake asks it back: keep-awake switches the climate off, once; this function writes nothing' `
            ($off -and $s -match 'transmitUsageMode=2' -and @(Of (Sets-Since $n) 'climatePower').Count -eq 1 -and $mine.Count -eq 0 -and $log -match '\| awake: .*climate is on in the locked, empty car: switched off') "sets: $s; comfort writes $($mine.Count); $(Json (Comfort).leave)"
        App-Set '--ez awakeOn false --es awakeTestHome '''''
        Car-Set 'plug=10&lock=1&trig=1'
        Start-Sleep 3
        App-Set '--ez leaveOn false'
        Car-Set 'um=1&climatePower=0'
        Start-Sleep 2
    }

    if (& $all 'massage') {
        Say ''
        Say '-- Seat massage, but not every trip'
        $m = (Comfort).massage
        Check 'off by default, both seats; once every 3 trips, once a day, stops in P, the car decides how long; low, as set in the car' `
            ($m.driver.on -eq $false -and $m.passenger.on -eq $false -and $m.every -eq 3 -and $m.perDay -eq 1 -and $m.stopInP -eq $true -and $m.stopAfter -eq 0 -and $m.driver.strength -eq 1 -and $m.driver.programme -eq 0) (Json $m)
        App-Set '--ez massageDriver true --ez massagePassenger true'
        Check '"at the next trip"' (Wait-Until { (Comfort).massage.driver.next -eq 'at the next trip' } 10) (Json (Comfort).massage)
        $n = Count
        New-Trip 'beltDriver=0&beltPassenger=0&seatPassenger=1'
        Drive; Start-Sleep 5
        Check 'in D without a belt: nothing' (@(Comfort-Sets $n).Count -eq 0) "sets: $(Set-Text (Comfort-Sets $n))"
        Car-Set 'beltDriver=1'
        foreach ($i in 1..4) { Car-Set 'seatPassenger=2'; Start-Sleep 1; Car-Set 'seatPassenger=1'; Start-Sleep 1 }       # the passenger's seat signal flickers, no belt
        $ok = Wait-Until { (Comfort).massage.driver.run -eq 'running' } 15
        $s = @(Comfort-Sets $n)
        Check 'the driver''s belt on: the driver''s massage (0x252070CD area 1) = 1, once; the flickering passenger''s seat without a belt: nothing' `
            ($ok -and (Set-Text $s) -eq 'massageDriver=1' -and $s[0].prop -eq 0x252070CD -and $s[0].areaId -eq 1) "sets: $(Set-Text $s); $(Json (Comfort).massage)"
        Page 'comfort'; [void](Scroll-To 'Massage is on')
        Shot 'massage-on-day'
        Park
        $ok = Wait-Until { (Comfort).massage.driver.run -eq '' } 15
        $m = (Comfort).massage.driver
        Check 'P: stopped (0 once), "in 3 trips, tomorrow at the earliest"' ($ok -and (Set-Text (Comfort-Sets $n)) -eq 'massageDriver=1 massageDriver=0' -and $m.next -eq 'in 3 trips, tomorrow at the earliest' -and $m.today -eq 1) "sets: $(Set-Text (Comfort-Sets $n)); $(Json $m)"
        Drive; Start-Sleep 5; Park; Start-Sleep 2; Drive; Start-Sleep 5
        Check 'D, P and D again in the same trip: nothing more' ((Set-Text (Comfort-Sets $n)) -eq 'massageDriver=1 massageDriver=0') "sets: $(Set-Text (Comfort-Sets $n))"
        $trip = (Comfort).trip
        Restart-App
        Start-Sleep 5
        $x = Comfort
        Check 'Carkit restarted in the middle of the drive: the same trip and the same counters, nothing started' ($x.trip -eq $trip -and $x.massage.driver.next -eq 'in 3 trips, tomorrow at the earliest' -and $x.massage.driver.today -eq 1 -and (Set-Text (Comfort-Sets $n)) -eq 'massageDriver=1 massageDriver=0') "trip $trip then $($x.trip); $(Json $x.massage)"

        App-Set '--ei massageEvery 2 --ei massagePerDay 5 --ez massagePassenger false --ei massageStrength 3 --ei massageProgramme 4'
        $n = Count
        New-Trip 'beltDriver=1&beltPassenger=0'; Drive; Start-Sleep 6
        $m = (Comfort).massage.driver
        Check 'at most once every 2 trips, the trip after a massage: nothing, "at the next trip"' (@(Comfort-Sets $n).Count -eq 0 -and $m.next -eq 'at the next trip') "sets: $(Set-Text (Comfort-Sets $n)); $(Json $m)"
        New-Trip 'beltDriver=1&beltPassenger=0'; Drive
        $ok = Wait-Until { (Comfort).massage.driver.run -eq 'running' } 20
        Check 'the trip after that: the programme 4, the strength 3, then on' ($ok -and (Set-Text (Comfort-Sets $n)) -eq 'programmeDriver=4 strengthDriver=3 massageDriver=1') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).massage)"
        Car-Set 'massageDriver=0'          # switched off on the car's screen
        Start-Sleep 3; Park; Start-Sleep 2; Drive; Start-Sleep 5
        Check 'switched off by the driver: it stays off for this trip' ((Set-Text (Comfort-Sets $n)) -eq 'programmeDriver=4 strengthDriver=3 massageDriver=1' -and (Comfort).massage.driver.last -match '^Switched off by you or by the car') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).massage.driver)"

        App-Set '--ei massageEvery 3 --ei massagePerDay 1'
        Park; Car-Set 'um=2&seatDriver=1'; Start-Sleep 2
        $b = (Comfort).massage.driver.nowBlocked
        Page 'comfort'
        $t = Texts (Scroll-To 'Next massage')
        Check '"Start now" with nobody in the seat: can''t be used, and the page says why' ($b -eq 'nobody is in the seat' -and $t -match 'can.{1,3}t start now: nobody is in the seat') "$b; $t"
        Shot 'massage-start-now-off-day'
        Car-Set 'seatDriver=2'; Start-Sleep 3
        $n = Count
        $tapped = Tap-Text (Screen-Text) 'Start now'
        $ok = Wait-Until { (Comfort).massage.driver.run -eq 'running' } 15
        $m = (Comfort).massage.driver
        Check 'somebody in the seat, usage mode 2: a tap on "Start now" starts it, over the limits, and it counts' ($tapped -and $ok -and (Set-Text (Comfort-Sets $n)) -eq 'massageDriver=1' -and $m.today -eq 3) "tapped $tapped; sets: $(Set-Text (Comfort-Sets $n)); $(Json $m)"
        Start-Sleep 5
        $x = Screen-Text
        Check 'the button is now "Stop", in P it goes on (it was started in P)' ((Texts $x) -match 'Massage is on' -and (Comfort).massage.driver.run -eq 'running') (Texts $x)
        [void](Tap-Text $x 'Stop')
        $ok = Wait-Until { (Car).values.massageDriver -eq 0 } 10
        Check 'a tap on "Stop": 0 once' ($ok -and (Set-Text (Comfort-Sets $n)) -eq 'massageDriver=1 massageDriver=0') "sets: $(Set-Text (Comfort-Sets $n))"
        $n = Count
        Car-Set 'um=1'; Start-Sleep 2
        App-Set '--ei massageNow 1'; Start-Sleep 3
        Check 'the car off (usage mode 1): "Start now" does nothing ("the car is off")' (@(Comfort-Sets $n).Count -eq 0 -and (Comfort).massage.driver.nowBlocked -eq 'the car is off') "sets: $(Set-Text (Comfort-Sets $n)); $(Json (Comfort).massage.driver)"
        App-Set '--ez massageDriver false --ei massageStrength 1 --ei massageProgramme 0'
        Car-Set 'seatDriver=1&seatPassenger=1'
    }

    if (& $all 'pages') {
        Say ''
        Say '-- The page and the Overview, by day and by night'
        Car-Set 'um=2&gear=4&gearSelection=4&seatDriver=2&cabinTemp=38.4&outsideTemp=33&climatePower=0&lock=1&trig=1'
        App-Set '--ez coolOn false --ez leaveOn false --ez massageDriver false --ez massagePassenger false --ez coolRecirc false --ei massageEvery 3 --ei massagePerDay 1'
        Start-Sleep 2
        function Bottom { foreach ($i in 1..7) { Sh 'input swipe 1500 1350 1500 350 250' | Out-Null; Start-Sleep -Milliseconds 400 }; Start-Sleep 1 }
        function Down([int]$Px) { Sh "input swipe 1500 $(400 + $Px) 1500 400 900" | Out-Null; Start-Sleep 1 }
        foreach ($mode in 'day', 'night') {
            Night ($mode -eq 'night')
            App-Set '--ez coolOn false --ez leaveOn false --ez massageDriver false --ez massagePassenger false'
            Page 'comfort'
            $t = Texts (Screen-Text)
            if ($mode -eq 'day') {
                Check 'all off: the two functions (the climate-off one is gone since 0.9.1), cabin 38 and outside 33 degrees, "Not tested yet", no settings shown' `
                    ($t -match 'Rapid cooling when driving off' -and $t -notmatch 'Switch the climate off' -and $t -match 'Seat massage' -and $t -match '38.{1,6}C' -and $t -match '33.{1,6}C' -and $t -match 'Not tested yet' -and $t -notmatch 'Start when the cabin is above' -and $t -notmatch 'At most once every') $t
            }
            Shot "off-$mode"
            App-Set '--ez coolOn true --ez massageDriver true --ez massagePassenger true'
            Page 'overview'; Start-Sleep 1; Page 'comfort'; Start-Sleep 1
            $t = Texts (Screen-Text)
            if ($mode -eq 'day') {
                Check 'on: the settings appear under their switch' ($t -match 'Start when the cabin is above' -and $t -match 'Stop at' -and $t -match 'Stop after at most' -and $t -match 'Recirculate the air meanwhile') $t
                Check 'no property IDs or developer terms on the page' ($t -notmatch '0x|usage mode|MCU|LockTrig|VHAL') $t
            }
            Shot "on-1-$mode"
            Down 900; Shot "on-2-$mode"
            Down 900; Shot "on-3-$mode"
            Down 900; Shot "on-4-$mode"
            Bottom; Shot "on-5-$mode"
            $x = Screen-Text
            if ($mode -eq 'day') {
                Check 'without Custom Profiles on the car, its switches are not named (0.10.0; with it: emulator-profiles-0100.ps1)' ((Texts $x) -match 'Technical details' -and (Texts $x) -notmatch 'Turn on massage on wake up') (Texts $x)
            }
            Page 'overview'; Start-Sleep 1
            $x = Scroll-To 'Rapid cooling from'
            Shot "overview-$mode"
        }
        Night $false
        Page 'comfort'
        $x = Scroll-To 'Programme'
        [void](Tap-Text $x 'Programme'); Start-Sleep 2
        $t = Texts (Screen-Text)
        Check 'the list of programmes: as set in the car, and the six names' ($t -match 'As set in the car' -and $t -match 'Full body energising' -and $t -match 'Full body relaxation' -and $t -match 'Shoulder and back relief' -and $t -match 'Lumbar and back stretch' -and $t -match 'Shoulder and back energising' -and $t -match 'Lumbar stretch') $t
        Shot 'programme-day'
        Sh 'input keyevent KEYCODE_BACK' | Out-Null
        App-Set '--ez coolOn false --ez leaveOn false --ez massageDriver false --ez massagePassenger false'
        Start-Sleep 2; Page 'overview'; Page 'comfort'
        [void](Tap-Text (Scroll-To 'About') 'About'); Start-Sleep 1
        [void](Tap-Text (Scroll-To 'Technical details') 'Technical details'); Start-Sleep 1; Bottom
        $t = Texts (Screen-Text)
        Check 'About and Technical details open' ($t -match 'Rapid cooling is the car.s own Rapid Cooling' -and $t -match 'None of these functions moves a window') $t
        Shot 'about-day'
    }

    Say ''
    $sets = Sets-Since $first
    $bad = @($sets | Where-Object { $_ -and $_.prop -in 0x13400BC0, 0x212072A8 })
    $areas = @{ rapidCooling = 0; recircMode = 1; climatePower = 5; massageDriver = 1; strengthDriver = 1; programmeDriver = 1; massagePassenger = 4; strengthPassenger = 4; programmePassenger = 4 }
    $wrong = @(Of $sets $ComfortNames | Where-Object { $_.areaId -ne $areas[$_.name] })
    $other = @($sets | Where-Object { $_ -and $ComfortNames -notcontains $_.name -and $_.name -notin 'headlamp', 'transmitUsageMode', 'powerOff' })
    Check "in all of it ($(@(Of $sets $ComfortNames).Count) Comfort writes): the right areas, no window, no Tripmeter reset, nothing unexpected" ($bad.Count -eq 0 -and $wrong.Count -eq 0 -and $other.Count -eq 0) "bad: $(Set-Text $bad); wrong area: $(Set-Text $wrong); other: $(Set-Text $other)"
    Check 'nothing was refused by the list of allowed writes' ((AppLog) -notmatch 'REFUSED') ''
    $crashes =@((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.comfort-$Part.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.comfort-$Part.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
