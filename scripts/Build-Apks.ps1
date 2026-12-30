#Requires -Version 5.1
[CmdletBinding()]
param([switch]$VerifyOnly)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Push-Location -LiteralPath $root
try {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { throw 'Set ANDROID_HOME to the Android SDK path first.' }
    $bin = Join-Path $sdk 'build-tools/35.0.0'
    $signer = Join-Path $bin 'apksigner.bat'
    $align = Join-Path $bin 'zipalign.exe'
    $aapt = Join-Path $bin 'aapt.exe'
    if (-not $VerifyOnly) {
        & (Join-Path $PSScriptRoot 'Initialize-Signing.ps1')
        # Compile every source together so earlier incremental Compose output cannot enter distribution builds.
        & .\gradlew.bat testDebugUnitTest testReleaseUnitTest assembleDebug assembleDebugAndroidTest assembleRelease lintDebug lintRelease --rerun-tasks --no-build-cache --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed.' }
    }
    $out = Join-Path $root 'dist'
    New-Item -ItemType Directory -Path $out -Force | Out-Null
    $checksums = @()
    foreach ($flavor in @('debug','release')) {
        $source = Join-Path $root "app/build/outputs/apk/$flavor/app-$flavor.apk"
        $testName = if ($flavor -eq 'release') { 'testReleaseUnitTest' } else { 'testDebugUnitTest' }
        $suites = Get-ChildItem -Path "app/build/test-results/$testName/TEST-*.xml" | ForEach-Object {
            ([xml](Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8)).testsuite
        }
        $count = ($suites | Measure-Object -Property tests -Sum).Sum
        if ($count -lt 1 -or ($suites | Where-Object { [int]$_.failures + [int]$_.errors + [int]$_.skipped -gt 0 })) {
            throw "$testName failed or incomplete"
        }
        Write-Output "$testName passed $count tests"
        $metadata = Get-Content "app/build/outputs/apk/$flavor/output-metadata.json" -Raw | ConvertFrom-Json
        if ($metadata.applicationId -ne 'com.suzhou.bussentinel') { throw 'Unexpected app ID.' }
        $version = $metadata.elements[0].versionName -replace '-debug$',''
        $dest = Join-Path $out "SuzhouBusSentinel-$version-$flavor.apk"
        & $signer verify --verbose --print-certs $source
        if ($LASTEXITCODE -ne 0) { throw "Invalid signature: $source" }
        & $align -c -P 16 4 $source
        if ($LASTEXITCODE -ne 0) { throw "Invalid alignment: $source" }
        $badging = (& $aapt dump badging $source) -join [Environment]::NewLine
        if ($LASTEXITCODE -ne 0 -or $badging -notmatch "sdkVersion:'29'" -or $badging -notmatch "targetSdkVersion:'35'") {
            throw "SDK check failed: $source"
        }
        if ($badging -match 'android.permission.ACCESS_(FINE|COARSE|BACKGROUND)_LOCATION') {
            throw 'Unexpected location permission.'
        }
        if ($badging -match 'android\.permission\.(SCHEDULE_EXACT_ALARM|USE_EXACT_ALARM)|com\.android\.alarm\.permission\.SET_ALARM') {
            throw 'Unexpected alarm permission. Monitoring uses JobScheduler.'
        }
        if ($flavor -eq 'release') {
            if ($badging -match 'application-debuggable') { throw 'Release must not be debuggable.' }
            if ((Get-Item $source).Length -ge 10000000) { throw 'Release exceeded 10 MB.' }
        }
        Copy-Item -LiteralPath $source -Destination $dest
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $dest).Hash.ToLowerInvariant()
        $checksums += "$hash  $([IO.Path]::GetFileName($dest))"
        Write-Output "Verified $dest ($((Get-Item $dest).Length) bytes)"
    }
    $checksums | Set-Content -LiteralPath (Join-Path $out 'SHA256SUMS.txt') -Encoding ascii
} finally {
    Pop-Location
}
