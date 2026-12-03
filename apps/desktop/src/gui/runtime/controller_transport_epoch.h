#pragma once
#include <atomic>
#include <cstdint>
#include <map>
#include <memory>
#include <string>
#include "runtime/quick_apps_state.h"
#include "features/terminal/terminal_host.h"
#include "features/terminal/conpty_host.h"
#include "features/terminal/terminal_pty_protocol.h"
#include "features/terminal/session_manager.h"

namespace crossdesk {
// Caller serializes every method with automation_mutex_. A token is created
// only by transport admission, never by an incoming command. A long-lived
// signaling PeerEventHandler therefore cannot make queued work cross reconnects.
class ControllerTransportEpochs {
 public:
  struct Token {
    std::atomic<bool> active{true};
    uint64_t last_terminal_request = 0, terminal_id = 0;
    std::shared_ptr<terminal::HostSession> terminal_session;
#ifdef _WIN32
    uint64_t last_pty_request=0,pty_id=0;
    std::shared_ptr<terminal::pty::Host> pty_session;
    std::unique_ptr<terminal::sessions::Manager> terminal_sessions;
#endif
    ~Token() { if (terminal_session) terminal_session->Stop();
#ifdef _WIN32
      if(pty_session)pty_session->Stop();
      if(terminal_sessions)terminal_sessions->StopAll();
#endif
    }
    uint64_t last_system_request = 0;
    uint64_t last_apps_request = 0;
    uint64_t last_apps_committed = 0;
    std::map<std::string, quick_apps::Entry> apps_catalogue;
  };
  using Lease = std::shared_ptr<Token>;
  Lease Connected(const std::string& id) {
    if (const auto current = Current(id)) return current;
    auto lease = std::make_shared<Token>();
    active_[id] = lease;
    return lease;
  }
  Lease Current(const std::string& id) const {
    const auto found = active_.find(id);
    return found == active_.end() || !found->second->active.load()
        ? Lease{} : found->second;
  }
  bool IsCurrent(const std::string& id, const Lease& lease) const {
    return lease && lease->active.load() && Current(id) == lease;
  }
  void Disconnected(const std::string& id) {
    const auto found = active_.find(id);
    if (found == active_.end()) return;
    found->second->active.store(false);
    if (found->second->terminal_session) found->second->terminal_session->Stop();
#ifdef _WIN32
    if(found->second->pty_session)found->second->pty_session->Stop();
       if(found->second->terminal_sessions)found->second->terminal_sessions->StopAll();
#endif
    active_.erase(found);
  }
 private:
  std::map<std::string, Lease> active_;
};
}  // namespace crossdesk
