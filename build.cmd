@echo off
rem Builds dist\overlay-pin.jar (needs a JDK 17+). Same steps as build.sh.
setlocal
cd /d "%~dp0"
if exist build rmdir /s /q build
mkdir build\classes 2>nul
mkdir dist 2>nul
javac --release 17 -d build\classes src\OverlayPin.java || exit /b 1
jar --create --file dist\overlay-pin.jar --main-class OverlayPin -C build\classes . || exit /b 1
echo built %CD%\dist\overlay-pin.jar
