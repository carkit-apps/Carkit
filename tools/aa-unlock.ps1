#requires -Version 5.1
<#
.SYNOPSIS
  The Android Auto receiver's runtime patch ("passenger can type while driving") from the laptop, over ADB.

.DESCRIPTION
    .\tools\aa-unlock.ps1 status   [-Full]        what is mounted, which code each receiver process runs, a session
    .\tools\aa-unlock.ps1 apply                   builds the patched copy on the head unit from its own APK (checked
                                                  byte for byte first) and bind-mounts it over the original (as root)
    .\tools\aa-unlock.ps1 restart  [-Force]       restarts the receiver so it loads what is mounted; refused while an
                                                  Android Auto session runs, unless -Force
    .\tools\aa-unlock.ps1 remove                  takes the mount away (restart afterwards to unload the patched code)
    .\tools\aa-unlock.ps1 authorize-carkit        adds Carkit's own ADB key to /data/misc/adb/adb_keys (as root), so
                                                  Carkit can re-apply the patch at every start by itself; only needed
                                                  if the head unit's adbd asks for a key at all

  Nothing in /system_ext is written; a restart of the head unit removes the mount by itself. The script that does
  the work is Carkit's (android\app\src\main\assets\aa-unlock\aa-unlock.sh); it is copied to /data/local/tmp/aa-unlock.sh and run with
  /system/xbin/su 0. It refuses to apply when the receiver's APK is not exactly the one it was made for.

  ADB must be open (the USB stick, or an "ADB on request" window). Own ADB server on port 5046 (-AdbServerPort) so
  that other tools' servers are not disturbed; Android user 10 for Carkit (-User). -Serial uses a device the ADB
  server already knows instead of connecting to -Car (for the emulator tests).

  The driver must never use Android Auto while driving. This is for the passenger.
#>
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('status', 'apply', 'restart', 'remove', 'authorize-carkit')]
    [string]$Op,
    [string]$Car,              # default: "car" in local.json
    [int]$AdbPort = 5566,
    [int]$AdbServerPort = 5046,
    [int]$User = 10,
    [string]$Serial,
    [switch]$Force,
    [switch]$Full,
    [string]$Script,            # default: Carkit's asset
    [string]$Adb                # default: the SDK's platform-tools\adb.exe
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
if (-not $Car) {
    $settings = Join-Path $Root 'local.json'
    if (Test-Path -LiteralPath $settings) { $Car = (Get-Content -LiteralPath $settings -Raw | ConvertFrom-Json).car }
    if (-not $Car) { throw 'Give the car''s address: -Car 192.168.1.23, or "car" in local.json.' }
}
if (-not $Script) { $Script = Join-Path $Root 'android\app\src\main\assets\aa-unlock\aa-unlock.sh' }
$Remote = '/data/local/tmp/aa-unlock.sh'
$Su = '/system/xbin/su'

function Find-Adb {
    if ($Adb) { return $Adb }
    $local = Join-Path $Root 'local.json'
    $dirs = @()
    if (Test-Path -LiteralPath $local) { $dirs += (Get-Content -LiteralPath $local -Raw | ConvertFrom-Json).androidSdk }
    $dirs += $env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')
    foreach ($d in $dirs | Where-Object { $_ }) {
        $a = Join-Path $d 'platform-tools\adb.exe'
        if (Test-Path -LiteralPath $a) { return $a }
    }
    $c = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($c) { return $c.Source }
    throw 'adb.exe not found: give -Adb, or set "androidSdk" in local.json.'
}

function Invoke-Adb([string[]]$Arguments) {
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $out = & $script:adbExe -P $AdbServerPort @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE }
    finally { $ErrorActionPreference = $old }
    return [pscustomobject]@{ Code = $code; Text = ($out -join "`n") }
}

function Invoke-Device([string[]]$Arguments) { return Invoke-Adb (@('-s', $script:target) + $Arguments) }

$script:adbExe = Find-Adb
$env:ADB_MDNS_AUTO_CONNECT = '0'
$connected = $false
if ($Serial) {
    $script:target = $Serial
} else {
    $script:target = "${Car}:$AdbPort"
    $c = Invoke-Adb @('connect', $script:target)
    if ($c.Text -notmatch 'connected to') { throw "ADB on $($script:target) does not answer ($($c.Text)). Open it first: the USB stick, or a window." }
    $connected = $true
}
try {
    if ($Op -eq 'authorize-carkit') {
        $r = Invoke-Device @('shell', 'am', 'broadcast', '--user', "$User", '-n', 'dev.ex5.carkit/.core.DebugReceiver', '-a', 'dev.ex5.carkit.debug.STATUS')
        $text = $r.Text.Replace('\/', '/')
        if ($text -notmatch '"adbKey":"([A-Za-z0-9+/=]{600,800}) carkit@ex5"') { throw "Carkit did not give its ADB key (is 0.6.6 or later installed and running for user $User?): $($r.Text)" }
        $line = "$($Matches[1]) carkit@ex5"
        $fp = if ($text -match '"fingerprint":"([0-9A-F:]+)"') { $Matches[1] } else { '?' }
        $sh = @"
K='$line'
F=/data/misc/adb/adb_keys
if [ -f "`$F" ] && grep -qF "`${K%% *}" "`$F"; then
    echo "aa-unlock: key already-authorised"
else
    new=0; [ -f "`$F" ] || new=1
    mkdir -p /data/misc/adb
    echo "`$K" >> "`$F" || { echo "aa-unlock: error cannot-write `$F"; echo "aa-unlock: done authorize failed"; exit 1; }
    if [ `$new = 1 ]; then chown system:shell "`$F"; chmod 640 "`$F"; restorecon "`$F" 2>/dev/null; fi
    echo "aa-unlock: key added"
fi
echo "aa-unlock: keys `$(grep -c . "`$F")"
echo "aa-unlock: done authorize ok"
"@
        $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('carkit-key-' + [guid]::NewGuid().ToString('N') + '.sh')
        [System.IO.File]::WriteAllText($tmp, $sh.Replace("`r`n", "`n"), (New-Object System.Text.UTF8Encoding $false))
        try {
            $p = Invoke-Device @('push', $tmp, '/data/local/tmp/carkit-key.sh')
            if ($p.Code -ne 0) { throw "push failed: $($p.Text)" }
        } finally { Remove-Item -LiteralPath $tmp -Force }
        $r = Invoke-Device @('shell', "$Su 0 sh /data/local/tmp/carkit-key.sh 2>&1; rm -f /data/local/tmp/carkit-key.sh")
        Write-Host $r.Text
        Write-Host "Carkit's key: fingerprint $fp"
        if ($r.Text -notmatch 'aa-unlock: done authorize ok') { exit 1 }
        return
    }

    if (-not (Test-Path -LiteralPath $Script)) { throw "No script at $Script." }
    $bytes = [System.IO.File]::ReadAllBytes($Script)
    if ([Array]::IndexOf($bytes, [byte]13) -ge 0) { throw "$Script has CR characters (it must have LF line ends for the car's sh)." }
    $sha = (Get-FileHash -Algorithm SHA256 -LiteralPath $Script).Hash.ToLower()
    $have = Invoke-Device @('shell', "sha256sum $Remote 2>/dev/null")
    if (-not $have.Text.StartsWith($sha)) {
        $p = Invoke-Device @('push', $Script, $Remote)
        if ($p.Code -ne 0) { throw "push failed: $($p.Text)" }
    }
    $arg = switch ($Op) {
        'restart' { if ($Force) { 'restart force' } else { 'restart' } }
        'status' { if ($Full) { 'status full' } else { 'status' } }
        default { $Op }
    }
    $r = Invoke-Device @('shell', "$Su 0 sh $Remote $arg 2>&1")
    Write-Host $r.Text
    if ($r.Text -notmatch "aa-unlock: done $Op ok") { exit 1 }
} finally {
    if ($connected) { Invoke-Adb @('disconnect', $script:target) | Out-Null }
}
