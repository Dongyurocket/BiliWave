@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0.."

if not exist "server.py" (
    echo [ERROR] server.py not found in repository root: %CD%
    pause
    exit /b 1
)

echo [BiliWave Legacy v1] Checking Python environment...
where python >nul 2>nul
if %errorlevel% neq 0 (
    echo [ERROR] Python 3.10+ not found. Please install Python first: https://www.python.org/
    pause
    exit /b 1
)

if not exist ".venv\Scripts\python.exe" (
    echo [BiliWave Legacy v1] Creating local virtual environment (.venv^)...
    python -m venv .venv
)

.venv\Scripts\python.exe -c "import aiohttp, qrcode" 2>nul
if %errorlevel% neq 0 (
    echo [BiliWave Legacy v1] Installing dependencies (aiohttp, qrcode^)...
    .venv\Scripts\python.exe -m pip install -q -r requirements.txt
)

echo [BiliWave Legacy v1] Launching Python baseline server on http://127.0.0.1:18790 ...
echo [BiliWave Legacy v1] Waiting for /api/health before opening browser...
start /b "" powershell -NoProfile -WindowStyle Hidden -Command "$url='http://127.0.0.1:18790'; $health=$url + '/api/health'; for($i=0;$i -lt 60;$i++){ try { $r=Invoke-WebRequest -Uri $health -UseBasicParsing -TimeoutSec 1; if($r.StatusCode -eq 200){ Start-Process $url; break } } catch {}; Start-Sleep -Milliseconds 500 }"

.venv\Scripts\python.exe server.py
