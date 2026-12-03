#pragma once
#include <cstdint>
#include <optional>
#include <string>
#include <nlohmann/json.hpp>

namespace crossdesk {
struct SystemOperationRequest {
  std::string operation;
  bool enabled = false;
  bool restore_on_disconnect = true;
  static std::optional<SystemOperationRequest> Parse(const nlohmann::json& arguments) {
    if (!arguments.is_object() || !arguments.contains("operation") ||
        !arguments["operation"].is_string()) return std::nullopt;
    SystemOperationRequest result;
    result.operation = arguments["operation"].get<std::string>();
    const bool boolean = result.operation == "speaker_mute" ||
                         result.operation == "lock_on_disconnect";
    if (result.operation != "status" && result.operation != "lock" &&
        result.operation != "send_sas" && result.operation != "reboot" &&
        result.operation != "shutdown" && !boolean) return std::nullopt;
    if (boolean) {
      if (!arguments.contains("enabled") || !arguments["enabled"].is_boolean())
        return std::nullopt;
      result.enabled = arguments["enabled"].get<bool>();
    }
    if (arguments.contains("restore_on_disconnect")) {
      if (result.operation != "speaker_mute" ||
          !arguments["restore_on_disconnect"].is_boolean()) return std::nullopt;
      result.restore_on_disconnect = arguments["restore_on_disconnect"].get<bool>();
    }
    for (auto it = arguments.begin(); it != arguments.end(); ++it)
      if (it.key() != "operation" && !(boolean && it.key() == "enabled") &&
          !(result.operation == "speaker_mute" && it.key() == "restore_on_disconnect"))
        return std::nullopt;
    return result;
  }
};
}  // namespace crossdesk
