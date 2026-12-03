#pragma once
#include <Windows.h>
#include <chrono>
#include <condition_variable>
#include <future>
#include <memory>
#include <mutex>
#include <queue>
#include <thread>
#include "interactive_desktop.h"
#include "secure_touch_protocol.h"

namespace crossdesk {
// Pure packet adapter, also exercised by harmless mock tests. Synthetic pointer
// coordinates are relative to the virtual-screen origin (not screen coordinates).
inline std::vector<POINTER_TYPE_INFO> BuildSecureTouchPackets(
    const std::vector<TouchPoint>& points, int origin_x, int origin_y) {
  std::vector<POINTER_TYPE_INFO> packets;
  for (const auto& p : points) {
    POINTER_TYPE_INFO packet{};
    packet.type = PT_TOUCH;
    auto& info = packet.touchInfo.pointerInfo;
    info.pointerType = PT_TOUCH;
    info.pointerId = UINT32(p.id + 1);
    info.ptPixelLocation = {p.x - origin_x, p.y - origin_y};
    info.pointerFlags = p.phase == TouchPhase::down ?
        POINTER_FLAG_DOWN | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT :
        p.phase == TouchPhase::up ? POINTER_FLAG_UP | (p.canceled ? POINTER_FLAG_CANCELED : 0) :
        POINTER_FLAG_UPDATE | POINTER_FLAG_INRANGE | POINTER_FLAG_INCONTACT;
    packets.push_back(packet);
  }
  return packets;
}
// One worker owns desktop binding, synthetic device and ordered lifecycle. No
// fallback to mouse, drivers, token changes, or attempts to bypass Win32 denial.
class SecureTouchBackend {
 public:
  SecureTouchBackend() : worker_([this] { Run(); }) {}
  ~SecureTouchBackend() {
    { std::lock_guard lock(mutex_); stopping_ = true; }
    wake_.notify_one(); worker_.join();
  }
  std::string Execute(SecureTouchRequest request, std::string identity,
                      std::shared_ptr<void> process, std::wstring expected_desktop) {
    return Call([this, request, identity, process, expected_desktop] {
      const std::string owner = identity + ":" + request.owner;
      if (request.operation == "frame" && request.frame.cancel) {
        std::vector<std::vector<TouchPoint>> frames;
        const auto result = state_.Prepare(owner, request.frame, request.geometry, frames);
        if (result != RemoteTouchState::Result::ready) {
          SetLastError(result == RemoteTouchState::Result::busy ? ERROR_BUSY : ERROR_INVALID_DATA);
          return Reply(false, result == RemoteTouchState::Result::stale ? "stale_touch_sequence" : "touch_owner_busy");
        }
        if (state_.Owner() == owner && !Reset()) return Reply(false, "touch_cancel_failed");
        state_.Commit(owner, request.frame, {}, request.geometry);
        return Reply(true);
      }
      if (request.operation == "release") {
        if (state_.Owner() == owner && !Reset())
          return Reply(false, "touch_cancel_pending");
        state_.Forget(owner);
        return Reply(true);
      }
      if (!Bind(expected_desktop)) return Reply(false, "touch_desktop_unavailable");
      if (request.operation == "query") {
        if (!Initialize()) return Reply(false, "touch_backend_unavailable");
        return Reply(true);
      }
      if (!Initialize()) return Reply(false, "touch_backend_unavailable");
      std::vector<std::vector<TouchPoint>> frames;
      const auto result = state_.Prepare(owner, request.frame, request.geometry, frames);
      if (result == RemoteTouchState::Result::stale) { SetLastError(ERROR_INVALID_DATA); return Reply(false, "stale_touch_sequence"); }
      if (result == RemoteTouchState::Result::busy) { SetLastError(ERROR_BUSY); return Reply(false, "touch_owner_busy"); }
      if (result != RemoteTouchState::Result::ready) {
        if (state_.Owner() == owner) Reset();
        return Reply(false, "invalid_touch_lifecycle");
      }
      for (const auto& points : frames) {
        if (!Inject(points)) {
          // Reset may invoke cancellation, DestroySyntheticPointerDevice and
          // CloseHandle. Preserve the original denial, not cleanup's last error.
          const DWORD error = GetLastError();
          Reset();
          SetLastError(error);
          return Reply(false, "touch_injection_failed");
        }
        state_.CommitIntermediate(owner, points, request.geometry);
      }
      state_.Commit(owner, request.frame, frames.back(), request.geometry);
      owner_process_ = process;
      return Reply(true);
    });
  }
 private:
  using Clock = std::chrono::steady_clock;
  using Create = HSYNTHETICPOINTERDEVICE (WINAPI*)(POINTER_INPUT_TYPE,ULONG,POINTER_FEEDBACK_MODE);
  using InjectFunction = BOOL (WINAPI*)(HSYNTHETICPOINTERDEVICE,const POINTER_TYPE_INFO*,UINT32);
  using Destroy = void (WINAPI*)(HSYNTHETICPOINTERDEVICE);
  std::string Reply(bool ok, const char* error = "") {
    return nlohmann::json{{"ok",ok},{"touch",ok},{"error",error},{"win32_error",ok ? 0 : GetLastError()}}.dump();
  }
  bool Bind(const std::wstring& expected) {
    if (desktop_ && (!desktop_->IsInputDesktop() || !desktop_->IsReceivingInput() ||
        (!expected.empty() && _wcsicmp(desktop_->name().c_str(), expected.c_str())))) {
      Reset(); desktop_.reset();
      // Do not carry a pre-transition frame into a new desktop.
      SetLastError(ERROR_RETRY); return false;
    }
    if (!desktop_) {
      desktop_ = std::make_unique<ScopedInteractiveDesktop>();
      // Never open a caller-selected fallback desktop; bind only actual input.
      if (!desktop_->Bind(L"") || !desktop_->IsInputDesktop() || !desktop_->IsReceivingInput() ||
          (!expected.empty() && _wcsicmp(desktop_->name().c_str(),expected.c_str()))) {
        desktop_.reset(); SetLastError(ERROR_ACCESS_DENIED); return false;
      }
    }
    return true;
  }
  bool Initialize() {
    if (device_) return true;
    const auto user32 = GetModuleHandleW(L"user32.dll");
    const auto create = reinterpret_cast<Create>(GetProcAddress(user32,"CreateSyntheticPointerDevice"));
    inject_ = reinterpret_cast<InjectFunction>(GetProcAddress(user32,"InjectSyntheticPointerInput"));
    destroy_ = reinterpret_cast<Destroy>(GetProcAddress(user32,"DestroySyntheticPointerDevice"));
    if (!create || !inject_ || !destroy_) { SetLastError(ERROR_NOT_SUPPORTED); return false; }
    device_ = create(PT_TOUCH,10,POINTER_FEEDBACK_NONE);
    return device_ != nullptr;
  }
  bool Inject(const std::vector<TouchPoint>& points) {
    if (points.empty()) return true;
    if (!desktop_ || !desktop_->IsInputDesktop() || !desktop_->IsReceivingInput()) {
      SetLastError(ERROR_REQUIRES_INTERACTIVE_WINDOWSTATION);
      return false;
    }
    const auto packets = BuildSecureTouchPackets(points,
        GetSystemMetrics(SM_XVIRTUALSCREEN), GetSystemMetrics(SM_YVIRTUALSCREEN));
    for (int attempt = 0; attempt < 4; ++attempt) {
      if (inject_(device_,packets.data(),UINT32(packets.size()))) return true;
      if (GetLastError() != ERROR_NOT_READY) return false;
      std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return false;
  }
  bool Reset() {
    const bool canceled = !state_.Active() ||
        (desktop_ && desktop_->IsInputDesktop() && Inject(state_.CancelFrame()));
    // Destroying the device is the final OS-side cleanup when explicit UP is
    // impossible after a desktop/process transition. Never keep stale contacts
    // alive or let a new owner inherit them.
    if (device_ && destroy_) destroy_(device_);
    device_ = nullptr;
    state_.CancelCommitted();
    owner_process_.reset();
    return canceled;
  }
  template<typename F> std::string Call(F operation) {
    std::packaged_task<std::string()> task(std::move(operation)); auto result = task.get_future();
    { std::lock_guard lock(mutex_); if (stopping_) return Reply(false,"touch_shutting_down"); tasks_.push(std::move(task)); }
    wake_.notify_one(); return result.get();
  }
  void Run() {
    std::unique_lock lock(mutex_);
    while (!stopping_) {
      wake_.wait_for(lock,std::chrono::milliseconds(50),[this] { return stopping_ || !tasks_.empty(); });
      if (stopping_) break;
      while (!tasks_.empty()) { auto task = std::move(tasks_.front()); tasks_.pop(); lock.unlock(); task(); lock.lock(); }
      lock.unlock();
      if (state_.Active()) {
        if (!owner_process_ || WaitForSingleObject(owner_process_.get(),0) != WAIT_TIMEOUT ||
            state_.TimedOut() || !Inject(state_.Heartbeat())) Reset();
      }
      lock.lock();
    }
    lock.unlock(); Reset(); desktop_.reset();
  }
  RemoteTouchState state_;
  std::unique_ptr<ScopedInteractiveDesktop> desktop_;
  std::shared_ptr<void> owner_process_;
  HSYNTHETICPOINTERDEVICE device_ = nullptr;
  InjectFunction inject_ = nullptr; Destroy destroy_ = nullptr;
  std::mutex mutex_; std::condition_variable wake_;
  std::queue<std::packaged_task<std::string()>> tasks_;
  bool stopping_ = false; std::thread worker_;
};
} // namespace crossdesk
