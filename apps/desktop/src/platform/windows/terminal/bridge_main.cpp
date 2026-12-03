#include "bridge_protocol.h"
#include "console_keys.h"
#include <atomic>
#include <iostream>
#include <mutex>
#include <thread>
using namespace crossdesk::terminal::bridge;
namespace {
struct ConsoleMode {
 HANDLE input=GetStdHandle(STD_INPUT_HANDLE),output=GetStdHandle(STD_OUTPUT_HANDLE);
 DWORD in_mode=0,out_mode=0;UINT in_cp=GetConsoleCP(),out_cp=GetConsoleOutputCP();bool valid=false;
 bool Enable(){if(!GetConsoleMode(input,&in_mode)||!GetConsoleMode(output,&out_mode))return false;valid=true;
 return SetConsoleMode(input,RawKeyRecordInputMode(in_mode))&&SetConsoleMode(output,out_mode|ENABLE_VIRTUAL_TERMINAL_PROCESSING|DISABLE_NEWLINE_AUTO_RETURN)&&SetConsoleCP(CP_UTF8)&&SetConsoleOutputCP(CP_UTF8);}
 ~ConsoleMode(){if(valid){SetConsoleMode(input,in_mode);SetConsoleMode(output,out_mode);SetConsoleCP(in_cp);SetConsoleOutputCP(out_cp);}}
};
}
int wmain(int argc,wchar_t**argv){
 if(argc!=3||std::wstring(argv[1])!=L"--pipe"||!ValidName(argv[2])){std::cerr<<"Invalid CrossDesk terminal connection.\n";return 2;}
 if(!WaitNamedPipeW(argv[2],10000)){const DWORD code=GetLastError();std::cerr<<"CrossDesk terminal attach failed: stage=wait_pipe win32="<<code<<". The local session is unavailable (expired, cancelled, or CrossDesk exited).\n";return 3;}
 HANDLE pipe=CreateFileW(argv[2],GENERIC_READ|GENERIC_WRITE,0,nullptr,OPEN_EXISTING,FILE_FLAG_OVERLAPPED|SECURITY_SQOS_PRESENT|SECURITY_IDENTIFICATION,nullptr);
 if(pipe==INVALID_HANDLE_VALUE){std::cerr<<"CrossDesk terminal attach failed: stage=open_pipe win32="<<GetLastError()<<".\n";return 3;}
 const auto self=ImagePath(GetCurrentProcess());const auto slash=self.find_last_of(L"\\/");
 if(!Peer(pipe,false,self.substr(0,slash+1)+L"CrossDesk.exe")){CloseHandle(pipe);std::cerr<<"CrossDesk terminal attach failed: stage=peer_auth win32="<<ERROR_ACCESS_DENIED<<". Expected same user/session and sibling CrossDesk.exe image.\n";return 4;}
 ConsoleMode console;if(!console.Enable()){CloseHandle(pipe);std::cerr<<"Windows Terminal console required.\n";return 5;}
 HANDLE stop=CreateEventW(nullptr,TRUE,FALSE,nullptr);if(!stop){CloseHandle(pipe);return 6;}
 std::mutex writes;auto stopped=[&]{return WaitForSingleObject(stop,0)==WAIT_OBJECT_0;};
 auto send=[&](Kind kind,const std::string& bytes){std::lock_guard lock(writes);if(!Send(pipe,kind,bytes,stop)){SetEvent(stop);return false;}return true;};
 std::thread input_thread;int result=1;bool received_exit=false;const char* failure_stage="receive";DWORD failure_code=ERROR_SUCCESS;
 try {
  input_thread=std::thread([&]{try {
    Keys encoder;Win32InputDecoder decoder;short old_x=0,old_y=0;
    while(!stopped()){
      // Run the deadline even when there are only focus/window records or no
      // console events at all; a lone Escape must not wait for the next key.
      auto tail=decoder.Flush(GetTickCount64());if(!tail.empty()&&!send(input,tail))break;
      CONSOLE_SCREEN_BUFFER_INFO info{};
      if(GetConsoleScreenBufferInfo(console.output,&info)){
        short x=info.srWindow.Right-info.srWindow.Left+1,y=info.srWindow.Bottom-info.srWindow.Top+1;
        if(x!=old_x||y!=old_y){old_x=x;old_y=y;uint16_t dimensions[]={static_cast<uint16_t>(x),static_cast<uint16_t>(y)};if(!send(resize,std::string(reinterpret_cast<const char*>(dimensions),sizeof(dimensions))))break;}
      }
      HANDLE handles[]={stop,console.input};DWORD wait=WaitForMultipleObjects(2,handles,FALSE,100);
      if(wait==WAIT_OBJECT_0)break;
       if(wait==WAIT_FAILED){SetEvent(stop);break;}
       if(wait!=WAIT_OBJECT_0+1){auto tail=decoder.Flush(GetTickCount64());if(!tail.empty()&&!send(input,tail))break;continue;}
      if(wait==WAIT_OBJECT_0+1){
        // Only this thread consumes console records; peek then read exactly
        // the available count. Window/focus events cannot block character IO.
        INPUT_RECORD events[64];DWORD count=0;
        if(!PeekConsoleInputW(console.input,events,64,&count)){SetEvent(stop);break;}
         if(!count){auto tail=decoder.Flush(GetTickCount64());if(!tail.empty()&&!send(input,tail))break;continue;}
        if(!ReadConsoleInputW(console.input,events,count,&count)){SetEvent(stop);break;}
        for(DWORD i=0;i<count;++i)if(events[i].EventType==KEY_EVENT){auto packet=encoder.Encode(events[i].Event.KeyEvent);if(!packet.empty()){auto bytes=decoder.Feed(packet,GetTickCount64());if(!bytes.empty()&&!send(input,bytes))break;}}
      }
    }
  }catch(...){} SetEvent(stop);});
  Kind kind;std::string bytes;
  while(!stopped()&&Receive(pipe,kind,bytes,stop)){
    if(kind==output){DWORD written=0;if(!WriteFile(console.output,bytes.data(),static_cast<DWORD>(bytes.size()),&written,nullptr)||written!=bytes.size()){failure_stage="console_output";failure_code=GetLastError();break;}}
    else if(kind==Kind::exit){if(bytes.size()==4){uint32_t code;memcpy(&code,bytes.data(),4);result=static_cast<int>(code);received_exit=true;}break;}
    else if(kind==error){failure_stage="remote_error";std::cerr<<"\r\nCrossDesk terminal: "<<bytes<<"\r\n";break;}
    else {failure_stage="unexpected_frame";break;}
  }
 if(!received_exit&&std::string(failure_stage)=="receive")failure_code=GetLastError();
 }catch(...){failure_stage="resource";failure_code=ERROR_NOT_ENOUGH_MEMORY;std::cerr<<"\r\nCrossDesk terminal resource failure.\r\n";}
 if(!received_exit)std::cerr<<"\r\nCrossDesk terminal ended: stage="<<failure_stage<<" win32="<<failure_code<<" (local bridge/transport closed, no remote exit status).\r\n";
  SetEvent(stop);if(input_thread.joinable())input_thread.join();CloseHandle(pipe);CloseHandle(stop);return result;
}
