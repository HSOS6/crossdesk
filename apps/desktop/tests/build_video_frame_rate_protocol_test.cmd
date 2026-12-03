@echo off
setlocal EnableExtensions
cd /d "%~dp0\..\..\.."

where cl.exe >nul 2>nul
if errorlevel 1 (
  if not exist "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" (
    echo MSVC cl.exe or Visual Studio 2022 Build Tools was not found.
    exit /b 1
  )
  call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
  if errorlevel 1 exit /b 1
)

set "JSON="
for /d %%V in (apps\android\.native\packages\n\nlohmann_json\*) do (
  for /d %%H in ("%%V\*") do (
    if exist "%%~H\include\nlohmann\json.hpp" set "JSON=%%~H\include"
  )
)
if not defined JSON (
  echo nlohmann/json.hpp was not found under apps\android\.native. Build Android dependencies first.
  exit /b 1
)

if not exist "build\video-frame-rate-protocol-tests" mkdir "build\video-frame-rate-protocol-tests"
cl.exe /nologo /std:c++17 /EHsc /W4 /WX /wd4458 /wd4996 /D_CRT_SECURE_NO_WARNINGS /UNDEBUG /I"libs\wire\include" /I"%JSON%" ^
  "apps\desktop\tests\video_frame_rate_protocol_test.cpp" ^
  "libs\wire\src\remote_action.cpp" ^
  /Fe:"build\video-frame-rate-protocol-tests\video_frame_rate_protocol_test.exe" /link
if errorlevel 1 exit /b %errorlevel%
"build\video-frame-rate-protocol-tests\video_frame_rate_protocol_test.exe"
exit /b %errorlevel%
