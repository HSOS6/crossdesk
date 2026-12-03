#include <cassert>
#include <iostream>
#include "gui/runtime/system_operation_request.h"

int main() {
  using crossdesk::SystemOperationRequest;
  using nlohmann::json;
  for (const char* operation : {"status", "lock", "send_sas", "reboot", "shutdown"}) {
    assert(SystemOperationRequest::Parse({{"operation", operation}}));
    assert(!SystemOperationRequest::Parse({{"operation", operation}, {"enabled", true}}));
  }
  const auto mute = SystemOperationRequest::Parse({{"operation", "speaker_mute"},
      {"enabled", true}, {"restore_on_disconnect", false}});
  assert(mute && mute->enabled && !mute->restore_on_disconnect);
  assert(SystemOperationRequest::Parse({{"operation", "speaker_mute"}, {"enabled", false}})->restore_on_disconnect);
  assert(SystemOperationRequest::Parse({{"operation", "lock_on_disconnect"}, {"enabled", true}}));
  assert(!SystemOperationRequest::Parse({{"operation", "lock_on_disconnect"}, {"enabled", 1}}));
  assert(!SystemOperationRequest::Parse({{"operation", "speaker_mute"}}));
  assert(!SystemOperationRequest::Parse({{"operation", "speaker_mute"}, {"enabled", true}, {"restore_on_disconnect", 1}}));
  assert(!SystemOperationRequest::Parse({{"operation", "exec"}, {"command", "shutdown"}}));
  assert(!SystemOperationRequest::Parse({{"operation", "shutdown"}, {"force", true}}));
  assert(!SystemOperationRequest::Parse(json::array({"shutdown"})));
  assert(!SystemOperationRequest::Parse({{"operation", 1}}));
  std::cout << "System operation allowlist/strict-schema tests passed\n";
}
