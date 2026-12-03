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

  auto window = crossdesk::ui::PortForwardWindow::create();
  window->window().set_size(slint::LogicalSize({920, 680}));
  window->set_policy(false);
  window->set_custom_titlebar(true);
  window->set_peer("test device");
  window->set_mappings(
      std::make_shared<slint::VectorModel<crossdesk::ui::PortMappingRow>>(
          std::vector<crossdesk::ui::PortMappingRow>{{7, "web", 18080, "127.0.0.1", 8080,
                                                       false, "已停止"}}));
  int refresh_count = 0;
  int close_count = 0;
  int minimize_count = 0;
  int toggle_id = 0;
  int duplicate_id = 0;
  window->on_refresh([&] { ++refresh_count; });
  window->on_toggle_rule([&](int id) { toggle_id = id; });
  window->on_duplicate_rule([&](int id) { duplicate_id = id; });
  window->on_close_window([&] { ++close_count; });
  window->on_minimize_window([&] { ++minimize_count; });
  window->show();
  backend->adapter->Settle();

  // Test a regular body button: this opens the editor when clicks reach it.
  backend->adapter->Click(840, 148);
  if (!Check(window->get_editor_open(),
             "add button must respond to pointer input in custom-titlebar mode")) return 1;

  // Dismiss programmatically, then exercise the refresh button and both title
  // controls. The title drag target must not cover sibling controls or body.
  window->set_editor_open(false);
  backend->adapter->Click(756, 148);
  if (!Check(refresh_count == 1, "refresh button must receive pointer input")) return 2;
  backend->adapter->Click(840, 127);
  if (!Check(window->get_editor_open(), "add button must open the screenshot-style rule editor")) return 5;
  window->set_editor_open(false);
  const auto menu_closed = backend->adapter->Region(724, 202, 172, 104);
  backend->adapter->Click(858, 40 + 84 + 78 + 24);
  if (!Check(backend->adapter->Region(724, 202, 172, 104) != menu_closed,
             "row action menu must open on click in custom-titlebar mode")) return 3;
  backend->adapter->Click(810, 202 + 4 + 32 + 16);
  if (!Check(duplicate_id == 7,
             "row menu action must receive pointer input in custom-titlebar mode")) return 4;
  backend->adapter->Click(24 + 872 - 108 + 20, 40 + 84 + 78 + 24);
  if (!Check(toggle_id == 7,
             "mapping row toggle must receive pointer input in custom-titlebar mode")) return 4;
  backend->adapter->Click(850, 20);
  if (!Check(minimize_count == 1, "minimize button must receive pointer input")) return 3;
  backend->adapter->Click(895, 20);
  if (!Check(close_count == 1, "close button must receive pointer input")) return 4;

  std::cout << "PASS whole-window pointer hit test: add, refresh, minimize, close\n";
  return 0;
}
