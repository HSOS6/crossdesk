#include "../src/gui/runtime/connection_rejoin_policy.h"

#include <cassert>
#include <iostream>

int main() {
  using crossdesk::gui_detail::PendingConnectionWork;
  using crossdesk::gui_detail::SelectPendingConnectionWork;
  assert(SelectPendingConnectionWork(false, false) == PendingConnectionWork::None);
  assert(SelectPendingConnectionWork(true, false) == PendingConnectionWork::InitialJoin);
  assert(SelectPendingConnectionWork(false, true) == PendingConnectionWork::EstablishedReconnect);
  // If both flags are momentarily set, don't feed an initial credential submit
  // into established-session backoff or lose its explicit Join attempt.
  assert(SelectPendingConnectionWork(true, true) == PendingConnectionWork::InitialJoin);
  std::cout << "initial Join and established reconnect scheduling passed\n";
}
