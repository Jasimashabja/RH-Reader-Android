@echo off
setlocal
echo === RH-Reader: Running unit tests & building Release APK (with C11 + NEON kernel) ===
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
pause
