@echo off
setlocal
rem Run from checkout root. No helper/server executable or real input is run.
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\touch-input-tests mkdir build\touch-input-tests
set JSON=apps\android\.native\packages\n\nlohmann_json\v3.11.3\6fc1145afdc04beca01d01bed62cf540\include
set INC=/I apps\desktop\src /I libs\wire\include /I "%JSON%"
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG %INC% apps\desktop\src\platform\windows\service\secure_touch_test.cpp libs\wire\src\remote_action.cpp /Fe:build\touch-input-tests\secure_touch.exe /Fo:build\touch-input-tests\ /link user32.lib wtsapi32.lib
if errorlevel 1 exit /b %errorlevel%
build\touch-input-tests\secure_touch.exe
if errorlevel 1 exit /b %errorlevel%
set INC=%INC% /I apps\desktop\src\path_manager /I apps\desktop\src\log /I apps\desktop\src\platform\windows\service /I apps\desktop\src\platform\windows\screen_capturer /I apps\desktop\src\platform\windows\input /I apps\desktop\src\platform\common\input /I apps\desktop\src\common /I apps\desktop\src\screen_capturer /I apps\desktop\src\platform\windows\virtual_display /I deps\submodules\minirtc\src\api
set INC=%INC% /I apps\android\.native\packages\s\spdlog\v1.14.1\0f31228830844d11bf0cec1751428571\include /I apps\android\.native\packages\l\libyuv\2025.8.14\5c87c06637ab498480b7196ad3d90450\include
cl /nologo /EHsc /std:c++17 /DUNICODE /D_UNICODE /Zs %INC% apps\desktop\src\platform\windows\service\service_host.cpp apps\desktop\src\platform\windows\service\session_helper_main.cpp
exit /b %errorlevel%
