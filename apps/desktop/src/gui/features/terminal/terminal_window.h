#pragma once
#include "crossdesk_ui.h"
#include "runtime/remote_session.h"
#include <functional>
namespace crossdesk::terminal {
class Window {
 public:
  using Session = gui_detail::RemoteSession;
  Window(std::shared_ptr<Session> session, const std::string& name) : session_(session) {
    window_->set_device_name(slint::SharedString(name));
    window_->on_send([this](slint::SharedString text) { Send("input", std::string(text) + "\r\n"); });
    window_->on_stop([this] { Send("close"); });
    window_->on_restart([this] { Send("start"); });
    window_->window().on_close_requested([this] { Send("close"); timer_.stop(); return slint::CloseRequestResponse::HideWindow; });
    timer_.start(slint::TimerMode::Repeated, std::chrono::milliseconds(150), [this] { Tick(); });
    Send("start");
  }
  ~Window() { timer_.stop(); Send("close"); }
  void Show() { window_->show(); }
  bool VisibleFor(const std::shared_ptr<Session>& session) const { return session_ == session && window_->window().is_visible(); }
 private:
  std::shared_ptr<Session> session_;
  slint::ComponentHandle<ui::TerminalWindow> window_ = ui::TerminalWindow::create();
  slint::Timer timer_;
  bool pending_start_ = false;
  bool Ready() const { return session_ && session_->peer_ && !session_->closing_ && session_->connection_established_ && session_->connection_status_ == MiniRtcConnectionStatus::MiniRtcConnectionConnected; }
  static uint64_t Now() { return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
  void Send(const std::string& operation, const std::string& text = {}) {
    if (!Ready() || (operation != "close" && !session_->control_mouse_)) return;
    std::string wire;
    { std::lock_guard lock(session_->terminal_mutex_);
      if (operation == "start" && session_->terminal_.busy) { pending_start_ = true; return; }
      if (operation == "start" || operation == "close") pending_start_ = false;
      // Close must supersede an in-flight poll or input when the user exits.
      if (operation == "close") { session_->terminal_.busy = false; session_->terminal_.pending = 0; }
      wire = session_->terminal_.Begin(operation, Now(), text);
    }
    if (!wire.empty() && MiniRtcSendReliableDataFrame(session_->peer_, wire.data(), wire.size(), session_->control_data_label_.c_str()) != 0) {
      std::lock_guard lock(session_->terminal_mutex_); session_->terminal_.busy = false;
      session_->terminal_.state = "failed"; session_->terminal_.error = "终端消息发送失败";
    }
  }
  void Tick() {
    if (!Ready()) {
      std::lock_guard lock(session_->terminal_mutex_); session_->terminal_.Disconnect();
    } else if (!session_->control_mouse_) Send("close");
    bool poll = false, start = false;
    {
      std::lock_guard lock(session_->terminal_mutex_);
      auto& state = session_->terminal_; state.Expire(Now());
      const bool live = state.state == "running" || state.state == "starting";
      const bool control = Ready() && session_->control_mouse_;
      window_->set_ready(control && state.state == "running" && !state.busy);
      window_->set_running(control && live);
      window_->set_can_start(control && state.supported && !state.busy && !live);
      const std::string status = state.state == "running" ? "运行中" : state.state == "starting" ? "正在启动" : state.state == "exited" ? "进程已退出，代码 " + std::to_string(state.exit_code) : state.state == "disconnected" ? "连接已断开" : state.state == "failed" ? "失败" : "已停止";
      window_->set_status(slint::SharedString(status)); window_->set_output(slint::SharedString(state.output));
      window_->set_error(slint::SharedString(control ? state.error : "连接不可用或处于观看模式")); window_->set_truncated(state.truncated);
      if (!control) pending_start_ = false;
      start = control && pending_start_ && !state.busy;
      poll = control && live && !state.busy && !start;
    }
    if (start) Send("start");
    else if (poll) Send("poll");
  }
};
} // namespace crossdesk::terminal
