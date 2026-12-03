#pragma once
#include <cstddef>
#include <string_view>

namespace crossdesk {
inline constexpr std::size_t kMaxAutomationFrameBytes = 100000;
// Match the existing automation dispatch marker before allocating a JSON copy.
// File and clipboard channels are routed separately before this check.
inline bool OversizedAutomationFrame(std::string_view frame) {
  return frame.size() > kMaxAutomationFrameBytes &&
      frame.find("\"automation\"") != std::string_view::npos;
}
}
