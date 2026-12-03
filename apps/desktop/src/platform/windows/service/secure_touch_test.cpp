// Harmless protocol/call-boundary tests: never construct a live backend.
#include <cassert>
#include <iostream>
#include "secure_touch_backend.h"
int main() {
  using namespace crossdesk;
  SecureTouchRequest source{"frame","controller#4",{UINT32_MAX,2,false,{{0,0,65535,TouchPhase::down},{31,65535,0,TouchPhase::down}}},{2,-1920,0,1920,1080}};
  SecureTouchRequest decoded;
  auto json = EncodeSecureTouchRequest(source);
  assert(DecodeSecureTouchRequest(json, decoded));
  assert(decoded.owner == source.owner && decoded.frame.seq == UINT32_MAX);
  assert(decoded.frame.contacts.size() == 2 && decoded.frame.contacts[1].id == 31);
  assert(decoded.geometry == source.geometry);
  auto malformed = json; malformed["seq"] = uint64_t(UINT32_MAX) + 1;
  SecureTouchRequest bad; assert(!DecodeSecureTouchRequest(malformed,bad));
  malformed = json; malformed["contacts"][0]["phase"] = 3;
  bad = {}; assert(!DecodeSecureTouchRequest(malformed,bad));
  malformed = json; malformed["geometry"]["left"] = INT32_MAX;
  bad = {}; assert(!DecodeSecureTouchRequest(malformed,bad));
  malformed = json; malformed["owner"] = "";
  bad = {}; assert(!DecodeSecureTouchRequest(malformed,bad));
  RemoteTouchState state; std::vector<std::vector<TouchPoint>> frames;
  assert(state.Prepare(decoded.owner,decoded.frame,decoded.geometry,frames) == RemoteTouchState::Result::ready);
  // Exercise the exact production packet adapter, without device creation or
  // real input. Sparse Android pointer IDs are identifiers, not contact counts.
  const auto packets = BuildSecureTouchPackets(frames.front(), -1920, -1080);
  assert(packets.size() == 2);
  assert(packets[0].type == PT_TOUCH && packets[0].touchInfo.pointerInfo.pointerId == 1);
  assert(packets[1].touchInfo.pointerInfo.pointerId == 32);
  assert(packets[0].touchInfo.pointerInfo.ptPixelLocation.x == 0);
  assert(packets[0].touchInfo.pointerInfo.ptPixelLocation.y == 2159);
  assert(packets[0].touchInfo.pointerInfo.pointerFlags ==
      (POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT));
  assert(packets[0].touchInfo.touchMask == 0 && packets[0].touchInfo.touchFlags == 0);
  const auto cancel_packets = BuildSecureTouchPackets({{31,-1900,10,TouchPhase::up,true}},-1920,0);
  assert(cancel_packets[0].touchInfo.pointerInfo.pointerFlags == (POINTER_FLAG_UP | POINTER_FLAG_CANCELED));
  assert(cancel_packets[0].touchInfo.pointerInfo.ptPixelLocation.x == 20);
  int mock_calls = 0;
  // Mock the backend's call/commit boundary: failure never commits a DOWN.
  auto mock_inject = [&](const auto&) { ++mock_calls; return false; };
  if (mock_inject(frames.front())) state.Commit(decoded.owner,decoded.frame,frames.back(),decoded.geometry);
  assert(!state.Active() && mock_calls == 1);
  state.Commit(decoded.owner,decoded.frame,frames.back(),decoded.geometry);
  assert(state.Active());
  assert(state.Prepare("other#4",decoded.frame,decoded.geometry,frames) == RemoteTouchState::Result::busy);
  assert(state.Prepare(decoded.owner,decoded.frame,decoded.geometry,frames) == RemoteTouchState::Result::stale);
  TouchFrame up{1,2,false,{{0,123,456,TouchPhase::up},{31,222,333,TouchPhase::up}}};
  assert(state.Prepare(decoded.owner,up,decoded.geometry,frames) == RemoteTouchState::Result::ready);
  assert(frames.size() == 2 && frames[0][0].phase == TouchPhase::update && frames[1][0].phase == TouchPhase::up);
  const auto canceled = state.CancelFrame();
  assert(canceled.size() == 2 && canceled[0].canceled && canceled[0].phase == TouchPhase::up);
  state.CancelCommitted(); assert(!state.Active());
  std::cout << "secure touch protocol and mock call-boundary: PASS\n";
}
