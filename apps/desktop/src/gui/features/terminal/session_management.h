#pragma once
#ifdef _WIN32
#include "runtime/remote_session.h"
#include "session_client_state.h"
#include "crossdesk_ui.h"
#include <algorithm>
#include <functional>
#include <memory>
#include <string>

namespace crossdesk::terminal::sessions {
// Session management client used by the explicit session list UI. This object
// shares the per-transport ClientState with every terminal window, preventing
// independent request-id/epoch state from invalidating each other.
class Management {
 public:
  using Session = gui_detail::RemoteSession;
  using Current = std::function<bool(const std::shared_ptr<Session>&)>;
  Management(std::shared_ptr<Session> session, Current current)
      : session_(std::move(session)), current_(std::move(current)) {
    stamp_ = session_ ? static_cast<uint64_t>(session_->connected_at_ms_.load()) : 0;
    if (!session_) { done_ = true; status_ = "连接不可用"; }
  }
  bool Done() const { return done_; }
  std::string status() const { return status_; }
  bool Busy() const {
    if (!session_) return false;
    std::lock_guard lock(session_->sessions_mutex_);
    return session_->sessions_.busy();
  }
  bool Supported() const {
    if (!session_) return false;
    std::lock_guard lock(session_->sessions_mutex_);
    return session_->sessions_supported_;
  }
  void Open() { Request("list"); }
  void Close() { done_ = true; }
  bool Create(std::string name) {
    if (name.empty()) name = "terminal";
    std::string error;
    if (!ValidName(name)) { status_ = "名称只能包含字母、数字、下划线、短横线和点"; return false; }
    return Request("create", {{"name", name}, {"columns", 120}, {"rows", 30}});
  }
  bool Attach(uint64_t id) {
    const auto* item = Find(id);
    if (!item) return false;
    return Request("attach", {{"session", item->id}, {"generation", item->generation}});
  }
  bool Detach(uint64_t id) {
    const auto* item = Find(id);
    if (!item || !item->attached) return false;
    return Request("detach", {{"session", item->id}, {"generation", item->generation},
                               {"attachment", item->attachment}});
  }
  bool Rename(uint64_t id, std::string name) {
    const auto* item = Find(id);
    if (!item || !ValidName(name)) { status_ = "会话名无效"; return false; }
    return Request("rename", {{"session", item->id}, {"generation", item->generation},
                               {"name", std::move(name)}});
  }
  bool Kill(uint64_t id) {
    const auto* item = Find(id);
    if (!item) return false;
    return Request("kill", {{"session", item->id}, {"generation", item->generation}});
  }
  void Tick() {
    if (done_) return;
    if (!Ready()) { status_ = "连接已断开或处于观看模式"; done_ = true; return; }
    bool timed_out = false;
    {
      std::lock_guard lock(session_->sessions_mutex_);
      if (session_->sessions_.busy() && sent_at_ && Now() - sent_at_ > kTimeoutMs) {
        timed_out = session_->sessions_.FailPending("REQUEST_TIMEOUT");
        sent_at_ = 0;
      }
    }
    if (timed_out) status_ = "请求超时；正在保留会话状态";
    std::optional<ClientState::Reply> reply;
    {
      std::lock_guard lock(session_->sessions_mutex_);
      reply = session_->sessions_.TakeReply();
    }
    if (!reply) return;
    sent_at_ = 0;
    if (!reply->error.empty()) {
      status_ = "操作失败：" + reply->error;
      return;
    }
    status_ = reply->operation == "list" ? "会话列表已更新" : "操作完成";
  }
  std::vector<ui::TerminalSessionRow> Rows() const {
    std::vector<ui::TerminalSessionRow> rows;
    if (!session_) return rows;
    std::lock_guard lock(session_->sessions_mutex_);
    const auto& state = session_->sessions_;
    rows.reserve(state.sessions().size());
    for (const auto& [id, item] : state.sessions()) {
      const std::string name = state.session_names().count(id)
                                   ? state.session_names().at(id) : item.name;
      const bool running = item.state == "running" || item.state == "starting";
      const bool terminal = item.state == "closed" || item.state == "exited" || item.state == "failed";
      std::string label = item.state;
      if (terminal && !item.error.empty()) label += " · " + item.error;
      rows.push_back({slint::SharedString(std::to_string(id)), slint::SharedString(name),
                      slint::SharedString(label), item.attached, running});
    }
    return rows;
  }
 private:
  static constexpr uint64_t kTimeoutMs = 8000;
  std::shared_ptr<Session> session_;
  Current current_;
  uint64_t stamp_ = 0, sent_at_ = 0;
  bool done_ = false;
  std::string status_ = "正在读取会话列表…";
  static uint64_t Now() {
    return static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count());
  }
  bool Ready() const {
    return session_ && current_(session_) && !session_->closing_ && session_->peer_ &&
           session_->control_mouse_ && session_->connection_established_ &&
           session_->connection_status_ == MiniRtcConnectionStatus::MiniRtcConnectionConnected &&
           static_cast<uint64_t>(session_->connected_at_ms_.load()) == stamp_;
  }
  const ClientState::Session* Find(uint64_t id) const {
    if (!session_) return nullptr;
    std::lock_guard lock(session_->sessions_mutex_);
    const auto it = session_->sessions_.sessions().find(id);
    if (it == session_->sessions_.sessions().end()) return nullptr;
    // Return pointer into the stable map; UI operation starts synchronously
    // before the next timer callback can mutate the map.
    return &it->second;
  }
  bool Request(const std::string& op, nlohmann::json args = nlohmann::json::object()) {
    if (!Ready()) { status_ = "连接不可用或处于观看模式"; return false; }
    std::string inner;
    {
      std::lock_guard lock(session_->sessions_mutex_);
      if (!session_->sessions_supported_) { status_ = "被控端尚未支持终端会话 v3"; return false; }
      if (session_->sessions_.busy()) {
        status_ = "上一个操作仍在处理中";
        return false;
      }
      inner = session_->sessions_.Begin(op, std::move(args));
    }
    if (inner.empty()) return false;
    const auto request = nlohmann::json::parse(inner, nullptr, false);
    if (!request.is_object() || !request.contains("request_id")) return false;
    const auto wire = nlohmann::json{{"type", "automation"}, {"version", 1},
        {"id", request["request_id"]}, {"method", "terminal_sessions"},
        {"arguments", request}}.dump();
    if (wire.size() > 100000 || MiniRtcSendReliableDataFrame(session_->peer_, wire.data(),
          wire.size(), session_->control_data_label_.c_str()) != 0) {
      std::lock_guard lock(session_->sessions_mutex_);
      session_->sessions_.FailPending("SEND_FAILED");
      status_ = "发送失败，未重放请求";
      return false;
    }
    sent_at_ = Now();
    status_ = "正在处理：" + op;
    return true;
  }
};
}  // namespace crossdesk::terminal::sessions
#endif
