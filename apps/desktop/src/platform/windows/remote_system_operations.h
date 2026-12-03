#pragma once

#include <windows.h>
#include <mmdeviceapi.h>
#include <endpointvolume.h>
#include <wrl/client.h>
#include <map>
#include <chrono>
#include <mutex>
#include <optional>
#include <string>
#include "service/interactive_desktop.h"

namespace crossdesk {
// No shell or service escalation. New operations run only in an unlocked user
// desktop, never as LocalSystem or in Session 0.
inline bool RemoteSystemUserContext() {
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) return false;
  DWORD bytes = 0;
  GetTokenInformation(token, TokenUser, nullptr, 0, &bytes);
  std::string storage(bytes, '\0');
  const bool queried = bytes && GetTokenInformation(token, TokenUser,
      storage.data(), bytes, &bytes);
  const bool system = !queried || IsWellKnownSid(
      reinterpret_cast<TOKEN_USER*>(storage.data())->User.Sid, WinLocalSystemSid);
  CloseHandle(token);
  DWORD session = 0;
  return !system && ProcessIdToSessionId(GetCurrentProcessId(), &session) &&
      session != 0 && IsCurrentSessionUserDesktopActive();
}

inline bool RequestRemotePower(bool reboot) {
  if (!RemoteSystemUserContext()) return false;
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
                        &token)) return false;
  TOKEN_PRIVILEGES desired{}, previous{};
  desired.PrivilegeCount = 1;
  if (!LookupPrivilegeValueW(nullptr, L"SeShutdownPrivilege", &desired.Privileges[0].Luid)) {
    CloseHandle(token); return false;
  }
  desired.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
  DWORD previous_size = sizeof(previous);
  SetLastError(ERROR_SUCCESS);
  const bool adjusted = AdjustTokenPrivileges(token, FALSE, &desired,
      sizeof(previous), &previous, &previous_size) && GetLastError() == ERROR_SUCCESS;
  // Deliberately no FORCE/FORCEIFHUNG: unsaved applications retain their normal
  // Windows veto. API success means accepted, not completed.
  const bool accepted = adjusted && ExitWindowsEx(reboot ? EWX_REBOOT : EWX_POWEROFF,
      SHTDN_REASON_MAJOR_APPLICATION | SHTDN_REASON_MINOR_OTHER | SHTDN_REASON_FLAG_PLANNED);
  if (adjusted) AdjustTokenPrivileges(token, FALSE, &previous, 0, nullptr, nullptr);
  CloseHandle(token);
  return accepted;
}

inline std::optional<bool> QueryRemoteSpeakerMute() {
  const HRESULT initialized = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
  if (FAILED(initialized) && initialized != RPC_E_CHANGED_MODE) return std::nullopt;
  std::optional<bool> result;
  {
    Microsoft::WRL::ComPtr<IMMDeviceEnumerator> enumerator;
    Microsoft::WRL::ComPtr<IMMDevice> device;
    Microsoft::WRL::ComPtr<IAudioEndpointVolume> volume;
    BOOL muted = FALSE;
    if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr,
            CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&enumerator))) &&
        SUCCEEDED(enumerator->GetDefaultAudioEndpoint(eRender, eMultimedia, &device)) &&
        SUCCEEDED(device->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_INPROC_SERVER,
                                  nullptr, &volume)) && SUCCEEDED(volume->GetMute(&muted)))
      result = muted != FALSE;
  }
  if (SUCCEEDED(initialized)) CoUninitialize();
  return result;
}

class RemoteSpeakerMute {
 public:
  ~RemoteSpeakerMute() { RestoreAll(); }
  // Each controller owns a lease. The original mute state is restored only
  // after the last lease leaves. Restoration targets the same endpoint, not a
  // newly plugged-in default device.
  bool Set(const std::string& id, bool enabled, bool restore) {
    std::lock_guard lock(mutex_);
    if (!enabled) {
      const auto found = owners_.find(id);
      if (found == owners_.end())
        return !original_ || !owners_.empty() || SetEndpoint(false, true);
      if (owners_.size() > 1) { owners_.erase(found); return true; }
      if (!SetEndpoint(false, true)) return false;
      owners_.erase(found); return true;
    }
    if (!RemoteSystemUserContext()) return false;
    if (owners_.empty()) {
      // A temporarily missing endpoint must not let the next lease overwrite
      // an unresolved restoration baseline with the muted state we caused.
      if (original_ && !SetEndpoint(false, true)) return false;
      if (!SetEndpoint(true, false)) return false;
    }
    owners_[id] = restore;
    return true;
  }
  void Disconnect(const std::string& id) {
    std::lock_guard lock(mutex_);
    const auto found = owners_.find(id);
    if (found == owners_.end()) return;
    const bool restore = found->second;
    owners_.erase(found);
    if (owners_.empty()) {
      if (restore) SetEndpoint(false, true);
      else { endpoint_id_.clear(); original_.reset(); }
    }
  }
  void RestoreAll() {
    std::lock_guard lock(mutex_);
    if (original_) SetEndpoint(false, true);
    owners_.clear();
  }
  bool Active() { std::lock_guard lock(mutex_); return !owners_.empty(); }
  void RetryRestore() {
    std::lock_guard lock(mutex_);
    const auto now = std::chrono::steady_clock::now();
    if (!owners_.empty() || !original_ || now < retry_at_) return;
    retry_at_ = now + std::chrono::seconds(2);
    SetEndpoint(false, true);
  }
 private:
  bool SetEndpoint(bool muted, bool restoring) {
    const HRESULT initialized = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    if (FAILED(initialized) && initialized != RPC_E_CHANGED_MODE) return false;
    const bool uninitialize = SUCCEEDED(initialized);
    bool success = false;
    {
      Microsoft::WRL::ComPtr<IMMDeviceEnumerator> enumerator;
      Microsoft::WRL::ComPtr<IMMDevice> device;
      Microsoft::WRL::ComPtr<IAudioEndpointVolume> volume;
      if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr,
              CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&enumerator))) &&
          SUCCEEDED(restoring && !endpoint_id_.empty()
              ? enumerator->GetDevice(endpoint_id_.c_str(), &device)
              : enumerator->GetDefaultAudioEndpoint(eRender, eMultimedia, &device)) &&
          SUCCEEDED(device->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_INPROC_SERVER,
                                    nullptr, &volume))) {
        BOOL current = FALSE;
        if (SUCCEEDED(volume->GetMute(&current))) {
          if (!restoring) {
            LPWSTR id = nullptr;
            if (SUCCEEDED(device->GetId(&id)) && id) {
              endpoint_id_ = id; CoTaskMemFree(id); original_ = current != FALSE;
            }
          }
          if (original_) success = SUCCEEDED(volume->SetMute(
              restoring ? (*original_ ? TRUE : FALSE) : (muted ? TRUE : FALSE), nullptr));
        }
      }
    }
    if (uninitialize) CoUninitialize();
    if (success && restoring) { original_.reset(); endpoint_id_.clear(); }
    return success;
  }
  std::mutex mutex_;
  std::map<std::string, bool> owners_;
  std::optional<bool> original_;
  std::wstring endpoint_id_;
  std::chrono::steady_clock::time_point retry_at_{};
};
}  // namespace crossdesk
