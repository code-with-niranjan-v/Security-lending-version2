@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-lendora-borrower.ps1" %*
exit /b %ERRORLEVEL%
