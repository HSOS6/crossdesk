#include "../src/gui/runtime/reconnect_policy.h"

#include <cassert>
#include <chrono>
#include <iostream>
#include <thread>
#include <vector>

using namespace std::chrono_literals;
using crossdesk::gui_detail::ReconnectPolicy;

int main() {
  using Clock = ReconnectPolicy::Clock;
  const auto zero = Clock::time_point{};
  ReconnectPolicy policy(120s);
  policy.Begin(zero, 7s);
  assert(policy.Poll(zero, [] { return 0; }) == ReconnectPolicy::Result::Stop);
  assert(policy.next_attempt() == zero + 7s);  // server Retry-After is authoritative
  auto now = zero + 7s;
  const int expected[] = {1, 2, 4, 8, 15};
  for (int delay : expected) {
    assert(policy.Poll(now, [] { return 0; }) == ReconnectPolicy::Result::Retry);
    now += delay * 1s;
  }
  assert(policy.attempts() == 5);
  assert(policy.Poll(now, [] { return 0; }) == ReconnectPolicy::Result::SlowRetry);
  assert(policy.next_attempt() == now + 30s);
  policy.Stop();
  assert(policy.Poll(now + 30s, [] { return 0; }) == ReconnectPolicy::Result::Stop);
  policy.Begin(zero, 0s);
  assert(policy.Poll(zero + 120s, [] { return 0; }) == ReconnectPolicy::Result::Expired);
  assert(!policy.active());

  // The application observes expiry once, closes only the peer, and retains
  // the policy's closed state so later UI ticks cannot issue another close.
  bool peer_closed = false;
  bool session_retained = true;
  if (policy.Poll(zero + 121s, [] { return 0; }) == ReconnectPolicy::Result::Expired)
    peer_closed = true;
  assert(!peer_closed && session_retained);
  policy.Begin(zero, 45s);
  policy.DeferUntil(zero + 60s);
  assert(policy.Poll(zero + 45s, [] { return 0; }) == ReconnectPolicy::Result::Stop);
  assert(policy.Poll(zero + 60s, [] { return 0; }) == ReconnectPolicy::Result::Retry);
  ReconnectPolicy jittered;
  jittered.Begin(zero);
  assert(jittered.Poll(zero, [] { return 1; }) == ReconnectPolicy::Result::Retry);
  assert(jittered.next_attempt() == zero + 2s);
  // Exercise the callback/UI shared policy methods concurrently. The policy
  // serializes transitions internally; this smoke test is TSAN-friendly.
  ReconnectPolicy concurrent;
  concurrent.Begin(zero);
  std::vector<std::thread> workers;
  workers.emplace_back([&] {
    for (int i = 0; i < 20000; ++i) {
      concurrent.Begin(zero + std::chrono::milliseconds(i));
      if ((i % 3) == 0) concurrent.Stop();
    }
  });
  workers.emplace_back([&] {
    for (int i = 0; i < 20000; ++i) {
      (void)concurrent.Poll(zero + std::chrono::seconds(i), [] { return 0; });
      (void)concurrent.attempts();
      (void)concurrent.active();
    }
  });
  for (auto& worker : workers) worker.join();
  std::cout << "bounded reconnect policy passed\n";
}
