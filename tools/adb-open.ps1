#requires -Version 5.1
<#
.SYNOPSIS
  "ADB on request" from the laptop: fetch the car's secret once, then open, extend, close or look at the ADB window.

.DESCRIPTION
    .\tools\adb-open.ps1 fetch  [-Car 192.168.1.23]          once, while ADB is open (the USB stick, or a window):
                                                              reads the secret from Carkit over ADB and writes it to
                                                              SECRETS in the Carkit folder (one line ADB_SECRET=<hex>)
    .\tools\adb-open.ps1 open   [-Minutes 30] [-Car ...]      opens ADB (port 5566) for that many minutes
    .\tools\adb-open.ps1 extend [-Minutes 30]                 the window ends no sooner than now + minutes
    .\tools\adb-open.ps1 close                                closes ADB now
    .\tools\adb-open.ps1 status                               is a window open, and until when

  The car answers on TCP 29090, only on the home Wi-Fi (Carkit's "ADB on request"). The protocol is in android\app\src\main\java\dev\ex5\carkit\adb\AdbRequest.java.

  SECRETS is the key to the car's ADB: never commit it, never share it. (A new secret is made on the car's card,
  "New secret"; fetch again afterwards.)

  fetch uses its own ADB server on port 5046 (-AdbServerPort) so it does not disturb other tools' servers, and Android
  user 10 (-User; the car's driver profile). It only reads: nothing on the car is changed.

  With "secretsTool" in local.json (a program that keeps secrets elsewhere, e.g. in an encrypted file) the secret is
  read from it and stored in it, and there is no SECRETS file: <tool> folder carkit prints a temporary folder with
  SECRETS in it, <tool> done <folder> removes that, <tool> store carkit <file> keeps a new one. -Secrets goes before it.
#>
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('fetch', 'open', 'extend', 'close', 'status')]
    [string]$Op,
    [string]$Car,              # default: "car" in local.json
    [int]$Minutes = 30,
    [int]$Port = 29090,
    [int]$AdbPort = 5566,
    [int]$AdbServerPort = 5046,
    [int]$User = 10,
    [string]$Secrets,           # default: SECRETS in the Carkit folder
    [string]$Adb                # default: the SDK's platform-tools\adb.exe
)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
if (-not $Car) {
    $settings = Join-Path $Root 'local.json'
    if (Test-Path -LiteralPath $settings) { $Car = (Get-Content -LiteralPath $settings -Raw | ConvertFrom-Json).car }
    if (-not $Car) { throw 'Give the car''s address: -Car 192.168.1.23, or "car" in local.json.' }
}
$secretsTool = $null
if (-not $Secrets) {
    $settings = Join-Path $Root 'local.json'
    if (Test-Path -LiteralPath $settings) { $secretsTool = (Get-Content -LiteralPath $settings -Raw | ConvertFrom-Json).secretsTool }
    if ($secretsTool -and -not [IO.Path]::IsPathRooted($secretsTool)) { $secretsTool = Join-Path $Root $secretsTool }
    $Secrets = Join-Path $Root 'SECRETS'
}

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

function Read-Secret {
    if ($secretsTool) {
        $given = & py -3 $secretsTool folder carkit | Select-Object -Last 1
        if ($LASTEXITCODE -ne 0 -or -not $given) { throw "$secretsTool did not give the secret." }
        try { return (Read-SecretFile (Join-Path $given 'SECRETS')) } finally { & py -3 $secretsTool done $given }
    }
    return (Read-SecretFile $Secrets)
}

function Read-SecretFile([string]$Secrets) {
    if (-not (Test-Path -LiteralPath $Secrets)) { throw "No $Secrets yet: run '.\tools\adb-open.ps1 fetch' once while ADB is open." }
    foreach ($line in Get-Content -LiteralPath $Secrets) {
        if ($line -match '^\s*ADB_SECRET\s*=\s*([0-9a-fA-F]{64})\s*$') { return $Matches[1].ToLowerInvariant() }
    }
    throw "$Secrets has no line ADB_SECRET=<64 hex characters>."
}

function ConvertFrom-Hex([string]$Hex) {
    $b = New-Object byte[] ($Hex.Length / 2)
    for ($i = 0; $i -lt $b.Length; $i++) { $b[$i] = [Convert]::ToByte($Hex.Substring(2 * $i, 2), 16) }
    return ,$b
}

function Get-Mac([byte[]]$Key, [string]$Text) {
    $h = New-Object System.Security.Cryptography.HMACSHA256 -ArgumentList (, $Key)
    try { $m = $h.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Text)) } finally { $h.Dispose() }
    return (($m | ForEach-Object { $_.ToString('x2') }) -join '')
}

if ($Op -eq 'fetch') {
    $script:adbExe = Find-Adb
    $target = "${Car}:$AdbPort"
    $c = Invoke-Adb @('connect', $target)
    if ($c.Text -notmatch 'connected to') { throw "ADB on $target does not answer ($($c.Text)). Open it first: the USB stick, or a window." }
    try {
        $r = Invoke-Adb @('-s', $target, 'shell', 'content', 'read', '--user', "$User", '--uri', 'content://dev.ex5.carkit.secrets/adb')
        if ($r.Text -notmatch 'ADB_SECRET=([0-9a-f]{64})') { throw "Carkit did not give the secret: $($r.Text)" }
        $hex = $Matches[1]
        if ($secretsTool) {
            $folder = Join-Path $env:TEMP ('carkit-' + [guid]::NewGuid().ToString('N'))
            New-Item -ItemType Directory -Path $folder | Out-Null
            try {
                $file = Join-Path $folder 'SECRETS'
                [System.IO.File]::WriteAllText($file, "ADB_SECRET=$hex`n", (New-Object System.Text.UTF8Encoding $false))
                & py -3 $secretsTool store carkit $file
                if ($LASTEXITCODE -ne 0) { throw "$secretsTool did not store the secret." }
            } finally { Remove-Item -LiteralPath $folder -Recurse -Force }
        } else {
            [System.IO.File]::WriteAllText($Secrets, "ADB_SECRET=$hex`n", (New-Object System.Text.UTF8Encoding $false))
            Write-Host "The secret is in $Secrets. Never commit or share it."
        }
    } finally {
        Invoke-Adb @('disconnect', $target) | Out-Null
    }
    return
}

# open / extend / close / status
$m = [Math]::Max(1, [Math]::Min(240, $Minutes))
$minutesText = $m.ToString([System.Globalization.CultureInfo]::InvariantCulture)
$key = ConvertFrom-Hex (Read-Secret)
$client = New-Object System.Net.Sockets.TcpClient
try {
    $task = $client.ConnectAsync($Car, $Port)
    if (-not $task.Wait(5000)) { throw "No answer from ${Car}:$Port within 5 s (is the car on the home Wi-Fi, with ADB on request switched on?)." }
    $client.ReceiveTimeout = 10000
    $stream = $client.GetStream()
    $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
    $writer = New-Object System.IO.StreamWriter($stream, (New-Object System.Text.UTF8Encoding $false))
    $writer.NewLine = "`n"
    $hello = $reader.ReadLine()
    if ($hello -notmatch '"app"\s*:\s*"carkit"' -or $hello -notmatch '"nonce"\s*:\s*"([0-9a-f]{32})"') { throw "Not Carkit's answer: $hello" }
    $nonce = $Matches[1]
    $mac = Get-Mac $key "$nonce|$Op|$minutesText"
    $writer.WriteLine('{"op":"' + $Op + '","minutes":' + $minutesText + ',"mac":"' + $mac + '"}')
    $writer.Flush()
    $answer = $reader.ReadLine()
} finally {
    $client.Close()
}
if (-not $answer) { throw 'The car closed the connection without an answer.' }
$a = $answer | ConvertFrom-Json
if (-not $a.ok) { Write-Host "Refused: $($a.error)"; exit 1 }
if ($a.open) {
    $until = [DateTimeOffset]::FromUnixTimeMilliseconds([long]$a.until).LocalDateTime
    Write-Host ("ADB window open until {0:HH:mm} (port {1}): adb connect {2}:{1}" -f $until, $a.port, $Car)
} else {
    Write-Host 'No ADB window open.'
}
