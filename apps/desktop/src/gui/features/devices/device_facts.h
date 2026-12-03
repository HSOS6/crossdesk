// Hardware and system facts a device announces about itself so that the other
// devices of the same account can show them in the device details dialog.
// Read once at start; every value is plain text, absent when unknown.
// Keys: platform, board, cpu, nic, memory, os, gpu.
#pragma once

#include <map>
#include <string>

namespace crossdesk::shell {

using DeviceFacts = std::map<std::string, std::string>;

DeviceFacts CollectDeviceFacts();

}  // namespace crossdesk::shell
