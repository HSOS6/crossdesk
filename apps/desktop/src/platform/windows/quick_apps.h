#pragma once
// Only Start Menu .lnk files resolving to local .exe targets are launchable.
// Remote data selects an enumerated ID, never a path, verb, or command line.
#ifdef _WIN32
#include <windows.h>
#include <shlobj.h>
#include <shobjidl.h>
#include <shellapi.h>
#include <algorithm>
#include <filesystem>
#include <iomanip>
#include <sstream>
#include "runtime/quick_apps_state.h"

namespace crossdesk::quick_apps {
inline std::string Utf8(const std::wstring& text) {
  if (text.empty()) return {};
  int n = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, text.data(), (int)text.size(), nullptr, 0, nullptr, nullptr);
  std::string out(n, '\0');
  if (n) WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, text.data(), (int)text.size(), out.data(), n, nullptr, nullptr);
  return out;
}
inline std::wstring Wide(const std::string& text) {
  if (text.empty()) return {};
  int n = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text.data(), (int)text.size(), nullptr, 0);
  std::wstring out(n, L'\0');
  if (n) MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text.data(), (int)text.size(), out.data(), n);
  return out;
}
struct ComScope {
  HRESULT hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
  ~ComScope() { if (SUCCEEDED(hr)) CoUninitialize(); }
  bool Ready() const { return SUCCEEDED(hr) || hr == RPC_E_CHANGED_MODE; }
};
inline bool LocalRegularFile(const std::filesystem::path& path) {
  const auto value = path.native();
  // Refuse UNC, device paths and relative paths; no network traversal/launch.
  if (value.size() < 4 || value[1] != L':' || value[2] != L'\\') return false;
  const auto attr = GetFileAttributesW(value.c_str());
  return attr != INVALID_FILE_ATTRIBUTES && !(attr & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT));
}
inline std::string EntryId(const Entry& entry) {
  // Stable opaque catalogue key. Its security comes from exact lookup and
  // revalidation of the stored tuple, not secrecy or collision resistance.
  const auto input = entry.shortcut + '\0' + entry.target + '\0' + entry.arguments;
  uint64_t a = 14695981039346656037ULL, b = 7809847782465536322ULL;
  for (unsigned char c : input) { a = (a ^ c) * 1099511628211ULL; b = (b ^ c) * 14029467366897019727ULL; }
  std::ostringstream out;
  out << "qa-" << std::hex << std::setfill('0') << std::setw(16) << a << std::setw(16) << b;
  return out.str();
}
inline std::optional<Entry> ReadShortcut(const std::filesystem::path& path) {
  if (!LocalRegularFile(path)) return {};
  IShellLinkW* link = nullptr;
  if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER,
                              IID_IShellLinkW, reinterpret_cast<void**>(&link)))) return {};
  IPersistFile* file = nullptr;
  HRESULT hr = link->QueryInterface(IID_IPersistFile, reinterpret_cast<void**>(&file));
  if (SUCCEEDED(hr)) { hr = file->Load(path.c_str(), STGM_READ); file->Release(); }
  wchar_t target[32768]{}, args[32768]{}, dir[32768]{};
  // Do not Resolve(): it can search networks, prompt, or modify the shortcut.
  if (SUCCEEDED(hr)) hr = link->GetPath(target, 32768, nullptr, SLGP_RAWPATH);
  if (SUCCEEDED(hr)) hr = link->GetArguments(args, 32768);
  if (SUCCEEDED(hr)) hr = link->GetWorkingDirectory(dir, 32768);
  link->Release();
  if (FAILED(hr)) return {};
  auto target_path = std::filesystem::path(target).lexically_normal();
  auto extension = target_path.extension().wstring();
  std::transform(extension.begin(), extension.end(), extension.begin(), towlower);
  if (extension != L".exe" || !LocalRegularFile(target_path)) return {};
  Entry e;
  e.shortcut = Utf8(path.lexically_normal().native());
  e.target = Utf8(target_path.native());
  e.arguments = Utf8(args); e.directory = Utf8(dir);
  e.name = Utf8(path.stem().native());
  if (e.name.empty() || e.name.size() > 240 || std::any_of(e.name.begin(), e.name.end(),
      [](unsigned char c) { return c < 32 || c == 127; })) return {};
  // A working directory must be local too. Empty uses executable directory.
  if (!e.directory.empty() && (e.directory.size() < 3 || e.directory[1] != ':' || e.directory[2] != '\\')) return {};
  e.id = EntryId(e);
  return e;
}
inline std::vector<std::filesystem::path> StartMenuRoots() {
  std::vector<std::filesystem::path> roots;
  for (const auto& folder : {FOLDERID_Programs, FOLDERID_CommonPrograms}) {
    PWSTR path = nullptr;
    if (SUCCEEDED(SHGetKnownFolderPath(folder, KF_FLAG_DEFAULT, nullptr, &path))) {
      roots.emplace_back(path); CoTaskMemFree(path);
    }
  }
  return roots;
}
// Root injection is for local fixture tests only, never a protocol argument.
inline std::vector<Entry> Enumerate(const std::vector<std::filesystem::path>& roots = StartMenuRoots()) {
  ComScope com;
  if (!com.Ready()) throw std::runtime_error("APPS_UNAVAILABLE");
  std::vector<Entry> result;
  std::map<std::string, bool> ids;
  size_t inspected = 0;
  const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(3);
  for (const auto& root : roots) {
    std::error_code ec;
    std::filesystem::recursive_directory_iterator it(root, std::filesystem::directory_options::skip_permission_denied, ec), end;
    for (; !ec && it != end && result.size() < kMaxApps; it.increment(ec)) {
      if (++inspected > 4096 || std::chrono::steady_clock::now() >= deadline) break;
      const auto attr = GetFileAttributesW(it->path().c_str());
      if (attr == INVALID_FILE_ATTRIBUTES || (attr & FILE_ATTRIBUTE_REPARSE_POINT)) { it.disable_recursion_pending(); continue; }
      if (it.depth() > 8) { it.disable_recursion_pending(); continue; }
      auto extension = it->path().extension().wstring();
      std::transform(extension.begin(), extension.end(), extension.begin(), towlower);
      if (extension != L".lnk") continue;
      if (auto entry = ReadShortcut(it->path()); entry && ids.emplace(entry->id, true).second)
        result.push_back(std::move(*entry));
    }
  }
  std::sort(result.begin(), result.end(), [](const Entry& a, const Entry& b) { return a.name < b.name; });
  return result;
}
inline std::string Icon(const Entry& entry) {
  // Read only the locally enumerated executable's icon; never a remote path.
  if (!LocalRegularFile(Wide(entry.target))) return {};
  HICON large_icon = nullptr, small_icon = nullptr;
  if (!ExtractIconExW(Wide(entry.target).c_str(), 0, &large_icon, &small_icon, 1)) return {};
  HICON icon = large_icon ? large_icon : small_icon;
  BITMAPINFO bmi{}; bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = 32; bmi.bmiHeader.biHeight = -32;
  bmi.bmiHeader.biPlanes = 1; bmi.bmiHeader.biBitCount = 32; bmi.bmiHeader.biCompression = BI_RGB;
  auto render = [&](unsigned char background, unsigned char* output) {
    void* pixels = nullptr;
    HDC dc = CreateCompatibleDC(nullptr);
    HBITMAP bitmap = CreateDIBSection(dc, &bmi, DIB_RGB_COLORS, &pixels, nullptr, 0);
    if (!dc || !bitmap || !pixels) { if (bitmap) DeleteObject(bitmap); if (dc) DeleteDC(dc); return false; }
    auto old = SelectObject(dc, bitmap); memset(pixels, background, 4096);
    const bool ok = DrawIconEx(dc, 0, 0, icon, 32, 32, 0, nullptr, DI_NORMAL) != FALSE;
    GdiFlush(); memcpy(output, pixels, 4096);
    SelectObject(dc, old); DeleteObject(bitmap); DeleteDC(dc); return ok;
  };
  unsigned char black[4096]{}, white[4096]{}, rgba[4096]{};
  bool ok = render(0, black) && render(255, white);
  if (large_icon) DestroyIcon(large_icon); if (small_icon) DestroyIcon(small_icon);
  if (!ok) return {};
  for (int i = 0; i < 4096; i += 4) {
    int alpha = 255 - std::clamp(int(white[i]) - int(black[i]), 0, 255);
    for (int c = 0; c < 3; ++c)
      rgba[i + c] = alpha ? (unsigned char)(std::min)(255, int(black[i + 2 - c]) * 255 / alpha) : 0;
    rgba[i + 3] = (unsigned char)alpha;
  }
  static constexpr char alphabet[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string encoded; encoded.reserve(5464);
  for (size_t i = 0; i < 4096; i += 3) {
    const unsigned v = (unsigned(rgba[i]) << 16) | (i + 1 < 4096 ? unsigned(rgba[i + 1]) << 8 : 0) |
                      (i + 2 < 4096 ? rgba[i + 2] : 0);
    encoded += alphabet[(v >> 18) & 63]; encoded += alphabet[(v >> 12) & 63];
    encoded += i + 1 < 4096 ? alphabet[(v >> 6) & 63] : '=';
    encoded += i + 2 < 4096 ? alphabet[v & 63] : '=';
  }
  return encoded;
}
template <typename Commit>
inline bool Launch(const Entry& entry, Commit commit) {
  ComScope com;
  if (!com.Ready()) return false;
  const auto current = ReadShortcut(Wide(entry.shortcut));
  if (!current || current->id != entry.id || current->target != entry.target ||
      current->arguments != entry.arguments || current->directory != entry.directory) return false;
  const auto target = Wide(entry.target), args = Wide(entry.arguments), dir = Wide(entry.directory);
  SHELLEXECUTEINFOW info{};
  info.cbSize = sizeof(info); info.fMask = SEE_MASK_FLAG_NO_UI | SEE_MASK_NOASYNC;
  info.lpVerb = L"open"; info.lpFile = target.c_str();
  info.lpParameters = args.empty() ? nullptr : args.c_str();
  info.lpDirectory = dir.empty() ? nullptr : dir.c_str(); info.nShow = SW_SHOWNORMAL;
  if (!commit()) return false;
  return ShellExecuteExW(&info) != FALSE;
}
} // namespace crossdesk::quick_apps
#endif
