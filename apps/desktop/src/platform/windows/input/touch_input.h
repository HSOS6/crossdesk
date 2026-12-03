#pragma once
#include <Windows.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <functional>
#include <future>
#include <mutex>
#include <queue>
#include <thread>
#include "gui/features/input/remote_touch_state.h"
#include "platform/windows/service/interactive_desktop.h"

namespace crossdesk {
inline std::vector<POINTER_TYPE_INFO> BuildTouchPackets(const std::vector<TouchPoint>& points, int origin_x = 0, int origin_y = 0) {
  std::vector<POINTER_TYPE_INFO> result;
  for (const auto& point : points) {
    POINTER_TYPE_INFO packet{}; packet.type = PT_TOUCH;
    auto& info = packet.touchInfo; info.pointerInfo.pointerType = PT_TOUCH;
    info.pointerInfo.pointerId = UINT32(point.id + 1);
    info.pointerInfo.ptPixelLocation = {point.x - origin_x, point.y - origin_y};
    if (point.phase == TouchPhase::down) info.pointerInfo.pointerFlags = POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT;
    else if (point.phase == TouchPhase::up) info.pointerInfo.pointerFlags = POINTER_FLAG_UP | (point.canceled ? POINTER_FLAG_CANCELED : 0);
    else info.pointerInfo.pointerFlags = POINTER_FLAG_UPDATE | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT;
    info.touchFlags = TOUCH_FLAG_NONE;
    result.push_back(packet);
  }
  return result;
}
// Dedicated thread: User32 touch device/frame state never migrates across threads.
// The service keyboard/mouse helper is not used as a touch privilege bypass.
class WindowsTouchInput {
 public:
  WindowsTouchInput() : worker_([this] { Run(); }) {}
  ~WindowsTouchInput() {
    { std::lock_guard lock(mutex_); stopping_ = true; }
    wake_.notify_one(); worker_.join();
  }
  bool Available() { return Call([this] { return BindAnd([this] { return Initialize(); }); }); }
  uint32_t LastErrorCode() { return last_error_.load(); }
  bool Apply(const std::string& id, const TouchFrame& frame, const TouchGeometry& geometry) {
    return Call([this, id, frame, geometry] {
      const std::string current_topology = Topology();
      if (state_.Active() && topology_ != current_topology) {
        // Windows cancels active synthetic contacts on WM_DISPLAYCHANGE.
        // Forget only after that observed system cancellation; reject this frame
        // so the controller starts a fresh gesture with current geometry.
        state_.CancelCommitted(); cleanup_pending_ = false; topology_ = current_topology; return false;
      }
      topology_ = current_topology;
      if (cleanup_pending_) { if (!Cancel()) return false; cleanup_pending_ = false; return false; }
      std::vector<std::vector<TouchPoint>> frames;
      const auto result = state_.Prepare(id, frame, geometry, frames);
      if (result == RemoteTouchState::Result::stale || result == RemoteTouchState::Result::busy) {
        last_error_ = result == RemoteTouchState::Result::stale ? ERROR_INVALID_DATA : ERROR_BUSY;
        return false; // A discarded frame is not OS acceptance.
      }
      if (result != RemoteTouchState::Result::ready) {
        if (state_.Owner() == id) Cancel();
        last_error_ = result == RemoteTouchState::Result::geometry_changed ? ERROR_RETRY : ERROR_INVALID_DATA;
        return false;
      }
      if (frame.cancel) {
        const bool success = state_.Owner().empty() || Cancel();
        if (success) state_.Commit(id, frame, {}, geometry);
        return success;
      }
      // Ignore a display/key-mode change until outstanding contacts are canceled.
      for (const auto& points : frames) {
        if (!Inject(points)) { const auto error=last_error_.load();Cancel();last_error_=error;return false; }
        state_.CommitIntermediate(id, points, geometry);
      }
      state_.Commit(id, frame, frames.back(), geometry);
      return true;
    });
  }
  bool Release(const std::string& id) {
    return Call([this,id] {
      if (!state_.Owner().empty() && state_.Owner() != id) { state_.Forget(id); return true; }
      if (!Cancel()) return false;
      state_.Forget(id); return true;
    });
  }
  bool CancelAll() { return Call([this] { return Cancel(); }); }
  void GeometryChanged(const TouchGeometry& geometry) {
    Call([this,geometry] { if (state_.Active() && !(state_.Geometry() == geometry)) return Cancel(); return true; });
  }
 private:
  using Clock = std::chrono::steady_clock;
  using Create = HSYNTHETICPOINTERDEVICE (WINAPI*)(POINTER_INPUT_TYPE,ULONG,POINTER_FEEDBACK_MODE);
  using InjectSynthetic = BOOL (WINAPI*)(HSYNTHETICPOINTERDEVICE,const POINTER_TYPE_INFO*,UINT32);
  using Destroy = void (WINAPI*)(HSYNTHETICPOINTERDEVICE);
  using InitLegacy = BOOL (WINAPI*)(UINT32,DWORD);
  using InjectLegacy = BOOL (WINAPI*)(UINT32,const POINTER_TOUCH_INFO*);
  bool Initialize() {
    if (initialized_) return true;
    const auto user32 = GetModuleHandleW(L"user32.dll");
    create_ = reinterpret_cast<Create>(GetProcAddress(user32,"CreateSyntheticPointerDevice"));
    inject_ = reinterpret_cast<InjectSynthetic>(GetProcAddress(user32,"InjectSyntheticPointerInput"));
    destroy_ = reinterpret_cast<Destroy>(GetProcAddress(user32,"DestroySyntheticPointerDevice"));
    if (create_ && inject_ && destroy_) {
      device_ = create_(PT_TOUCH,10,POINTER_FEEDBACK_NONE);
      // A permission/runtime failure is not a reason to change backend.
      initialized_ = device_ != nullptr;
      if(!initialized_)last_error_=GetLastError();
      return initialized_;
    }
    init_legacy_ = reinterpret_cast<InitLegacy>(GetProcAddress(user32,"InitializeTouchInjection"));
    inject_legacy_ = reinterpret_cast<InjectLegacy>(GetProcAddress(user32,"InjectTouchInput"));
    initialized_ = init_legacy_ && inject_legacy_ && init_legacy_(10,TOUCH_FEEDBACK_NONE);
    return initialized_;
  }
  template<typename F> bool BindAnd(F operation) {
    if (!IsCurrentSessionUserDesktopActive()) {last_error_=ERROR_REQUIRES_INTERACTIVE_WINDOWSTATION;return false;}
    ScopedInteractiveDesktop desktop;
    if (!desktop.Bind(L"") || !desktop.IsReceivingInput() || _wcsicmp(desktop.name().c_str(),L"Default")) {last_error_=GetLastError()?GetLastError():ERROR_ACCESS_DENIED;return false;}
    return operation();
  }
  bool Inject(const std::vector<TouchPoint>& points) {
    if (points.empty()) return true;
    return BindAnd([&] {
      if (!Initialize()) return false;
      // Synthetic API coordinates are relative to the virtual-screen origin;
      // legacy InjectTouchInput takes screen coordinates.
      auto packets = BuildTouchPackets(points, device_ ? GetSystemMetrics(SM_XVIRTUALSCREEN) : 0,
          device_ ? GetSystemMetrics(SM_YVIRTUALSCREEN) : 0);
      std::vector<POINTER_TOUCH_INFO> legacy;
      if (!device_) for (const auto& packet : packets) legacy.push_back(packet.touchInfo);
      for (int attempt = 0; attempt < 4; ++attempt) {
        SetLastError(ERROR_SUCCESS);
        const bool ok = device_ ? inject_(device_,packets.data(),UINT32(packets.size())) != FALSE
                                : inject_legacy_(UINT32(legacy.size()),legacy.data()) != FALSE;
        if (ok) {last_error_=0;return true;}
        last_error_=GetLastError();
        if (last_error_ != ERROR_NOT_READY) return false;
        // Preserve this exact full frame; no success-state advancement yet.
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
      }
      return false;
    });
  }
  bool Cancel() {
    if (!state_.Active()) return true;
    if (!Inject(state_.CancelFrame())) { cleanup_pending_ = true; return false; }
    state_.CancelCommitted(); cleanup_pending_ = false; return true;
  }
  template<typename F> bool Call(F task) {
    std::packaged_task<bool()> work(std::move(task)); auto done = work.get_future();
    { std::lock_guard lock(mutex_); if (stopping_) return false; tasks_.push(std::move(work)); }
    wake_.notify_one(); return done.get();
  }
  void Run() {
    std::unique_lock lock(mutex_);
    while (!stopping_) {
      wake_.wait_for(lock,std::chrono::milliseconds(50),[this] { return stopping_ || !tasks_.empty(); });
      if (stopping_) break;
      while (!tasks_.empty()) {
        auto task = std::move(tasks_.front());tasks_.pop();lock.unlock();task();lock.lock();
      }
      lock.unlock();
      if (state_.Active()) {
        const bool timed_out = state_.TimedOut();
        // Display changes cancel contacts in Windows; don't continue holding them
        // with new geometry, or accept new DOWN until cancellation succeeds.
        if (cleanup_pending_ || timed_out || topology_ != Topology() || !IsCurrentSessionUserDesktopActive()) Cancel();
        else if (!Inject(state_.Heartbeat())) Cancel();
      }
      lock.lock();
    }
    lock.unlock(); Cancel();
    if (device_ && destroy_) destroy_(device_);
  }
  static std::string Topology() {
    std::string result;
    DISPLAY_DEVICEW device{}; device.cb = sizeof(device);
    for (DWORD index = 0; EnumDisplayDevicesW(nullptr,index,&device,0); ++index) {
      DEVMODEW mode{}; mode.dmSize = sizeof(mode);
      if ((device.StateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) && EnumDisplaySettingsW(device.DeviceName,ENUM_CURRENT_SETTINGS,&mode))
        result += std::to_string(mode.dmPosition.x) + "," + std::to_string(mode.dmPosition.y) + "," +
            std::to_string(mode.dmPelsWidth) + "," + std::to_string(mode.dmPelsHeight) + "," + std::to_string(mode.dmDisplayOrientation) + ";";
      device = {}; device.cb = sizeof(device);
    }
    return result;
  }
  std::atomic<uint32_t> last_error_{0};
  std::string topology_;
  RemoteTouchState state_;
  std::mutex mutex_; std::condition_variable wake_;
  std::queue<std::packaged_task<bool()>> tasks_;
  bool stopping_ = false;
  bool initialized_ = false, cleanup_pending_ = false; HSYNTHETICPOINTERDEVICE device_ = nullptr;
  Create create_ = nullptr; InjectSynthetic inject_ = nullptr; Destroy destroy_ = nullptr;
  InitLegacy init_legacy_ = nullptr; InjectLegacy inject_legacy_ = nullptr;
  std::thread worker_;
};
} // namespace crossdesk
