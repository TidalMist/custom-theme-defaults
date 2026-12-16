param(
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$ApkPath,

    [Parameter(Position = 1)]
    [string]$OutputPath,

    [string]$SigningKeyPath,
    [string]$CertificatePath,
    [string]$KeystorePath,

    [string]$DarkThemeDefault = 'custom',
    [string]$LightThemeDefault = 'custom',
    [string]$DarkThemeKey = 'morphe_dark_theme',
    [string]$LightThemeKey = 'morphe_light_theme',
    [string]$DarkThemeColor = '',
    [string]$LightThemeColor = '',
    [string]$DarkThemeColorKey = 'morphe_dark_theme_custom_color',
    [string]$LightThemeColorKey = 'morphe_light_theme_custom_color'
)

$ErrorActionPreference = 'Stop'
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Cli = Join-Path $ProjectRoot 'tools\reseam.exe'
$OurBundle = Join-Path $ProjectRoot 'build\reseam\custom-theme-defaults.reseam'
$OurKeyFile = Join-Path $ProjectRoot '.local\custom-public-key.txt'

if (-not (Test-Path $ApkPath)) { throw "APK not found: $ApkPath" }
if (-not (Test-Path $Cli)) { throw 'Reseam CLI is missing. Run .\scripts\build.ps1 first.' }
if (-not (Test-Path $OurBundle)) { throw 'Custom bundle is missing. Run .\scripts\build.ps1 first.' }
if (-not (Test-Path $OurKeyFile)) { throw 'Custom bundle public key is missing. Run .\scripts\build.ps1 first.' }

$ApkPath = (Resolve-Path $ApkPath).Path
if (-not $OutputPath) {
    $OutputPath = Join-Path (Split-Path $ApkPath -Parent) (([IO.Path]::GetFileNameWithoutExtension($ApkPath)) + '-custom-theme.apk')
}
$OutputPath = [IO.Path]::GetFullPath($OutputPath)
if ($OutputPath -eq $ApkPath) { throw 'OutputPath must not be the same as the input APK.' }
if (Test-Path $OutputPath) { throw "Output already exists; choose another path: $OutputPath" }
$OurPublicKey = (Get-Content -LiteralPath $OurKeyFile -Raw).Trim()

# The input APK must already have been patched by Anddea Settings for YouTube.
# The upstream bundle is deliberately not included or invoked from this project.
$Arguments = @(
    'patch', $ApkPath,
    '--bundle', $OurBundle,
    '--trust', $OurPublicKey,
    '--enable', 'app.custom.themedefaults.setCustomThemeDefaults',
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.dark_theme=$DarkThemeDefault",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.light_theme=$LightThemeDefault",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.dark_theme_key=$DarkThemeKey",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.light_theme_key=$LightThemeKey",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.dark_theme_custom_color=$DarkThemeColor",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.light_theme_custom_color=$LightThemeColor",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.dark_theme_custom_color_key=$DarkThemeColorKey",
    '--option', "app.custom.themedefaults.setCustomThemeDefaults.light_theme_custom_color_key=$LightThemeColorKey",
    '--output', $OutputPath
)

if ($SigningKeyPath -or $CertificatePath) {
    if (-not $SigningKeyPath -or -not $CertificatePath) {
        throw 'Pass both -SigningKeyPath and -CertificatePath, or neither.'
    }
    if (-not (Test-Path $SigningKeyPath) -or -not (Test-Path $CertificatePath)) {
        throw 'The signing key or certificate file does not exist.'
    }
    $Arguments += @('--key', [IO.Path]::GetFullPath($SigningKeyPath), '--cert', [IO.Path]::GetFullPath($CertificatePath))
}
if ($KeystorePath) {
    if ($SigningKeyPath -or $CertificatePath) { throw 'Use either a PKCS#8 key/certificate pair or a keystore, not both.' }
    if (-not (Test-Path $KeystorePath)) { throw "Keystore not found: $KeystorePath" }
    $Arguments += @('--keystore', [IO.Path]::GetFullPath($KeystorePath))
}

Write-Host "Patching: $ApkPath"
Write-Host "Output:   $OutputPath"
$PreviousKeystorePassword = $env:RESEAM_KEYSTORE_PASSWORD
$SecurePassword = $null
$PasswordPointer = [IntPtr]::Zero
try {
    if ($KeystorePath) {
        $env:RESEAM_KEYSTORE_PASSWORD = $null
        $SecurePassword = Read-Host 'Keystore password (press Enter if the keystore has no password)' -AsSecureString
        if ($SecurePassword.Length -gt 0) {
            $PasswordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecurePassword)
            $env:RESEAM_KEYSTORE_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($PasswordPointer)
        }
    }

    & $Cli @Arguments
    if ($LASTEXITCODE -ne 0) {
        Remove-Item -LiteralPath $OutputPath -Force -ErrorAction SilentlyContinue
        throw "Reseam patch failed with exit code $LASTEXITCODE. No output APK was kept."
    }
    if (-not (Test-Path $OutputPath)) { throw 'Reseam returned success but the output APK was not found.' }
    Write-Host "Patched APK created: $OutputPath" -ForegroundColor Green
} finally {
    if ($PasswordPointer -ne [IntPtr]::Zero) {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($PasswordPointer)
    }
    $env:RESEAM_KEYSTORE_PASSWORD = $PreviousKeystorePassword
    if ($SecurePassword) { $SecurePassword.Dispose() }
}
