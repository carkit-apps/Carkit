#requires -Version 5.1
<#
.SYNOPSIS
  0.6.4: "Wi-Fi on while charging at home" never gives up while plugged in at home, and waits longer after each
  switch-off in a row (3 s, 30 s, 2 min, 5 min, then every 5 min). On a throwaway Android 11 emulator against a pretend
  car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-wifi-064.ps1                  (after .\build.ps1; about 30 minutes)
    .\tests\emulator-wifi-064.ps1 -KeepAwakeOnly   (0.8.5: skips the back-off; keep-awake is tests\emulator-awake-085.ps1)

  The car's side is played the way its power service works (CarPowerCustomService): at a change of the display's power state it switches Wi-Fi off, but only when Wi-Fi is on then. Here
  that is "svc wifi disable" from the shell, only when Wi-Fi is on. The emulator's network "AndroidWifi" is home
  (open, so homeAllowOpenForTest is set, as in tests\emulator.ps1).

  What it checks: plugged in at home, Wi-Fi switched off six times in a row (0.6.0 gave up at the sixth) is switched
  on again each time, not before its wait (3 s, 30 s, 2 min, 5 min, 5 min, 5 min) and soon after it, and reconnects;
  the log names the wait; the status has the next wait; a display change while Wi-Fi is off changes nothing;
  unplugged during a wait, Wi-Fi is left off (the car's own behaviour); no crash.
  0.8.0's "Keep the car awake at home" checks moved to tests\emulator-awake-085.ps1 in 0.8.5 (it no longer uses Parking
  Comfort).
  What it cannot check: the real car's display changes and its power service.

  The report goes to dist\carkit-<version>.emulator-wifi.txt (with .log). Its own emulator (console port 5594), adb
  server (5057) and pretend car (40034/40035); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5594,
    [int]$AdbPort = 5057,
    [int]$VhalPort = 40034,
    [switch]$KeepAwakeOnly,     # 0.8.5: skips the 25-minute back-off (keep-awake moved to tests\emulator-awake-085.ps1)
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
$run = Join-Path $base ('wf-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_wf_api30'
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
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; wifi = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function WifiOn {
    $s = Sh 'cmd wifi status'
    if ($s -match 'Wifi is (enabled|disabled)') { return ($Matches[1] -eq 'enabled') }
    return ((Sh 'settings get global wifi_on').Trim() -eq '1')
}
function OnHome { return ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') }
function SwitchOns { return @((AppLog) -split "`n" | Where-Object { $_ -match 'Wi-Fi switched on again \(' }).Count }
# The car's power service at a change of the display's power state: Wi-Fi off, but only if it is on.
function Display-Change { if (WifiOn) { Sh 'svc wifi disable' | Out-Null; return $true }; return $false }

$fakes = @()
function Start-Vhal {
    $script:vhal = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\vhal.txt" -RedirectStandardError "$run\vhal-err.txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort")
    $script:fakes += $script:vhal
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend car did not start' }
}

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Wi-Fi at home (0.6.4 back-off) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator"
    Say "car     tests\fake_vhal.py through adb reverse; home Wi-Fi = the emulator's ""AndroidWifi"""
    Say ''
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    [void](Wait-Until { OnHome } 90)
    # (a fresh emulator saw AndroidWifi in its scan but did not join it by itself; join it as the image would)
    if (-not (OnHome)) { Sh 'svc wifi enable' | Out-Null; Sh 'cmd wifi connect-network AndroidWifi open' | Out-Null; [void](Wait-Until { OnHome } 120) }

    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section wifi" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    Check 'the app runs and is connected to the pretend car' $ok ''
    App-Set '--ez wifiOn true --es wifiHome AndroidWifi --ez homeAllowOpenForTest true'
    Sh 'input keyevent KEYCODE_HOME' | Out-Null
    Car-Set 'plug=18&chargeState=2&soc=70&powerKw=7.0&currentA=30.4'
    $ok = Wait-Until { (App).wifi.holding -eq $true } 60
    $a = App
    Check 'plugged in at home: Wi-Fi held (Wi-Fi lock and wake lock)' ($ok -and $a.wifi.state -eq 'home' -and $a.wifi.wifiLock -and $a.wifi.wakeLock) "$($a.wifi | ConvertTo-Json -Compress)"

    # 0.8.0's "Keep the car awake at home" part (Parking Comfort) is gone: 0.8.5 holds by the usage-mode request, tested
    # by tests\emulator-awake-085.ps1. -KeepAwakeOnly is kept for old command lines: it now runs only the start above.

    if (-not $KeepAwakeOnly) {

    Say ''
    Say '-- The car switches Wi-Fi off ten times in a row (six display changes; 0.6.0 gave up at the sixth)'
    # 0.6.5: the waits are 1, 2, 3, 5, 10, 15, 30 s, 2 min, 5 min, then every 5 min (WifiRules.REENABLE_BACKOFF_MS)
    $waits = @(1, 2, 3, 5, 10, 15, 30, 120, 300, 300)
    for ($i = 0; $i -lt $waits.Count; $i++) {
        $w = $waits[$i]
        [void](Wait-Until { OnHome } 60)
        $before = SwitchOns
        $t0 = [Diagnostics.Stopwatch]::StartNew()
        $did = Display-Change
        [void](Wait-Until { -not (WifiOn) } 15)
        $planned = if ($w -ge 30) { Start-Sleep 2; (App).wifi.nextReenableMs } else { $w * 1000 }   # (3 s: too short to read in time)
        # a second display change while Wi-Fi is off: the car does nothing then (Wi-Fi is not on)
        $second = if ($w -ge 30) { Start-Sleep 5; Display-Change } else { $false }
        $early = $false
        if ($w -ge 30) {
            while ($t0.Elapsed.TotalSeconds -lt ($w - 6)) { if (WifiOn) { $early = $true; break }; Start-Sleep 3 }
        }
        $ok = Wait-Until { (WifiOn) -and (SwitchOns) -gt $before } ($w + 40 - [int]$t0.Elapsed.TotalSeconds)
        $at = [int]$t0.Elapsed.TotalSeconds
        $back = Wait-Until { OnHome } 60
        $lg = AppLog
        $waitText = if ($w -lt 60) { "$w s" } else { "$($w / 60) min" }
        Check ("switch-off {0}: switched on again after {1} s (planned {2}: not before, and soon after), reconnected to the home Wi-Fi" -f ($i + 1), $at, $waitText) `
            ($did -and $ok -and -not $early -and $at -ge ($w - 1) -and $at -le ($w + 40) -and $back -and $planned -eq ($w * 1000) -and -not $second -and $lg -match ('switching it on again in ' + [regex]::Escape($waitText)) -and $lg -match ('Wi-Fi switched on again \(' + ($i + 1) + ' in a row\)')) `
            "did $did, ok $ok, early $early, at $at s, back $back, planned $planned ms, second change acted $second"
    }
    $a = App
    $lg = AppLog
    Check "after $($waits.Count): still held, never given up, reenables = $($waits.Count)" ($a.wifi.holding -and $a.wifi.state -eq 'home' -and $a.wifi.reenables -eq $waits.Count -and $lg -notmatch 'left off now') "$($a.wifi | ConvertTo-Json -Compress)"

    Say ''
    Say '-- Unplugged during the wait: Wi-Fi left off (the car''s own behaviour)'
    [void](Wait-Until { OnHome } 60)
    $before = SwitchOns
    [void](Display-Change)
    Start-Sleep 5
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'
    $ok = Wait-Until { (App).wifi.holding -eq $false } 40
    Start-Sleep 300
    $a = App
    Check 'unplugged: the Wi-Fi lock and wake lock let go, and Wi-Fi is not switched on again 5 min later' ($ok -and -not (WifiOn) -and (SwitchOns) -eq $before -and -not $a.wifi.wakeLock -and $a.wifi.nextReenableMs -eq 0) "$($a.wifi | ConvertTo-Json -Compress)"
    }

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-wifi.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-wifi.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
