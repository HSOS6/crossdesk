#pragma once
#include <atomic>
#include <chrono>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <vector>
#include <nlohmann/json.hpp>

namespace crossdesk::quick_apps {
constexpr size_t kMaxApps = 128;
constexpr size_t kMaxReplyBytes = 65536;
struct Entry {
  std::string id, name, icon;
  // Host-only fields. Never accept these from the controller.
  std::string shortcut, target, arguments, directory;
};
inline bool ValidId(const std::string& id) {
  return id.size() == 35 && id.substr(0, 3) == "qa-" &&
      id.find_first_not_of("0123456789abcdef", 3) == std::string::npos;
}
struct Command {
  bool list = false;
  std::string app;
  bool icon = false;
  static std::optional<Command> Parse(const nlohmann::json& args) {
    if (!args.is_object() || !args.contains("operation") ||
        !args["operation"].is_string()) return {};
    const auto op = args["operation"].get<std::string>();
    if (op == "list" && args.size() == 1) return Command{true, {}};
    if ((op == "launch" || op == "icon") && args.size() == 2 && args.contains("app_id") &&
        args["app_id"].is_string()) {
      auto app = args["app_id"].get<std::string>();
      if (ValidId(app)) return Command{false, std::move(app), op == "icon"};
    }
    return {};
  }
};
// Protected by RemoteSession::quick_apps_mutex_. Responses never execute code;
// they are bounded display data correlated to a single outstanding request.
class State {
 public:
  using Clock = std::chrono::steady_clock;
  uint64_t pending = 0;
  int64_t transport_stamp = 0;
  bool listing = false;
  bool icon_request = false;
  std::string icon_app, icon_data;
  bool accepted = false;
  uint64_t revision = 0;
  std::string error;
  std::vector<Entry> apps;
  Clock::time_point deadline{};
  nlohmann::json Begin(bool list, const std::string& app = {}, bool icon = false) {
    static std::atomic<uint64_t> sequence{0x100000000ULL};
    pending = ++sequence;
    listing = list;
    icon_request = icon; icon_app = app; icon_data.clear();
    accepted = false;
    error.clear();
    if (list) apps.clear();
    deadline = Clock::now() + std::chrono::seconds(12);
    nlohmann::json args{{"operation", list ? "list" : icon ? "icon" : "launch"}};
    if (!list) args["app_id"] = app;
    return {{"type", "automation"}, {"version", 1}, {"id", pending},
            {"method", "apps"}, {"arguments", args}};
  }
  void Fail(const std::string& reason) {
    pending = 0; error = reason; accepted = false; ++revision;
  }
  void Poll(bool connected, Clock::time_point now = Clock::now()) {
    if (pending && !connected) Fail("DISCONNECTED");
    else if (pending && now >= deadline) Fail("REQUEST_EXPIRED");
  }
  bool Complete(const nlohmann::json& reply) {
    if (!pending || !reply.is_object() || reply.value("version", nlohmann::json{}) != 1 ||
        reply.value("id", nlohmann::json{}) != pending) return false;
    if (!reply.contains("ok") || !reply["ok"].is_boolean()) { Fail("INVALID_REPLY"); return true; }
    if (!reply["ok"].get<bool>()) {
      const auto code = reply.value("error", nlohmann::json{});
      Fail(code.is_string() && code.get_ref<const std::string&>().size() <= 64
          ? code.get<std::string>() : "REQUEST_FAILED"); return true;
    }
    const auto result = reply.value("result", nlohmann::json{});
    if (!result.is_object()) { Fail("INVALID_REPLY"); return true; }
    if (listing) {
      const auto rows = result.value("apps", nlohmann::json{});
      if (!rows.is_array() || rows.size() > kMaxApps) { Fail("INVALID_REPLY"); return true; }
      std::vector<Entry> next;
      std::map<std::string, bool> seen;
      for (const auto& row : rows) {
        if (!row.is_object() || !row.contains("id") || !row["id"].is_string() ||
            !row.contains("name") || !row["name"].is_string()) { Fail("INVALID_REPLY"); return true; }
        Entry e; e.id = row["id"].get<std::string>(); e.name = row["name"].get<std::string>();
        if (!ValidId(e.id) || e.name.empty() || e.name.size() > 240 ||
            e.name.find_first_of("\r\n\t") != std::string::npos ||
            e.name.find('\0') != std::string::npos || !seen.emplace(e.id, true).second) {
          Fail("INVALID_REPLY"); return true;
        }
        next.push_back(std::move(e));
      }
      apps = std::move(next);
    } else if (icon_request) {
      const auto icon = result.value("icon", nlohmann::json{});
      if (!icon.is_string()) { Fail("INVALID_REPLY"); return true; }
      icon_data = icon.get<std::string>();
      if (!icon_data.empty() && (icon_data.size() != 5464 || icon_data.substr(5462) != "==" ||
          icon_data.substr(0, 5462).find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/") != std::string::npos)) {
        icon_data.clear(); Fail("INVALID_REPLY"); return true;
      }
    } else if (result.value("accepted", nlohmann::json{}) != true) {
      Fail("LAUNCH_FAILED"); return true;
    }
    pending = 0; accepted = true; ++revision; return true;
  }
};
} // namespace crossdesk::quick_apps
