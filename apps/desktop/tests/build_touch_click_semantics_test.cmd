@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\touch-click-semantics-tests mkdir build\touch-click-semantics-tests
set JSON=apps\android\.native\packages\n\nlohmann_json\v3.11.3\6fc1145afdc04beca01d01bed62cf540\include
cl /nologo /EHsc /std:c++17 /Od /UNDEBUG /I libs\wire\include /I apps\desktop\src /I apps\desktop\src\platform\windows /I apps\desktop\src\platform\windows\input /I "%JSON%" apps\desktop\tests\touch_click_semantics_test.cpp /Fe:build\touch-click-semantics-tests\semantics.exe /Fo:build\touch-click-semantics-tests\ /link user32.lib wtsapi32.lib
if errorlevel 1 exit /b %errorlevel%
build\touch-click-semantics-tests\semantics.exe
exit /b %errorlevel%
