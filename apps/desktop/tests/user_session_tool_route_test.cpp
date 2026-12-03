#include "runtime/user_session_tool_route.h"
#include "runtime/mirror_epoch_policy.h"
#include <cassert>
#include <iostream>
#include <string>

using crossdesk::ClassifyUserSessionToolControl;
using Json = nlohmann::json;

int main() {
  const std::string pf = "PF1:" + std::string(8396, 'x');
  assert(ClassifyUserSessionToolControl(pf, true, false).port_forward);
  assert(!ClassifyUserSessionToolControl(pf + "x", true, false).IsTool());
  assert(!ClassifyUserSessionToolControl(pf, false, true).IsTool());
  assert(!ClassifyUserSessionToolControl(pf, false, false).IsTool());
  assert(!ClassifyUserSessionToolControl("PF1", true, false).IsTool());
  for (const char* method : {"terminal_sessions", "terminal_pty", "terminal", "apps"}) {
    auto wire = Json{{"type", "automation"}, {"method", method}}.dump();
    assert(ClassifyUserSessionToolControl(wire, true, false).automation);
    assert(ClassifyUserSessionToolControl(wire, false, true).automation);
    assert(!ClassifyUserSessionToolControl(wire, false, false).IsTool());
    wire.resize(100000, ' ');
    assert(ClassifyUserSessionToolControl(wire, true, false).automation);
    wire.push_back(' ');
    assert(!ClassifyUserSessionToolControl(wire, true, false).IsTool());
  }
  for (const char* wire : {"", "{", "null", "[]", "true", "42",
      R"({"type":"automation","method":"system"})",
      R"({"type":"automation","method":"capabilities"})",
      R"({"type":"automation","method":null})",
      R"({"type":[],"method":"terminal_pty"})",
      R"({"type":"system","method":"terminal"})"})
    assert(!ClassifyUserSessionToolControl(wire, true, false).IsTool());
  // Existing non-tool control classification still receives its parsed action.
  auto browser = ClassifyUserSessionToolControl(R"({"type":"file_browser"})", true, false);
  assert(!browser.IsTool() && browser.action.at("type") == "file_browser");

  // Exercise the production epoch policy with actual CBOR IPC envelopes.
  crossdesk::MirrorEpochPolicy policy;
  const auto receive = [&](const Json& sent) {
    const auto message = Json::from_cbor(Json::to_cbor(sent));
    const auto op = message.at("op").get<std::string>();
    if (op == "attached") { policy.Attached(); return true; }
    if (op == "detached") { policy.Detached(); return true; }
    if (op == "status") {
      crossdesk::MirrorEpochPolicy::Controllers controllers;
      for (const auto& [id, info] : message.at("controllers").items()) {
        assert(info.at("epoch").is_number_unsigned());
        controllers[id] = info.at("epoch").get<uint64_t>();
      }
      policy.Status(controllers); return true;
    }
    assert(message.at("epoch").is_number_unsigned());
    return policy.Data(message.at("id"), message.at("epoch"));
  };
  assert(receive({{"op", "attached"}}));
  assert(receive({{"op", "data"}, {"id", "device"}, {"epoch", uint64_t{2}}}));
  assert(receive({{"op", "status"}, {"controllers", {{"device", {{"epoch", uint64_t{1}}}}}}}));
  assert(policy.Active().at("device") == 2);
  assert(!receive({{"op", "data"}, {"id", "device"}, {"epoch", uint64_t{1}}}));
  assert(receive({{"op", "detached"}}));
  assert(!receive({{"op", "data"}, {"id", "device"}, {"epoch", uint64_t{2}}}));
  assert(receive({{"op", "attached"}}));
  assert(!receive({{"op", "data"}, {"id", "device"}, {"epoch", uint64_t{2}}}));
  assert(receive({{"op", "status"}, {"controllers", {{"device", {{"epoch", uint64_t{1}}}}}}}));
  assert(receive({{"op", "data"}, {"id", "device"}, {"epoch", uint64_t{1}}}));
  std::cout << "PASS production tool routing: PF1 envelope/8400 limit, four automation "
               "methods/100000 limit, system and malformed rejection; CBOR IPC epoch sequences\n";
}
