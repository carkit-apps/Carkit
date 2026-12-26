#requires -Version 5.1
<#
.SYNOPSIS
  The stuck-connection watch ("Repair a stuck Wi-Fi connection") on a throwaway Android 11
  emulator against a pretend car (tests\fake_vhal.py).

.DESCRIPTION
    .\tests\emulator-wifi-stuck.ps1        (after .\build.ps1; about 15 minutes)

  On the car Wi-Fi associated with the home network but Android's IP set-up never ran: no address for
  20 minutes. Here a stuck association is faked as root on the emulator: DHCP (UDP 67) and IPv6 router advertisements
  are dropped by iptables, and Wi-Fi is switched off and on from the shell (the car's power service does the same), so
  the next association gets no IPv4 address. The emulator's network "AndroidWifi" is home (open, so
  homeAllowOpenForTest is set, as in tests\emulator.ps1).

  What it checks: plugged in at home the watch is on (default) and "ok"; with DHCP blocked it finds the connection
  stuck and takes step 1 (disconnect, reconnect) and step 2 (Wi-Fi off and on, by an app that targets SDK 28 on
  Android 11), and the switch-on-again rule does not answer the watch's own switch-off; with DHCP unblocked the next
  step (or Android itself) brings the address back and the watch logs "works again"; switched off over ADB, a stuck
  connection is left alone; no crash.
  What it cannot check: the car's real fault (Android's IP set-up hanging), and the car itself.

  The report goes to dist\carkit-<version>.emulator-wifi-stuck.txt (with .log). Its own emulator (console port 5598),
  adb server (5059) and pretend car (40038/40039); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5598,
    [int]$AdbPort = 5059,
    [int]$VhalPort = 40038,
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
$run = Join-Path $base ('ws-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_ws_api30'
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
Say "Carkit stuck Wi-Fi connection (StuckWatch) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

function Root([string]$Command) { return (Sh "su 0 sh -c '$Command'") }
function Block { Root 'iptables -I OUTPUT -p udp --dport 67 -j DROP; ip6tables -I INPUT -p icmpv6 --icmpv6-type router-advertisement -j DROP' | Out-Null }
function Unblock { Root 'iptables -D OUTPUT -p udp --dport 67 -j DROP; ip6tables -D INPUT -p icmpv6 --icmpv6-type router-advertisement -j DROP' | Out-Null }
function Reassociate { Sh 'svc wifi disable' | Out-Null; Start-Sleep 2; Sh 'svc wifi enable' | Out-Null }
function LogCount([string]$Pattern) { return @((AppLog) -split "`n" | Where-Object { $_ -match $Pattern }).Count }
function HasIpv4 { return ((Sh 'ip -4 addr show wlan0') -match 'inet ') }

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
    $pre = Wait-Until { OnHome } 180
    Check 'precondition: the emulator is on its own Wi-Fi "AndroidWifi" before Carkit is installed (not Carkit''s doing)' $pre ((Sh 'cmd wifi status') -replace '\s+', ' ')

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
    [void](Wait-Until { (App).wifi.stuck.state -eq 'ok' } 30)
    $a = App
    Check 'plugged in at home: Wi-Fi held, the repair on by default, the watch "ok" with an IPv4 address' `
        ($ok -and $a.wifi.repairStuck -eq $true -and $a.wifi.stuck.state -eq 'ok' -and $a.wifi.stuck.link.ipv4 -and $a.wifi.stuck.link.connected) "$($a.wifi | ConvertTo-Json -Compress -Depth 4)"
    $su = Root 'id'
    Check 'root on the emulator (to block DHCP)' ($su -match 'uid=0') $su
    $offsBefore = LogCount 'switched off \(not by Carkit\)'

    Say ''
    Say '-- DHCP blocked, Wi-Fi switched off and on from the shell: the next association gets no IPv4 address'
    Block
    Reassociate
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $seen = Wait-Until { (App).wifi.stuck.state -in 'no-ip', 'repairing', 'waiting' } 60
    $a = App
    Check 'the watch sees the association without an address' $seen "$($a.wifi.stuck | ConvertTo-Json -Compress -Depth 4)"
    $s1 = Wait-Until { (LogCount 'Step 1: disconnect') -ge 1 } 90
    $t1 = [int]$sw.Elapsed.TotalSeconds
    Check "step 1 (disconnect, reconnect) taken $t1 s after the re-association (25 s stuck, read every 5 s)" ($s1 -and $t1 -ge 20) (((AppLog) -split "`n" | Select-Object -Last 8) -join ' / ')
    $s2 = Wait-Until { (LogCount 'Step 2: Wi-Fi switched off') -ge 1 } 120
    $t2 = [int]$sw.Elapsed.TotalSeconds
    $on = Wait-Until { (LogCount 'stuck-connection watch: Wi-Fi switched on again; asked') -ge 1 } 20
    $wifiOn = Wait-Until { WifiOn } 20
    Check "step 2 (Wi-Fi off and on by Carkit, target SDK 28, Android 11) taken $t2 s after it, Wi-Fi on again" ($s2 -and $on -and $wifiOn) (((AppLog) -split "`n" | Select-Object -Last 8) -join ' / ')
    Start-Sleep 5
    $offsAfter = LogCount 'switched off \(not by Carkit\)'
    Check 'the switch-on-again rule did not answer the watch''s own switch-off (only the shell''s one)' ($offsAfter -eq $offsBefore + 1) "before $offsBefore, after $offsAfter"
    $a = App
    Check 'the status shows the episode (steps >= 2, last step "Wi-Fi off and on")' ($a.wifi.stuck.steps -ge 2 -and $a.wifi.stuck.lastStep -eq 'Wi-Fi off and on') "$($a.wifi.stuck | ConvertTo-Json -Compress -Depth 4)"

    Say ''
    Say '-- DHCP unblocked: the next step (1 min after step 2 at the latest) or Android itself brings the address back'
    Unblock
    $back = Wait-Until { (App).wifi.stuck.state -eq 'ok' -and (HasIpv4) } 150
    $a = App
    $lg = AppLog
    Check 'Wi-Fi works again: IPv4 address, the watch "ok", the episode over' ($back -and $a.wifi.stuck.steps -eq 0 -and $a.wifi.holding) "$($a.wifi | ConvertTo-Json -Compress -Depth 4)"
    Check 'the log says how it came back' ($lg -match 'stuck-connection watch: (Wi-Fi works again|the address came after)') ''

    Say ''
    Say '-- The switch off over ADB: a stuck connection is left alone'
    App-Set '--ez wifiRepairStuck false'
    $ok = Wait-Until { (App).wifi.repairStuck -eq $false -and (App).wifi.stuck.state -eq 'switched-off' } 20
    Check 'switched off: repairStuck false, state "switched-off"' $ok "$((App).wifi | ConvertTo-Json -Compress -Depth 4)"
    $stepsBefore = LogCount 'Step \d'
    Block
    Reassociate
    Start-Sleep 90
    Check 'no step in 90 s without an address' ((LogCount 'Step \d') -eq $stepsBefore) (((AppLog) -split "`n" | Select-Object -Last 6) -join ' / ')
    Unblock
    App-Set '--ez wifiRepairStuck true'
    Reassociate
    $ok = Wait-Until { (App).wifi.repairStuck -eq $true -and (App).wifi.stuck.state -eq 'ok' } 120
    Check 'switched on again: back to "ok" on the home Wi-Fi' $ok "$((App).wifi | ConvertTo-Json -Compress -Depth 4)"

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-wifi-stuck.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-wifi-stuck.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
