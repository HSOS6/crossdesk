#include "../src/platform/windows/gui/window_corners.h"
#include "../src/gui/features/shell/shell_store.h"
#include <cassert>
#include <iostream>

int main(int argc, char** argv) {
  assert(argc == 2);
  crossdesk::shell::Store s;
  s.Open(argv[1]);
  s.wake_targets["123456789"] = {"192.168.1.255", "7"};
  s.wake_targets["987654321"] = {"10.1.0.255", "40009"};
  assert(s.Save());
  crossdesk::shell::Store restored;
  restored.Open(argv[1]);
  assert(restored.wake_targets.size() == 2);
  assert(restored.wake_targets.at("123456789").ip == "192.168.1.255");
  assert(restored.wake_targets.at("987654321").port == "40009");
  crossdesk::NativeWindowCorners corners;
  HWND hwnd = CreateWindowExW(WS_EX_LAYERED,L"STATIC",L"",WS_POPUP,0,0,100,100,nullptr,nullptr,nullptr,nullptr);
  assert(hwnd);
  corners.Update(hwnd,false,12);
  HRGN probe = CreateRectRgn(0,0,1,1);
  assert(GetWindowRgn(hwnd,probe) != ERROR && !PtInRegion(probe,0,0) && PtInRegion(probe,50,50));
  SetWindowPos(hwnd,nullptr,0,0,200,150,SWP_NOACTIVATE|SWP_NOMOVE);
  corners.Update(hwnd,false,18);
  assert(GetWindowRgn(hwnd,probe) != ERROR && PtInRegion(probe,170,110));
  corners.Update(hwnd,true,18);
  assert(GetWindowRgn(hwnd,probe) == ERROR);
  corners.Update(hwnd,false,18);
  assert(GetWindowRgn(hwnd,probe) != ERROR && !PtInRegion(probe,0,0));
  DeleteObject(probe);
  DestroyWindow(hwnd);
  std::cout << "PASS: per-device WOL reload; HWND hit region, resize, square mode, restore\n";
}
