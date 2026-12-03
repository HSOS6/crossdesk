// Regression for valid redirected (CLI/logging) and invalid (GUI) parent stdio.
// No installed application, remote host or service is contacted.
#include "platform/windows/terminal/conpty_process.h"
#include <iostream>
#include <string>
#include <thread>
using crossdesk::terminal::pty::Process;

int wmain(int argc, wchar_t**) {
  if (argc > 1) {
    DWORD mode = 0;
    if (!GetConsoleMode(GetStdHandle(STD_INPUT_HANDLE), &mode)) return 21;
    if (!GetConsoleMode(GetStdHandle(STD_OUTPUT_HANDLE), &mode)) return 22;
    if (!GetConsoleMode(GetStdHandle(STD_ERROR_HANDLE), &mode)) return 23;
    const char text[] = "CONPTY_STDIO_OK\r\n";
    DWORD done = 0;
    return WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), text, sizeof(text)-1, &done, nullptr) ? 7 : 24;
  }
  wchar_t executable[32768];GetModuleFileNameW(nullptr, executable, 32768);
  for (int invalid = 0; invalid < 2; ++invalid) {
    Process process;
    HANDLE in=GetStdHandle(STD_INPUT_HANDLE),out=GetStdHandle(STD_OUTPUT_HANDLE),err=GetStdHandle(STD_ERROR_HANDLE);
    if(invalid){SetStdHandle(STD_INPUT_HANDLE,INVALID_HANDLE_VALUE);SetStdHandle(STD_OUTPUT_HANDLE,INVALID_HANDLE_VALUE);SetStdHandle(STD_ERROR_HANDLE,INVALID_HANDLE_VALUE);}
    const bool started=process.Start(executable,std::wstring(L"\"")+executable+L"\" child");
    if(invalid){SetStdHandle(STD_INPUT_HANDLE,in);SetStdHandle(STD_OUTPUT_HANDLE,out);SetStdHandle(STD_ERROR_HANDLE,err);}
    if(!started){std::cerr<<"ConPTY startup failed\n";return 1;}
    std::string output;
    std::thread reader([&]{char buffer[4096];DWORD n=0;while(process.Read(buffer,sizeof(buffer),n)&&n)output.append(buffer,n);});
    DWORD exit_code=0;bool exited=false;
    for(int i=0;i<500;++i){if(process.Exited(exit_code)){exited=true;break;}Sleep(10);}
    process.BeginClose();reader.join();process.FinalizeClose();
    if(!exited||exit_code!=7||output.find("CONPTY_STDIO_OK")==std::string::npos){
      std::cerr<<"ConPTY streams not assigned: invalid_parent="<<invalid<<" exit="<<exit_code<<" bytes="<<output.size()<<"\n";return 2;
    }
    if(GetStdHandle(STD_INPUT_HANDLE)!=in||GetStdHandle(STD_OUTPUT_HANDLE)!=out||GetStdHandle(STD_ERROR_HANDLE)!=err)return 3;
  }
  std::cout<<"PASS ConPTY stdin/stdout/stderr with redirected and invalid parent handles; no parent mutation\n";
}
