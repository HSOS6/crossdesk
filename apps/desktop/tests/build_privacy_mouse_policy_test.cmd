@echo off
setlocal
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
if errorlevel 1 exit /b %errorlevel%
if not exist build\privacy-mouse-policy-tests mkdir build\privacy-mouse-policy-tests
cl /nologo /EHsc /std:c++17 /W4 /WX /Od /UNDEBUG /I apps\desktop\src apps\desktop\tests\privacy_mouse_policy_test.cpp /Fe:build\privacy-mouse-policy-tests\policy.exe /Fo:build\privacy-mouse-policy-tests\
if errorlevel 1 exit /b %errorlevel%
build\privacy-mouse-policy-tests\policy.exe
exit /b %errorlevel%
