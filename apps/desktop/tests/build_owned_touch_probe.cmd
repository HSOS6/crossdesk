@echo off
setlocal
rem Build only by default. Pass --run to execute the explicitly authorized probe.
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\owned-touch-probe mkdir build\owned-touch-probe
if not exist out\windows mkdir out\windows
set JSON=apps\android\.native\packages\n\nlohmann_json\v3.11.3\6fc1145afdc04beca01d01bed62cf540\include
set INC=/I libs\wire\include /I apps\desktop\src /I apps\desktop\src\platform\windows /I apps\desktop\src\platform\windows\input /I "%JSON%"
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG /utf-8 %INC% apps\desktop\tests\owned_touch_probe.cpp libs\wire\src\remote_action.cpp /Fe:build\owned-touch-probe\owned_touch_probe.exe /Fo:build\owned-touch-probe\ /link user32.lib wtsapi32.lib
if errorlevel 1 exit /b %errorlevel%
if /I "%~1"=="--run-secure" goto secure
if /I not "%~1"=="--run" exit /b 0
build\owned-touch-probe\owned_touch_probe.exe > out\windows\owned-touch-probe.log 2>&1
exit /b %errorlevel%
:secure
rem Same-user direct backend comparison, never starts/installs a service.
build\owned-touch-probe\owned_touch_probe.exe --secure > out\windows\owned-touch-probe-secure.log 2>&1
exit /b %errorlevel%
