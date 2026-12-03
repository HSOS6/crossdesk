#pragma once
#include <nlohmann/json.hpp>
#include <string_view>

namespace crossdesk {
struct UserSessionToolRoute {
  nlohmann::json action;
  bool port_forward = false;
  bool automation = false;
  bool IsTool() const { return port_forward || automation; }
};
// Classification only: the caller must still validate controller authorization,
// IPC epoch and user-session readiness before forwarding or executing anything.
inline UserSessionToolRoute ClassifyUserSessionToolControl(
    std::string_view bytes, bool native_control, bool web_control) {
  UserSessionToolRoute route;
  route.port_forward = native_control && bytes.size() >= 4 &&
      bytes.size() <= 8400 && bytes.substr(0, 4) == "PF1:";
  if (!route.port_forward && (native_control || web_control) && bytes.size() <= 100000)
    route.action = nlohmann::json::parse(bytes.begin(), bytes.end(), nullptr, false);
  if (route.action.is_object()) {
    const auto type = route.action.value("type", nlohmann::json{});
    const auto method = route.action.value("method", nlohmann::json{});
    route.automation = type == "automation" &&
        (method == "terminal_sessions" || method == "terminal_pty" ||
         method == "terminal" || method == "apps");
  }
  return route;
}
} // namespace crossdesk
