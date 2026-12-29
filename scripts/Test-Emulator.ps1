#Requires -Version 5.1
# Use an isolated online AVD. This test grants the app test permissions and temporarily
# creates simulated displays. It never uninstalls packages, clears app data or touches phones.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$package = 'com.suzhou.bussentinel'
function Invoke-SentinelAdb {
    $output = & adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed on $Serial. $output" }
    $output
}
Push-Location -LiteralPath $root
try {
    $hardware = (Invoke-SentinelAdb shell getprop ro.hardware | Out-String).Trim()
    if ($hardware -notin @('ranchu','goldfish')) { throw 'A dedicated Android Studio AVD is required.' }
    if ((Invoke-SentinelAdb shell getprop sys.boot_completed | Out-String).Trim() -ne '1') {
        throw 'Wait for the emulator to finish booting.'
    }
    $api = [int](Invoke-SentinelAdb shell getprop ro.build.version.sdk)
    $panel = (Invoke-SentinelAdb shell settings get global overlay_display_devices | Out-String).Trim()
    if ($panel -notin @('null','')) { throw 'Use an AVD with no simulated displays initially.' }
    if (-not $SkipBuild) {
        & .\gradlew.bat assembleDebug assembleDebugAndroidTest --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Test build failed.' }
    }
    Invoke-SentinelAdb install -r '.\app\build\outputs\apk\debug\app-debug.apk'
    Invoke-SentinelAdb install -r -t '.\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
    if ($api -ge 33) { Invoke-SentinelAdb shell pm grant $package android.permission.POST_NOTIFICATIONS }
    if ($api -ge 31) { Invoke-SentinelAdb shell cmd appops set $package SCHEDULE_EXACT_ALARM allow }
    Invoke-SentinelAdb shell cmd appops set $package SYSTEM_ALERT_WINDOW allow
    Invoke-SentinelAdb shell input keyevent KEYCODE_WAKEUP
    Invoke-SentinelAdb shell wm dismiss-keyguard
    Invoke-SentinelAdb shell am start -W -n "$package/.ui.MainActivity"
    Invoke-SentinelAdb shell input keyevent KEYCODE_HOME
    $logs = Join-Path $root 'app/build/reports/emulator'
    New-Item -Path $logs -ItemType Directory -Force | Out-Null
    $file = Join-Path $logs "api-$api.txt"
    $result = Invoke-SentinelAdb shell am instrument -w -r "$package.test/androidx.test.runner.AndroidJUnitRunner"
    $result | Set-Content -LiteralPath $file -Encoding utf8
    $result | Select-Object -Last 15
    if (($result -join ' ') -notmatch 'OK \([1-9][0-9]* tests\)' -or ($result -match 'INSTRUMENTATION_STATUS_CODE: -')) {
        throw "Device test failure. See $file"
    }
    Write-Output "API $api passed. Report saved to $file"
} finally {
    Pop-Location
}
