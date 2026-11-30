@echo off
cd /d "%~dp0"
call gradlew.bat build
echo.
echo Done. If you see BUILD SUCCESSFUL, the mod is in build\libs\friendpings-1.0.0.jar
pause
