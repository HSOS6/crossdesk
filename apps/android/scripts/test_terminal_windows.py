#!/usr/bin/env python3
"""Offline, independent terminal checks. Never runs Gradle/Xmake/product builds.
Uses existing SDK/R.jar and existing native dependency flags; no downloads.
The host JSON shim tests object/state handling only, not Android JSON parsing.
"""
import os
from pathlib import Path
import re
import subprocess

root = Path(__file__).resolve().parents[1]
java_home = Path(os.environ['JAVA_HOME'])
sdk = Path(os.environ['ANDROID_HOME'])
java, javac = java_home / 'bin/java.exe', java_home / 'bin/javac.exe'
out = root / 'test/terminal-out'
out.mkdir(parents=True, exist_ok=True)

def run(args, cwd=root):
    subprocess.run([str(arg) for arg in args], cwd=cwd, check=True)

sources = list((root / 'app/src/main/java').rglob('*.java'))
r_jar = root / 'app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar'
if not r_jar.is_file():
    raise SystemExit('Existing generated R.jar is required; this check does not generate resources.')
run([javac, '-encoding', 'UTF-8', '-source', '17', '-target', '17', '-classpath',
     str(sdk / 'platforms/android-36/android.jar') + os.pathsep + str(r_jar), '-d', out / 'app', *sources])
host = list((root / 'test/host').rglob('*.java'))
package = root / 'app/src/main/java/cn/crossdesk/mobile'
run([javac, '-encoding', 'UTF-8', '-d', out / 'host', *host,
     package / 'TerminalSession.java', package / 'TerminalTranscript.java'])
run([java, '-cp', out / 'host', 'cn.crossdesk.mobile.TerminalTest'])
run(['cmd.exe', '/d', '/c', root / 'native/tests/build_terminal_tests.cmd'])
# Reuse already-installed include paths, without invoking any recipe/build system.
dep = root / '.native/build/.deps/crossdesk_android/android/arm64-v8a/release/rtc_bridge.cpp.o.d'
text = dep.read_text(encoding='utf-8').split('files =', 1)[0]
tokens = [a or b for a, b in re.findall(r'\[\[(.*?)\]\]|"([^"\n]*)"', text)]
if not tokens or 'clang++' not in tokens[0]:
    raise SystemExit('Existing NDK rtc_bridge dependency flags unavailable.')
compiler = tokens[0]
if not Path(compiler).is_file() and Path(compiler + '.exe').is_file():
    compiler += '.exe'
run([compiler, *tokens[1:], '-fsyntax-only', 'rtc_bridge.cpp'], cwd=root / 'native')
print('Android terminal checks passed: Java compile, host state/transcript, native schema, NDK bridge syntax.')
