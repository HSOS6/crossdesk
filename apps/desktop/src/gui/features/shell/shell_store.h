// Local state of the main-window shell: assistance switches, favourites and
// the quick-launch shortcuts chosen per device. One small JSON document in the
// cache directory; never synchronised and never sent to a server.
//
// A favourite may carry the partner's passcode. It is protected with the
// current user's DPAPI key on Windows and is not stored on other platforms.
#pragma once

#include <algorithm>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <map>
#include <string>
#include <vector>

#include <nlohmann/json.hpp>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#endif

namespace crossdesk::shell {

struct Favorite {
  std::string id;
  std::string name;
  std::string secret;  // protected passcode, hex; empty when none is saved
};

struct QuickApp {
  std::string id;    // opaque identifier issued by the controlled device
  std::string name;
  std::string icon;  // base64 of a 32x32 RGBA bitmap; may be empty
};

inline std::string ToHex(const std::string& bytes) {
  static constexpr char digits[] = "0123456789abcdef";
  std::string hex;
  hex.reserve(bytes.size() * 2);
  for (const unsigned char byte : bytes) {
    hex.push_back(digits[byte >> 4]);
    hex.push_back(digits[byte & 15]);
  }
  return hex;
}

inline std::string FromHex(const std::string& hex) {
  if (hex.size() % 2 != 0) return {};
  const auto nibble = [](char c) -> int {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
  };
  std::string bytes;
  bytes.reserve(hex.size() / 2);
  for (std::size_t i = 0; i < hex.size(); i += 2) {
    const int high = nibble(hex[i]);
    const int low = nibble(hex[i + 1]);
    if (high < 0 || low < 0) return {};
    bytes.push_back(static_cast<char>(high * 16 + low));
  }
  return bytes;
}

// Returns an empty string when the secret cannot be protected; the caller then
// simply does not remember it.
inline std::string ProtectSecret(const std::string& plain) {
#ifdef _WIN32
  if (plain.empty()) return {};
  DATA_BLOB input{static_cast<DWORD>(plain.size()),
                  reinterpret_cast<BYTE*>(const_cast<char*>(plain.data()))};
  DATA_BLOB output{};
  if (!CryptProtectData(&input, L"CrossDesk favourite", nullptr, nullptr, nullptr,
                        CRYPTPROTECT_UI_FORBIDDEN, &output))
    return {};
  std::string blob(reinterpret_cast<const char*>(output.pbData), output.cbData);
  LocalFree(output.pbData);
  return ToHex(blob);
#else
  (void)plain;
  return {};
#endif
}

inline std::string RevealSecret(const std::string& secret) {
#ifdef _WIN32
  const std::string blob = FromHex(secret);
  if (blob.empty()) return {};
  DATA_BLOB input{static_cast<DWORD>(blob.size()),
                  reinterpret_cast<BYTE*>(const_cast<char*>(blob.data()))};
  DATA_BLOB output{};
  if (!CryptUnprotectData(&input, nullptr, nullptr, nullptr, nullptr,
                          CRYPTPROTECT_UI_FORBIDDEN, &output))
    return {};
  std::string plain(reinterpret_cast<const char*>(output.pbData), output.cbData);
  SecureZeroMemory(output.pbData, output.cbData);
  LocalFree(output.pbData);
  return plain;
#else
  (void)secret;
  return {};
#endif
}

class Store {
 public:
  // Incoming control is accepted unless the user switched it off.
  bool allow_remote_control = true;
  // 0: renew the passcode after every controlled session; 1: keep it.
  int verify_mode = 1;
  bool locked = false;
  std::vector<Favorite> favorites;
  std::map<std::string, std::vector<QuickApp>> quick_apps;
  // Bumped on every change so views can tell when to rebuild.
  uint64_t revision = 1;

  // Stable disk IDs; indices refer to the Slint device-tool catalogue.
  inline static const std::vector<std::string> tool_ids{
      "file", "terminal", "restart", "port", "watch", "wake", "shutdown"};
  std::vector<int> tool_order{0, 1, 2, 3, 4, 5, 6};

  struct WakeTarget { std::string ip = "255.255.255.255", port = "9"; };
  std::map<std::string, WakeTarget> wake_targets;

  bool MoveTool(int index, int step) {
    if ((step != -1 && step != 1) || index < 0 || index >= static_cast<int>(tool_order.size())) return false;
    const int target = index + step;
    if (target < 0 || target >= static_cast<int>(tool_order.size())) return false;
    return MoveToolTo(index, target);
  }
  bool MoveToolTo(int index, int target) {
    if (index < 0 || target < 0 || index >= static_cast<int>(tool_order.size()) ||
        target >= static_cast<int>(tool_order.size()) || index == target) return false;
    const int value = tool_order[index];
    tool_order.erase(tool_order.begin() + index);
    tool_order.insert(tool_order.begin() + target, value);
    if (Save()) return true;
    tool_order.erase(tool_order.begin() + target);
    tool_order.insert(tool_order.begin() + index, value);
    return false;
  }

  void Open(std::filesystem::path path) {
    path_ = std::move(path);
    std::ifstream file(path_, std::ios::binary);
    if (!file) return;
    try {
      const auto json = nlohmann::json::parse(file);
      if (!json.is_object()) return;
      if (const auto settings = json.find("wake_targets"); settings != json.end() && settings->is_object()) {
        for (const auto& [id, target] : settings->items()) {
          if (!ValidId(id) || !target.is_object()) continue;
          const auto ip = target.find("ip"), port = target.find("port");
          if (ip != target.end() && ip->is_string() && port != target.end() && port->is_string()) {
            const auto& address = ip->get_ref<const std::string&>();
            const auto& service = port->get_ref<const std::string&>();
            if (address.size() <= 15 && service.size() <= 5) wake_targets[id] = {address, service};
          }
        }
      }
      if (const auto list = json.find("tool_order"); list != json.end() && list->is_array()) {
        std::vector<int> restored;
        for (const auto& item : *list) {
          if (!item.is_string()) continue;
          const auto it = std::find(tool_ids.begin(), tool_ids.end(), item.get_ref<const std::string&>());
          const int index = static_cast<int>(it - tool_ids.begin());
          if (it != tool_ids.end() && std::find(restored.begin(), restored.end(), index) == restored.end()) restored.push_back(index);
        }
        for (int index = 0; index < static_cast<int>(tool_ids.size()); ++index)
          if (std::find(restored.begin(), restored.end(), index) == restored.end()) restored.push_back(index);
        tool_order = std::move(restored);
      }
      allow_remote_control = json.value("allow_remote_control", true);
      verify_mode = json.value("verify_mode", 1) == 0 ? 0 : 1;
      locked = json.value("locked", false);
      if (const auto list = json.find("favorites"); list != json.end() && list->is_array()) {
        for (const auto& entry : *list) {
          if (!entry.is_object()) continue;
          Favorite favorite{entry.value("id", std::string{}), entry.value("name", std::string{}),
                            entry.value("secret", std::string{})};
          if (ValidId(favorite.id) && !Find(favorite.id)) favorites.push_back(std::move(favorite));
        }
      }
      if (const auto apps = json.find("quick_apps"); apps != json.end() && apps->is_object()) {
        for (const auto& [device, list] : apps->items()) {
          if (!ValidId(device) || !list.is_array()) continue;
          auto& target = quick_apps[device];
          for (const auto& entry : list) {
            if (!entry.is_object() || target.size() >= kMaxQuickApps) continue;
            QuickApp app{entry.value("id", std::string{}), entry.value("name", std::string{}),
                         entry.value("icon", std::string{})};
            if (!app.id.empty() && !app.name.empty()) target.push_back(std::move(app));
          }
        }
      }
    } catch (const std::exception&) {
      // A damaged file is left in place; defaults apply until the next save.
    }
  }

  bool Save() {
    ++revision;
    if (path_.empty()) return false;
    nlohmann::json json{{"allow_remote_control", allow_remote_control},
                        {"verify_mode", verify_mode},
                        {"locked", locked},
                        {"favorites", nlohmann::json::array()},
                        {"quick_apps", nlohmann::json::object()}};
    for (int index : tool_order) json["tool_order"].push_back(tool_ids.at(index));
    for (const auto& [id, target] : wake_targets)
      json["wake_targets"][id] = {{"ip", target.ip}, {"port", target.port}};
    for (const auto& favorite : favorites)
      json["favorites"].push_back(
          {{"id", favorite.id}, {"name", favorite.name}, {"secret", favorite.secret}});
    for (const auto& [device, apps] : quick_apps) {
      auto list = nlohmann::json::array();
      for (const auto& app : apps)
        list.push_back({{"id", app.id}, {"name", app.name}, {"icon", app.icon}});
      json["quick_apps"][device] = std::move(list);
    }
    std::error_code error;
    std::filesystem::create_directories(path_.parent_path(), error);
    const auto temporary = path_.string() + ".tmp";
    {
      std::ofstream file(temporary, std::ios::binary | std::ios::trunc);
      if (!file) return false;
      file << json.dump(1);
      if (!file) return false;
    }
    std::filesystem::rename(temporary, path_, error);
    if (error) {
      std::filesystem::remove(temporary, error);
      return false;
    }
    return true;
  }

  static bool ValidId(const std::string& id) {
    return id.size() == 9 && std::all_of(id.begin(), id.end(), [](unsigned char c) {
      return c >= '0' && c <= '9';
    });
  }

  Favorite* Find(const std::string& id) {
    const auto found = std::find_if(favorites.begin(), favorites.end(),
                                    [&](const Favorite& item) { return item.id == id; });
    return found == favorites.end() ? nullptr : &*found;
  }
  bool IsFavorite(const std::string& id) { return Find(id) != nullptr; }

  // Adds or updates. An empty passcode keeps the one already stored.
  void Upsert(const std::string& id, const std::string& passcode, const std::string& name) {
    Favorite* favorite = Find(id);
    if (!favorite) {
      favorites.push_back({id, name, {}});
      favorite = &favorites.back();
    } else {
      favorite->name = name;
    }
    if (!passcode.empty()) favorite->secret = ProtectSecret(passcode);
    Save();
  }

  void Remove(const std::string& id) {
    favorites.erase(std::remove_if(favorites.begin(), favorites.end(),
                                   [&](const Favorite& item) { return item.id == id; }),
                    favorites.end());
    Save();
  }

  static constexpr std::size_t kMaxQuickApps = 48;

 private:
  std::filesystem::path path_;
};

}  // namespace crossdesk::shell
