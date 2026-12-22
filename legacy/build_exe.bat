@echo off
setlocal
set CSC=C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe
if not exist "%CSC%" (
    echo .NET Framework csc.exe not found.
    pause
    exit /b 1
)
"%CSC%" /nologo /target:winexe /optimize+ /win32icon:assets\biliwave.ico /out:BiliWave.exe /reference:System.Windows.Forms.dll launcher.cs
if %errorlevel% equ 0 (
    echo Build succeeded: BiliWave.exe
) else (
    echo Build failed.
)
pause
