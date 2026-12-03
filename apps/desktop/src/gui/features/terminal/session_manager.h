#pragma once
#ifdef _WIN32
#include "conpty_host.h"
#include "session_protocol.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace crossdesk::terminal::sessions {
// One Manager is constructed and destroyed by the already-authenticated
// controller transport lease. Handle additionally receives that lease's
// identity; a remote_id string or request field is never an authorization key.
// StopAll and destruction are nonblocking: Host::Stop only signals/kills, and
// detached drain workers own their shared state until they exit.
class Manager {
 public:
  using Clock = std::chrono::steady_clock;
  using ClockNow = std::function<Clock::time_point()>;
  static constexpr auto kAttachIdle = std::chrono::seconds(30);
  static constexpr auto kDetachedRetention = std::chrono::seconds(60);
  static constexpr auto kTerminalRetention = std::chrono::seconds(60);
  static constexpr auto kDrainPeriod = std::chrono::milliseconds(20);
  static constexpr size_t kMaxSessions = sessions::kMaxSessions;

  explicit Manager(const void* authenticated_epoch, ClockNow clock_now = {})
      : core_(std::make_shared<Core>(authenticated_epoch, std::move(clock_now))) {}
  Manager(const Manager&) = delete;
  Manager& operator=(const Manager&) = delete;
  ~Manager() { StopAll(); }

  // `authenticated_epoch` must be the current transport lease identity from the
  // caller's authenticated dispatch path, not data supplied by the controller.
  nlohmann::json Handle(const void* authenticated_epoch,
                        const nlohmann::json& request) {
    std::lock_guard serial(core_->requests);
    if (!core_->wire_epoch) return Error(request, "IDENTITY_EXHAUSTED");
    if (core_->stopped.load()) return Error(request, "EPOCH_CLOSED");
    if (!core_->epoch || authenticated_epoch != core_->epoch)
      return Error(request, "EPOCH_MISMATCH");
    if (!request.is_object() || request.value("version", nlohmann::json{}) != kVersion ||
        !request.contains("request_id") || !request["request_id"].is_number_unsigned() ||
        request["request_id"].get<uint64_t>() == 0)
      return Error(request, "INVALID_REQUEST");
    const uint64_t request_id = request["request_id"].get<uint64_t>();
    if (request_id <= core_->last_request) return Error(request, "STALE_REQUEST");
    // The controller starts with epoch 0 and pins the manager epoch from the
    // first reply. A later request claiming a different epoch proves the peer
    // is talking to a replaced session manager, so nothing is executed.
    if (!request.contains("epoch") || !request["epoch"].is_number_unsigned())
      return Error(request, "INVALID_REQUEST", request_id);
    const uint64_t claimed_epoch = request["epoch"].get<uint64_t>();
    if (claimed_epoch != core_->wire_epoch) {
      // A fresh controller may discover a manager epoch once with 0. After the
      // first epoch-bearing reply, every request must echo the pinned epoch.
      if (claimed_epoch != 0 || core_->wire_epoch_consumed)
        return Error(request, "EPOCH_MISMATCH", request_id);
    }
    core_->wire_epoch_consumed = true;
    core_->last_request = request_id;
    if (!request.contains("operation") || !request["operation"].is_string())
      return Error(request, "INVALID_REQUEST", request_id);
    try {
      nlohmann::json inner = request;
      inner.erase("epoch");
      const auto op = inner["operation"].get<std::string>();
      if (op == "create") return Create(inner, request_id);
      if (op == "list") { Fields(inner, {"version", "request_id", "operation"}); return List(request_id); }
      if (op == "rename") return Rename(inner, request_id);
      if (op == "attach") return Attach(inner, request_id);
      if (op == "detach") return Detach(inner, request_id);
      if (op == "kill") return Kill(inner, request_id);
      if (op == "read") return Read(inner, request_id);
      if (op == "input") return Input(inner, request_id);
      if (op == "resize") return Resize(inner, request_id);
      return Error(inner, "UNKNOWN_OPERATION", request_id);
    } catch (const std::exception&) {
      return Error(request, "INVALID_ARGUMENT", request_id);
    }
  }

  uint64_t Epoch() const { return core_->wire_epoch; }

  // Safe from an automation/UI callback. No worker thread is joined here, and
  // no allocation happens on this path, so a noexcept caller cannot terminate.
  void StopAll() noexcept {
    if (!core_) return;
    // Serialize stop against the entire Create launch/registration transaction.
    // Once StopAll returns, no Create can still register a session or start its
    // drain worker behind the cleared session map.
    std::lock_guard launch_lock(core_->launch);
    if (core_->stopped.exchange(true)) return;
    std::lock_guard lock(core_->mutex);
    for (auto& [_, session] : core_->sessions) {
      std::shared_ptr<pty::Host> host;
      {
        std::lock_guard session_lock(session->mutex);
        session->stopping = true;
        session->attached = false;
        session->attachment = 0;
        session->state = "closed";
        session->detached_at = core_->Now();
        host = session->host;
      }
      if (host) host->Stop();
    }
    core_->sessions.clear();
  }

  uint64_t LastRequestId() const {
    std::lock_guard lock(core_->requests);
    return core_->last_request;
  }
  size_t Size() const {
    std::lock_guard lock(core_->mutex);
    return core_->sessions.size();
  }

 private:
  struct Session {
    uint64_t id = 0, generation = 0, epoch_id = 0, nonce = 0, created_at_ms = 0;
    std::string name, state = "starting", error;
    unsigned exit_code = 0;
    std::shared_ptr<pty::Host> host;
    mutable std::mutex mutex;
    std::string output;
    uint64_t output_begin = 0, output_end = 0;
    uint64_t attachment = 0;
    bool attached = false, stopping = false;
    Clock::time_point created{}, last_access{};
    Clock::time_point detached_at{};
    Clock::time_point terminal_at{};
  };
  static uint64_t Next(std::atomic<uint64_t>& counter) {
    auto value=counter.load(std::memory_order_relaxed);
    for(;;){if(value==0||value==UINT64_MAX)return 0;
      if(counter.compare_exchange_weak(value,value+1,std::memory_order_relaxed))return value;}
  }
  struct Core {
    explicit Core(const void* identity, ClockNow source)
        : epoch(identity), wire_epoch(Next(g_next_epoch)),
          clock_now(source ? std::move(source) : [] { return Clock::now(); }) {}
    const void* epoch;
    const uint64_t wire_epoch;
    const ClockNow clock_now;
    Clock::time_point Now() const { return clock_now(); }
    std::atomic<bool> stopped{false};
    mutable std::mutex requests;
    uint64_t last_request = kFirstRequest;
    // Serializes the complete process-launch/registration transaction against
    // StopAll. `creating` is an explicit admission reservation, so capacity and
    // case-folded names remain reserved before starting a potentially slow host.
    std::mutex launch;
    bool wire_epoch_consumed = false;
    mutable std::mutex mutex;
    std::map<uint64_t, std::shared_ptr<Session>> sessions;
    std::map<uint64_t, std::string> creating;
  };
  std::shared_ptr<Core> core_;

  nlohmann::json Error(const nlohmann::json& request, const char* code,
                       uint64_t request_id = 0, const char* stage = nullptr) const {
    if (!request_id && request.is_object() && request.contains("request_id") &&
        request["request_id"].is_number_unsigned())
      request_id = request["request_id"].get<uint64_t>();
    nlohmann::json error{{"code", code}};
    if (stage) error["stage"] = stage;
    return {{"version", kVersion}, {"request_id", request_id}, {"epoch", core_->wire_epoch},
            {"ok", false}, {"error", std::move(error)}};
  }
  nlohmann::json Ok(uint64_t request_id, nlohmann::json result) const {
    return {{"version", kVersion}, {"request_id", request_id}, {"epoch", core_->wire_epoch},
            {"ok", true}, {"result", std::move(result)}};
  }
  static void Fields(const nlohmann::json& request,
                     std::initializer_list<const char*> allowed) {
    for (auto it = request.begin(); it != request.end(); ++it) {
      bool found = false;
      for (const auto* key : allowed) if (it.key() == key) { found = true; break; }
      if (!found) throw std::invalid_argument("UNKNOWN_FIELD");
    }
  }
  static uint64_t Unsigned(const nlohmann::json& object, const char* key) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_number_unsigned())
      throw std::invalid_argument("INVALID_INTEGER");
    return it->get<uint64_t>();
  }
  static std::string String(const nlohmann::json& object, const char* key,
                            size_t limit) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_string() || it->get_ref<const std::string&>().size() > limit)
      throw std::invalid_argument("INVALID_STRING");
    return it->get<std::string>();
  }
  static std::string Fold(std::string value) {
    for (auto& c : value) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    return value;
  }
  void EvictExpiredLocked(Clock::time_point now) {
    for (auto it = core_->sessions.begin(); it != core_->sessions.end();) {
      const auto& s = it->second;
      bool expired = false;
      {
        std::lock_guard lock(s->mutex);
        const bool terminal = s->state == "exited" || s->state == "closed" || s->state == "failed";
        expired = terminal && !s->attached && s->detached_at != Clock::time_point{} &&
                  now - s->detached_at >= kDetachedRetention;
      }
      if (expired) it = core_->sessions.erase(it); else ++it;
    }
  }
  std::shared_ptr<Session> Find(uint64_t id, uint64_t generation) const {
    std::lock_guard lock(core_->mutex);
    const auto it = core_->sessions.find(id);
    if (it == core_->sessions.end() || it->second->generation != generation) return {};
    return it->second;
  }
  static bool Terminal(const std::string& state) {
    return state == "exited" || state == "closed" || state == "failed";
  }
  static nlohmann::json Describe(const Session& s) {
    std::lock_guard lock(s.mutex);
    const auto created_ms=std::chrono::duration_cast<std::chrono::milliseconds>(s.created.time_since_epoch()).count();
    return {{"version", kVersion}, {"session", s.id}, {"generation", s.generation}, {"name", s.name},
            {"created_at_ms", s.created_at_ms}, {"state", s.state}, {"error", s.error}, {"exit_code", s.exit_code},
            {"attached", s.attached}, {"attachment", s.attachment},
            {"output_begin", s.output_begin},
            {"output_end", s.output_end}, {"max_output_bytes", kOutputLimit},
            {"host_max_lifetime_seconds", 1800}};
  }
  static void Append(Session& s, const std::string& bytes,
                     Clock::time_point now) {
    if (bytes.empty()) return;
    if (bytes.size() > UINT64_MAX - s.output_end) {
      s.state = "failed"; s.error = "OUTPUT_OFFSET_OVERFLOW";
      s.terminal_at = s.detached_at = now; s.attached = false; s.attachment = 0;
      return;
    }
    s.output.append(bytes);
    s.output_end += static_cast<uint64_t>(bytes.size());
    if (s.output.size() > kOutputLimit) {
      const size_t trim = s.output.size() - kOutputLimit;
      s.output.erase(0, trim);
      s.output_begin += static_cast<uint64_t>(trim);
    }
  }
  static void DrainWorker(std::shared_ptr<Session> session, ClockNow clock_now) noexcept {
    const auto host = session->host;
    bool stop_host = false;
    try {
      while (true) {
        const auto snap = host->Poll();
        const auto now = clock_now();
        {
          std::lock_guard lock(session->mutex);
          Append(*session, snap.bytes, now);
          if (!snap.error.empty()) session->error = snap.error;
          session->exit_code = snap.code;
          if (snap.state == "running" || snap.state == "starting") {
            if (session->state != "failed" && session->state != "closed") session->state = snap.state;
          } else if (Terminal(snap.state) && !Terminal(session->state)) {
            session->state = snap.state;
            session->terminal_at = now;
            // Preserve the active read attachment for exit-tail delivery. The
            // client may detach explicitly after draining the final bytes.
            if (!session->attached) session->detached_at = now;
          }
          if (session->stopping) break;
          if (session->attached && now - session->last_access >= kAttachIdle) {
            session->attached = false;
            session->attachment = 0;
            session->detached_at = now;
          }
          if (!session->attached && session->detached_at != Clock::time_point{} &&
              now - session->detached_at >= kDetachedRetention) {
            session->stopping = true;
            session->state = "closed";
            stop_host = true;
          }
          if (Terminal(session->state) && session->terminal_at == Clock::time_point{})
            session->terminal_at = now;
          if (Terminal(session->state) && !session->attached &&
              now - session->terminal_at >= kTerminalRetention) {
            session->stopping = true;
            stop_host = true;
          }
          if (stop_host) session->state = "closed";
        }
        if (stop_host) host->Stop();
        if (stop_host) break;
        std::this_thread::sleep_for(kDrainPeriod);
      }
    } catch (...) {
      {
        std::lock_guard lock(session->mutex);
        session->state = "failed";
        session->error = "SESSION_DRAIN_FAILED";
        session->terminal_at = session->detached_at = clock_now();
        session->attached = false; session->attachment = 0; session->stopping = true;
      }
      host->Stop();
    }
    // Host::Stop is nonblocking. Keep draining briefly until terminal cleanup
    // completes, so Host's worker/shared state is never joined by the caller.
    // The tail is best-effort: a failure here must not escape the worker thread.
    try {
      for (int i = 0; i < 100; ++i) {
        const auto snap = host->Poll();
        const auto now = clock_now();
        {
          std::lock_guard lock(session->mutex);
          Append(*session, snap.bytes, now);
          if (!snap.error.empty()) session->error = snap.error;
          session->exit_code = snap.code;
          if (Terminal(snap.state)) {
            if (session->state == "closed" && snap.state == "failed") session->state = "failed";
            break;
          }
        }
        std::this_thread::sleep_for(kDrainPeriod);
      }
    } catch (...) {
    }
  }
  nlohmann::json Create(const nlohmann::json& r, uint64_t request_id) {
    // Keep admission through host startup, registration and drain-thread launch.
    // StopAll acquires the same gate before setting stopped, so no process can
    // escape the transport epoch behind its clear.
    std::lock_guard launch_lock(core_->launch);
    if (core_->stopped.load()) return Error(r, "EPOCH_CLOSED", request_id, "admission");
    Fields(r, {"version", "request_id", "operation", "name", "columns", "rows"});
    const auto name = String(r, "name", kMaxName);
    if (!ValidName(name)) return Error(r, "INVALID_NAME", request_id, "validate");
    if (!r.contains("columns") || !r["columns"].is_number_unsigned() ||
        !r.contains("rows") || !r["rows"].is_number_unsigned())
      return Error(r, "INVALID_SIZE", request_id, "validate");
    const auto columns = r["columns"].get<uint64_t>();
    const auto rows = r["rows"].get<uint64_t>();
    if (columns < 2 || columns > 500 || rows < 2 || rows > 300)
      return Error(r, "INVALID_SIZE", request_id, "validate");
    if (!pty::Process{}.Available()) return Error(r, "CONPTY_UNAVAILABLE", request_id, "environment");
    const uint64_t reservation = Next(g_next_session);
    if (!reservation) return Error(r, "IDENTITY_EXHAUSTED", request_id, "admission");
    const auto folded_name = Fold(name);
    {
      std::lock_guard lock(core_->mutex);
      EvictExpiredLocked(core_->Now());
      if (core_->stopped.load()) return Error(r, "EPOCH_CLOSED", request_id, "admission");
      if (core_->sessions.size() + core_->creating.size() >= kMaxSessions)
        return Error(r, "SESSION_LIMIT", request_id, "admission");
      for (const auto& [_, s] : core_->sessions) {
        std::lock_guard session_lock(s->mutex);
        if (Fold(s->name) == folded_name) return Error(r, "NAME_IN_USE", request_id, "admission");
      }
      for (const auto& [_, pending_name] : core_->creating)
        if (Fold(pending_name) == folded_name) return Error(r, "NAME_IN_USE", request_id, "admission");
      core_->creating.emplace(reservation, name);
    }
    struct ReservationGuard {
      std::shared_ptr<Core> core;
      uint64_t token;
      ~ReservationGuard() { std::lock_guard lock(core->mutex); core->creating.erase(token); }
    } reservation_guard{core_, reservation};
    auto host = pty::Host::Start(static_cast<short>(columns), static_cast<short>(rows));
    if (!host) return Error(r, "PTY_UNAVAILABLE_OR_LIMIT", request_id, "process_start");
    struct HostStopGuard {
      std::shared_ptr<pty::Host> host;
      bool committed = false;
      ~HostStopGuard() { if (host && !committed) host->Stop(); }
    } host_guard{host};
    auto s = std::make_shared<Session>();
    s->id = reservation;
    s->generation = Next(g_next_generation);
    if(!s->generation) return Error(r,"IDENTITY_EXHAUSTED",request_id,"admission");
    s->name = name; s->host = host; s->created = s->last_access = s->detached_at = core_->Now();s->created_at_ms=static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count());
    {
      std::lock_guard lock(core_->mutex);
      EvictExpiredLocked(core_->Now());
      if (core_->stopped.load() || core_->sessions.size() >= kMaxSessions) {
        host->Stop(); return Error(r, core_->stopped.load() ? "EPOCH_CLOSED" : "SESSION_LIMIT", request_id, "admission");
      }
      for (const auto& [_, existing] : core_->sessions) {
        std::lock_guard session_lock(existing->mutex);
        if (Fold(existing->name) == Fold(name)) { host->Stop(); return Error(r, "NAME_IN_USE", request_id, "admission"); }
      }
      core_->sessions.emplace(s->id, s);
    }
    std::thread worker;
    try {
      worker = std::thread([s, clock_now = core_->clock_now] { DrainWorker(s, clock_now); });
      worker.detach();
      host_guard.committed = true;
    } catch (...) {
      {
        std::lock_guard session_lock(s->mutex);
        s->stopping = true;
        s->attached = false;
        s->attachment = 0;
        s->state = "closed";
        s->detached_at = core_->Now();
      }
      host->Stop();
      if (worker.joinable()) worker.join();
      { std::lock_guard lock(core_->mutex); core_->sessions.erase(s->id); }
      return Error(r, "DRAIN_WORKER_FAILED", request_id, "worker_start");
    }
    return Ok(request_id, {{"version", kVersion}, {"session", s->id},
                            {"generation", s->generation}, {"name", s->name},
                            {"state", "starting"},
                            {"output_begin", uint64_t{0}}, {"output_end", uint64_t{0}},
                            {"host_max_lifetime_seconds", 1800}});
  }
  nlohmann::json List(uint64_t request_id) {
    std::vector<std::shared_ptr<Session>> copy;
    {
      std::lock_guard lock(core_->mutex);
      EvictExpiredLocked(core_->Now());
      for (const auto& [_, s] : core_->sessions) copy.push_back(s);
    }
    auto rows = nlohmann::json::array();
    for (const auto& s : copy) rows.push_back(Describe(*s));
    return Ok(request_id, {{"version", kVersion}, {"sessions", std::move(rows)}});
  }
  std::shared_ptr<Session> Target(const nlohmann::json& r, uint64_t request_id,
                                  nlohmann::json& error) const {
    const auto id = Unsigned(r, "session"), generation = Unsigned(r, "generation");
    auto s = Find(id, generation);
    if (!s) error = Error(r, "STALE_SESSION", request_id, "lookup");
    return s;
  }
  nlohmann::json Rename(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "name"});
    auto name = String(r, "name", kMaxName);
    if (!ValidName(name)) return Error(r, "INVALID_NAME", request_id, "validate");
    nlohmann::json error;
    auto s = Target(r, request_id, error); if (!s) return error;
    {
      std::lock_guard lock(core_->mutex);
      for (const auto& [id, other] : core_->sessions) if (id != s->id) {
        std::lock_guard other_lock(other->mutex);
        if (Fold(other->name) == Fold(name)) return Error(r, "NAME_IN_USE", request_id, "rename");
      }
      std::lock_guard session_lock(s->mutex);
      if (Terminal(s->state) || s->stopping) return Error(r, "SESSION_TERMINAL", request_id, "rename");
      s->name = std::move(name); s->last_access = core_->Now();
    }
    return Ok(request_id, Describe(*s));
  }
  nlohmann::json Attach(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "offset"});
    const auto id = Unsigned(r, "session");
    const auto generation = Unsigned(r, "generation");
    std::shared_ptr<Session> s;
    {
      std::lock_guard manager_lock(core_->mutex);
      EvictExpiredLocked(core_->Now());
      const auto it = core_->sessions.find(id);
      if (it == core_->sessions.end() || it->second->generation != generation)
        return Error(r, "STALE_SESSION", request_id, "lookup");
      s = it->second;
    }
    std::lock_guard lock(s->mutex);
    if (s->stopping || s->state == "closed") return Error(r, "SESSION_TERMINAL", request_id, "attach");
    if (s->attached) return Error(r, "ATTACH_BUSY", request_id, "attach");
    const uint64_t requested = r.contains("offset") ? Unsigned(r, "offset") : s->output_end;
    if (requested > s->output_end) return Error(r, "INVALID_OFFSET", request_id, "attach");
    s->attachment = Next(g_next_attachment);
    if (!s->attachment) return Error(r, "IDENTITY_EXHAUSTED", request_id, "attach");
    s->attached = true; s->last_access = core_->Now(); s->detached_at = {};
    const bool gap = requested < s->output_begin;
    const auto offset = gap ? s->output_begin : requested;
    return Ok(request_id, {{"version", kVersion}, {"session", s->id},
        {"generation", s->generation}, {"attachment", s->attachment},
        {"offset", offset}, {"gap", gap}, {"output_begin", s->output_begin},
        {"output_end", s->output_end}, {"state", s->state}, {"error", s->error},
        {"host_max_lifetime_seconds", 1800}});
  }
  nlohmann::json Detach(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "attachment"});
    nlohmann::json error; auto s = Target(r, request_id, error); if (!s) return error;
    const auto attachment = Unsigned(r, "attachment");
    nlohmann::json result;
    {
      std::lock_guard lock(s->mutex);
      if (!s->attached || attachment != s->attachment) return Error(r, "STALE_ATTACHMENT", request_id, "detach");
      s->attached = false; s->attachment = 0; s->last_access = core_->Now(); s->detached_at = s->last_access;
      result = { {"version", kVersion}, {"session", s->id}, {"generation", s->generation},
          {"attachment", attachment}, {"name", s->name}, {"state", s->state},
          {"error", s->error}, {"exit_code", s->exit_code}, {"output_begin", s->output_begin},
          {"output_end", s->output_end}, {"attached", false}, {"host_max_lifetime_seconds", 1800} };
    }
    return Ok(request_id, std::move(result));
  }
  nlohmann::json Kill(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation"});
    nlohmann::json error; auto s = Target(r, request_id, error); if (!s) return error;
    std::shared_ptr<pty::Host> host;
    {
      std::lock_guard lock(s->mutex);
      // Kill always releases the read attachment so the session can be evicted;
      // an already terminal session keeps its state (tail output stays readable
      // until retention) but a live one is stopped and closed.
      if (s->attached) s->detached_at = core_->Now();
      s->attached = false; s->attachment = 0; s->last_access = core_->Now();
      if (!s->stopping && !Terminal(s->state)) {
        s->stopping = true; s->state = "closed";
        if (s->terminal_at == Clock::time_point{}) s->terminal_at = core_->Now();
        host = s->host;
      }
    }
    if (host) host->Stop();
    return Ok(request_id, Describe(*s));
  }
  nlohmann::json Read(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "attachment", "offset", "max_bytes"});
    nlohmann::json error; auto s = Target(r, request_id, error); if (!s) return error;
    const auto attachment = Unsigned(r, "attachment"), offset = Unsigned(r, "offset");
    const auto max_bytes = Unsigned(r, "max_bytes");
    if (max_bytes == 0 || max_bytes > kMaxRead) return Error(r, "INVALID_SIZE", request_id, "read");
    std::lock_guard lock(s->mutex);
    if (!s->attached || attachment != s->attachment) return Error(r, "STALE_ATTACHMENT", request_id, "read");
    s->last_access = core_->Now();
    if (offset < s->output_begin) {
      auto gap=Error(r, "OUTPUT_GAP", request_id, "read");
      gap["error"]["output_begin"]=s->output_begin;
      gap["error"]["output_end"]=s->output_end;
      return gap;
    }
    if (offset > s->output_end) return Error(r, "INVALID_OFFSET", request_id, "read");
    const uint64_t distance = s->output_end - offset;
    const size_t count = static_cast<size_t>(std::min<uint64_t>(distance, max_bytes));
    const size_t index = static_cast<size_t>(offset - s->output_begin);
    const std::string bytes = s->output.substr(index, count);
    if (bytes.size() > UINT64_MAX - offset) return Error(r, "OFFSET_OVERFLOW", request_id, "read");
    return Ok(request_id, {{"version", kVersion}, {"session", s->id},
        {"generation", s->generation}, {"attachment", s->attachment},
        {"offset", offset}, {"next_offset", offset + static_cast<uint64_t>(bytes.size())},
        {"output_begin", s->output_begin}, {"output_end", s->output_end},
        {"bytes", pty::Encode(bytes)}, {"state", s->state},
        {"error", s->error}, {"exit_code", s->exit_code}, {"gap", false}});
  }
  nlohmann::json Input(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "attachment", "bytes"});
    nlohmann::json error; auto s = Target(r, request_id, error); if (!s) return error;
    const auto attachment = Unsigned(r, "attachment");
    std::string bytes; if (!r.contains("bytes") || !pty::Decode(r["bytes"], bytes)) return Error(r, "INVALID_BYTES", request_id, "input");
    std::lock_guard lock(s->mutex);
    if (!s->attached || attachment != s->attachment) return Error(r, "STALE_ATTACHMENT", request_id, "input");
    if (s->state != "running" || s->stopping) return Error(r, "NOT_READY", request_id, "input");
    s->last_access = core_->Now();
    if (!s->host->Input(std::move(bytes))) return Error(r, "INPUT_REJECTED", request_id, "input");
    return Ok(request_id, {{"version", kVersion}, {"session", s->id},
        {"generation", s->generation}, {"attachment", s->attachment},
        {"accepted", true}, {"state", s->state}});
  }
  nlohmann::json Resize(const nlohmann::json& r, uint64_t request_id) {
    Fields(r, {"version", "request_id", "operation", "session", "generation", "attachment", "columns", "rows"});
    nlohmann::json error; auto s = Target(r, request_id, error); if (!s) return error;
    const auto attachment = Unsigned(r, "attachment"), columns = Unsigned(r, "columns"), rows = Unsigned(r, "rows");
    if (columns < 2 || columns > 500 || rows < 2 || rows > 300) return Error(r, "INVALID_SIZE", request_id, "resize");
    std::lock_guard lock(s->mutex);
    if (!s->attached || attachment != s->attachment) return Error(r, "STALE_ATTACHMENT", request_id, "resize");
    if (s->stopping || Terminal(s->state)) return Error(r, "SESSION_TERMINAL", request_id, "resize");
    s->last_access = core_->Now();
    if (!s->host->Resize(static_cast<short>(columns), static_cast<short>(rows))) return Error(r, "RESIZE_REJECTED", request_id, "resize");
    return Ok(request_id, {{"version", kVersion}, {"session", s->id},
        {"generation", s->generation}, {"attachment", s->attachment},
        {"accepted", true}, {"state", s->state}});
  }
};
} // namespace crossdesk::terminal::sessions
#endif
