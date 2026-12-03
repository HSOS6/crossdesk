/*
 * Controller side of the host "system" operations.
 *
 * The host advertises what it can do in host_info
 * ("system_operations_version": 1, "supports_system_operations": [...]) and
 * executes requests sent on the reliable control stream:
 *
 *   {"type":"automation","version":1,"id":N,"method":"system",
 *    "arguments":{"operation":"reboot"}}
 *
 * It answers with {"type":"automation_result","version":1,"id":N,"ok":bool,
 * "result":{...}|"error":"CODE"}. IDs increase for the lifetime of a session,
 * which is what the host requires to reject replays.
 *
 * Nothing here trusts the peer beyond booleans and the operation names listed
 * below; unknown names, wrong types and unmatched IDs are ignored.
 */

#ifndef _SYSTEM_OPERATION_STATE_H_
#define _SYSTEM_OPERATION_STATE_H_

#include <cstdint>
#include <string>
#include <vector>

#include <nlohmann/json.hpp>

namespace crossdesk::gui_detail {

enum class SystemOperationKind {
  none,
  status,
  lock,
  lock_on_disconnect,
  speaker_mute,
  reboot,
  shutdown,
};

inline const char* SystemOperationName(SystemOperationKind kind) {
  switch (kind) {
    case SystemOperationKind::status: return "status";
    case SystemOperationKind::lock: return "lock";
    case SystemOperationKind::lock_on_disconnect: return "lock_on_disconnect";
    case SystemOperationKind::speaker_mute: return "speaker_mute";
    case SystemOperationKind::reboot: return "reboot";
    case SystemOperationKind::shutdown: return "shutdown";
    case SystemOperationKind::none: break;
  }
  return "";
}

inline SystemOperationKind ParseSystemOperationKind(const std::string& name) {
  for (const auto kind :
       {SystemOperationKind::status, SystemOperationKind::lock,
        SystemOperationKind::lock_on_disconnect, SystemOperationKind::speaker_mute,
        SystemOperationKind::reboot, SystemOperationKind::shutdown})
    if (name == SystemOperationName(kind)) return kind;
  return SystemOperationKind::none;
}

// One session's view of the host operations. The owner serializes access:
// transport callbacks apply advertisements and replies, the UI thread starts
// requests and reads the state.
struct SystemOperationState {
  struct Pending {
    uint32_t id = 0;
    SystemOperationKind kind = SystemOperationKind::none;
    bool enabled = false;
    bool restore_on_disconnect = true;
    uint64_t tick = 0;
  };
  struct Outcome {
    SystemOperationKind kind = SystemOperationKind::none;
    bool ok = false;
    bool enabled = false;
    // Empty, or a short upper-case host code such as SYSTEM_OPERATION_FAILED.
    std::string error;
  };

  static constexpr size_t kMaxPending = 8;
  static constexpr uint64_t kTimeoutMs = 5000;

  // Advertised by the host.
  bool supports_status = false;
  bool supports_lock = false;
  bool supports_lock_on_disconnect = false;
  bool supports_speaker_mute = false;
  bool supports_reboot = false;
  bool supports_shutdown = false;
  // Set when a fresh advertisement arrives; the UI thread then asks for status.
  bool status_wanted = false;

  // Confirmed by the host.
  bool lock_on_disconnect = false;
  bool speaker_muted = false;
  // Controller preference sent with every mute request.
  bool speaker_restore = true;

  uint32_t next_id = 0;
  std::vector<Pending> pending;
  // Each finished request is reported once: the UI compares the serial.
  uint32_t outcome_serial = 0;
  Outcome outcome;

  bool Supports(SystemOperationKind kind) const {
    switch (kind) {
      case SystemOperationKind::status: return supports_status;
      case SystemOperationKind::lock: return supports_lock;
      case SystemOperationKind::lock_on_disconnect: return supports_lock_on_disconnect;
      case SystemOperationKind::speaker_mute: return supports_speaker_mute;
      case SystemOperationKind::reboot: return supports_reboot;
      case SystemOperationKind::shutdown: return supports_shutdown;
      case SystemOperationKind::none: break;
    }
    return false;
  }

  bool Busy(SystemOperationKind kind) const {
    for (const auto& request : pending)
      if (request.kind == kind) return true;
    return false;
  }

  // The transport is gone: capabilities and requests die with it. The mute
  // preference is the user's and survives.
  void Disconnected() {
    const bool restore = speaker_restore;
    const uint32_t id = next_id;
    const uint32_t serial = outcome_serial;
    *this = {};
    speaker_restore = restore;
    next_id = id;
    outcome_serial = serial;
  }

  // Reads host_info. A host that omits the extension supports nothing.
  void ApplyAdvertisement(const nlohmann::json& message) {
    supports_status = supports_lock = supports_lock_on_disconnect = false;
    supports_speaker_mute = supports_reboot = supports_shutdown = false;
    if (!message.is_object()) return;
    const auto info = message.find("host_info");
    if (info == message.end() || !info->is_object()) return;
    const auto version = info->find("system_operations_version");
    const auto list = info->find("supports_system_operations");
    if (version == info->end() || !version->is_number_integer() || *version != 1 ||
        list == info->end() || !list->is_array() || list->size() > 32)
      return;
    for (const auto& item : *list) {
      if (!item.is_string()) continue;
      switch (ParseSystemOperationKind(item.get<std::string>())) {
        case SystemOperationKind::status: supports_status = true; break;
        case SystemOperationKind::lock: supports_lock = true; break;
        case SystemOperationKind::lock_on_disconnect: supports_lock_on_disconnect = true; break;
        case SystemOperationKind::speaker_mute: supports_speaker_mute = true; break;
        case SystemOperationKind::reboot: supports_reboot = true; break;
        case SystemOperationKind::shutdown: supports_shutdown = true; break;
        case SystemOperationKind::none: break;
      }
    }
    status_wanted = supports_status;
  }

  // Registers a request and returns its wire form, or an empty string when the
  // host did not advertise the operation or the same one is still in flight.
  std::string Begin(SystemOperationKind kind, bool enabled, bool restore_on_disconnect,
                    uint64_t now_tick) {
    Expire(now_tick);
    if (!Supports(kind) || Busy(kind) || pending.size() >= kMaxPending ||
        next_id == UINT32_MAX)
      return {};
    Pending request;
    request.id = ++next_id;
    request.kind = kind;
    request.enabled = enabled;
    request.restore_on_disconnect = restore_on_disconnect;
    request.tick = now_tick;
    nlohmann::json arguments{{"operation", SystemOperationName(kind)}};
    if (kind == SystemOperationKind::lock_on_disconnect ||
        kind == SystemOperationKind::speaker_mute)
      arguments["enabled"] = enabled;
    if (kind == SystemOperationKind::speaker_mute)
      arguments["restore_on_disconnect"] = restore_on_disconnect;
    pending.push_back(request);
    return nlohmann::json{{"type", "automation"}, {"version", 1}, {"id", request.id},
        {"method", "system"}, {"arguments", std::move(arguments)}}.dump();
  }

  // The frame never left: forget the request without reporting an outcome.
  void Abandon(SystemOperationKind kind) {
    for (auto it = pending.begin(); it != pending.end(); ++it)
      if (it->kind == kind) {
        pending.erase(it);
        return;
      }
  }

  // Applies one automation_result. Returns false for anything that is not a
  // well-formed reply to a request of this session.
  bool Complete(const nlohmann::json& reply) {
    if (!reply.is_object()) return false;
    const auto type = reply.find("type");
    const auto version = reply.find("version");
    const auto id = reply.find("id");
    const auto ok = reply.find("ok");
    if (type == reply.end() || !type->is_string() || *type != "automation_result" ||
        version == reply.end() || !version->is_number_integer() || *version != 1 ||
        id == reply.end() || !id->is_number_unsigned() || ok == reply.end() ||
        !ok->is_boolean())
      return false;
    const auto value = id->get<uint64_t>();
    if (value == 0 || value > UINT32_MAX) return false;
    auto request = pending.begin();
    while (request != pending.end() && request->id != value) ++request;
    if (request == pending.end()) return false;
    const Pending done = *request;
    pending.erase(request);

    bool success = ok->get<bool>();
    std::string error;
    const auto result = reply.find("result");
    if (success && (result == reply.end() || !result->is_object())) success = false;
    if (success && done.kind == SystemOperationKind::status) {
      const auto lock = result->find("lock_on_disconnect");
      if (lock != result->end() && lock->is_boolean()) lock_on_disconnect = lock->get<bool>();
      const auto muted = result->find("speaker_muted_by_remote");
      if (muted != result->end() && muted->is_boolean()) speaker_muted = muted->get<bool>();
      return true;  // A refresh, not a user action: no outcome to announce.
    }
    if (success) {
      const auto accepted = result->find("accepted");
      success = accepted != result->end() && accepted->is_boolean() && accepted->get<bool>();
    } else {
      const auto code = reply.find("error");
      if (code != reply.end() && code->is_string()) {
        const auto text = code->get<std::string>();
        if (!text.empty() && text.size() <= 48 &&
            text.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") == std::string::npos)
          error = text;
      }
    }
    if (done.kind == SystemOperationKind::status) return true;
    if (success && done.kind == SystemOperationKind::lock_on_disconnect)
      lock_on_disconnect = done.enabled;
    if (success && done.kind == SystemOperationKind::speaker_mute) {
      speaker_muted = done.enabled;
      speaker_restore = done.restore_on_disconnect;
    }
    Report(done, success, std::move(error));
    return true;
  }

  // Drops requests the host never answered. Power operations usually take the
  // transport down before their reply, so their silence is not a failure.
  void Expire(uint64_t now_tick) {
    for (auto it = pending.begin(); it != pending.end();) {
      if (now_tick - it->tick < kTimeoutMs) {
        ++it;
        continue;
      }
      const Pending done = *it;
      it = pending.erase(it);
      if (done.kind == SystemOperationKind::lock_on_disconnect ||
          done.kind == SystemOperationKind::speaker_mute ||
          done.kind == SystemOperationKind::lock)
        Report(done, false, "NO_REPLY");
    }
  }

 private:
  void Report(const Pending& request, bool ok, std::string error) {
    outcome.kind = request.kind;
    outcome.ok = ok;
    outcome.enabled = request.enabled;
    outcome.error = std::move(error);
    ++outcome_serial;
  }
};

}  // namespace crossdesk::gui_detail

#endif
