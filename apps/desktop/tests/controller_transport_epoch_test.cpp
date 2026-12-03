#include <cassert>
#include <iostream>
#include "gui/runtime/controller_transport_epoch.h"
int main() {
  crossdesk::ControllerTransportEpochs epochs;
  assert(!epochs.Current("peer")); // commands cannot implicitly admit a peer
  const auto old = epochs.Connected("peer");
  old->last_system_request = 12;
  assert(epochs.IsCurrent("peer", old));
  assert(epochs.Connected("peer") == old); // duplicate readiness is same transport
  epochs.Disconnected("peer");
  assert(!old->active.load());
  assert(!epochs.Current("peer")); // disconnected/admission gap rejects requests
  assert(!epochs.IsCurrent("peer", old));
  const auto next = epochs.Connected("peer"); // same long-lived handler/id reused
  assert(next != old && next->last_system_request == 0);
  assert(!epochs.IsCurrent("peer", old)); // queued old shutdown/mute rejected
  assert(epochs.IsCurrent("peer", next));
  const auto other = epochs.Connected("other");
  epochs.Disconnected("peer");
  assert(epochs.IsCurrent("other", other));
  std::cout << "Controller transport epoch reconnect tests passed\n";
}
