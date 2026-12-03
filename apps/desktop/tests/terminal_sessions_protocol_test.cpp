#include "gui/features/terminal/session_manager.h"
#include "gui/features/terminal/session_client_state.h"
#include <cassert>
#include <atomic>
#include <chrono>
#include <iostream>
#include <memory>
#include <string>
#include <thread>
using namespace crossdesk::terminal::sessions;
using namespace std::chrono_literals;

struct FakeClock {
  std::atomic<Manager::Clock::duration::rep> ticks{1};
  Manager::Clock::time_point Now() const {
    return Manager::Clock::time_point(Manager::Clock::duration(ticks.load()));
  }
  void Advance(Manager::Clock::duration duration) {
    ticks.fetch_add(duration.count());
  }
};

static nlohmann::json Exchange(Manager& manager, ClientState& client,
                               const void* epoch, const std::string& op,
                               nlohmann::json args = {}) {
  const auto wire=client.Begin(op,std::move(args));
  assert(!wire.empty());
  const auto request=nlohmann::json::parse(wire);
  const auto reply=manager.Handle(epoch,request);
  assert(reply.is_object());
  assert(client.Complete(reply));
  auto completed=client.TakeReply();
  assert(completed && completed->operation==op);
  if(!completed->error.empty())
    return nlohmann::json{{"_error",completed->error},{"_detail",completed->result}};
  return completed->result;
}
static std::string ReadUntil(Manager& manager, ClientState& client, const void* epoch,
                             uint64_t session, uint64_t generation, uint64_t attachment,
                             const std::string& needle) {
  for(int i=0;i<400;++i){
    auto it=client.sessions().find(session);assert(it!=client.sessions().end());
    auto result=Exchange(manager,client,epoch,"read",{{"session",session},{"generation",generation},
      {"attachment",attachment},{"offset",it->second.offset},{"max_bytes",16384}});
    if(result.contains("_error")){
      if(result["_error"]=="OUTPUT_GAP"){
        auto found=result["_detail"]["output_begin"];
        assert(found.is_number_unsigned());
        // Resynchronize only the output cursor; never replay it as terminal input.
        assert(client.SeekToRetained(session,generation,found.get<uint64_t>()));
        continue;
      }
      assert(false);
    }
    const auto bytes=ClientState::DecodeBytes(result.at("bytes"));
    if(bytes.find(needle)!=std::string::npos)return bytes;
    std::this_thread::sleep_for(10ms);
  }
  return {};
}
int main(){
  // The opaque identity is supplied out-of-band by the authenticated transport
  // owner; a string/JSON epoch never replaces that identity comparison.
  int owner=0,wrong_owner=0;
  {
    // A request claiming a foreign manager epoch is rejected without consuming
    // the request id; that same id is accepted when paired with the pinned epoch.
    Manager epoch_probe(&owner);
    ClientState probe_client(1);
    auto probe=nlohmann::json::parse(probe_client.Begin("list"));
    probe["epoch"]=epoch_probe.Epoch()+1;
    auto mismatch=epoch_probe.Handle(&owner,probe);
    assert(!mismatch.at("ok").get<bool>()&&mismatch.at("error").at("code")=="EPOCH_MISMATCH");
    assert(epoch_probe.LastRequestId()==kFirstRequest);
    probe["epoch"]=epoch_probe.Epoch();
    auto accepted=epoch_probe.Handle(&owner,probe);
    assert(accepted.at("ok").get<bool>()&&accepted.at("request_id")==probe["request_id"]);
  }
  {
    auto fake_clock=std::make_shared<FakeClock>();
    Manager ttl_manager(&owner, [fake_clock] { return fake_clock->Now(); });
    ClientState ttl_client(777);
    auto ttl_created=Exchange(ttl_manager,ttl_client,&owner,"create",{{"name","ttl"},{"columns",80},{"rows",25}});
    const auto ttl_id=ttl_created.at("session").get<uint64_t>();
    const auto ttl_generation=ttl_created.at("generation").get<uint64_t>();
    auto ttl_attached=Exchange(ttl_manager,ttl_client,&owner,"attach",{{"session",ttl_id},{"generation",ttl_generation}});
    const auto ttl_token=ttl_attached.at("attachment").get<uint64_t>();
    auto ttl_detached=Exchange(ttl_manager,ttl_client,&owner,"detach",{{"session",ttl_id},{"generation",ttl_generation},{"attachment",ttl_token}});
    assert(!ttl_detached.at("attached").get<bool>());

    // A killed terminal session remains attach-rejected until detached
    // retention, then is evicted at the exact boundary; neither assertion sleeps.
    auto ttl_killed=Exchange(ttl_manager,ttl_client,&owner,"kill",{{"session",ttl_id},{"generation",ttl_generation}});
    assert(ttl_killed.at("state")=="closed");
    fake_clock->Advance(Manager::kDetachedRetention - Manager::Clock::duration(1));
    auto before_expiry=Exchange(ttl_manager,ttl_client,&owner,"attach",{{"session",ttl_id},{"generation",ttl_generation}});
    assert(before_expiry.contains("_error")&&before_expiry["_error"]=="SESSION_TERMINAL");
    fake_clock->Advance(Manager::Clock::duration(1));
    // List is a public TTL cleanup entry point; once it evicts the terminal
    // session, a later attach must report a stale generation rather than revive it.
    assert(Exchange(ttl_manager,ttl_client,&owner,"list").at("sessions").empty());
    auto expired_attach=Exchange(ttl_manager,ttl_client,&owner,"attach",{{"session",ttl_id},{"generation",ttl_generation}});
    assert(expired_attach.contains("_error")&&expired_attach["_error"]=="STALE_SESSION");
    assert(ttl_manager.Size()==0);
  }

  Manager manager(&owner);ClientState client(99);
  auto wrong=nlohmann::json::parse(client.Begin("list"));
  auto denied=manager.Handle(&wrong_owner,wrong);
  assert(!denied.at("ok").get<bool>()&&denied.at("error").at("code")=="EPOCH_MISMATCH");
  assert(manager.LastRequestId()==kFirstRequest);
  auto ok=manager.Handle(&owner,wrong);assert(client.Complete(ok));client.TakeReply();
  auto repeated_discovery=nlohmann::json::parse(client.Begin("list"));
  repeated_discovery["epoch"]=uint64_t{0};
  auto repeated_denied=manager.Handle(&owner,repeated_discovery);
  const bool repeated_ok = repeated_denied.at("ok").get<bool>();
  const std::string repeated_code = repeated_denied.at("error").at("code").get<std::string>();
  assert(!repeated_ok && repeated_code == std::string("EPOCH_MISMATCH"));
  // Failed epoch validation must not consume the request high-water mark. Retry
  // the same pending request ID after adding the pinned epoch; a fresh Begin()
  // would be rejected locally because the unsuccessful request remains pending.
  assert(manager.LastRequestId()==kFirstRequest+1);
  repeated_discovery["epoch"]=manager.Epoch();
  auto recovered=manager.Handle(&owner,repeated_discovery);
  assert(client.Complete(recovered));client.TakeReply();
  auto stale_wire=nlohmann::json::parse(client.Begin("list"));
  stale_wire["epoch"]=manager.Epoch()+1;
  const auto before_stale=manager.LastRequestId();
  const auto stale_epoch=manager.Handle(&owner,stale_wire);
  assert(!stale_epoch.at("ok").get<bool>()&&stale_epoch.at("error").at("code")=="EPOCH_MISMATCH");
  assert(manager.LastRequestId()==before_stale);
  stale_wire["epoch"]=manager.Epoch();
  const auto accepted_epoch=manager.Handle(&owner,stale_wire);
  assert(client.Complete(accepted_epoch));client.TakeReply();
  // The controller starts at epoch 0 and pins the manager epoch from its first
  // accepted reply; every later request is bound to that discovered epoch.
  assert(client.wire_epoch()==manager.Epoch()&&client.wire_epoch()!=0);

  auto created=Exchange(manager,client,&owner,"create",{{"name","main"},{"columns",80},{"rows",25}});
  const auto id=created.at("session").get<uint64_t>();
  const auto generation=created.at("generation").get<uint64_t>();
  assert(id&&generation&&created.at("state")=="starting");assert(created.at("created_at_ms").is_number_unsigned());
  auto duplicate=Exchange(manager,client,&owner,"create",{{"name","MAIN"},{"columns",80},{"rows",25}});
  assert(duplicate.contains("_error")&&duplicate["_error"]=="NAME_IN_USE");

  auto listed=Exchange(manager,client,&owner,"list");assert(listed.at("sessions").size()==1);
  auto renamed=Exchange(manager,client,&owner,"rename",{{"session",id},{"generation",generation},{"name","renamed"}});
  assert(renamed.at("name")=="renamed");
  auto attach=Exchange(manager,client,&owner,"attach",{{"session",id},{"generation",generation}});
  const auto attachment=attach.at("attachment").get<uint64_t>();assert(attachment);
  auto busy=Exchange(manager,client,&owner,"attach",{{"session",id},{"generation",generation}});
  assert(busy.contains("_error")&&busy["_error"]=="ATTACH_BUSY");

  // Poll until ConPTY is actually running before sending input.
  bool running=false;
  for(int i=0;i<400&&!running;++i){
    auto state=Exchange(manager,client,&owner,"list").at("sessions").at(0).at("state");
    running=state=="running";std::this_thread::sleep_for(10ms);
  }
  assert(running);
  auto accepted=Exchange(manager,client,&owner,"input",{{"session",id},{"generation",generation},
    {"attachment",attachment},{"bytes",crossdesk::terminal::pty::Encode("echo V3_SESSION_OK\r")}});
  assert(accepted.at("accepted"));
  auto output=ReadUntil(manager,client,&owner,id,generation,attachment,"V3_SESSION_OK");assert(!output.empty());
  auto resized=Exchange(manager,client,&owner,"resize",{{"session",id},{"generation",generation},
    {"attachment",attachment},{"columns",100},{"rows",30}});assert(resized.at("accepted"));

  auto detached=Exchange(manager,client,&owner,"detach",{{"session",id},{"generation",generation},{"attachment",attachment}});
  assert(detached.at("attached")==false&&detached.at("attachment")==attachment);
  auto stale=Exchange(manager,client,&owner,"read",{{"session",id},{"generation",generation},
    {"attachment",attachment},{"offset",client.sessions().at(id).offset},{"max_bytes",64}});
  assert(stale.contains("_error")&&stale["_error"]=="STALE_ATTACHMENT");
  auto reattach=Exchange(manager,client,&owner,"attach",{{"session",id},{"generation",generation},{"offset",client.sessions().at(id).output_end}});
  const auto attachment2=reattach.at("attachment").get<uint64_t>();assert(attachment2!=attachment);
  auto killed=Exchange(manager,client,&owner,"kill",{{"session",id},{"generation",generation}});
  assert(killed.at("state")=="closed");
  // kill releases the client attachment and the manager refuses to attach a
  // closed session again (the tail stays readable only through the old token).
  assert(!client.sessions().at(id).attached);
  auto late=Exchange(manager,client,&owner,"attach",{{"session",id},{"generation",generation}});
  assert(late.contains("_error")&&late["_error"]=="SESSION_TERMINAL");

  // Exit while attached, detach, then attach the same exited process and read
  // its retained tail. Manager must keep its drain worker and ring alive after
  // Host reaches exited until terminal-retention expiry.
  auto tail_created=Exchange(manager,client,&owner,"create",{{"name","tail"},{"columns",80},{"rows",25}});
  const auto tail_id=tail_created.at("session").get<uint64_t>();
  const auto tail_generation=tail_created.at("generation").get<uint64_t>();
  auto tail_attach=Exchange(manager,client,&owner,"attach",{{"session",tail_id},{"generation",tail_generation},{"offset",uint64_t{0}}});
  const auto tail_token=tail_attach.at("attachment").get<uint64_t>();
  bool tail_running=false;
  for(int i=0;i<400&&!tail_running;++i){
    const auto listing=Exchange(manager,client,&owner,"list");
    for(const auto& row:listing.at("sessions"))
      if(row.at("session")==tail_id)tail_running=row.at("state")=="running";
    if(!tail_running)std::this_thread::sleep_for(10ms);
  }
  assert(tail_running);
  auto tail_input=Exchange(manager,client,&owner,"input",{{"session",tail_id},{"generation",tail_generation},
      {"attachment",tail_token},{"bytes",crossdesk::terminal::pty::Encode("echo V3_TAIL_OK\rexit\r")}});
  assert(tail_input.at("accepted"));
  bool exited=false;
  for(int i=0;i<400&&!exited;++i){
    const auto listing=Exchange(manager,client,&owner,"list");
    for(const auto& row:listing.at("sessions"))
      if(row.at("session")==tail_id)exited=row.at("state")=="exited";
    if(!exited)std::this_thread::sleep_for(10ms);
  }
  assert(exited);
  auto tail_detached=Exchange(manager,client,&owner,"detach",{{"session",tail_id},{"generation",tail_generation},{"attachment",tail_token}});
  assert(!tail_detached.at("attached").get<bool>());
  auto tail_reattach=Exchange(manager,client,&owner,"attach",{{"session",tail_id},{"generation",tail_generation},{"offset",uint64_t{0}}});
  const auto tail_token2=tail_reattach.at("attachment").get<uint64_t>();
  assert(tail_token2&&tail_token2!=tail_token&&tail_reattach.at("state")=="exited");
  const auto tail_output=ReadUntil(manager,client,&owner,tail_id,tail_generation,tail_token2,"V3_TAIL_OK");
  assert(!tail_output.empty());
  auto tail_final=Exchange(manager,client,&owner,"detach",{{"session",tail_id},{"generation",tail_generation},{"attachment",tail_token2}});
  assert(!tail_final.at("attached").get<bool>());
  manager.StopAll();
  auto closed=manager.Handle(&owner,wrong);assert(!closed.at("ok").get<bool>()&&closed.at("error").at("code")=="EPOCH_CLOSED");
  {
    // Controller-side envelope: the host runtime nests the manager reply under
    // result, and reports a capability refusal as a bare error string.
    Manager envelope(&owner);ClientState wire_client(42);
    auto inner=nlohmann::json::parse(wire_client.Begin("list"));
    auto outer=nlohmann::json{{"type","automation_result"},{"version",1},
        {"id",inner["request_id"]},{"ok",true},{"result",envelope.Handle(&owner,inner)}};
    assert(wire_client.HandleReply(outer));
    auto reply=wire_client.TakeReply();
    assert(reply&&reply->operation=="list"&&reply->error.empty());
    // Runtime-level dispatch succeeds even when the Manager returns a business
    // error; the nested v3 error code must not be confused with transport refusal.
    auto business=nlohmann::json::parse(wire_client.Begin("create",{{"name","bad/name"},{"columns",80},{"rows",25}}));
    auto business_reply=envelope.Handle(&owner,business);
    auto business_outer=nlohmann::json{{"type","automation_result"},{"version",1},
        {"id",business["request_id"]},{"ok",false},{"error",business_reply}};
    assert(wire_client.HandleReply(business_outer));
    reply=wire_client.TakeReply();
    assert(reply&&reply->operation=="create"&&reply->error=="INVALID_NAME");
    auto inner2=nlohmann::json::parse(wire_client.Begin("list"));
    auto stale_envelope=outer;stale_envelope["id"]=inner2["request_id"]+1;
    assert(!wire_client.HandleReply(stale_envelope));
    auto refused=nlohmann::json{{"type","automation_result"},{"version",1},
        {"id",inner2["request_id"]},{"ok",false},{"error","USER_SESSION_REQUIRED"}};
    assert(wire_client.HandleReply(refused));
    reply=wire_client.TakeReply();assert(reply&&reply->error=="USER_SESSION_REQUIRED");
    assert(wire_client.Begin("create",{{"name","x"},{"columns",80},{"rows",25}}).size()>0);
    assert(wire_client.FailPending("REQUEST_TIMEOUT"));
    reply=wire_client.TakeReply();assert(reply&&reply->error=="REQUEST_TIMEOUT");
  }
  std::cout<<"PASS terminal_sessions v3 Manager↔ClientState: epoch, create/list/rename, attach/busy/read/input/resize/detach/reattach/kill\n";
}
