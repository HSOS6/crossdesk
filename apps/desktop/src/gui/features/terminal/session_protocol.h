#pragma once
#ifdef _WIN32
#include "terminal_pty_protocol.h"
#include <atomic>
#include <cstdint>
#include <string>

namespace crossdesk::terminal::sessions {
inline constexpr uint32_t kVersion = 3;
inline constexpr size_t kMaxName = 64;
inline constexpr size_t kOutputLimit = 256 * 1024;
inline constexpr size_t kMaxRead = pty::kMaxChunk;
inline constexpr size_t kMaxSessions = 8;
inline constexpr uint64_t kFirstRequest = 0x73000000;
inline constexpr uint64_t kFirstSession = 0x74000000;
inline constexpr uint64_t kFirstAttachment = 0x75000000;
inline std::atomic<uint64_t> g_next_epoch{1};
inline std::atomic<uint64_t> g_next_session{kFirstSession};
inline std::atomic<uint64_t> g_next_generation{1};
inline std::atomic<uint64_t> g_next_attachment{kFirstAttachment};

// New automation method terminal_sessions, independent of terminal_pty v2.
// Each request is {version:3,request_id,operation,...}; transport epoch identity
// is bound by the Manager instance and passed out-of-band by authenticated routing.
// create/list/rename/attach/detach/kill/read/input/resize are intentionally
// private to a manager instance and are never forwarded to an old terminal host.
inline bool ValidName(const std::string& name) {
  if (name.empty() || name.size() > kMaxName) return false;
  for (unsigned char c : name)
    if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
          (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.'))
      return false;
  return name != "." && name != "..";
}
} // namespace crossdesk::terminal::sessions
#endif
