#include "../src/gui/runtime/network_monitor.h"

#include <cassert>
#include <chrono>
#include <condition_variable>
#include <iostream>
#include <memory>
#include <mutex>
#include <thread>
#include <utility>

namespace {

using namespace std::chrono_literals;

class FakeSource final : public crossdesk::NetworkChangeSource {
 public:
  bool Start(Notification notification) override {
    std::lock_guard lock(mutex_);
    if (started_) return true;
    if (fail_start_) return false;
    notification_ = std::move(notification);
    started_ = true;
    ++start_count_;
    return true;
  }

  void Stop() override {
    std::lock_guard lock(mutex_);
    if (!started_) return;
    started_ = false;
    notification_ = {};
    ++stop_count_;
  }

  void Emit() {
    Notification notification;
    {
      std::lock_guard lock(mutex_);
      if (!started_) return;
      notification = notification_;
    }
    if (notification) notification();
  }

  void SetFailStart(bool fail) {
    std::lock_guard lock(mutex_);
    fail_start_ = fail;
  }

  int start_count() const {
    std::lock_guard lock(mutex_);
    return start_count_;
  }
  int stop_count() const {
    std::lock_guard lock(mutex_);
    return stop_count_;
  }
  bool started() const {
    std::lock_guard lock(mutex_);
    return started_;
  }

 private:
  mutable std::mutex mutex_;
  Notification notification_;
  int start_count_ = 0;
  int stop_count_ = 0;
  bool fail_start_ = false;
  bool started_ = false;
};

bool WaitFor(std::condition_variable& ready, std::unique_lock<std::mutex>& lock,
             const std::function<bool()>& predicate) {
  return ready.wait_for(lock, 2s, predicate);
}

void TestDebouncesBurstsAndStops() {
  auto source = std::make_unique<FakeSource>();
  auto* source_ptr = source.get();
  std::mutex mutex;
  std::condition_variable ready;
  int notifications = 0;
  crossdesk::NetworkMonitor monitor(
      std::move(source), [&] {
        {
          std::lock_guard lock(mutex);
          ++notifications;
        }
        ready.notify_all();
      }, 300ms);

  assert(monitor.Start());
  assert(monitor.Start());
  assert(source_ptr->start_count() == 1);
  source_ptr->Emit();
  std::this_thread::sleep_for(50ms);
  source_ptr->Emit();
  std::this_thread::sleep_for(50ms);
  source_ptr->Emit();

  {
    std::unique_lock lock(mutex);
    assert(WaitFor(ready, lock, [&] { return notifications == 1; }));
    assert(notifications == 1);
  }
  std::this_thread::sleep_for(100ms);
  {
    std::lock_guard lock(mutex);
    assert(notifications == 1);
  }

  monitor.Stop();
  monitor.Stop();
  assert(!source_ptr->started());
  assert(source_ptr->stop_count() == 1);
  source_ptr->Emit();
  std::this_thread::sleep_for(100ms);
  {
    std::lock_guard lock(mutex);
    assert(notifications == 1);
  }

  assert(monitor.Start());
  assert(source_ptr->start_count() == 2);
  source_ptr->Emit();
  {
    std::unique_lock lock(mutex);
    assert(WaitFor(ready, lock, [&] { return notifications == 2; }));
  }
  monitor.Stop();
}

void TestStopCancelsPendingNotification() {
  auto source = std::make_unique<FakeSource>();
  auto* source_ptr = source.get();
  int notifications = 0;
  std::mutex mutex;
  crossdesk::NetworkMonitor monitor(std::move(source), [&] {
    std::lock_guard lock(mutex);
    ++notifications;
  }, 500ms);
  assert(monitor.Start());
  source_ptr->Emit();
  monitor.Stop();
  std::this_thread::sleep_for(550ms);
  std::lock_guard lock(mutex);
  assert(notifications == 0);
}

void TestFailedStartCanRetry() {
  auto source = std::make_unique<FakeSource>();
  auto* source_ptr = source.get();
  source_ptr->SetFailStart(true);
  crossdesk::NetworkMonitor monitor(std::move(source), [] {}, 1ms);
  assert(!monitor.Start());
  assert(!monitor.Start());
  source_ptr->SetFailStart(false);
  assert(monitor.Start());
  monitor.Stop();
  assert(source_ptr->start_count() == 1);
}

void TestStopWaitsForConsumerCallback() {
  auto source = std::make_unique<FakeSource>();
  auto* source_ptr = source.get();
  std::mutex mutex;
  std::condition_variable ready;
  bool callback_entered = false;
  bool release_callback = false;
  bool stop_returned = false;
  crossdesk::NetworkMonitor monitor(
      std::move(source), [&] {
        std::unique_lock lock(mutex);
        callback_entered = true;
        ready.notify_all();
        ready.wait(lock, [&] { return release_callback; });
      }, 1ms);
  assert(monitor.Start());
  source_ptr->Emit();
  {
    std::unique_lock lock(mutex);
    assert(WaitFor(ready, lock, [&] { return callback_entered; }));
  }
  std::thread stopper([&] {
    monitor.Stop();
    {
      std::lock_guard lock(mutex);
      stop_returned = true;
    }
    ready.notify_all();
  });
  std::this_thread::sleep_for(30ms);
  {
    std::lock_guard lock(mutex);
    assert(!stop_returned);
    release_callback = true;
  }
  ready.notify_all();
  stopper.join();
  std::lock_guard lock(mutex);
  assert(stop_returned);
}

void TestPlatformSourceCanRegisterAndUnregister() {
#if defined(_WIN32) || (defined(__linux__) && !defined(__ANDROID__) && !defined(__OHOS__))
  auto source = crossdesk::CreatePlatformNetworkChangeSource();
  assert(source);
  assert(source->Start([] {}));
  source->Stop();
#endif
}

}  // namespace

int main() {
  TestDebouncesBurstsAndStops();
  TestStopCancelsPendingNotification();
  TestFailedStartCanRetry();
  TestStopWaitsForConsumerCallback();
  TestPlatformSourceCanRegisterAndUnregister();
  std::cout << "network monitor lifecycle tests passed\n";
}
