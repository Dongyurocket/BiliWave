@echo off
chcp 65001 >nul
cd /d "%~dp0"

echo [BiliWave] Checking Python environment...
where python >nul 2>nul
if %errorlevel% neq 0 (
    echo [ERROR] Python 3.10+ not found. Please install Python first: https://www.python.org/
    pause
    exit /b 1
)

if not exist ".venv\Scripts\python.exe" (
    echo [BiliWave] Creating local virtual environment (.venv^)...
    python -m venv .venv
)

.venv\Scripts\python.exe -c "import aiohttp, qrcode" 2>nul
if %errorlevel% neq 0 (
    echo [BiliWave] Installing dependencies (aiohttp, qrcode^)...
    .venv\Scripts\python.exe -m pip install -q -r requirements.txt
)

if exist "BiliWave.exe" (
    echo [BiliWave] Launching desktop app...
    start "" "%~dp0BiliWave.exe"
) else (
    echo [BiliWave] Launching server on http://127.0.0.1:18790 ...
    start "" http://127.0.0.1:18790
    .venv\Scripts\python.exe server.py
)
