$ErrorActionPreference = "Stop"

Set-Location $PSScriptRoot

$Gradle = Join-Path $PSScriptRoot "gradlew.bat"

if (!(Test-Path $Gradle)) {
    throw "Gradle wrapper not found."
}

Write-Host "`n=== ForgeLauncher Build ===" -ForegroundColor Cyan

& $Gradle assembleDebug

if ($LASTEXITCODE -ne 0) {
    throw "assembleDebug failed with exit code $LASTEXITCODE"
}

Write-Host "`n=== ForgeLauncher Tests ===" -ForegroundColor Cyan

& $Gradle test

if ($LASTEXITCODE -ne 0) {
    throw "Gradle tests failed with exit code $LASTEXITCODE"
}

Write-Host "`nVerification completed." -ForegroundColor Green