@echo off
setlocal
cd /d "%~dp0"
where cl.exe >nul 2>nul || (echo cl.exe not found & exit /b 1)
cl.exe /nologo /std:c++20 /EHsc /W4 reconnect_policy_test.cpp /Fe:reconnect_policy_test.exe
if errorlevel 1 exit /b %errorlevel%
reconnect_policy_test.exe
