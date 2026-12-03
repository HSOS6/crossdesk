// Safety-first packet/desktop preflight. Never activates a desktop or injects input.
// A non-input desktop is NOT documented as an injection routing boundary.
#include <Windows.h>
#include <cassert>
#include <iostream>
#include <string>
#include <thread>
#include "platform/windows/input/touch_input.h"
#include "platform/windows/service/secure_touch_backend.h"

std::wstring DesktopName(HDESK desk) {
  wchar_t name[256]{}; DWORD needed = 0;
  if (!desk || !GetUserObjectInformationW(desk, UOI_NAME, name, sizeof(name), &needed)) return {};
  return name;
}
int main() {
  using namespace crossdesk;
  // Characterization, not a desired-output assertion: Microsoft legacy sample
  // also omits PRIMARY, CONFIDENCE and FIRSTBUTTON in the injection input.
  const std::vector<TouchPoint> points{{0,400,300,TouchPhase::down,false},
      {31,500,300,TouchPhase::update,false}, {4,600,300,TouchPhase::up,false},
      {5,700,300,TouchPhase::up,true}};
  auto ordinary = BuildTouchPackets(points, -1920, -1080);
  auto secure = BuildSecureTouchPackets(points, -1920, -1080);
  assert(ordinary.size() == secure.size());
  for (size_t i=0; i<ordinary.size(); ++i) {
    const auto& a = ordinary[i].touchInfo; const auto& b = secure[i].touchInfo;
    assert(a.pointerInfo.pointerFlags == b.pointerInfo.pointerFlags);
    assert(a.pointerInfo.pointerId == b.pointerInfo.pointerId);
    assert(a.pointerInfo.ptPixelLocation.x == b.pointerInfo.ptPixelLocation.x);
    assert(a.pointerInfo.ptPixelLocation.y == b.pointerInfo.ptPixelLocation.y);
    assert(a.touchMask == 0 && b.touchMask == 0);
    assert(a.touchFlags == TOUCH_FLAG_NONE && b.touchFlags == TOUCH_FLAG_NONE);
    assert(a.pointerInfo.dwTime == 0 && a.pointerInfo.PerformanceCount == 0);
    assert(b.pointerInfo.dwTime == 0 && b.pointerInfo.PerformanceCount == 0);
    assert(a.pointerInfo.sourceDevice == nullptr && b.pointerInfo.sourceDevice == nullptr);
    assert(!(a.pointerInfo.pointerFlags & (POINTER_FLAG_PRIMARY | POINTER_FLAG_CONFIDENCE | POINTER_FLAG_FIRSTBUTTON)));
  }
  assert(ordinary[2].touchInfo.pointerInfo.pointerFlags == POINTER_FLAG_UP);
  assert(ordinary[3].touchInfo.pointerInfo.pointerFlags == (POINTER_FLAG_UP | POINTER_FLAG_CANCELED));
  std::cout << "PASS packet characterization: backend parity, legal UP forms, optional fields zero; NOT evidence of delivered flags\n";

  // Fresh unique non-active desktop; no production backend constructor is used.
  const auto name = L"CrossdeskTouchSemantics_" + std::to_wstring(GetCurrentProcessId()) + L"_" + std::to_wstring(GetTickCount64());
  HDESK desk = CreateDesktopW(name.c_str(), nullptr, nullptr, 0,
      DESKTOP_CREATEWINDOW | DESKTOP_READOBJECTS | DESKTOP_WRITEOBJECTS, nullptr);
  if (!desk) { std::cout << "CreateDesktop error=" << GetLastError() << "\n"; return 2; }
  int result = 0;
  std::thread worker([&] {
    if (!SetThreadDesktop(desk)) { std::cout << "SetThreadDesktop error=" << GetLastError() << "\n"; result=2; return; }
    WNDCLASSW wc{}; wc.lpfnWndProc=DefWindowProcW; wc.hInstance=GetModuleHandleW(nullptr); wc.lpszClassName=L"CrossdeskTouchSemanticsOwned";
    if (!RegisterClassW(&wc)) { std::cout << "RegisterClass error=" << GetLastError() << "\n"; result=2; return; }
    HWND window=CreateWindowW(wc.lpszClassName,L"Isolated owned test window",WS_OVERLAPPEDWINDOW,
        100,100,800,600,nullptr,nullptr,wc.hInstance,nullptr);
    HWND button=window ? CreateWindowW(L"BUTTON",L"Owned test button",WS_CHILD|WS_VISIBLE|BS_PUSHBUTTON,
        200,150,200,80,window,reinterpret_cast<HMENU>(1),wc.hInstance,nullptr) : nullptr;
    if (!window || !button) { std::cout << "CreateWindow error=" << GetLastError() << "\n"; result=2; }
    HDESK input=OpenInputDesktop(0,FALSE,DESKTOP_READOBJECTS);
    const auto input_name=DesktopName(input), thread_name=DesktopName(GetThreadDesktop(GetCurrentThreadId()));
    std::wcout << L"input_desktop=" << (input_name.empty()?L"<unavailable>":input_name)
        << L" thread_desktop=" << thread_name << L"\n";
    // Fail closed EVEN if it unexpectedly became input desktop: activation was
    // not authorized and no API here can prove a desktop-scoped injection route.
    std::cout << "SKIP actual injection: non-input-desktop routing not guaranteed by API contract; safety_gate_error="
        << ERROR_REQUIRES_INTERACTIVE_WINDOWSTATION << " (synthetic gate code, NOT an observed Inject error)\n";
    if (input) CloseDesktop(input);
    if (window) DestroyWindow(window);
    UnregisterClassW(wc.lpszClassName,wc.hInstance);
  });
  worker.join();
  if (!CloseDesktop(desk)) { std::cout << "CloseDesktop error=" << GetLastError() << "\n"; return 2; }
  std::cout << "PASS isolated owned window/BUTTON created and cleaned; zero CreateSyntheticPointerDevice/Inject/SwitchDesktop calls\n";
  return result;
}
