#include "crossdesk_ui.h"
#include "slint_render_test_platform.h"

#include <iostream>
#include <memory>
#include <vector>

namespace {
bool Check(bool value, const char* message) {
  if (!value) std::cerr << message << '\n';
  return value;
}
}

int main() {
  auto platform = std::make_unique<RenderTestPlatform>();
  auto* backend = platform.get();
  slint::platform::set_platform(std::move(platform));
  auto window = crossdesk::ui::TerminalSessionsWindow::create();
  window->window().set_size(slint::LogicalSize({760, 540}));
  window->set_device_name("device");
  window->set_status("会话列表已更新");
  window->set_supported(true);
  window->set_busy(true);          // background list/read protocol poll
  window->set_action_busy(false);  // no user mutation is pending
  window->set_new_name("reopen-me");
  window->set_sessions(
      std::make_shared<slint::VectorModel<crossdesk::ui::TerminalSessionRow>>(
          std::vector<crossdesk::ui::TerminalSessionRow>{
              {"42", "session", "2026-12-02 19:36", "running", false, true}}));
  int creates = 0;
  int attaches = 0;
  window->on_create_session([&](slint::SharedString) { ++creates; });
  window->on_attach_session([&](slint::SharedString id) {
    if (id == "42") ++attaches;
  });
  window->show();
  backend->adapter->Settle();

  // The top-right header action creates a default-named session even while
  // list/read polling is active.
  backend->adapter->Click(650, 37);
  if (!Check(creates == 1,
             "create-session action must remain enabled during background polling")) return 1;

  // The action busy bit, unlike the polling bit, blocks duplicate mutations.
  window->set_action_busy(true);
  backend->adapter->Click(650, 37);
  if (!Check(creates == 1,
             "create-session action must be gated during a real mutation")) return 2;

  // Opening an existing running session is a user action and remains available
  // during read/list polls when no mutation is pending.
  window->set_action_busy(false);
  for (int y = 80; y <= 125 && attaches == 0; y += 5)
    for (int x = 500; x <= 720 && attaches == 0; x += 5)
      backend->adapter->Click(float(x), float(y));
  if (!Check(attaches == 1,
             "reattach action must remain available during background polling")) return 3;
  std::cout << "PASS terminal session controls remain interactive during list/read polling\n";
  return 0;
}
