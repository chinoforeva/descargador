@echo off
setlocal
title Instalador del Descargador
cd /d "%~dp0"
echo.
echo  ===  Instalador del Descargador  ===
echo.

where winget >nul 2>nul
if errorlevel 1 (
  echo  No encuentro "winget". Instala "Instalador de aplicaciones" desde Microsoft Store y vuelve a abrir este archivo.
  pause
  exit /b 1
)

set "WG=--silent --accept-source-agreements --accept-package-agreements"

where py >nul 2>nul
if errorlevel 1 (
  echo  [1/4] Instalando Python...
  winget install -e --id Python.Python.3.12 %WG%
  set "PATH=%LOCALAPPDATA%\Programs\Python\Launcher;%LOCALAPPDATA%\Programs\Python\Python312;%PATH%"
) else (
  echo  [1/4] Python ya esta instalado.
)

where ffmpeg >nul 2>nul
if errorlevel 1 (
  echo  [2/4] Instalando ffmpeg ^(une video y audio en maxima calidad^)...
  winget install -e --id Gyan.FFmpeg %WG%
) else (
  echo  [2/4] ffmpeg ya esta instalado.
)

where deno >nul 2>nul
if errorlevel 1 (
  echo  [3/4] Instalando deno ^(lo necesita YouTube^)...
  winget install -e --id DenoLand.Deno %WG%
) else (
  echo  [3/4] deno ya esta instalado.
)

echo  [4/4] Instalando el motor de descarga...
py -3 -m pip install -U --disable-pip-version-check "yt-dlp[default]" "customtkinter>=5.2"
if errorlevel 1 (
  echo.
  echo  Algo fallo al instalar el motor. Cierra esta ventana, vuelve a abrir instalar.bat y prueba otra vez.
  pause
  exit /b 1
)

for /f "delims=" %%i in ('py -3 -c "import sys,os;print(os.path.join(os.path.dirname(sys.executable),'pythonw.exe'))"') do set "PYW=%%i"
powershell -NoProfile -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut([Environment]::GetFolderPath('Desktop')+'\Descargador.lnk');$s.TargetPath='%PYW%';$s.Arguments='\"%~dp0descargador.py\"';$s.WorkingDirectory='%~dp0';$s.IconLocation='%~dp0descargador.ico';$s.Save()"

echo.
echo  Listo. Tienes el acceso directo "Descargador" en el escritorio.
echo.
start "" "%PYW%" "%~dp0descargador.py"
pause
