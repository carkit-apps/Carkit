#requires -Version 5.1
<#
.SYNOPSIS
  0.8.4: screenshots of the pages this release changes, by day and by night, on a throwaway Android 11 emulator
  (2560 x 1600, 160 dpi, as the car) against a pretend car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-shots-084.ps1        (after .\build.ps1; about 6 minutes)

  Takes: the Charging page while charging (charge state 2); the Charging page plugged in but not charging (charge
  state 0 with the old 1.6 kW / 7.3 A / 229 V kept); the Home Wi-Fi page's "Keep the car awake at home"
  card (switched on for the picture: its "While plugged in" hint). Each by day and by night. Checks the texts on the
  screen (uiautomator) and the status. Writes dist\carkit-<version>.shot-<name>-<day|night>.png and
  dist\carkit-<version>.emulator-shots.txt. Its own emulator (console port 5652), adb server (5087) and pretend car
  (40098/40099); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5652,
    [int]$AdbPort = 5087,
    [int]$VhalPort = 40098,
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
$python = (& py -3 -I -c 'import sys; print(sys.executable)').Trim()
foreach ($p in $VhalPort, $ControlPort, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('sh-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_sh_api30'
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
    if (-not $m.Success) { return [pscustomobject]@{ service = $false } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Screen-Text {
    foreach ($try in 1..10) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy') { return $x }
        Start-Sleep 2
    }
    return $x
}
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text="([^"]+)"') | ForEach-Object { $_.Groups[1].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&') }
function Page([string]$Section) {
    Sh "am start -W -n $Pkg/.MainActivity --es section $Section" | Out-Null
    Start-Sleep 3
}
function Night([bool]$On) {
    Sh "cmd uimode night $(if ($On) { 'yes' } else { 'no' })" | Out-Null
    Start-Sleep 4
}
# Swipes down the page until the text is on the screen (8 swipes at most); the page's texts then.
function Scroll-To([string]$Like) {
    foreach ($try in 1..8) {
        $x = Screen-Text
        if ((Texts $x) -like "*$Like*") { return $x }
        Sh 'input swipe 1500 1300 1500 700 600' | Out-Null
        Start-Sleep 1
    }
    return (Screen-Text)
}
# Taps the middle of the first element whose text is exactly this (from a screen dump); whether one was found.
function Tap-Text([string]$X, [string]$Text) {
    $m = [regex]::Match($X, 'text="' + [regex]::Escape($Text) + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $false }
    $x = ([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2; $y = ([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2
    Sh "input tap $x $y" | Out-Null
    Start-Sleep 2
    return $true
}
$shots = @()
function Shot([string]$Name) {
    $file = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.shot-$Name.png")
    Sh 'screencap -p /data/local/tmp/sc.png' | Out-Null
    Adb pull /data/local/tmp/sc.png $file | Out-Null
    Sh 'rm -f /data/local/tmp/sc.png' | Out-Null
    $script:shots += $file
    Say "        shot $file"
    return $file
}

$fakes = @()
$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit 0.8.4 screenshots, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    # (uiautomator dumps only an idle screen; the charging animation never lets it idle)
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Page 'charge'
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check 'the app runs and is connected to the pretend car' $ok ''
    Night $false

    Say ''
    Say '-- The Charging page while charging (charge state 2, 7.0 kW)'
    Car-Set 'plug=18&chargeState=2&soc=72&powerKw=7.0&currentA=30.4&voltage=230&acSwitch=1'
    $ok = Wait-Until { $a = App; $a.charging -eq $true -and $a.chargingFrom -eq 'charge state' } 20
    Page 'charge'
    [void](Wait-Until { (Texts (Screen-Text)) -match 'Charging at 7\.0' } 20)
    $t = Texts (Screen-Text)
    $a = App
    if ($t) {
        Check 'charging: "Charging" by the charge state; the page says "Charging at 7.0 kW"' ($ok -and $t -match 'Charging at 7\.0') "charging $($a.charging), from $($a.chargingFrom); screen: $t"
    } else {
        # (uiautomator dumps only an idle screen, and the page's charging figures change every second)
        Check 'charging: "Charging" by the charge state (the screen''s text could not be read while charging: see the picture)' ($ok -and $a.charging -and $a.chargingFrom -eq 'charge state') "charging $($a.charging), from $($a.chargingFrom)"
    }
    [void](Shot 'charging-day')
    Night $true; Page 'charge'
    [void](Shot 'charging-night')
    Night $false

    Say ''
    Say '-- The Charging page plugged in, not charging: charge state 0 with the old 1.6 kW / 7.3 A / 229 V kept'
    Car-Set 'chargeState=0&powerKw=1.6&currentA=7.3&voltage=229'
    $ok = Wait-Until { $a = App; $a.charging -eq $false -and $a.plugged -eq $true -and $a.chargeState -eq 0 } 20
    $a = App
    Page 'charge'
    $t = Texts (Screen-Text)
    Check 'plugged in, state 0, stale 1.6 kW: not charging ("Not charging", no "Charging at"); state plugged-idle' ($ok -and $a.state -eq 'plugged-idle' -and $t -match 'Not charging' -and $t -notmatch 'Charging at') "state $($a.state), charging $($a.charging); $t"
    [void](Shot 'plugged-stopped-day')
    $x = Scroll-To 'Technical details'
    [void](Tap-Text $x 'Technical details')
    $x = Scroll-To 'charge state 0'
    $t2 = Texts $x
    Check 'the "Now:" line names the charge state: "charge state 0 (not charging)"' ($t2 -match 'charge state 0 \(not charging\)') $t2
    [void](Shot 'plugged-stopped-now-line-day')
    Night $true; Page 'charge'
    [void](Shot 'plugged-stopped-night')
    Night $false

    Say ''
    Say '-- The Home Wi-Fi page: "Keep the car awake at home" (switched on for the picture: its "While plugged in" hint)'
    App-Set '--ez awakeOn true --es awakeMode plugged'
    Page 'wifi'
    $x = Scroll-To 'about 2 minutes after charging stops'
    $t = Texts $x
    Check 'the hint: "about 2 minutes after charging stops" and "A car that woke up only to charge is not held yet"; no "11 minutes"' `
        ($t -match 'switches off about 2 minutes after charging stops\. A car that woke up only to charge is not held yet\.' -and $t -notmatch '11 minutes') $t
    Check 'the card still carries "Not tested yet"' ($t -match 'Not tested yet') $t
    [void](Shot 'keep-awake-day')
    Night $true; Page 'wifi'
    [void](Scroll-To 'about 2 minutes after charging stops')
    [void](Shot 'keep-awake-night')
    Night $false
    App-Set '--ez awakeOn false'

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
}
finally {
    foreach ($p in $fakes) { if ($p -and -not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-shots.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
