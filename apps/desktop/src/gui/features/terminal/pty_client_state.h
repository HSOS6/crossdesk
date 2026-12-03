#pragma once
#include "terminal_pty_protocol.h"
#include <optional>
#include <utility>
namespace crossdesk::terminal::pty {
// Protected by RemoteSession::pty_mutex_. One response slot is the credit:
// no further request until the UI consumes it. IDs survive transport changes.
struct ClientState {
 bool supported=false; uint64_t next=kFirstRequest,pending=0,session=0,stamp=0,sent=0;
 std::string pending_operation,reply_operation,remote_state;
 uint64_t reply_id=0;
 std::optional<nlohmann::json> reply;
 void Reset(uint64_t transport){pending=0;session=0;stamp=transport;sent=0;pending_operation.clear();reply_operation.clear();remote_state.clear();reply_id=0;reply.reset();}
 std::string Begin(const std::string& op,uint64_t now,const std::string& bytes={},unsigned columns=100,unsigned rows=30){
  if(!supported||pending||reply||bytes.size()>kMaxChunk||(op=="input"&&!InputReady()))return {};
  const auto id=++next;if(op=="start"){session=id;remote_state="starting";}if(!session)return {};
  nlohmann::json a{{"operation",op},{"session",session}};
  if(op=="start"||op=="resize"){a["columns"]=columns;a["rows"]=rows;}
  if(op=="input")a["bytes"]=Encode(bytes);
  auto wire=nlohmann::json{{"type","automation"},{"version",1},{"id",id},{"method","terminal_pty"},{"arguments",a}}.dump();
  if(wire.size()>kMaxWire)return {};pending=id;pending_operation=op;sent=now;return wire;
 }
 // Cancelling supersedes an in-flight request; its late response is discarded.
 std::string Cancel(uint64_t now){pending=0;reply.reset();reply_id=0;reply_operation.clear();remote_state="closed";return Begin("close",now);}
 bool Complete(const nlohmann::json& value){
  if(!pending||!value.is_object()||value.value("version",nlohmann::json{})!=1||!value.contains("id")||!value["id"].is_number_unsigned()||value["id"].get<uint64_t>()!=pending||!value.contains("ok")||!value["ok"].is_boolean())return false;
  if(value["ok"].get<bool>()){
   const auto r=value.find("result");std::string bytes;
   if(r==value.end()||!r->is_object()||r->value("version",nlohmann::json{})!=2||r->value("session",nlohmann::json{})!=session||r->value("accepted",nlohmann::json{})!=true||!r->contains("bytes")||!Decode((*r)["bytes"],bytes))return false;
   if(!r->contains("state")||!(*r)["state"].is_string()||!r->contains("error")||!(*r)["error"].is_string()||(*r)["error"].get_ref<const std::string&>().size()>256)return false;
   const auto s=(*r)["state"].get<std::string>();if(s!="starting"&&s!="running"&&s!="exited"&&s!="closed"&&s!="failed")return false;
   if(!r->contains("exit_code")||!(*r)["exit_code"].is_number_unsigned()||(*r)["exit_code"].get<uint64_t>()>UINT32_MAX)return false;
   remote_state=s;
  }else remote_state="failed";
  reply=value;reply_id=pending;reply_operation=pending_operation;pending=0;pending_operation.clear();return true;
 }
 std::optional<nlohmann::json> TakeReply(uint64_t* id=nullptr,std::string* operation=nullptr){
  if(id)*id=reply?reply_id:pending;
  if(operation)*operation=reply?reply_operation:pending_operation;
  if(!reply)return std::nullopt;
  auto value=std::move(reply);
  reply.reset();reply_id=0;reply_operation.clear();
  return value;
 }
 bool InputReady()const{return supported&&!pending&&!reply&&remote_state=="running";}
 bool TimedOut(uint64_t now)const{return pending&&now>=sent&&now-sent>5000;}
};
}
