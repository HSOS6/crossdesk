param(
    [string]$CompilerEnvironment = 'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat',
    [string]$JsonInclude,
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
if (-not (Test-Path -LiteralPath $CompilerEnvironment)) { throw 'Visual Studio C++ environment unavailable; pass -CompilerEnvironment.' }
if (-not $JsonInclude) {
    $JsonInclude = Join-Path $root 'apps\android\.native\packages\n\nlohmann_json\v3.11.3\0fcf5437be6340d38dc2a43e4809f2f5\include'
}
if (-not (Test-Path -LiteralPath (Join-Path $JsonInclude 'nlohmann\json.hpp'))) { throw 'nlohmann/json.hpp unavailable; pass -JsonInclude pointing to its include directory.' }
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $env:TEMP ('CrossDesk-Terminal-Tests-' + [guid]::NewGuid().ToString('N')) }
$null = New-Item -ItemType Directory -Force -Path $OutputDirectory
$OutputDirectory = (Resolve-Path $OutputDirectory).Path
$include = Join-Path $root 'apps\desktop\src'
function Build-Test([string]$source, [string]$name) {
    $exe = Join-Path $OutputDirectory ($name + '.exe')
    $obj = Join-Path $OutputDirectory ($name + '.obj')
    $command = 'call "{0}" >nul && cl /nologo /std:c++20 /EHsc /utf-8 /DNOMINMAX /I"{1}" /I"{2}" "{3}" /Fo"{4}" /Fe"{5}" /link Advapi32.lib' -f $CompilerEnvironment,$include,$JsonInclude,$source,$obj,$exe
    & $env:ComSpec /d /s /c $command
    if ($LASTEXITCODE -ne 0) { throw "Compile failed: $source ($LASTEXITCODE)" }
    return $exe
}
# Standalone, offline tests. No remote connection, app launch, installer, service,
# firewall rule, registry change, dependency download, or product rebuild.
foreach ($test in @('terminal_pty_client_state_test','terminal_input_decoder_test','conpty_query_filter_test','terminal_conpty_startup_probe','terminal_conpty_host_test','terminal_sessions_protocol_test')) {
    $source = Join-Path $PSScriptRoot ($test + '.cpp')
    $exe = Build-Test $source $test | Select-Object -Last 1
    Write-Host "Running $test"
    & $exe
    if ($LASTEXITCODE -ne 0) { throw "Test failed: $test ($LASTEXITCODE)" }
}
$bridgeSource = Join-Path $root 'apps\desktop\src\platform\windows\terminal\bridge_main.cpp'
$bridge = Build-Test $bridgeSource 'crossdesk_terminal_bridge' | Select-Object -Last 1
Write-Host "PASS standalone terminal tests and bridge compile. Artifacts: $OutputDirectory"
