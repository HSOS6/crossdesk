@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\touch-input-tests mkdir build\touch-input-tests
set JSON=apps\android\.native\packages\n\nlohmann_json\v3.11.3\6fc1145afdc04beca01d01bed62cf540\include
set INC=/I libs\wire\include /I apps\desktop\src /I apps\desktop\src\platform\windows /I apps\desktop\src\platform\windows\input /I "%JSON%"
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\tests\touch_input_test.cpp libs\wire\src\remote_action.cpp /Fe:build\touch-input-tests\touch.exe /Fo:build\touch-input-tests\ /link user32.lib wtsapi32.lib
if errorlevel 1 exit /b %errorlevel%
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\tests\touch_dispatcher_test.cpp apps\desktop\src\gui\features\input\remote_input_dispatcher.cpp /Fe:build\touch-input-tests\queue.exe /Fo:build\touch-input-tests\ /link
if errorlevel 1 exit /b %errorlevel%
build\touch-input-tests\touch.exe
if errorlevel 1 exit /b %errorlevel%
build\touch-input-tests\queue.exe
exit /b %errorlevel%
