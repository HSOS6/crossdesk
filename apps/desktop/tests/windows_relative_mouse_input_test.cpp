#include <cassert>
#include <iostream>
#include "platform/windows/input/mouse/relative_mouse_input.h"
int main(){
  using namespace crossdesk;INPUT input{};
  assert(BuildRelativeMouseInput({-7,11,0,move},input));
  assert(input.type==INPUT_MOUSE&&input.mi.dx==-7&&input.mi.dy==11);
  assert(input.mi.dwFlags==MOUSEEVENTF_MOVE);
  assert(!(input.mi.dwFlags&(MOUSEEVENTF_ABSOLUTE|MOUSEEVENTF_VIRTUALDESK)));
  assert(input.mi.dwExtraInfo==kInjectedMouseInputMarker);
  const DWORD flags[]={MOUSEEVENTF_LEFTDOWN,MOUSEEVENTF_LEFTUP,MOUSEEVENTF_RIGHTDOWN,MOUSEEVENTF_RIGHTUP,MOUSEEVENTF_MIDDLEDOWN,MOUSEEVENTF_MIDDLEUP};
  for(int i=0;i<6;i++){
    assert(BuildRelativeMouseInput({120,-100,0,static_cast<MouseFlag>(i+1)},input));
    assert(input.mi.dx==0&&input.mi.dy==0&&input.mi.dwFlags==flags[i]);
  }
  assert(BuildRelativeMouseInput({15,25,-2,wheel_vertical},input));
  assert(input.mi.dx==0&&input.mi.dy==0&&input.mi.dwFlags==MOUSEEVENTF_WHEEL);
  assert(static_cast<LONG>(input.mi.mouseData)==-240);
  assert(!BuildRelativeMouseInput({32768,0,0,move},input));
  std::cout<<"Windows relative INPUT packet mock tests passed (no injection)\n";
}
