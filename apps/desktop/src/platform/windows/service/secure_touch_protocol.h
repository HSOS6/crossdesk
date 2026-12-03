#pragma once
#include <nlohmann/json.hpp>
#include "../../../gui/features/input/remote_touch_state.h"

namespace crossdesk {
inline constexpr char kSecureTouchCommandPrefix[] = "secure-input-touch:";
// The service overwrites desktop/process identity after authenticating the pipe.
struct SecureTouchRequest {
  std::string operation, owner;
  TouchFrame frame;
  TouchGeometry geometry;
};
inline nlohmann::json EncodeSecureTouchRequest(const SecureTouchRequest& r) {
  nlohmann::json contacts = nlohmann::json::array();
  for (const auto& c : r.frame.contacts)
    contacts.push_back({{"id",c.id},{"x",c.x},{"y",c.y},{"phase",int(c.phase)}});
  return {{"operation",r.operation},{"owner",r.owner},{"seq",r.frame.seq},
          {"display_id",r.frame.display_id},{"cancel",r.frame.cancel},{"contacts",contacts},
          {"geometry",{{"display_id",r.geometry.display_id},{"left",r.geometry.left},
           {"top",r.geometry.top},{"width",r.geometry.width},{"height",r.geometry.height}}}};
}
inline bool DecodeSecureTouchRequest(const nlohmann::json& j, SecureTouchRequest& r) {
  try {
    r = {};
    r.operation = j.at("operation").get<std::string>();
    r.owner = j.at("owner").get<std::string>();
    if (r.owner.size() > 256 || (r.operation != "query" && r.owner.empty())) return false;
    if (r.operation == "query" || r.operation == "release") return true;
    if (r.operation != "frame") return false;
    if (!j.at("seq").is_number_unsigned() || j.at("seq").get<uint64_t>() > UINT32_MAX) return false;
    r.frame.seq = j.at("seq").get<uint32_t>();
    r.frame.display_id = j.at("display_id").get<int>();
    r.frame.cancel = j.at("cancel").get<bool>();
    const auto& contacts = j.at("contacts");
    if (!contacts.is_array() || contacts.size() > 10) return false;
    for (const auto& c : contacts) {
      const int phase = c.at("phase").get<int>();
      if (phase < 0 || phase > 2) return false;
      r.frame.contacts.push_back({c.at("id").get<int>(),c.at("x").get<int>(),c.at("y").get<int>(),TouchPhase(phase)});
    }
    const auto& g = j.at("geometry");
    r.geometry = {g.at("display_id").get<int>(),g.at("left").get<int>(),g.at("top").get<int>(),g.at("width").get<int>(),g.at("height").get<int>()};
    // Bound arithmetic before the coordinate adapter (including negative origins).
    if (!r.frame.cancel && (r.geometry.width <= 0 || r.geometry.height <= 0 ||
        int64_t(r.geometry.left) + r.geometry.width > INT32_MAX ||
        int64_t(r.geometry.top) + r.geometry.height > INT32_MAX)) return false;
    return ValidTouchFrame(r.frame);
  } catch (...) { return false; }
}
} // namespace crossdesk
