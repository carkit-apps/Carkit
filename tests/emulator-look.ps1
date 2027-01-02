#requires -Version 5.1
<#
.SYNOPSIS
  0.8.4: Car appearance's put-back on a throwaway Android 11 emulator against a pretend car (tests\fake_vhal.py):
  counted ADB loans, the restart rules (P held, the car not ready), the owed restart, the fast put-back.

.DESCRIPTION
    .\tests\emulator-look.ps1        (after .\build.ps1; about 20 minutes)

  What stands in:
    - for the parking view's files in /vendor: a copy of the car's originals (%LOCALAPPDATA%\Temp\carstick-tests\
      carlook\originals, never in git) in /data/local/tmp/fakeaps/image, with placeholders for the two PNG targets;
      the look is bind-mounted over them as on the car (as root, /system/xbin/su);
    - for adbd on 127.0.0.1:5566: the emulator's ADB port as the guest sees it (10.0.2.2:<EmuPort+1>), for Car
      appearance and for the Android Auto patch (whose real script fails here: there is no receiver; its sessions
      still borrow adbd, which is what is tested);
    - for geely_aps: the emulator's own traced_probes service (stopped and started); for AVMBinderService: "activity";
    - for the car: fake_vhal.py (gear P, CURRENT_GEAR and GEAR_SELECTION, their status; the usage mode in the MCU log).

  What it checks: a full apply in P with the car not ready (restarted, its stop and start times logged); the fast
  put-back after a pretend new start of the head unit (the verify verb's MD5s match: nothing made or copied); a
  put-back in P while the car is ready (mounted, the restart owed, not restarted); the owed restart once not ready for
  5 s; an owed restart held while the car is in D, done back in P; the gear from GEAR_SELECTION when CURRENT_GEAR is
  UNAVAILABLE, and no gear when both are; the Android Auto patch and Car appearance borrowing adbd at once in "ADB on
  request" (adb_enabled 0 after "always"): the look does not fail, and adb_enabled ends at 0 (the host loses ADB until
  Carkit's own test rescue sets "always" again); no crash.
  What it cannot check: the car's geely_aps and its 3D car, the car's adbd and su, the AVM app.

  The report goes to dist\carkit-<version>.emulator-look.txt (with .log). Its own emulator (console port 5640), adb
  server (5081) and pretend car (40090/40091); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5640,
    [int]$AdbPort = 5081,
    [int]$VhalPort = 40090,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1
$Su = '/system/xbin/su'
$Originals = Join-Path $env:LOCALAPPDATA 'Temp\carstick-tests\carlook\originals'
if ($EmuPort -in 5566, 5046, 5041 -or $AdbPort -in 5566, 5046, 5041) { throw 'Ports 5566, 5046 and 5041 are not for this test.' }
if (-not (Test-Path -LiteralPath (Join-Path $Originals 'E245_J1_LHD.gltf'))) { throw "No car originals in $Originals (Carstick's test copy)." }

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
$run = Join-Path $base ('lk-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_lk_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=3072', 'disk.dataPartition.size=4G',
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
function Root([string]$Command) { return (Adb shell "$Su 0 sh -c '$Command'") }
function Wait-Until([scriptblock]$Condition, [int]$Seconds) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ($sw.Elapsed.TotalSeconds -lt $Seconds) { if (& $Condition) { return $true }; Start-Sleep -Milliseconds 1000 }
    return [bool](& $Condition)
}
function App {
    $o = Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; look = [pscustomobject]@{ busy = 'unknown' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function LookNow { return (App).look }
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Look-Test([string]$Extras) { Sh "am broadcast -a dev.ex5.carkit.look.TEST -p $Pkg $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car-Post([string]$PathQuery) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/$PathQuery" -TimeoutSec 5 | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function Since([string]$Before) { $a = AppLog; if ($a.Length -gt $Before.Length -and $a.StartsWith($Before.Substring(0, [Math]::Min(200, $Before.Length)))) { return $a.Substring($Before.Length) } else { return $a } }
function Js($o) { return ($o | ConvertTo-Json -Compress) }
function SvcPid { return (Sh "pidof $script:svc").Trim() }
function Lines([string]$Text, [string]$Pattern) { return (@($Text -split "`n" | Where-Object { $_ -match $Pattern }) -join ' / ') }
# Waits until Car appearance has finished what was asked (lastWhat matches, and no longer busy) and says how long it took.
function Wait-Done([string]$WhatPattern, [int]$Seconds, [long]$After) {
    $t = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { $l = LookNow; $l.busy -eq '' -and $l.lastWhat -match $WhatPattern -and [long]$l.lastAt -gt $After } $Seconds
    return @($ok, [int]$t.Elapsed.TotalSeconds)
}
function NowMs { return [DateTimeOffset]::Now.ToUnixTimeMilliseconds() - 5000 }

$fakes = @()
function Start-Fake([string[]]$ArgList, [string]$Name) {
    $p = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\$Name.txt" -RedirectStandardError "$run\$Name-err.txt" -ArgumentList $ArgList
    $script:fakes += $p
    return $p
}

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Car appearance put-back (0.8.4) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    [void](Start-Fake @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_vhal.py')`"", '--port', "$VhalPort", '--control', "$ControlPort") 'vhal')
    if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 3); $true } catch { $false } } 20)) { throw 'the pretend car did not start' }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') {
        if ($sw.Elapsed.TotalMinutes -gt 15 -or $emu.HasExited) { throw 'the emulator did not come up' }
        Start-Sleep 3
    }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, SELinux $((Sh 'getenforce').Trim()), su $((Sh "ls $Su").Trim())"
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global hide_error_dialogs 1' | Out-Null
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Car-Post 'mcutick?sec=5'
    Car-Set 'um=2'

    # the parking view's files, as on the car (a copy of its originals; placeholders for the two PNG targets)
    $F = '/data/local/tmp/fakeaps/image'
    $M = "$F/carmodel3d/junlian/E245_J1_LHD/animation3d/models/Geely/main"
    Sh "mkdir -p $M $F/carmodel2d" | Out-Null
    # (not $f: PowerShell's names ignore case, and $F is the folder)
    foreach ($orig in Get-ChildItem -LiteralPath $Originals -File) {
        $to = if ($orig.Name -like 'carmodel.*') { "$F/carmodel2d/$($orig.Name)" } else { "$M/$($orig.Name)" }
        Adb push $orig.FullName $to | Out-Null
    }
    Sh "echo placeholder > $M/J1_complete0812.png; echo placeholder > $M/Banjin3_albedometal.png; chmod -R 755 /data/local/tmp/fakeaps" | Out-Null
    $script:svc = @('traced_probes', 'traced') | Where-Object { (Sh "getprop init.svc.$_").Trim() -eq 'running' } | Select-Object -First 1
    if (-not $script:svc) { throw 'no traced_probes or traced service running on the emulator to stand in for geely_aps' }
    Say "stand-ins  image $F; service $($script:svc) for geely_aps; binder ""activity"" for AVMBinderService; adbd 10.0.2.2:$($EmuPort + 1)"
    Say ''

    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh "pm grant $Pkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
    Sh 'logcat -b crash -c' | Out-Null
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity" | Out-Null
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check 'the app runs and is connected to the pretend car' $ok ''
    Look-Test "--es imageDir $F --es adb 10.0.2.2:$($EmuPort + 1) --es service $($script:svc) --es binder activity --es gear ''"
    $ok = Wait-Until { $l = LookNow; $l.gear -eq 'P' -and $l.usageMode -eq 2 -and $l.restartWhyNot -eq '' } 60
    $l = LookNow
    Check 'Car appearance reads the car: gear P (CURRENT_GEAR), usage mode 2 from the MCU log, the restart allowed' $ok (Js $l)

    # (0.11.6: at its start Carkit borrows adbd once to ask for root; here port 5566 does not answer, so it waits a while)
    [void](Wait-Until { (App).root.asking -eq $false } 90)

    # ---------------------------------------------------------------- 1. a full apply, P, not ready
    Say ''
    Say '-- A full apply in P with the car not ready (usage mode 2)'
    $before = AppLog
    $pid0 = SvcPid
    $at = NowMs
    Look-Test '--es do apply:car/#C8141C/none'
    $w = Wait-Done '^apply car/#C8141C/none$' 900 $at
    $tFull = $w[1]
    $l = LookNow
    $lg = Since $before
    $pid1 = SvcPid
    Check "applied in $tFull s and the stand-in service restarted (pid $pid0 -> $pid1)" ($w[0] -and $l.lastOk -and $l.lastResult -match 'the 360 view was restarted' -and $pid1 -and $pid1 -ne $pid0) (Js $l)
    Check 'the restart''s stop, start and running times and the binder are logged' ($l.lastRestart -match '^stop [\d.]+ s, start [\d.]+ s, running [\d.]+ s, activity found [\d.]+ s' -and $lg -match 'look:   restart: stop') $l.lastRestart
    Check 'the copied files are kept for the fast put-back (their MD5s, the look)' ($l.carFilesLook -eq 'car/#C8141C/none') (Js $l)
    Check 'adbd borrowed although it answered already, given back as the last loan (stays 1: "always")' ($lg -match 'adbd lent to Car appearance \(adb_enabled is 1 already\); loans open: Car appearance' -and $lg -match 'adbd given back by Car appearance: adb_enabled stays 1 \(the last loan\)') (Lines $lg 'adbd')
    $mounts = (Root "grep -c fakeaps /proc/1/mounts").Trim()
    Check "the look is mounted over the stand-in's files ($mounts mounts in init's table)" ([int]$mounts -ge 5) $mounts

    # ---------------------------------------------------------------- 2. the fast put-back
    Say ''
    Say '-- The put-back after a pretend new start of the head unit: the files are still there (fast way)'
    Look-Test '--es do auto:on'
    Start-Sleep 2
    $before = AppLog
    $pid0 = SvcPid
    $at = NowMs
    Look-Test '--es do reboot:emu-boot-2'
    $w = Wait-Done '^put back car/#C8141C/none$' 300 $at
    $l = LookNow
    $lg = Since $before
    $pid1 = SvcPid
    Check "put back in $($w[1]) s (the full apply took $tFull s), restarted (pid $pid0 -> $pid1)" ($w[0] -and $l.lastOk -and $l.lastFast -and $pid1 -ne $pid0 -and $l.lastResult -match 'its files were still on the head unit') (Js $l)
    Check 'verify said the MD5s match: nothing made, nothing copied' ($lg -match '\$ verify -> .*md5 [0-9a-f]{32} ' -and $lg -match 'nothing made, nothing copied' -and $lg -notmatch 'Copying the look' -and $lg -notmatch 'Reading the car''s own files') (Lines $lg 'look:  ')
    Check 'the put-back waited for P held 2 s, and counted itself done in this start' ($lg -match 'put back car/#C8141C/none \(put back after the restart\), gear P, usage mode 2, try 1 of 3' -and $l.tries -eq 0 -and -not $l.restartOwed) (Lines $lg 'put back')

    # ---------------------------------------------------------------- 3. P while ready: mounted, restart owed
    Say ''
    Say '-- A put-back in P while the car is ready (usage mode 13): mounted, the restart owed, not restarted'
    Car-Set 'um=13'
    $ok = Wait-Until { (LookNow).usageMode -eq 13 } 30
    $before = AppLog
    $pid0 = SvcPid
    $at = NowMs
    Look-Test '--es do reboot:emu-boot-3'
    $w = Wait-Done '^put back car/#C8141C/none$' 300 $at
    Start-Sleep 15
    $l = LookNow
    $lg = Since $before
    Check 'mounted (fast way), the restart owed, the service NOT restarted (15 s later still the same pid)' ($ok -and $w[0] -and $l.lastOk -and $l.restartOwed -and (SvcPid) -eq $pid0 -and $l.lastResult -match 'waits until the car is in P and not ready') (Js $l)
    Check 'the log says why: "the car is ready to drive"' ($lg -match 'NOT restarted now \(the car is ready to drive\)' -and $lg -match 'restart of the 360 view owed: waits \(the car is ready to drive\)') (Lines $lg 'owed|NOT restarted')

    # ---------------------------------------------------------------- 4. not ready: the owed restart
    Say ''
    Say '-- The car switched off (usage mode 2): the owed restart once P and not ready held 5 s'
    $before = AppLog
    $at = NowMs
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    Car-Set 'um=2'
    $w = Wait-Done '^restart the 360 view \(owed\)$' 90 $at
    $secs = [math]::Round($t0.Elapsed.TotalSeconds, 1)
    $l = LookNow
    $lg = Since $before
    $pid1 = SvcPid
    Check "restarted after $secs s (pid $pid0 -> $pid1), no longer owed" ($w[0] -and $l.lastOk -and -not $l.restartOwed -and $pid1 -ne $pid0 -and $secs -ge 5) (Js $l)
    Check 'the log: waited while "not ready for less than 5 s", then the restart' ($lg -match 'restart the 360 view \(owed\), gear P held, usage mode 2 \(not ready\)' -and $lg -match 'restart: stop') (Lines $lg 'owed|restart:')

    # ---------------------------------------------------------------- 4b. owed while in D, done back in P
    Say ''
    Say '-- An owed restart while the car is driven (D, ready): held; back in P and switched off: done'
    Car-Set 'um=13'
    [void](Wait-Until { (LookNow).usageMode -eq 13 } 30)
    $at = NowMs
    Look-Test '--es do reboot:emu-boot-4'
    $w = Wait-Done '^put back car/#C8141C/none$' 300 $at
    $pid0 = SvcPid
    Car-Set 'gear=8&gearSelection=8'
    [void](Wait-Until { (LookNow).gear -eq 'D' } 20)
    Car-Set 'um=2'
    Start-Sleep 15
    $l = LookNow
    Check 'in D (not ready): still owed, not restarted' ($w[0] -and $l.restartOwed -and (SvcPid) -eq $pid0 -and $l.restartWhyNot -eq 'the car is in D') (Js $l)
    $at = NowMs
    Car-Set 'gear=4&gearSelection=4'
    $w = Wait-Done '^restart the 360 view \(owed\)$' 90 $at
    Check 'back in P: restarted, no longer owed' ($w[0] -and -not (LookNow).restartOwed -and (SvcPid) -ne $pid0) (Js (LookNow))

    # ---------------------------------------------------------------- 4c. the gear's status
    Say ''
    Say '-- The gear''s status: CURRENT_GEAR UNAVAILABLE (the car off): GEAR_SELECTION counts; both UNAVAILABLE: no gear'
    Car-Set 'gear=8'
    Car-Post 'status?gear=1'
    $ok = Wait-Until { $l = LookNow; $l.gear -eq 'P' } 20
    Check 'CURRENT_GEAR (D) UNAVAILABLE, GEAR_SELECTION P: gear P' $ok (Js (LookNow))
    Car-Post 'status?gear=1&gearSelection=1'
    $ok = Wait-Until { $l = LookNow; $l.gear -eq '' -and $l.restartWhyNot -eq 'the gear is not known' } 20
    Check 'both UNAVAILABLE: no gear, no restart ("the gear is not known")' $ok (Js (LookNow))
    Car-Post 'status'
    Car-Set 'gear=4'
    [void](Wait-Until { (LookNow).gear -eq 'P' } 20)
    Start-Sleep 4
    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit so far' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')

    # ---------------------------------------------------------------- 5. both modules borrow adbd at once
    Say ''
    $rescue = [math]::Max(240, 2 * $tFull + 150)
    Say "-- The Android Auto patch and Car appearance borrow adbd at once, in ""ADB on request"" with no window (the host loses ADB; Carkit's test rescue sets ""always"" after $rescue s)"
    Look-Test '--es do auto:off'
    $before = AppLog
    Sh ("am broadcast -n $Receiver -a $Pkg.debug.SET --es aaUnlockTestAdb 10.0.2.2:$($EmuPort + 1) --ez aaUnlock true --ez aaUnlockConfirmed true; " +
        "am broadcast -a dev.ex5.carkit.look.TEST -p $Pkg --es do apply:car/#1368FB/none; " +
        "am broadcast -n $Receiver -a $Pkg.debug.SET --es adbMode request --ei adbWindow 0 --ei adbTestRescueSec $rescue") | Out-Null
    Start-Sleep ($rescue + 10)
    $back = Wait-Until { (Sh 'echo up').Trim() -eq 'up' } 240
    if (-not $back) { throw 'the emulator''s ADB did not come back after Carkit''s test rescue' }
    [void](Wait-Until { (App).service -eq $true } 60)
    App-Set '--ez aaUnlock false'
    Start-Sleep 3
    $lg = Since $before
    $cut = $lg.IndexOf('test: Wi-Fi switched on, mode "always"')
    $pre = if ($cut -gt 0) { $lg.Substring(0, $cut) } else { $lg }
    $l = LookNow
    $adbLines = Lines $pre 'adbd (lent|given back|NOT lent)'
    Check 'both borrowed adbd: the Android Auto patch and Car appearance' ($pre -match 'adbd lent to the Android Auto patch' -and $pre -match 'adbd lent to Car appearance') $adbLines
    Check 'one gave back while the other still held a loan: adb_enabled left on ("still lent to ...")' ($pre -match 'adb_enabled stays 1, still lent to (Car appearance|the Android Auto patch)') $adbLines
    $lookLines = Lines $pre '\| look: '
    Check 'the look did not fail: applied (no "adbd closed the connection" in its lines)' ($lookLines -match 'look: apply car/#1368FB/none: ok' -and $lookLines -notmatch 'apply car/#1368FB/none: FAILED' -and $lookLines -notmatch 'closed the connection') (Lines $pre 'look: apply|FAILED')
    $last = @($pre -split "`n" | Where-Object { $_ -match '\(the last loan\)' })
    $bad = @($last | Where-Object { $_ -notmatch '-> 0 \(the last loan\)|stays 0 \(the last loan\)' })
    Check "adb_enabled ends at 0 after each last loan, before the rescue ($($last.Count) last loans)" ($last.Count -ge 1 -and $bad.Count -eq 0 -and $cut -gt 0) ((@($last) + @('BAD:') + @($bad)) -join ' / ')
    Check 'no loan is left open, "Keep ADB open" is not borrowed any more' ($l.adbLoans -eq 'nobody' -and (App).adb.state -ne 'borrowed') "loans $($l.adbLoans), adb $((App).adb.state)"

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit in the whole run' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-look.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
}
finally {
    foreach ($p in $fakes) { if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, with stand-ins: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-look.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
