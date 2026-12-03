@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\relative-mouse-tests mkdir build\relative-mouse-tests
set JSON=apps\android\.native\packages\n\nlohmann_json\v3.11.3\6fc1145afdc04beca01d01bed62cf540\include
set INC=/I libs\wire\include /I apps\desktop\src /I apps\desktop\src\platform\windows\input /I "%JSON%"
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\tests\relative_mouse_protocol_test.cpp libs\wire\src\remote_action.cpp /Fe:build\relative-mouse-tests\protocol.exe /Fo:build\relative-mouse-tests\ /link
if errorlevel 1 exit /b %errorlevel%
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\tests\relative_mouse_dispatcher_test.cpp apps\desktop\src\gui\features\input\remote_input_dispatcher.cpp /Fe:build\relative-mouse-tests\queue.exe /Fo:build\relative-mouse-tests\ /link
if errorlevel 1 exit /b %errorlevel%
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\tests\windows_relative_mouse_input_test.cpp /Fe:build\relative-mouse-tests\winmock.exe /Fo:build\relative-mouse-tests\ /link
if errorlevel 1 exit /b %errorlevel%
build\relative-mouse-tests\protocol.exe
if errorlevel 1 exit /b %errorlevel%
build\relative-mouse-tests\queue.exe
if errorlevel 1 exit /b %errorlevel%
build\relative-mouse-tests\winmock.exe
exit /b %errorlevel%
