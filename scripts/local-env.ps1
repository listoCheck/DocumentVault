$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path $PSScriptRoot -Parent
$jdk = Join-Path $env:USERPROFILE '.jdks\openjdk-21.0.1'
if (Test-Path "$jdk\bin\javac.exe") { $env:JAVA_HOME = $jdk }
if (!(Test-Path "$env:JAVA_HOME\bin\javac.exe")) { throw 'Set JAVA_HOME to JDK 21 (not JRE).' }
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:VAULT_TESSDATA = Join-Path $RepoRoot 'tessdata'
Set-Location $RepoRoot
