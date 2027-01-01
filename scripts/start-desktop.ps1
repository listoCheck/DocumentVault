. "$PSScriptRoot\local-env.ps1"
$env:VAULT_SERVER_URL = 'https://95.174.95.143'
# Let Gradle check the inputs, including shared OCR code, before using the installed jars.
& .\gradlew.bat :desktopApp:installDist --console=plain
if ($LASTEXITCODE -ne 0) { throw 'Desktop build failed.' }
if (!$env:OMP_THREAD_LIMIT) { $env:OMP_THREAD_LIMIT = '1' }
& .\desktopApp\build\install\desktopApp\bin\desktopApp.bat
