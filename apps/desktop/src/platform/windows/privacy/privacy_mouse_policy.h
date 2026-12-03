#ifndef CROSSDESK_WINDOWS_PRIVACY_MOUSE_POLICY_H_
#define CROSSDESK_WINDOWS_PRIVACY_MOUSE_POLICY_H_

#include <cstdint>

#include "../input/windows_input_marker.h"

namespace crossdesk {

// Pure WH_MOUSE_LL policy; 0x1 is the documented LLMHF_INJECTED flag.
// Permit the existing tagged mouse path and injected touch-promoted mouse.
// Neither the constant marker nor the touch signature authenticates a process.
// This policy does not guarantee blocking physical touch or other injected touch;
// it only preserves the rejection of untagged ordinary mouse input here.
inline constexpr bool AllowPrivacyMouse(std::uint32_t flags,
                                        std::uint64_t extra_info) {
  constexpr std::uint32_t kInjected = 0x00000001u;
  if (!(flags & kInjected)) return false;
  if (extra_info == kInjectedMouseInputMarker) return true;

  // Windows' pen/touch signature is defined in the low 32 bits of extra info.
  // Bit 7 differentiates touch (1) from pen (0); bits 0..6 are a variable ID.
  constexpr std::uint32_t kSignatureMask = 0xFFFFFF00u;
  constexpr std::uint32_t kPenOrTouchSignature = 0xFF515700u;
  constexpr std::uint32_t kTouch = 0x80u;
  const auto extra = static_cast<std::uint32_t>(extra_info);
  return (extra & kSignatureMask) == kPenOrTouchSignature &&
         (extra & kTouch) != 0;
}

}  // namespace crossdesk

#endif  // CROSSDESK_WINDOWS_PRIVACY_MOUSE_POLICY_H_
