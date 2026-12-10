@echo off
setlocal
if "%~2"=="" (
  echo Usage: start-lendora-borrower.cmd ^<integration-config.yml^> ^<lendora-repo-folder^>
  exit /b 1
)
if not exist "%~f1" (
  echo Integration config was not found at "%~f1".
  exit /b 1
)
if not exist "%~f2\fix-adapter-service\src\main\resources\application-version2-locate.properties" (
  echo Point to a Lendora checkout on integration/version2-borrower-fix.
  exit /b 1
)
if not defined LENDORA_FIX_HOST (
  echo Set LENDORA_FIX_HOST to the lender machine address.
  exit /b 1
)
if not defined LENDORA_LENDER_EXTERNAL_ID (
  echo Set LENDORA_LENDER_EXTERNAL_ID to the lender organization external ID.
  exit /b 1
)
if not defined VERSION2_FIX_ORGANIZATION_ID (
  echo Set VERSION2_FIX_ORGANIZATION_ID to the mapped borrower organization ID.
  exit /b 1
)
where npm.cmd >nul 2>nul
if errorlevel 1 (
  echo Install Node.js to start the Borrower UI.
  exit /b 1
)
pushd "%~dp0frontend\Borrower_ui"
if not exist "node_modules" (
  call npm.cmd ci --no-audit --no-fund
  if errorlevel 1 (popd & exit /b 1)
)
popd
if not defined KAFKA_BOOTSTRAP_SERVERS set "KAFKA_BOOTSTRAP_SERVERS=localhost:9092"
set "SPRING_KAFKA_BOOTSTRAP_SERVERS=%KAFKA_BOOTSTRAP_SERVERS%"
start "Lendora FIX bridge" /D "%~f2\fix-adapter-service" cmd /k "mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=borrower,version2-locate"
set "SPRING_CONFIG_ADDITIONAL_LOCATION=%~f1"
set "APP_LENDORA_LOCATE_ENABLED=true"
start "Version 2 Borrower" /D "%~dp0backend\borrower_service" cmd /k "mvnw.cmd spring-boot:run"
start "Version 2 Borrower UI" /D "%~dp0frontend\Borrower_ui" cmd /k "npm.cmd run dev -- --host 127.0.0.1 --strictPort"
