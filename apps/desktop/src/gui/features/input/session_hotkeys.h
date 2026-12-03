/*
 * Local hotkeys of the remote-session window.
 *
 * These chords belong to the controller, not to the remote desktop: the key
 * that completes one is consumed locally (key-down, auto-repeat and key-up)
 * and never forwarded. Modifiers are always forwarded, since they are pressed
 * before the chord is known.
 */

#ifndef _SESSION_HOTKEYS_H_
#define _SESSION_HOTKEYS_H_

#include <array>

namespace crossdesk {

enum class SessionHotkey {
  none,
  next_display,   // Ctrl+Alt+Right
  fullscreen,     // Ctrl+Alt+F
  small_window,   // Ctrl+Alt+U
  view_only,      // Alt+Shift+V
  toggle_ball,    // Ctrl+Alt+G
};

// Sent to a Windows host right after a chord is consumed. The host has already
// seen the modifiers go down; without another key in between, their release
// reads as a bare Alt+Shift (switch input language) or Alt (focus the menu
// bar) tap. 0xE8 is an unassigned virtual key with no effect of its own.
inline constexpr int kSessionHotkeyMaskVirtualKey = 0xE8;

// Exact chord match on a Windows virtual key and the modifier state.
inline SessionHotkey MatchSessionHotkey(int vk, bool control, bool alt,
                                        bool shift, bool meta) {
  if (!alt || meta) return SessionHotkey::none;
  if (control && !shift) {
    switch (vk) {
      case 0x27: return SessionHotkey::next_display;
      case 'F': return SessionHotkey::fullscreen;
      case 'U': return SessionHotkey::small_window;
      case 'G': return SessionHotkey::toggle_ball;
      default: return SessionHotkey::none;
    }
  }
  if (shift && !control && vk == 'V') return SessionHotkey::view_only;
  return SessionHotkey::none;
}

// Tracks modifiers from a stream of raw key edges (the native keyboard hook)
// and decides which edges stay local.
class SessionHotkeyFilter {
 public:
  struct Result {
    SessionHotkey action = SessionHotkey::none;
    bool consumed = false;
  };

  Result Feed(int vk, bool down, bool enabled) {
    if (vk <= 0 || vk >= static_cast<int>(down_.size())) return {};
    if (IsModifier(vk)) {
      down_[vk] = down;
      return {};
    }
    if (!down) {
      const bool held = held_[vk];
      held_[vk] = false;
      return {SessionHotkey::none, held};
    }
    // Auto-repeat of a chord that is already being handled.
    if (held_[vk]) return {SessionHotkey::none, true};
    if (!enabled) return {};
    const bool left_control = down_[0xA2] || down_[0x11];
    const bool right_control = down_[0xA3];
    const bool left_alt = down_[0xA4] || down_[0x12];
    const bool right_alt = down_[0xA5];
    // AltGr arrives as left Ctrl + right Alt and types characters on many
    // layouts; it is never a hotkey modifier.
    if (right_alt && !left_alt && left_control && !right_control) return {};
    const auto action = MatchSessionHotkey(
        vk, left_control || right_control, left_alt || right_alt,
        down_[0xA0] || down_[0xA1] || down_[0x10], down_[0x5B] || down_[0x5C]);
    if (action == SessionHotkey::none) return {};
    held_[vk] = true;
    return {action, true};
  }

  // True while the key that completed a chord is still held: its repeats and
  // its release are local.
  bool Holding(int vk) const {
    return vk > 0 && vk < static_cast<int>(held_.size()) && held_[vk];
  }

  void Reset() {
    down_.fill(false);
    held_.fill(false);
  }

 private:
  static bool IsModifier(int vk) {
    return (vk >= 0x10 && vk <= 0x12) || (vk >= 0xA0 && vk <= 0xA5) ||
           vk == 0x5B || vk == 0x5C;
  }

  std::array<bool, 256> down_{};
  std::array<bool, 256> held_{};
};

}  // namespace crossdesk

#endif
