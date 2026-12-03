#pragma once
#ifdef _WIN32
#include "lease_guard.h"
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <nlohmann/json.hpp>
#include <algorithm>
#include <array>
#include <chrono>
#include <charconv>
#include <filesystem>
#include <fstream>
#include <functional>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <tuple>
#include <vector>

namespace crossdesk::pf {
using Json = nlohmann::json;
using Clock = std::chrono::steady_clock;
inline int Port(std::string_view s) {
  int n=0;auto [p,e]=std::from_chars(s.data(),s.data()+s.size(),n);
  return e==std::errc{}&&p==s.data()+s.size()&&n>0&&n<=65535?n:0;
}
// Compatibility storage only: authorization remains device/transport-wide.
struct Policy {std::set<int> ports;void Load(std::filesystem::path){ports.clear();}};
struct Socket {
  SOCKET fd=INVALID_SOCKET;
  Socket()=default;Socket(const Socket&)=delete;Socket& operator=(const Socket&)=delete;
  ~Socket(){reset();}
  void reset(){if(fd!=INVALID_SOCKET)closesocket(fd);fd=INVALID_SOCKET;}
  bool configure(){u_long one=1;return fd!=INVALID_SOCKET&&ioctlsocket(fd,FIONBIO,&one)==0;}
  bool open(){fd=socket(AF_INET,SOCK_STREAM,IPPROTO_TCP);return configure();}
  // CrossDesk safety boundary, NOT a proven restriction of UU Remote.
  static sockaddr_in Address(int port,std::string_view host="127.0.0.1"){sockaddr_in a{};a.sin_family=AF_INET;a.sin_port=htons(static_cast<u_short>(port));if(host.empty()||host=="localhost")host="127.0.0.1";if(InetPtonA(AF_INET,std::string(host).c_str(),&a.sin_addr)!=1||ntohl(a.sin_addr.s_addr)!=INADDR_LOOPBACK)a.sin_addr.s_addr=htonl(INADDR_LOOPBACK);return a;}
};

// UI-thread confined. The owner must check its admitted transport lease before
// Receive/Tick and destroy this object when that lease retires. PF1: is only the
// existing transport demultiplexer; pf2 JSON is an independently negotiated,
// CrossDesk-owned protocol. Legacy PF1 never enables these rules.
class Tunnel {
 public:
  using Send=std::function<bool(const Json&)>;
  using Now=std::function<Clock::time_point()>;
  enum class RuleState {Stopped,Enabling,Listening,Disabling,Failed};
  explicit Tunnel(bool host,Now now=[] {return Clock::now();}):host_(host),now_(std::move(now)){}
  std::set<int> catalogue;bool listed=false;
  std::string status;
  int Listening()const{return state_==RuleState::Listening?local_:0;}
  int Active()const{return static_cast<int>(flows_.size());}
  int Rules()const{return static_cast<int>(rules_.size());}
  size_t PendingBytes()const{size_t n=0;for(auto& [_,f]:flows_)n+=f->pending.size();return n;}
  uint64_t LocalWriteRetries()const{return local_write_retries_;}
  int Generation()const{return generation_;}
  RuleState State()const{return state_;}
  bool Failed()const{return state_==RuleState::Failed;}
  bool Supported()const{return listed&&negotiated_;}
  static int Allocate(){return serial_==INT_MAX?0:++serial_;}
  static Json Packet(const char* op,int id=0){return {{"type","pf2"},{"version",2},{"op",op},{"id",id}};}
  static int Number(const Json& v){
    if(v.is_number_unsigned()){auto n=v.get<uint64_t>();return n<=INT_MAX?static_cast<int>(n):0;}
    if(v.is_number_integer()){auto n=v.get<int64_t>();return n>0&&n<=INT_MAX?static_cast<int>(n):0;}return 0;
  }
  static int Int(const Json& j,const char* k){auto i=j.find(k);return i==j.end()?0:Number(*i);}
  static Json Scoped(const char* op,int rule,int gen,int flow=0){auto p=Packet(op,flow);p["rule"]=rule;p["generation"]=gen;return p;}
  bool Negotiate(const Send& send){
    listed=false;negotiated_=false;hello_=Allocate();hello_deadline_=now_()+std::chrono::seconds(6);
    auto p=Packet("hello");p["request"]=hello_;status="正在协商双端规则协议 v2";
    if(!hello_||!send(p)){hello_=0;status="能力协商发送失败";return false;}return true;
  }
  void AdoptCapabilities(const Tunnel& directory){listed=directory.listed;negotiated_=directory.negotiated_;}
  bool Start(int local,int target_port,int rule,const Send& send){return Start(local,"127.0.0.1",target_port,rule,send);}
  bool Start(int local,std::string target,int target_port,int rule,const Send& send){
    in_addr address{};const bool loopback=target=="localhost"||(InetPtonA(AF_INET,target.c_str(),&address)==1&&ntohl(address.s_addr)==INADDR_LOOPBACK);if(host_||!Supported()||state_==RuleState::Enabling||state_==RuleState::Listening||local<1||local>65535||target_port<1||target_port>65535||rule<1||!loopback)return false;
    rule_=rule;generation_=Allocate();if(!generation_)return false;
    local_=local;target_=target_port;target_host_=std::move(target);state_=RuleState::Enabling;deadline_=now_()+std::chrono::seconds(10);status="正在等待远端规则启用确认";
    auto p=Scoped("rule_enable",rule_,generation_);p["port"]=target_;p["target"]=target_host_;
    if(!send(p)){FailRule("规则启用请求发送失败",send);return false;}return true;
  }
  void Stop(const Send& send){
    if(host_){rules_.clear();flows_.clear();return;}
    state_=RuleState::Disabling;flows_.clear();listener_.reset();local_=0;
    if(rule_&&generation_)send(Scoped("rule_disable",rule_,generation_));
    state_=RuleState::Stopped;status.clear();
  }
  static void DisableAll(const Send& send){auto p=Packet("disable_all");p["generation"]=Allocate();send(p);}
  void Receive(const Json& p,const std::set<int>&,const Send& send){
    if(!p.is_object()||p.dump().size()>8396)return;
    if(p.value("type",Json{})=="pf1"){ 
      if(!host_&&p.value("op",Json{})=="ports"&&!negotiated_){hello_=0;listed=false;status="旧端仅支持 PF1；双端升级后才能使用规则映射";}
      return;
    }
    if(p.value("type",Json{})!="pf2"||Int(p,"version")!=2)return;
    auto oi=p.find("op");if(oi==p.end()||!oi->is_string())return;const auto op=oi->get<std::string>();
    if(host_&&op=="hello"){
      int request=Int(p,"request");if(!request)return;auto q=Packet("hello_ack");q["request"]=request;q["rules"]=true;q["version"]=2;
      // A reliable send cannot report delivery: commit the negotiated state and
      // let the peer's own hello deadline handle a frame that was truly lost.
      send(q);negotiated_=true;return;
    }
    if(!host_&&op=="hello_ack"){
      if(hello_&&Int(p,"request")==hello_&&p.value("rules",Json{})==true&&Int(p,"version")==2&&now_()<=hello_deadline_){listed=negotiated_=true;hello_=0;status.clear();}return;
    }
    if(!negotiated_)return;
    int rule=Int(p,"rule"),gen=Int(p,"generation"),id=Int(p,"id");
    if(host_&&op=="disable_all"){
      // Both this watermark and rule generations originate from this single
      // controller's monotonic allocator, never from the host allocator.
      all_disabled_=(std::max)(all_disabled_,gen);
      for(auto it=rules_.begin();it!=rules_.end();)if(it->second.generation<=all_disabled_){EraseFlows(it->first,it->second.generation);it=rules_.erase(it);}else ++it;
      auto q=Packet("all_disabled");q["generation"]=gen;send(q);return;
    }
    if(!rule||!gen)return;
    if(host_){
      if(op=="rule_enable"){
        int port=Int(p,"port");auto ti=p.find("target");std::string target=ti!=p.end()&&ti->is_string()?ti->get<std::string>():"127.0.0.1";in_addr target_addr{};const bool loopback=target=="localhost"||(InetPtonA(AF_INET,target.c_str(),&target_addr)==1&&ntohl(target_addr.s_addr)==INADDR_LOOPBACK);auto old=history_.find(rule);
        if(gen<=all_disabled_||(old!=history_.end()&&gen<=old->second)){Error(p,gen==(old==history_.end()?0:old->second)?"duplicate_rule":"stale_generation",send);return;}
        // Replacing an active rule of the same id is allowed only for a newer
        // generation: the client's earlier rule_disable may have been lost, and
        // a fresh enable is then the only way to re-synchronise both sides.
        auto active=rules_.find(rule);
        if(active!=rules_.end()&&gen<=active->second.generation){Error(p,"rule_active",send);return;}
        if(port<1||port>65535||!loopback||(active==rules_.end()&&rules_.size()>=16)||(old==history_.end()&&history_.size()>=256)){Error(p,"rule_limit_or_invalid",send);return;}
        if(active!=rules_.end()){EraseFlows(rule,active->second.generation);rules_.erase(active);}
        history_[rule]=gen;rules_.emplace(rule,Rule{gen,port,0,target});
        // Keep the rule even if the send reports failure: the frame may have been
        // delivered. A lost ready frame is resolved by the client's enable
        // deadline (rule_disable) or by the next generation's replacement.
        send(Scoped("rule_ready",rule,gen));return;
      }
      auto r=rules_.find(rule);
      if(op=="rule_disable"){
        if(r!=rules_.end()&&r->second.generation==gen){EraseFlows(rule,gen);rules_.erase(r);}
        // Tombstones also protect against disable overtaking a delayed enable.
        auto h=history_.find(rule);if(h!=history_.end())h->second=(std::max)(h->second,gen);else if(history_.size()<256)history_.emplace(rule,gen);
        send(Scoped("rule_disabled",rule,gen));return;
      }
      if(r==rules_.end()){if(op!="close"&&op!="error")Error(p,"rule_unknown",send);return;}
      if(r->second.generation!=gen){if(op!="close"&&op!="error")Error(p,"stale_generation",send);return;}
      if(op=="open"){
        if(!id)return;
        if(id<=r->second.last_flow){flows_.erase(Key{rule,gen,id});Error(p,"duplicate_stream",send);return;}
        r->second.last_flow=id;
        if(flows_.size()>=16){Error(p,"stream_limit",send);return;}
        auto f=std::make_unique<Flow>();f->handshake=now_()+std::chrono::seconds(10);auto a=Socket::Address(r->second.port,r->second.target);
        if(!f->sock.open()){Error(p,"socket_failed",send);return;}
        if(connect(f->sock.fd,reinterpret_cast<sockaddr*>(&a),sizeof(a))==0){
          f->ready=true;
          // Register the flow before emitting ready: the ready frame may be
          // delivered even when the send reports failure, and a registered flow
          // keeps the socket reachable for the peer's following data frames.
          const bool advertised=send(Scoped("ready",rule,gen,id));
          flows_.emplace(Key{rule,gen,id},std::move(f));
          (void)advertised;return;
        }
        if(WSAGetLastError()!=WSAEWOULDBLOCK){Error(p,"connect_failed",send);return;}
        flows_.emplace(Key{rule,gen,id},std::move(f));return;
      }
    }else{
      if(rule!=rule_||gen!=generation_)return;
      if(op=="rule_ready"){
        if(state_!=RuleState::Enabling)return;
        if(now_()>deadline_){FailRule("远端规则确认超时",send);return;}
        BOOL exclusive=TRUE;auto a=Socket::Address(local_);
        if(!listener_.open()||setsockopt(listener_.fd,SOL_SOCKET,SO_EXCLUSIVEADDRUSE,reinterpret_cast<const char*>(&exclusive),sizeof(exclusive))||bind(listener_.fd,reinterpret_cast<sockaddr*>(&a),sizeof(a))||listen(listener_.fd,4))FailRule("本地监听端口不可用",send);
        else{state_=RuleState::Listening;status.clear();}return;
      }
      if(op=="error"&&!id){FailRule("远端规则拒绝: "+Reason(p),send);return;}
      if(state_!=RuleState::Listening)return;
    }
    if(!id)return;auto it=flows_.find(Key{rule,gen,id});
    if(it==flows_.end()){if(op!="close"&&op!="error")Error(p,"stream_unknown",send);return;}
    auto& f=*it->second;
    auto abort=[&](const char* reason){Error(p,reason,send);flows_.erase(it);};
    if(op=="close"||op=="error"){if(!host_&&op=="error")status="流失败: "+Reason(p);flows_.erase(it);return;}
    if(!host_&&op=="ready"&&!f.ready){if(now_()>f.handshake){abort("handshake_timeout");return;}f.ready=true;return;}
    if(!f.ready){abort("not_ready");return;}
    if(op=="ack"){
      int seq=Int(p,"seq");if(f.wait&&seq==f.tx_seq){f.wait=false;return;}abort("invalid_ack");return;
    }
    if(op=="fin"){
      if(f.remote_fin)return;f.remote_fin=true;
      if(f.pending.empty()){shutdown(f.sock.fd,SD_SEND);f.shutdown_sent=true;}return;
    }
    if(op!="data"){abort("invalid_operation");return;}
    int seq=Int(p,"seq");
    if(f.remote_fin||f.rx_seq==INT_MAX||!f.pending.empty()||seq!=f.rx_seq+1){abort("invalid_sequence_or_buffer_limit");return;}
    auto v=p.find("hex");if(v==p.end()||!v->is_string()){abort("invalid_payload");return;}
    const auto& s=v->get_ref<const std::string&>();if(s.empty()||s.size()>8192||s.size()%2){abort("buffer_limit");return;}
    auto nib=[](char c){return c>='0'&&c<='9'?c-'0':c>='a'&&c<='f'?10+c-'a':-1;};
    std::string bytes;bytes.reserve(s.size()/2);
    for(size_t i=0;i<s.size();i+=2){int a=nib(s[i]),b=nib(s[i+1]);if(a<0||b<0){abort("invalid_hex");return;}bytes+=char(a*16+b);}
    f.pending=std::move(bytes);f.rx_seq=seq;f.write_deadline=now_()+std::chrono::seconds(30);
  }
  void Tick(const Send& send,bool accept_new=true){
    auto now=now_();
    if(hello_&&now>hello_deadline_){hello_=0;listed=negotiated_=false;status="对端未确认规则协议 v2；请升级双端，不回退 PF1";}
    if(!host_&&state_==RuleState::Enabling&&now>deadline_)FailRule("远端规则启用超时",send);
    if(accept_new&&Listening()&&flows_.size()<4){
      auto f=std::make_unique<Flow>();f->sock.fd=accept(listener_.fd,nullptr,nullptr);
      if(f->sock.configure()){
        int id=Allocate();f->handshake=now+std::chrono::seconds(10);
        if(id&&send(Scoped("open",rule_,generation_,id)))flows_.emplace(Key{rule_,generation_,id},std::move(f));
        else{status="流握手发送失败";if(id)send(Scoped("close",rule_,generation_,id));}
      }
    }
    for(auto it=flows_.begin();it!=flows_.end();){auto& f=*it->second;
      bool ok=Pump(f,it->first,send);
      if(ok&&!(f.local_fin&&f.remote_fin&&!f.wait&&f.pending.empty())){++it;continue;}
      if(!ok&&!host_)status="流失败: "+f.failure;else if(!ok&&host_){auto failure=Frame("error",it->first);failure["reason"]=f.failure;send(failure);}
      send(Frame("close",it->first));it=flows_.erase(it);
    }
  }
 private:
  using Key=std::tuple<int,int,int>;
  struct Rule{int generation,port,last_flow;std::string target="127.0.0.1";};
  struct Flow{
    Socket sock;bool ready=false,wait=false,remote_fin=false,local_fin=false,shutdown_sent=false;
    int tx_seq=0,rx_seq=0;std::string pending,failure;
    Clock::time_point handshake,ack_deadline,write_deadline;
  };
  static std::string Reason(const Json& p){auto i=p.find("reason");const std::string code=i!=p.end()&&i->is_string()?i->get<std::string>():"remote_error";if(code=="socket_write_failed")return "目标服务关闭连接或写入被拒绝 (socket_write_failed)";if(code=="socket_read_failed")return "目标服务读取失败 (socket_read_failed)";if(code=="connect_failed")return "无法连接目标服务端口";if(code=="connect_failed_or_unknown")return "目标服务连接失败";if(code=="pending_write_timeout")return "目标服务长时间未接收数据";if(code=="ack_timeout")return "远端数据确认超时";return code;}
  static Json Frame(const char* op,const Key& k){return Scoped(op,std::get<0>(k),std::get<1>(k),std::get<2>(k));}
  static void Error(const Json& p,const char* reason,const Send& send){auto q=Scoped("error",Int(p,"rule"),Int(p,"generation"),Int(p,"id"));q["reason"]=reason;send(q);}
  void EraseFlows(int rule,int gen){for(auto i=flows_.begin();i!=flows_.end();)if(std::get<0>(i->first)==rule&&std::get<1>(i->first)==gen)i=flows_.erase(i);else ++i;}
  void FailRule(std::string reason,const Send& send){Stop(send);state_=RuleState::Failed;status=std::move(reason);}
  bool Pump(Flow& f,const Key& k,const Send& emit){
    auto fail=[&](const char* reason){f.failure=reason;return false;};auto now=now_();
    if(!f.ready&&now>f.handshake)return fail("handshake_timeout");
    if(f.wait&&now>f.ack_deadline)return fail("ack_timeout");
    if(!f.pending.empty()&&now>f.write_deadline)return fail("pending_write_timeout");
    auto sendFrame=[&](const Json& p){return emit(p)?true:fail("reliable_send_failed_no_replay");};
    if(!f.ready){
      if(!host_)return true;WSAPOLLFD d{f.sock.fd,POLLWRNORM,0};int n=WSAPoll(&d,1,0);
      if(n<0||d.revents&(POLLERR|POLLHUP|POLLNVAL))return fail("connect_failed");if(!n)return true;
      int e=0,len=sizeof(e);if(getsockopt(f.sock.fd,SOL_SOCKET,SO_ERROR,reinterpret_cast<char*>(&e),&len)||e)return fail("connect_failed");
      f.ready=true;if(!sendFrame(Frame("ready",k)))return false;
    }
    // Only socket WOULD_BLOCK is retried. Reliable Send(false) may already have
    // delivered bytes: it is terminal, never enqueue/resend that business frame.
    if(!f.pending.empty()){
      int n=::send(f.sock.fd,f.pending.data(),static_cast<int>(f.pending.size()),0);
      if(n>0){f.pending.erase(0,n);if(f.pending.empty()){auto q=Frame("ack",k);q["seq"]=f.rx_seq;if(!sendFrame(q))return false;}}
      else if(n==0||WSAGetLastError()!=WSAEWOULDBLOCK)return fail("socket_write_failed");
      else ++local_write_retries_;
    }
    if(f.remote_fin&&f.pending.empty()&&!f.shutdown_sent){shutdown(f.sock.fd,SD_SEND);f.shutdown_sent=true;}
    if(f.wait||f.local_fin)return true;
    std::array<char,4096>b;int n=recv(f.sock.fd,b.data(),static_cast<int>(b.size()),0);
    if(n<0)return WSAGetLastError()==WSAEWOULDBLOCK?true:fail("socket_read_failed");
    if(!n){f.local_fin=true;return sendFrame(Frame("fin",k));}
    if(f.tx_seq==INT_MAX)return fail("sequence_exhausted");
    constexpr char hex[]="0123456789abcdef";std::string s;s.reserve(n*2);
    for(int i=0;i<n;++i){unsigned char c=b[i];s+=hex[c>>4];s+=hex[c&15];}
    auto q=Frame("data",k);q["hex"]=std::move(s);q["seq"]=++f.tx_seq;
    f.wait=true;f.ack_deadline=now+std::chrono::seconds(30);return sendFrame(q);
  }
  uint64_t local_write_retries_=0;
  inline static int serial_=0;
  bool host_,negotiated_=false;Now now_;int hello_=0,rule_=0,generation_=0,local_=0,target_=0,all_disabled_=0;std::string target_host_="127.0.0.1";
  Clock::time_point hello_deadline_,deadline_;RuleState state_=RuleState::Stopped;Socket listener_;
  std::map<int,Rule> rules_;std::map<int,int> history_;std::map<Key,std::unique_ptr<Flow>> flows_;
};
} // namespace crossdesk::pf
#endif
