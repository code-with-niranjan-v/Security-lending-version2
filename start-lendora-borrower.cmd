@echo off
setlocal
if "%~2"=="" (
  echo Usage: start-lendora-borrower.cmd ^<integration-config.yml^> ^<lendora-repo-folder^>
  exit /b 1
)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-lendora-borrower.ps1" "%~f1" "%~f2"
exit /b %ERRORLEVEL%
