#requires -Version 5.1
<#
.SYNOPSIS
  0.7.2: the battery capacity from the car's own figures and the daily battery health record,
  on a throwaway Android 11 emulator against a pretend car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-battery.ps1 [-Apk dist\carkit-0.7.1-battery.apk] [-OldApk dist\carkit-0.7.1.apk]
    (about 6 minutes)

  What it checks:
    - the update from 0.7.1 with "Usable battery capacity" set to 58.0 kWh: the old "packKwh" preference is gone, the
      log says so once, nothing else of the charge settings changed;
    - with no record yet the capacity in use is the car's energy / level now ("live"), shown read-only on the Charging
      page as "Battery capacity (estimated by the car)", with "Nothing recorded yet";
    - a charge from 85 % that the limit stops at 98 %: exactly one entry, taken at the end of the charge (level 98,
      energy and capacity as the car sent them, outside temperature and odometer), in battery-health.csv (read over
      the log provider) and the status; the capacity in use is now the record's;
    - a second charge to 96 % the same day: no second entry; a charge that ends below 90 %: none either;
    - the record survives a restart of the app;
    - no crash. A picture of the Charging page goes beside the report.
  What it cannot check: the real car (its figures in other seasons, whether the head unit is awake at the end of
  each charge), Home Assistant (the entity is covered by the desk test BridgeTest).

  Its own emulator (console 5694), adb server (5163) and pretend car (40074/40075); nothing real is contacted.
#>
param(
    [string]$Apk,
    [string]$OldApk,
    [int]$EmuPort = 5694,
    [int]$AdbPort = 5163,
    [int]$VhalPort = 40074,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1

if (-not $Apk) {
    $Apk = (Get-ChildItem -LiteralPath (Join-Path $Root 'dist') -Filter 'carkit-*.apk' | Where-Object { $_.Name -notmatch '^carkit-0\.7\.1\.apk$' } | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
    if (-not $Apk) { throw 'No dist\carkit-*.apk: run .\build.ps1 first.' }
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path
if (-not $OldApk) { $OldApk = Join-Path $Root 'dist\carkit-0.7.1.apk' }
$mainSdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools\adb.exe')) } | Select-Object -First 1
$SdkRoot = @('D:\Android\sdk-extra', $mainSdk) | Where-Object { Test-Path (Join-Path $_ $Image) } | Select-Object -First 1
if (-not $SdkRoot) { throw "No SDK folder with $Image found." }
$emulator = @((Join-Path $SdkRoot 'emulator\emulator.exe'), (Join-Path $mainSdk 'emulator\emulator.exe')) | Where-Object { Test-Path $_ } | Select-Object -First 1
$adb = Join-Path $mainSdk 'platform-tools\adb.exe'
if (-not (Test-Path "$SdkRoot\platform-tools")) { cmd /c mklink /J "$SdkRoot\platform-tools" "$mainSdk\platform-tools" | Out-Null }
$python = (& py -3 -I -c 'import sys; print(sys.executable)').Trim()
foreach ($p in $VhalPort, $ControlPort, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if ($p -in 5566, 5046, 5041, 5562) { throw "port $p is reserved for other work" }
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('bat-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_bat_api30'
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
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) { try { if (& $Condition) { return $true } } catch { }; Start-Sleep -Milliseconds 700 }
    try { return [bool](& $Condition) } catch { return $false }
}
function App {
    $o = Sh "am broadcast -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; connected = $false; batteryHealth = [pscustomobject]@{ entries = -1; last = @() } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function App-Set([string]$Extras) { Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5 }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function HealthCsv { return (Sh "content read --uri content://$Pkg.logs/battery-health.csv 2>&1") }
function Prefs([string]$File) { return (Sh "cat /data/data/$Pkg/shared_prefs/$File.xml") }
function Screen-Text {
    foreach ($try in 1..4) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy') { return $x }
        Start-Sleep 2
    }
    return $x
}
# the car's own relation of energy to level: 0.555 kWh per % + 1.7 kWh
function Wh([double]$Soc) { return [math]::Round((0.555 * $Soc + 1.7) * 1000) }
function Level([double]$Soc) { Car-Set ("soc=$Soc&batteryWh=$(Wh $Soc)") }

$fakes = @()
function Start-Fake([string[]]$ArgList, [string]$Name) {
    $p = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\$Name.txt" -RedirectStandardError "$run\$Name-err.txt" -ArgumentList $ArgList
    $script:fakes += $p
    return $p
}

$aapt = Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe'
$badging = (& $aapt dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
$stem = [IO.Path]::GetFileNameWithoutExtension($Apk)
Say "Carkit battery capacity and health record, emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"
$haveOld = Test-Path -LiteralPath $OldApk
Say "old     $(if ($haveOld) { "$OldApk (the update is checked)" } else { "none at ${OldApk}: the update from 0.7.1 is NOT checked" })"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    $vhal = Start-Fake @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort") 'vhal'
    if (-not (Wait-Until { [void](Car); $true } 20)) { throw 'the pretend car did not start' }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 8) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, screen $((Sh 'wm size').Trim() -replace 'Physical size: ', '')"
    Say "car     tests\fake_vhal.py through adb reverse (parked at 80 %, not plugged in, outside 25 C, odometer 3132 km)"
    Say ''
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    [void](Adb root); Start-Sleep 3; [void](Adb wait-for-device)
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null

    Say '-- The update from 0.7.1'
    if ($haveOld) {
        $r = Adb install -g $OldApk
        Check '0.7.1 installs' ($r -match 'Success') ($r -replace '\s+', ' ')
        App-Set '--es adbMode always --ef packKwh 58.0 --ei limit 98'
        Sh "am start -W -n $Pkg/.MainActivity" | Out-Null
        $ok = Wait-Until { (App).connected -eq $true } 45
        $a = App
        Check '0.7.1 runs with "Usable battery capacity" set to 58.0 kWh (packKwh in its preferences)' ($ok -and $a.packKwh -eq 58 -and (Prefs 'charge') -match 'name="packKwh" value="58.0"') "packKwh $($a.packKwh)"
        $before = Prefs 'charge'
    }
    Sh 'logcat -b crash -c' | Out-Null
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the new APK installs (over 0.7.1 when there is one)' ($r -match 'Success') ($r -replace '\s+', ' ')
    if (-not $haveOld) { App-Set '--es adbMode always' }
    Sh "am start -W -n $Pkg/.MainActivity --es section charge" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    $a = App
    $prefs = Prefs 'charge'
    if ($haveOld) {
        Check 'after the update the old "packKwh" preference is gone, and the log says so once' `
            ($ok -and $prefs -notmatch 'packKwh' -and ([regex]::Matches((AppLog), 'the old "Usable battery capacity" setting \(58\.00 kWh\) is removed')).Count -eq 1) ($prefs -replace '\s+', ' ')
        $keepKeys = 'limitPct|sendStop|baselineAt|fullEveryDays|enabled'
        $same = $true
        foreach ($l in ($before -split "`n" | Where-Object { $_ -match "name=`"($keepKeys)`"" })) { if ($prefs -notmatch [regex]::Escape($l.Trim())) { $same = $false } }
        Check 'the other charge settings are unchanged (limit, test mode, dates)' $same ($prefs -replace '\s+', ' ')
    }
    Check 'the status has no packKwh, but capacityKwh from the car now: 48.176 kWh at 80 % = 60.22 kWh ("live"); no record yet' `
        ($ok -and $null -eq $a.packKwh -and $a.capacityFrom -eq 'live' -and [math]::Abs($a.capacityKwh - 60.22) -lt 0.02 -and $a.batteryHealth.entries -eq 0) `
        "capacity $($a.capacityKwh) $($a.capacityFrom), entries $($a.batteryHealth.entries)"
    Sh 'input swipe 1500 1300 1500 200 600' | Out-Null; Start-Sleep 2
    Sh 'input swipe 1500 1300 1500 200 600' | Out-Null; Start-Sleep 2
    $ui = Screen-Text
    Check 'the Charging page shows "Battery capacity (estimated by the car)" 60.2 kWh read-only (no field, no Save, no "Use") and "Nothing recorded yet"' `
        ($ui -match 'text="Battery capacity \(estimated by the car\)"' -and $ui -match "text=`"60\.2.{1,3}kWh`"" -and $ui -match 'Nothing recorded yet' -and $ui -notmatch 'class="android.widget.EditText"' -and $ui -notmatch 'text="Use"' -and $ui -notmatch 'Usable battery capacity') ''
    Check 'the record file does not exist yet' ((HealthCsv) -match 'does not exist|FileNotFound|No such') (HealthCsv)

    Say ''
    Say '-- A charge from 85 % that the limit stops at 98 %'
    Level 85
    Car-Set 'plug=18&chargeState=2&powerKw=7.0&currentA=30.4'
    Start-Sleep 6
    foreach ($s in 88, 90, 92.4, 94.6, 96.2, 97.5) { Level $s; Start-Sleep 2 }
    $a = App
    Check 'while charging nothing is recorded yet' ($a.charging -eq $true -and $a.batteryHealth.entries -eq 0) "charging $($a.charging), entries $($a.batteryHealth.entries)"
    Level 98
    $ok = Wait-Until { (App).batteryHealth.entries -eq 1 } 40
    $a = App
    $row = if ($a.batteryHealth.last.Count) { $a.batteryHealth.last[-1] } else { '' }
    $today = (Sh 'date +%Y-%m-%d').Trim()
    $cap = [math]::Round((Wh 98) / 1000 / 0.98, 2)
    Check "the stop at 98 % ends the charge: one entry, today, at 98.0 %, energy $((Wh 98) / 1000) kWh, capacity $cap kWh, 25 C, 3132 km" `
        ($ok -and $a.state -eq 'stopped' -and $row -match "^$today,\d\d:\d\d,98\.0,$([regex]::Escape(((Wh 98) / 1000).ToString('0.00', [Globalization.CultureInfo]::InvariantCulture))),$([regex]::Escape($cap.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture))),25\.0,3132$") `
        "state $($a.state), row '$row'"
    $csv = HealthCsv
    Check 'battery-health.csv (over the log provider) has the header and that one line' `
        ($csv -match '^date,time,soc_pct,energy_kwh,capacity_kwh,outside_c,odometer_km' -and ([regex]::Matches($csv, "(?m)^\d{4}-")).Count -eq 1 -and $csv.Contains($row)) ($csv -replace "`n", ' / ')
    Check 'the capacity in use is now the record''s; the log has the entry' ($a.capacityFrom -eq 'record' -and [math]::Abs($a.capacityKwh - $cap) -lt 0.011 -and (AppLog) -match 'battery health: recorded') "capacity $($a.capacityKwh) $($a.capacityFrom)"

    Say ''
    Say '-- The same day again'
    Car-Set 'plug=10&chargeState=0&powerKw=0&currentA=0'; Start-Sleep 4
    Level 91; Car-Set 'plug=18&chargeState=2&powerKw=7.0&currentA=30.4'; Start-Sleep 5
    Level 93; Start-Sleep 2; Level 96; Start-Sleep 3
    Car-Set 'powerKw=0&currentA=0&chargeState=0'; Start-Sleep 6
    Check 'a second charge to 96 % the same day: still one entry' ((App).batteryHealth.entries -eq 1) "entries $((App).batteryHealth.entries)"
    Car-Set 'plug=10'; Start-Sleep 3
    Level 60; Car-Set 'plug=18&chargeState=2&powerKw=7.0&currentA=30.4'; Start-Sleep 5
    Level 75; Start-Sleep 2; Level 89; Start-Sleep 2
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'; Start-Sleep 5
    Check 'a charge that ends at 89 %: no entry either' ((App).batteryHealth.entries -eq 1) "entries $((App).batteryHealth.entries)"

    Say ''
    Say '-- After a restart of the app'
    Sh "am force-stop $Pkg" | Out-Null; Start-Sleep 1
    Sh "am start -W -n $Pkg/.MainActivity --es section charge" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 45
    $a = App
    Check 'the record is still there and in use' ($ok -and $a.batteryHealth.entries -eq 1 -and $a.capacityFrom -eq 'record' -and (AppLog) -match 'battery health record: 1 entry: ') "entries $($a.batteryHealth.entries), from $($a.capacityFrom)"
    Sh 'input swipe 1500 1300 1500 200 600' | Out-Null; Start-Sleep 2
    Sh 'input swipe 1500 1300 1500 200 600' | Out-Null; Start-Sleep 2
    $ui = Screen-Text
    $shown = $cap.ToString('0.0', [Globalization.CultureInfo]::InvariantCulture)
    Check "the Charging page shows $shown kWh measured today at 98 %, the first entry and its line" `
        ($ui -match "text=`"$([regex]::Escape($shown)).{1,3}kWh`"" -and $ui -match 'measured \d+ \w+ at 98' -and $ui -match 'First entry' -and $ui -match 'text="at 98.{1,3}%"') ''
    $shot = Join-Path (Split-Path -Parent $Apk) "$stem.emulator-battery.png"
    Sh 'screencap -p /data/local/tmp/s.png' | Out-Null
    Adb pull /data/local/tmp/s.png $shot | Out-Null
    Say "picture $shot"

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText((Join-Path (Split-Path -Parent $Apk) "$stem.emulator-battery.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = Join-Path (Split-Path -Parent $Apk) "$stem.emulator-battery.txt"
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
