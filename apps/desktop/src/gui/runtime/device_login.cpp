#include "runtime/device_login.h"

#include <algorithm>
#include <cstring>

#include "rd_log.h"
#include "runtime/trusted_devices.h"

namespace crossdesk {
int DeviceLogin::Exchange(MiniRtcSignalExchangeStage stage, const nlohmann::json& message,
    const TrustedDevices* identity, char* response, size_t capacity) {
  auto output = [&](const nlohmann::json& reply) {
    const auto text = reply.dump();
    if (text.empty() || text.size() > capacity) return -1;
    std::memcpy(response, text.data(), text.size());
    return static_cast<int>(text.size());
  };
  if (stage == MiniRtcSignalExchangeStage::PrepareLogin) {
    phase_ = Phase::Idle;
    used_password_ = false;
    key_auth_rejected_ = false;
    password_.clear();
    request_ = message;
    if (!identity) return -1;  // Never fall back when local key storage fails.
    auto expected = Recovery::RegisterOnce;
    const auto login = recovery_.compare_exchange_strong(expected, Recovery::Idle)
        ? std::string{} : message.at("user_id").get<std::string>();
    const auto at = login.find('@');
    request_["user_id"] = login.substr(0, at);
    if (at != std::string::npos) password_ = login.substr(at + 1);
    request_["device_key"] = {{"version", 1}, {"public_key", identity->PublicKey()}};
    request_.erase("reconnect_token");
    request_.erase("reconnect_version");
    LOG_INFO("DeviceLogin prepare: user=[{}] password_present={} key=[{}]",
             request_["user_id"].get<std::string>(), !password_.empty(),
             identity->PublicKey().substr(0, 12));
    phase_ = Phase::AwaitingChallenge;
    return output(request_);
  }
  if (!Pending()) return 0;
  const auto type = message.value("type", "");
  if (type == "login_challenge") {
    LOG_INFO("DeviceLogin challenge: id=[{}] password_required={}",
             message.value("user_id", std::string()),
             message.value("password_required", false));
    if (!identity || phase_ != Phase::AwaitingChallenge || message.at("device_key_version") != 1 ||
        message.at("user_id") != request_.at("user_id")) return -1;
    const auto nonce = message.at("nonce").get<std::string>();
    if (nonce.size() != 64 || !std::all_of(nonce.begin(), nonce.end(),
        [](char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'); }))
      return -1;
    const auto id = request_.at("user_id").get<std::string>();
    auto reply = request_;
    used_password_ = message.at("password_required").get<bool>();
    if (used_password_) {
      if (id.empty() || id.rfind("C-", 0) == 0 || password_.empty()) return -1;
      reply["user_id"] = id + "@" + password_;
    }
    const auto transcript = nlohmann::json::array(
        {"crossdesk.device-login.v1", id, identity->PublicKey(), nonce}).dump();
    reply["device_key"]["nonce"] = nonce;
    reply["device_key"]["signature"] = identity->Sign(transcript);
    phase_ = Phase::AwaitingResult;
    password_.clear();
    return output(reply);
  }
  if (type == "login") {
    const auto status = message.value("status", std::string());
    const auto error_code = message.value("error_code", std::string());
    if (status != "success") {
      // A rejected device key means the server has a different signing key bound
      // to this cached device id (for example after the identity was copied to a
      // new install folder). The caller re-registers instead of retrying forever.
      key_auth_rejected_ = error_code == "AUTHENTICATION_FAILED" ||
                           error_code == "DEVICE_KEY_REQUIRED";
      LOG_WARN("DeviceLogin result: status=[{}] reason=[{}] error_code=[{}]",
               status, message.value("reason", std::string()), error_code);
    }
    if (status == "success") {
      if (phase_ != Phase::AwaitingResult || message.value("device_key_version", 0) != 1) return -1;
      const auto assigned = message.at("user_id").get<std::string>();
      const auto expected = request_.at("user_id").get<std::string>();
      if (assigned.empty() || (!expected.empty() && assigned != expected)) return -1;
      recovery_ = Recovery::Idle;
    }
    if (message.at("status") == "fail" &&
        message.value("error_code", "") == "AUTHENTICATION_FAILED" &&
        !request_.at("user_id").get_ref<const std::string&>().empty()) {
      auto expected = Recovery::Idle;
      recovery_.compare_exchange_strong(expected, Recovery::Rejected);
    }
    password_.clear();
    request_.clear();
    phase_ = Phase::Idle;
  }
  return 0;
}
}  // namespace crossdesk
