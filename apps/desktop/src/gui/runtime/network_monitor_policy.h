#pragma once

#include <chrono>
#include <cstdint>

namespace crossdesk::gui_detail {

// Coalesces interface/address notifications by extending the quiet-period
// deadline on every event. This policy is platform-neutral and deterministic.
struct NetworkChangeDebounce {
  using Clock = std::chrono::steady_clock;
  Clock::time_point deadline{};
  std::uint64_t revision = 0;
  bool pending = false;
};

inline void ScheduleNetworkChange(NetworkChangeDebounce* state,
                                 NetworkChangeDebounce::Clock::time_point now,
                                 NetworkChangeDebounce::Clock::duration delay) {
  if (!state) return;
  state->pending = true;
  state->deadline = now + delay;
  ++state->revision;
}

inline bool NetworkChangeDebounceDue(
    const NetworkChangeDebounce& state,
    NetworkChangeDebounce::Clock::time_point now) {
  return state.pending && now >= state.deadline;
}

inline void ClearNetworkChange(NetworkChangeDebounce* state) {
  if (!state) return;
  state->pending = false;
  ++state->revision;
}

}  // namespace crossdesk::gui_detail
