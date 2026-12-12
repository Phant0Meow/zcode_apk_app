@echo off
rem ============================================================
rem  Rebuild the ZCode wrapper APK (double-click to run).
rem  Uses the JDK / Android SDK / Gradle of the DSH project
rem  (..\dshapk\.toolchain); if that is missing, falls back to
rem  .toolchain next to this file.
rem  Output: zcodeapk\ZCode-<version>.apk
rem
rem  The app contains no site address and no account: the user
rem  pastes his own ZCode link on first launch. To change which
rem  URL opens afterwards, use the launcher long-press menu
rem  "change link" inside the app (no code change needed).
rem
rem  KEEP THIS FILE PURE ASCII. cmd.exe mis-parses a UTF-8 batch
rem  file that contains Chinese text (commands get cut in half).
rem  Chinese notes live in the README next to this file.
rem ============================================================
setlocal
set "ROOT=%~dp0"
set "TC=%ROOT%..\dshapk\.toolchain"
if not exist "%TC%\jdk17\bin\java.exe" set "TC=%ROOT%.toolchain"
set "JAVA_HOME=%TC%\jdk17"
set "GRADLE_USER_HOME=%TC%\gradle-home"
set "ANDROID_USER_HOME=%TC%\android-user-home"
set "LOCAL_SDK=%TC%\android-sdk"

if not exist "%TC%\jdk17\bin\java.exe" (
    echo [ERROR] Toolchain not found: %TC%\jdk17
    echo         Copy the .toolchain folder from dshapk next to this file,
    echo         or set TC in this script to its location.
    pause
    exit /b 1
)

rem local.properties points the Android SDK path. Keep it in sync with
rem the toolchain actually used, otherwise Gradle looks in a stale place.
> "%ROOT%ZCode\local.properties" echo sdk.dir=%LOCAL_SDK:\=/%

cd /d "%ROOT%ZCode"
echo [1/2] Building... the first run can take a few minutes.
call "%TC%\gradle-8.9\bin\gradle.bat" --no-daemon assembleRelease
if errorlevel 1 (
    echo.
    echo [FAILED] Build error. See the output above.
    pause
    exit /b 1
)

set "VER=0"
for /f "tokens=2 delims== " %%v in ('findstr /c:"versionName" app\build.gradle') do set "VER=%%~v"
for %%F in ("app\build\outputs\apk\release\*.apk") do (
    copy /y "%%~fF" "%ROOT%ZCode-%VER%.apk" >nul
    echo [2/2] Done: %ROOT%ZCode-%VER%.apk
)
echo.
pause
endlocal
