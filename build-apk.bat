@echo off
setlocal
if not exist "local.properties" (
    if exist "%LOCALAPPDATA%\Android\Sdk" (
        set "SDK_ESCAPED=%LOCALAPPDATA%\Android\Sdk"
        setlocal enabledelayedexpansion
        set "SDK_ESCAPED=!SDK_ESCAPED:\=\\!"
        set "SDK_ESCAPED=!SDK_ESCAPED::=\:!"
        > "local.properties" echo sdk.dir=!SDK_ESCAPED!
        endlocal
    )
)
if exist "keystore.properties" if exist "rh-reader-release.jks" (
    echo === RH-Reader: Release Digital Signature ACTIVE ^(rh-reader-release.jks^) ===
) else (
    echo === WARNING: keystore.properties or rh-reader-release.jks missing — APK will use DEBUG signature! ===
)
echo === RH-Reader: Running unit tests ^& building Release APK ^(with C11 + NEON kernel^) ===
call gradlew.bat testDebugUnitTest assembleRelease
if errorlevel 1 (
    echo.
    echo Native NDK/CMake build unavailable locally — retrying with pure-Kotlin fallback...
    call gradlew.bat testDebugUnitTest assembleRelease -PskipNative=true
    if errorlevel 1 (
        echo Build failed! Check Android SDK path in local.properties and JDK 17 setup.
        pause
        exit /b 1
    )
)
copy /Y "app\build\outputs\apk\release\app-release.apk" "RH-Reader.apk" >nul
echo.
echo SUCCESS! Release APK ready at: %CD%\RH-Reader.apk
for %%A in ("RH-Reader.apk") do echo APK size: %%~zA bytes
echo === Verifying APK Signature ===
set "APKSIGNER="
for /f "delims=" %%D in ('dir /b /ad /o-n "%LOCALAPPDATA%\Android\Sdk\build-tools" 2^>nul') do (
    if not defined APKSIGNER if exist "%LOCALAPPDATA%\Android\Sdk\build-tools\%%D\apksigner.bat" (
        set "APKSIGNER=%LOCALAPPDATA%\Android\Sdk\build-tools\%%D\apksigner.bat"
    )
)
if defined APKSIGNER (
    call "%APKSIGNER%" verify --print-certs "RH-Reader.apk"
) else (
    keytool -printcert -jarfile "RH-Reader.apk" | findstr /I "Owner: SHA256:"
)
pause
