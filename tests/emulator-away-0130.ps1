#requires -Version 5.1
<#
.SYNOPSIS
  0.13.0, "Also away from home" on a throwaway Android 11 emulator, against a pretend car, a pretend webhook over HTTPS
  (tests\fake_webhook.py) and a pretend MQTT broker (tests\fake_broker.py).
.DESCRIPTION
    .\tests\emulator-away-0130.ps1 [-Apk <carkit apk>]
  The emulator (rooted, unlike the car) gets an authority made for this run in its system list and the name ha.test in its hosts
  file, so that Carkit's own checks of the certificate are what is tested. Pictures in docs-shots\<version>.
#>
param(
    [string]$Apk,
    [int]$EmuPort = 5722,
    [int]$AdbPort = 5193,
    [int]$VhalPort = 40410,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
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
$ossl = @('C:\Program Files\Git\mingw64\bin\openssl.exe', 'C:\Program Files\Git\usr\bin\openssl.exe') | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $ossl) { throw 'openssl (Git for Windows) not found.' }
$HookPort = $VhalPort + 4; $HookControl = $VhalPort + 5; $BrokerPort = $VhalPort + 6; $BrokerControl = $VhalPort + 7
foreach ($p in $VhalPort, $ControlPort, $HookPort, $HookControl, $BrokerPort, $BrokerControl, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ("aw-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_away_api30'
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
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; ha = $null } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Ha { return (App).ha }
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return (Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5) }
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
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text=(?:"([^"]+)"|''([^'']+)'')') | ForEach-Object { $_.Groups[1].Value + $_.Groups[2].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&' -replace '&#183;', [string][char]0xB7) }
function Page([string]$Section) { Sh "am start -W -n $Pkg/.MainActivity --es section $Section" | Out-Null; Start-Sleep 3 }
function Night([bool]$On) { Sh "cmd uimode night $(if ($On) { 'yes' } else { 'no' })" | Out-Null; Start-Sleep 4 }
function Tap-Text([string]$X, [string]$Text, [int]$Nth = 0) {
    $m = @([regex]::Matches($X, "text=`"$([regex]::Escape($Text))`"[^>]*?bounds=`"\[(\d+),(\d+)\]\[(\d+),(\d+)\]`""))
    if ($m.Count -le $Nth) { return $false }
    $g = $m[$Nth].Groups
    Sh "input tap $([int](([int]$g[1].Value + [int]$g[3].Value) / 2)) $([int](([int]$g[2].Value + [int]$g[4].Value) / 2))" | Out-Null
    return $true
}
function Drive { Car-Set 'gear=8&gearSelection=8' }
function Park { Car-Set 'gear=4&gearSelection=4' }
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
    $file = Join-Path $dir "away-$Name.png"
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
Say "Carkit 0.13.0, away from home, emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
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
    Adb root | Out-Null; Start-Sleep 5; Adb wait-for-device | Out-Null
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global heads_up_notifications_enabled 0' | Out-Null          # no "System UI isn't responding" over the page on a busy computer
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null
    Sh 'settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null

    # ---- certificates for this run: an authority, one for ha.test, one for another name, one of the server's own
    function OpenSsl { $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; try { & $ossl @args 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old } }
    $c = "$run\certs"; New-Item -ItemType Directory -Force $c | Out-Null
    [void](OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout "$c\ca.key" -out "$c\ca.pem" -days 30 -subj '/CN=Carkit test authority' -addext 'basicConstraints=critical,CA:TRUE')
    foreach ($n in 'ha.test', 'other.test') {
        "subjectAltName=DNS:$n`nbasicConstraints=CA:FALSE`nextendedKeyUsage=serverAuth" | Set-Content -Encoding ascii "$c\ext.txt"
        [void](OpenSsl req -newkey rsa:2048 -nodes -keyout "$c\$n.key" -out "$c\$n.csr" -subj "/CN=$n")
        [void](OpenSsl x509 -req -in "$c\$n.csr" -CA "$c\ca.pem" -CAkey "$c\ca.key" -CAcreateserial -out "$c\$n.pem" -days 20 -extfile "$c\ext.txt")
    }
    [void](OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout "$c\own.key" -out "$c\own.pem" -days 20 -subj '/CN=ha.test' -addext 'subjectAltName=DNS:ha.test')
    $hash = ((OpenSsl x509 -in "$c\ca.pem" -noout -subject_hash_old) -join '').Trim()
    if (-not (Test-Path "$c\other.test.pem") -or -not $hash) { throw 'the certificates for the test could not be made' }
    Adb push "$c\ca.pem" "/data/local/tmp/$hash.0" | Out-Null
    [IO.File]::WriteAllText("$c\hosts", "127.0.0.1 localhost`n::1 ip6-localhost`n10.0.2.2 ha.test`n")
    Adb push "$c\hosts" '/data/local/tmp/hosts' | Out-Null
    $o = Sh "mkdir -p /data/local/tmp/cac && cp /system/etc/security/cacerts/* /data/local/tmp/cac/ && mv /data/local/tmp/$hash.0 /data/local/tmp/cac/ && mount -t tmpfs tmpfs /system/etc/security/cacerts && cp /data/local/tmp/cac/* /system/etc/security/cacerts/ && chmod 644 /system/etc/security/cacerts/* && chcon u:object_r:system_file:s0 /system/etc/security/cacerts /system/etc/security/cacerts/* && chmod 644 /data/local/tmp/hosts && chcon u:object_r:system_file:s0 /data/local/tmp/hosts && mount -o bind /data/local/tmp/hosts /system/etc/hosts && echo done"
    Check 'the emulator trusts the test authority and knows ha.test' ($o -match 'done') $o

    # ---- the pretend webhook and broker
    $HaSecret = 'test-only-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
    $HookId = 'hook' + [guid]::NewGuid().ToString('N').Substring(0, 20)
    $HookUrl = "https://ha.test:$HookPort/api/webhook/$HookId"
    $fakes += Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\hook.txt" -RedirectStandardError "$run\hook-err.txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_webhook.py')`"", '--port', "$HookPort", '--control', "$HookControl",
            '--cert', "`"good=$c\ha.test.pem,$c\ha.test.key`"", '--cert', "`"other=$c\other.test.pem,$c\other.test.key`"", '--cert', "`"own=$c\own.pem,$c\own.key`"")
    $fakes += Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\broker.txt" -RedirectStandardError "$run\broker-err.txt" `
        -ArgumentList @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_broker.py')`"", '--port', "$BrokerPort", '--control', "$BrokerControl", '--user', 'carkit', '--password', $HaSecret)
    function Posts { return @((Invoke-RestMethod -Uri "http://127.0.0.1:$HookControl/posts" -TimeoutSec 5) | ForEach-Object { $_ }) }
    function Hook([string]$What) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$HookControl$What" -TimeoutSec 5 | Out-Null }
    function Retained { $h = @{}; (Invoke-RestMethod -Uri "http://127.0.0.1:$BrokerControl/retained" -TimeoutSec 5).PSObject.Properties | ForEach-Object { $h[$_.Name] = $_.Value }; return $h }
    function Body($P) { return ($P.body | ConvertFrom-Json) }
    function Post-Count { return @(Posts).Count }
    function HaLog { return (Sh "content read --uri content://$Pkg.logs/carkit-ha.log") }
    # Open connections to that port of this computer (state 06 = closed already, the system only remembers it)
    function Sockets([int]$Port) { return @((Sh 'cat /proc/net/tcp /proc/net/tcp6') -split "`n" | Where-Object { $_ -match (' [0-9A-F]+:{0:X4} (?!06)[0-9A-F]{{2}} ' -f $Port) }) }
    function Threads { return (Sh "p=`$(pidof ${Pkg}:ha); cat /proc/`$p/task/*/comm") }
    # the callback for the default network is one more request in ConnectivityService, of Carkit's uid
    # Only the live requests: the same dump also holds a history of those registered and released, each line with its time.
    function Default-Watched { $uid = [regex]::Match((Sh "dumpsys package $Pkg | grep userId="), 'userId=(\d+)').Groups[1].Value; return ([regex]::Matches((Sh 'dumpsys connectivity requests; dumpsys connectivity'), "(?m)^\s*uid/pid:$uid/\d+ NetworkRequest \[ TRACK_DEFAULT").Count -gt 0) }
    if (-not (Wait-Until { try { [void](Post-Count); [void](Retained); $true } catch { $false } } 20)) { throw 'the pretend webhook or broker did not start' }

    $r = Adb install -r -g $Apk
    Check "$(Split-Path -Leaf $Apk) installs" ($r -match 'Success') ($r -replace '\s+', ' ')
    foreach ($p in 'DUMP', 'PACKAGE_USAGE_STATS', 'WRITE_SECURE_SETTINGS') { Sh "pm grant $Pkg android.permission.$p" | Out-Null }
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --ez acceptForTest true --es adbMode always" | Out-Null
    Car-Set 'um=2&soc=63.4&gear=4&gearSelection=4'
    Page 'ha'
    Check 'it runs and is connected to the pretend car' (Wait-Until { (App).connected -eq $true } 90) ''
    if (-not (Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60)) { Sh 'svc wifi disable' | Out-Null; Start-Sleep 4; Sh 'svc wifi enable' | Out-Null; [void](Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60) }

    Say ''; Say '-- Off, as it comes'
    App-Set "--es wifiHome SomewhereElse --es haHost 10.0.2.2 --ei haPort $BrokerPort --ez haTls false --es haUser carkit --es haPass $HaSecret --ez haOn true"
    Check 'not on the home Wi-Fi' (Wait-Until { (Ha).state -eq 'not-home' } 60) (Json (Ha))
    $h = Ha
    Check 'off, no address' ($h.away -eq $false -and $h.awayAddress -eq $false -and $h.awayState -eq 'off') (Json $h)
    Start-Sleep 12
    Check 'nothing sent, no thread, the network not watched' ((Post-Count) -eq 0 -and (Threads) -match 'carkit-ha' -and (Threads) -notmatch 'carkit-ha-away' -and -not (Default-Watched)) (Threads)
    foreach ($n in $false, $true) { Night $n; Page 'ha'; Shot "off-$(if ($n) { 'dark' } else { 'light' })" }
    Night $false

    Say ''; Say '-- On the page'
    Page 'ha'
    $x = Screen-Text
    Check 'the card says what is sent and that the position is not' ((Texts $x) -match 'Never sent: the car.s position, speed, VIN, trips' -and (Texts $x) -match 'Off: only on your home Wi-Fi') (Texts $x)
    [void](Tap-Text $x 'Also away from home'); Start-Sleep 2
    $x = Screen-Text
    Check 'switched on: it asks for the address' ((Texts $x) -match 'Fill in the webhook address and Save' -and (Ha).away -eq $true -and (Ha).awayState -eq 'no-address') (Texts $x)
    Check 'still nothing sent' ((Post-Count) -eq 0) ''
    function Type-Address([string]$Text) {
        $x = Screen-Text
        if (-not (Tap-Text $x 'https://home.example.com/…')) { [void](Tap-Text $x 'Saved · type to change' 1) }
        Start-Sleep 1; Sh "input text '$Text'" | Out-Null; Start-Sleep 1; Sh 'input keyevent KEYCODE_ESCAPE' | Out-Null; Start-Sleep 1
    }
    Type-Address "http://ha.test:$HookPort/api/webhook/$HookId"
    $x = Screen-Text; [void](Tap-Text $x 'Save'); Start-Sleep 1
    $x = Screen-Text
    Check 'http:// is refused, and says why' ((Texts $x) -match 'It must start with https://' -and (Ha).awayAddress -eq $false) (Texts $x)
    Shot 'http-refused-light'
    [void](Tap-Text $x 'Discard'); Start-Sleep 1
    App-Set "--es haAwayUrl http://ha.test:$HookPort/x"
    Check 'over ADB neither' ((Ha).awayAddress -eq $false) ''
    Type-Address $HookUrl
    $x = Screen-Text
    [void](Tap-Text $x 'Save')
    Check 'the first message arrives' (Wait-Until { (Post-Count) -ge 1 } 30) (Json (Ha))
    $p = (Posts)[0]; $b = Body $p
    Check 'a POST of JSON to the address, by "Carkit/<version>"' ($p.method -eq 'POST' -and $p.path -eq "/api/webhook/$HookId" -and $p.type -eq 'application/json' -and $p.agent -eq "Carkit/$version") (Json $p)
    Check 'v 1, the prefix, the states as MQTT has them' ($b.v -eq 1 -and $b.prefix -eq 'carkit/ex5' -and $b.states.soc -eq '63.4' -and $b.states.gear -eq 'P' -and $b.states.plugged -eq 'OFF' -and @($b.PSObject.Properties).Count -eq 3) $p.body
    Check 'no entity that is off (cabin temperature, door lock), no command, no trip' (-not ($b.states.PSObject.Properties.Name | Where-Object { $_ -in 'cabin_temperature', 'door_lock', 'close_windows', 'trip', 'charge_voltage' })) $p.body
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-away-first.json"), $p.body, (New-Object Text.UTF8Encoding $false))
    Start-Sleep 2
    $x = Screen-Text
    Check 'the page: "Last sent <time>", the address not shown any more' ((Texts $x) -match 'Last sent \d\d:\d\d' -and (Texts $x) -match 'Saved . type to change' -and (Texts $x) -notmatch "$HookId|ha\.test") (Texts $x)
    foreach ($n in $false, $true) { Night $n; Page 'ha'; Shot "sending-$(if ($n) { 'dark' } else { 'light' })" }
    Night $false

    Say ''; Say '-- When it sends'
    [void](Wait-Until { (Ha).awayState -eq 'sending' } 30); Start-Sleep 6
    $n = Post-Count; $t = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000.0
    Drive
    Check 'a gear change goes at once' ((Wait-Until { (Post-Count) -gt $n } 15) -and (Body (Posts)[$n]).states.gear -eq 'D' -and (Posts)[$n].at - $t -lt 6) (Json (Posts)[-1])
    Say "        after $([math]::Round((Posts)[$n].at - $t, 1)) s: $((Posts)[$n].body)"
    $n = Post-Count; $at = (Posts)[-1].at
    foreach ($v in 63.2, 63.0, 62.8, 62.6) { Car-Set "soc=$v"; Start-Sleep 4 }
    Check 'the battery level waits' ((Post-Count) -eq $n) (Json (Posts)[-1])
    Check 'and goes with the minute, the latest value only' ((Wait-Until { (Post-Count) -gt $n } 70) -and (Body (Posts)[$n]).states.soc -eq '62.6' -and (Posts)[$n].at - $at -gt 58 -and (Posts)[$n].at - $at -lt 66) (Json (Posts)[-1])
    Say "        $([math]::Round((Posts)[$n].at - $at, 1)) s after the one before: $((Posts)[$n].body)"

    Say ''; Say '-- A redirect, a wrong certificate'
    Hook '/answer?code=302'; $n = Post-Count; Park
    Check 'a redirect: a failure, and not followed' ((Wait-Until { (Ha).awayState -eq 'waiting' -and (Ha).awayError -match '302' } 20) -and -not (@(Posts) | Where-Object { $_.path -eq '/elsewhere' -or $_.method -ne 'POST' })) (Json (Ha))
    foreach ($m in $false, $true) { Night $m; Page 'ha'; Shot "failed-$(if ($m) { 'dark' } else { 'light' })" }
    Night $false
    Hook '/answer?code=200'; $n = Post-Count
    Check 'taken again: everything is sent, as it is now' ((Wait-Until { (Post-Count) -gt $n } 120) -and (Body (Posts)[-1]).states.gear -eq 'P' -and (Body (Posts)[-1]).states.soc -eq '62.6' -and (Body (Posts)[-1]).states.plugged) (Json (Posts)[-1])
    foreach ($w in @('own', 'a certificate the server made itself'), @('other', 'a certificate for another name')) {
        [void](Wait-Until { (Ha).awayState -eq 'sending' } 30); Start-Sleep 5
        Hook "/cert?name=$($w[0])"; $n = Post-Count
        if ($w[0] -eq 'own') { Drive } else { Park }
        Check "$($w[1]): refused, nothing sent" ((Wait-Until { (Ha).awayState -eq 'waiting' -and (Ha).awayError -eq "the server's certificate isn't trusted" } 30) -and (Post-Count) -eq $n) (Json (Ha))
        Hook '/cert?name=good'
        Check 'the right one again: it goes on' (Wait-Until { (Ha).awayState -eq 'sending' -and (Post-Count) -gt $n } 120) (Json (Ha))
    }

    Say ''; Say '-- Networks'
    $n = Post-Count
    Sh 'svc wifi disable; svc data disable' | Out-Null
    Check 'no network: no attempt' ((Wait-Until { (Ha).awayState -eq 'no-network' } 40)) (Json (Ha))
    $n = Post-Count; Drive; Start-Sleep 12
    Check 'nothing sent meanwhile' ((Post-Count) -eq $n -and (Ha).awayState -eq 'no-network') (Json (Ha))
    Sh 'svc data enable' | Out-Null
    Check 'mobile data alone: the gear goes out over it' ((Wait-Until { (Post-Count) -gt $n } 60) -and (Body (Posts)[$n]).states.gear -eq 'D') (Json (Ha))
    # A Wi-Fi without internet: Android's own look for it fails, while the webhook itself could be reached, so an attempt would arrive.
    Sh 'svc data disable; for k in https_url http_url fallback_url; do settings put global captive_portal_$k http://10.0.2.2:9/none; done; settings put global captive_portal_other_fallback_urls http://10.0.2.2:9/none; svc wifi enable' | Out-Null
    [void](Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60)
    Start-Sleep 15
    $nc = [regex]::Match((Sh 'dumpsys connectivity'), 'NetworkAgentInfo[^\r\n]*WIFI[^\r\n]*').Value
    Check '(the Wi-Fi is connected, and Android finds no internet on it)' ((OnHome) -and $nc -and $nc -notmatch 'VALIDATED[&\s]') ([regex]::Match($nc, 'Capabilities: \S+').Value)
    $n = Post-Count; Park; Start-Sleep 20
    Check 'connected without internet: no attempt either' ((Post-Count) -eq $n -and (Ha).awayState -eq 'no-network') (Json (Ha))
    Sh 'for k in https_url http_url fallback_url other_fallback_urls; do settings delete global captive_portal_$k; done; svc wifi disable; svc data enable' | Out-Null
    Check 'internet again: the gear goes out' ((Wait-Until { (Post-Count) -gt $n } 90) -and (Body (Posts)[$n]).states.gear -eq 'P') (Json (Ha))
    Drive; Sh 'svc wifi enable' | Out-Null
    [void](Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60)

    Say ''; Say '-- The address stays secret'
    $status = Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.STATUS"
    $files = Sh "cat /data/media/*/Android/data/$Pkg/files/logs/*.log"
    $logcat = Sh "logcat -d --pid=`$(pidof $Pkg); logcat -d --pid=`$(pidof ${Pkg}:ha)"
    Check 'not in the status, the log files or Carkit''s logcat' ($status -match 'awayAddress' -and $files -match 'away from home: sent' -and $logcat -match 'away from home' -and "$status$files$logcat" -notmatch "$HookId|ha\.test") ''
    $where = Sh "grep -rl $HookId /data/user/0/$Pkg /data/media/0/Android/data/$Pkg"
    Check 'only in Carkit''s private settings file, beside the password' ($where.Trim() -match "^/data/user/0/$Pkg/shared_prefs/ha\.xml$") $where

    Say ''; Say '-- Home'
    $n = Post-Count
    App-Set '--es wifiHome AndroidWifi --ez homeAllowOpenForTest true'
    Check 'on the home Wi-Fi: MQTT, as before' (Wait-Until { (Ha).state -eq 'connected' } 90) (Json (Ha))
    Check 'and the webhook rests, the network not watched' ((Ha).awayState -eq 'home' -and (Wait-Until { -not (Default-Watched) } 10)) (Json (Ha))
    $n = Post-Count; Park; Start-Sleep 12
    $r = Retained
    Check '(the look at open connections works: it sees the one to the broker)' ((Sockets $BrokerPort).Count -ge 1) ''
    Check 'a gear change goes over MQTT only' ((Post-Count) -eq $n -and $r['carkit/ex5/state/gear'] -eq 'P' -and $r['carkit/ex5/status'] -eq 'online') (Json $r['carkit/ex5/state/gear'])
    $mqtt = @($r.Keys | Where-Object { $_ -like 'carkit/ex5/state/*' } | ForEach-Object { $_.Substring('carkit/ex5/state/'.Length) } | Sort-Object) -join ' '
    $hook = @((Body (Posts)[0]).states.PSObject.Properties.Name) + @(@(Posts) | ForEach-Object { (Body $_).states.PSObject.Properties.Name }) | Where-Object { $_ } | Sort-Object -Unique
    Check 'the same entities on both ways' (($hook -join ' ') -eq $mqtt) "webhook: $($hook -join ' '); MQTT: $mqtt"
    Page 'ha'; Shot 'home-light'
    App-Set '--es wifiHome SomewhereElse'
    Check 'away again: everything, at once' ((Wait-Until { (Post-Count) -gt $n } 30) -and (Body (Posts)[$n]).states.soc) (Json (Ha))
    $first = (Posts)[$n].at; $n = Post-Count
    Check 'and once more 2 minutes later, after the last will could have come' ((Wait-Until { (Post-Count) -gt $n } 140) -and (Body (Posts)[$n]).states.soc) (Json (Posts)[-1])

    Say ''; Say '-- Off again'
    Page 'ha'; $x = Screen-Text; [void](Tap-Text $x 'Also away from home')
    Check 'switched off on the page' (Wait-Until { (Ha).away -eq $false -and (Ha).awayState -eq 'off' } 15) (Json (Ha))
    $n = Post-Count; Drive; Start-Sleep 15
    Check 'nothing sent, no thread, the network not watched; the address is kept' ((Post-Count) -eq $n -and (Threads) -notmatch 'carkit-ha-away' -and -not (Default-Watched) -and (Ha).awayAddress) (Threads)
    Check 'no connection to the webhook is left open' ((Sockets $HookPort).Count -eq 0) ((Sockets $HookPort) -join ' / ')
    $sw = [Diagnostics.Stopwatch]::StartNew()
    Check 'the threads Android keeps for its connections (idle) are gone within 7 minutes' (Wait-Until { (Threads) -notmatch 'OkHttp' } 420) (Threads)
    Say "        after $([int]$sw.Elapsed.TotalSeconds) s more; Okio's idle watchdog thread still there: $((Threads) -match 'Okio')"
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-away-bridge.log"), (HaLog), (New-Object Text.UTF8Encoding $false))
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
Say $(if ($failed) { "FAILED: $failed of $($passed + $failed) checks." } else { "All $passed checks passed (on an emulator, against a pretend car: nothing here was tried on the car)." })
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-away.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
