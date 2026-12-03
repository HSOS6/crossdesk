#pragma once
#include <cstdint>
#include <string>
#include <nlohmann/json.hpp>
namespace crossdesk::terminal {
// Caller holds RemoteSession::terminal_mutex_. IDs never reset on reconnect.
struct State {
  bool supported = false, busy = false, truncated = false;
  uint64_t next = 0x60000000, pending = 0, session = 0, sent = 0;
  std::string state = "idle", output, error, operation;
  unsigned exit_code = 0;
  void Disconnect() { supported = false; busy = false; pending = session = 0; state = "disconnected"; error = "连接已断开，终端已停止"; }
  std::string Begin(const std::string& op, uint64_t now, const std::string& text = {}) {
    if (!supported || busy || (op != "start" && !session) || text.size() > 4096) return {};
    pending = ++next; sent = now; busy = true; operation = op;
    nlohmann::json args{{"operation", op}, {"session", session}};
    if (op == "input") args["text"] = text;
    if (op == "start") { output.clear(); error.clear(); state = "starting"; session = pending; }
    return nlohmann::json{{"type", "automation"}, {"version", 1}, {"id", pending}, {"method", "terminal"}, {"arguments", args}}.dump();
  }
  void Expire(uint64_t now) { if (busy && now - sent > 5000) { busy = false; pending = 0; state = "failed"; error = "终端请求超时，请关闭后重新连接"; } }
  bool Complete(const nlohmann::json& reply) {
    if (!busy || !reply.is_object() || reply.value("version", nlohmann::json{}) != 1 ||
        !reply.contains("id") || !reply["id"].is_number_unsigned() || reply["id"].get<uint64_t>() != pending) return false;
    if (!reply.contains("ok") || !reply["ok"].is_boolean()) return false;
    if (!reply["ok"].get<bool>()) {
      busy = false; pending = 0; state = "failed";
      error = "被控端拒绝终端请求";
      if (reply.contains("error") && reply["error"].is_string()) {
        auto code = reply["error"].get<std::string>();
        if (code.size() < 64 && code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") == std::string::npos) error += "：" + code;
      }
      return true;
    }
    const auto r = reply.find("result");
    if (r == reply.end() || !r->is_object() || !r->contains("session") || !(*r)["session"].is_number_unsigned() || (*r)["session"].get<uint64_t>() != session ||
        !r->contains("output") || !(*r)["output"].is_string() || !r->contains("state") || !(*r)["state"].is_string()) return false;
    auto data = (*r)["output"].get<std::string>(); auto status = (*r)["state"].get<std::string>();
    if (data.size() > 32768 || (status != "starting" && status != "running" && status != "exited" && status != "closed" && status != "failed")) return false;
    output += data; state = status; busy = false; pending = 0;
    if (output.size() > 512 * 1024) { auto cut = output.find('\n', output.size() - 384 * 1024); output.erase(0, cut == std::string::npos ? output.size() - 384 * 1024 : cut + 1); truncated = true; }
    if (r->contains("truncated") && (*r)["truncated"].is_boolean()) truncated |= (*r)["truncated"].get<bool>();
    if (r->contains("exit_code") && (*r)["exit_code"].is_number_unsigned()) exit_code = (*r)["exit_code"].get<unsigned>();
    if (r->contains("error") && (*r)["error"].is_string() && !(*r)["error"].get<std::string>().empty()) error = "终端已停止（限额、超时或进程错误）";
    return true;
  }
};
} // namespace crossdesk::terminal
