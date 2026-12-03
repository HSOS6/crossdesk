#include "../src/gui/runtime/network_recovery_policy.h"

#include <cassert>

#ifdef NDEBUG
#error Tests require active assertions
#endif

int main() {
  using crossdesk::gui_detail::IsNetworkRecoveryEventFresh;
  using crossdesk::gui_detail::NetworkRecoverySignalState;
  using crossdesk::gui_detail::ShouldReconnectSignalAfterNetworkChange;

  assert(!IsNetworkRecoveryEventFresh(100, 0));
  assert(IsNetworkRecoveryEventFresh(100, 100));
  assert(IsNetworkRecoveryEventFresh(10100, 100));
  assert(!IsNetworkRecoveryEventFresh(10101, 100));
  assert(!IsNetworkRecoveryEventFresh(99, 100));

  // A coarse OS event alone cannot interrupt a healthy connected signal.
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::connected, true, false));
  // Recovery is gated on a previously authenticated connection and MiniRTC's
  // own reconnecting transition; fresh startup and auth failures are excluded.
  assert(ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::reconnecting, true, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      false, NetworkRecoverySignalState::reconnecting, true, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::connecting, true, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::failed, true, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::closed, true, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::reconnecting, false, false));
  assert(!ShouldReconnectSignalAfterNetworkChange(
      true, NetworkRecoverySignalState::reconnecting, true, true));
}
