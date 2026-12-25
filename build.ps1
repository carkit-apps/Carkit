#requires -Version 5.1
<#
.SYNOPSIS
  Builds Carkit and writes dist\carkit-<version>.apk, aligned and signed with the key every app for this head
  unit carries (the public AOSP test key; see -SigningDir). (0.7.4 also built and bundled the small
  "Charging" app, android\stopcharging; 0.7.5 dropped it.)

.DESCRIPTION
    .\build.ps1            runs the desk tests (the charge limit's rules, the messages to the car), then builds
    .\build.ps1 -NoTests   builds only
    .\build.ps1 -Tag logic writes dist\carkit-<version>-logic.apk instead (a build of work in progress, so that the
                           final dist\carkit-<version>.apk is written only by the integration build)

  The version is set in android\app\build.gradle (appVersionName, appVersionCode).

  Needs a JDK 17 or later ("java" in local.json, or JAVA_HOME), the Android SDK with platform 34 and build-tools
  (ANDROID_HOME, or %LOCALAPPDATA%\Android\Sdk), and the two key files. The first build downloads Gradle's
  libraries (gRPC and what it needs) from Google's and Maven's servers; later builds work from Gradle's cache.

  Nothing here touches the car: installing is a step of its own.
#>
param(
    [switch]$NoTests,
    [switch]$Own,           # a build with what does not work yet too (the Trip meter page): dist\carkit-<version>-own.apk
    [string]$SigningDir,    # the folder with testkey.pk8 and testkey.x509.pem; default: "signingDir" in local.json, or signing\
    [ValidatePattern('^[A-Za-z0-9_.-]*$')]
    [string]$Tag            # "" = dist\carkit-<version>.apk; else dist\carkit-<version>-<Tag>.apk
)
$ErrorActionPreference = 'Stop'
$Root = $PSScriptRoot
$AospTestKey = 'a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc'

function Get-LocalSetting([string]$Name) {
    $file = Join-Path $Root 'local.json'
    if (-not (Test-Path -LiteralPath $file)) { return $null }
    return (Get-Content -LiteralPath $file -Raw | ConvertFrom-Json).$Name
}
function Find-Java {
    foreach ($dir in @((Get-LocalSetting 'java'), $env:JAVA_HOME) | Where-Object { $_ }) {
        $release = Join-Path $dir 'release'
        if (-not (Test-Path -LiteralPath (Join-Path $dir 'bin\java.exe')) -or -not (Test-Path -LiteralPath $release)) { continue }
        $major = 0
        foreach ($line in Get-Content -LiteralPath $release) { if ($line -match '^JAVA_VERSION="(\d+)') { $major = [int]$Matches[1] } }
        if ($major -ge 17) { return $dir }
    }
    throw 'No JDK 17 or later found. Set JAVA_HOME, or "java" in local.json (see local.example.json).'
}
function Find-AndroidSdk {
    foreach ($dir in @((Get-LocalSetting 'androidSdk'), $env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) | Where-Object { $_ }) {
        if (Test-Path -LiteralPath (Join-Path $dir 'build-tools')) { return $dir }
    }
    throw 'No Android SDK found. Set ANDROID_HOME, or "androidSdk" in local.json.'
}
function Invoke-Tool([string]$Exe, [string[]]$Arguments, [string]$In) {
    # (tools write warnings to standard error; under 'Stop' PowerShell 5.1 would take the first one for a failure)
    $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    if ($In) { Push-Location -LiteralPath $In }
    try { $output = & $Exe @Arguments 2>&1 | ForEach-Object { "$_" }; $code = $LASTEXITCODE }
    finally { if ($In) { Pop-Location }; $ErrorActionPreference = $old }
    if ($code -ne 0) { $output | Write-Host; throw "$(Split-Path -Leaf $Exe) $($Arguments -join ' ') failed with exit code $code" }
    return $output
}

$env:JAVA_HOME = Find-Java
$sdk = Find-AndroidSdk
$env:ANDROID_HOME = $sdk; $env:ANDROID_SDK_ROOT = $sdk
$buildTools = (Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat')) -and (Test-Path -LiteralPath (Join-Path $_.FullName 'zipalign.exe')) } |
    Sort-Object { [version](($_.Name -replace '[^\d.]', '') + '.0') } | Select-Object -Last 1).FullName
if (-not $buildTools) { throw "No build-tools with apksigner and zipalign in $sdk" }

if (-not $SigningDir) { $SigningDir = Get-LocalSetting 'signingDir' }
if (-not $SigningDir) { $SigningDir = Join-Path $Root 'signing' }
$key = Join-Path $SigningDir 'testkey.pk8'; $certificate = Join-Path $SigningDir 'testkey.x509.pem'
if (-not (Test-Path -LiteralPath $key) -or -not (Test-Path -LiteralPath $certificate)) { throw "testkey.pk8 and testkey.x509.pem are needed in $SigningDir to sign." }
$cert = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 -ArgumentList $certificate
$sha = [System.Security.Cryptography.SHA256]::Create()
$wanted = (($sha.ComputeHash($cert.RawData) | ForEach-Object { $_.ToString('x2') }) -join ''); $sha.Dispose()
if ($wanted -ne $AospTestKey) { Write-Warning "The certificate in $SigningDir is not the AOSP test key (its SHA-256 is $wanted)." }

$android = Join-Path $Root 'android'
$gradle = Get-Content -LiteralPath (Join-Path $android 'app\build.gradle') -Raw
if ($gradle -notmatch "appVersionName\s*=\s*'([^']+)'") { throw 'appVersionName not found in android\app\build.gradle' }
$version = $Matches[1]

$dist = Join-Path $Root 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null

function Publish-Apk([string]$Module, [string]$Name) {
    $unsigned = Get-ChildItem -LiteralPath (Join-Path $android "$Module\build\outputs\apk\release") -Filter '*.apk' | Select-Object -First 1
    if (-not $unsigned) { throw "Gradle wrote no APK for $Module." }
    $aligned = Join-Path $dist "$Name-aligned.tmp"
    $out = Join-Path $dist "$Name.apk"
    Invoke-Tool (Join-Path $buildTools 'zipalign.exe') @('-f', '-p', '4', $unsigned.FullName, $aligned) | Out-Null
    Invoke-Tool (Join-Path $buildTools 'apksigner.bat') @('sign', '--key', $key, '--cert', $certificate, '--out', $out, $aligned) | Out-Null
    Remove-Item -LiteralPath $aligned -Force
    Remove-Item -LiteralPath "$out.idsig" -Force -ErrorAction SilentlyContinue

    $report = (Invoke-Tool (Join-Path $buildTools 'apksigner.bat') @('verify', '--print-certs', $out)) -join "`n"
    # (with min SDK 28 the APK carries the v2/v3 signatures only, and apksigner then prints "V3.0 Signer: certificate ...")
    if ($report -notmatch 'certificate SHA-256 digest: ([0-9a-f]{64})') { throw "apksigner does not verify $out" }
    if ($Matches[1] -ne $wanted) { throw "$out is signed by $($Matches[1]), not by the key in $SigningDir" }
    $badging = (Invoke-Tool (Join-Path $buildTools 'aapt2.exe') @('dump', 'badging', $out)) -join "`n"
    if ($badging -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'") { throw 'aapt2 could not read the APK.' }
    Write-Host ("{0}`n  {1} {2} (code {3}), {4:N0} bytes`n  sha256 {5}`n  signed with {6}" -f $out, $Matches[1], $Matches[3], $Matches[2], (Get-Item -LiteralPath $out).Length,
        (Get-FileHash -Algorithm SHA256 -LiteralPath $out).Hash.ToLower(), $(if ($wanted -eq $AospTestKey) { 'the AOSP test key' } else { $wanted }))
}


$tasks = @()
if (-not $NoTests) { $tasks += ':app:testReleaseUnitTest' }
$tasks += ':app:assembleRelease'
if ($Own) { $tasks += '-PcarkitOwn'; if (-not $Tag) { $Tag = 'own' } }
Write-Host "gradlew $($tasks -join ' ')  (version $version)"
Invoke-Tool (Join-Path $android 'gradlew.bat') (@('--no-daemon', '--console=plain', '--quiet') + $tasks) -In $android | Out-Host
if (-not $NoTests) {
    $total = 0; $bad = 0
    foreach ($f in Get-ChildItem -LiteralPath (Join-Path $android 'app\build\test-results\testReleaseUnitTest') -Filter '*.xml') {
        $suite = ([xml](Get-Content -LiteralPath $f.FullName -Raw)).testsuite
        $total += [int]$suite.tests; $bad += [int]$suite.failures + [int]$suite.errors
    }
    Write-Host "desk tests: $total run, $bad failed"
    if ($bad -or -not $total) { throw 'The desk tests did not pass.' }
}


Publish-Apk 'app' $(if ($Tag) { "carkit-$version-$Tag" } else { "carkit-$version" })
