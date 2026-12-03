#pragma once
#include <condition_variable>
#include <deque>
#include <functional>
#include <mutex>
#include <thread>

namespace crossdesk::quick_apps {
// One lazy worker per runtime. Work never runs under this queue mutex. Shutdown
// drops queued work and joins the active job before its runtime can be destroyed.
class Worker {
 public:
  Worker() = default;
  Worker(const Worker&) = delete;
  Worker& operator=(const Worker&) = delete;
  ~Worker() { Stop(); }
  bool Submit(std::function<void()> task) {
    std::lock_guard lock(mutex_);
    if (stopping_ || queue_.size() >= 8) return false;
    if (!thread_.joinable()) {
      try { thread_ = std::thread([this] { Run(); }); }
      catch (...) { return false; }
    }
    queue_.push_back(std::move(task)); ready_.notify_one(); return true;
  }
  void Stop() {
    { std::lock_guard lock(mutex_); stopping_ = true; queue_.clear(); }
    ready_.notify_all();
    if (thread_.joinable()) thread_.join();
  }
 private:
  void Run() {
    for (;;) {
      std::function<void()> task;
      {
        std::unique_lock lock(mutex_);
        ready_.wait(lock, [this] { return stopping_ || !queue_.empty(); });
        if (stopping_) return;
        task = std::move(queue_.front()); queue_.pop_front();
      }
      try { task(); } catch (...) { /* preserve worker after a failed provider */ }
    }
  }
  std::mutex mutex_;
  std::condition_variable ready_;
  std::deque<std::function<void()>> queue_;
  std::thread thread_;
  bool stopping_ = false;
};
} // namespace crossdesk::quick_apps
