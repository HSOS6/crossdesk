#pragma once
#include "bridge_protocol.h"
#include <atomic>
#include <deque>
#include <mutex>
#include <thread>
#include <memory>
namespace crossdesk::terminal::bridge {
class Server : public std::enable_shared_from_this<Server> {
 public:
  struct Frame{Kind kind;std::string bytes;};
  static constexpr size_t kQueueLimit=256*1024;
   // Single attach lease, owned by the server. WT activation can outlive the
   // launcher process; the GUI must not race a second, shorter attach timer.
   static constexpr DWORD kAttachTimeoutMs=90000;
   enum class Failure { none, cancelled, attach_timeout, accept, peer_auth, io, resource };
   Failure Reason()const{return failure_.load();}
   DWORD ErrorCode()const{return error_code_.load();}
   const char* FailureStage()const {
     switch(Reason()) {case Failure::cancelled:return "cancelled";case Failure::attach_timeout:return "attach_timeout";
       case Failure::accept:return "pipe_accept";case Failure::peer_auth:return "peer_auth";
       case Failure::io:return "pipe_io";case Failure::resource:return "resource";default:return "none";}
   }
  static std::shared_ptr<Server> Start(const std::wstring& name,const std::wstring& image,DWORD attach_timeout=kAttachTimeoutMs){
    HANDLE pipe=CreateServer(name);if(pipe==INVALID_HANDLE_VALUE)return {};
    auto self=std::shared_ptr<Server>(new Server(pipe,image,attach_timeout));
    if(!self->stop_event_)return {};
    try{self->worker_=std::thread([self]{self->Run();});}catch(...){return {};}
    return self;
  }
  ~Server(){Stop();if(worker_.joinable()){if(worker_.get_id()==std::this_thread::get_id())worker_.detach();else worker_.join();}if(pipe_!=INVALID_HANDLE_VALUE)CloseHandle(pipe_);if(stop_event_)CloseHandle(stop_event_);}
  void Stop(){Mark(Failure::cancelled,ERROR_OPERATION_ABORTED);StopIo();}
  bool Connected()const{return connected_&&!stop_;}
  bool Stopped()const{return stop_;}
  bool Push(Kind kind,std::string bytes){std::lock_guard lock(mutex_);if(stop_||bytes.size()>kMaxPayload||out_bytes_+bytes.size()+sizeof(Header)>kQueueLimit){Stop();return false;}out_bytes_+=bytes.size()+sizeof(Header);out_.push_back({kind,std::move(bytes)});return true;}
  bool Pop(Frame& frame){std::lock_guard lock(mutex_);if(in_.empty())return false;frame=std::move(in_.front());in_.pop_front();in_bytes_-=frame.bytes.size()+sizeof(Header);return true;}
 private:
  Server(HANDLE pipe,std::wstring image,DWORD timeout):pipe_(pipe),image_(std::move(image)),attach_timeout_(timeout),created_(GetTickCount64()),stop_event_(CreateEventW(nullptr,TRUE,FALSE,nullptr)){}
  HANDLE pipe_;std::wstring image_;DWORD attach_timeout_;ULONGLONG created_;HANDLE stop_event_;std::thread worker_;
   std::atomic<Failure> failure_{Failure::none};std::atomic<DWORD> error_code_{ERROR_SUCCESS};
   void Mark(Failure reason,DWORD code){Failure expected=Failure::none;if(failure_.compare_exchange_strong(expected,reason))error_code_=code;}
   void StopIo(){stop_=true;if(stop_event_)SetEvent(stop_event_);}
  std::atomic<bool> stop_{false},connected_{false};
  std::mutex mutex_;std::deque<Frame> in_,out_;size_t in_bytes_=0,out_bytes_=0;
  bool Connect(){
    OVERLAPPED op{};op.hEvent=CreateEventW(nullptr,TRUE,FALSE,nullptr);if(!op.hEvent){Mark(Failure::resource,GetLastError());return false;}
    bool ok=false;
    if(!stop_){BOOL done=ConnectNamedPipe(pipe_,&op);DWORD error=GetLastError();
      if(done||error==ERROR_PIPE_CONNECTED)ok=true;
      else if(error==ERROR_IO_PENDING){HANDLE events[]={op.hEvent,stop_event_};const auto elapsed=GetTickCount64()-created_;const DWORD remaining=elapsed>=attach_timeout_?0:attach_timeout_-static_cast<DWORD>(elapsed);DWORD wait=WaitForMultipleObjects(2,events,FALSE,remaining);DWORD n;
        if(wait==WAIT_OBJECT_0)ok=GetOverlappedResult(pipe_,&op,&n,FALSE)!=FALSE;
        else {Mark(wait==WAIT_TIMEOUT?Failure::attach_timeout:Failure::cancelled,wait==WAIT_TIMEOUT?ERROR_TIMEOUT:ERROR_OPERATION_ABORTED);CancelIoEx(pipe_,&op);GetOverlappedResult(pipe_,&op,&n,TRUE);}}
       else Mark(Failure::accept,error);
    }CloseHandle(op.hEvent);return ok&&!stop_;
  }
  void Run(){
    std::thread writer;
    try {
      if(Connect()){
         if(!Peer(pipe_,true,image_)){Mark(Failure::peer_auth,ERROR_ACCESS_DENIED);StopIo();DisconnectNamedPipe(pipe_);return;}
        connected_=true;
        writer=std::thread([this]{try{while(!stop_){Frame frame;bool present=false;{
          std::lock_guard lock(mutex_);if(!out_.empty()){frame=std::move(out_.front());out_.pop_front();out_bytes_-=frame.bytes.size()+sizeof(Header);present=true;}}
          if(present){if(!Send(pipe_,frame.kind,frame.bytes,stop_event_)){Mark(Failure::io,GetLastError());StopIo();break;}}
          else WaitForSingleObject(stop_event_,10);
        }}catch(...){Stop();}});
        Frame frame;
        while(!stop_&&Receive(pipe_,frame.kind,frame.bytes,stop_event_)){
          std::lock_guard lock(mutex_);
          if(in_bytes_+frame.bytes.size()+sizeof(Header)>kQueueLimit){Stop();break;}
          in_bytes_+=frame.bytes.size()+sizeof(Header);in_.push_back(std::move(frame));
        }
      }
    }catch(...){Mark(Failure::resource,ERROR_NOT_ENOUGH_MEMORY);}
    if(!stop_)Mark(Failure::io,GetLastError());StopIo();connected_=false;if(writer.joinable())writer.join();DisconnectNamedPipe(pipe_);
  }
};
} // namespace crossdesk::terminal::bridge
