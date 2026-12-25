#requires -Version 5.1
<#
.SYNOPSIS
  0.6.6: "Android Auto: passenger can type while driving" (since aa-park "Android Auto: no restrictions while
  driving (passenger use)": driving status 0 and gear P to the phone). The patch script and Carkit's own ADB session
  on a throwaway Android 11 emulator, with a stand-in for the car's Android Auto receiver.

.DESCRIPTION
    .\tests\emulator-aaunlock-066.ps1        (after .\build.ps1; about 30 minutes)

  The emulator has no com.ecarx.android.auto. What stands in:
    - for the script itself: the REAL receiver script from Carkit's assets, run as root on the emulator's toybox with
      only its target changed to a copy of the real XCAndroidAuto.apk in /data/local/tmp (-Research, apk\xcaa): it must build exactly the patched APK (sha256) on the device and bind-mount it, and remove it;
    - for the receiver's process: Gboard (LatinIMEGooglePrebuilt, a prebuilt in /product with its own odex/vdex and its
      native libraries inside the APK, kept bound by system_server as the receiver is by the car's services). A script
      for it is made by the patch maker (-Research, patch\make_patch.py standin), with one log string changed
      ("set BrellaInit fields for in-app training." -> "... AAPATCH!."), and given to Carkit with the test extra aaUnlockTestScriptB64;
      a second one ("... AAOLDER!.") stands in for an earlier patch (0.6.7's on the car), which the first must replace;
    - for an Android Auto session: an established TCP connection on port 40203 (toybox nc), as wireless Android Auto
      makes on the car;
    - for adbd on 127.0.0.1:5566: the emulator's ADB port as the guest sees it (10.0.2.2:<EmuPort+1>; test extra
      aaUnlockTestAdb). It wants no key there, as the car's adbd. Carkit's own key (adb_keys format, signing) is
      checked against a pretend adbd in the desk tests (AdbLocalTest); here authorize-carkit's write is checked.

  What it checks: the real script on toybox; ART verifies the patched receiver dex exactly as the original
  (dex2oat, filter verify); Carkit's key and authorize-carkit; switched on (confirmed) with no session: applied and
  the stand-in restarted, loading the patched code (the changed string in its log, its odex no longer mapped, ART's
  "Dex checksum does not match", the script's "code patched"); Carkit restarted: one look, no restart; a Carkit
  update while an earlier patch is mounted and loaded: replaced, found on the earlier code, restarted on the new
  the mount taken away by hand: applied again by itself (no restart: the stand-in kept the copy); the mount taken away and the
  stand-in restarted on the original: applied and restarted by itself; during a pretend session, on the screen:
  switching off asks first ("Cancel" leaves it on), "Switch off" restarts at once although the session runs;
  switching on asks with the restart sentence and restarts at once; the script itself still refuses a restart
  without "force" during the session; a new start of the device with a session already running (boot count changed,
  mount gone, stand-in on the original, Carkit started by LOCKED_BOOT_COMPLETED): applied and restarted at once; a
  script for another receiver build: refused, and tried again for ever (well past the old give-up after 5) with the
  waits capped, then working again by itself; off with adb_enabled = 0: adbd lent (0 -> 1) and given back (-> 0); a
  real restart of the emulator: applied and the stand-in restarted by itself; no crash.
  What it cannot check: the car's receiver and phone, the car's adbd and su, ecarx's own writes of adb_enabled, and
  whether the phone keeps the keyboard unlocked (that needs a drive).

  The report goes to dist\carkit-<version>.emulator-aaunlock.txt (with .log). Its own emulator (console port 5612)
  and adb server (5065); nothing real is contacted.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5612,
    [int]$AdbPort = 5065,
    [string]$Research,      # a folder with the car's receiver and the patch maker (not in this repository); default: "aaResearch" in local.json
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
if (-not $Research) { $Research = (Get-Content -LiteralPath (Join-Path $Root 'local.json') -Raw | ConvertFrom-Json).aaResearch }
if (-not $Research) { throw 'Give -Research, the folder with the receiver and the patch maker.' }
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$Su = '/system/xbin/su'
$Ime = 'com.google.android.inputmethod.latin'
if ($EmuPort -in 5566, 5046, 5041 -or $AdbPort -in 5566, 5046, 5041) { throw 'Ports 5566, 5046 and 5041 are not for this test.' }

if (-not $Apk) {
    $Apk = (Get-ChildItem -LiteralPath (Join-Path $Root 'dist') -Filter 'carkit-*.apk' | Where-Object { $_.Name -notmatch '-wip' } | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
    if (-not $Apk) { throw 'No dist\carkit-*.apk: run .\build.ps1 first.' }
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path
$RealApk = Join-Path $Research 'apk\xcaa\XCAndroidAuto.apk'
$Asset = Join-Path $Root 'android\app\src\main\assets\aa-unlock\aa-unlock.sh'
$PatchJson = Get-Content -LiteralPath (Join-Path $Root 'android\app\src\main\assets\aa-unlock\patch.json') -Raw | ConvertFrom-Json
if (-not (Test-Path -LiteralPath $RealApk)) { throw "No $RealApk (the receiver's APK, kept in Research only)." }
$mainSdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools\adb.exe')) } | Select-Object -First 1
$SdkRoot = @('D:\Android\sdk-extra', $mainSdk) | Where-Object { Test-Path (Join-Path $_ $Image) } | Select-Object -First 1
if (-not $SdkRoot) { throw "No SDK folder with $Image found." }
$emulator = @((Join-Path $SdkRoot 'emulator\emulator.exe'), (Join-Path $mainSdk 'emulator\emulator.exe')) | Where-Object { Test-Path $_ } | Select-Object -First 1
$adb = Join-Path $mainSdk 'platform-tools\adb.exe'
if (-not (Test-Path "$SdkRoot\platform-tools")) { cmd /c mklink /J "$SdkRoot\platform-tools" "$mainSdk\platform-tools" | Out-Null }
foreach ($p in $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('au-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_au_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp", "$run\standin" | Out-Null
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
    $o = Sh "am broadcast -n $Receiver -a $Pkg.debug.STATUS"
    $m = [regex]::Match($o, 'data="(\{.*\})"')
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; aaUnlock = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Unlock { return (App).aaUnlock }
function App-Set([string]$Extras) { Sh "am broadcast -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function ImePid { return (Sh "pidof $Ime").Trim() }
function Mounted([string]$Target) { return ((Sh "grep -c ' $Target ' /proc/self/mountinfo") -split "`n")[0].Trim() -ne '0' }
function Maps([string]$ProcessId) { return ((Sh "$Su 0 cat /proc/$ProcessId/maps") -split "`n" | Where-Object { $_ -match 'LatinIME' } | ForEach-Object { ($_ -split '\s+')[-1] } | Sort-Object -Unique) -join ' ' }
function Session-Start {
    # (both ends fed by a sleep: an end whose input ends closes the connection)
    Sh "nohup sh -c 'sleep 900 | toybox nc -l -p 40203' >/dev/null 2>&1 </dev/null & sleep 1; nohup sh -c 'sleep 900 | toybox nc 127.0.0.1 40203' >/dev/null 2>&1 </dev/null &" | Out-Null
    return (Wait-Until { (Sh 'cat /proc/net/tcp /proc/net/tcp6') -match ':9D0B [0-9A-F:]+ 01 ' } 10)
}
# adb pull, checked by sha256 and given up after 3 minutes (other ADB servers on this computer may also talk to the
# emulator and stall a transfer); three tries.
function Pull-Checked([string]$Remote, [string]$Local) {
    $want = ((Sh "sha256sum $Remote") -split ' ')[0]
    foreach ($try in 1..3) {
        Remove-Item -LiteralPath $Local -Force -ErrorAction SilentlyContinue
        $p = Start-Process -FilePath $adb -ArgumentList @('-s', $serial, 'pull', $Remote, "`"$Local`"") -PassThru -WindowStyle Hidden
        if (-not $p.WaitForExit(180000)) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue; continue }
        if ((Test-Path -LiteralPath $Local) -and (Get-FileHash -Algorithm SHA256 -LiteralPath $Local).Hash.ToLower() -eq $want) { return $true }
    }
    return $false
}
function Script-Remove { return (Sh "$Su 0 sh /data/local/tmp/carkit-aa-unlock.sh remove 2>&1") }
function New-ImePid([string]$Old, [int]$Seconds = 20) {
    [void](Wait-Until { $p = ImePid; $p -and $p -ne $Old } $Seconds)
    return (ImePid)
}
# After a kill: waits up to 300 s for the stand-in to be back and says how long it took (Android delays the restart
# of a service that was killed again soon after its last restart: "Scheduling restart of crashed service").
function Back-ImePid([string]$Old) {
    $t = [Diagnostics.Stopwatch]::StartNew()
    $p = New-ImePid $Old 300
    $why = @((Sh 'logcat -d -s ActivityManager:*') -split "`n" | Where-Object { $_ -match "Scheduling restart of crashed service $Ime" } | Select-Object -Last 1)
    Say ("        (the stand-in was back after {0} s{1})" -f [int]$t.Elapsed.TotalSeconds, $(if ($why) { ': ' + ($why[0] -replace '^.*(Scheduling restart.*)$', '$1') } else { '' }))
    return $p
}
function Since([string]$Before) { $a = AppLog; if ($a.Length -gt $Before.Length -and $a.StartsWith($Before.Substring(0, [Math]::Min(200, $Before.Length)))) { return $a.Substring($Before.Length) } else { return $a } }
function Js($o) { return ($o | ConvertTo-Json -Compress) }
# The screen (uiautomator): Carkit's "Wi-Fi & Android Auto" page, the switch of "Android Auto: no restrictions while
# driving (passenger use)" (until aa-park "Android Auto: passenger can type ...").
function Ui-Nodes {
    Sh 'uiautomator dump /sdcard/carkit-ui.xml >/dev/null 2>&1' | Out-Null
    $x = Sh 'cat /sdcard/carkit-ui.xml'
    $i = $x.IndexOf('<?xml')
    if ($i -lt 0) { return @() }
    try { $doc = [xml]$x.Substring($i) } catch { return @() }
    return @($doc.SelectNodes('//node'))
}
function Center($n) {
    $m = [regex]::Match($n.bounds, '\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
    return @((([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2), (([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2))
}
function Tap($n) { $c = Center $n; Sh "input tap $([int]$c[0]) $([int]$c[1])" | Out-Null; Start-Sleep 2 }
function Show-Page {
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true' | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section aa" | Out-Null      # 0.7.0: its own page, Android Auto
    Start-Sleep 2
}
function Find-UnlockSwitch {
    foreach ($try in 1..8) {
        $nodes = Ui-Nodes
        $title = $nodes | Where-Object { $_.text -like 'No restrictions while driving*' } | Select-Object -First 1
        if ($title) {
            $ty = (Center $title)[1]
            $sw = $nodes | Where-Object { $_.class -eq 'android.widget.Switch' } | Sort-Object { [math]::Abs((Center $_)[1] - $ty) } | Select-Object -First 1
            if ($sw) { return $sw }
        }
        Sh 'input swipe 1280 1300 1280 500 400' | Out-Null
        Start-Sleep 1
    }
    return $null
}
function Find-Text([string]$Like) { return (Ui-Nodes | Where-Object { $_.text -like $Like } | Select-Object -First 1) }
function Session-Stop { Sh 'pkill -f "nc -l -p 40203"; pkill -f "nc 127.0.0.1 40203"; pkill -f "sleep 900"; true' | Out-Null }

$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit Android Auto unlock (0.6.6) emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"
Say "script  $Asset"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Asset).Hash.ToLower()) ($($PatchJson.variant))"

$keepTemp = $env:TEMP, $env:TMP; $env:TEMP = "$run\tmp"; $env:TMP = "$run\tmp"
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
$env:TEMP, $env:TMP = $keepTemp
$name = ''
try {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb start-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 8) { throw 'the emulator did not come up' }; Start-Sleep 3 }
    $name = ((Adb emu avd name) -split "`n")[0].Trim()
    if ($name -ne $avd -or $emu.HasExited) { throw "emulator-$EmuPort is not this run's emulator ($name): another one uses the port; choose -EmuPort" }
    Say "device  Android $((Sh 'getprop ro.build.version.release').Trim()) emulator, SELinux $((Sh 'getenforce').Trim()), su $((Sh "ls $Su").Trim())"
    Say ''

    # ---------------------------------------------------------------- the real script on toybox
    Say '-- The receiver script from the app, on the emulator''s toybox, with its target moved to a copy of the real APK'
    $fake = '/data/local/tmp/aa-fake/XCAndroidAuto.apk'
    Sh 'mkdir -p /data/local/tmp/aa-fake' | Out-Null
    Adb push $RealApk $fake | Out-Null
    $text = [IO.File]::ReadAllText($Asset).Replace("T=""$($PatchJson.target)""", "T=""$fake""").Replace("P=""$($PatchJson.package)""", 'P="dev.ex5.none"').Replace('D="/data/local/tmp/aa-unlock"', 'D="/data/local/tmp/aa-unlock-real"')
    [IO.File]::WriteAllText("$run\real.sh", $text, (New-Object Text.UTF8Encoding $false))
    Adb push "$run\real.sh" /data/local/tmp/real.sh | Out-Null
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $o = Sh "$Su 0 sh /data/local/tmp/real.sh apply 2>&1"
    $secs = [math]::Round($t0.Elapsed.TotalSeconds, 1)
    $through = ((Sh "sha256sum $fake") -split ' ')[0]
    Check "apply builds the patched APK on the device and mounts it ($secs s)" ($o -match 'done apply ok' -and $through -eq $PatchJson.patchedSha256 -and (Mounted $fake)) $o
    $o2 = Sh "$Su 0 sh /data/local/tmp/real.sh apply 2>&1"
    Check 'apply again: already applied, nothing done' ($o2 -match 'already-applied' -and $o2 -match 'done apply ok') $o2
    $o3 = Sh "$Su 0 sh /data/local/tmp/real.sh remove 2>&1"
    $back = ((Sh "sha256sum $fake") -split ' ')[0]
    Check 'remove: the original is back' ($o3 -match 'done remove ok' -and $back -eq $PatchJson.originalSha256 -and -not (Mounted $fake)) $o3
    Root "printf x | dd of=$fake bs=1 seek=100 conv=notrunc 2>/dev/null" | Out-Null
    $o4 = Sh "$Su 0 sh /data/local/tmp/real.sh apply 2>&1"
    Check 'a changed receiver APK is refused (not applied)' ($o4 -match 'receiver-changed' -and $o4 -match 'done apply failed' -and -not (Mounted $fake)) $o4
    $o5 = Sh "sh /data/local/tmp/real.sh apply 2>&1"
    Check 'without root it refuses' ($o5 -match 'not-root' -and $o5 -match 'done apply failed') $o5
    $o6 = Sh "$Su 0 sh /data/local/tmp/real.sh status 2>&1"
    Check 'status with no receiver process: "not-running"' ($o6 -match 'aa-unlock: not-running' -and $o6 -match 'done status ok') $o6
    Root 'rm -rf /data/local/tmp/aa-fake /data/local/tmp/aa-unlock-real /data/local/tmp/real.sh /data/local/tmp/earlier.sh' | Out-Null

    # ---------------------------------------------------------------- ART on the patched dex
    Say ''
    Say '-- ART: the patched receiver dex against the original (dex2oatd64, compiler filter verify)'
    Sh 'mkdir -p /data/local/tmp/art' | Out-Null
    Adb push (Join-Path $Research 'apk\xcaa\classes.dex') /data/local/tmp/art/o.dex | Out-Null
    Adb push (Join-Path $Research 'patch\out\classes.dex') /data/local/tmp/art/p.dex | Out-Null
    Adb push (Join-Path $Research 'apk\xcaa\classes2.dex') /data/local/tmp/art/c2.dex | Out-Null
    $art = @{}
    foreach ($x in 'o', 'p') {
        Sh 'logcat -c' | Out-Null
        $rc = Sh "cd /data/local/tmp/art && $Su 0 /apex/com.android.art/bin/dex2oatd64 --dex-file=$x.dex --dex-file=c2.dex --oat-file=$x.odex --compiler-filter=verify --instruction-set=x86_64 -j4 --runtime-arg -verbose:verifier >/dev/null 2>&1; echo rc=`$?"
        $msgs = @((Sh 'logcat -d -s dex2oatd64:*') -split "`n" | ForEach-Object { $m = [regex]::Match($_, ' dex2oatd64: (.*)$'); if ($m.Success) { $m.Groups[1].Value.Trim() } } |
            Where-Object { $_ -match 'verif|failures in|\[0x' -and $_ -notmatch '^[\d.]+m?s|dex-file=' } | Sort-Object -Unique)
        $art[$x] = [pscustomobject]@{ rc = $rc.Trim(); msgs = $msgs }
    }
    $same = -not (Compare-Object $art['o'].msgs $art['p'].msgs)
    Check "both dexes verify (rc 0) and ART says the same about both ($($art['p'].msgs.Count) verifier messages, identical)" ($art['o'].rc -match 'rc=0' -and $art['p'].rc -match 'rc=0' -and $same -and $art['p'].msgs.Count -gt 100) "$($art['o'].rc) / $($art['p'].rc); $(@(Compare-Object $art['o'].msgs $art['p'].msgs | Select-Object -First 3 | ForEach-Object { $_.SideIndicator + $_.InputObject }) -join ' | ')"
    Root 'rm -rf /data/local/tmp/art' | Out-Null

    # ---------------------------------------------------------------- the stand-in
    Say ''
    Say '-- The stand-in (Gboard) and its script'
    $imePath = ((Sh "pm path $Ime") -replace '^package:', '').Trim()
    if (-not (Pull-Checked $imePath "$run\standin\orig.apk")) { throw "could not pull $imePath" }
    & py -3 -I -c "import zipfile,sys; open(sys.argv[2],'wb').write(zipfile.ZipFile(sys.argv[1]).read('classes.dex'))" "$run\standin\orig.apk" "$run\standin\classes.dex"
    & py -3 -I (Join-Path $Research 'patch\tests\standin_marker.py') "$run\standin\classes.dex" "$run\standin\marked.dex" 'set BrellaInit fields for in-app training.' 'set BrellaInit fields for in-app AAPATCH!.' | Out-Null
    # an earlier patch of the stand-in (as 0.6.7's of the receiver), which the stand-in script given to Carkit replaces
    & py -3 -I (Join-Path $Research 'patch\tests\standin_marker.py') "$run\standin\classes.dex" "$run\standin\older.dex" 'set BrellaInit fields for in-app training.' 'set BrellaInit fields for in-app AAOLDER!.' | Out-Null
    & py -3 -I (Join-Path $Research 'patch\make_patch.py') standin "$run\standin\orig.apk" "$run\standin\older.dex" $imePath $Ime "$run\standin\older" | Out-Null
    $olderSha = (Get-Content -LiteralPath "$run\standin\older\patch.json" -Raw | ConvertFrom-Json).patchedSha256
    & py -3 -I (Join-Path $Research 'patch\make_patch.py') standin "$run\standin\orig.apk" "$run\standin\marked.dex" $imePath $Ime "$run\standin\out" $olderSha | Out-Null
    $standinSha = (Get-Content -LiteralPath "$run\standin\out\patch.json" -Raw | ConvertFrom-Json).patchedSha256
    $standin = "$run\standin\out\aa-unlock.sh"
    Check "stand-in script made for $imePath" (Test-Path -LiteralPath $standin) ''
    $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($standin))

    # ---------------------------------------------------------------- Carkit
    Say ''
    Say '-- Carkit'
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the APK installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh "pm grant $Pkg android.permission.WRITE_SECURE_SETTINGS" | Out-Null
    Sh 'logcat -b crash -c' | Out-Null
    Sh "am broadcast --include-stopped-packages -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section aa" | Out-Null      # 0.7.0: its own page, Android Auto
    $ok = Wait-Until { (App).service -eq $true -and (Unlock).adbKey -match 'carkit@ex5$' } 60
    $u = Unlock
    Check 'off by default; Carkit made its own ADB key' ($ok -and $u.on -eq $false -and $u.state -eq 'off' -and $u.fingerprint -match '^([0-9A-F]{2}:){15}[0-9A-F]{2}$') "$($u | ConvertTo-Json -Compress)"
    Check 'the app''s script is the receiver''s' ($u.target -eq $PatchJson.target -and $u.scriptSha256 -eq $PatchJson.scriptSha256 -and $u.scriptError -eq '') "$($u | ConvertTo-Json -Compress)"
    $o = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'tools\aa-unlock.ps1') authorize-carkit -Serial $serial -AdbServerPort $AdbPort -User 0 -Adb $adb 2>&1 | Out-String
    $keys = Root 'cat /data/misc/adb/adb_keys'
    $o2 = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'tools\aa-unlock.ps1') authorize-carkit -Serial $serial -AdbServerPort $AdbPort -User 0 -Adb $adb 2>&1 | Out-String
    Check 'tools\aa-unlock.ps1 authorize-carkit adds Carkit''s key to adb_keys once' ($o -match 'key added' -and $keys.Contains(($u.adbKey -split ' ')[0]) -and $o2 -match 'already-authorised') "$o / $o2"
    $o = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'tools\aa-unlock.ps1') status -Serial $serial -AdbServerPort $AdbPort -Adb $adb 2>&1 | Out-String
    Check 'tools\aa-unlock.ps1 status runs the app''s script (nothing mounted on the emulator)' ($o -match 'aa-unlock: mounted no' -and $o -match 'done status ok') $o

    App-Set "--es aaUnlockTestAdb 10.0.2.2:$($EmuPort + 1) --es aaUnlockTestScriptB64 $b64"
    Start-Sleep 2
    $u = Unlock
    Check 'the stand-in script is taken (test extra)' ($u.target -eq $imePath -and $u.scriptVariant -match 'stand-in') "$($u | ConvertTo-Json -Compress)"

    Say ''
    Say '-- Switched on (as after "yes" on the screen), no session'
    $pid0 = ImePid
    Sh 'logcat -c' | Out-Null
    $before = AppLog
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    App-Set '--ez aaUnlock true --ez aaUnlockConfirmed true'
    $ok = Wait-Until { (Unlock).state -eq 'active' } 150
    $secs = [int]$t0.Elapsed.TotalSeconds
    $u = Unlock
    $pid1 = ImePid
    Start-Sleep 4
    $lc = Sh 'logcat -d'
    $maps = Maps $pid1
    Check "active after $secs s: mounted, the stand-in restarted (pid $pid0 -> $pid1)" ($ok -and $u.mounted -and $u.loaded -and $pid1 -and $pid1 -ne $pid0 -and (Mounted $imePath)) (Js $u)
    Check 'the restarted stand-in runs the patched code (its log has the changed string, ART took the dex from the APK)' ($lc -match 'AAPATCH!' -and $lc -match 'Dex checksum does not match') (($lc -split "`n" | Where-Object { $_ -match 'AAPATCH|checksum' } | Select-Object -First 3) -join ' / ')
    Check 'its odex/vdex are no longer mapped, only the APK; the script says "code patched"' ($maps -notmatch 'odex|vdex' -and $maps -match '\.apk' -and $u.receiverCode -eq 'patched') "$maps; receiverCode $($u.receiverCode)"
    $lg = Since $before
    Check 'the log names the steps (status said original, restart forced: first restart in this start of the device)' ($lg -match 'aaunlock: setting: .* ON \(confirmed' -and $lg -match 'aaunlock: apply\+restart\(force\): ok' -and $lg -match 'process \d+ code original' -and $lg -match 'process \d+ code patched' -and $lg -match 'adbd lent to the Android Auto patch' -and $lg -match 'adbd given back by the Android Auto patch') (($lg -split "`n" | Where-Object { $_ -match 'aaunlock' } | Select-Object -Last 4) -join ' / ')
    Check 'the ADB setting is "Keep ADB open"''s again (always: stays 1)' ((Sh 'settings get global adb_enabled').Trim() -eq '1' -and (App).adb.state -ne 'borrowed') ''

    Say ''
    Say '-- Carkit restarted in the same start of the device: one look, no restart'
    $key = (Unlock).adbKey
    Sh "am force-stop $Pkg" | Out-Null
    Sh "am start -W -n $Pkg/.MainActivity --es section aa" | Out-Null      # 0.7.0: its own page, Android Auto
    [void](Wait-Until { (App).service -eq $true } 30)
    $ok = Wait-Until { $x = Unlock; $x.sessions -ge 1 -and $x.state -eq 'active' } 60
    Start-Sleep 3
    $u = Unlock
    Check 'active again after one ADB session that only looked ("code patched"), the stand-in not restarted, the same key' ($ok -and $u.sessions -eq 1 -and $u.receiverCode -eq 'patched' -and (ImePid) -eq $pid1 -and $u.adbKey -eq $key) (Js $u)

    Say ''
    Say '-- A Carkit update while an earlier patch is mounted and loaded (as 0.6.7 -> aa-park on the car): replaced and restarted by itself'
    # Carkit stopped; by hand, the earlier stand-in patch replaces the current one and the stand-in is restarted on it.
    # Then Carkit starts again (as after its update) with the newer script, which knows the earlier patch.
    Sh "am force-stop $Pkg" | Out-Null
    Adb push "$run\standin\older\aa-unlock.sh" /data/local/tmp/older.sh | Out-Null
    $o = Sh "$Su 0 sh /data/local/tmp/carkit-aa-unlock.sh remove 2>&1; $Su 0 sh /data/local/tmp/older.sh apply 2>&1; logcat -c; $Su 0 sh /data/local/tmp/older.sh restart force 2>&1"
    $pidO = (ImePid)
    Start-Sleep 4
    $lc = Sh 'logcat -d'
    $was = ((Sh "sha256sum $imePath") -split ' ')[0]
    Check "the earlier patch mounted by hand and loaded (pid $pid1 -> $pidO, its own string in the log)" ($o -match 'done apply ok' -and $o -match 'code patched' -and $was -eq $olderSha -and $lc -match 'AAOLDER!' -and $pidO -and $pidO -ne $pid1) $o
    $before = AppLog
    Sh 'logcat -c' | Out-Null
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    Sh "am start -W -n $Pkg/.MainActivity --es section aa" | Out-Null      # 0.7.0: its own page, Android Auto
    $ok = Wait-Until { $x = Unlock; $p = ImePid; $x.state -eq 'active' -and $x.receiverCode -eq 'patched' -and $p -and $p -ne $pidO } 240
    $pid1 = ImePid
    Start-Sleep 4
    $u = Unlock
    $lg = Since $before
    $lc = Sh 'logcat -d'
    $now = ((Sh "sha256sum $imePath") -split ' ')[0]
    Check "Carkit replaced it (replaced-earlier-patch), found the stand-in on the earlier code (code original) and restarted it on the new copy after $([int]$t0.Elapsed.TotalSeconds) s (pid $pidO -> $pid1)" ($ok -and $now -eq $standinSha -and $lg -match "replaced-earlier-patch $olderSha" -and $lg -match "process $pidO code original" -and $lg -match 'aaunlock: apply\+restart(\(force\))?: ok' -and $lc -match "\s$pid1\s+\d+\s.*AAPATCH!" -and (Mounted $imePath)) (($lg -split "`n" | Where-Object { $_ -match 'aaunlock' } | Select-Object -Last 3) -join ' / ')
    $o = Sh "$Su 0 sh /data/local/tmp/older.sh apply 2>&1"
    Check 'the earlier script does not take the newer patch away (something-else-mounted)' ($o -match 'something-else-mounted' -and $o -match 'done apply failed' -and ((Sh "sha256sum $imePath") -split ' ')[0] -eq $standinSha) $o
    Sh 'rm -f /data/local/tmp/older.sh' | Out-Null
    # Android brings a service killed again within a minute of its last start back only after 4 times the last delay
    # (Android's own restart delay): this section restarted the stand-in twice, the next ones kill it again
    Start-Sleep 70

    Say ''
    Say '-- The mount taken away by hand while on: Carkit applies it again by itself'
    $before = AppLog
    $o = Script-Remove
    $gone = -not (Mounted $imePath)
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { (Mounted $imePath) -and (Unlock).state -eq 'active' -and (Unlock).mounted } 90
    $u = Unlock
    $lg = Since $before
    Check "removed by hand ($(if ($gone) { 'gone' } else { 'NOT gone' })), mounted again after $([int]$t0.Elapsed.TotalSeconds) s, no restart needed (the stand-in kept the copy mapped: code patched)" ($gone -and $ok -and (ImePid) -eq $pid1 -and $u.receiverCode -eq 'patched' -and $lg -match 'aaunlock: apply: ok') "$o / $(Js $u)"

    Say ''
    Say '-- The mount taken away and the stand-in restarted on the original code: Carkit applies and restarts it by itself'
    $before = AppLog
    Sh 'logcat -c' | Out-Null
    [void](Script-Remove)
    Sh "$Su 0 kill -9 $pid1" | Out-Null
    $pidOrig = New-ImePid $pid1
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { $p = ImePid; $p -and $p -ne $pidOrig -and (Unlock).state -eq 'active' -and (Mounted $imePath) } 120
    $pid2 = ImePid
    Start-Sleep 3
    $u = Unlock
    $lg = Since $before
    $lc = Sh 'logcat -d'
    Check "found on the original (pid $pid1 -> $pidOrig), applied and restarted by itself after $([int]$t0.Elapsed.TotalSeconds) s (pid $pidOrig -> $pid2), patched" ($ok -and $u.receiverCode -eq 'patched' -and $lg -match 'process \d+ code original' -and $lg -match 'aaunlock: apply\+restart(\(force\))?: ok' -and $lc -match 'AAPATCH!') (($lg -split "`n" | Where-Object { $_ -match 'aaunlock' } | Select-Object -Last 3) -join ' / ')

    Say ''
    Say '-- On the screen, during a pretend Android Auto session (TCP 40203 established)'
    Check 'a pretend session runs' (Session-Start) ''
    Show-Page
    $sw = Find-UnlockSwitch
    Check 'the switch is found on the page and shows on' ($sw -and $sw.checked -eq 'true') "$(if ($sw) { $sw.bounds + ' checked ' + $sw.checked } else { 'not found' })"
    if ($sw) { Tap $sw }
    $msg = Find-Text '*Android Auto restarts now*'
    $cancel = Find-Text 'Cancel'
    Check 'switching off asks first: "Android Auto restarts now and reconnects by itself in a few seconds"' ($msg -and $msg.text -match 'reconnects' -and $cancel) "$(if ($msg) { $msg.text })"
    $pidG = ImePid
    if ($cancel) { Tap $cancel }
    Start-Sleep 5
    $u = Unlock
    $sw = Find-UnlockSwitch
    Check '"Cancel": still on, still mounted, Android Auto not restarted' ($u.on -eq $true -and $u.mounted -and (ImePid) -eq $pidG -and $sw -and $sw.checked -eq 'true') (Js $u)
    $before = AppLog
    if ($sw) { Tap $sw }
    $yes = Find-Text 'Turn off'
    if ($yes) { Tap $yes }
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { $x = Unlock; $x.state -eq 'off' -and -not $x.mounted -and (ImePid) -ne $pidG } 60
    $pidOff = Back-ImePid $pidG
    Start-Sleep 3
    $maps = Maps $pidOff
    $lg = Since $before
    $still = (Sh 'cat /proc/net/tcp /proc/net/tcp6') -match ':9D0B [0-9A-F:]+ 01 '
    Check "`"Turn off`": removed and Android Auto restarted at once although the session runs ($([int]$t0.Elapsed.TotalSeconds) s, pid $pidG -> $pidOff), original code again" ($yes -and $ok -and $still -and $lg -match 'aaunlock: setting: .* off \(confirmed' -and $lg -match 'aaunlock: remove\+restart\(force\): ok' -and $lg -notmatch 'FAILED' -and $maps -match 'odex') "$maps / $(Js (Unlock))"
    Show-Page
    $sw = Find-UnlockSwitch
    if ($sw) { Tap $sw }
    $msg = Find-Text '*Android Auto restarts now*'
    $warn = Find-Text '*for the passenger only*'
    $yes = Find-Text 'Turn on for the passenger'
    Check 'switching on asks first, with the warning and the restart sentence' ($msg -and $warn -and $msg.text -match 'reconnects' -and $yes) "$(if ($msg) { $msg.text })"
    $before = AppLog
    Sh 'logcat -c' | Out-Null
    if ($yes) { Tap $yes }
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { $x = Unlock; $x.state -eq 'active' -and (ImePid) -ne $pidOff } 90
    $pidOn = Back-ImePid $pidOff
    Start-Sleep 3
    $lg = Since $before
    $lc = Sh 'logcat -d'
    $still = (Sh 'cat /proc/net/tcp /proc/net/tcp6') -match ':9D0B [0-9A-F:]+ 01 '
    Check "`"Turn on for the passenger`": applied and Android Auto restarted at once although the session runs ($([int]$t0.Elapsed.TotalSeconds) s, pid $pidOff -> $pidOn), patched" ($ok -and $still -and $lg -match 'aaunlock: setting: .* ON \(confirmed' -and $lg -match 'aaunlock: apply\+restart\(force\): ok' -and $lc -match 'AAPATCH!' -and (Unlock).receiverCode -in 'patched', 'not-running') (($lg -split "`n" | Where-Object { $_ -match 'aaunlock' } | Select-Object -Last 3) -join ' / ')
    $o = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'tools\aa-unlock.ps1') restart -Script $standin -Serial $serial -AdbServerPort $AdbPort -Adb $adb 2>&1 | Out-String
    Check 'the script itself still refuses a restart without "force" during the session' ($o -match 'refused aa-session' -and (ImePid) -eq $pidOn) $o
    $o = & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'tools\aa-unlock.ps1') status -Script $standin -Serial $serial -AdbServerPort $AdbPort -Adb $adb 2>&1 | Out-String
    Check 'tools\aa-unlock.ps1 status says which code the stand-in runs' ($o -match "process $pidOn code patched") $o
    Session-Stop

    Say ''
    Say '-- A new start of the device with an Android Auto session already running (boot count changed, mount gone, stand-in on the original; Carkit woken by LOCKED_BOOT_COMPLETED)'
    $bc = [int]((Sh 'settings get global boot_count').Trim())
    Sh "am force-stop $Pkg" | Out-Null
    [void](Script-Remove)
    Sh "settings put global boot_count $($bc + 1)" | Out-Null
    # (the screen section restarted the stand-in twice in a row: Android's restart delay is then at 64 s, the next kill
    # within a minute of that restart would make it 256 s; after a minute it is back at 1 s)
    Start-Sleep 65
    Sh "$Su 0 kill -9 $(ImePid)" | Out-Null
    $pidJ = New-ImePid $pidOn 120
    $maps = Maps $pidJ
    Check "a pretend session runs, the stand-in runs the original (pid $pidJ, odex mapped)" ((Session-Start) -and $maps -match 'odex' -and -not (Mounted $imePath)) $maps
    Sh 'logcat -c' | Out-Null
    $before = AppLog
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    Sh "$Su 0 am broadcast --include-stopped-packages -a android.intent.action.LOCKED_BOOT_COMPLETED -n $Pkg/.core.BootReceiver" | Out-Null
    $ok = Wait-Until { $x = Unlock; $x.state -eq 'active' -and (ImePid) -ne $pidJ } 120
    $secs = [int]$t0.Elapsed.TotalSeconds
    $pidJ2 = Back-ImePid $pidJ
    Start-Sleep 3
    $lg = Since $before
    $lc = Sh 'logcat -d'
    $still = (Sh 'cat /proc/net/tcp /proc/net/tcp6') -match ':9D0B [0-9A-F:]+ 01 '
    Check "woken by LOCKED_BOOT_COMPLETED, applied and restarted at once although the session runs ($secs s, pid $pidJ -> $pidJ2), patched" ($ok -and $still -and $lg -match 'woken by android.intent.action.LOCKED_BOOT_COMPLETED' -and $lg -match 'aaunlock: apply\+restart\(force\): ok' -and $lc -match 'AAPATCH!' -and (Unlock).receiverCode -in 'patched', 'not-running') (($lg -split "`n" | Where-Object { $_ -match 'woken|aaunlock' } | Select-Object -Last 4) -join ' / ')
    Session-Stop

    Say ''
    Say '-- A script for another receiver build: refused every time, and tried again for ever (waits / 30 for the test)'
    $badText = [IO.File]::ReadAllText($standin) -replace 'ORIG_SHA=[0-9a-f]{64}', ('ORIG_SHA=' + ('0' * 64))
    $badB64 = [Convert]::ToBase64String((New-Object Text.UTF8Encoding $false).GetBytes($badText))
    $before = AppLog
    # the bad script first (while mounted and active Carkit does nothing with it), then the mount taken away with the
    # good copy still on the device: the next apply is the bad script's
    App-Set "--ei aaUnlockTestBackoffDiv 30 --es aaUnlockTestScriptB64 $badB64"
    Start-Sleep 2
    Check 'the other build''s script is taken while active (nothing done with it yet)' ((Unlock).state -eq 'active' -and (Unlock).scriptSha256 -ne $null) ''
    [void](Script-Remove)
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $states = New-Object 'System.Collections.Generic.HashSet[string]'
    $ok = Wait-Until { $x = Unlock; [void]$states.Add($x.state); $x.failures -ge 8 } 300
    $u = Unlock
    $wait = $u.retryAt - $u.lastAt
    Check "$($u.failures) failures in a row in $([int]$t0.Elapsed.TotalSeconds) s (the old code stopped after 5), still trying: state retry, never failed; wait $([int]($wait / 1000)) s (5 min / 30 at most)" ($ok -and $u.state -eq 'retry' -and -not $states.Contains('failed') -and $wait -le 10500 -and $u.retryAt -gt 0) "$(Js $u); states $($states -join ',')"
    Check 'the safety check holds: "receiver-changed", nothing mounted' ($u.lastError -match 'receiver-changed' -and -not $u.mounted -and -not (Mounted $imePath)) (Js $u)
    App-Set "--es aaUnlockTestScriptB64 $b64 --ei aaUnlockTestBackoffDiv 1"
    $t0 = [Diagnostics.Stopwatch]::StartNew()
    $ok = Wait-Until { $x = Unlock; $x.state -eq 'active' -and $x.mounted } 120
    Check "the right script again: active by itself at the next try ($([int]$t0.Elapsed.TotalSeconds) s; no `"Try again`")" ($ok -and (Mounted $imePath) -and (Unlock).failures -eq 0) (Js (Unlock))

    Say ''
    Say '-- The mount disappears while "ADB on request" has adbd off: Carkit lends itself adbd (0 -> 1), applies, gives it back (-> 0)'
    $before = AppLog
    # One root command on the device (the host loses ADB right after it): the stand-in is unmounted, then "ADB on
    # request" with no window, which switches adbd off; Carkit's own test rescue sets "always" again after 200 s.
    Sh "$Su 0 sh /data/local/tmp/carkit-aa-unlock.sh remove >/dev/null 2>&1; am broadcast -n $Receiver -a $Pkg.debug.SET --es adbMode request --ei adbTestRescueSec 200 --ei adbWindow 0" | Out-Null
    Start-Sleep 210
    [void](Wait-Until { (Sh 'echo up').Trim() -eq 'up' } 120)
    [void](Wait-Until { (App).service -eq $true } 30)
    $lg = Since $before
    $u = Unlock
    $tail = (($lg -split "`n" | Where-Object { $_ -match 'adbd|aaunlock' } | Select-Object -Last 8) -join ' / ')
    Check 'Carkit switched adbd on for the apply (0 -> 1) and off again (1 -> 0)' ($lg -match 'lent to the Android Auto patch: adb_enabled 0 -> 1' -and $lg -match 'given back by the Android Auto patch: adb_enabled 1 -> 0') $tail
    Check 'applied again while adbd was lent' ($u.state -eq 'active' -and $u.mounted -and (Mounted $imePath) -and $lg -match 'aaunlock: apply(\+restart(\(force\))?)?: ok') (Js $u)

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit before the restart of the device' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')

    Say ''
    Say '-- A real restart of the emulator (the mount goes away): applied and the stand-in restarted by itself'
    $before = AppLog
    $pidR = ImePid
    Adb reboot | Out-Null
    Start-Sleep 10
    Adb wait-for-device | Out-Null
    $sw = [Diagnostics.Stopwatch]::StartNew()
    while ((Sh 'getprop sys.boot_completed').Trim() -ne '1') { if ($sw.Elapsed.TotalMinutes -gt 6) { break }; Start-Sleep 3 }
    $ok = Wait-Until { $x = Unlock; $x.state -eq 'active' -and $x.receiverCode -eq 'patched' } 240
    $u = Unlock
    $lg = Since $before
    $woken = (($lg -split "`n" | Where-Object { $_ -match 'woken by' } | Select-Object -First 2 | ForEach-Object { $_ -replace '^.*? (up \d+s).*?(woken by \S+).*$', '$1 $2' }) -join ', ')
    $applied = ($lg -split "`n" | Where-Object { $_ -match 'aaunlock: apply' } | Select-Object -First 1)
    $lc = Sh 'logcat -d'
    Say "        ($woken; first apply: $($applied -replace '^.*? (up \d+s).*?aaunlock: (\S+ \S+).*$', '$1 $2'))"
    Check 'after the restart: applied, the stand-in restarted and running the patched code' ($ok -and $u.mounted -and (Mounted $imePath) -and $lg -match 'aaunlock: apply\+restart\(force\): ok' -and $lc -match 'AAPATCH!') (Js $u)

    Say ''
    Say '-- Switched off at the end (confirmed)'
    App-Set '--ez aaUnlock false --ez aaUnlockConfirmed true'
    $ok = Wait-Until { (Unlock).state -eq 'off' -and -not (Unlock).mounted } 90
    Check 'off: removed' ($ok -and -not (Mounted $imePath)) (Js (Unlock))

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit after the restart of the device' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-aaunlock.log"), (AppLog), (New-Object Text.UTF8Encoding $false))
}
finally {
    if ($name -eq $avd) { Adb emu kill | Out-Null }
    if (-not $emu.WaitForExit(40000)) { Stop-Process -Id $emu.Id -Force }
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $adb kill-server 2>&1 | Out-Null; $ErrorActionPreference = $old
    Start-Sleep 2
}
Say ''
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, with a stand-in: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-aaunlock.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
