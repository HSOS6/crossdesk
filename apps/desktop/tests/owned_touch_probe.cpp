// Authorized real-input probe. Production backend/packets remain unchanged.
// Compile-time GetProcAddress seam ONLY gates real native calls; it never fakes
// success or modifies a packet. In particular heartbeat/failure/destructor cancel
// cannot bypass the same ownership gate as explicit Apply calls.
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <Windows.h>
#include <windowsx.h>
#include <atomic>
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct Shared {
  HWND window, button, cover;
  DWORD receiver_pid;
  volatile LONG cover_mode, cover_pointer_down, cover_pointer_up, cover_touch;
  volatile LONG ready, armed, lost, close_allowed;
  volatile LONG pointer_down, pointer_up, nc_pointer_down, nc_pointer_up, touch;
  volatile LONG mouse_down, mouse_up, nc_mouse_down, nc_mouse_up, commands;
  volatile LONG moving, move, enter_move, exit_move, stopped;
  volatile LONG hook_mode, ll_seen, ll_dropped; // 0 none, 1 observe, 2 production allowlist, 3 broad test candidate
  volatile LONG stamp_marker;
  RECT initial_rect;
  POINT button_point, caption_point;
};
static Shared* shared = nullptr;
static std::mutex log_mutex;
static void Log(const std::string& text) {
  std::lock_guard<std::mutex> lock(log_mutex);
  std::cout << GetTickCount64() << " " << text << std::endl;
}
static HWND AsHwnd(uintptr_t value) { return reinterpret_cast<HWND>(value); }
static std::string HwndText(HWND window) { return std::to_string(reinterpret_cast<uintptr_t>(window)); }
static std::atomic<bool> blocked{false};
static std::atomic<int> native_calls{0}, blocked_calls{0}, devices_created{0}, devices_destroyed{0};
static bool OwnedPid(HWND window) {
  DWORD pid=0;return window && GetWindowThreadProcessId(window,&pid) && pid==shared->receiver_pid;
}
static bool ApprovedRoot(POINT point,HWND root) {
  if(!shared || !OwnedPid(shared->window) || !OwnedPid(root))return false;
  RECT bounds{};if(!GetWindowRect(shared->window,&bounds) || !PtInRect(&bounds,point))return false;
  if(root==shared->window)return true;
  return shared->cover_mode && root==shared->cover && IsWindowVisible(shared->cover);
}
static bool GatePoint(POINT point, const char* stage) {
  HWND foreground = GetForegroundWindow();
  HWND hit = WindowFromPoint(point);
  HWND root = hit ? GetAncestor(hit, GA_ROOT) : nullptr;
  bool ok = shared && shared->armed && !shared->lost && !blocked &&
      IsWindow(shared->window) && IsWindowVisible(shared->window) &&
      foreground == shared->window && ApprovedRoot(point,root);
  if (!ok) {
    blocked = true;
    Log(std::string("SAFETY_STOP stage=") + stage + " fg=" + HwndText(foreground) +
        " expected=" + HwndText(shared ? shared->window : nullptr) + " hit_root=" + HwndText(root) +
        " x=" + std::to_string(point.x) + " y=" + std::to_string(point.y));
  }
  return ok;
}
using CreateFn = HSYNTHETICPOINTERDEVICE (WINAPI*)(POINTER_INPUT_TYPE,ULONG,POINTER_FEEDBACK_MODE);
using InjectFn = BOOL (WINAPI*)(HSYNTHETICPOINTERDEVICE,const POINTER_TYPE_INFO*,UINT32);
using DestroyFn = void (WINAPI*)(HSYNTHETICPOINTERDEVICE);
using LegacyInitFn = BOOL (WINAPI*)(UINT32,DWORD);
using LegacyInjectFn = BOOL (WINAPI*)(UINT32,const POINTER_TOUCH_INFO*);
static CreateFn real_create;
static InjectFn real_inject;
static DestroyFn real_destroy;
static LegacyInitFn real_legacy_init;
static LegacyInjectFn real_legacy_inject;
static HSYNTHETICPOINTERDEVICE WINAPI SafeCreate(POINTER_INPUT_TYPE type, ULONG count, POINTER_FEEDBACK_MODE mode) {
  if (!GatePoint(shared->button_point,"create")) { SetLastError(ERROR_ACCESS_DENIED); return nullptr; }
  auto device = real_create(type,count,mode);
  if (device) ++devices_created;
  Log("CreateSyntheticPointerDevice result=" + std::to_string(device != nullptr) + " error=" + std::to_string(device ? 0 : GetLastError()));
  return device;
}
static BOOL WINAPI SafeInject(HSYNTHETICPOINTERDEVICE device, const POINTER_TYPE_INFO* packets, UINT32 count) {
  for (UINT32 i=0; i<count; ++i) {
    POINT p = packets[i].touchInfo.pointerInfo.ptPixelLocation;
    p.x += GetSystemMetrics(SM_XVIRTUALSCREEN); p.y += GetSystemMetrics(SM_YVIRTUALSCREEN);
    if (!GatePoint(p,"native-synthetic")) { ++blocked_calls; SetLastError(ERROR_ACCESS_DENIED); return FALSE; }
    Log("native packet flags=" + std::to_string(packets[i].touchInfo.pointerInfo.pointerFlags) +
        " x=" + std::to_string(p.x) + " y=" + std::to_string(p.y) +
        " gate_fg=" + HwndText(GetForegroundWindow()) + " gate_root=" + HwndText(GetAncestor(WindowFromPoint(p),GA_ROOT)));
  }
  ++native_calls;
  LPARAM previous=0;
  if(shared->stamp_marker)previous=SetMessageExtraInfo(0x4353444D);
  BOOL ok = real_inject(device,packets,count); DWORD error = ok ? 0 : GetLastError();
  if(shared->stamp_marker)SetMessageExtraInfo(previous);
  Log("InjectSyntheticPointerInput result=" + std::to_string(ok) + " error=" + std::to_string(error));
  SetLastError(error); return ok;
}
static void WINAPI SafeDestroy(HSYNTHETICPOINTERDEVICE device) {
  // Destroy is resource teardown, NOT an explicit Inject call. Keep receiver alive
  // until after this. On abort all explicit cancel packets remain blocked forever.
  real_destroy(device); ++devices_destroyed; Log("DestroySyntheticPointerDevice completed");
}
static BOOL WINAPI SafeLegacyInit(UINT32 count,DWORD mode) {
  if (!GatePoint(shared->button_point,"legacy-init")) { SetLastError(ERROR_ACCESS_DENIED); return FALSE; }
  return real_legacy_init(count,mode);
}
static BOOL WINAPI SafeLegacyInject(UINT32 count,const POINTER_TOUCH_INFO* packets) {
  for (UINT32 i=0; i<count; ++i) if (!GatePoint(packets[i].pointerInfo.ptPixelLocation,"native-legacy")) {
    ++blocked_calls; SetLastError(ERROR_ACCESS_DENIED); return FALSE;
  }
  ++native_calls; BOOL ok=real_legacy_inject(count,packets); DWORD error=ok?0:GetLastError();
  Log("InjectTouchInput result=" + std::to_string(ok) + " error=" + std::to_string(error)); SetLastError(error); return ok;
}
static FARPROC WINAPI GuardedGetProcAddress(HMODULE module,LPCSTR name) {
  FARPROC result = ::GetProcAddress(module,name);
  if (!result || reinterpret_cast<uintptr_t>(name) <= 65535) return result;
  if (!std::strcmp(name,"CreateSyntheticPointerDevice")) { real_create=reinterpret_cast<CreateFn>(result); return reinterpret_cast<FARPROC>(SafeCreate); }
  if (!std::strcmp(name,"InjectSyntheticPointerInput")) { real_inject=reinterpret_cast<InjectFn>(result); return reinterpret_cast<FARPROC>(SafeInject); }
  if (!std::strcmp(name,"DestroySyntheticPointerDevice")) { real_destroy=reinterpret_cast<DestroyFn>(result); return reinterpret_cast<FARPROC>(SafeDestroy); }
  if (!std::strcmp(name,"InitializeTouchInjection")) { real_legacy_init=reinterpret_cast<LegacyInitFn>(result); return reinterpret_cast<FARPROC>(SafeLegacyInit); }
  if (!std::strcmp(name,"InjectTouchInput")) { real_legacy_inject=reinterpret_cast<LegacyInjectFn>(result); return reinterpret_cast<FARPROC>(SafeLegacyInject); }
  return result;
}
#define GetProcAddress GuardedGetProcAddress
#include "platform/windows/input/touch_input.h"
#include "platform/windows/service/secure_touch_backend.h"
#undef GetProcAddress
#include "platform/windows/privacy/privacy_mouse_policy.h"

static WNDPROC button_proc;
static void PositionCover();
static const char* EventName(UINT message) {
  switch(message) {
    case WM_POINTERDOWN:return "WM_POINTERDOWN"; case WM_POINTERUP:return "WM_POINTERUP";
    case WM_NCPOINTERDOWN:return "WM_NCPOINTERDOWN"; case WM_NCPOINTERUP:return "WM_NCPOINTERUP";
    case WM_TOUCH:return "WM_TOUCH"; case WM_LBUTTONDOWN:return "WM_LBUTTONDOWN";
    case WM_LBUTTONUP:return "WM_LBUTTONUP"; case WM_NCLBUTTONDOWN:return "WM_NCLBUTTONDOWN";
    case WM_NCLBUTTONUP:return "WM_NCLBUTTONUP";
    case WM_MOVING:return "WM_MOVING"; case WM_MOVE:return "WM_MOVE";
    case WM_ENTERSIZEMOVE:return "WM_ENTERSIZEMOVE"; case WM_EXITSIZEMOVE:return "WM_EXITSIZEMOVE";
    default:return nullptr;
  }
}
static void Record(HWND window,UINT message,WPARAM w,LPARAM l) {
  const char* name=EventName(message); if(!name)return;
  volatile LONG* counter=nullptr;
  switch(message) {
    case WM_POINTERDOWN:counter=&shared->pointer_down;break; case WM_POINTERUP:counter=&shared->pointer_up;break;
    case WM_NCPOINTERDOWN:counter=&shared->nc_pointer_down;break; case WM_NCPOINTERUP:counter=&shared->nc_pointer_up;break;
    case WM_TOUCH:counter=&shared->touch;break; case WM_LBUTTONDOWN:counter=&shared->mouse_down;break;
    case WM_LBUTTONUP:counter=&shared->mouse_up;break; case WM_NCLBUTTONDOWN:counter=&shared->nc_mouse_down;break;
    case WM_NCLBUTTONUP:counter=&shared->nc_mouse_up;break; case WM_MOVING:counter=&shared->moving;break;
    case WM_MOVE:counter=&shared->move;break; case WM_ENTERSIZEMOVE:counter=&shared->enter_move;break;
    case WM_EXITSIZEMOVE:counter=&shared->exit_move;break;
  }
  if(counter)InterlockedIncrement(counter);
  std::string details;
  if(message==WM_POINTERDOWN || message==WM_POINTERUP || message==WM_NCPOINTERDOWN || message==WM_NCPOINTERUP) {
    POINTER_INFO info{}; BOOL ok=GetPointerInfo(GET_POINTERID_WPARAM(w),&info);
    details=" pointer_info="+std::to_string(ok)+" delivered_flags="+std::to_string(info.pointerFlags)+
        " hwndTarget="+HwndText(info.hwndTarget)+" expected_window="+HwndText(shared->window)+" expected_button="+HwndText(shared->button);
  }
  Log(std::string(window==shared->button?"BUTTON ":"WINDOW ")+name+" w="+std::to_string(w)+" l="+std::to_string(l)+details);
}
static LRESULT CALLBACK ButtonProc(HWND h,UINT m,WPARAM w,LPARAM l) {
  Record(h,m,w,l);
  // Do not handle pointer/touch: stock BUTTON/default promotion must run.
  return CallWindowProcW(button_proc,h,m,w,l);
}
static LRESULT CALLBACK WindowProc(HWND h,UINT m,WPARAM w,LPARAM l) {
  if(shared)Record(h,m,w,l);
  if(m==WM_MOVE && shared && shared->cover)PositionCover();
  if(m==WM_COMMAND && LOWORD(w)==100 && HIWORD(w)==BN_CLICKED && AsHwnd(l)==shared->button) {
    InterlockedIncrement(&shared->commands); Log("WINDOW WM_COMMAND BN_CLICKED actual BUTTON notification");
  }
  if(m==WM_ACTIVATE && shared->armed && LOWORD(w)==WA_INACTIVE) {
    InterlockedExchange(&shared->lost,1); Log("RECEIVER foreground lost; permanent stop latch");
  }
  if(m==WM_CLOSE && !shared->close_allowed) { InterlockedExchange(&shared->lost,1); return 0; }
  if(m==WM_DESTROY) { PostQuitMessage(0); return 0; }
  return DefWindowProcW(h,m,w,l);
}
static void CALLBACK ForegroundEvent(HWINEVENTHOOK,DWORD,HWND h,LONG,LONG,DWORD,DWORD) {
  if(shared->armed && h!=shared->window) { InterlockedExchange(&shared->lost,1); Log("FOREGROUND_EVENT non-owned window; stop latch"); }
}
static LRESULT CALLBACK OwnedMouseHook(int code,WPARAM wp,LPARAM lp) {
  if(code<0 || !shared || !shared->armed || shared->lost || GetForegroundWindow()!=shared->window)
    return CallNextHookEx(nullptr,code,wp,lp);
  const auto& mouse=*reinterpret_cast<const MSLLHOOKSTRUCT*>(lp);
  HWND hit=WindowFromPoint(mouse.pt);
  if(!hit || !ApprovedRoot(mouse.pt,GetAncestor(hit,GA_ROOT)))return CallNextHookEx(nullptr,code,wp,lp);
  INPUT_MESSAGE_SOURCE source{};
  BOOL source_ok=GetCurrentInputMessageSource(&source); // research only, not an allow condition
  POINTER_INFO research_pointer{};
  UINT32 research_id=UINT32(mouse.dwExtraInfo&0x7f);
  BOOL research_ok=GetPointerInfo(research_id,&research_pointer); // heuristic, never auth
  const bool marker_allow=(mouse.flags&LLMHF_INJECTED) && mouse.dwExtraInfo==0x4353444D;
  // Mode 3 now invokes the actual production helper (touch compatibility, not auth).
  const bool allow=shared->hook_mode==3?crossdesk::AllowPrivacyMouse(mouse.flags,mouse.dwExtraInfo):marker_allow;
  const bool drop=shared->hook_mode>=2 && !allow;
  InterlockedIncrement(&shared->ll_seen);if(drop)InterlockedIncrement(&shared->ll_dropped);
  Log("OWNED_LL_MOUSE message="+std::to_string(wp)+" flags="+std::to_string(mouse.flags)+
      " extraInfo="+std::to_string(mouse.dwExtraInfo)+" production_marker="+std::to_string(uintptr_t(0x4353444D))+
      " allow="+std::to_string(allow)+" drop="+std::to_string(drop)+" x="+std::to_string(mouse.pt.x)+" y="+std::to_string(mouse.pt.y)+
      " source_ok="+std::to_string(source_ok)+" originId="+std::to_string(source.originId)+" deviceType="+std::to_string(source.deviceType)+
      " heuristic_pointer_id="+std::to_string(research_id)+" heuristic_pointer_ok="+std::to_string(research_ok)+
      " heuristic_sourceDevice="+std::to_string(reinterpret_cast<uintptr_t>(research_pointer.sourceDevice)));
  return drop?1:CallNextHookEx(nullptr,code,wp,lp);
}
static LRESULT CALLBACK CoverProc(HWND h,UINT m,WPARAM w,LPARAM l) {
  if(m==WM_MOUSEACTIVATE)return MA_NOACTIVATE;
  if(m==WM_NCHITTEST)return HTTRANSPARENT;
  if(m==WM_POINTERDOWN || m==WM_POINTERUP || m==WM_TOUCH) {
    if(m==WM_POINTERDOWN)InterlockedIncrement(&shared->cover_pointer_down);
    if(m==WM_POINTERUP)InterlockedIncrement(&shared->cover_pointer_up);
    if(m==WM_TOUCH)InterlockedIncrement(&shared->cover_touch);
    POINTER_INFO info{};BOOL ok=GetPointerInfo(GET_POINTERID_WPARAM(w),&info);
    Log("COVER "+std::string(EventName(m))+" hwnd="+HwndText(h)+" pointer_info="+std::to_string(ok)+
        " hwndTarget="+HwndText(info.hwndTarget)+" delivered_flags="+std::to_string(info.pointerFlags));
  }
  if(m==WM_PAINT) {
    PAINTSTRUCT ps{};HDC dc=BeginPaint(h,&ps);RECT r{};GetClientRect(h,&r);
    FillRect(dc,&r,reinterpret_cast<HBRUSH>(COLOR_WINDOWTEXT+1));EndPaint(h,&ps);return 0;
  }
  return DefWindowProcW(h,m,w,l);
}
static void PositionCover() {
  if(!shared->cover)return;
  RECT client{};GetClientRect(shared->window,&client);
  POINT tl{client.left,client.top},br_client{client.right,client.bottom};
  ClientToScreen(shared->window,&tl);ClientToScreen(shared->window,&br_client);
  RECT br{};GetWindowRect(shared->button,&br);
  RECT cover{br.left-10,br.top-10,br.right+10,br.bottom+10};
  // Client-only cover follows own receiver; fail closed before any spill.
  if(cover.left<tl.x || cover.top<tl.y || cover.right>br_client.x || cover.bottom>br_client.y) {
    InterlockedExchange(&shared->lost,1);ShowWindow(shared->cover,SW_HIDE);return;
  }
  if(!SetWindowPos(shared->cover,HWND_TOPMOST,cover.left,cover.top,cover.right-cover.left,cover.bottom-cover.top,
      SWP_NOACTIVATE|SWP_SHOWWINDOW))InterlockedExchange(&shared->lost,1);
}
static int Receiver(const std::wstring& mapping) {
  HANDLE map=OpenFileMappingW(FILE_MAP_ALL_ACCESS,FALSE,mapping.c_str());
  if(!map)return 10;
  shared=static_cast<Shared*>(MapViewOfFile(map,FILE_MAP_ALL_ACCESS,0,0,sizeof(Shared)));
  if(!shared){CloseHandle(map);return 11;}
  shared->receiver_pid=GetCurrentProcessId();
  WNDCLASSW wc{}; wc.lpfnWndProc=WindowProc; wc.hInstance=GetModuleHandleW(nullptr);
  wc.lpszClassName=L"CrossDeskOwnedTouchProbe"; wc.hCursor=LoadCursorW(nullptr,MAKEINTRESOURCEW(32512));
  wc.hbrBackground=reinterpret_cast<HBRUSH>(COLOR_WINDOW+1);
  if(!RegisterClassW(&wc))return 12;
  RECT work{}; SystemParametersInfoW(SPI_GETWORKAREA,0,&work,0);
  // Work area must be on primary display and have large safe interior margins.
  int sw=GetSystemMetrics(SM_CXSCREEN), sh=GetSystemMetrics(SM_CYSCREEN);
  int width=std::min(720,sw-200),height=std::min(460,sh-200);
  if(width<420 || height<260 || work.right-work.left<width+120 || work.bottom-work.top<height+120)return 13;
  int x=work.left+(work.right-work.left-width)/2,y=work.top+(work.bottom-work.top-height)/2;
  HWND h=CreateWindowExW(0,wc.lpszClassName,L"CrossDesk touch test \u2014 do not interact",WS_OVERLAPPEDWINDOW,
      x,y,width,height,nullptr,nullptr,wc.hInstance,nullptr);
  if(!h)return 14;
  shared->window=h;
  HWND button=CreateWindowW(L"BUTTON",L"Owned touch target",WS_CHILD|WS_VISIBLE|BS_PUSHBUTTON,
      140,100,240,90,h,reinterpret_cast<HMENU>(100),wc.hInstance,nullptr);
  if(!button){DestroyWindow(h);return 15;}
  shared->button=button;
  button_proc=reinterpret_cast<WNDPROC>(SetWindowLongPtrW(button,GWLP_WNDPROC,reinterpret_cast<LONG_PTR>(ButtonProc)));
  HWND label=CreateWindowW(L"STATIC",L"Automatic real touch test. Please do not interact.\nOnly this window's button and title bar are targeted.",
      WS_CHILD|WS_VISIBLE,35,20,width-90,55,h,nullptr,wc.hInstance,nullptr);
  (void)label;
  ShowWindow(h,SW_SHOWNORMAL); UpdateWindow(h);
  if(shared->cover_mode) {
    WNDCLASSW cover_class{};cover_class.lpfnWndProc=CoverProc;cover_class.hInstance=wc.hInstance;
    cover_class.lpszClassName=L"CrossDeskOwnedTouchCover";
    if(!RegisterClassW(&cover_class))return 16;
    constexpr DWORD cover_style=WS_EX_LAYERED|WS_EX_TRANSPARENT|WS_EX_NOACTIVATE|WS_EX_TOPMOST|WS_EX_TOOLWINDOW;
    shared->cover=CreateWindowExW(cover_style,cover_class.lpszClassName,L"Owned partial privacy-style cover",WS_POPUP,
        0,0,0,0,h,nullptr,wc.hInstance,nullptr);
    if(!shared->cover || !SetLayeredWindowAttributes(shared->cover,0,255,LWA_ALPHA))return 17;
    PositionCover();UpdateWindow(shared->cover);
    RECT cr{};GetWindowRect(shared->cover,&cr);
    Log("COVER created hwnd="+HwndText(shared->cover)+" pid="+std::to_string(shared->receiver_pid)+
        " alpha=255 exstyle="+std::to_string(cover_style)+" bounds="+std::to_string(cr.left)+","+std::to_string(cr.top)+","+std::to_string(cr.right)+","+std::to_string(cr.bottom));
  }
  // One activation attempt, own HWND only; never retry/reclaim after loss.
  BOOL activated=SetForegroundWindow(h);
  Log("receiver pid="+std::to_string(GetCurrentProcessId())+" hwnd="+HwndText(h)+" SetForegroundWindow="+std::to_string(activated));
  GetWindowRect(h,&shared->initial_rect);
  RECT br{};GetWindowRect(button,&br);shared->button_point={(br.left+br.right)/2,(br.top+br.bottom)/2};
  TITLEBARINFO title{};title.cbSize=sizeof(title);GetTitleBarInfo(h,&title);
  shared->caption_point={x+width/3,(title.rcTitleBar.top+title.rcTitleBar.bottom)/2};
  // Confirm title coordinate is genuine HTCAPTION, never a caption button.
  LRESULT hit=SendMessageW(h,WM_NCHITTEST,0,MAKELPARAM(shared->caption_point.x,shared->caption_point.y));
  Log("receiver title_hit="+std::to_string(hit)+" foreground="+HwndText(GetForegroundWindow()));
  HWINEVENTHOOK hook=SetWinEventHook(EVENT_SYSTEM_FOREGROUND,EVENT_SYSTEM_FOREGROUND,nullptr,ForegroundEvent,0,0,WINEVENT_OUTOFCONTEXT);
  HHOOK mouse_hook=shared->hook_mode?SetWindowsHookExW(WH_MOUSE_LL,OwnedMouseHook,GetModuleHandleW(nullptr),0):nullptr;
  Log("receiver hook_mode="+std::to_string(shared->hook_mode)+" mouse_hook="+std::to_string(mouse_hook!=nullptr)+" stamp_marker="+std::to_string(shared->stamp_marker));
  if(!hook || (shared->hook_mode && !mouse_hook) || hit!=HTCAPTION || GetForegroundWindow()!=h)InterlockedExchange(&shared->lost,1);
  InterlockedExchange(&shared->armed,1);InterlockedExchange(&shared->ready,1);
  SetTimer(h,1,25,nullptr); DWORD start=GetTickCount();
  MSG message{};
  while(GetMessageW(&message,nullptr,0,0)>0) {
    if(message.message==WM_TIMER) {
      if(shared->armed && GetForegroundWindow()!=h)InterlockedExchange(&shared->lost,1);
      if(shared->close_allowed || GetTickCount()-start>20000) {
        InterlockedExchange(&shared->close_allowed,1);DestroyWindow(h);continue;
      }
    }
    TranslateMessage(&message);DispatchMessageW(&message);
  }
  if(mouse_hook)UnhookWindowsHookEx(mouse_hook);
  if(hook)UnhookWinEvent(hook);
  InterlockedExchange(&shared->stopped,1);Log("receiver window destroyed, message loop ended");
  UnmapViewOfFile(shared);CloseHandle(map);return 0;
}
static int Normalize(int pixel,int origin,int size) { return int((int64_t(pixel-origin)*65535+(size-1)/2)/(size-1)); }
// Direct same-user comparison only: no broker/service, SYSTEM, or IPC routing.
struct BackendAdapter {
  bool secure;
  std::unique_ptr<crossdesk::WindowsTouchInput> ordinary;
  std::unique_ptr<crossdesk::SecureTouchBackend> service_impl;
  std::shared_ptr<void> owner_process;
  uint32_t last_error=0;
  explicit BackendAdapter(bool use_secure):secure(use_secure) {
    if(secure) {
      HANDLE process=OpenProcess(SYNCHRONIZE,FALSE,GetCurrentProcessId());
      if(process)owner_process=std::shared_ptr<void>(process,[](void* p){CloseHandle(p);});
      else last_error=GetLastError();
      service_impl=std::make_unique<crossdesk::SecureTouchBackend>();
    } else ordinary=std::make_unique<crossdesk::WindowsTouchInput>();
  }
  bool Execute(crossdesk::SecureTouchRequest request) {
    if(!owner_process){Log("secure ERROR owner process handle="+std::to_string(last_error));return false;}
    std::string reply=service_impl->Execute(request,"owned-probe-user",owner_process,L"Default");
    Log("SecureTouchBackend reply="+reply);
    const auto parsed=nlohmann::json::parse(reply);
    last_error=parsed.at("win32_error").get<uint32_t>();
    return parsed.at("ok").get<bool>();
  }
  bool Available() {
    if(!secure)return ordinary->Available();
    crossdesk::SecureTouchRequest request{};request.operation="query";request.owner="owned-probe#1";
    return Execute(request);
  }
  bool Apply(const crossdesk::TouchFrame& frame,const crossdesk::TouchGeometry& geometry) {
    if(!secure)return ordinary->Apply("owned-probe#1",frame,geometry);
    crossdesk::SecureTouchRequest request{};request.operation="frame";request.owner="owned-probe#1";
    request.frame=frame;request.geometry=geometry;return Execute(request);
  }
  uint32_t LastErrorCode() {return secure?last_error:ordinary->LastErrorCode();}
};
static int Injector(bool secure,int hook_mode,bool stamp_marker,bool cover_mode) {
  std::wstring mapping=L"Local\\CrossDeskOwnedTouch_"+std::to_wstring(GetCurrentProcessId());
  HANDLE map=CreateFileMappingW(INVALID_HANDLE_VALUE,nullptr,PAGE_READWRITE,0,sizeof(Shared),mapping.c_str());
  if(!map){Log("ERROR CreateFileMapping="+std::to_string(GetLastError()));return 20;}
  shared=static_cast<Shared*>(MapViewOfFile(map,FILE_MAP_ALL_ACCESS,0,0,sizeof(Shared)));
  if(!shared){CloseHandle(map);return 21;}
  ZeroMemory(shared,sizeof(*shared));shared->hook_mode=hook_mode;shared->stamp_marker=stamp_marker;shared->cover_mode=cover_mode;
  wchar_t executable[MAX_PATH]{};GetModuleFileNameW(nullptr,executable,MAX_PATH);
  std::wstring command=L"\""+std::wstring(executable)+L"\" --receiver \""+mapping+L"\"";
  STARTUPINFOW startup{};startup.cb=sizeof(startup);PROCESS_INFORMATION child{};
  if(!CreateProcessW(executable,command.data(),nullptr,nullptr,TRUE,0,nullptr,nullptr,&startup,&child)) {
    Log("ERROR CreateProcess="+std::to_string(GetLastError()));UnmapViewOfFile(shared);CloseHandle(map);return 22;
  }
  CloseHandle(child.hThread);
  for(int i=0;i<500 && !shared->ready && WaitForSingleObject(child.hProcess,0)==WAIT_TIMEOUT;++i)Sleep(10);
  Log("injector pid="+std::to_string(GetCurrentProcessId())+" receiver pid="+std::to_string(child.dwProcessId)+" ready="+std::to_string(shared->ready));
  bool click_ok=false,drag_ok=false,api_ok=true;
  if(shared->ready && !shared->lost && GatePoint(shared->button_point,"preflight")) {
    DEVMODEW mode{};mode.dmSize=sizeof(mode);
    bool mode_ok=EnumDisplaySettingsW(nullptr,ENUM_CURRENT_SETTINGS,&mode)!=FALSE;
    crossdesk::TouchGeometry geometry{0,0,0,GetSystemMetrics(SM_CXSCREEN),GetSystemMetrics(SM_CYSCREEN)};
    if(mode_ok) {geometry.left=mode.dmPosition.x;geometry.top=mode.dmPosition.y;geometry.width=int(mode.dmPelsWidth);geometry.height=int(mode.dmPelsHeight);}
    Log("geometry source="+std::string(mode_ok?"EnumDisplaySettings":"primary GetSystemMetrics")+" left="+std::to_string(geometry.left)+" top="+std::to_string(geometry.top)+" width="+std::to_string(geometry.width)+" height="+std::to_string(geometry.height));
    {
      BackendAdapter backend(secure);
      api_ok=backend.Available();Log("production Available="+std::to_string(api_ok)+" error="+std::to_string(backend.LastErrorCode()));
      uint32_t seq=0;
      auto apply=[&](POINT point,crossdesk::TouchPhase phase) {
        if(!GatePoint(point,"before-Apply"))return false;
        crossdesk::TouchFrame frame{++seq,0,false,{{0,Normalize(point.x,geometry.left,geometry.width),Normalize(point.y,geometry.top,geometry.height),phase}}};
        bool ok=backend.Apply(frame,geometry);
        Log("Apply seq="+std::to_string(seq)+" phase="+std::to_string(int(phase))+" result="+std::to_string(ok)+" error="+std::to_string(backend.LastErrorCode()));
        return ok;
      };
      LONG commands_before=shared->commands;
      if(api_ok)api_ok=apply(shared->button_point,crossdesk::TouchPhase::down);
      Sleep(85);
      if(api_ok)api_ok=apply(shared->button_point,crossdesk::TouchPhase::up);
      Sleep(220);
      click_ok=shared->commands>commands_before;
      Log("BUTTON_RESULT api_ok="+std::to_string(api_ok)+" BN_CLICKED_delta="+std::to_string(shared->commands-commands_before));
      RECT before{};GetWindowRect(shared->window,&before);
      POINT start=shared->caption_point;
      if(api_ok)api_ok=apply(start,crossdesk::TouchPhase::down);
      Sleep(35);
      POINT finish=start;
      for(int i=1;i<=7 && api_ok;++i) {
        finish={start.x+i*6,start.y+i*3};
        api_ok=apply(finish,crossdesk::TouchPhase::update);Sleep(25);
      }
      if(api_ok)api_ok=apply(finish,crossdesk::TouchPhase::up);
      Sleep(180);
      RECT after{};GetWindowRect(shared->window,&after);
      drag_ok=after.left!=before.left || after.top!=before.top;
      Log("DRAG_RESULT api_ok="+std::to_string(api_ok)+" before="+std::to_string(before.left)+","+std::to_string(before.top)+" after="+std::to_string(after.left)+","+std::to_string(after.top)+" dx="+std::to_string(after.left-before.left)+" dy="+std::to_string(after.top-before.top));
      // No explicit CancelAll on success: UP emptied state. On failure the
      // production automatic cancel/destructor are guarded by native-call seam.
      Log("backend destructor begins; receiver kept alive");
    }
    Log("backend destructor complete");
  } else { api_ok=false;Log("SKIP injection: initial owned foreground gate failed; no activation retry"); }
  InterlockedExchange(&shared->armed,0); // backend/device gone before owned-window closure
  InterlockedExchange(&shared->close_allowed,1);
  if(shared->window)PostMessageW(shared->window,WM_NULL,0,0);
  DWORD waited=WaitForSingleObject(child.hProcess,3000);
  if(waited==WAIT_TIMEOUT) {Log("receiver timeout; terminate only owned receiver process");TerminateProcess(child.hProcess,30);WaitForSingleObject(child.hProcess,1000);}
  DWORD child_exit=0;GetExitCodeProcess(child.hProcess,&child_exit);CloseHandle(child.hProcess);
  Log("SUMMARY api_ok="+std::to_string(api_ok)+" click="+std::to_string(click_ok)+" drag="+std::to_string(drag_ok)+" foreground_lost="+std::to_string(shared->lost)+" native_calls="+std::to_string(native_calls.load())+" blocked_calls="+std::to_string(blocked_calls.load())+" devices_created="+std::to_string(devices_created.load())+" devices_destroyed="+std::to_string(devices_destroyed.load())+" receiver_exit="+std::to_string(child_exit));
  Log("COUNTERS pointer_down="+std::to_string(shared->pointer_down)+" pointer_up="+std::to_string(shared->pointer_up)+" nc_pointer_down="+std::to_string(shared->nc_pointer_down)+" nc_pointer_up="+std::to_string(shared->nc_pointer_up)+" WM_TOUCH="+std::to_string(shared->touch)+" mouse_down="+std::to_string(shared->mouse_down)+" mouse_up="+std::to_string(shared->mouse_up)+" nc_mouse_down="+std::to_string(shared->nc_mouse_down)+" nc_mouse_up="+std::to_string(shared->nc_mouse_up)+" BN_CLICKED="+std::to_string(shared->commands)+" WM_MOVING="+std::to_string(shared->moving)+" WM_MOVE="+std::to_string(shared->move)+" enter_move="+std::to_string(shared->enter_move)+" exit_move="+std::to_string(shared->exit_move)+" ll_seen="+std::to_string(shared->ll_seen)+" ll_dropped="+std::to_string(shared->ll_dropped)+" cover_pointer_down="+std::to_string(shared->cover_pointer_down)+" cover_pointer_up="+std::to_string(shared->cover_pointer_up)+" cover_touch="+std::to_string(shared->cover_touch));
  bool success=api_ok&&click_ok&&drag_ok&&!shared->lost&&!blocked&&child_exit==0&&devices_created==devices_destroyed;
  UnmapViewOfFile(shared);shared=nullptr;CloseHandle(map);return success?0:1;
}
int wmain(int argc,wchar_t** argv) {
  SetProcessDPIAware();
  if(argc==3 && std::wstring(argv[1])==L"--receiver")return Receiver(argv[2]);
  bool secure=false,stamp=false,cover=false;int hook_mode=0;
  for(int i=1;i<argc;++i) {
    std::wstring arg=argv[i];
    if(arg==L"--secure")secure=true;
    else if(arg==L"--hook-observe")hook_mode=1;
    else if(arg==L"--hook-drop")hook_mode=2;
    else if(arg==L"--hook-touch-candidate")hook_mode=3;
    else if(arg==L"--stamp-marker")stamp=true;
    else if(arg==L"--cover")cover=true;
  }
  Log("AUTHORIZED owned-window real-touch probe; separate receiver; unchanged production minimal flags; backend="+
      std::string(secure?"SecureTouchBackend direct same-user, no broker/service":"WindowsTouchInput")+
      " hook_mode="+std::to_string(hook_mode)+" stamp_marker="+std::to_string(stamp)+" cover="+std::to_string(cover));
  return Injector(secure,hook_mode,stamp,cover);
}
