@echo off
setlocal
title Swarna Khata (Docker image)
cd /d "%~dp0"
set "URL=http://localhost:8080"

docker --version >nul 2>&1
if errorlevel 1 (
  echo Docker Desktop is not installed. Install it from https://www.docker.com/products/docker-desktop then run this again.
  pause
  exit /b 1
)
docker info >nul 2>&1
if errorlevel 1 (
  echo Docker Desktop is not running. Starting it now...
  start "" "%ProgramFiles%\Docker\Docker\Docker Desktop.exe"
  set /a dtries=0
  goto wait_docker
)
goto docker_ready

:wait_docker
docker info >nul 2>&1
if not errorlevel 1 goto docker_ready
set /a dtries+=1
if %dtries% GEQ 60 (
  echo Docker did not start. Open Docker Desktop yourself, wait until it is running, then run this again.
  pause
  exit /b 1
)
timeout /t 3 /nobreak >nul
goto wait_docker

:docker_ready
rem ---- which app version? SWARNA_VERSION=3 if set, else the highest swarna-khata-all-vN.tar in this folder, else the old single file
set "VER="
if defined SWARNA_VERSION set "VER=%SWARNA_VERSION%"
if defined VER goto have_ver
set /a maxi=0
for %%f in (swarna-khata-all-v*.tar) do call :chkimgfile "%%f"
if %maxi% GTR 0 set "VER=%maxi%"
:have_ver
if defined VER goto ver_named
set "IMG=swarnakhata/all:1"
set "TAR=%~dp0swarna-khata-all.tar"
goto ver_done
:ver_named
set "IMG=swarnakhata/all:v%VER%"
set "TAR=%~dp0swarna-khata-all-v%VER%.tar"
:ver_done
echo App image: %IMG%

docker image inspect %IMG% >nul 2>&1
if errorlevel 1 (
  if not exist "%TAR%" (
    echo Cannot find %TAR% next to this file. Put the image file and this .bat in the same folder.
    pause
    exit /b 1
  )
  echo Loading the app image. No internet needed...
  docker load -i "%TAR%"
  if errorlevel 1 goto failed
)

if /i "%~1"=="backup" goto backup
if /i "%~1"=="restore" goto restore
if /i "%~1"=="merge" goto merge

docker container inspect swarna-all >nul 2>&1
if errorlevel 1 goto create_container
set "CURIMG="
for /f "delims=" %%i in ('docker inspect -f "{{.Config.Image}}" swarna-all') do set "CURIMG=%%i"
if /i "%CURIMG%"=="%IMG%" goto start_existing
echo Switching from %CURIMG% to %IMG% ^(your data is kept^)...
docker rm -f swarna-all >nul 2>&1
:create_container
echo Starting %IMG% ...
set "ENVOPT="
if exist mail.env set "ENVOPT=--env-file mail.env"
if exist mail.env echo Using the e-mail settings in mail.env
docker run -d --name swarna-all -p 8080:8080 %ENVOPT% -v swarna-data:/data %IMG% >nul
if errorlevel 1 goto failed
goto started
:start_existing
docker start swarna-all >nul
if errorlevel 1 goto failed
:started

echo Waiting for the app to be ready ^(first time can take 2 minutes^)...
set /a tries=0
:wait_app
set "code="
for /f %%c in ('curl.exe -s -o nul -w "%%{http_code}" %URL%/') do set "code=%%c"
if "%code%"=="200" goto app_up
set /a tries+=1
if %tries% GEQ 100 goto failed
timeout /t 3 /nobreak >nul
goto wait_app

:app_up
echo.
echo Swarna Khata is running at %URL%
echo Other devices on the same Wi-Fi: http://THIS-PC-IP:8080  ^(ipconfig shows the IP^)
echo First login: arun / arun  -  change it in the Admin tab.
start "" %URL%
echo.
echo Keep this window open. Press any key to STOP the app. Your data is kept.
pause >nul
docker stop swarna-all >nul 2>&1
echo Stopped.
timeout /t 3 >nul
exit /b 0

:backup
set /a maxv=0
for %%f in (swarna-data-backup-v*.tar.gz) do call :chkver "%%f"
set /a nextv=maxv+1
set "OUTF=swarna-data-backup-v%nextv%.tar.gz"
echo Stopping the app and saving all data to %OUTF% ...
docker stop swarna-all >nul 2>&1
docker run --rm -v swarna-data:/data -v "%cd%:/out" --entrypoint tar %IMG% czf "/out/%OUTF%" -C /data .
if errorlevel 1 (
  if exist "%OUTF%" del "%OUTF%"
  goto failed
)
echo.
echo Saved %OUTF%  ^(older backups are kept, nothing is replaced^).
echo Latest backup = version %nextv%. Carry it with the other two files to move your data.
pause
exit /b 0

:chkimgfile
set "iv=%~1"
set "iv=%iv:swarna-khata-all-v=%"
set "iv=%iv:.tar=%"
set /a ii=0
set /a ii=%iv% 2>nul
if %ii% GTR %maxi% set /a maxi=%ii%
exit /b 0

:chkver
set "vn=%~1"
set "vn=%vn:swarna-data-backup-v=%"
set "vn=%vn:.tar.gz=%"
set /a vv=0
set /a vv=%vn% 2>nul
if %vv% GTR %maxv% set /a maxv=%vv%
exit /b 0

:pickbackup
set "BKFILE=%~1"
if defined BKFILE goto pick_check
set /a maxv=0
for %%f in (swarna-data-backup-v*.tar.gz) do call :chkver "%%f"
if %maxv% GTR 0 (set "BKFILE=swarna-data-backup-v%maxv%.tar.gz") else (set "BKFILE=swarna-data-backup.tar.gz")
:pick_check
if exist "%BKFILE%" exit /b 0
echo Backup file %BKFILE% was not found in this folder.
exit /b 1

:restore
call :pickbackup "%~2"
if errorlevel 1 (
  pause
  exit /b 1
)
echo Using backup: %BKFILE%   ^(to use another one: run-docker-image.bat restore FILE-NAME^)
set /p OK=This REPLACES all data on this computer. Type YES to continue: 
if /i not "%OK%"=="YES" exit /b 0
docker stop swarna-all >nul 2>&1
docker run --rm -v swarna-data:/data -v "%cd%:/in" --entrypoint sh %IMG% -c "rm -rf /data/* /data/.[!.]* ; tar xzf '/in/%BKFILE%' -C /data"
if errorlevel 1 goto failed
echo Restored. Run run-docker-image.bat to start.
pause
exit /b 0

:merge
call :pickbackup "%~2"
if errorlevel 1 (
  pause
  exit /b 1
)
echo Using backup: %BKFILE%   ^(to use another one: run-docker-image.bat merge FILE-NAME^)
echo This ADDS the customers, loans, payments and photos from that backup
echo to the data already on this computer. Nothing existing is deleted or changed.
set /p OK=Type YES to continue: 
if /i not "%OK%"=="YES" exit /b 0
docker stop swarna-all >nul 2>&1
docker run --rm -e "BACKUP_FILE=%BKFILE%" -v swarna-data:/data -v "%cd%:/in" --entrypoint bash %IMG% /merge/merge.sh
if errorlevel 1 (
  echo.
  echo The data was NOT changed. Read the message above, then try again.
  pause
  exit /b 1
)
echo.
echo Done. A safety copy of your data before the merge is in this folder ^(before-merge-....sql^).
echo Run run-docker-image.bat to start the app.
pause
exit /b 0

:failed
echo.
echo Something went wrong. Last messages from the app:
docker logs --tail 30 swarna-all 2>&1
pause
exit /b 1
