#ifndef CROSSDESK_LAN_NEGOTIATION_DEADLINE_H_
#define CROSSDESK_LAN_NEGOTIATION_DEADLINE_H_

#include <chrono>

namespace crossdesk::lan {

using LanNegotiationClock = std::chrono::steady_clock;
inline constexpr LanNegotiationClock::duration kLanNegotiationTimeout =
    std::chrono::seconds(15);

// Each peer's local ICE checks start when it receives the offer/answer, not
// when the remote side entered negotiation or began waiting for the SDP.
inline LanNegotiationClock::time_point StartLanIceNegotiation(
    LanNegotiationClock::time_point received_at) {
  return received_at + kLanNegotiationTimeout;
}

}  // namespace crossdesk::lan

#endif
