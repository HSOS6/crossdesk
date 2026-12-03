#pragma once
#ifdef _WIN32
#include "platform/windows/terminal/conpty_process.h"
#include <atomic>
#include <chrono>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>
namespace crossdesk::terminal::pty {
class Host : public std::enable_shared_from_this<Host> {
 public:
  struct Snapshot{std::string bytes,state,error;unsigned code=0;};
  static std::shared_ptr<Host> Start(short columns,short rows,std::string* failure=nullptr){
    if(columns<2||columns>500||rows<2||rows>300)return {};
    auto self=std::shared_ptr<Host>(new Host);self->columns_=columns;self->rows_=rows;
    if(live_.fetch_add(1)>=8){--live_;return {};}
    try{std::thread([self]{try{self->Run();}catch(...){self->Stop();try{self->SetError("PTY_RESOURCE_ERROR");}catch(...){}}--live_;}).detach();}
    catch(...){--live_;return {};}return self;
  }
  // Never wait for the startup gate: the owning worker kills any process it
  // finishes creating and closes all handles during its own cleanup.
  void Stop() noexcept { stop_.store(true, std::memory_order_release); }
  bool Input(std::string bytes){std::lock_guard lock(mutex_);if(stop_||state_!="running"||bytes.empty()||bytes.size()>16384||pending_+bytes.size()>65536)return false;pending_+=bytes.size();input_.push_back(std::move(bytes));return true;}
  bool Resize(short x,short y){if(x<2||x>500||y<2||y>300)return false;std::lock_guard lock(mutex_);if(stop_)return false;columns_=x;rows_=y;resize_=true;return true;}
  Snapshot Poll(){std::lock_guard lock(mutex_);last_poll_=std::chrono::steady_clock::now();size_t n=output_.size()<16384?output_.size():16384;Snapshot s{output_.substr(0,n),state_=="exited"&&n<output_.size()?"running":state_,error_,code_};output_.erase(0,n);return s;}
 private:
  inline static std::atomic<unsigned> live_{0};
  std::atomic<bool> stop_{false};std::mutex gate_,mutex_;Process* active_=nullptr;
  std::deque<std::string> input_;size_t pending_=0;std::string output_,state_="starting",error_;unsigned code_=0;
  short columns_=100,rows_=30;bool resize_=false;
  std::chrono::steady_clock::time_point last_poll_=std::chrono::steady_clock::now();
  void SetError(const char* error){std::lock_guard lock(mutex_);error_=error;state_="failed";}
  static void Cancel(DWORD id){if(HANDLE t=OpenThread(THREAD_TERMINATE,FALSE,id)){CancelSynchronousIo(t);CloseHandle(t);}}
  void Run(){
    Process process;
    std::thread reader,writer;std::atomic<DWORD> writer_id{0};
    std::atomic<bool> reader_ready{false},launched{false};
    auto cleanup=[&]{
      {std::lock_guard lock(gate_);stop_=true;process.Kill();active_=nullptr;}
      if(writer.joinable()){Cancel(writer_id);writer.join();}
      reader_ready=true;process.BeginClose();if(reader.joinable())reader.join();process.FinalizeClose();
    };
    struct Guard{decltype(cleanup)& cleanup;~Guard(){cleanup();}} guard{cleanup};
    wchar_t system[MAX_PATH]{};if(!GetSystemDirectoryW(system,MAX_PATH)){SetError("PTY_SHELL_UNAVAILABLE");return;}
    const std::wstring exe=std::wstring(system)+L"\\cmd.exe";
    short initial_columns,initial_rows;{std::lock_guard lock(mutex_);initial_columns=columns_;initial_rows=rows_;}
    // Reserve the drainer thread before creating a console/process. Thread
    // exhaustion therefore cannot leave a live ConPTY without an output reader.
    reader=std::thread([&]{
      while(!reader_ready)Sleep(1);if(!launched)return;
      char buffer[16384];DWORD n;bool discard=false;
      while(process.Read(buffer,sizeof(buffer),n)&&n){
        if(discard)continue;
        try{bool overflow=false;{std::lock_guard lock(mutex_);overflow=output_.size()+n>256*1024;if(!overflow)output_.append(buffer,n);}
          if(overflow){discard=true;SetError("PTY_OUTPUT_BACKPRESSURE");Stop();}
        }catch(...){discard=true;Stop();try{SetError("PTY_READ_FAILED");}catch(...){} }
      }
    });
    {std::lock_guard lock(gate_);if(stop_)return;active_=&process;
      if(!process.Start(exe,L"\""+exe+L"\" /D",initial_columns,initial_rows)){SetError("PTY_START_FAILED");return;}}
    if(stop_){process.Kill();return;}
    launched=true;reader_ready=true;
    {std::lock_guard lock(mutex_);if(!stop_&&error_.empty())state_="running";}
    writer=std::thread([&]{writer_id=GetCurrentThreadId();try{while(!stop_){
      std::string bytes;short x=0,y=0;{
        std::lock_guard lock(mutex_);if(!input_.empty()){bytes=std::move(input_.front());input_.pop_front();pending_-=bytes.size();}
        if(resize_){x=columns_;y=rows_;resize_=false;}}
      if(x&&!process.Resize(x,y)){SetError("PTY_RESIZE_FAILED");Stop();break;}
      if(!bytes.empty()&&!process.Write(bytes.data(),static_cast<DWORD>(bytes.size()))){SetError("PTY_WRITE_FAILED");Stop();break;}
      Sleep(10);
    }}catch(...){Stop();try{SetError("PTY_WRITE_FAILED");}catch(...){} }});
    DWORD exit_code=0;bool exited=false;const auto begin=std::chrono::steady_clock::now();
    while(!stop_){if(process.Exited(exit_code)){exited=true;break;}
      bool timeout=false;{std::lock_guard lock(mutex_);auto now=std::chrono::steady_clock::now();timeout=now-last_poll_>std::chrono::seconds(30)||now-begin>std::chrono::minutes(30);}
      if(timeout){SetError("PTY_TIMEOUT");break;}Sleep(10);
    }
    cleanup();
    std::lock_guard lock(mutex_);if(error_.empty())state_=exited?"exited":"closed";code_=exit_code;
  }
};
} // namespace crossdesk::terminal::pty
#endif
