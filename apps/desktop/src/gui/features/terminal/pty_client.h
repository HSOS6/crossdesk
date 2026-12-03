#pragma once
#ifdef _WIN32
#include "runtime/remote_session.h"
#include "platform/windows/terminal/bridge_server.h"
#include <objbase.h>
#include <filesystem>
#include <functional>
namespace crossdesk::terminal::pty {
inline std::wstring QuoteArgument(const std::wstring& value){
 std::wstring out=L"\"";size_t slashes=0;
 for(wchar_t c:value){if(c==L'\\'){++slashes;continue;}if(c==L'\"')out.append(slashes*2+1,L'\\');else out.append(slashes,L'\\');slashes=0;out+=c;}
 out.append(slashes*2,L'\\');return out+L"\"";
}
class Client {
 public:
 using Session=gui_detail::RemoteSession;
 using Current=std::function<bool(const std::shared_ptr<Session>&)>;
 Client(std::shared_ptr<Session> s,Current current):session_(std::move(s)),current_(std::move(current)),stamp_(session_->connected_at_ms_.load()){}
 ~Client(){Cancel();if(server_)server_->Stop();}
 bool Open(std::string& error){
  if(!Ready()){error="远程连接不可用或处于观看模式";return false;}
  {std::lock_guard lock(session_->pty_mutex_);if(!session_->pty_client_.supported){error="被控端未提供交互终端能力：请确认被控端已更新程序及后台服务，并在登录用户桌面运行 CrossDesk";return false;}session_->pty_client_.Reset(stamp_);}
  wchar_t local[32768];DWORD n=GetEnvironmentVariableW(L"LOCALAPPDATA",local,32768);
  if(!n||n>=32768){error="无法定位 Windows Terminal";return false;}
  const std::wstring wt=std::wstring(local)+L"\\Microsoft\\WindowsApps\\wt.exe";
  if(GetFileAttributesW(wt.c_str())==INVALID_FILE_ATTRIBUTES){error="未安装 Windows Terminal，请先安装后重试";return false;}
  const auto image=bridge::ImagePath(GetCurrentProcess());auto slash=image.find_last_of(L"\\/");
  if(slash==std::wstring::npos){error="无法定位终端桥接程序";return false;}
  const auto helper=image.substr(0,slash+1)+L"crossdesk_terminal_bridge.exe";
  if(GetFileAttributesW(helper.c_str())==INVALID_FILE_ATTRIBUTES){error="缺少终端桥接程序，请使用完整便携目录";return false;}
  GUID guid{};if(FAILED(CoCreateGuid(&guid))){error="无法创建终端会话";return false;}
  static constexpr wchar_t hex[]=L"0123456789abcdef";std::wstring name=L"\\\\.\\pipe\\CrossDesk.Terminal.";
  for(unsigned char b:std::string(reinterpret_cast<const char*>(&guid),sizeof(guid))){name+=hex[b>>4];name+=hex[b&15];}
  server_=bridge::Server::Start(name,helper);if(!server_){error="无法创建本地终端桥接";return false;}
  // No device-supplied text becomes a WT command argument (including ';').
  std::wstring command=QuoteArgument(wt)+L" -w new new-tab --title CrossDesk "+QuoteArgument(helper)+L" --pipe "+QuoteArgument(name);
  STARTUPINFOW startup{};startup.cb=sizeof(startup);PROCESS_INFORMATION process{};
  if(!CreateProcessW(wt.c_str(),command.data(),nullptr,nullptr,FALSE,0,nullptr,nullptr,&startup,&process)){
   const DWORD code=GetLastError();server_->Stop();error="Windows Terminal 启动失败（CreateProcess，Win32="+std::to_string(code)+"）";return false;
  }
  CloseHandle(process.hThread);CloseHandle(process.hProcess);opened_=Now();return true;
 }
 bool Done()const{return done_;}
 std::string TakeError(){auto error=std::move(error_);error_.clear();return error;}
 void Tick(){
  if(done_)return;const auto now=Now();
  if(finishing_){
   // Bridge exits only after receiving all prior output followed by exit. Its
   // pipe close is the drain acknowledgement; never discard at a fixed 750ms.
   if(server_->Stopped()){done_=true;return;}
   if(now-finished_>15000){error_="Windows Terminal 未完成输出，终端已关闭";server_->Stop();done_=true;}
   return;
  }
  if(!Ready()){Fail("远程连接已断开或切换为观看模式");return;}
  if(!server_||server_->Stopped()){Fail(server_?"终端桥接失败（阶段="+std::string(server_->FailureStage())+"，Win32="+std::to_string(server_->ErrorCode())+"）":"本地终端桥接未创建");return;}
  // Server owns the attach deadline; WT cold activation must not race a GUI timer.
   if(!server_->Connected())return;
  std::optional<nlohmann::json> response;bool pending=false,expired=false,input_ready=false;std::string operation;uint64_t request_id=0;
  {std::lock_guard lock(session_->pty_mutex_);auto& s=session_->pty_client_;expired=s.TimedOut(now);pending=s.pending!=0;response=s.TakeReply(&request_id,&operation);input_ready=s.InputReady();}
  const auto stage=[](const std::string& op){
   if(op=="start")return "ConPTY 启动";if(op=="input")return "终端输入";
   if(op=="resize")return "终端调整尺寸";if(op=="close")return "终端关闭";
   if(op=="poll")return "终端输出轮询";return "终端请求";
  };
  if(expired){Fail(std::string(stage(operation))+"响应超时（request_id="+std::to_string(request_id)+"），已停止；输入不会重发");return;}
  if(response){
   if(!(*response)["ok"].get<bool>()){
     std::string detail;
     const auto error=response->find("error");
     if(error!=response->end()&&error->is_string()){
      const auto& code=error->get_ref<const std::string&>();
      if(!code.empty()&&code.size()<=48&&code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_")==std::string::npos)
       detail="："+code;
     }
     Fail(std::string(stage(operation))+"请求被拒绝（request_id="+std::to_string(request_id)+"）"+detail);return;
    }
   const auto& result=(*response)["result"];std::string bytes;Decode(result["bytes"],bytes);
   if(!bytes.empty()&&!server_->Push(bridge::output,std::move(bytes))){Fail("终端输出积压，连接已停止");return;}
   const auto state=result["state"].get<std::string>();
   if(state=="failed"){
     std::string message="远端 ConPTY 启动或运行失败";
     const auto error=result.find("error");
     if(error!=result.end()&&error->is_string()){
      const auto& code=error->get_ref<const std::string&>();
      if(!code.empty()&&code.size()<=48&&code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_")==std::string::npos)
       message+="（"+code+"）";
     }
     Fail(message);return;
    }
    if(state=="exited"||state=="closed"){ 
    const uint32_t code=result["exit_code"].get<uint32_t>();
    if(!server_->Push(bridge::Kind::exit,std::string(reinterpret_cast<const char*>(&code),sizeof(code)))){Fail("终端退出消息无法送达");return;}
    finishing_=true;finished_=now;return;
   }
  }
  if(pending)return;
  if(!started_){started_=true;Send("start");return;}
  // Leave key bytes in the bounded local bridge queue until the remote PTY
  // is running; Host::Input deliberately rejects bytes during startup.
  if(!input_ready){
   if(now-last_poll_>=75){last_poll_=now;Send("poll");}
   return;
  }
  bridge::Server::Frame frame;
  if(server_->Pop(frame)){
   if(frame.kind==bridge::input){Send("input",frame.bytes);return;}
   if(frame.kind==bridge::resize&&frame.bytes.size()==4){uint16_t dimensions[2];memcpy(dimensions,frame.bytes.data(),4);if(dimensions[0]>=2&&dimensions[0]<=500&&dimensions[1]>=2&&dimensions[1]<=300)Send("resize",{},dimensions[0],dimensions[1]);return;}
   if(frame.kind==bridge::close){Fail({});return;}
   Fail("终端桥接消息无效");return;
  }
  if(now-last_poll_>=75){last_poll_=now;Send("poll");}
 }
 private:
 std::shared_ptr<Session> session_;Current current_;uint64_t stamp_,opened_=0,last_poll_=0,finished_=0;
 std::shared_ptr<bridge::Server> server_;bool started_=false,done_=false,finishing_=false,cancelled_=false;std::string error_;
 static uint64_t Now(){return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();}
 bool Transport()const{return session_&&current_(session_)&&!session_->closing_&&session_->peer_&&session_->connected_at_ms_.load()==static_cast<int64_t>(stamp_)&&session_->connection_status_==MiniRtcConnectionStatus::MiniRtcConnectionConnected;}
 bool Ready()const{return Transport()&&session_->control_mouse_;}
 bool Wire(const std::string& wire){return !wire.empty()&&Transport()&&MiniRtcSendReliableDataFrame(session_->peer_,wire.data(),wire.size(),session_->control_data_label_.c_str())==0;}
 void Send(const std::string& op,const std::string& bytes={},unsigned x=100,unsigned y=30){
  std::string wire;{std::lock_guard lock(session_->pty_mutex_);wire=session_->pty_client_.Begin(op,Now(),bytes,x,y);}
  if(!Wire(wire))Fail("终端请求发送失败，输入不会重发");
 }
 void Cancel(){if(cancelled_||!started_)return;cancelled_=true;if(!Transport())return;std::string wire;{std::lock_guard lock(session_->pty_mutex_);wire=session_->pty_client_.Cancel(Now());}Wire(wire);}
 void Fail(const std::string& error){
   error_=error;Cancel();
   // Queue the diagnostic after all accepted output and let the helper close
   // its pipe as acknowledgement. Stopping immediately after Push discards the
   // error before the writer can send it. The existing drain deadline bounds it.
   if(server_&&!error.empty()&&server_->Connected()&&server_->Push(bridge::error,error)){
    finishing_=true;finished_=Now();return;
   }
   if(server_)server_->Stop();done_=true;
  }
};
}
#endif
