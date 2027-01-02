#requires -Version 5.1
<#
.SYNOPSIS
  0.11.7: what the Android Auto page says about the phone while the car's Bluetooth is off, and with it on again, on a
  throwaway Android 11 emulator (its Bluetooth can be switched, but has no paired phone).
.DESCRIPTION
    .\tests\emulator-phone-0117.ps1 -Apk <carkit apk> -CustomProfiles <its APK> [-Older <an earlier carkit apk>]
  With -Older the wrong text is shown first (0.11.6: "is not paired with the car any more"). Pictures in docs-shots\<version>.
  What the page says about a paired phone is in the desk test AaPhoneTextTest.
#>
param(
    [string]$Apk,
    [string]$CustomProfiles, # the APK of Custom Profiles
    [string]$Older,          # an earlier Carkit, to see the mistake
    [int]$EmuPort,
    [int]$AdbPort,
    [int]$VhalPort,
    [switch]$Stay,           # wait at the end until dist\stay.txt is gone (to look at the pages by hand)
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$slot = 7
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
$run = Join-Path $base ("ph-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = "carkit_ph_api30"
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
    $file = Join-Path $dir "phone-$Name.png"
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
Say "Carkit, the phone with Bluetooth off (0.11.7), emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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

    $Su = '/system/xbin/su'; $Cp = 'com.yahooeu2k.ex5.profilesu'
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
    function Top([string]$Section) { Sh "am force-stop $Pkg" | Out-Null; Page $Section; [void](Wait-Until { (App).connected -eq $true } 60); Start-Sleep 2 }
    function Install([string]$File) {
        $r = Adb install -r -g $File
        Check "$(Split-Path -Leaf $File) installs" ($r -match 'Success') ($r -replace '\s+', ' ')
        foreach ($p in 'DUMP', 'PACKAGE_USAGE_STATS', 'WRITE_SECURE_SETTINGS') { Sh "pm grant $Pkg android.permission.$p" | Out-Null }
        Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --ez acceptForTest true --es adbMode always" | Out-Null
        [void](Wait-Until { (App).service -eq $true } 20)
        Sh "am broadcast -a dev.ex5.carkit.look.TEST -p $Pkg --es adb 10.0.2.2:$($EmuPort + 1) --es gear P" | Out-Null
    }
    function PhoneText([string]$Shot) { Top 'aa'; if ($script:Profiles) { [void](Wait-Until { (App).aa.phoneByProfile -eq $true -and (App).profiles.readable -eq $true } 60) }; Start-Sleep 3; $t = Texts (Screen-Text); Shot $Shot; return $t }
    $Profiles = $false
    $Off = [regex]::Escape("Bluetooth is off, so Carkit can't see your phone now")
    function Bluetooth([bool]$On) {
        Sh "su 0 svc bluetooth $(if ($On) { 'enable' } else { 'disable' })" | Out-Null
        $ok = Wait-Until { ((Sh 'dumpsys bluetooth_manager') -match '(?m)^\s*enabled: true') -eq $On } 20
        Check "Bluetooth is $(if ($On) { 'on' } else { 'off' })" $ok ''
        Start-Sleep 4
    }
    Bluetooth $false
    if ($Older) {
        Say ''; Say '-- The earlier version, Bluetooth off'
        Install $Older
        Check 'it says there is no phone yet' ((PhoneText 'older-plain') -match 'None yet: connect it once') ''
    }
    Say ''; Say '-- Without driver profiles'
    Install $Apk
    $t = PhoneText 'plain'
    Check 'the page says that Bluetooth is off, not that there is no phone yet' ($t -match $Off -and $t -notmatch 'None yet') $t
    Bluetooth $true
    $t = Texts (Screen-Text)
    Check 'Bluetooth on while the page is open: no phone yet' ($t -match 'None yet: connect it once' -and $t -notmatch $Off) $t
    Bluetooth $false
    $t = Texts (Screen-Text)
    Check 'and off again: Bluetooth is off' ($t -match $Off -and $t -notmatch 'None yet') $t

    Say ''; Say '-- With driver profiles in Custom Profiles'
    $r = Adb install -r -g $CustomProfiles
    Check 'Custom Profiles installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    $Two = @{ profile_scope_version = 1; driver_profiles_enabled = $true; profile_enabled_1 = $true; profile_name_0 = 'Anna'; profile_name_1 = 'Ben'; profile_selected = 0; p0_profile_bluetooth_phone = 'AA:BB:CC:DD:EE:01' }
    Cp-Write $Two
    $Profiles = $true
    $t = PhoneText 'anna-off'
    Check 'a driver with a phone, Bluetooth off: only that' ($t -match $Off -and $t -notmatch 'not paired') "$t $(Json (App).aa)"
    Check 'the status says so too' ((App).aa.bluetoothOn -eq $false) (Json (App).aa)
    Bluetooth $true
    $t = Texts (Screen-Text)
    Shot 'anna-on'
    Check 'Bluetooth on: a phone that really is not paired is still told' ($t -match 'set for Anna in Custom Profiles is not paired with the car any more') $t
    Bluetooth $false
    $Two.profile_selected = 1; Cp-Write $Two
    [void](Wait-Until { (App).aa.phone -eq '' } 30)
    $t = PhoneText 'ben-off'
    Check 'a driver without a phone: that none is set' ($t -match 'No phone is set for Ben') $t
    if ($Older) {
        $Two.profile_selected = 0; Cp-Write $Two
        Sh "pm uninstall $Pkg" | Out-Null
        Install $Older
        $t = PhoneText 'older-anna'
        Check 'the earlier version, Bluetooth off: "not paired any more" (the mistake)' ($t -match 'is not paired with the car any more') $t
    }
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-phone.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-phone.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
