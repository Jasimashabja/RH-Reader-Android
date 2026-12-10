@echo off
setlocal
set "EXPECTED_SHA_HEX=88dca23e086731a5626685a034536da1424de5c3820666bebe8a5aa86612f860"
set "EXPECTED_SHA_COLON=88:DC:A2:3E:08:67:31:A5:62:66:85:A0:34:53:6D:A1:42:4D:E5:C3:82:06:66:BE:BE:8A:5A:A8:66:12:F8:60"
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
if not exist "keystore.properties" (
    echo ERROR: keystore.properties missing! Refusing to build incompatible debug-signed release.
    pause
    exit /b 1
)
if not exist "rh-reader-release.jks" (
    echo ERROR: rh-reader-release.jks missing! Refusing to build incompatible debug-signed release.
    pause
    exit /b 1
)
echo === RH-Reader: Release Digital Signature ACTIVE ^(rh-reader-release.jks / alias rhreader^) ===
echo === Step 1/2: Running JVM unit tests ===
call gradlew.bat testDebugUnitTest
if errorlevel 1 (
    echo.
    echo Unit tests failed! Fix test failures before assembling release APK.
    pause
    exit /b 1
)
echo.
echo === Step 2/2: Building Release APK ^(with C11 + NEON kernel^) ===
call gradlew.bat assembleRelease
if errorlevel 1 (
    echo.
    echo Native NDK/CMake build unavailable locally -- retrying with pure-Kotlin fallback...
    call gradlew.bat assembleRelease -PskipNative=true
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
echo === Verifying APK Signature Fingerprint ===
set "APKSIGNER="
for /f "delims=" %%D in ('dir /b /ad /o-n "%LOCALAPPDATA%\Android\Sdk\build-tools" 2^>nul') do (
    if not defined APKSIGNER if exist "%LOCALAPPDATA%\Android\Sdk\build-tools\%%D\apksigner.bat" (
        set "APKSIGNER=%LOCALAPPDATA%\Android\Sdk\build-tools\%%D\apksigner.bat"
    )
)
if defined APKSIGNER (
    call "%APKSIGNER%" verify --print-certs "RH-Reader.apk" > "%TEMP%\rh_sig_check.txt"
    if errorlevel 1 (
        type "%TEMP%\rh_sig_check.txt"
        echo ERROR: apksigner verification failed!
        pause
        exit /b 1
    )
    type "%TEMP%\rh_sig_check.txt"
    findstr /I /C:"%EXPECTED_SHA_HEX%" "%TEMP%\rh_sig_check.txt" >nul
    if errorlevel 1 (
        echo.
        echo ERROR: APK signature does NOT match master rhreader certificate!
        echo Expected SHA-256: %EXPECTED_SHA_HEX%
        pause
        exit /b 1
    )
    del /q "%TEMP%\rh_sig_check.txt" >nul 2>&1
) else (
    set "KEYTOOL_BIN=keytool"
    if defined JAVA_HOME if exist "%JAVA_HOME%\bin\keytool.exe" set "KEYTOOL_BIN=%JAVA_HOME%\bin\keytool.exe"
    "%KEYTOOL_BIN%" -printcert -jarfile "RH-Reader.apk" > "%TEMP%\rh_sig_check.txt"
    if errorlevel 1 (
        echo ERROR: keytool signature check failed!
        pause
        exit /b 1
    )
    findstr /I "Owner: SHA256:" "%TEMP%\rh_sig_check.txt"
    findstr /I /C:"%EXPECTED_SHA_COLON%" "%TEMP%\rh_sig_check.txt" >nul
    if errorlevel 1 (
        echo.
        echo ERROR: APK signature does NOT match master rhreader certificate!
        echo Expected SHA-256: %EXPECTED_SHA_COLON%
        pause
        exit /b 1
    )
    del /q "%TEMP%\rh_sig_check.txt" >nul 2>&1
)
echo === SIGNATURE VERIFIED: Matches rhreader master key ^(direct in-place update compatible^) ===
pause
