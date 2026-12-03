#pragma once

#include <cstdint>

namespace crossdesk::gui_detail {

constexpr int64_t kNetworkRecoveryObservationWindowMs = 10'000;

inline bool IsNetworkRecoveryEventFresh(int64_t now_ms, int64_t changed_at_ms) {
  return changed_at_ms > 0 && now_ms >= changed_at_ms &&
         now_ms - changed_at_ms <= kNetworkRecoveryObservationWindowMs;
}

enum class NetworkRecoverySignalState {
  connecting,
  connected,
  reconnecting,
  failed,
  closed,
};

// A coarse OS network change is not evidence that a healthy media or signaling
// session should be interrupted. Permit a signal reconnect only after this
// runtime has observed signaling online and MiniRTC now reports its own
// reconnecting state. Terminal/auth/configuration failures use existing paths.
inline bool ShouldReconnectSignalAfterNetworkChange(
    bool was_connected, NetworkRecoverySignalState status, bool has_peer,
    bool stopping) {
  return was_connected && has_peer && !stopping &&
         status == NetworkRecoverySignalState::reconnecting;
}

}  // namespace crossdesk::gui_detail
