#requires -Version 5.1
<#
.SYNOPSIS
  0.8.7: the update from 0.8.6, Home Assistant with its encrypted connection, the home location with its map, and
  pictures of every page 0.8.7 changes, on a throwaway Android 11 emulator (2560 x 1600, 160 dpi, as the car).

.DESCRIPTION
    .\tests\emulator-ha-087.ps1 [-OldApk dist\carkit-0.8.6.apk]        (after .\build.ps1; about 20 minutes)

  Two pretend brokers (tests\fake_broker.py), an open one on 1883 and an encrypted one on 8883 whose
  certificate is for a name (broker.test), signed by an authority made for this run. The emulator (rooted, unlike the car)
  gets that authority in its system list and the name in its hosts file. Checked: 0.8.6 connected in the open is switched over
  by itself after the update; the address entered: not switched, "Use broker.test" offered and used; a renewed certificate; a
  certificate made by the server itself: nothing sent, its fingerprint, "Trust it"; a server that stops encrypting: no
  connection rather than an open one; a server without TLS: "Not encrypted: your server offers no TLS". The map pictures
  come from openstreetmap.org (a public square in Amsterdam, not anybody's home). Ports 1883 and 8883 of this computer
  must be free (127.0.0.1 only).
#>
param(
    [string]$Apk,
    [string]$OldApk,
    [int]$EmuPort = 5748,
    [int]$AdbPort = 5198,
    [int]$VhalPort = 40180,
    [switch]$Keep
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false } catch { }     # what adb prints is UTF-8, whatever the console says
$Root = Split-Path -Parent $PSScriptRoot
$Image = 'system-images\android-30\google_apis\x86_64'
$Pkg = 'dev.ex5.carkit'
$Receiver = "$Pkg/.core.DebugReceiver"
$ControlPort = $VhalPort + 1
if ($EmuPort -in 5566, 5037, 5046, 5041 -or $AdbPort -in 5566, 5037, 5046, 5041) { throw 'Ports 5566, 5046 and 5041 are not for this test.' }

if (-not $Apk) {
    $Apk = (Get-ChildItem -LiteralPath (Join-Path $Root 'dist') -Filter 'carkit-*.apk' | Where-Object { $_.Name -notmatch '-wip' } | Sort-Object LastWriteTime | Select-Object -Last 1).FullName
    if (-not $Apk) { throw 'No dist\carkit-*.apk: run .\build.ps1 first.' }
}
$Apk = (Resolve-Path -LiteralPath $Apk).Path
if (-not $OldApk) { $OldApk = Join-Path $Root 'dist\carkit-0.8.6.apk' }
$OldApk = (Resolve-Path -LiteralPath $OldApk).Path
$ossl = @('C:\Program Files\Git\mingw64\bin\openssl.exe', 'C:\Program Files\Git\usr\bin\openssl.exe') | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $ossl) { throw 'openssl (Git for Windows) not found.' }
$mainSdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools\adb.exe')) } | Select-Object -First 1
$SdkRoot = @('D:\Android\sdk-extra', $mainSdk) | Where-Object { Test-Path (Join-Path $_ $Image) } | Select-Object -First 1
if (-not $SdkRoot) { throw "No SDK folder with $Image found." }
$emulator = @((Join-Path $SdkRoot 'emulator\emulator.exe'), (Join-Path $mainSdk 'emulator\emulator.exe')) | Where-Object { Test-Path $_ } | Select-Object -First 1
$adb = Join-Path $mainSdk 'platform-tools\adb.exe'
if (-not (Test-Path "$SdkRoot\platform-tools")) { cmd /c mklink /J "$SdkRoot\platform-tools" "$mainSdk\platform-tools" | Out-Null }
$python = (& py -3 -I -c 'import sys; print(sys.executable)').Trim()
foreach ($p in $VhalPort, $ControlPort, ($VhalPort + 4), ($VhalPort + 5), ($VhalPort + 6), 1883, 8883, $EmuPort, ($EmuPort + 1), $AdbPort) {
    if (Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction SilentlyContinue) { throw "Port $p on this computer is in use." }
}

$base = if (Test-Path 'D:\') { 'D:\Temp\carkit-emu' } else { Join-Path $env:TEMP 'carkit-emu' }
$run = Join-Path $base ('ha-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$avdHome = Join-Path $run 'avd'; $avd = 'carkit_ha087_api30'
New-Item -ItemType Directory -Force "$avdHome\$avd.avd", "$run\tmp" | Out-Null
@('avd.ini.encoding=UTF-8', "path=$avdHome\$avd.avd", 'target=android-30') | Set-Content -Encoding ascii "$avdHome\$avd.ini"
@('avd.ini.encoding=UTF-8', 'abi.type=x86_64', 'hw.cpu.arch=x86_64', 'hw.cpu.ncore=4', 'hw.ramSize=2560', 'disk.dataPartition.size=3G',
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
    if (-not $m.Success) { return [pscustomobject]@{ service = $false; awake = [pscustomobject]@{ state = '' } } }
    return ($m.Groups[1].Value | ConvertFrom-Json)
}
function Awake { return (App).awake }
function App-Set([string]$Extras) { Sh "am broadcast -f 0x10000000 -n $Receiver -a $Pkg.debug.SET $Extras" | Out-Null }
function Car-Set([string]$Query) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$ControlPort/set?$Query" -TimeoutSec 5 | Out-Null }
function Car { return (Invoke-RestMethod -Uri "http://127.0.0.1:$ControlPort/state" -TimeoutSec 5) }
function Sets-Since([int]$From) { $s = @((Car).sets); if ($s.Count -le $From) { return @() }; return @($s[$From..($s.Count - 1)]) }
function Set-Text($Sets) { return (@($Sets | Where-Object { $_ } | ForEach-Object { "$($_.name)=$($_.ints -join ',')" }) -join ' ') }
function Climate-Since([int]$From) { return @(Sets-Since $From | Where-Object { $_.name -eq 'climatePower' }) }
# from usage mode 1: how many seconds until the pretend car was back in 2 (the last time it was)
function Gap { $l = @((Car).umLog); if ($l.Count -lt 2 -or $l[-1][1] -ne 2) { return 999 }; return [math]::Round($l[-1][0] - $l[-2][0], 1) }
function Hold-Again { Car-Set 'um=1'; [void](Wait-Until { (Awake).usageMode -eq 1 } 15); App-Set '--ez awakeOn true' }
function Requests-Since([int]$From) { return @(Sets-Since $From | Where-Object { $_.name -eq 'transmitUsageMode' }) }
function AppLog { return (Sh "content read --uri content://$Pkg.logs/carkit.log") }
function OnHome { return ((Sh 'cmd wifi status') -match 'connected to "?AndroidWifi') }
# "... isn't responding", from the start on a busy computer, lies over the page: Wait closes it. Never for Carkit itself.
function Wait-Tapped([string]$X) {
    if ($X -notmatch "isn(&apos;|')t responding" -or $X -match "Carkit isn(&apos;|')t") { return $false }
    $m = [regex]::Match($X, 'text="Wait"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $false }
    $g = $m.Groups; Sh "input tap $([int](([int]$g[1].Value + [int]$g[3].Value) / 2)) $([int](([int]$g[2].Value + [int]$g[4].Value) / 2))" | Out-Null
    Start-Sleep 1
    return $true
}
function Screen-Text {
    foreach ($try in 1..10) {
        $x = Sh 'uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml'
        if ($x -match '<hierarchy' -and -not (Wait-Tapped $x)) { return $x }
        Start-Sleep 2
    }
    return $x
}
# uiautomator puts a text with quotes in it between apostrophes
function Texts([string]$X) { return ((@([regex]::Matches($X, 'text=(?:"([^"]+)"|''([^'']+)'')') | ForEach-Object { $_.Groups[1].Value + $_.Groups[2].Value }) -join ' | ') -replace '&quot;', '"' -replace '&apos;', "'" -replace '&amp;', '&' -replace '&#183;', [string][char]0xB7) }
function Page([string]$Section) { Sh "am start -W -n $Pkg/.MainActivity --es section $Section" | Out-Null; Start-Sleep 3 }
function Night([bool]$On) { Sh "cmd uimode night $(if ($On) { 'yes' } else { 'no' })" | Out-Null; Start-Sleep 4 }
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
function Shot([string]$Name) {
    $file = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.$Name.png")
    [void](Screen-Text)
    Sh 'screencap -p /data/local/tmp/sc.png' | Out-Null
    Adb pull /data/local/tmp/sc.png $file | Out-Null
    Sh 'rm -f /data/local/tmp/sc.png' | Out-Null
    $script:shots += $file
    Say "        shot $file"
}

function Tap-Text([string]$X, [string]$Text) {
    $m = [regex]::Match($X, 'text="' + [regex]::Escape($Text) + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $false }
    $cx = ([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2; $cy = ([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2
    Sh "input tap $cx $cy" | Out-Null
    Start-Sleep 1
    return $true
}
# the same picture by day and by night: Shot-Both name { how to get there }
function Shot-Both([string]$Name, [scriptblock]$Go) { Night $false; & $Go | Out-Null; Shot "$Name-day"; Night $true; & $Go | Out-Null; Shot "$Name-night"; Night $false }
function OpenSsl { $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; try { & $ossl @args 2>&1 | ForEach-Object { "$_" } } finally { $ErrorActionPreference = $old } }
$fakes = @()
$badging = (& (Join-Path (Get-ChildItem -LiteralPath (Join-Path $mainSdk 'build-tools') -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Sort-Object Name | Select-Object -Last 1).FullName 'aapt2.exe') dump badging $Apk) -join "`n"
if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'" -or $Matches[1] -ne $Pkg) { throw "$Apk is not $Pkg." }
$version = $Matches[3]
Say "Carkit 0.8.7: update, Home Assistant and encryption, home location, pictures: emulator check, $(Get-Date -Format 'yyyy-MM-dd HH:mm')"
Say "apk     $Apk"
Say "        sha256 $((Get-FileHash -Algorithm SHA256 -LiteralPath $Apk).Hash.ToLower()), $Pkg $version (code $($Matches[2]))"

# Its own Wi-Fi. By default the Wi-Fi of ALL emulators on a computer comes from one helper (netsimd.exe) that belongs to the
# first one started and is found through %LOCALAPPDATA%\Temp\netsim.ini; with others starting and stopping, the head unit was
# left associated without an address (the Home Assistant part of the 0.8.6 run failed on it). With a folder of its own there,
# this emulator starts a helper of its own.
New-Item -ItemType Directory -Force "$run\Temp" | Out-Null
$keepEnv = $env:TEMP, $env:TMP, $env:TMPDIR, $env:LOCALAPPDATA
$env:TEMP = $env:TMP = $env:TMPDIR = "$run\Temp"; $env:LOCALAPPDATA = $run
$emu = Start-Process $emulator -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\emulator-out.txt" -RedirectStandardError "$run\emulator-err.txt" `
    -ArgumentList "-avd $avd -no-window -no-boot-anim -no-snapshot -port $EmuPort -gpu swiftshader_indirect"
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
    # Google's own apps take more than half of this emulator's processor time and Carkit uses none of them: off, in this throwaway emulator
    Sh 'for p in com.google.android.gms com.google.android.googlequicksearchbox com.google.android.apps.messaging com.google.android.youtube com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.android.vending com.google.android.apps.wellbeing com.google.android.music com.google.android.videos com.google.android.calendar com.android.chrome; do pm disable-user --user 0 $p; done' | Out-Null

    # ---- certificates for this run: an authority, a server certificate for broker.test and its renewal, one of the server's own
    $c = "$run\certs"; New-Item -ItemType Directory -Force $c | Out-Null
    [void](OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout "$c\ca.key" -out "$c\ca.pem" -days 30 -subj '/CN=Carkit test authority' -addext 'basicConstraints=critical,CA:TRUE')
    "subjectAltName=DNS:broker.test`nbasicConstraints=CA:FALSE`nextendedKeyUsage=serverAuth" | Set-Content -Encoding ascii "$c\ext.txt"
    foreach ($n in 'first', 'renewed') {
        [void](OpenSsl req -newkey rsa:2048 -nodes -keyout "$c\$n.key" -out "$c\$n.csr" -subj '/CN=broker.test')
        [void](OpenSsl x509 -req -in "$c\$n.csr" -CA "$c\ca.pem" -CAkey "$c\ca.key" -CAcreateserial -out "$c\$n.pem" -days 20 -extfile "$c\ext.txt")
    }
    [void](OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout "$c\own.key" -out "$c\own.pem" -days 3650 -subj '/CN=mosquitto')
    $print = ((OpenSsl x509 -in "$c\own.pem" -noout -fingerprint -sha256) -join '') -replace '.*=', '' -replace '\s', ''
    $hash = ((OpenSsl x509 -in "$c\ca.pem" -noout -subject_hash_old) -join '').Trim()
    if (-not (Test-Path "$c\renewed.pem") -or $print.Length -ne 95) { throw 'the certificates for the test could not be made' }

    # ---- the emulator's system list and hosts file (the emulator is rooted; the car is not and needs none of this)
    Adb root | Out-Null; Start-Sleep 5; Adb wait-for-device | Out-Null
    $isrg = Sh 'ls /system/etc/security/cacerts/6187b673.0'
    Check 'Android 11''s own list has ISRG Root X1 (Let''s Encrypt)' ($isrg -match '^/system/etc/security/cacerts/6187b673\.0') $isrg
    Adb push "$c\ca.pem" "/data/local/tmp/$hash.0" | Out-Null
    [IO.File]::WriteAllText("$c\hosts", "127.0.0.1 localhost`n::1 ip6-localhost`n10.0.2.2 broker.test`n")
    Adb push "$c\hosts" '/data/local/tmp/hosts' | Out-Null
    $o = Sh "mkdir -p /data/local/tmp/cac && cp /system/etc/security/cacerts/* /data/local/tmp/cac/ && mv /data/local/tmp/$hash.0 /data/local/tmp/cac/ && mount -t tmpfs tmpfs /system/etc/security/cacerts && cp /data/local/tmp/cac/* /system/etc/security/cacerts/ && chmod 644 /system/etc/security/cacerts/* && chcon u:object_r:system_file:s0 /system/etc/security/cacerts /system/etc/security/cacerts/* && chmod 644 /data/local/tmp/hosts && chcon u:object_r:system_file:s0 /data/local/tmp/hosts && mount -o bind /data/local/tmp/hosts /system/etc/hosts && echo done"
    Check 'the emulator trusts the test authority and knows broker.test' ($o -match 'done') $o
    Adb reverse 'tcp:40004' "tcp:$VhalPort" | Out-Null

    # ---- the brokers
    $HaSecret = 'test-only-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
    $OpenControl = $VhalPort + 5; $TlsControl = $VhalPort + 6
    $script:tlsBroker = $null
    function Start-Broker([int]$Port, [int]$Control, [string]$Cert) {
        $a = @('-I', '-X', 'utf8', "`"$(Join-Path $PSScriptRoot 'fake_broker.py')`"", '--port', "$Port", '--control', "$Control", '--user', 'carkit', '--password', $HaSecret)
        if ($Cert) { $a += @('--tls-cert', "`"$c\$Cert.pem`"", '--tls-key', "`"$c\$Cert.key`"") }
        $p = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput "$run\broker-$Port.txt" -RedirectStandardError "$run\broker-$Port-err.txt" -ArgumentList $a
        $script:fakes += $p
        if (-not (Wait-Until { try { [void](Invoke-RestMethod -Uri "http://127.0.0.1:$Control/clients" -TimeoutSec 3); $true } catch { $false } } 20)) { throw "the pretend broker on $Port did not start" }
        return $p
    }
    # what the broker on 8883 shows: a certificate's name, 'open' (no TLS), or '' (nobody there)
    function Tls-Broker([string]$Shows) {
        if ($script:tlsBroker -and -not $script:tlsBroker.HasExited) { Stop-Process -Id $script:tlsBroker.Id -Force; [void]$script:tlsBroker.WaitForExit(5000) }
        $script:tlsBroker = $null
        if ($Shows) { $script:tlsBroker = Start-Broker 8883 $TlsControl $(if ($Shows -eq 'open') { '' } else { $Shows }) }
    }
    function Clients([int]$Control) { return ((Invoke-RestMethod -Uri "http://127.0.0.1:$Control/clients" -TimeoutSec 5) | ConvertTo-Json -Compress -Depth 5) }
    function Ha { return (App).ha }
    function Ha-Text { return ((Ha) | Select-Object state, host, port, tls, tlsLine, tlsOffer, tlsFound, pinned, lastError, home | ConvertTo-Json -Compress) }
    [void](Start-Broker 1883 $OpenControl '')
    Tls-Broker 'first'

    Say ''
    Say '-- The update from 0.8.6, connected in the open to broker.test'
    $r = Adb install -r -g $OldApk
    Check 'Carkit 0.8.6 installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Sh 'logcat -b crash -c' | Out-Null
    Sh 'input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; svc power stayon true; settings put system screen_off_timeout 1800000' | Out-Null
    Sh 'settings put global hide_error_dialogs 1; settings put global animator_duration_scale 0; settings put global window_animation_scale 0; settings put global transition_animation_scale 0' | Out-Null
    Sh "am broadcast --include-stopped-packages -f 0x10000000 -n $Receiver -a $Pkg.debug.SET --es adbMode always" | Out-Null
    Car-Set 'um=1&plug=18&chargeState=2&soc=60&powerKw=3.3&currentA=14.3&voltage=230'
    Page 'ha'
    $ok = Wait-Until { (App).connected -eq $true } 60
    Check 'it runs and is connected to the pretend car' $ok ''
    function Ensure-Wifi {
        # connected with an address (Carkit counts a Wi-Fi without one as not connected)
        if ((Sh 'ip -4 addr show wlan0') -match 'inet \d') { return $true }
        foreach ($try in 1..3) {
            Say '      (the emulator''s Wi-Fi had no address: switched off and on again)'
            Sh 'svc wifi disable' | Out-Null; Start-Sleep 4; Sh 'svc wifi enable' | Out-Null
            if (Wait-Until { (Sh 'ip -4 addr show wlan0') -match 'inet \d' } 60) { Start-Sleep 3; return $true }
        }
        return $false
    }
    Check 'the emulator is on its Wi-Fi with an address' (Ensure-Wifi) (Sh 'cmd wifi status; ip addr show wlan0')
    App-Set "--es wifiHome AndroidWifi --ez homeAllowOpenForTest true --es haHost broker.test --ei haPort 1883 --es haUser carkit --es haPass $HaSecret --ez haOn true"
    $ok = Wait-Until { (Ha).state -eq 'connected' } 90
    Check '0.8.6 is connected in the open (port 1883)' ($ok -and (Ha).tls -eq $false) (Ha-Text)
    $r = Adb install -r -g $Apk
    Sh "am broadcast -n $Pkg/.core.DebugReceiver -a $Pkg.debug.SET --ez acceptForTest true" | Out-Null
    Check 'the update installs' ($r -match 'Success') ($r -replace '\s+', ' ')
    Page 'ha'
    $ok = Wait-Until { $x = Ha; $x.state -eq 'connected' -and $x.tls -eq $true } 120
    $h = Ha
    Check 'once after the update, at home: tested, the certificate trusted for broker.test, switched over by itself: port 8883, encrypted' `
        ($ok -and $h.host -eq 'broker.test' -and $h.port -eq 8883 -and (AppLog) -match 'the server encrypts and its certificate is trusted for broker\.test: switched to the encrypted connection, port 8883') (Ha-Text)
    Check 'the log says that no user name or password goes with the test' ((AppLog) -match 'test for TLS \(not tested yet\): broker\.test, port 1883 and 8883; no user name or password is sent') ''
    $t = Texts (Screen-Text)
    Check 'the page: "Connected - Encrypted" and "On - Carkit switched it on, because your server offers it"' ($t -match 'Connected .{1,3} Encrypted' -and $t -match 'Carkit switched it on, because your server offers it') $t
    Shot-Both 'ha-encrypted' { Page 'ha' }
    Shot-Both 'ha-encrypted-lower' { Page 'ha'; Scroll-To 'Charge current' }

    Say ''
    Say '-- The certificate is renewed'
    Tls-Broker 'renewed'
    Start-Sleep 3
    $ok = Wait-Until { (Ha).state -eq 'connected' -and (Clients $TlsControl) -match 'carkit' } 150
    Check 'a new certificate from the same authority: connected again by itself, encrypted' ($ok -and (Ha).tls) "$(Ha-Text); $(Clients $TlsControl)"

    Say ''
    Say '-- The address entered, the certificate for a name'
    App-Set '--es haHost 10.0.2.2 --ei haPort 1883 --ez haTls false'
    App-Set '--es haHost 10.0.2.2 --ei haPort 1883'
    $ok = Wait-Until { $x = Ha; $x.tlsFound -eq 'other-name' -and $x.state -eq 'connected' } 60
    $h = Ha
    Check 'not switched by itself: still in the open, "your server''s certificate is for broker.test, not for 10.0.2.2", "Use broker.test" offered' `
        ($ok -and $h.tls -eq $false -and $h.port -eq 1883 -and $h.tlsOffer -eq 'use-name' -and $h.tlsLine -eq 'Not encrypted yet: your server''s certificate is for broker.test, not for 10.0.2.2') (Ha-Text)
    Shot-Both 'ha-use-name' { Page 'ha'; Scroll-To 'Use broker.test' }
    Page 'ha'
    $x = Scroll-To 'Use broker.test'
    $tapped = Tap-Text $x 'Use broker.test'
    $ok = Wait-Until { $y = Ha; $y.state -eq 'connected' -and $y.tls -and $y.host -eq 'broker.test' } 60
    Check 'the button "Use broker.test": connected encrypted to broker.test, port 8883' ($tapped -and $ok -and (Ha).port -eq 8883) (Ha-Text)
    Page 'ha'
    $t = Texts (Screen-Text)
    Check 'the page shows the name and the port' ($t -match 'broker\.test' -and $t -match '8883' -and $t -match 'Connected .{1,3} Encrypted') $t

    Say ''
    Say '-- The server shows a certificate of its own instead'
    Tls-Broker 'own'
    $ok = Wait-Until { $x = Ha; $x.tlsFound -eq 'self-signed' -and $x.state -eq 'waiting' } 150
    $h = Ha
    Check 'refused, not connected in the open; the reason said; its fingerprint offered to be trusted' `
        ($ok -and $h.tls -and $h.tlsLine -match '^On, but it doesn.t work: the server shows a certificate it made itself' -and $h.tlsOffer -eq 'trust' -and (Clients $TlsControl) -notmatch 'carkit') "$(Ha-Text); $(Clients $TlsControl)"
    Shot-Both 'ha-trust' { Page 'ha'; Scroll-To 'Trust it' }
    Page 'ha'
    $x = Scroll-To 'Trust it'
    $flat = ((Texts $x) -replace '&#10;', ':' -replace '\s', '')
    Check 'the fingerprint on the screen is the certificate''s (as openssl shows it)' ($flat.Contains($print) -or $flat.Replace('::', ':').Contains($print)) "openssl: $print; screen: $(Texts $x)"
    $tapped = Tap-Text $x 'Trust it'
    $ok = Wait-Until { $y = Ha; $y.state -eq 'connected' -and $y.pinned } 60
    Check '"Trust it": connected, with that certificate and no other' ($tapped -and $ok -and (Ha).tlsLine -match 'only with the certificate you trusted') (Ha-Text)
    Shot-Both 'ha-trusted' { Page 'ha'; Scroll-To 'Only the certificate you trusted' }

    Say ''
    Say '-- The server stops encrypting'
    Tls-Broker 'open'
    $ok = Wait-Until { $x = Ha; $x.tlsFound -eq 'no-tls' -and $x.state -eq 'waiting' } 150
    Start-Sleep 25
    Check 'no connection rather than an open one; "On, but it doesn''t work: ..."; nothing reached the broker' `
        ($ok -and (Ha).tls -and (Ha).tlsLine -match '^On, but it doesn.t work: the server' -and (Clients $TlsControl) -notmatch 'carkit' -and (Clients $OpenControl) -notmatch '"connected":\s*true') "$(Ha-Text); $(Clients $TlsControl)"

    Say ''
    Say '-- A server without TLS'
    Tls-Broker ''
    App-Set '--es haPin none --es haHost 10.0.2.2 --ei haPort 1883 --ez haTls false'
    App-Set '--es haHost 10.0.2.2 --ei haPort 1883'
    # (a busy computer may let the test's 6 s pass: Carkit then says "Not tested: no answer in time" and tests again by itself)
    $ok = Wait-Until { $x = Ha; $x.tlsFound -eq 'no-tls' -and $x.state -eq 'connected' } 240
    Check 'connected in the open, and said so: "Not encrypted: your server offers no TLS"' ($ok -and (Ha).tls -eq $false -and (Ha).tlsLine -eq 'Not encrypted: your server offers no TLS') (Ha-Text)
    Shot-Both 'ha-not-encrypted' { Page 'ha' }

    Say ''
    Say '-- The Charging switch, the charge status, the next full charge, the charge current; power, current and voltage'
    function Broker([string]$Path) { return Invoke-RestMethod -Uri "http://127.0.0.1:$OpenControl$Path" -TimeoutSec 5 }
    # a busy computer makes the emulator miss its Wi-Fi's beacons and drop it for half a minute: a command sent then is lost, as from a real server
    function Broker-Publish([string]$Topic, [string]$Payload) { [void](Wait-Until { (Ha).state -eq 'connected' } 120); Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$OpenControl/publish?topic=$([uri]::EscapeDataString($Topic))&payload=$([uri]::EscapeDataString($Payload))&retain=0" -TimeoutSec 5 | Out-Null }
    function Retained { $h = @{}; (Broker '/retained').PSObject.Properties | ForEach-Object { $h[$_.Name] = $_.Value }; return $h }
    function HaLog { return (Sh "content read --uri content://$Pkg.logs/carkit-ha.log") }
    function J($s) { if ($s) { return ($s | ConvertFrom-Json) } else { return [pscustomobject]@{} } }
    App-Set '--es haSensorOn charge_current_limit'; App-Set '--es haSensorOn charge_current'; App-Set '--es haSensorOn charge_voltage'
    Car-Set 'plug=18&chargeState=2&acSwitch=1&powerKw=3.3&currentA=14.3&voltage=230&soc=60&um=1'
    $ok = Wait-Until { $r = Retained; $r['carkit/ex5/state/charge_status'] -eq 'charging' -and $r['carkit/ex5/state/charging_switch'] -eq 'ON' -and $r['carkit/ex5/state/charge_voltage'] -eq '230' } 120
    $r = Retained
    Check 'charging: status "charging", the switch ON, power 3.3 kW, current 14.3 A, voltage 230 V' `
        ($ok -and [double]$r['carkit/ex5/state/charge_power'] -eq 3.3 -and [double]$r['carkit/ex5/state/charge_current'] -ge 14) (($r.Keys | Where-Object { $_ -match 'state/charg' } | ForEach-Object { "$_=$($r[$_])" }) -join ' ')
    # stopped, but the car goes on saying 1.5 kW
    Car-Set 'chargeState=25&powerKw=1.5&currentA=6.6&voltage=229'
    $ok = Wait-Until { $r = Retained; [double]$r['carkit/ex5/state/charge_power'] -eq 0 -and [double]$r['carkit/ex5/state/charge_current'] -eq 0 -and [double]$r['carkit/ex5/state/charge_voltage'] -eq 0 } 120
    $r = Retained
    Check 'not charging while the car goes on saying 1.5 kW: power, current and voltage 0 in Home Assistant' $ok (($r.Keys | Where-Object { $_ -match 'state/charg' } | ForEach-Object { "$_=$($r[$_])" }) -join ' ')
    Page 'overview'
    $t = Texts (Screen-Text)
    Check 'and no 1.5 kW on Carkit''s Overview' ($t -notmatch '1\.5.{0,3}kW') $t
    Shot-Both 'overview-stopped' { Page 'overview' }
    Car-Set 'chargeState=2&powerKw=3.3&currentA=14.3&voltage=230'
    [void](Wait-Until { (Retained)['carkit/ex5/state/charge_status'] -eq 'charging' } 120)
    $r = Retained
    $sw = J $r['homeassistant/switch/carkit_ex5/charging_switch/config']
    $cs = J $r['homeassistant/sensor/carkit_ex5/charge_status/config']
    $nf = J $r['homeassistant/sensor/carkit_ex5/next_full_charge/config']
    $cc = J $r['homeassistant/number/carkit_ex5/charge_current_limit/config']
    $all = @($sw, $cs, $nf, $cc)
    Check 'discovery: switch "Charging" (mdi:ev-station), enum "Charge status" (6 values), date "Next full charge", number "Charge current" (A, 5 to 32); all four with the availability topic' `
        ($sw.name -eq 'Charging' -and $sw.icon -eq 'mdi:ev-station' -and $sw.command_topic -eq 'carkit/ex5/cmd/charging_switch' -and $cs.device_class -eq 'enum' -and @($cs.options).Count -eq 6 -and $nf.device_class -eq 'date' -and $cc.name -eq 'Charge current' -and $cc.unit_of_measurement -eq 'A' -and $cc.min -eq 5 -and $cc.max -eq 32 -and @($all | Where-Object { $_.availability_topic -ne 'carkit/ex5/status' }).Count -eq 0) `
        (($all | ForEach-Object { $_ | ConvertTo-Json -Compress -Depth 4 }) -join ' / ')
    Check 'next_full_charge is a date (yyyy-MM-dd) and the charge current reads 32 (the pretend car''s 32.0)' ($r['carkit/ex5/state/next_full_charge'] -match '^\d{4}-\d\d-\d\d$' -and $r['carkit/ex5/state/charge_current_limit'] -eq '32') "next $($r['carkit/ex5/state/next_full_charge']), current $($r['carkit/ex5/state/charge_current_limit'])"
    $n = @((Car).sets).Count
    Broker-Publish 'carkit/ex5/cmd/charging_switch' 'OFF'
    $ok = Wait-Until { $x = Retained; $x['carkit/ex5/state/charge_status'] -eq 'paused' -and $x['carkit/ex5/state/charging_switch'] -eq 'OFF' } 120
    $ac = @(Sets-Since $n | Where-Object { $_.name -eq 'acSwitch' })
    Check 'the Charging switch OFF from Home Assistant: the manual stop (AC charging switch 0), charge_status "paused", the switch OFF; logged in both processes' `
        ($ok -and $ac.Count -eq 1 -and $ac[0].ints[0] -eq 0 -and (AppLog) -match 'MANUAL STOP sent \(Home Assistant\)' -and (AppLog) -match 'Home Assistant set: charging_switch = OFF' -and (HaLog) -match 'command from Home Assistant: charging_switch = OFF') `
        "sets: $(Set-Text (Sets-Since $n)); status $((Retained)['carkit/ex5/state/charge_status'])"
    $n = @((Car).sets).Count
    Broker-Publish 'carkit/ex5/cmd/charging_switch' 'ON'
    $ok = Wait-Until { $x = Retained; $x['carkit/ex5/state/charge_status'] -eq 'charging' -and $x['carkit/ex5/state/charging_switch'] -eq 'ON' } 120
    $ac = @(Sets-Since $n | Where-Object { $_.name -eq 'acSwitch' })
    Check 'the Charging switch ON: Carkit''s resume (AC charging switch 1), charging again, charge_status "charging"' `
        ($ok -and $ac.Count -eq 1 -and $ac[0].ints[0] -eq 1 -and (AppLog) -match 'RESUME sent \(Home Assistant\)') "sets: $(Set-Text (Sets-Since $n)); status $((Retained)['carkit/ex5/state/charge_status'])"
    $n = @((Car).sets).Count
    Broker-Publish 'carkit/ex5/cmd/charging_switch' 'OFF'
    [void](Wait-Until { (Retained)['carkit/ex5/state/charge_status'] -eq 'paused' } 120)
    Car-Set 'soc=97.3'
    Start-Sleep 5
    Check 'stopped by Home Assistant at 97.3 % (under the 98 % limit, not at it): still "paused"' ((Retained)['carkit/ex5/state/charge_status'] -eq 'paused') "$((Retained)['carkit/ex5/state/charge_status'])"
    Car-Set 'soc=98.2'
    $ok = Wait-Until { (Retained)['carkit/ex5/state/charge_status'] -eq 'full' } 120
    Check 'at 98.2 % (at the limit in force): "full", whoever stopped it' $ok "$((Retained)['carkit/ex5/state/charge_status'])"
    $n = @((Car).sets).Count
    Broker-Publish 'carkit/ex5/cmd/charging_switch' 'ON'
    [void](Wait-Until { (AppLog) -match 'the charge limit answered "at-limit"' } 60)
    Start-Sleep 3
    Check 'the Charging switch ON at the limit: nothing sent (the resume refuses at the limit), the switch stays OFF' `
        (@(Sets-Since $n | Where-Object { $_.name -eq 'acSwitch' }).Count -eq 0 -and (Retained)['carkit/ex5/state/charging_switch'] -eq 'OFF' -and (AppLog) -match 'the charge limit answered "at-limit"') "sets: $(Set-Text (Sets-Since $n))"
    $n = @((Car).sets).Count
    Broker-Publish 'carkit/ex5/cmd/charge_current_limit' '16'
    Broker-Publish 'carkit/ex5/cmd/charge_current_limit' '40'
    [void](Wait-Until { (HaLog) -match 'REFUSED: charge_current_limit = "40"' } 60)
    Start-Sleep 3
    $cur = @(Sets-Since $n | Where-Object { $_.prop -eq 0x21607272 })
    Check 'the charge current 16 from Home Assistant: CHARGE_FUNC_CHARGING_CURRENT 0x21607272 = 16.0 written once (float), logged; 40 refused' `
        ($cur.Count -eq 1 -and $cur[0].floats[0] -eq 16 -and (AppLog) -match 'Home Assistant set: charge_current_limit = 16 A: CHARGE_FUNC_CHARGING_CURRENT \(0x21607272\) = 16\.0 handed' -and (HaLog) -match 'REFUSED: charge_current_limit = "40"') "sets: $(($cur | ConvertTo-Json -Compress))"
    Car-Set 'plug=10&powerKw=0&currentA=0&chargeState=0'
    $ok = Wait-Until { (Retained)['carkit/ex5/state/charge_status'] -eq 'unplugged' } 120
    Check 'unplugged: charge_status "unplugged"' $ok "$((Retained)['carkit/ex5/state/charge_status'])"
    App-Set '--ez haOn false'

    Say ''
    Say '-- The home location: set to here, learnt, the map (Dam square, Amsterdam: a public place)'
    Car-Set 'um=2&gear=4'
    App-Set '--es aaHome ""'
    Shot-Both 'home-network' { Page 'wifi' }
    Page 'wifi'
    $x = Scroll-To 'Home location'
    [void](Tap-Text $x (([char]0x53).ToString() + 'et to here' + [char]0x2026))
    $x = Screen-Text; $t = Texts $x
    # (the emulator's satellites answer within a second: "Looking for satellites" and giving up are in the desk tests)
    Check 'the dialog opens and says that it looks for satellites, or how accurate the position is' ($t -match 'Set the home location to here' -and $t -match 'Looking for satellites|Accurate to') $t
    Adb emu geo fix 4.8926 52.3731 | Out-Null
    $ok = Wait-Until { Adb emu geo fix 4.8926 52.3731 | Out-Null; (Texts (Screen-Text)) -match 'Accurate to \d+ m: good enough' } 60
    $x = Screen-Text
    Check 'a position from the (pretend) satellites: "Accurate to N m: good enough"' $ok (Texts $x)
    Shot 'set-to-here-day'
    Night $true; Adb emu geo fix 4.8926 52.3731 | Out-Null; Start-Sleep 2
    $x = Screen-Text
    if ((Texts $x) -notmatch 'Set the home location to here') { Page 'wifi'; $x = Scroll-To 'Home location'; [void](Tap-Text $x ('Set to here' + [char]0x2026)) }
    [void](Wait-Until { Adb emu geo fix 4.8926 52.3731 | Out-Null; (Texts (Screen-Text)) -match 'good enough' } 60)
    Shot 'set-to-here-night'
    Night $false
    Page 'wifi'; $x = Scroll-To 'Home location'; $x = Screen-Text
    if ((Texts $x) -notmatch 'Set the home location to here') { [void](Tap-Text $x ('Set to here' + [char]0x2026)) }
    [void](Wait-Until { Adb emu geo fix 4.8926 52.3731 | Out-Null; (Texts (Screen-Text)) -match 'good enough' } 60)
    [void](Tap-Text (Screen-Text) 'Set to here')
    $ok = Wait-Until { (App).aa.homeSetBy -eq 'card' } 15
    $a = (App).aa
    Check 'set: the position with its accuracy' ($ok -and [math]::Abs($a.homeLat - 52.3731) -lt 0.0005 -and $a.homeAccuracyM -gt 0 -and $a.homeAccuracyM -le 25 -and (AppLog) -match 'home set on the card to the position now: 52\.37\d+, 4\.89\d+, accurate to \d+ m') ($a | ConvertTo-Json -Compress)
    Page 'wifi'; $x = Scroll-To 'Home location'
    $t = Texts $x
    Check 'the page: "Set by you on ... (today). Accurate to about N m"' ($t -match 'Set by you on \d+ \w+ \(today\)\. Accurate to about \d+ m') $t
    Shot-Both 'home-location' { Page 'wifi'; Scroll-To 'openstreetmap.org' }
    Page 'wifi'; $x = Scroll-To 'Show on a map'
    [void](Tap-Text $x 'Show on a map')
    $ok = Wait-Until { $y = Texts (Screen-Text); $y -match 'Your home location' -and $y -notmatch 'Loading the map' } 60
    $t = Texts (Screen-Text)
    Check 'the map loads, all of it, with the circle and the dot explained' ($ok -and $t -match 'the car counts as at home here, within 150 m' -and $t -match 'accurate to about \d+ m' -and $t -notmatch 'could not be loaded') $t
    Shot 'home-map-day'
    [void](Tap-Text (Screen-Text) 'Close')
    Night $true; Page 'wifi'; $x = Scroll-To 'Show on a map'; [void](Tap-Text $x 'Show on a map')
    [void](Wait-Until { $y = Texts (Screen-Text); $y -match 'Your home location' -and $y -notmatch 'Loading the map' } 60)
    Shot 'home-map-night'
    [void](Tap-Text (Screen-Text) 'Close')
    Night $false
    $files = Sh "find /data/data/$Pkg /data/user_de/0/$Pkg /sdcard/Android/data/$Pkg -newermt '-10 minutes' -type f 2>/dev/null"
    Check 'nothing of the map on disk (no png, no http cache)' ($files -notmatch '\.png|cache/') $files
    Sh 'svc wifi disable; svc data disable' | Out-Null
    [void](Wait-Until { (Sh 'dumpsys connectivity | grep -c "NetworkAgentInfo{"') -match '^0' } 20); Start-Sleep 3
    Page 'wifi'; $x = Scroll-To 'Show on a map'; [void](Tap-Text $x 'Show on a map')
    $t = Texts (Screen-Text)
    Check 'without internet: said, nothing asked' ($t -match 'The car has no internet now, and the map needs it') $t
    [void](Tap-Text (Screen-Text) 'Close')
    Sh 'svc data enable' | Out-Null
    Sh 'settings put secure location_mode 0' | Out-Null
    Page 'wifi'; $x = Scroll-To 'Home location'; [void](Tap-Text $x ('Set to here' + [char]0x2026))
    $t = Texts (Screen-Text)
    Check 'location switched off in the car: said' ($t -match 'Location is switched off') $t
    Sh 'input keyevent KEYCODE_BACK' | Out-Null
    Sh 'settings put secure location_mode 3' | Out-Null

    Say ''
    Say '-- Pictures of the other pages 0.8.7 changes'
    Car-Set 'plug=18&chargeState=2&powerKw=7.0&currentA=30.4&voltage=230&soc=72&acSwitch=1'
    Shot-Both 'overview-charging' { Page 'overview' }
    Page 'trip'; $t = Texts (Screen-Text)
    Check 'the Trip meter page is not in the public build (0.10.0)' ($t -notmatch 'Trip meter') $t
    Shot-Both 'android-auto' { Page 'aa' }
    Shot-Both 'charging' { Page 'charge' }
    Shot-Both 'adb' { Page 'adb' }
    Shot-Both 'settings' { Page 'settings' }

    $crashes = @((Sh 'logcat -d -v brief -b crash') -split "`n" | Where-Object { $_ -match [regex]::Escape($Pkg) })
    Check 'no crash of Carkit' ($crashes.Count -eq 0) (($crashes | Select-Object -First 5) -join ' / ')
    [IO.File]::WriteAllText([IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-ha.log"), (AppLog) + "`n==== carkit-ha.log`n" + (HaLog), (New-Object Text.UTF8Encoding $false))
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
$txt = [IO.Path]::Combine((Split-Path -Parent $Apk), "carkit-$version.emulator-ha.txt")
[IO.File]::WriteAllLines($txt, $report, (New-Object Text.UTF8Encoding $false))
Write-Host "report  $txt"
if ($Keep) { Write-Host "kept    $run" } else {
    foreach ($try in 1..6) { Remove-Item -LiteralPath $run -Recurse -Force -ErrorAction SilentlyContinue; if (-not (Test-Path -LiteralPath $run)) { break }; Start-Sleep 5 }
}
if ($failed) { exit 1 }
