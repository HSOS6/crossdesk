#pragma once
#include <windows.h>

namespace crossdesk {
struct NativeWindowCorners {
  HWND owner{};
  int preference = -1, width = -1, height = -1, diameter = -1;
  bool dwm = false, region = false;

  void Update(HWND hwnd, bool square, int radius_px) {
    if (!hwnd || IsIconic(hwnd)) return;
    if (owner != hwnd) { *this = {}; owner = hwnd; }
    const int pref = square ? 1 : 2; // DWMWCP_DONOTROUND / DWMWCP_ROUND
    if (pref != preference) {
      using SetAttribute = HRESULT(WINAPI*)(HWND, DWORD, LPCVOID, DWORD);
      static const auto set = [] {
        const auto module = LoadLibraryExW(L"dwmapi.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
        return module ? reinterpret_cast<SetAttribute>(GetProcAddress(module, "DwmSetWindowAttribute")) : nullptr;
      }();
      // A per-pixel layered HWND cannot use compositor rounding even on Windows 11.
      dwm = !(GetWindowLongPtrW(hwnd, GWL_EXSTYLE) & WS_EX_LAYERED) && set && SUCCEEDED(set(hwnd, 33, &pref, sizeof(pref)));
      preference = pref;
    }
    if (dwm || square) {
      if (region && SetWindowRgn(hwnd, nullptr, TRUE)) region = false;
      return;
    }
    RECT r{};
    if (!GetWindowRect(hwnd, &r)) return;
    const int w = r.right-r.left, h = r.bottom-r.top, d = radius_px*2;
    if (w <= 0 || h <= 0 || (region && width == w && height == h && diameter == d)) return;
    const HRGN corners = CreateRoundRectRgn(0, 0, w+1, h+1, d, d);
    if (!corners) return;
    if (!SetWindowRgn(hwnd, corners, TRUE)) { DeleteObject(corners); return; }
    // USER owns the region after SetWindowRgn succeeds.
    region = true; width = w; height = h; diameter = d;
  }
};
} // namespace crossdesk
