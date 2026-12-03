#pragma once

#include <chrono>
#include <condition_variable>
#include <functional>
#include <memory>
#include <mutex>
#include <thread>

#include "runtime/network_monitor_policy.h"

namespace crossdesk {

// A source reports coarse OS interface/address changes. Stop() must prevent
// future calls and wait for any in-flight source callback before returning.
class NetworkChangeSource {
 public:
  using Notification = std::function<void()>;
  virtual ~NetworkChangeSource() = default;
  virtual bool Start(Notification notification) = 0;
  virtual void Stop() = 0;
};

// Stoppable, quiet-period debouncer. The consumer callback runs on the
// monitor's worker thread, never inside an OS notification callback. It should
// only enqueue work; it must not call Stop() or destroy this monitor.
class NetworkMonitor final {
 public:
  using Callback = std::function<void()>;
  using Duration = std::chrono::steady_clock::duration;

  NetworkMonitor(std::unique_ptr<NetworkChangeSource> source, Callback callback,
                 Duration debounce = std::chrono::milliseconds(250));
  ~NetworkMonitor();
  NetworkMonitor(const NetworkMonitor&) = delete;
  NetworkMonitor& operator=(const NetworkMonitor&) = delete;

  // Idempotent. Returns false if the source cannot be registered or the worker
  // cannot be started. A failed start is safe to retry.
  bool Start();
  // Idempotent; unregisters OS callbacks before joining the debounce worker.
  void Stop();

 private:
  void OnChange();
  void Run();

  std::unique_ptr<NetworkChangeSource> source_;
  Callback callback_;
  const Duration debounce_;

  std::mutex lifecycle_mutex_;
  std::mutex mutex_;
  std::condition_variable changed_;
  gui_detail::NetworkChangeDebounce pending_;
  std::thread worker_;
  bool started_ = false;
  bool accepting_ = false;
  bool stopping_ = false;
};

// Windows desktop uses interface/address change notifications; Linux desktop
// uses rtnetlink link/address/route notifications. Unsupported platforms return
// an unavailable source rather than pretending to observe OS changes.
std::unique_ptr<NetworkChangeSource> CreatePlatformNetworkChangeSource();

}  // namespace crossdesk
