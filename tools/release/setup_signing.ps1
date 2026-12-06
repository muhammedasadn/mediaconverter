<#
.SYNOPSIS
Generates a permanent Android release signing keystore outside the repository
and prints the exact GitHub Actions secrets required so release builds produce
signed *-stable.apk packages instead of debug-signed APKs.
#>
[CmdletBinding()]
param(
    [string]$OutputDir = (Join-Path $HOME ".mediaconverter-signing"),
    [string]$KeyAlias = "mediaconverter",
    [string]$DName = "CN=Media Converter, OU=Mobile, O=muhammedasadn, L=City, ST=State, C=US",
    [int]$ValidityDays = 10000
)

$ErrorActionPreference = "Stop"

if (-not (Get-Command keytool -ErrorAction SilentlyContinue)) {
    throw "Java 'keytool' not found on PATH. Install JDK 17 or add %JAVA_HOME%\bin to PATH."
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$keystorePath = Join-Path $OutputDir "release.jks"
$propsPath = Join-Path $OutputDir "signing.properties"

if (Test-Path $keystorePath) {
    throw "Keystore already exists at '$keystorePath'. Refusing to overwrite an active signing key."
}

$storePwdSecure = Read-Host "Enter a strong keystore password" -AsSecureString
$storePwd = [Runtime.InteropServices.Marshal]::PtrToStringAuto(
    [Runtime.InteropServices.Marshal]::SecureStringToBSTR($storePwdSecure)
)
if ([string]::IsNullOrWhiteSpace($storePwd) -or $storePwd.Length -lt 6) {
    throw "Keystore password must be at least 6 characters."
}

& keytool -genkeypair -v `
    -keystore $keystorePath `
    -storetype PKCS12 `
    -keyalg RSA `
    -keysize 4096 `
    -validity $ValidityDays `
    -alias $KeyAlias `
    -storepass $storePwd `
    -keypass $storePwd `
    -dname $DName

if ($LASTEXITCODE -ne 0) {
    throw "keytool exited with status $LASTEXITCODE"
}

@(
    "storeFile=release.jks"
    "storePassword=$storePwd"
    "keyAlias=$KeyAlias"
    "keyPassword=$storePwd"
) | Set-Content -Path $propsPath -Encoding UTF8

$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($keystorePath))
$b64Path = Join-Path $OutputDir "keystore.base64.txt"
Set-Content -Path $b64Path -Value $b64 -Encoding ASCII

Write-Host ""
Write-Host "Release keystore created at: $keystorePath" -ForegroundColor Green
Write-Host "1) Keep a secure offline backup of '$OutputDir' (never commit it to Git)."
Write-Host "2) For local release builds, add to local.properties:"
Write-Host "   HAZEL_SIGNING_DIR=$($OutputDir -replace '\\', '/')"
Write-Host "3) In GitHub -> Repo Settings -> Secrets and variables -> Actions, add:"
Write-Host "   KEYSTORE_BASE64   = (contents of $b64Path)"
Write-Host "   KEYSTORE_PASSWORD = <your password>"
Write-Host "   KEY_ALIAS         = $KeyAlias"
Write-Host "   KEY_PASSWORD      = <your password>"
