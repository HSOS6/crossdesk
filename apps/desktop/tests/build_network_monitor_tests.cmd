@echo off
setlocal
cd /d "%~dp0"
where cl.exe >nul 2>nul || (echo cl.exe not found & exit /b 1)
cl.exe /nologo /std:c++20 /EHsc /W4 /WX network_monitor_policy_test.cpp /Fe:network_monitor_policy_test.exe
if errorlevel 1 exit /b %errorlevel%
network_monitor_policy_test.exe
if errorlevel 1 exit /b %errorlevel%
cl.exe /nologo /std:c++20 /EHsc /W4 /WX /I../src/gui network_monitor_test.cpp ../src/gui/runtime/network_monitor.cpp /Fe:network_monitor_test.exe /link Iphlpapi.lib
if errorlevel 1 exit /b %errorlevel%
network_monitor_test.exe
