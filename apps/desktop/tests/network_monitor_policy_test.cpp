#include "../src/gui/runtime/network_monitor_policy.h"

#include <cassert>
#include <chrono>
#include <iostream>

int main() {
  using namespace std::chrono_literals;
  using crossdesk::gui_detail::ClearNetworkChange;
  using crossdesk::gui_detail::NetworkChangeDebounce;
  using crossdesk::gui_detail::NetworkChangeDebounceDue;
  using crossdesk::gui_detail::ScheduleNetworkChange;

  const auto start = NetworkChangeDebounce::Clock::time_point{};
  NetworkChangeDebounce state;
  assert(!NetworkChangeDebounceDue(state, start));

  ScheduleNetworkChange(&state, start, 250ms);
  const auto first_revision = state.revision;
  assert(state.pending);
  assert(!NetworkChangeDebounceDue(state, start + 249ms));
  assert(NetworkChangeDebounceDue(state, start + 250ms));

  ScheduleNetworkChange(&state, start + 100ms, 250ms);
  assert(state.revision > first_revision);
  assert(!NetworkChangeDebounceDue(state, start + 250ms));
  assert(NetworkChangeDebounceDue(state, start + 350ms));

  ClearNetworkChange(&state);
  assert(!state.pending);
  assert(!NetworkChangeDebounceDue(state, start + 1s));
  ScheduleNetworkChange(&state, start + 2s, NetworkChangeDebounce::Clock::duration::zero());
  assert(NetworkChangeDebounceDue(state, start + 2s));

  std::cout << "network monitor debounce policy passed\n";
}
