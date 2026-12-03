@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
if errorlevel 1 exit /b 1
cd /d "%~dp0"
if not exist terminal-out mkdir terminal-out
cl /nologo /std:c++17 /EHsc /I"..\..\..\..\libs\wire\include" /I"..\..\.native\packages\n\nlohmann_json\v3.11.3\0fcf5437be6340d38dc2a43e4809f2f5\include" extended_control_test.cpp /Fo:terminal-out\extended_control_test.obj /Fe:terminal-out\extended_control_test.exe
if errorlevel 1 exit /b 1
terminal-out\extended_control_test.exe
