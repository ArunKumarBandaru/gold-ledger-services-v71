@echo off
setlocal
title Swarna Khata - start both servers
cd /d "%~dp0"

where java >nul 2>&1
if errorlevel 1 (
  echo Java 17 is not installed. Install it from https://adoptium.net then run this again.
  pause
  exit /b 1
)
where mvn >nul 2>&1
if errorlevel 1 (
  echo Maven is not installed. Install it from https://maven.apache.org then run this again.
  pause
  exit /b 1
)
if not exist "customer-kyc-service\pom.xml" (
  echo Put this file in the project's top folder, next to customer-kyc-service and gold-loan-service.
  pause
  exit /b 1
)
netstat -ano | findstr ":8081 " | findstr LISTENING >nul
if not errorlevel 1 (
  echo Port 8081 is already in use - the customer server may already be running.
  pause
  exit /b 1
)
netstat -ano | findstr ":8082 " | findstr LISTENING >nul
if not errorlevel 1 (
  echo Port 8082 is already in use - the loan server may already be running.
  pause
  exit /b 1
)

rem Database settings. Change these only if your PostgreSQL is different.
if exist mail.env for /f "usebackq eol=# tokens=1,* delims==" %%a in ("mail.env") do set "%%a=%%b"
if not defined DB_URL set "DB_URL=jdbc:postgresql://localhost:5432/gold_loan_db?currentSchema=swarna_khata"
if not defined DB_USER set "DB_USER=postgres"
if not defined DB_PASSWORD set "DB_PASSWORD=123"
if not defined CUSTOMER_SERVICE_URL set "CUSTOMER_SERVICE_URL=http://localhost:8081"

echo PostgreSQL must be running, with the database gold_loan_db.
echo.
echo [1/2] Starting the customer server in its own window...
start "Swarna customer server (8081)" /d "%~dp0customer-kyc-service" cmd /k mvn -q spring-boot:run
echo Waiting for it to come up ^(the first run can take a few minutes while Maven downloads files^)...
set /a tries=0
:wait_kyc
netstat -ano | findstr ":8081 " | findstr LISTENING >nul
if not errorlevel 1 goto kyc_up
set /a tries+=1
if %tries% GEQ 120 (
  echo The customer server did not start. Look at its window for the error.
  pause
  exit /b 1
)
timeout /t 3 /nobreak >nul
goto wait_kyc

:kyc_up
echo Customer server is up.
echo [2/2] Starting the loan server in its own window...
start "Swarna loan server (8082)" /d "%~dp0gold-loan-service" cmd /k mvn -q spring-boot:run
set /a tries=0
:wait_loan
netstat -ano | findstr ":8082 " | findstr LISTENING >nul
if not errorlevel 1 goto loan_up
set /a tries+=1
if %tries% GEQ 120 (
  echo The loan server did not start. Look at its window for the error.
  pause
  exit /b 1
)
timeout /t 3 /nobreak >nul
goto wait_loan

:loan_up
echo.
echo Both servers are running. Opening http://localhost:8082
start "" http://localhost:8082
echo To stop them, close the two server windows ^(or press Ctrl+C in each^).
pause
