@echo off
setlocal
title Build Swarna Khata image
cd /d "%~dp0"
echo ===== Building ONE image with everything inside =====
echo Needs Docker Desktop running and internet. Takes about 10 minutes the first time.

docker info >nul 2>&1
if errorlevel 1 (
  echo Docker Desktop is not running. Start it, wait until it says running, then run this again.
  pause
  exit /b 1
)

rem ---- next version number = highest existing swarna-khata-all-vN.tar or swarnakhata/all:vN image, plus 1
set /a maxi=0
for %%f in (swarna-khata-all-v*.tar) do call :chkfile "%%f"
for /f %%t in ('docker images swarnakhata/all --format "{{.Tag}}" ^| findstr /r "^v[0-9][0-9]*$"') do call :chktag "%%t"
set /a newv=maxi+1
set "IMG=swarnakhata/all:v%newv%"
set "OUTF=swarna-khata-all-v%newv%.tar"
echo This build will be version %newv%  ^(%IMG%^). Older versions are kept.

docker build --label app.version=%newv% -t %IMG% .
if errorlevel 1 goto failed

echo Saving the image to one file...
docker save %IMG% -o "%OUTF%"
if errorlevel 1 (
  if exist "%OUTF%" del "%OUTF%"
  goto failed
)

echo.
echo DONE.  Image version %newv% is saved as:  %OUTF%
echo Carry that file + run-docker-image.bat  ^(same folder, any PC with Docker Desktop^).
echo Your data is NOT inside the image; carry a backup too ^(run-docker-image.bat backup^).
pause
exit /b 0

:chkfile
set "iv=%~1"
set "iv=%iv:swarna-khata-all-v=%"
set "iv=%iv:.tar=%"
set /a ii=0
set /a ii=%iv% 2>nul
if %ii% GTR %maxi% set /a maxi=%ii%
exit /b 0

:chktag
set "tv=%~1"
set "tv=%tv:v=%"
set /a ti=0
set /a ti=%tv% 2>nul
if %ti% GTR %maxi% set /a maxi=%ti%
exit /b 0

:failed
echo.
echo Build failed. Copy the red/last messages above and send them to me.
pause
exit /b 1
