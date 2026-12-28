#requires -Version 5.1
<#
.SYNOPSIS
  0.12.5, on a throwaway Android 11 emulator against a pretend car:
    -Part left   Bluetooth off when you have left the car (really switched)
    -Part ha     the climate, Rapid Cooling, the lock and the windows in Home Assistant (a pretend broker);
                 recirculation with Rapid Cooling
.DESCRIPTION
    .\tests\emulator-left-0120.ps1 -Part left|ha [-Apk <carkit apk>]
  The two can run at the same time. Pictures in docs-shots\<version>.
#>
param(
    [Parameter(Mandatory = $true)][ValidateSet('left', 'ha')][string]$Part,
    [string]$Apk,
    [int]$EmuPort,
    [int]$AdbPort,
    [int]$VhalPort,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$slot = if ($Part -eq 'left') { 8 } else { 9 }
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
$run = Join-Path $base ("lf-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = "carkit_lf_$Part"
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=2', 'hw.ramSize=2560', 'disk.dataPartition.size=3G',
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
    $file = Join-Path $dir "left-$Name.png"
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
Say "Carkit 0.12.5, $Part, emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

# its own Wi-Fi helper (see emulator-ha-087.ps1)
New-Item -ItemType Directory -Force "$run\Temp" | Out-Null
$keepEnv = $env:TEMP, $env:TMP, $env:TMPDIR, $env:LOCALAPPDATA
$env:TEMP = $env:TMP = $env:TMPDIR = "$run\Temp"; $env:LOCALAPPDATA = $run
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -cores 2 -port $EmuPort -gpu swiftshader_indirect"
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
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global heads_up_notifications_enabled 0' | Out-Null          # no "System UI isn't responding" over the page on a busy computer
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null

    $r = Adb install -r -g $Apk
    Check "$(Split-Path -Leaf $Apk) installs" ($r -match 'Success') ($r -replace '\s+', ' ')
    foreach ($p in 'DUMP', 'PACKAGE_USAGE_STATS', 'WRITE_SECURE_SETTINGS') { Sh "pm grant $Pkg android.permission.$p" | Out-Null }
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --ez acceptForTest true --es adbMode always" | Out-Null
    Page 'aa'
    Check 'it runs and is connected to the pretend car' (Wait-Until { (App).connected -eq $true } 90) ''
    function Bt { return ((Sh 'dumpsys bluetooth_manager') -match '(?m)^\s*enabled: true') }
    function LogHas([string]$Re) { return ((AppLog) -match $Re) }

    if ($Part -eq 'left') {
        Sh 'su 0 svc bluetooth enable' | Out-Null
        Check 'Bluetooth is on' (Wait-Until { Bt } 30) ''
        Say ''; Say '-- Bluetooth when you have left the car'
        Check 'on by default' ((App).bluetooth.on -eq $true) (Json (App).bluetooth)
        App-Set '--ez bluetoothOffWhenLeft false'
        $x = Scroll-To 'Bluetooth off when you have left the car'
        Check 'the switch is on the Android Auto page' ((Texts $x) -like '*Bluetooth off when you have left the car*') (Texts $x)
        Shot 'switch'
        Car-Set 'lock=3&trig=9'
        Start-Sleep 25
        Check 'switched off in Carkit: locked and empty for 25 s, Bluetooth stays on' (Bt) ''
        Car-Set 'lock=1&trig=1'
        App-Set '--ez bluetoothOffWhenLeft true'
        Check 'the function is on' (Wait-Until { (App).bluetooth.on -eq $true } 10) (Json (App).bluetooth)
        Car-Set 'lock=3&trig=3'
        Start-Sleep 25
        Check 'locked with the switch inside: Bluetooth stays on' ((Bt) -and (App).bluetooth.why -match 'not locked from outside') (Json (App).bluetooth)
        Car-Set 'lock=1&trig=1'; Start-Sleep 1; Car-Set 'seatDriver=2'; Car-Set 'lock=3&trig=1'
        Start-Sleep 25
        Check 'locked with the key, somebody in the driver''s seat: Bluetooth stays on' (Bt) (Json (App).bluetooth)
        Car-Set 'seatDriver=1'
        Start-Sleep 5
        Check 'the seat empty for 5 s: still on' (Bt) ''
        Check 'and off within the next 15 s, by the app itself' (Wait-Until { -not (Bt) } 15) (Json (App).bluetooth)
        Check 'the status says so' ((App).bluetooth.offByCarkit -eq $true) (Json (App).bluetooth)
        Page 'aa'; [void](Scroll-To 'Bluetooth off when you have left the car'); Shot 'switched-off'
        Sh 'su 0 svc bluetooth enable' | Out-Null; Start-Sleep 5
        Check 'the car switches it on again (its restart when kept awake): off again within 20 s' (Wait-Until { -not (Bt) -and (LogHas 'the car switched it on again') } 20) ''
        Sh "am force-stop $Pkg" | Out-Null; Start-Sleep 2; Page 'aa'
        [void](Wait-Until { (App).connected -eq $true } 60)
        Check 'Carkit restarted meanwhile: it still knows' ((App).bluetooth.offByCarkit -eq $true -and -not (Bt)) (Json (App).bluetooth)
        Car-Set 'lock=1&trig=7'
        $sw.Restart()
        Check 'unlocked with the phone: Bluetooth on again within 10 s' (Wait-Until { Bt } 10) (Json (App).bluetooth)
        Say "        after $([math]::Round($sw.Elapsed.TotalSeconds, 1)) s"
        Check 'and nothing owed any more' (Wait-Until { (App).bluetooth.offByCarkit -eq $false } 15) (Json (App).bluetooth)
        Sh 'su 0 svc bluetooth disable' | Out-Null; [void](Wait-Until { -not (Bt) } 15)
        Car-Set 'lock=3&trig=1'; Start-Sleep 20; Car-Set 'lock=1&trig=1'; Start-Sleep 12
        Check 'Bluetooth somebody else switched off: Carkit doesn''t switch it on' (-not (Bt)) (Json (App).bluetooth)
    }
    else {
        $OpenPort = $VhalPort + 4; $OpenControl = $VhalPort + 5; $HaSecret = 'test-only-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
        $fakes += Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\broker.txt" -RedirectStandardError "$run\broker-err.txt" `
            -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_broker.py')`"", '--port', "$OpenPort", '--control', "$OpenControl", '--user', 'carkit', '--password', $HaSecret)
        function Broker([string]$Path) { return Invoke-RestMethod -Uri "http://127.0.0.1:$OpenControl$Path" -TimeoutSec 5 }
        if (-not (Wait-Until { try { [void](Broker '/clients'); $true } catch { $false } } 20)) { throw 'the pretend broker did not start' }
        function Retained { $h = @{}; (Broker '/retained').PSObject.Properties | ForEach-Object { $h[$_.Name] = $_.Value }; return $h }
        function State([string]$Key) { return (Retained)["carkit/ex5/state/$Key"] }
        function Send([string]$Key, [string]$Payload) { [void](Wait-Until { (App).ha.state -eq 'connected' } 60); Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$OpenControl/publish?topic=$([uri]::EscapeDataString("carkit/ex5/cmd/$Key"))&payload=$([uri]::EscapeDataString($Payload))&retain=0" -TimeoutSec 5 | Out-Null }
        function Config([string]$Kind, [string]$Key) { $c = (Retained)["homeassistant/$Kind/carkit_ex5/$Key/config"]; if ($c) { return ($c | ConvertFrom-Json) } else { return $null } }
        function HaLog { return (Sh "content read --uri content://$Pkg.logs/carkit-ha.log") }
        function States { $r = Retained; return (($r.Keys | Where-Object { $_ -match 'state/(climate|rapid|lock|door_lock|windows)' } | Sort-Object | ForEach-Object { "$_=$($r[$_])" }) -join ' ') }
        if (-not (Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60)) { Sh 'svc wifi disable' | Out-Null; Start-Sleep 4; Sh 'svc wifi enable' | Out-Null; [void](Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60) }
        Sh 'su 0 svc bluetooth enable' | Out-Null
        Car-Set 'um=2&climatePower=1&setTemp=19.5&lock=3&trig=1'
        App-Set "--es wifiHome AndroidWifi --ez homeAllowOpenForTest true --es haHost 10.0.2.2 --ei haPort $OpenPort --es haUser carkit --es haPass $HaSecret --ez haOn true"
        Check 'connected to the pretend broker' (Wait-Until { (App).ha.state -eq 'connected' } 120) (Json (App).ha)

        Say ''; Say '-- States'
        Check 'the climate auto at 19.5, Rapid Cooling off, locked, windows closed' (Wait-Until { (State 'climate') -eq 'auto' -and (State 'climate_temperature') -eq '19.5' -and (State 'rapid_cooling') -eq 'OFF' -and (State 'locks') -eq 'OFF' -and (State 'windows') -eq 'OFF' } 60) (States)
        $cl = Config 'climate' 'climate'
        Check 'the climate card: off and auto, 16 to 28 in steps of 0.5' ($cl -and ($cl.modes -join ',') -eq 'off,auto' -and $cl.min_temp -eq 16 -and $cl.max_temp -eq 28 -and $cl.temp_step -eq 0.5) (Json $cl)
        Check 'the door lock and "Close the windows" are not offered: off by default' (-not (Config 'lock' 'door_lock') -and -not (Config 'button' 'close_windows')) ''

        Say ''; Say '-- Commands'
        $n = Count
        Send 'climate' 'off'
        Check 'the climate off' (Wait-Until { (State 'climate') -eq 'off' } 20) (States)
        Send 'climate' 'auto'; Send 'climate_temperature' '22.5'; Send 'rapid_cooling' 'ON'
        Check 'the climate on, 22.5 degrees, Rapid Cooling on' (Wait-Until { (State 'climate') -eq 'auto' -and (State 'climate_temperature') -eq '22.5' -and (State 'rapid_cooling') -eq 'ON' } 30) (States)
        $s = Sets-Since $n; $t = @($s | Where-Object { $_.name -eq 'setTemp' })
        Check 'each written once, with its area' ((Set-Text (Of $s @('climatePower', 'rapidCooling'))) -eq 'climatePower=0 climatePower=1 rapidCooling=1' -and $t.Count -eq 1 -and $t[0].floats[0] -eq 22.5 -and $t[0].areaId -eq 1) (Set-Text $s)
        Send 'rapid_cooling' 'OFF'
        [void](Wait-Until { (State 'rapid_cooling') -eq 'OFF' } 20)
        $n = Count
        Send 'climate_temperature' '35'; Send 'climate' 'heat'; Send 'door_lock' 'UNLOCK'; Send 'close_windows' 'PRESS'
        Start-Sleep 8
        Check '35 degrees, "heat", and the lock and the windows while switched off in Carkit: nothing written' (@(Sets-Since $n | Where-Object { $_.name -notmatch '^recirc|usage|Usage' }).Count -eq 0) (Set-Text (Sets-Since $n))
        App-Set '--es haSensorOn door_lock'; App-Set '--es haSensorOn close_windows'
        Check 'switched on in Carkit: both are offered, the lock reads LOCKED' (Wait-Until { (Config 'lock' 'door_lock') -and (Config 'button' 'close_windows') -and (State 'door_lock') -eq 'LOCKED' } 60) (States)
        $n = Count
        Send 'door_lock' 'UNLOCK'
        Check 'unlock: written 0, reads UNLOCKED' ((Wait-Until { (State 'door_lock') -eq 'UNLOCKED' -and (State 'locks') -eq 'ON' } 20) -and (Set-Text (Of (Sets-Since $n) @('centralLock'))) -eq 'centralLock=0') "$(States) $(Set-Text (Sets-Since $n))"
        Check 'unlocked: Bluetooth is on again' (Wait-Until { Bt } 30) (Json (App).bluetooth)
        Send 'door_lock' 'LOCK'
        Check 'lock: reads LOCKED' (Wait-Until { (State 'door_lock') -eq 'LOCKED' } 20) (States)
        # 0.12.3: the car reports it as its switch inside (LockTrig 3), but nobody is in it: Bluetooth goes off all the same
        Check 'locked through Home Assistant, nobody inside: Bluetooth goes off' (Wait-Until { (App).bluetooth.offByCarkit -eq $true -and -not (Bt) } 30) (Json (App).bluetooth)
        Say ''; Say '-- The climate of a car that is off (0.12.3)'
        Send 'climate' 'off'; Car-Set 'um=1'
        Check 'the car off: the climate reads off' (Wait-Until { (State 'climate') -eq 'off' } 20) (States)
        $n = Count
        Send 'climate_temperature' '21'; Start-Sleep 4
        Check 'a temperature alone does not wake it' (@(Of (Sets-Since $n) @('transmitUsageMode', 'setTemp', 'climatePower')).Count -eq 0) (Set-Text (Sets-Since $n))
        Send 'climate' 'auto'
        Check 'climate on: the car is woken, then 21 degrees and the climate on' (Wait-Until { (State 'climate') -eq 'auto' -and (State 'climate_temperature') -eq '21.0' } 30) (States)
        Check 'usage mode 2 first, each once' ((@(Of (Sets-Since $n) @('transmitUsageMode', 'setTemp', 'climatePower')) | ForEach-Object { $_.name }) -join ' ' -eq 'transmitUsageMode setTemp climatePower') (Set-Text (Sets-Since $n))
        Start-Sleep 10
        Check 'and it stays on, locked and empty' ((State 'climate') -eq 'auto') (Set-Text (Sets-Since $n))
        Send 'climate' 'off'; [void](Wait-Until { (State 'climate') -eq 'off' } 20)
        Car-Set 'windowFL=30&windowRR=100'
        Check 'two windows open: "windows" says so' (Wait-Until { (State 'windows') -eq 'ON' } 20) (States)
        $n = Count
        Send 'close_windows' 'PRESS'
        Check 'the windows close: 0 written to the four side windows' ((Wait-Until { (State 'windows') -eq 'OFF' } 20) -and (Set-Text (Sets-Since $n)) -eq 'windowFL=0 windowFR=0 windowRL=0 windowRR=0') "$(States) $(Set-Text (Sets-Since $n))"
        Drive; Start-Sleep 5; $n = Count
        Send 'door_lock' 'UNLOCK'; Send 'close_windows' 'PRESS'; Start-Sleep 8
        Check 'in D: neither the lock nor the windows' (@(Of (Sets-Since $n) @('centralLock', 'windowFL', 'windowFR', 'windowRL', 'windowRR')).Count -eq 0 -and (HaLog) -match 'REFUSED') (Set-Text (Sets-Since $n))
        Park
        Page 'ha'; $x = Scroll-To 'lose the windows'; Shot 'ha-list'
        Check 'the Home Assistant page lists them' ((Texts $x) -match 'lose the windows') (Texts $x)
        [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-left-ha-bridge.log"), (HaLog), (New-Object Text.UTF8Encoding $false))

        Say ''; Say '-- Recirculation with Rapid Cooling (started with the car''s own button)'
        function Recirc { return (Car).values.recircMode }
        function Rapid([int]$On) { Car-Set "rapidCooling=$On" }
        $n = Count
        Car-Set 'um=2&cabinTemp=34&outsideTemp=29&recircMode=0'; Start-Sleep 7; Rapid 1
        Check 'the cabin hotter than outside: fresh air' (Wait-Until { (Recirc) -eq 3 } 20) (Set-Text (Sets-Since $n))
        Car-Set 'cabinTemp=27'; Start-Sleep 12
        Check 'the sensor 2 degrees under outside: still fresh air (it reads low while cold air blows)' ((Recirc) -eq 3) (Set-Text (Sets-Since $n))
        Car-Set 'cabinTemp=25.9'
        Check '3 degrees under: recirculated' (Wait-Until { (Recirc) -eq 1 } 20) (Set-Text (Sets-Since $n))
        Car-Set 'cabinTemp=31'; Start-Sleep 12
        Check 'the reading jumps up: stays recirculated to the end' ((Recirc) -eq 1) (Set-Text (Sets-Since $n))
        Rapid 0
        Check 'the end: put back to automatic' (Wait-Until { (Recirc) -eq 0 } 20) (Set-Text (Sets-Since $n))
        $o = Of (Sets-Since $n) $ComfortNames
        Check 'nothing else was written: 3, 1, 0' ((Set-Text $o) -eq 'recircMode=3 recircMode=1 recircMode=0') (Set-Text $o)
        $n = Count
        Car-Set 'cabinTemp=26&outsideTemp=29'; Rapid 1
        Check 'the cabin cooler than outside from the start: recirculated at once' (Wait-Until { (Recirc) -eq 1 } 20) (Set-Text (Sets-Since $n))
        Car-Set 'recircMode=3'; Start-Sleep 8; Rapid 0; Start-Sleep 8
        Check 'changed by hand meanwhile: left alone' ((Recirc) -eq 3 -and (Set-Text (Of (Sets-Since $n) @('recircMode'))) -eq 'recircMode=1') (Set-Text (Sets-Since $n))
        Page 'comfort'; $x = Scroll-To 'ecirculat'; Shot 'recirculation'
        Check 'the row is on the Comfort page' ((Texts $x) -match 'ecirculat') (Texts $x)
    }
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-left-$Part.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-left-$Part.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
