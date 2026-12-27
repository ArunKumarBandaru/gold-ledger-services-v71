@echo off
rem Runs the automated tests (JUnit) for both services against throw-away PostgreSQL test databases.
rem Never touches your real data: the tests refuse to run on a database whose name does not end with _test.
setlocal
set PGUSER=postgres
if "%PGPASSWORD%"=="" set PGPASSWORD=123
where psql >nul 2>&1
if errorlevel 1 (
  echo psql was not found. Create two EMPTY databases by hand ^(pgAdmin^): kyc_test and gold_loan_test, then run again.
) else (
  psql -U %PGUSER% -c "CREATE DATABASE kyc_test" 2>nul
  psql -U %PGUSER% -c "CREATE DATABASE gold_loan_test" 2>nul
)
set TEST_DB_USER=%PGUSER%
set TEST_DB_PASSWORD=%PGPASSWORD%
echo.
echo ===== Customer service tests =====
pushd "%~dp0customer-kyc-service"
call mvn -B test
if errorlevel 1 ( popd & echo CUSTOMER TESTS FAILED & exit /b 1 )
popd
echo.
echo ===== Loan service tests =====
pushd "%~dp0gold-loan-service"
call mvn -B test
if errorlevel 1 ( popd & echo LOAN TESTS FAILED & exit /b 1 )
popd
echo.
echo ALL TESTS PASSED
