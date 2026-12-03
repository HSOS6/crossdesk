// Included in gui_application.cpp after the private SlintUi definition.
bool GuiApplication::SendPortFrame(const std::string& id, const nlohmann::json& packet, bool host) {
  auto wire = std::string("PF1:") + packet.dump();
  if (wire.size()>8400) return false;
  if (host) {
    auto it = ui_->port_hosts.find(id);
    if (it == ui_->port_hosts.end() || !it->second.lease || !it->second.lease->active || !IsAuthorizedController(id)) return false;
    return SendControllerData(id, wire.data(), wire.size(), control_data_label_.c_str()) == 0;
  }
  auto s = ui_->port_session;
  if (!s || id != ui_->port_device || s != FindRemoteSession(id) || s->closing_ || !s->peer_ || s->connected_at_ms_ != ui_->port_stamp || s->connection_status_ != MiniRtcConnectionStatus::MiniRtcConnectionConnected) return false;
  // View-only revocation may close existing flows but must not open/send data.
  const auto op=packet.value("op", nlohmann::json{});
  if (!s->control_mouse_ && op!="close" && op!="rule_disable" && op!="disable_all") return false;
  return MiniRtcSendReliableDataFrame(s->peer_, wire.data(), wire.size(), s->control_data_label_.c_str()) == 0;
}

void GuiApplication::OpenPortWindow(const std::string& device) {
  if (ui_->port_window && ui_->port_client && ui_->port_device==device) {
    (*ui_->port_window)->window().set_minimized(false);
    (*ui_->port_window)->show();
    if (ui_->port_client->live.empty()) (*ui_->port_window)->invoke_refresh();
    return;
  }
  if (ui_->port_client) {
    ui_->port_client->StopAll([&](const auto& p){ return SendPortFrame(ui_->port_device, p, false); });
    ui_->port_client.reset();
  }
  if (ui_->port_window) (*ui_->port_window)->hide();
  ui_->port_session.reset(); ui_->port_visible.clear();
  ui_->port_device = device;
  ui_->port_window.emplace(ui::PortForwardWindow::create());
  ui_->port_rows_signature.clear();
  ui_->port_rows_initialized = false;
  auto& w = *ui_->port_window;
#if defined(_WIN32)
  // HWND values may be recycled when the old component is destroyed.
  // Its cached DWM/region state must not survive a new window lifetime.
  ui_->port_corners = NativeWindowCorners{};
  w->set_custom_titlebar(true);
  // Weak handles avoid retaining a discarded policy/mapping window.
  const auto weak = slint::ComponentWeakHandle<ui::PortForwardWindow>(w);
  w->on_minimize_window([weak] { if (auto panel = weak.lock()) (*panel)->window().set_minimized(true); });
  auto close_panel = [this, weak] {
    if (ui_->port_client) ui_->port_client->StopAll([this](const auto& p){return SendPortFrame(ui_->port_device,p,false);});
    ui_->port_client.reset(); ui_->port_session.reset();
    if (auto panel = weak.lock()) (*panel)->hide();
  };
  w->on_close_window(close_panel);
  w->window().on_close_requested([close_panel] {
    close_panel(); return slint::CloseRequestResponse::HideWindow;
  });
  w->on_move_window([weak] {
    if (auto panel = weak.lock()) if (const HWND hwnd = (*panel)->window().win32_hwnd()) {
      POINT point{}; GetCursorPos(&point); ReleaseCapture();
      PostMessageW(hwnd, WM_NCLBUTTONDOWN, HTCAPTION,
          MAKELPARAM(static_cast<short>(point.x), static_cast<short>(point.y)));
    }
  });
#endif
  w->set_policy(device.empty()); w->set_peer(UiText(device));
  if (device.empty()) {
    w->set_status("设备授权后可映射任意远端 loopback TCP 端口，无需逐端口配置");
  } else {
    ui_->port_session = FindRemoteSession(device);
    if (ui_->port_session) ui_->port_stamp = ui_->port_session->connected_at_ms_.load();
    auto client = std::make_unique<pf::Mappings>();
    client->Load(path_manager_->GetCachePath() / ("port-mappings-" + device + ".json"), device);
    ui_->port_client = std::move(client);
    const pf::Tunnel::Send send = [this](const auto& p){ return SendPortFrame(ui_->port_device, p, false); };
    auto refresh = [this, send]() {
      if (!ui_->port_client) return;
      if (ui_->port_client->live.empty()) {
        ui_->port_session = FindRemoteSession(ui_->port_device);
        ui_->port_stamp = ui_->port_session ? ui_->port_session->connected_at_ms_.load() : 0;
      }
      ui_->port_deadline = pf::Clock::now() + std::chrono::seconds(6);
      ui_->port_client->directory.Negotiate(send);
      ui_->port_client->status.clear();
    };
    w->on_refresh(refresh);
    w->on_save_rule([this, send](int id, slint::SharedString name, slint::SharedString local, slint::SharedString target, slint::SharedString remote) {
      if (!ui_->port_client) return;
      // A rejected rule keeps the editor open so its status explains why.
      if (ui_->port_client->Put(id, std::string(name), pf::Port(std::string(local)), std::string(target), pf::Port(std::string(remote)), send))
        (*ui_->port_window)->set_editor_open(false);
    });
    w->on_toggle_rule([this, send](int id) { if (ui_->port_client) ui_->port_client->Toggle(id, send,
        ui_->port_session && ui_->port_session==FindRemoteSession(ui_->port_device) &&
        !ui_->port_session->closing_ && ui_->port_session->peer_ && ui_->port_session->control_mouse_ &&
        ui_->port_session->connected_at_ms_==ui_->port_stamp &&
        ui_->port_session->connection_status_==MiniRtcConnectionStatus::MiniRtcConnectionConnected); });
    w->on_duplicate_rule([this, send](int id) { if (ui_->port_client) ui_->port_client->Duplicate(id, send); });
    w->on_delete_rule([this, send](int id) { if (ui_->port_client) ui_->port_client->Remove(id, send); });
    refresh();
  }
  w->show();
}

void GuiApplication::TickPortForward() {
  auto& u=*ui_;
#if defined(_WIN32)
  if (u.port_window) {
    auto& native = (*u.port_window)->window();
    u.port_corners.Update(native.win32_hwnd(), false,
        std::max(1, static_cast<int>(12 * native.scale_factor())));
  }
#endif
  auto valid=[&]{const auto& s=u.port_session;return s && s==FindRemoteSession(u.port_device) && !s->closing_ && s->peer_ && s->control_mouse_ && s->connected_at_ms_==u.port_stamp && s->connection_status_==MiniRtcConnectionStatus::MiniRtcConnectionConnected;};
  // Visibility is not lifetime: minimized windows retain their listeners.
  const bool panel=u.port_window.has_value();
  if (u.port_client && !valid() && !u.port_client->live.empty()) {
    for (const auto& [id, _]:u.port_client->live)
      u.port_client->errors[id]="连接不可用，映射已停止；配置已保留";
    u.port_client->StopAll([&](const auto& p){return SendPortFrame(u.port_device,p,false);});
    u.port_client->directory.listed = false;
  }
  auto admitted = [&](const auto& id, const auto& lease, auto effect) {
    return pf::WithPortLease(automation_mutex_, [&]{
      return controller_transport_epochs_.IsCurrent(id, lease) && IsAuthorizedController(id);
    }, effect);
  };
  for(auto it=u.port_hosts.begin();it!=u.port_hosts.end();) {
    if (!admitted(it->first,it->second.lease,[&]{
      // Admission is device-wide; there is no per-port policy.
    })) it=u.port_hosts.erase(it); else ++it;
  }
  std::deque<PortFrame> frames;{std::lock_guard lock(port_frames_mutex_);frames.swap(port_frames_);}
  for(auto& frame:frames){auto p=nlohmann::json::parse(frame.wire,nullptr,false);if(!p.is_object())continue;
    if(frame.viewer){if(!u.port_client || frame.viewer!=u.port_session || frame.stamp!=u.port_stamp || !valid())continue;
      u.port_client->Receive(p,[&](const auto& q){return SendPortFrame(frame.device,q,false);});
      if(p.value("op",nlohmann::json{})=="hello_ack" && u.port_client->directory.Supported())u.port_client->status.clear();
    } else {
      admitted(frame.device,frame.lease,[&]{
        auto it=u.port_hosts.find(frame.device);
        if(it==u.port_hosts.end()){if(u.port_hosts.size()>=8 || p.value("type",nlohmann::json{})!="pf2" || p.value("op",nlohmann::json{})!="hello")return;it=u.port_hosts.try_emplace(frame.device).first;it->second.lease=frame.lease;}
        if(it->second.lease!=frame.lease)return;
        it->second.tunnel.Receive(p,{},[&](const auto& q){return SendPortFrame(frame.device,q,true);});
      });
    }
  }
  for(auto& [device,h]:u.port_hosts) admitted(device,h.lease,[&]{
    h.tunnel.Tick([&](const auto& q){return SendPortFrame(device,q,true);});
  });
  if(!panel)return;
  auto& w=*u.port_window;
  if(u.port_device.empty())return;
  if(!u.port_client)return;
  auto& m=*u.port_client;
  if(valid())m.Tick([&](const auto& p){return SendPortFrame(u.port_device,p,false);});
  std::vector<ui::PortMappingRow> rows;
  rows.reserve(m.rules.size());
  std::string rows_signature;
  for(const auto& r:m.rules){
    auto live=m.live.find(r.id);
    const bool active=live!=m.live.end();
    std::string state;
    if(auto e=m.errors.find(r.id);e!=m.errors.end()) state=e->second;
    else if(!valid()) state="连接不可用";
    else if(active && !live->second->status.empty()) state=live->second->status;
    else if(active) state="监听中 · 远端 "+std::to_string(r.remote)+" → 本地 "+std::to_string(r.local)+" · 连接 "+std::to_string(live->second->Active());
    else state="已停止";
    rows.push_back({r.id,UiText(r.name),r.local,UiText(r.target),r.remote,active,UiText(state)});
    const auto append_signature = [&](const std::string& value) {
      rows_signature += std::to_string(value.size()) + ":" + value;
    };
    append_signature(std::to_string(r.id));
    append_signature(r.name);
    append_signature(std::to_string(r.local));
    append_signature(r.target);
    append_signature(std::to_string(r.remote));
    append_signature(active ? "1" : "0");
    append_signature(state);
  }
  if (!u.port_rows_initialized || rows_signature != u.port_rows_signature) {
    w->set_mappings(std::make_shared<slint::VectorModel<ui::PortMappingRow>>(rows));
    u.port_rows_signature = std::move(rows_signature);
    u.port_rows_initialized = true;
  }
  const bool listed=m.directory.listed;
  std::string status=m.status;
  if(status.empty()) status=listed?(m.rules.empty()?"还没有映射，点击“＋ 添加”创建":"访问本机监听端口即可使用被控端的服务"):"正在确认端口映射连接";
  if(!valid()) status=(m.status.empty()?std::string{}:m.status+" · ")+"连接不可用；可继续保存配置，连接设备后刷新并开启映射";
  else if(!listed) status=m.directory.status.empty()?"对端未确认规则协议 v2；需升级双端，不回退 PF1":m.directory.status;
  w->set_status(UiText(status));
}
