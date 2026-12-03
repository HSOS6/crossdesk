#include <cassert>
#include <cstdint>
#include <iostream>

#include "platform/windows/privacy/privacy_mouse_policy.h"

int main() {
  using crossdesk::AllowPrivacyMouse;
  using crossdesk::kInjectedMouseInputMarker;
  constexpr std::uint32_t injected = 0x1;
  constexpr std::uint32_t lower_il = 0x2;
  constexpr std::uint64_t upper_bits[] = {0, 0x1234567800000000ULL,
                                         0xFFFFFFFF00000000ULL};

  // Preserve existing exact-marker behavior; injection is always required.
  assert(!AllowPrivacyMouse(0, kInjectedMouseInputMarker));
  assert(!AllowPrivacyMouse(lower_il, kInjectedMouseInputMarker));
  assert(AllowPrivacyMouse(injected, kInjectedMouseInputMarker));
  assert(AllowPrivacyMouse(injected | lower_il, kInjectedMouseInputMarker));
  assert(!AllowPrivacyMouse(injected,
                           0x1234567800000000ULL | kInjectedMouseInputMarker));
  assert(!AllowPrivacyMouse(injected, crossdesk::kInjectedKeyboardInputMarker));

  // Every cursor-ID variant passes only for injected touch, never pen.
  // Touch matching deliberately uses DWORD (low 32-bit) signature semantics,
  // including zero-extended and sign-extended ULONG_PTR representations.
  for (const auto upper : upper_bits) {
    for (std::uint32_t id = 0; id < 128; ++id) {
      const std::uint64_t pen = upper | 0xFF515700u | id;
      const std::uint64_t touch = pen | 0x80u;
      assert(!AllowPrivacyMouse(0, touch));
      assert(!AllowPrivacyMouse(lower_il, touch));
      assert(AllowPrivacyMouse(injected, touch));
      assert(AllowPrivacyMouse(injected | lower_il, touch));
      assert(!AllowPrivacyMouse(injected, pen));
      assert(!AllowPrivacyMouse(injected | lower_il, pen));
    }
  }

  // Do not whitelist arbitrary injected input or near-miss signatures.
  constexpr std::uint64_t rejected[] = {0, 1, 0x80, 0xFFFFFFFFULL,
                                        0xFE515780ULL, 0xFF515680ULL,
                                        0xFF515880ULL, 0x00515780ULL};
  for (const auto extra : rejected) {
    assert(!AllowPrivacyMouse(0, extra));
    assert(!AllowPrivacyMouse(injected, extra));
    assert(!AllowPrivacyMouse(injected | lower_il, extra));
  }

  std::cout << "Privacy mouse policy matrix passed (pure policy, no hooks or injection)\n";
}
