@echo off
cd /d "%~dp0"
where java >nul 2>nul || (echo Install JDK 17 or newer from https://adoptium.net and run again. & pause & exit /b)
java App.java
pause
