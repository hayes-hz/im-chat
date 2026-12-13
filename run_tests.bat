@echo off
setlocal
cd /d "%~dp0"

rem Switch console to UTF-8 so the Chinese output of SelfTest renders correctly.
chcp 65001 >nul

set "PROJ=IMChat"
set "OUTDIR=%PROJ%\out\production\IMChat"

if not exist "%OUTDIR%\Main.class" (
    echo [ERROR] Main classes not found. Please run build.bat first.
    pause
    exit /b 1
)

echo ==========================================================
echo   Logic Self Test (protocol framing / paging / offline queue)
echo ==========================================================
echo.

echo [1/2] Compiling SelfTest ...
if not exist "tools\out" mkdir "tools\out"
javac -encoding UTF-8 -cp "%OUTDIR%" -d "tools\out" "tools\SelfTest.java"
if errorlevel 1 goto fail

echo [2/2] Running SelfTest ...
echo.
java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "%OUTDIR%;lib\*;tools\out" SelfTest
if errorlevel 1 goto fail

echo.
pause
exit /b 0

:fail
echo.
echo [FAILED] Self test did not pass. See the output above.
echo.
pause
exit /b 1
