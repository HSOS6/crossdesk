#include "features/devices/device_facts.h"

#include <iterator>

#ifdef _WIN32
#include <winsock2.h>
#include <windows.h>
#include <iphlpapi.h>

#include <cstdio>
#include <vector>
#endif

namespace crossdesk::shell {

#ifdef _WIN32
namespace {
std::string Narrow(const std::wstring& wide) {
  if (wide.empty()) return {};
  const int size = WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()),
                                       nullptr, 0, nullptr, nullptr);
  std::string text(static_cast<std::size_t>(size > 0 ? size : 0), '\0');
  if (size > 0)
    WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), text.data(), size,
                        nullptr, nullptr);
  return text;
}

std::string Trimmed(std::string text) {
  const auto first = text.find_first_not_of(" \t\r\n");
  if (first == std::string::npos) return {};
  const auto last = text.find_last_not_of(" \t\r\n");
  return text.substr(first, last - first + 1);
}

std::string RegistryText(const wchar_t* key, const wchar_t* value) {
  wchar_t buffer[512]{};
  DWORD bytes = sizeof(buffer) - sizeof(wchar_t);
  if (RegGetValueW(HKEY_LOCAL_MACHINE, key, value, RRF_RT_REG_SZ, nullptr, buffer, &bytes) !=
      ERROR_SUCCESS)
    return {};
  return Trimmed(Narrow(buffer));
}

std::string FirstPhysicalAddress() {
  const ULONG flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
  ULONG size = 16 * 1024;
  std::vector<unsigned char> buffer(size);
  auto* adapters = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(buffer.data());
  ULONG status = GetAdaptersAddresses(AF_UNSPEC, flags, nullptr, adapters, &size);
  if (status == ERROR_BUFFER_OVERFLOW) {
    buffer.resize(size);
    adapters = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(buffer.data());
    status = GetAdaptersAddresses(AF_UNSPEC, flags, nullptr, adapters, &size);
  }
  if (status != NO_ERROR) return {};
  for (auto* adapter = adapters; adapter; adapter = adapter->Next) {
    if (adapter->OperStatus != IfOperStatusUp || adapter->PhysicalAddressLength != 6) continue;
    if (adapter->IfType != IF_TYPE_ETHERNET_CSMACD && adapter->IfType != IF_TYPE_IEEE80211)
      continue;
    char text[32]{};
    const BYTE* mac = adapter->PhysicalAddress;
    std::snprintf(text, sizeof(text), "%02X:%02X:%02X:%02X:%02X:%02X", mac[0], mac[1], mac[2],
                  mac[3], mac[4], mac[5]);
    return text;
  }
  return {};
}

std::string DisplayAdapters() {
  std::string names;
  for (DWORD index = 0;; ++index) {
    DISPLAY_DEVICEW device{};
    device.cb = sizeof(device);
    if (!EnumDisplayDevicesW(nullptr, index, &device, 0)) break;
    const std::string name = Trimmed(Narrow(device.DeviceString));
    if (name.empty() || names.find(name) != std::string::npos) continue;
    if (names.size() + name.size() > 220) break;
    if (!names.empty()) names += " | ";
    names += name;
  }
  return names;
}
}  // namespace
#endif

DeviceFacts CollectDeviceFacts() {
  DeviceFacts facts;
#ifdef _WIN32
  facts["platform"] = "windows";
  const std::string maker =
      RegistryText(L"HARDWARE\\DESCRIPTION\\System\\BIOS", L"BaseBoardManufacturer");
  const std::string product =
      RegistryText(L"HARDWARE\\DESCRIPTION\\System\\BIOS", L"BaseBoardProduct");
  facts["board"] = maker + (maker.empty() || product.empty() ? "" : " ") + product;
  facts["cpu"] = RegistryText(L"HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0",
                              L"ProcessorNameString");

  MEMORYSTATUSEX memory{};
  memory.dwLength = sizeof(memory);
  if (GlobalMemoryStatusEx(&memory))
    facts["memory"] = std::to_string(memory.ullTotalPhys / (1024ull * 1024ull)) + " MB";

  // Windows 11 still reports major version 10; the build number tells them apart.
  const std::string build =
      RegistryText(L"SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", L"CurrentBuild");
  int build_number = 0;
  try {
    build_number = build.empty() ? 0 : std::stoi(build);
  } catch (...) {
    build_number = 0;
  }
  SYSTEM_INFO system{};
  GetNativeSystemInfo(&system);
  const bool wide = system.wProcessorArchitecture == PROCESSOR_ARCHITECTURE_AMD64 ||
                    system.wProcessorArchitecture == PROCESSOR_ARCHITECTURE_ARM64;
  facts["os"] = std::string(build_number >= 22000 ? "Windows 11" : "Windows 10") +
                (wide ? " 64-bit" : " 32-bit");
  facts["nic"] = FirstPhysicalAddress();
  facts["gpu"] = DisplayAdapters();
#elif defined(__APPLE__)
  facts["platform"] = "macos";
#elif defined(__linux__)
  facts["platform"] = "linux";
#endif
  for (auto it = facts.begin(); it != facts.end();)
    it = it->second.empty() ? facts.erase(it) : std::next(it);
  return facts;
}

}  // namespace crossdesk::shell
