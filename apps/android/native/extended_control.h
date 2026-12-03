#pragma once

#include <cstdint>
#include <limits>
#include <set>
#include <string>
#include <nlohmann/json.hpp>
#include <preview_subscription.h>

namespace crossdesk::android_controller {
// This is deliberately NOT a generic JSON/shell bridge. Only bounded system
// operations and the existing stream subscription protocol cross JNI.
inline bool OnlyKeys(const nlohmann::json& value, const std::set<std::string>& keys) {
  if (!value.is_object()) return false;
  for (const auto& item : value.items()) if (!keys.count(item.key())) return false;
  return true;
}
inline bool PositiveId(const nlohmann::json& value) {
  if (!value.is_number_integer()) return false;
  try { const auto id = value.get<int64_t>(); return id > 0 && id <= UINT32_MAX; }
  catch (...) { return false; }
}
inline bool ValidExtendedRequest(const nlohmann::json& value) {
  try {
    if (!value.is_object() || !value.at("type").is_string()) return false;
    if (value.at("type") == "deskhub_preview") {
      if (!OnlyKeys(value, {"type", "version", "request_id", "fps", "quality",
          "frame_rate", "preference", "audio", "width", "height", "max_bitrate_bps"})) return false;
      const auto parsed = PreviewSubscription::Parse(value);
      return parsed && parsed->version == 2 && value.at("audio").is_boolean();
    }
    if (value.at("type") != "automation" || !OnlyKeys(value,
        {"type", "version", "id", "method", "arguments"}) ||
        !value.at("version").is_number_integer() || value.at("version") != 1 ||
        !PositiveId(value.at("id")) || !value.at("method").is_string()) return false;
    if (value.at("method") == "capabilities")
      return !value.contains("arguments") || (value.at("arguments").is_object() && value.at("arguments").empty());
    if (value.at("method") == "apps") {
      const auto& a=value.at("arguments");
      if (!a.is_object() || !a.at("operation").is_string()) return false;
      const auto operation=a.at("operation").get<std::string>();
      if (operation=="list") return OnlyKeys(a,{"operation"});
      if (operation!="launch" || !OnlyKeys(a,{"operation","app_id"}) || !a.at("app_id").is_string()) return false;
      const auto app=a.at("app_id").get<std::string>();
      return app.size()==35 && app.compare(0,3,"qa-")==0 &&
          app.find_first_not_of("0123456789abcdef",3)==std::string::npos;
    }
    if (value.at("method") == "terminal_pty") {
      const auto& a=value.at("arguments");
      if (!a.is_object() || !a.at("operation").is_string() || !PositiveId(a.at("session"))) return false;
      const auto op=a.at("operation").get<std::string>();
      if (op=="start" || op=="resize") {
        if (!OnlyKeys(a,{"operation","session","columns","rows"}) ||
            !a.at("columns").is_number_integer() || !a.at("rows").is_number_integer()) return false;
        const auto columns=a.at("columns").get<int64_t>(), rows=a.at("rows").get<int64_t>();
        return columns>=2 && columns<=500 && rows>=2 && rows<=300 &&
            (op!="start" || a.at("session")==value.at("id"));
      }
      if (op=="poll" || op=="close") return OnlyKeys(a,{"operation","session"});
      if (op!="input" || !OnlyKeys(a,{"operation","session","bytes"}) ||
          !a.at("bytes").is_array() || a.at("bytes").empty() || a.at("bytes").size()>16384) return false;
      for (const auto& byte:a.at("bytes")) {
        if (!byte.is_number_integer()) return false;
        const auto n=byte.get<int64_t>(); if(n<0 || n>255)return false;
      }
      return true;
    }
    if (value.at("method") != "system") return false;
    const auto& arguments = value.at("arguments");
    if (!arguments.is_object() || !arguments.at("operation").is_string()) return false;
    const auto operation = arguments.at("operation").get<std::string>();
    if (operation == "status" || operation == "lock" || operation == "send_sas" ||
        operation == "reboot" || operation == "shutdown")
      return OnlyKeys(arguments, {"operation"});
    if (operation == "lock_on_disconnect")
      return OnlyKeys(arguments, {"operation", "enabled"}) && arguments.at("enabled").is_boolean();
    if (operation == "speaker_mute")
      return OnlyKeys(arguments, {"operation", "enabled", "restore_on_disconnect"}) &&
          arguments.at("enabled").is_boolean() &&
          (!arguments.contains("restore_on_disconnect") || arguments.at("restore_on_disconnect").is_boolean());
    return false;
  } catch (...) { return false; }
}
inline bool ValidExtendedReply(const nlohmann::json& value) {
  try {
    if (!value.is_object() || !value.at("type").is_string() ||
        !value.at("version").is_number_integer()) return false;
    if (value.at("type") == "touch_input_status") {
      if (!OnlyKeys(value, {"type", "version", "seq", "accepted", "error", "win32_error", "route"}) ||
          (value.contains("win32_error")&&(!value["win32_error"].is_number_integer()||value["win32_error"].get<int64_t>()<0||value["win32_error"].get<int64_t>()>UINT32_MAX)) ||
          (value.contains("route")&&value["route"]!="local"&&value["route"]!="service") ||
          value.at("version") != 1 || !PositiveId(value.at("seq")) ||
          !value.at("accepted").is_boolean() || !value.at("error").is_string()) return false;
      const auto error = value.at("error").get<std::string>();
      return value.at("accepted").get<bool>() ? error.empty() :
          (error == "DISPLAY_UNAVAILABLE" || error == "TOUCH_INPUT_UNAVAILABLE");
    }
    if (value.at("type") == "automation_result")
      return value.at("version") == 1 && PositiveId(value.at("id")) && value.at("ok").is_boolean();
    if (value.at("type") == "deskhub_preview_status")
      return (value.at("version") == 1 || value.at("version") == 2) &&
          PositiveId(value.at("request_id")) && value.at("accepted").is_boolean();
    return false;
  } catch (...) { return false; }
}
} // namespace crossdesk::android_controller
