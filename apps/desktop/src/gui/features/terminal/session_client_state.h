#pragma once
#ifdef _WIN32
#include "session_protocol.h"
#include <map>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace crossdesk::terminal::sessions {
// Client-side sequencing/identity validator for one authenticated epoch. UI
// code owns this object and forwards every result through Complete before
// rendering or sending the next operation. It never replays input.
class ClientState {
 public:
  struct Session {
    uint64_t id = 0, generation = 0, attachment = 0;
    uint64_t offset = 0, output_begin = 0, output_end = 0, created_at_ms = 0;
    std::string name, state, error;
    bool attached = false, gap = false;
  };
  struct Reply {
    uint64_t request_id = 0;
    std::string operation, error;
    nlohmann::json result;
    bool output_gap = false;
    uint64_t gap_begin = 0, gap_end = 0;
  };
  // The manager epoch is unknown until the first accepted reply: requests carry
  // epoch 0 and Complete pins the manager's epoch for every later request.
  explicit ClientState(uint64_t epoch = 0) : transport_stamp_(epoch) {}
  ClientState(const ClientState&) = delete;
  ClientState& operator=(const ClientState&) = delete;

  const std::map<uint64_t, Session>& sessions() const { return sessions_; }
  bool busy() const { return pending_id_ != 0 || reply_.has_value(); }
  std::optional<Reply> TakeReply() { auto reply=std::move(reply_);reply_.reset();return reply; }

  uint64_t transport_stamp() const { return transport_stamp_; }
  uint64_t wire_epoch() const { return wire_epoch_; }
  // A rejected/mismatched reply leaves the request pending on purpose: the UI
  // must not silently continue. Reset drops local session state and re-pins the
  // epoch from the next accepted reply (used after a host application restart).
  void Reset(uint64_t transport = 0) {
    sessions_.clear();
    reply_.reset();
    pending_id_ = 0;
    pending_operation_.clear();
    wire_epoch_ = 0;
    transport_stamp_ = transport;
  }
  bool SeekToRetained(uint64_t session,uint64_t generation,uint64_t offset,
                      uint64_t output_end=UINT64_MAX){
    auto it=sessions_.find(session);
    if(it==sessions_.end()||it->second.generation!=generation||!it->second.attached)return false;
    if(output_end==UINT64_MAX)output_end=offset;
    if(output_end<offset||output_end-offset>kOutputLimit)return false;
    it->second.output_begin=offset;it->second.output_end=output_end;it->second.offset=offset;return true;
  }
  std::string Begin(const std::string& operation,
                    nlohmann::json arguments = nlohmann::json::object()) {
    if (arguments.is_null()) arguments = nlohmann::json::object();
    if (pending_id_ || reply_ || next_request_ == UINT64_MAX ||
        !ValidOperation(operation) || !arguments.is_object()) return {};
    static const std::set<std::string> reserved{"version","request_id","operation","epoch"};
    for (auto it=arguments.begin();it!=arguments.end();++it) if(reserved.count(it.key())) return {};
    const auto id = next_request_ + 1;
    nlohmann::json request=std::move(arguments);
    request["version"]=kVersion;request["request_id"]=id;request["operation"]=operation;request["epoch"]=wire_epoch_;
    const auto wire=request.dump();
    if (wire.size()>pty::kMaxWire) return {};
    next_request_=id;pending_id_=id;pending_operation_=operation;
    return wire;
  }
  // Consumes one host automation_result envelope. The runtime nests the
  // manager's full v3 reply under result (success) or error (v3 rejection);
  // a capability/transport refusal arrives as a bare string and is surfaced as
  // a failed reply without touching the pinned manager epoch.
  bool HandleReply(const nlohmann::json& outer) {
    if (!pending_id_ || !outer.is_object() ||
        outer.value("type", nlohmann::json{}) != "automation_result" ||
        outer.value("version", nlohmann::json{}) != 1 ||
        !outer.contains("id") || !outer["id"].is_number_unsigned() ||
        outer["id"].get<uint64_t>() != pending_id_ ||
        !outer.contains("ok") || !outer["ok"].is_boolean()) return false;
    const auto inner = outer.find(outer["ok"].get<bool>() ? "result" : "error");
    if (inner != outer.end() && inner->is_object() &&
        inner->value("version", nlohmann::json{}) == kVersion) return Complete(*inner);
    Reply completed{pending_id_, pending_operation_, "REMOTE_REFUSED", nlohmann::json::object(), false, 0, 0};
    if (inner != outer.end()) {
      if (inner->is_string()) {
        const auto& code = inner->get_ref<const std::string&>();
        if (!code.empty() && code.size() <= 48 &&
            code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") == std::string::npos)
          completed.error = code;
      }
      completed.result = *inner;
    }
    pending_id_ = 0; pending_operation_.clear(); reply_ = std::move(completed);
    return true;
  }
  // Completes the in-flight request as failed without consuming a reply; used
  // for a local deadline so the controller never retries an unacknowledged write.
  bool FailPending(const std::string& code) {
    if (!pending_id_) return false;
    reply_ = Reply{pending_id_, pending_operation_, code, nlohmann::json::object(), false, 0, 0};
    pending_id_ = 0; pending_operation_.clear();
    return true;
  }
  bool Complete(const nlohmann::json& response) {
    if (!pending_id_ || !response.is_object() ||
        response.value("version", nlohmann::json{}) != kVersion ||
        !response.contains("epoch") || !response["epoch"].is_number_unsigned() ||
        !response.contains("request_id") || !response["request_id"].is_number_unsigned() ||
        response["request_id"].get<uint64_t>() != pending_id_ ||
        !response.contains("ok") || !response["ok"].is_boolean()) return false;
    // Requests start with epoch 0 and the first reply pins the manager epoch;
    // any later reply from a different manager epoch is rejected, never applied.
    const uint64_t reply_epoch = response["epoch"].get<uint64_t>();
    if (!reply_epoch) return false;
    if (!wire_epoch_) wire_epoch_ = reply_epoch;
    else if (wire_epoch_ != reply_epoch) return false;
    try {
      Reply completed{pending_id_,pending_operation_,{},nlohmann::json::object(),false,0,0};
      auto next_sessions=sessions_;
      if (!response["ok"].get<bool>()) {
        const auto e=response.find("error");
        if(e==response.end()||!e->is_object()||!e->contains("code")||!(*e)["code"].is_string())return false;
        completed.error=(*e)["code"].get<std::string>();
        completed.result=*e;
        if(completed.error=="OUTPUT_GAP"&&completed.operation=="read"){
          if(!e->contains("output_begin")||!(*e)["output_begin"].is_number_unsigned()||
             !e->contains("output_end")||!(*e)["output_end"].is_number_unsigned()||
             (*e)["output_begin"].get<uint64_t>()>(*e)["output_end"].get<uint64_t>())return false;
          completed.output_gap=true;completed.gap_begin=(*e)["output_begin"].get<uint64_t>();
          completed.gap_end=(*e)["output_end"].get<uint64_t>();
        }
      } else {
        const auto r=response.find("result");
        if(r==response.end()||!r->is_object()||r->value("version",nlohmann::json{})!=kVersion||
           !Apply(pending_operation_,*r,next_sessions))return false;
        completed.result=*r;
      }
      sessions_=std::move(next_sessions);
      pending_id_=0;pending_operation_.clear();reply_=std::move(completed);return true;
    } catch (...) { return false; }
  }
  static std::string DecodeBytes(const nlohmann::json& value) {
    std::string bytes;
    if(!pty::Decode(value,bytes))throw std::invalid_argument("INVALID_BYTES");
    return bytes;
  }
 private:
  uint64_t transport_stamp_=0,wire_epoch_=0,next_request_=kFirstRequest,pending_id_=0;
  std::string pending_operation_;
  std::optional<Reply> reply_;
  std::map<uint64_t,Session> sessions_;
  static bool ValidOperation(const std::string& op) {
    return op=="create"||op=="list"||op=="rename"||op=="attach"||op=="detach"||
           op=="kill"||op=="read"||op=="input"||op=="resize";
  }
  static bool Identity(const nlohmann::json& value,uint64_t& id,uint64_t& generation) {
    if(!value.contains("session")||!value["session"].is_number_unsigned()||
       !value.contains("generation")||!value["generation"].is_number_unsigned())return false;
    id=value["session"].get<uint64_t>();generation=value["generation"].get<uint64_t>();
    return id&&generation;
  }
  bool Apply(const std::string& op,const nlohmann::json& r,std::map<uint64_t,Session>& sessions) {
    if(op=="create"){
      uint64_t id=0,generation=0;if(!Identity(r,id,generation)||sessions.count(id)||
         !r.contains("name")||!r["name"].is_string()||!r.contains("state")||!r["state"].is_string())return false;
      Session s;s.id=id;s.generation=generation;s.name=r["name"].get<std::string>();s.state=r["state"].get<std::string>();if(r.contains("created_at_ms")){if(!r["created_at_ms"].is_number_unsigned())return false;s.created_at_ms=r["created_at_ms"].get<uint64_t>();}
      if(!Offsets(r,s))return false;
      sessions.emplace(id,std::move(s));return true;
    }
    if(op=="list"){
      if(!r.contains("sessions")||!r["sessions"].is_array()||r["sessions"].size()>kMaxSessions)return false;
      std::map<uint64_t,Session> next;
            for(const auto& row:r["sessions"]){uint64_t id=0,generation=0;if(!Identity(row,id,generation)||
          !row.contains("name")||!row["name"].is_string()||!row.contains("state")||!row["state"].is_string())return false;
        Session s;s.id=id;s.generation=generation;s.name=row["name"].get<std::string>();s.state=row["state"].get<std::string>();if(row.contains("created_at_ms")){if(!row["created_at_ms"].is_number_unsigned())return false;s.created_at_ms=row["created_at_ms"].get<uint64_t>();}
        if(!Offsets(row,s)||next.count(id))return false;
        // A refresh must not drop this controller's live attachment and read
        // cursor. Keep them only when the host row reports the same token.
        const auto local=sessions.find(id);
        if(local!=sessions.end()&&local->second.generation==generation&&local->second.attached&&
           row.contains("attached")&&row["attached"].is_boolean()&&row["attached"].get<bool>()&&
           row.contains("attachment")&&row["attachment"].is_number_unsigned()&&
           row["attachment"].get<uint64_t>()==local->second.attachment){
          s.attached=true;s.attachment=local->second.attachment;s.offset=local->second.offset;
          s.gap=false;s.error=local->second.error;
        }
        next.emplace(id,std::move(s));}
      // list reconciliation complete
      /* list reconciled */
      sessions=std::move(next);return true;
    }
    uint64_t id=0,generation=0;if(!Identity(r,id,generation))return false;
    const auto it=sessions.find(id);if(it==sessions.end()||it->second.generation!=generation)return false;
    Session next=it->second;
    auto& s=next;
    if(op=="attach"){ 
      if(!r.contains("attachment")||!r["attachment"].is_number_unsigned()||
         !r.contains("offset")||!r["offset"].is_number_unsigned()||
         !r.contains("gap")||!r["gap"].is_boolean()||!r.contains("state")||!r["state"].is_string())return false;
      s.attachment=r["attachment"].get<uint64_t>();if(!s.attachment)return false;
      s.offset=r["offset"].get<uint64_t>();s.gap=r["gap"].get<bool>();s.attached=true;s.state=r["state"].get<std::string>();/* validate gap after refreshed offsets */
      if(!Offsets(r,s)||(s.gap&&s.offset!=s.output_begin))return false;it->second=std::move(next);return true;
    }
    if(op=="read"){
      if(!s.attached||!HasAttachment(r,s)||!r.contains("offset")||!r["offset"].is_number_unsigned()||
         !r.contains("next_offset")||!r["next_offset"].is_number_unsigned()||
         !r.contains("bytes")||!r["state"].is_string()||!r.contains("gap")||!r["gap"].is_boolean())return false;
      const uint64_t offset=r["offset"].get<uint64_t>(),next_offset=r["next_offset"].get<uint64_t>();
      if(offset!=s.offset||next_offset<offset||next_offset-offset>kMaxRead||r["gap"].get<bool>())return false;
      const auto bytes=DecodeBytes(r["bytes"]);if(bytes.size()!=next_offset-offset)return false;
      if(!Offsets(r,s))return false;if(offset<s.output_begin||next_offset>s.output_end)return false;
      s.offset=next_offset;s.state=r["state"].get<std::string>();if(r.contains("error")&&r["error"].is_string())s.error=r["error"].get<std::string>();
      it->second=std::move(next);
      return true;
    }
    if(op=="detach"){
      if(!s.attached||!HasAttachment(r,s)||!r.contains("attachment")||!r["attachment"].is_number_unsigned()||r["attachment"].get<uint64_t>()!=s.attachment||!r.contains("attached")||!r["attached"].is_boolean()||r["attached"].get<bool>()||!Offsets(r,s))return false;
      s.attached=false;s.attachment=0;if(r.contains("state")&&r["state"].is_string())s.state=r["state"].get<std::string>();it->second=std::move(next);return true;
    }
    if(op=="kill"){
      if(r.contains("state")&&!r["state"].is_string())return false;
      if(!r.contains("state")||!r["state"].is_string())return false;
       s.state=r["state"].get<std::string>();if(s.state!="closed"&&s.state!="exited"&&s.state!="failed")return false;s.attached=false;s.attachment=0;it->second=std::move(next);return true;
    }
    if(op=="rename"){
      if(!r.contains("name")||!r["name"].is_string())return false;s.name=r["name"].get<std::string>();/* no per-request UI side table */it->second=std::move(next);return true;
    }
    if(op=="input"||op=="resize"){
      if(!s.attached||!HasAttachment(r,s)||!r.contains("accepted")||!r["accepted"].is_boolean()||!r["accepted"].get<bool>())return false;
      if(r.contains("state")&&r["state"].is_string())s.state=r["state"].get<std::string>();it->second=std::move(next);return true;
    }
    return false;
  }
  static bool HasAttachment(const nlohmann::json& r,const Session& s){
    return r.contains("attachment")&&r["attachment"].is_number_unsigned()&&r["attachment"].get<uint64_t>()==s.attachment;
  }
  static bool Offsets(const nlohmann::json& r,Session& s){
    if(!r.contains("output_begin")||!r["output_begin"].is_number_unsigned()||
       !r.contains("output_end")||!r["output_end"].is_number_unsigned())return false;
    const auto begin=r["output_begin"].get<uint64_t>(),end=r["output_end"].get<uint64_t>();
    if(begin>end||end-begin>kOutputLimit)return false;
    s.output_begin=begin;s.output_end=end;return true;
  }
};
} // namespace crossdesk::terminal::sessions
#endif
