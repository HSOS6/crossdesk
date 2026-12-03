// Included in gui_application.cpp after the private SlintUi definition.
void GuiApplication::OpenSessionTerminal(const std::string& device_id) {
  const auto props = FindRemoteSession(device_id);
  if (!props || !props->control_mouse_) {
    ShowToast("观看模式不能打开终端");
    return;
  }

  auto& manager = ui_->terminal_session_managers[device_id];
  if (!manager) {
    auto created = std::make_unique<SlintUi::TerminalSessionManager>();
    created->driver = std::make_unique<terminal::sessions::Terminals>(
        props, [this, device_id](const auto& candidate) {
          return FindRemoteSession(device_id) == candidate;
        }, SessionDisplayName(device_id));
    std::string error;
    if (!created->driver->Open(error)) {
      ui_->terminal_session_managers.erase(device_id);
      ShowToast(error);
      return;
    }
    manager = std::move(created);
  }

  if (!manager->window) {
    manager->window.emplace(ui::TerminalSessionsWindow::create());
    auto& window = *manager->window;
    auto weak = slint::ComponentWeakHandle<ui::TerminalSessionsWindow>(window);
    window->set_device_name(UiText(SessionDisplayName(device_id)));
    window->on_refresh([this, device_id] {
      auto it = ui_->terminal_session_managers.find(device_id);
      if (it != ui_->terminal_session_managers.end()) it->second->driver->Refresh();
    });
    window->on_create_session([this, device_id, weak](slint::SharedString name) {
      auto it = ui_->terminal_session_managers.find(device_id);
      if (it != ui_->terminal_session_managers.end())
        it->second->driver->Create(std::string(name.data(), name.size()));
      if (auto current = weak.lock()) (*current)->set_new_name("");
    });
    window->on_attach_session([this, device_id](slint::SharedString id) {
      try {
        auto it = ui_->terminal_session_managers.find(device_id);
        if (it != ui_->terminal_session_managers.end())
          it->second->driver->Attach(std::stoull(std::string(id.data(), id.size())));
      } catch (...) {}
    });
    window->on_detach_session([this, device_id](slint::SharedString id) {
      try {
        auto it = ui_->terminal_session_managers.find(device_id);
        if (it != ui_->terminal_session_managers.end())
          it->second->driver->Detach(std::stoull(std::string(id.data(), id.size())));
      } catch (...) {}
    });
    window->on_rename_session([this, device_id, weak](slint::SharedString id,
                                                       slint::SharedString name) {
      try {
        auto it = ui_->terminal_session_managers.find(device_id);
        if (it != ui_->terminal_session_managers.end())
          it->second->driver->Rename(std::stoull(std::string(id.data(), id.size())),
                                     std::string(name.data(), name.size()));
      } catch (...) {}
      if (auto current = weak.lock()) (*current)->set_rename_id("");
    });
    window->on_kill_session([this, device_id](slint::SharedString id) {
      try {
        auto it = ui_->terminal_session_managers.find(device_id);
        if (it != ui_->terminal_session_managers.end())
          it->second->driver->Kill(std::stoull(std::string(id.data(), id.size())));
      } catch (...) {}
    });
    window->on_close_window([this, device_id, weak] {
      if (auto current = weak.lock()) (*current)->hide();
      if (auto manager = ui_->terminal_session_managers.find(device_id); manager != ui_->terminal_session_managers.end()) manager->second->driver->SetManagementVisible(false);
      if (ui_->active_terminal_sessions_device == device_id)
        ui_->active_terminal_sessions_device.clear();
    });
    window->window().on_close_requested([this, device_id, weak] {
      if (auto current = weak.lock()) (*current)->hide();
      if (auto manager = ui_->terminal_session_managers.find(device_id); manager != ui_->terminal_session_managers.end()) manager->second->driver->SetManagementVisible(false);
      if (ui_->active_terminal_sessions_device == device_id)
        ui_->active_terminal_sessions_device.clear();
      return slint::CloseRequestResponse::HideWindow;
    });
  }

  // Only one management window is foregrounded. The per-device drivers and
  // terminal bridges remain alive while their list window is hidden.
  if (!ui_->active_terminal_sessions_device.empty() &&
      ui_->active_terminal_sessions_device != device_id) {
    const auto previous = ui_->terminal_session_managers.find(
        ui_->active_terminal_sessions_device);
    if (previous != ui_->terminal_session_managers.end()) {
      if (previous->second->window) (*previous->second->window)->hide();
      previous->second->driver->SetManagementVisible(false);
    }
  }
  ui_->active_terminal_sessions_device = device_id;
  manager->driver->SetManagementVisible(true);
  (*manager->window)->show();
  ui_->terminal_sessions_timer.start(slint::TimerMode::Repeated,
      std::chrono::milliseconds(40), [this] { TickSessionTerminals(); });
}

void GuiApplication::TickSessionTerminals() {
  if (!ui_) return;
  for (auto it = ui_->terminal_session_managers.begin();
       it != ui_->terminal_session_managers.end();) {
    auto& manager = *it->second->driver;
    manager.Tick();
    if (const auto error = manager.TakeError(); !error.empty()) ShowToast(error);
    if (manager.Done()) {
      if (it->second->window) (*it->second->window)->hide();
      if (ui_->active_terminal_sessions_device == it->first)
        ui_->active_terminal_sessions_device.clear();
      it = ui_->terminal_session_managers.erase(it);
      continue;
    }
    if (ui_->active_terminal_sessions_device == it->first && it->second->window) {
      std::vector<ui::TerminalSessionRow> rows;
      std::string rows_signature;
      for (const auto& row : manager.Rows()) {
        const bool running = row.state == "running" || row.state == "starting";
        const auto id = std::to_string(row.id);
        std::string created="—";
        if(row.created_at_ms){const std::time_t seconds=static_cast<std::time_t>(row.created_at_ms/1000);std::tm local{};if(localtime_s(&local,&seconds)==0){char text[32]{};if(std::strftime(text,sizeof(text),"%Y-%m-%d %H:%M",&local))created=text;}}
        rows.push_back({UiText(id), UiText(row.name), UiText(created), UiText(row.state),
                        row.attached, running});
        // Length-prefix strings so delimiters in names/states cannot collide.
        rows_signature += std::to_string(id.size()) + ":" + id;
        rows_signature += std::to_string(row.name.size()) + ":" + row.name;
        rows_signature += std::to_string(row.created_at_ms);
        rows_signature += std::to_string(row.state.size()) + ":" + row.state;
        rows_signature += row.attached ? "1" : "0";
        rows_signature += running ? "1" : "0";
      }
      auto& window = *it->second->window;
      if (!it->second->rows_initialized ||
          rows_signature != it->second->rows_signature) {
        window->set_sessions(std::make_shared<slint::VectorModel<ui::TerminalSessionRow>>(rows));
        it->second->rows_signature = std::move(rows_signature);
        it->second->rows_initialized = true;
      }
      auto& cache = *it->second;
      const auto status = manager.Status();
      if (status != cache.displayed_status) {
        window->set_status(UiText(status));
        cache.displayed_status = status;
      }
      const bool busy = manager.Busy();
      if (!cache.busy_initialized || busy != cache.displayed_busy) {
        window->set_busy(busy);
        cache.displayed_busy = busy;
        cache.busy_initialized = true;
      }
      const bool action_busy = manager.ActionBusy();
      if (!cache.action_busy_initialized || action_busy != cache.displayed_action_busy) {
        window->set_action_busy(action_busy);
        cache.displayed_action_busy = action_busy;
        cache.action_busy_initialized = true;
      }
      const bool supported = !manager.Done();
      if (!cache.supported_initialized || supported != cache.displayed_supported) {
        window->set_supported(supported);
        cache.displayed_supported = supported;
        cache.supported_initialized = true;
      }
    }
    ++it;
  }
  if (ui_->terminal_session_managers.empty()) ui_->terminal_sessions_timer.stop();
}
