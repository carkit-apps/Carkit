#requires -Version 5.1
<#
.SYNOPSIS
  0.10.1: the terms before the first use (ConsentActivity, core/Consent), on a running Android 11 emulator. NEVER for the car.
.DESCRIPTION
    .\tests\emulator-consent-0101.ps1 -Serial emulator-5662 [-AdbPort 5097] [-Older dist\carkit-0.10.0.apk]     (about 2 minutes)
  -Older: a version from before the terms (0.10.0 or older); 0.10.1 and later wait for the acceptance themselves.
  A new install: the page comes, nothing runs before the yes (by the icon, the charging button, a command, a restart
  message), Close and Back leave, Accept works only with the tick, then Carkit opens and it is not asked again.
  An update over -Older: Carkit goes on working, and asks at the next opening. Pictures by day and night in dist\.
#>
param([Parameter(Mandatory = $true)][string]$Serial, [int]$AdbPort = 5037, [string]$Apk, [string]$Older, [string]$Adb = 'D:\Android\sdk-extra\platform-tools\adb.exe')
if ($Serial -notmatch '^emulator-\d+$') { throw 'Only for an emulator.' }
$root = Split-Path $PSScriptRoot; $pkg = 'dev.ex5.carkit'; $env:ANDROID_ADB_SERVER_PORT = "$AdbPort"
if (-not $Apk) { $Apk = Get-ChildItem (Join-Path $root 'dist') -Filter 'carkit-*.apk' | Where-Object Name -notmatch '-own' | Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName }
function Adb { $o = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; & $Adb -s $Serial @args 2>&1 | ForEach-Object { "$_" }; $ErrorActionPreference = $o }
function Sh([string]$c) { (Adb shell $c) -join "`n" }
$script:ok = 0; $script:bad = 0
function Check([string]$n, $c, [string]$d = '') { if ($c) { $script:ok++; "PASS  $n" } else { $script:bad++; "FAIL  $n   $d" } }
function Running { (Sh "dumpsys activity services $pkg") -match "ServiceRecord\{[^}]*$([regex]::Escape($pkg))/" }   # not Google's own last ANR, which the dump lists for every package
function Top { (Sh 'dumpsys activity activities | grep -m1 mResumedActivity').Trim() }
function Ui { Sh 'uiautomator dump /data/local/tmp/u.xml >/dev/null; cat /data/local/tmp/u.xml' }
function Tap([string]$t) {
    $m = [regex]::Match((Ui), "<node [^>]*?text=`"$([regex]::Escape($t))[^`"]*`"[^>]*?bounds=`"\[(\d+),(\d+)\]\[(\d+),(\d+)\]`"")
    if (-not $m.Success) { return $false }
    $g = $m.Groups; Adb shell input tap ([int](([int]$g[1].Value + [int]$g[3].Value) / 2)) ([int](([int]$g[2].Value + [int]$g[4].Value) / 2)) | Out-Null; Start-Sleep 2; return $true
}
function Open { Sh "am start -n $pkg/.MainActivity -a android.intent.action.MAIN -c android.intent.category.LAUNCHER" | Out-Null; Start-Sleep 3 }
function Shot([string]$n) { Sh 'screencap -p /data/local/tmp/s.png' | Out-Null; Adb pull /data/local/tmp/s.png (Join-Path $root "dist\consent-$n.png") | Out-Null }
$yes = 'Accept and continue'

Adb root | Out-Null; Adb wait-for-device | Out-Null
Adb uninstall $pkg | Out-Null
Sh 'cmd uimode night no; svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard' | Out-Null
$r = (Adb install -g $Apk) -join ' '; Check 'a new install' ($r -match 'Success') $r
Sh "am broadcast -n $pkg/.core.BootReceiver -a android.intent.action.MY_PACKAGE_REPLACED" | Out-Null
Sh "am broadcast -n $pkg/.core.DebugReceiver -a $pkg.debug.SET --ez enabled true" | Out-Null
Start-Sleep 2; Check 'a restart message and a command start nothing' (-not (Running))
Sh "am start -n $pkg/.ChargingButtonUnknown -a android.intent.action.MAIN" | Out-Null; Start-Sleep 3
Check 'the charging button asks for the terms' ((Top) -match 'ConsentActivity') (Top)
Check '... and starts nothing' (-not (Running))
Adb shell input keyevent KEYCODE_BACK | Out-Null; Start-Sleep 2
Check 'Back leaves the app' ((Top) -notmatch $pkg) (Top)
Open; Check 'the icon asks for the terms' ((Top) -match 'ConsentActivity') (Top)
Shot 'day'
[void](Tap $yes)
Check 'Accept does nothing without the tick' ((Top) -match 'ConsentActivity' -and -not (Running)) (Top)
[void](Tap 'Close'); Check 'Close leaves the app' ((Top) -notmatch $pkg) (Top)
Open; [void](Tap 'I have read this'); Sh 'cmd uimode night yes' | Out-Null; Start-Sleep 3
Check 'day to night keeps the tick' ((Ui) -match 'checked="true"')
Shot 'night'; Sh 'cmd uimode night no' | Out-Null; Start-Sleep 2
Check 'still nothing runs' (-not (Running))
[void](Tap $yes); Start-Sleep 2
Check 'after the yes Carkit opens' ((Top) -match 'MainActivity') (Top)
Check '... and works' (Running)
Shot 'after'
Sh "am force-stop $pkg" | Out-Null; Open; Check 'it is not asked again' ((Top) -match 'MainActivity') (Top)
if ($Older) {
    Adb uninstall $pkg | Out-Null
    $r = (Adb install -g $Older) -join ' '; Check 'the older version installs' ($r -match 'Success') $r
    Open; $r = (Adb install -r -g $Apk) -join ' '; Check 'the update installs over it' ($r -match 'Success') $r
    Start-Sleep 5; Check 'after the update Carkit works without a question' (Running)
    Open; Check 'the next opening asks' ((Top) -match 'ConsentActivity') (Top)
    [void](Tap 'Close'); Check '... Close: Carkit goes on working' ((Running) -and (Top) -notmatch $pkg) (Top)
    Open; [void](Tap 'I have read this'); [void](Tap $yes); Start-Sleep 1; Check '... Accept opens Carkit' ((Top) -match 'MainActivity') (Top)
}
Check 'no crash' (-not ((Sh 'logcat -d -b crash') -match $pkg)) (Sh 'logcat -d -b crash | tail -12')
Adb uninstall $pkg | Out-Null
"$($script:ok) ok, $($script:bad) failed"; if ($script:bad) { exit 1 }
