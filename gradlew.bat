@echo off
setlocal
set VERSION=9.9.4
set BOOTSTRAP=%USERPROFILE%\.gradle\gboard-offline-bootstrap
set DIST=%BOOTSTRAP%\gradle-%VERSION%
set GRADLE=%DIST%\bin\gradle.bat
if not exist "%GRADLE%" (
  if not exist "%BOOTSTRAP%" mkdir "%BOOTSTRAP%"
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; $zip='%BOOTSTRAP%\gradle-%VERSION%-bin.zip'; Invoke-WebRequest 'https://services.gradle.org/distributions/gradle-%VERSION%-bin.zip' -OutFile $zip; $hash=(Get-FileHash -Algorithm SHA256 $zip).Hash.ToLower(); if ($hash -ne 'b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b') { throw 'Gradle distribution SHA-256 mismatch' }; Expand-Archive -Force $zip '%BOOTSTRAP%'"
)
call "%GRADLE%" %*
endlocal
