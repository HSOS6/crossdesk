#pragma once
#include <Windows.h>
#include <remote_action.h>
#include "windows_input_marker.h"

namespace crossdesk {
// Pure construction: tests can inspect packets without injecting any input.
inline bool BuildRelativeMouseInput(const RelativeMouse& action, INPUT& input) {
  if (!ValidRelativeMouse(action)) return false;
  input = {};
  input.type = INPUT_MOUSE;
  input.mi.dwExtraInfo = kInjectedMouseInputMarker;
  // Buttons and wheel must not replay the caller's last cursor position/delta.
  switch (action.flag) {
    case MouseFlag::move:
      input.mi.dx = action.dx; input.mi.dy = action.dy;
      input.mi.dwFlags = MOUSEEVENTF_MOVE;
      break;
    case MouseFlag::left_down: input.mi.dwFlags = MOUSEEVENTF_LEFTDOWN; break;
    case MouseFlag::left_up: input.mi.dwFlags = MOUSEEVENTF_LEFTUP; break;
    case MouseFlag::right_down: input.mi.dwFlags = MOUSEEVENTF_RIGHTDOWN; break;
    case MouseFlag::right_up: input.mi.dwFlags = MOUSEEVENTF_RIGHTUP; break;
    case MouseFlag::middle_down: input.mi.dwFlags = MOUSEEVENTF_MIDDLEDOWN; break;
    case MouseFlag::middle_up: input.mi.dwFlags = MOUSEEVENTF_MIDDLEUP; break;
    case MouseFlag::wheel_vertical:
      input.mi.dwFlags = MOUSEEVENTF_WHEEL;
      input.mi.mouseData = static_cast<DWORD>(action.s * WHEEL_DELTA); break;
    case MouseFlag::wheel_horizontal:
      input.mi.dwFlags = MOUSEEVENTF_HWHEEL;
      input.mi.mouseData = static_cast<DWORD>(action.s * WHEEL_DELTA); break;
    default: return false;
  }
  return true;
}
}  // namespace crossdesk
