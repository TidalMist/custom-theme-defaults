param(
    [switch]$ForceDownloads
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$ToolsDir = Join-Path $ProjectRoot 'tools'
$LocalDir = Join-Path $ProjectRoot '.local'
New-Item -ItemType Directory -Force -Path $ToolsDir, $LocalDir | Out-Null

$GradleVersion = '9.9.4'
$GradleSha256 = 'b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b'
$GradleArchive = Join-Path $ToolsDir "gradle-$GradleVersion-bin.zip"
$GradleHome = Join-Path $ToolsDir "gradle-$GradleVersion"
$GradleExe = Join-Path $GradleHome 'bin\gradle.bat'
$GradleUrl = "https://services.gradle.org/distributions/gradle-$GradleVersion-bin.zip"

$ReseamVersion = '1.6.0'
$ReseamExe = Join-Path $ToolsDir 'reseam.exe'
$ReseamUrl = "https://cdn.reseam.app/engine/v$ReseamVersion/reseam-windows-x64.exe"

$SigningKey = Join-Path $LocalDir 'bundle-signing.key'
$ReseamPublicKeyFile = Join-Path $LocalDir 'custom-public-key.txt'

# Reseam patch builds need JDK 17+.
$JavaCommand = Get-Command java -ErrorAction SilentlyContinue
if (-not $JavaCommand) {
    throw 'Java was not found. Install JDK 17 or newer and add its bin folder to PATH.'
}
$JavaVersionText = (& java -version 2>&1 | Out-String)
if ($JavaVersionText -notmatch 'version "([0-9]+)') {
    throw "Could not determine the Java version: $JavaVersionText"
}
$JavaMajor = [int]$Matches[1]
if ($JavaMajor -lt 17) {
    throw "JDK 17 or newer is required. Detected Java $JavaMajor."
}

# Locate the Android SDK and make sure at least one platform android.jar exists.
$AndroidSdk = $env:ANDROID_HOME
if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (-not $AndroidSdk) {
    $DefaultSdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    if (Test-Path $DefaultSdk) { $AndroidSdk = $DefaultSdk }
}
if (-not $AndroidSdk -or -not (Test-Path (Join-Path $AndroidSdk 'platforms'))) {
    throw 'Android SDK not found. Install Android SDK Platform in SDK Manager and set ANDROID_HOME to its folder.'
}
$AndroidJars = @(Get-ChildItem -Path (Join-Path $AndroidSdk 'platforms') -Filter android.jar -Recurse -ErrorAction SilentlyContinue)
if ($AndroidJars.Count -eq 0) {
    throw "No platforms\android-*\android.jar found under '$AndroidSdk'. Install an Android SDK Platform."
}
$env:ANDROID_HOME = $AndroidSdk
$env:ANDROID_SDK_ROOT = $AndroidSdk

# Download and verify the Gradle binary distribution.
if ($ForceDownloads -or -not (Test-Path $GradleExe)) {
    if ($ForceDownloads -or -not (Test-Path $GradleArchive)) {
        Write-Host "Downloading Gradle $GradleVersion..."
        Invoke-WebRequest -Uri $GradleUrl -OutFile $GradleArchive -UseBasicParsing
    }
    $ActualHash = (Get-FileHash -LiteralPath $GradleArchive -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($ActualHash -ne $GradleSha256) {
        Remove-Item -LiteralPath $GradleArchive -Force -ErrorAction SilentlyContinue
        throw "Gradle SHA-256 mismatch. Expected $GradleSha256, got $ActualHash. The archive was deleted."
    }
    if (Test-Path $GradleHome) { Remove-Item -LiteralPath $GradleHome -Recurse -Force }
    Expand-Archive -LiteralPath $GradleArchive -DestinationPath $ToolsDir -Force
}
if (-not (Test-Path $GradleExe)) {
    throw "Gradle executable was not found at '$GradleExe'."
}

# Download the Reseam CLI that matches the Gradle plugin version.
if ($ForceDownloads -or -not (Test-Path $ReseamExe)) {
    Write-Host "Downloading Reseam CLI $ReseamVersion..."
    Invoke-WebRequest -Uri $ReseamUrl -OutFile $ReseamExe -UseBasicParsing
}

$env:RESEAM_BIN = $ReseamExe
$env:RESEAM_BUNDLE_KEY = $SigningKey

# Keep the private signing key local and stable between builds.
if (-not (Test-Path $SigningKey)) {
    Write-Host 'Creating a local bundle signing key...'
    & $ReseamExe bundle keygen --out $SigningKey
    if ($LASTEXITCODE -ne 0) { throw 'Reseam could not generate the bundle signing key.' }
}

Write-Host 'Building universal-settings-editor.reseam...'
Push-Location $ProjectRoot
try {
    & $GradleExe --no-daemon bundle
    if ($LASTEXITCODE -ne 0) { throw "Gradle bundle task failed with exit code $LASTEXITCODE." }
} finally {
    Pop-Location
}

$BundleFile = Join-Path $ProjectRoot 'build\reseam\universal-settings-editor.reseam'
if (-not (Test-Path $BundleFile)) {
    throw "Build completed but the expected bundle was not found: $BundleFile"
}

# Read the bundle's embedded raw Ed25519 public key and save its hex form.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Zip = [System.IO.Compression.ZipFile]::OpenRead($BundleFile)
try {
    $PublicKeyEntry = $Zip.GetEntry('manifest.pubkey')
    if (-not $PublicKeyEntry) { throw 'The output bundle does not contain manifest.pubkey.' }
    $Stream = $PublicKeyEntry.Open()
    try {
        $Memory = New-Object System.IO.MemoryStream
        $Stream.CopyTo($Memory)
        $PublicKeyBytes = $Memory.ToArray()
        $Memory.Dispose()
    } finally {
        $Stream.Dispose()
    }
} finally {
    $Zip.Dispose()
}
$PublicKeyHex = -join ($PublicKeyBytes | ForEach-Object { $_.ToString('x2') })
if ($PublicKeyHex.Length -ne 64) { throw "Unexpected public-key length: $($PublicKeyHex.Length * 4) bits." }
Set-Content -LiteralPath $ReseamPublicKeyFile -Value $PublicKeyHex -Encoding Ascii

Write-Host ''
Write-Host 'Bundle created:' -ForegroundColor Green
Write-Host $BundleFile
Write-Host 'Your bundle public key:' -ForegroundColor Green
Write-Host $PublicKeyHex
Write-Host "Public key saved to: $ReseamPublicKeyFile"
Write-Host 'Keep .local\bundle-signing.key private and back it up. It is required for future bundle updates.'
