#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <mutex>

namespace crossdesk::gui_detail {

// Thread-safe bounded retry policy shared by signaling callbacks and the UI.
class ReconnectPolicy {
 public:
  using Clock = std::chrono::steady_clock;
  enum class Result { Retry, SlowRetry, Expired, Stop };

  explicit ReconnectPolicy(std::chrono::seconds lifetime = std::chrono::minutes(5))
      : lifetime_(lifetime) {}
  ReconnectPolicy(const ReconnectPolicy&) = delete;
  ReconnectPolicy& operator=(const ReconnectPolicy&) = delete;

  void Begin(Clock::time_point now, std::chrono::seconds retry_after = {}) {
    std::lock_guard lock(mutex_);
    started_ = now;
    next_ = now + std::max(retry_after, std::chrono::seconds::zero());
    attempts_ = 0;
    active_ = true;
  }
  void Stop() {
    std::lock_guard lock(mutex_);
    active_ = false;
  }
  // Explicit user retry after the slow-retry phase keeps the original lifetime
  // deadline bounded, but starts a fresh burst after credentials/network change.
  bool RestartBurst(Clock::time_point now, std::chrono::seconds retry_after = {}) {
    std::lock_guard lock(mutex_);
    if (!active_ || now >= DeadlineUnlocked()) return false;
    attempts_ = 0;
    next_ = now + std::max(retry_after, std::chrono::seconds::zero());
    return true;
  }
  bool active() const {
    std::lock_guard lock(mutex_);
    return active_;
  }
  unsigned attempts() const {
    std::lock_guard lock(mutex_);
    return attempts_;
  }
  Clock::time_point deadline() const {
    std::lock_guard lock(mutex_);
    return DeadlineUnlocked();
  }
  Clock::time_point next_attempt() const {
    std::lock_guard lock(mutex_);
    return next_;
  }
  void DeferUntil(Clock::time_point when) {
    std::lock_guard lock(mutex_);
    next_ = std::max(next_, when);
  }

  template <class Jitter>
  Result Poll(Clock::time_point now, Jitter&& jitter) {
    std::lock_guard lock(mutex_);
    if (!active_) return Result::Stop;
    if (now >= DeadlineUnlocked()) { active_ = false; return Result::Expired; }
    if (now < next_) return Result::Stop;
    constexpr std::array<int, 5> delays{1, 2, 4, 8, 15};
    const bool slow = attempts_ >= delays.size();
    const auto base = slow ? std::chrono::seconds(30)
                           : std::chrono::seconds(delays[attempts_]);
    ++attempts_;
    const auto offset = std::clamp(std::chrono::seconds(jitter()),
                                   std::chrono::seconds::zero(),
                                   std::chrono::seconds(3));
    next_ = now + base + offset;
    return slow ? Result::SlowRetry : Result::Retry;
  }

 private:
  Clock::time_point DeadlineUnlocked() const { return started_ + lifetime_; }
  mutable std::mutex mutex_;
  Clock::time_point started_{};
  Clock::time_point next_{};
  std::chrono::seconds lifetime_;
  unsigned attempts_ = 0;
  bool active_ = false;
};

}  // namespace crossdesk::gui_detail
