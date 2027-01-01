. "$PSScriptRoot\local-env.ps1"
$env:VAULT_DATABASE = Join-Path $RepoRoot 'documentvault.db'
$env:VAULT_BIND = '127.0.0.1'
$env:VAULT_PORT = '7070'
if (!(Test-Path 'server\build\install\server\bin\server.bat')) {
    & .\gradlew.bat :server:installDist
    if ($LASTEXITCODE -ne 0) { throw 'Server build failed.' }
}
& .\server\build\install\server\bin\server.bat
