param([string]$Serial, [switch]$OriginalPackage)
. "$PSScriptRoot\local-env.ps1"
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
if (!(Test-Path $adb)) { throw 'Android platform-tools not installed.' }
$target = @()
if ($Serial) { $target = @('-s', $Serial) }
& $adb @target get-state
if ($LASTEXITCODE -ne 0) { throw 'Connect one Android phone with USB debugging enabled and authorize this PC. For multiple devices use -Serial.' }
$apk = 'androidApp\build\outputs\apk\debug\DocumentVaultAndroid-debug.apk'
$isolated = if ($OriginalPackage) { 'false' } else { 'true' }
$package = if ($OriginalPackage) { 'ru.documentvault.android' } else { 'ru.documentvault.android.testing' }
& .\gradlew.bat -p androidApp "-PisolatedDeviceTest=$isolated" assembleDebug
if ($LASTEXITCODE -ne 0) { throw 'Android build failed.' }
& $adb @target install -r $apk
if ($LASTEXITCODE -ne 0) { throw 'APK installation failed.' }
& $adb @target shell am start -n "$package/ru.documentvault.android.MainActivity"
Write-Host 'Server address in the app: https://95.174.95.143 (USB is only needed for installation).'
