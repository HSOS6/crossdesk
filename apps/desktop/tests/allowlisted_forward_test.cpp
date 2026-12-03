// Historical filename: device-authorized, loopback-only PF2 behavior tests.
#include "../src/gui/features/port_forward/mappings.h"
#include <cassert>
#include <deque>
#include <iostream>
using namespace crossdesk::pf;
int Bind(Socket& s){assert(s.open());auto a=Socket::Address(0);assert(!bind(s.fd,(sockaddr*)&a,sizeof(a)));int n=sizeof(a);assert(!getsockname(s.fd,(sockaddr*)&a,&n));return ntohs(a.sin_port);}
int FreePort(){Socket s;return Bind(s);}
void Connect(Socket& s,int port){assert(s.open());auto a=Socket::Address(port);int n=connect(s.fd,(sockaddr*)&a,sizeof(a));assert(!n||WSAGetLastError()==WSAEWOULDBLOCK);}
struct Harness {
  Mappings client;Tunnel host;std::deque<Json> a,b;std::vector<Json> log;
  explicit Harness(Tunnel::Now now=[] {return Clock::now();}):host(true,std::move(now)){}
  Tunnel::Send toHost=[this](const Json& p){assert(p.dump().size()+4<=8400);log.push_back(p);a.push_back(Json::parse(p.dump()));return true;};
  Tunnel::Send toClient=[this](const Json& p){assert(p.dump().size()+4<=8400);b.push_back(Json::parse(p.dump()));return true;};
  void Deliver(){while(!a.empty()){auto p=a.front();a.pop_front();host.Receive(p,{},toClient);}while(!b.empty()){auto p=b.front();b.pop_front();client.Receive(p,toHost);}}
  void Step(){client.Tick(toHost);Deliver();host.Tick(toClient);Deliver();}
  void Negotiate(){assert(client.directory.Negotiate(toHost));Deliver();assert(client.directory.Supported());}
  void Enable(int id,int local,int target){client.rules.push_back({id,"test",local,target});assert(client.Toggle(id,toHost));assert(!client.live.at(id)->Listening());Deliver();assert(client.live.at(id)->Listening()==local);}
  void Accept(Socket& app,Socket& service){for(int i=0;i<3000&&app.fd==INVALID_SOCKET;++i){Step();app.fd=accept(service.fd,nullptr,nullptr);if(app.fd==INVALID_SOCKET)Sleep(1);}assert(app.configure());for(int i=0;i<4;++i)Step();}
  Json Last(const char* op,int rule){for(auto i=log.rbegin();i!=log.rend();++i)if((*i)["op"]==op&&Tunnel::Int(*i,"rule")==rule)return *i;assert(false);return {};}
};
void HalfClose(Harness& h,Socket& source,Socket& app){
  std::string bytes(20033,'a');for(size_t i=0;i<bytes.size();++i)bytes[i]=char(i%256);
  assert(send(source.fd,bytes.data(),int(bytes.size()),0)==int(bytes.size()));assert(!shutdown(source.fd,SD_SEND));
  std::string received;bool eof=false;
  for(int i=0;i<5000&&!eof;++i){h.Step();char b[3072];int n=recv(app.fd,b,sizeof(b),0);if(n>0)received.append(b,n);else if(!n)eof=true;else Sleep(1);}
  assert(eof&&received==bytes);assert(send(app.fd,"after FIN",9,0)==9);assert(!shutdown(app.fd,SD_SEND));
  received.clear();eof=false;
  for(int i=0;i<5000&&!eof;++i){h.Step();char b[1024];int n=recv(source.fd,b,sizeof(b),0);if(n>0)received.append(b,n);else if(!n)eof=true;else Sleep(1);}
  assert(eof&&received=="after FIN");for(int i=0;i<8;++i)h.Step();
}
void RuleAndFlowTests(){
  Harness h;Socket service1,service2;int target1=Bind(service1),target2=Bind(service2);assert(!listen(service1.fd,4));assert(!listen(service2.fd,4));
  h.client.rules.push_back({99,"gate",FreePort(),target1});assert(!h.client.Toggle(99,h.toHost));h.client.rules.clear();
  h.Negotiate();int local1=FreePort(),local2=FreePort();while(local2==local1)local2=FreePort();
  h.Enable(1,local1,target1);h.Enable(2,local2,target2);assert(h.host.Rules()==2);
  Socket source1,source2,app1,app2;Connect(source1,local1);Connect(source2,local2);h.Accept(app1,service1);h.Accept(app2,service2);assert(h.host.Active()==2);
  // The UI refresh action can renegotiate the directory while rules and TCP
  // flows are already live. A repeated PF control exchange must not retire
  // existing tunnel listeners/flows (nor replace any transport in this model).
  h.Negotiate();assert(h.client.live.at(1)->Listening()==local1&&h.client.live.at(2)->Listening()==local2);
  assert(h.client.live.at(1)->Active()==1&&h.client.live.at(2)->Active()==1&&h.host.Active()==2);
  auto oldEnable=h.Last("rule_enable",1);auto oldOpen=h.Last("open",1);
  auto unknown=Tunnel::Scoped("open",999,1,1);h.host.Receive(unknown,{},h.toClient);assert(h.b.back()["reason"]=="rule_unknown");h.b.clear();
  Socket source1b,app1b;Connect(source1b,local1);h.Accept(app1b,service1);assert(h.host.Active()==3&&h.client.live.at(1)->Active()==2);
  auto duplicate=h.Last("open",1);h.host.Receive(duplicate,{},h.toClient);assert(h.b.back()["reason"]=="duplicate_stream");h.Deliver();assert(h.host.Active()==2&&h.client.live.at(1)->Active()==1);
  HalfClose(h,source1,app1);assert(h.host.Active()==1&&h.client.live.at(2)->Active()==1);
  h.client.Stop(1,h.toHost);h.Deliver();assert(h.host.Rules()==1&&h.host.Active()==1);
  assert(send(source2.fd,"ok",2,0)==2);char b[2];bool got=false;for(int i=0;i<3000&&!got;++i){h.Step();got=recv(app2.fd,b,2,0)==2;if(!got)Sleep(1);}assert(got&&std::string(b,2)=="ok");
  assert(h.client.Toggle(1,h.toHost));h.Deliver();assert(h.client.live.at(1)->Generation()>Tunnel::Int(oldEnable,"generation"));
  h.host.Receive(oldOpen,{},h.toClient);assert(h.b.back()["reason"]=="stale_generation");h.b.clear();
  h.host.Receive(oldEnable,{},h.toClient);assert(h.b.back()["reason"]=="stale_generation");h.b.clear();assert(h.host.Rules()==2);
  h.client.StopAll(h.toHost);h.Deliver();assert(!h.host.Rules()&&!h.host.Active());
  h.host.Receive(oldEnable,{},h.toClient);assert(h.b.back()["reason"]=="stale_generation");h.b.clear();assert(!h.host.Rules());
  assert(h.client.Toggle(1,h.toHost));h.Deliver();assert(h.host.Rules()==1);h.client.StopAll(h.toHost);h.Deliver();
  std::cout<<"PASS rules: two parallel rules, binary half-close, independent disable, disable_all, duplicate/unknown/stale\n";
}
void DeadlinesAndCompatibility(){
  auto now=Clock::now();auto clock=[&]{return now;};Tunnel directory(false,clock),host(true,clock),client(false,clock);std::deque<Json>a,b;
  auto tx=[&](const Json&p){a.push_back(Json::parse(p.dump()));return true;};auto rx=[&](const Json&p){b.push_back(Json::parse(p.dump()));return true;};
  assert(directory.Negotiate(tx));auto hello=a.front();a.clear();auto wrong=Tunnel::Packet("hello_ack");wrong["request"]=Tunnel::Int(hello,"request")+1;wrong["rules"]=true;directory.Receive(wrong,{},tx);assert(!directory.Supported());
  host.Receive(hello,{},rx);now+=std::chrono::seconds(7);directory.Receive(b.front(),{},tx);directory.Tick(tx);assert(!directory.Supported());b.clear();
  assert(directory.Negotiate(tx));host.Receive(a.back(),{},rx);a.clear();directory.Receive(b.front(),{},tx);b.clear();assert(directory.Supported());client.AdoptCapabilities(directory);
  int local=FreePort(),target=FreePort();assert(client.Start(local,target,10,tx));auto enable=a.front();a.clear();assert(!client.Listening());now+=std::chrono::seconds(11);client.Tick(tx);assert(client.Failed());
  auto ready=Tunnel::Scoped("rule_ready",10,client.Generation());client.Receive(ready,{},tx);assert(!client.Listening());
  Tunnel legacy(false,clock);assert(legacy.Negotiate(tx));Json ports={{"type","pf1"},{"op","ports"},{"ports",Json::array()}};legacy.Receive(ports,{},tx);assert(!legacy.Supported()&&!legacy.Start(local,target,1,tx));
  // A retired external transport lease must never reach the socket effect.
  std::mutex mutex;bool admitted=false;assert(!WithPortLease(mutex,[&]{return admitted;},[&]{host.Receive(enable,{},rx);}));assert(!host.Rules());
  // Largest legal packet remains under the fixed runtime ingress budget.
  auto data=Tunnel::Scoped("data",INT_MAX,INT_MAX,INT_MAX);data["seq"]=INT_MAX;data["hex"]=std::string(8192,'f');assert(data.dump().size()+4<=8400);
  std::cout<<"PASS deadlines/compatibility: fake clock, mismatched/late capability and ready, PF1 refusal, retired lease, max wire bound\n";
}
void FailureTests(){
  Harness h;Socket service;int target=Bind(service);assert(!listen(service.fd,4));h.Negotiate();int local=FreePort();h.Enable(1,local,target);
  Socket caller,app;Connect(caller,local);h.Accept(app,service);
  int attempts=0;auto failing=[&](const Json&p){if(p["op"]=="data"){++attempts;h.a.push_back(p);return false;}return h.toHost(p);};
  assert(send(caller.fd,"one copy",8,0)==8);for(int i=0;i<100&&!attempts;++i){h.client.Tick(failing);h.Deliver();h.host.Tick(h.toClient);h.Deliver();Sleep(1);}assert(attempts==1&&h.client.live.at(1)->Active()==0);
  for(int i=0;i<10;++i){h.client.Tick(failing);h.Deliver();}assert(attempts==1&&h.host.Active()==0&&h.host.Rules()==1);
  // Send-open failure still attempts scoped close for potentially delivered open.
  Socket caller2;Connect(caller2,local);auto failOpen=[&](const Json&p){h.a.push_back(p);return p["op"]!="open";};for(int i=0;i<50;++i){h.client.Tick(failOpen);h.Deliver();Sleep(1);}assert(!h.host.Active()&&!h.client.live.at(1)->Active());
  h.client.StopAll(h.toHost);h.Deliver();
  // TCP connect rejection is per-flow, never destroys its rule.
  Harness rejected;rejected.Negotiate();int closed=FreePort(),listenPort=FreePort();while(closed==listenPort)listenPort=FreePort();rejected.Enable(1,listenPort,closed);Socket source;Connect(source,listenPort);
  bool opened=false;for(int i=0;i<2000;++i){rejected.Step();opened=opened||!rejected.log.empty()&&rejected.log.back()["op"]=="open";if(opened&&!rejected.host.Active()&&!rejected.client.live.at(1)->Active())break;Sleep(1);}assert(rejected.host.Rules()==1&&!rejected.host.Active());rejected.client.StopAll(rejected.toHost);rejected.Deliver();
  std::cout<<"PASS send failure: possibly-delivered data not replayed, failed open no phantom, refusal preserves rule\n";
}
void Backpressure(bool expire=false){
  auto now=Clock::now();Harness h([&]{return now;});Socket service;int target=Bind(service);int tiny=4096;assert(!setsockopt(service.fd,SOL_SOCKET,SO_RCVBUF,(char*)&tiny,sizeof(tiny)));assert(!listen(service.fd,4));h.Negotiate();int local=FreePort();h.Enable(1,local,target);
  Socket source,app;Connect(source,local);h.Accept(app,service);std::string block(4096,'x');size_t sent=0;
  for(int i=0;i<30000&&h.host.LocalWriteRetries()==0;++i){int n=send(source.fd,block.data(),int(block.size()),0);if(n>0)sent+=n;else assert(WSAGetLastError()==WSAEWOULDBLOCK);h.Step();if(i%100==0)Sleep(1);}
  assert(h.host.LocalWriteRetries()>0&&h.host.PendingBytes()>0&&h.host.PendingBytes()<=4096);
  if(expire){now+=std::chrono::seconds(31);h.host.Tick(h.toClient);h.Deliver();assert(!h.host.Active()&&h.host.Rules()==1&&h.client.live.at(1)->Listening());h.client.StopAll(h.toHost);h.Deliver();std::cout<<"PASS pending-write deadline: fake-clock expiry closes only blocked flow\n";return;}
  // Resume the reader and verify every byte; local WOULD_BLOCK retries only the
  // remaining bytes. Sequence/ACK backpressure bounds each direction to 4 KiB.
  size_t received=0;for(int i=0;i<100000&&received<sent;++i){h.Step();char b[65536];int n=recv(app.fd,b,sizeof(b),0);if(n>0){for(int j=0;j<n;++j)assert(b[j]=='x');received+=n;}else{assert(WSAGetLastError()==WSAEWOULDBLOCK);Sleep(1);}}
  assert(received==sent&&h.host.Rules()==1);h.client.StopAll(h.toHost);h.Deliver();
  std::cout<<"PASS real socket backpressure: "<<sent<<" bytes, WOULD_BLOCK="<<h.host.LocalWriteRetries()<<", bounded pending, exact drain\n";
}
void FlowDeadlines(){
  auto now=Clock::now();auto clock=[&]{return now;};Tunnel client(false,clock),host(true,clock);std::deque<Json>a,b;
  auto tx=[&](const Json&p){a.push_back(Json::parse(p.dump()));return true;};auto rx=[&](const Json&p){b.push_back(Json::parse(p.dump()));return true;};
  auto deliver=[&](bool replies=true){while(!a.empty()){auto p=a.front();a.pop_front();host.Receive(p,{},rx);}if(replies)while(!b.empty()){auto p=b.front();b.pop_front();client.Receive(p,{},tx);}};
  assert(client.Negotiate(tx));deliver();assert(client.Supported());Socket service;int target=Bind(service);assert(!listen(service.fd,4));int local=FreePort();assert(client.Start(local,target,1,tx));deliver();Socket source,app;Connect(source,local);
  for(int i=0;i<3000&&app.fd==INVALID_SOCKET;++i){client.Tick(tx);deliver(false);host.Tick(rx);app.fd=accept(service.fd,nullptr,nullptr);if(app.fd==INVALID_SOCKET)Sleep(1);}assert(app.configure());assert(client.Active()==1);b.clear();
  now+=std::chrono::seconds(11);client.Tick(tx);deliver();assert(!client.Active()&&host.Rules()==1&&client.Listening());
  source.reset();app.reset();Connect(source,local);
  for(int i=0;i<3000&&app.fd==INVALID_SOCKET;++i){client.Tick(tx);deliver();host.Tick(rx);deliver();app.fd=accept(service.fd,nullptr,nullptr);if(app.fd==INVALID_SOCKET)Sleep(1);}assert(app.configure());
  assert(send(source.fd,"wait ack",8,0)==8);bool ack=false;
  for(int i=0;i<3000&&!ack;++i){client.Tick(tx);deliver(false);host.Tick(rx);for(const auto&p:b)if(p["op"]=="ack")ack=true;b.clear();if(!ack)Sleep(1);}assert(ack);
  now+=std::chrono::seconds(31);client.Tick(tx);deliver();assert(!client.Active()&&host.Rules()==1&&client.Listening());client.Stop(tx);deliver();assert(!host.Rules());
  std::cout<<"PASS flow deadlines: withheld ready and ACK expire independently without stopping rule\n";
}
void ControlFrameRecovery(){
  // A reliable send can report failure for a frame that was still delivered. The
  // host must commit hello/rule state so the peer's later requests are accepted,
  // and a newer generation of the same rule id must replace a rule whose disable
  // frame was lost (the client cannot retract a lost generation itself).
  auto now=Clock::now();auto clock=[&]{return now;};Tunnel host(true,clock);std::deque<Json>a,b;
  auto lossy=[&](const Json&p){b.push_back(Json::parse(p.dump()));return false;};
  auto hello=Tunnel::Packet("hello");hello["request"]=Tunnel::Allocate();host.Receive(hello,{},lossy);
  assert(!b.empty()&&b.back()["op"]=="hello_ack");b.clear();
  int target=FreePort();auto enable=Tunnel::Scoped("rule_enable",5,1);enable["port"]=target;
  host.Receive(enable,{},lossy);
  assert(host.Rules()==1&&b.size()==1&&b.back()["op"]=="rule_ready");
  int replacement=FreePort();auto newer=Tunnel::Scoped("rule_enable",5,2);newer["port"]=replacement;
  host.Receive(newer,{},lossy);assert(host.Rules()==1&&b.back()["op"]=="rule_ready"&&Tunnel::Int(b.back(),"generation")==2);b.clear();
  host.Receive(enable,{},lossy);assert(b.back()["reason"]=="stale_generation");b.clear();
  auto disable=Tunnel::Scoped("rule_disable",5,2);host.Receive(disable,{},lossy);assert(!host.Rules()&&b.back()["op"]=="rule_disabled");
  std::cout<<"PASS control-frame recovery: negotiated state and newer rule generation survive lost/displaced frames\n";
}
void MappingTransactions(){
  Mapping safe{1,"safe",3000,80,false,"127.0.0.1"};assert(Mappings::Valid(safe));safe.target="192.168.1.1";assert(!Mappings::Valid(safe));
  Harness h;h.client.file=std::filesystem::path("deploy/optimization/session-bdb3f907-tests")/("pf2-config-test-"+std::to_string(GetCurrentProcessId())+".json");const auto created=h.client.file;h.client.device="test";h.Negotiate();
  Socket service;int target=Bind(service);assert(!listen(service.fd,4));int local=FreePort();h.Enable(1,local,target);assert(h.client.Find(1)->desired);assert(h.client.Duplicate(1,h.toHost));assert(!h.client.Find(2)->desired&&!h.client.live.count(2));
  assert(!h.client.Toggle(2,h.toHost));h.client.Stop(1,h.toHost);h.Deliver();assert(h.client.Toggle(1,h.toHost));h.Deliver();assert(h.client.live.at(1)->Listening()==local&&h.host.Rules()==1);
  // Failure to persist stop intent must not mutate the stored configuration in
  // memory, but must still release the runtime listener for safety.
  auto before=h.client.saved;h.client.file.clear();h.client.StopAll(h.toHost);h.Deliver();assert(h.client.Find(1)->desired&&h.client.saved==before&&h.client.live.empty()&&!h.host.Rules());assert(h.client.status.find("保存失败")!=std::string::npos);
  Mappings loaded;loaded.Load(created,"test");assert(loaded.rules.size()==2&&loaded.Find(1)->desired&&loaded.live.empty());std::filesystem::remove(created);
  std::cout<<"PASS config transactions: disabled copy preserves original restart, failed intent save leaves config intact, no auto-restore\n";
}
int main(){WSADATA wd;assert(!WSAStartup(MAKEWORD(2,2),&wd));RuleAndFlowTests();DeadlinesAndCompatibility();FlowDeadlines();FailureTests();Backpressure();Backpressure(true);ControlFrameRecovery();MappingTransactions();std::cout<<"ALL PF2 LOOPBACK TESTS PASS\n";}
