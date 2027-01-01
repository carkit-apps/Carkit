#requires -Version 5.1
<#
.SYNOPSIS
  0.7.1's one-time settings changes, on a throwaway Android 11 emulator (console 5670, own adb server 5153): Carkit
  0.7.0 with settings the way a car could have them, updated in place to 0.7.1.

      .\tests\emulator-upgrade-071.ps1        (about 4 minutes; writes dist\carkit-0.7.1.emulator-upgrade.txt)

  Checked after the update: "New trip each time you drive" switched on in 0.7.0 is off (0.6.9's rulesVersion: its
  meaning changed to the flip, and 0.7.0 still wrote TRIP_FUNC_RESET); the Loudspeaker's volume saved at 150 % goes to
  the new default 300 % once (volumeMax068); the Wi-Fi settings, the home name, the test mode and the door choice stay;
  "Repair a stuck Wi-Fi connection" is on (its default); no crash. The image is google_apis, so adb root reads the
  app's files. Only the emulator and the processes this script started are stopped.
#>
param(
    [string]$OldApk = (Join-Path (Split-Path -Parent $PSScriptRoot) 'dist\carkit-0.7.0.apk'),
    [string]$NewApk = (Join-Path (Split-Path -Parent $PSScriptRoot) 'dist\carkit-0.7.1.apk'),
    [string]$SdkRoot = 'D:\Android\sdk-extra',
    [int]$EmuPort = 5670,
    [int]$AdbPort = 5153,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
foreach ($p in @($EmuPort, ($EmuPort + 1), $AdbPort)) {
    if ($p -in 5566, 5046, 5041, 5562) { throw "port $p is reserved for other work" }
    if (Get-NetTCPConnection -LocalPort $p -ErrorAction SilentlyContinue | Where-Object State -ne TimeWait) { throw "TCP port $p is in use" }
}
$emulator = Join-Path $SdkRoot 'emulator\emulator.exe'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-upgrade-emu' } else { Join-Path $env:TEMP 'carkit-upgrade-emu' }
$run = Join-Path $base ([guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_upgrade'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=3072', 'disk.dataPartition.size=3G',
  'hw.lcd.width=2560', 'hw.lcd.height=1600', 'hw.lcd.density=160', "image.sysdir.1=$Image\", 'tag.id=google_apis', 'target=android-30') |
    Set-Content -Encoding ascii "$avdHome\$avd.avd\config.ini"
$serial = "emulator-$EmuPort"
$env:ANDROID_ADB_SERVER_PORT = "$AdbPort"; $env:ADB_MDNS_AUTO_CONNECT = '0'
$env:ANDROID_SDK_ROOT = $SdkRoot; $env:ANDROID_AVD_HOME = $avdHome; $env:ANDROID_TMP = "$run\tmp"
$lines = New-Object System.Collections.Generic.List[string]
function Say([string]$t) { Write-Host $t; $lines.Add($t) }
$failed = 0
function Check([string]$Name, [bool]$Ok, [string]$Detail = '') {
    if (-not $Ok) { $script:failed++ }
    Say ("{0}  {1}{2}" -f $(if ($Ok) { 'PASS' } else { 'FAIL' }), $Name, $(if ($Detail -and -not $Ok) { "`n      $Detail" } else { '' }))
}
function Adb { $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $o = & $adb -s $serial @args 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old }
    return ($o -join "`n") }
function Wait-Until([scriptblock]$Cond, [int]$Seconds) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) { try { if (& $Cond) { return $true } } catch { }; Start-Sleep 2 }
    return $false
}
function Prefs([string]$File) { return Adb shell "cat /data/data/$Pkg/shared_prefs/$File.xml" }
function Set-App([string]$Extras) { Adb shell "am broadcast --include-stopped-packages -n $Receiver -a dev.ex5.carkit.debug.SET $Extras" | Out-Null }

Say "Carkit 0.7.0 -> 0.7.1 upgrade check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -ArgumentList "-avd $avd -no-window -no-audio -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
try {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Adb shell getprop sys.boot_completed).Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 8) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    Adb root | Out-Null; Start-Sleep 5
    [void](Wait-Until { (Adb shell getprop sys.boot_completed).Trim() -eq '1' } 60)

    $r = ''; foreach ($try in 1..3) { $r = Adb install -r $OldApk; if ($r -match 'Success') { break }; Start-Sleep 10 }
    Check 'install 0.7.0' ($r -match 'Success') ($r -replace '\s+', ' ')
    Adb shell "am start -W -n $Pkg/.MainActivity" | Out-Null
    Start-Sleep 5
    Set-App '--ez doorOn true --ei doorMask 1 --ez wifiOn true --ez wifiAlways false --es wifiHome HomeWiFi --ez chargeSendStop false --ez tripOn true --ei speakerVolume 150'
    $ok = Wait-Until { ((Prefs 'trip') -match 'name="on" value="true"') -and ((Prefs 'speaker') -match 'name="volume" value="150"') -and ((Prefs 'door') -match 'name="doors" value="1"') } 60
    Check '0.7.0: trip switch on, volume 150 %, the driver''s door alone, Wi-Fi at home on, test mode saved' `
        ($ok -and (Prefs 'charge') -match 'name="sendStop" value="false"' -and (Prefs 'wifi') -match 'name="on" value="true"') ((Prefs 'trip') + ' ' + (Prefs 'speaker'))

    $r = Adb install -r $NewApk
    Adb shell "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'update in place to 0.7.1' ($r -match 'Success') ($r -replace '\s+', ' ')
    Adb shell "am start -W -n $Pkg/.MainActivity" | Out-Null
    $ok = Wait-Until { ((Prefs 'trip') -match 'rulesVersion') -and ((Prefs 'speaker') -match 'volumeMax068') } 60
    $t = Prefs 'trip'
    Check '0.7.1: "New trip each time you drive" is off after the update (and nothing owed)' ($ok -and $t -match 'name="on" value="false"' -and $t -notmatch 'name="owed" value="true"') $t
    $sp = Prefs 'speaker'
    Check '0.7.1: the volume goes to the new default 300 % once (the saved 150 % removed)' ($sp -match 'volumeMax068" value="true"' -and $sp -notmatch 'name="volume"') $sp
    $w = Prefs 'wifi'
    Check '0.7.1: Wi-Fi at home and the home name stay; "Repair a stuck Wi-Fi connection" on (not stored: its default)' `
        ($w -match 'name="on" value="true"' -and $w -match 'HomeWiFi' -and $w -notmatch 'name="repairStuck" value="false"') $w
    Check '0.7.1: the test mode and the door choice stay' ((Prefs 'charge') -match 'name="sendStop" value="false"' -and (Prefs 'door') -match 'name="doors" value="1"') ((Prefs 'charge') + ' ' + (Prefs 'door'))
    $crashes = Adb shell 'logcat -d -b crash'
    Check 'no crash of Carkit' ($crashes -notmatch [regex]::Escape($Pkg)) (($crashes -split "`n" | Select-Object -First 5) -join ' / ')
} finally {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    if (-not $Keep) {
        & $adb -s $serial emu kill 2>&1 | Out-Null; Start-Sleep 5
        if (-not $emu.HasExited) { Stop-Process -Id $emu.Id -Force }
        & $adb kill-server 2>&1 | Out-Null
        Start-Sleep 3; Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue
    } else { Write-Host "kept: $serial (adb server $AdbPort), $run" }
    $ErrorActionPreference = $old
}
Say ("{0} failed" -f $failed)
$lines | Set-Content -Encoding utf8 (Join-Path $Root 'dist\carkit-0.7.1.emulator-upgrade.txt')
if ($failed) { exit 1 }
