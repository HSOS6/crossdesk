#pragma once

namespace crossdesk::gui_detail {

enum class PendingConnectionWork { None, InitialJoin, EstablishedReconnect };

// Initial authorization and recovery of an established session are distinct
// workflows. Prefer the initial Join handoff if both flags are momentarily set.
constexpr PendingConnectionWork SelectPendingConnectionWork(
    bool initial_join_pending, bool reconnect_pending) {
  if (initial_join_pending) return PendingConnectionWork::InitialJoin;
  if (reconnect_pending) return PendingConnectionWork::EstablishedReconnect;
  return PendingConnectionWork::None;
}

}  // namespace crossdesk::gui_detail
