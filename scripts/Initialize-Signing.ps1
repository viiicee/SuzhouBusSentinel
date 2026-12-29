# Run once on a new signing machine. Keep this directory private and back it up.
$ErrorActionPreference = 'Stop'
$folder = if ($env:SENTINEL_SIGNING_DIR) { $env:SENTINEL_SIGNING_DIR } else {
    Join-Path $HOME '.android/SuzhouBusSentinel'
}
$store = Join-Path $folder 'release.p12'
$settings = Join-Path $folder 'signing.properties'
if ((Test-Path -LiteralPath $store) -or (Test-Path -LiteralPath $settings)) {
    if ((Test-Path -LiteralPath $store) -and (Test-Path -LiteralPath $settings)) {
        Write-Output 'Existing signing material left unchanged.'
        return
    }
    throw 'Incomplete signing material. Restore the matching files from your backup.'
}
New-Item -Path $folder -ItemType Directory -Force | Out-Null
if ($env:OS -eq 'Windows_NT') {
    $principal = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    & icacls.exe $folder /inheritance:r /grant:r "$($principal):(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Failed to restrict signing directory access.' }
} else {
    & chmod 700 $folder
    if ($LASTEXITCODE -ne 0) { throw 'Failed to restrict signing directory access.' }
}
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $rng.GetBytes($bytes)
    $env:SENTINEL_P12_PASS = [Convert]::ToBase64String($bytes)
    & keytool -genkeypair -keystore $store -alias sentinel -storetype PKCS12 -storepass:env SENTINEL_P12_PASS -dname 'CN=Suzhou Bus Sentinel, O=Personal, C=CN' -keyalg RSA -keysize 3072 -validity 10950
    if ($LASTEXITCODE -ne 0) { throw 'Key generation failed.' }
    [IO.File]::WriteAllText($settings, "storePassword=$env:SENTINEL_P12_PASS", [Text.Encoding]::ASCII)
} finally {
    $rng.Dispose()
    Remove-Item Env:SENTINEL_P12_PASS -ErrorAction SilentlyContinue
}
Write-Output "Local signing directory created at $folder"
