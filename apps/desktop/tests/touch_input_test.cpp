#include <cassert>
#include <iostream>
#include <nlohmann/json.hpp>
#include <remote_action.h>
#include "gui/features/input/remote_touch_state.h"
#include "platform/windows/input/touch_input.h"
using namespace crossdesk;
int main() {
  using nlohmann::json;
  const json valid={{"type",18},{"touch",{{"version",1},{"seq",1},{"display_id",0},{"cancel",false},{"contacts",json::array({{{"id",0},{"phase",0},{"x",0},{"y",65535}}})}}}};
  RemoteAction action{}; assert(action.from_json(valid.dump())); assert(json::parse(action.to_json())==valid);
  for(const char* field:{"version","seq","display_id"}) {auto j=valid;j["touch"][field]=1.0;assert(!action.from_json(j.dump()));}
  auto j=valid;j["type"]=uint64_t(4294967314ULL);assert(!action.from_json(j.dump()));
  j=valid;j["unknown"]=1;assert(!action.from_json(j.dump()));
  j=valid;j["touch"]["extra"]=1;assert(!action.from_json(j.dump()));
  j=valid;j["touch"]["contacts"][0]["extra"]=1;assert(!action.from_json(j.dump()));
  j=valid;j["touch"]["contacts"][0]["id"]=32;assert(!action.from_json(j.dump()));
  j=valid;j["touch"]["contacts"].push_back(j["touch"]["contacts"][0]);assert(!action.from_json(j.dump()));
  j=valid;j["touch"]["cancel"]=true;assert(!action.from_json(j.dump()));j["touch"]["contacts"]=json::array();assert(action.from_json(j.dump()));
  RemoteTouchState state; TouchGeometry geometry{0,-1920,0,1920,1080};
  TouchFrame frame{1,0,false,{}};
  for(int i=0;i<10;i++)frame.contacts.push_back({i,i*6000,i*6000,TouchPhase::down});
  std::vector<std::vector<TouchPoint>> output;
  assert(state.Prepare("A#1",frame,geometry,output)==RemoteTouchState::Result::ready);
  assert(output.size()==1&&output[0].size()==10&&output[0][0].x==-1920);
  state.Commit("A#1",frame,output.back(),geometry);assert(state.Active());
  assert(state.Prepare("B#1",frame,geometry,output)==RemoteTouchState::Result::busy);
  assert(state.Prepare("A#1",frame,geometry,output)==RemoteTouchState::Result::stale);
  frame.seq++;for(auto& c:frame.contacts)c.phase=TouchPhase::update;
  auto omitted=frame;omitted.contacts.pop_back();assert(state.Prepare("A#1",omitted,geometry,output)==RemoteTouchState::Result::invalid);
  frame.contacts[3].phase=TouchPhase::up;frame.contacts[3].x=65535;
  assert(state.Prepare("A#1",frame,geometry,output)==RemoteTouchState::Result::ready);assert(output.size()==2);
  assert(output[0][3].phase==TouchPhase::update&&output[1][3].phase==TouchPhase::up&&output[0][3].x==output[1][3].x);
  state.CommitIntermediate("A#1",output[0],geometry); // failed second OS submission must preserve successful UPDATE for cancel
  auto canceled=state.CancelFrame();assert(canceled.size()==10&&canceled[3].canceled&&canceled[3].phase==TouchPhase::up);
  state.Commit("A#1",frame,output.back(),geometry);assert(state.Heartbeat().size()==9);
  auto changed=geometry;changed.width++;frame.seq++;frame.contacts.erase(frame.contacts.begin()+3);
  assert(state.Prepare("A#1",frame,changed,output)==RemoteTouchState::Result::geometry_changed);
  auto packets=BuildTouchPackets(state.CancelFrame());assert(packets.size()==9);
  for(auto& p:packets)assert(p.touchInfo.pointerInfo.pointerFlags==(POINTER_FLAG_UP|POINTER_FLAG_CANCELED));
  TouchPoint p{31,-100,300,TouchPhase::down,false};packets=BuildTouchPackets({p});assert(packets[0].touchInfo.pointerInfo.pointerId==32);
  assert(packets[0].touchInfo.pointerInfo.ptPixelLocation.x==-100);
  packets=BuildTouchPackets({p},-1920,-1080);assert(packets[0].touchInfo.pointerInfo.ptPixelLocation.x==1820&&packets[0].touchInfo.pointerInfo.ptPixelLocation.y==1380);
  assert(packets[0].touchInfo.pointerInfo.pointerFlags==(POINTER_FLAG_DOWN|POINTER_FLAG_INRANGE|POINTER_FLAG_INCONTACT));
  state.CancelCommitted();state.Forget("A#1");assert(!state.Active());
  frame={1,0,false,{{0,0,0,TouchPhase::down}}};assert(state.Prepare("A#2",frame,geometry,output)==RemoteTouchState::Result::ready);
  // Reproduce same-handler reconnect: the old ingress logic kept closing=true
  // forever because source identity did not change. Admission must renew epoch.
  auto source=std::make_shared<int>(7); uint64_t next=0;
  TouchTransportState<int> transport;
  assert(!transport.Matches(source,0));
  transport.Connected(source,next); const auto first=transport.epoch;
  assert(first==1 && transport.Matches(source,first));
  transport.Connected(source,next); assert(transport.epoch==first); // duplicate Connected
  transport.closing=true; assert(!transport.Matches(source,first));
  transport.Connected(source,next);
  assert(transport.epoch==first+1 && transport.Matches(source,transport.epoch));
  assert(!transport.Matches(source,first)); // queued old DOWN must not cross reconnect
  assert(transport.Diagnose() && !transport.Diagnose());
  // Real elapsed time, no Windows backend instance or input injection. Exercise
  // heartbeat -> UP -> fresh DOWN, then timeout cancellation -> late UP -> recovery.
  RemoteTouchState timed;
  frame={10,0,false,{{0,0,0,TouchPhase::down}}};
  auto accept=[&] {assert(timed.Prepare("same#2",frame,geometry,output)==RemoteTouchState::Result::ready);timed.Commit("same#2",frame,output.back(),geometry);};
  accept(); std::this_thread::sleep_for(std::chrono::milliseconds(60));
  assert(timed.Heartbeat().size()==1 && !timed.TimedOut());
  frame.seq++;frame.contacts[0].phase=TouchPhase::up;accept();
  assert(timed.Heartbeat().empty() && !timed.TimedOut());
  frame.seq++;frame.contacts[0].phase=TouchPhase::down;accept();
  std::this_thread::sleep_for(std::chrono::milliseconds(1550));
  assert(timed.TimedOut()); assert(timed.CancelFrame().size()==1);timed.CancelCommitted();
  frame.seq++;frame.contacts[0].phase=TouchPhase::up;
  assert(timed.Prepare("same#2",frame,geometry,output)==RemoteTouchState::Result::invalid);
  frame.seq++;frame.contacts[0].phase=TouchPhase::down;accept();
  assert(!timed.TimedOut());
  timed.CancelCommitted();
  assert(timed.Prepare("same#2",frame,geometry,output)==RemoteTouchState::Result::stale);
  frame.seq++;accept(); // cancellation retains replay watermarks, not a permanent stale state
  std::cout<<"PASS real-time heartbeat/UP/re-gesture/timeout recovery and same-handler reconnect; ";
  std::cout<<"PASS touch strict wire / ten contacts / full-frame lifecycle / owner / replay / geometry / cancel / Win32 packet mock; no injection\n";
}
