#pragma once
#ifdef _WIN32
#include <windows.h>
#include <string>
#include <vector>
namespace crossdesk::terminal::pty {
// Low-level ownership only. Start/Resize/Write/Read/Close are worker operations,
// NEVER UI-thread operations. Caller keeps a reader draining while Close runs.
class Process {
 public:
  using CreateFn = HRESULT (WINAPI*)(COORD,HANDLE,HANDLE,DWORD,HPCON*);
  using ResizeFn = HRESULT (WINAPI*)(HPCON,COORD);
  using CloseFn = void (WINAPI*)(HPCON);
  Process() {
    const auto kernel=GetModuleHandleW(L"kernel32.dll");
    create_=reinterpret_cast<CreateFn>(GetProcAddress(kernel,"CreatePseudoConsole"));
    resize_=reinterpret_cast<ResizeFn>(GetProcAddress(kernel,"ResizePseudoConsole"));
    close_=reinterpret_cast<CloseFn>(GetProcAddress(kernel,"ClosePseudoConsole"));
  }
  Process(const Process&)=delete; Process& operator=(const Process&)=delete;
  ~Process(){ Close(); }
  bool Available() const { return create_ && resize_ && close_; }
  bool Start(const std::wstring& executable, std::wstring command, short columns=100, short rows=30) {
    if (!Available() || process_ || !ValidSize(columns,rows)) return false;
    HANDLE in_read=nullptr,out_write=nullptr;
    struct LocalPipes {HANDLE& in;HANDLE& out;~LocalPipes(){if(in)CloseHandle(in);if(out)CloseHandle(out);}} pipes{in_read,out_write};
    auto fail=[&]{Drop(in_read);Drop(out_write);Drop(output_);Close();return false;}; // Startup has no reader: break output pipe before HPCON close.
    bool success=false;
    struct FailureGuard{decltype(fail)& fn;bool& success;~FailureGuard(){if(!success)fn();}} failure{fail,success};
    if(!CreatePipe(&in_read,&input_,nullptr,0) || !CreatePipe(&output_,&out_write,nullptr,0)) return fail();
    if(FAILED(create_({columns,rows},in_read,out_write,0,&console_))) return fail();
    Drop(in_read);Drop(out_write);
    SIZE_T bytes=0; InitializeProcThreadAttributeList(nullptr,1,0,&bytes);
    std::vector<unsigned char> buffer(bytes);
    auto attributes=reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(buffer.data());
    if(!InitializeProcThreadAttributeList(attributes,1,0,&bytes)) return fail();
    struct Attributes { LPPROC_THREAD_ATTRIBUTE_LIST p; ~Attributes(){DeleteProcThreadAttributeList(p);} } guard{attributes};
    if(!UpdateProcThreadAttribute(attributes,0,PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE,console_,sizeof(console_),nullptr,nullptr)) return fail();
    job_=CreateJobObjectW(nullptr,nullptr);
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
    limits.BasicLimitInformation.LimitFlags=JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
    limits.BasicLimitInformation.ActiveProcessLimit=16;
    if(!job_ || !SetInformationJobObject(job_,JobObjectExtendedLimitInformation,&limits,sizeof(limits))) return fail();
    STARTUPINFOEXW startup{}; startup.StartupInfo.cb=sizeof(startup);startup.lpAttributeList=attributes;
    
     // Do not inherit the GUI/logger or CLI parent's redirected standard handles.
     // With the PSEUDOCONSOLE attribute, explicit invalid handles request the
     // attached console's streams. Leaving dwFlags=0 can preserve a pipe stdin
     // (EOF) or log stdout, so cmd exits or writes outside the remote terminal.
     // This is per-child setup; changing process-global SetStdHandle would race
     // other host threads and must never be used here.
     startup.StartupInfo.dwFlags=STARTF_USESTDHANDLES;
     startup.StartupInfo.hStdInput=INVALID_HANDLE_VALUE;
     startup.StartupInfo.hStdOutput=INVALID_HANDLE_VALUE;
     startup.StartupInfo.hStdError=INVALID_HANDLE_VALUE;

    PROCESS_INFORMATION child{};
    if(!CreateProcessW(executable.c_str(),command.data(),nullptr,nullptr,FALSE,
        EXTENDED_STARTUPINFO_PRESENT|CREATE_SUSPENDED,nullptr,nullptr,&startup.StartupInfo,&child)) return fail();
    process_=child.hProcess;
    const bool assigned=AssignProcessToJobObject(job_,process_)!=FALSE;
    const bool resumed=assigned && ResumeThread(child.hThread)!=DWORD(-1);
    CloseHandle(child.hThread);
    if(!resumed){TerminateProcess(process_,1);return fail();}
    success=true;return true;
  }
  bool Resize(short columns,short rows){return console_ && ValidSize(columns,rows) && SUCCEEDED(resize_(console_,{columns,rows}));}
  bool Write(const char* bytes,DWORD size){DWORD done=0;return input_ && size<=16384 && WriteFile(input_,bytes,size,&done,nullptr) && done==size;}
  bool Read(char* bytes,DWORD capacity,DWORD& count){count=0;return output_ && ReadFile(output_,bytes,capacity,&count,nullptr);}
  bool Exited(DWORD& code)const {return process_ && WaitForSingleObject(process_,0)==WAIT_OBJECT_0 && GetExitCodeProcess(process_,&code);}
  // Signal job termination first, then close the pseudo console on the owning
  // teardown worker. An independent reader must stay alive during this call.
  void Kill(){if(job_)TerminateJobObject(job_,1);}
  // Stop input writer before BeginClose; keep output reader draining until it
  // reaches EOF, then join it and call FinalizeClose. Never close a handle under
  // an active ReadFile/WriteFile.
  void BeginClose(){Kill();Drop(input_);if(console_){close_(console_);console_=nullptr;}}
  void FinalizeClose(){Drop(output_);Drop(process_);Drop(job_);}
  void Close(){BeginClose();FinalizeClose();} // Only when no external IO threads remain.
 private:
  static bool ValidSize(short x,short y){return x>=2 && x<=500 && y>=2 && y<=300;}
  static void Drop(HANDLE& h){if(h){CloseHandle(h);h=nullptr;}}
  CreateFn create_=nullptr;ResizeFn resize_=nullptr;CloseFn close_=nullptr;
  HPCON console_=nullptr;HANDLE input_=nullptr,output_=nullptr,process_=nullptr,job_=nullptr;
};
} // namespace crossdesk::terminal::pty
#endif
