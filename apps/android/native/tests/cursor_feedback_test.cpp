#include "../cursor_feedback.h"
#include <cassert>
#include <iostream>
using namespace crossdesk;
int main(){
  RemoteAction state{};state.type=ControlType::cursor_state;
  state.cs.seq=7;state.cs.visible=true;state.cs.position_valid=true;
  state.cs.position_update=true;state.cs.display_id=0;state.cs.x=.8f;state.cs.y=.2f;
  auto reply=android_controller::CursorFeedback(kMouseStream,state.to_json());
  assert(reply);RemoteAction parsed{};assert(parsed.from_json(*reply));
  assert(parsed.cs.seq==7&&parsed.cs.position_valid&&parsed.cs.position_update&&parsed.cs.x==.8f);
  assert(!android_controller::CursorFeedback(kKeyboardStream,state.to_json()));
  RemoteAction mouse{};mouse.type=ControlType::mouse;mouse.m={.5f,.5f,0,MouseFlag::left_down};
  assert(!android_controller::CursorFeedback(kMouseStream,mouse.to_json()));
  assert(!android_controller::CursorFeedback(kMouseStream,"not json"));
  std::cout<<"CURSOR_MOUSE_STREAM_FEEDBACK_PASS\n";
}
