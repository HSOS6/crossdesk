#pragma once

#include <string>

namespace crossdesk::wol {
// Empty on success: the OS accepted one UDP datagram, not an acknowledgement.
std::string Send(const std::string& mac, const std::string& ipv4,
                 const std::string& port);
}
