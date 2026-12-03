#include "../src/network/lan/lan_negotiation_deadline.h"

#include <cassert>
#include <chrono>
#include <iostream>

int main() {
  using Clock = crossdesk::lan::LanNegotiationClock;
  using namespace std::chrono_literals;

  // Simulate the controller waiting almost the full auth/answer window before
  // receiving an answer. The local ICE phase must still get a fresh 15 seconds.
  const Clock::time_point start{};
  const auto answer_received = start + 14s;
  const auto ice_deadline = crossdesk::lan::StartLanIceNegotiation(answer_received);
  assert(ice_deadline == answer_received + 15s);
  assert(ice_deadline - answer_received == 15s);
  assert(ice_deadline > start + 15s);
  assert(answer_received + 14s < ice_deadline);
  assert(!(answer_received + 15s < ice_deadline));

  // Offer receivers use the same per-side deadline rule.
  const auto offer_received = start + 4s;
  assert(crossdesk::lan::StartLanIceNegotiation(offer_received) ==
         offer_received + 15s);

  std::cout << "PASS LAN offer/answer grant a fresh independent ICE deadline\n";
}
