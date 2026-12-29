@echo off
setlocal
cd /d "%~dp0"

where javaw >nul 2>nul
if %errorlevel% neq 0 (
    where java >nul 2>nul
    if %errorlevel% neq 0 (
        echo Java 17 or newer is required to run NASME.
        echo Download Eclipse Temurin JRE from: https://adoptium.net/
        pause
        exit /b 1
    )
    start "" java -Dawt.useSystemAAFontSettings=on -Dswing.aatext=true -jar "%~dp0NASME.jar" %*
    exit /b 0
)

start "" javaw -Dawt.useSystemAAFontSettings=on -Dswing.aatext=true -jar "%~dp0NASME.jar" %*
exit /b 0
