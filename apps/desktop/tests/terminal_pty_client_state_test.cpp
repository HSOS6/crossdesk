#include "gui/features/terminal/pty_client_state.h"
#include <cassert>
#include <iostream>
using namespace crossdesk::terminal::pty;
using nlohmann::json;

static json Reply(const ClientState& state, const std::string& bytes = {},
                  const std::string& status = "running") {
  return {{"version", 1}, {"id", state.pending}, {"ok", true},
          {"result", {{"version", 2}, {"session", state.session},
                      {"state", status}, {"bytes", Encode(bytes)},
                      {"accepted", true}, {"exit_code", 0u}, {"error", ""}}}};
}

int main() {
  ClientState state;
  state.supported = true;
  state.Reset(42);
  auto start = state.Begin("start", 100);
  assert(!start.empty() && state.remote_state == "starting");
  assert(state.Begin("input", 101, "early command\r").empty());
  assert(!state.InputReady());
  const auto start_id = state.pending;
  assert(state.Complete(Reply(state, "booting", "starting")));
  uint64_t reply_id = 0;
  std::string operation;
  auto response = state.TakeReply(&reply_id, &operation);
  assert(response && reply_id == start_id && operation == "start");
  assert(state.remote_state == "starting" && state.Begin("input", 102, "early\r").empty());

  const auto poll = state.Begin("poll", 103);
  assert(!poll.empty());
  const auto poll_id = state.pending;
  assert(state.Complete(Reply(state, "ready", "running")));
  response = state.TakeReply(&reply_id, &operation);
  assert(response && reply_id == poll_id && operation == "poll");
  assert(state.InputReady());
  const auto input = state.Begin("input", 104, "first command\r");
  assert(!input.empty());
  auto request = json::parse(input);
  assert(request["arguments"]["bytes"] == Encode("first command\r"));
  const auto input_id = state.pending;
  assert(state.Complete(Reply(state, "echo first command\r\n")));
  response = state.TakeReply(&reply_id, &operation);
  assert(response && reply_id == input_id && operation == "input");

  assert(!state.Begin("poll", 105).empty());
  const auto pending_id = state.pending;
  state.TakeReply(&reply_id, &operation);
  assert(reply_id == pending_id && operation == "poll");
  assert(state.TimedOut(5106));
  json late_reply = Reply(state);
  late_reply["id"] = pending_id;
  const auto cancel = state.Cancel(5107);
  assert(!cancel.empty() && state.pending_operation == "close");
  const auto close_id = state.pending;
  assert(close_id > pending_id && !state.Complete(late_reply));
  assert(state.Complete(Reply(state, {}, "closed")));
  state.TakeReply();

  // A rejected server reply must still be attributable to the request that
  // failed after Complete clears the live-pending fields.
  state.Reset(43);
  assert(state.Begin("input", 5200, "not running").empty());
  assert(!state.Begin("start", 5201).empty());
  auto failed = json{{"version", 1}, {"id", state.pending}, {"ok", false},
                     {"error", "PTY_START_FAILED"}};
  const auto failed_id = state.pending;
  assert(state.Complete(failed));
  response = state.TakeReply(&reply_id, &operation);
  assert(response && reply_id == failed_id && operation == "start");
  assert(state.remote_state == "failed" && !state.InputReady());

  std::cout << "PASS PTY input gated until running, start/poll metadata survives Complete, timeout/cancel supersedes late reply\n";
}
