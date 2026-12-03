#include "runtime/gui_runtime.h"
#include <stream_names.h>
#include "screen_lock.h"
#include "runtime/system_operation_request.h"
#ifdef _WIN32
#include "platform/windows/quick_apps.h"
#endif

namespace crossdesk {
void GuiRuntime::HandleAutomation(const std::string& remote_id,
                                  const nlohmann::json& request) {
  using nlohmann::json;
  if (request.value("version", json{}) != 1 || !request.contains("id") ||
      !request["id"].is_number_unsigned() || request["id"].get<uint64_t>() == 0)
    return;
  const auto source = ControllerEvents(remote_id);
  if (!source || !source->DataAllowed()) return;
  const auto id = request["id"].get<uint64_t>();
  ControllerTransportEpochs::Lease epoch;
  {
    std::lock_guard lock(automation_mutex_);
    epoch = controller_transport_epochs_.Current(remote_id);
    if (!epoch || automation_closing_) return;
  }
  const auto reply = [this, remote_id, id, source, epoch](bool ok, json result) {
    const auto current = ControllerEvents(remote_id);
    if (!epoch->active.load() || current != source || !current->DataAllowed()) return;
    const auto message = json{{"type", "automation_result"}, {"version", 1},
        {"id", id}, {"ok", ok}, {ok ? "result" : "error", std::move(result)}}.dump();
    SendControllerData(remote_id, message.data(), message.size(), kControlStream);
  };
  try {
    const auto method = request.value("method", std::string{});
    if (method == "capabilities") {
      json capabilities{{"input_ack", true}, {"clipboard", true}, {"files", true}};
#if defined(_WIN32) || defined(__APPLE__) || (defined(__linux__) && !defined(__OHOS__))
      capabilities["system"] = true;
      capabilities["desktop"] = true;
#endif
#ifdef _WIN32
      const bool terminal_user = unattended_host_ ? UserSessionFeaturesAvailable() : RemoteSystemUserContext();
      capabilities["terminal_pty_version"] = terminal_user && terminal::pty::Process{}.Available() ? 2 : 0;
      capabilities["terminal_version"] = terminal_user ? 1 : 0;
      capabilities["terminal_sessions_version"] =
          terminal_user && terminal::pty::Process{}.Available()
              ? terminal::sessions::kVersion : 0;
      capabilities["system_operations_version"] = 1;
      capabilities["system_operations"] = json::array({"status", "lock", "send_sas"});
      if (!unattended_host_ && RemoteSystemUserContext())
        for (const char* operation : {"reboot", "shutdown", "speaker_mute", "lock_on_disconnect"})
          capabilities["system_operations"].push_back(operation);
#endif
      reply(true, std::move(capabilities));
    } else if (method == "input") {
      RemoteAction action{};
      if (!request.contains("arguments") ||
          !action.from_json(request["arguments"].dump())) {
        reply(false, "INVALID_ARGUMENT");
        return;
      }
      const auto result = remote_input_.Push(remote_id, action,
          [reply](InputOutcome outcome) {
            reply(true, {{"state", InputOutcomeName(outcome)}});
          });
      FreeRemoteAction(action);
      if (result == RemoteInputDispatcher::Result::rejected ||
          result == RemoteInputDispatcher::Result::overflow)
        reply(false, "INPUT_REJECTED");
#if defined(_WIN32) || defined(__APPLE__) || (defined(__linux__) && !defined(__OHOS__))
    } else if (method == "desktop") {
      const auto arguments = request.at("arguments");
      if (!arguments.is_object()) { reply(false, "INVALID_ARGUMENT"); return; }
      std::lock_guard lock(automation_mutex_);
      if (automation_closing_ || automation_tasks_.size() >= 32) { reply(false, "BUSY"); return; }
      const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
      automation_tasks_.push_back([this, source, remote_id, arguments, reply, deadline, epoch] {
        std::lock_guard execution(automation_mutex_);
        if (automation_closing_ || !controller_transport_epochs_.IsCurrent(remote_id, epoch)) return;
        if (std::chrono::steady_clock::now() > deadline) { reply(false, "REQUEST_EXPIRED"); return; }
        if (ControllerEvents(remote_id) != source || !IsAuthorizedController(remote_id)) return;
        try { reply(true, desktop_automation_.Execute(remote_id, arguments)); }
        catch (const std::exception& error) {
          const std::string code = error.what();
          reply(false, !code.empty() && code.size() <= 64 && code.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") == std::string::npos
              ? code : "UI_AUTOMATION_FAILED");
        }
      });
#endif
    } else if (method == "apps") {
      const auto command = quick_apps::Command::Parse(request.at("arguments"));
      if (!command) { reply(false, "INVALID_ARGUMENT"); return; }
      std::lock_guard lock(automation_mutex_);
      if (automation_closing_ || !controller_transport_epochs_.IsCurrent(remote_id, epoch)) return;
      if (id <= epoch->last_apps_request) { reply(false, "STALE_REQUEST"); return; }
      epoch->last_apps_request = id;
      const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(5);
      if (!quick_apps_worker_.Submit([this, source, remote_id, id, command = *command, reply, deadline, epoch] {
        // Publication is serialized with disconnect, but COM/FS/shell work is
        // always outside automation_mutex_ and never on the UI event loop.
        const auto current = [&] {
          return !automation_closing_ && controller_transport_epochs_.IsCurrent(remote_id, epoch) &&
                 ControllerEvents(remote_id) == source && IsAuthorizedController(remote_id);
        };
        const auto finish = [&](bool ok, json result) {
          std::lock_guard lock(automation_mutex_);
          if (current()) reply(ok, std::move(result));
        };
        quick_apps::Entry app;
        {
          std::lock_guard lock(automation_mutex_);
          if (!current()) return;
          if (std::chrono::steady_clock::now() > deadline) { reply(false, "REQUEST_EXPIRED"); return; }
#ifdef _WIN32
          if (unattended_host_ || !RemoteSystemUserContext()) { reply(false, "USER_SESSION_REQUIRED"); return; }
          if (!command.list) {
            const auto found = epoch->apps_catalogue.find(command.app);
            if (found == epoch->apps_catalogue.end()) { reply(false, "APP_NOT_ENUMERATED"); return; }
            app = found->second;
          }
#else
          reply(false, "UNSUPPORTED_OPERATION"); return;
#endif
        }
#ifdef _WIN32
        try {
          if (command.list) {
            const auto apps = quick_apps::Enumerate();
            json rows = json::array();
            std::map<std::string, quick_apps::Entry> catalogue;
            for (const auto& item : apps) {
              rows.push_back({{"id", item.id}, {"name", item.name}});
              catalogue.emplace(item.id, item);
            }
            std::lock_guard lock(automation_mutex_);
            if (!current()) return;
            epoch->apps_catalogue = std::move(catalogue);
            reply(true, {{"apps", std::move(rows)}});
          } else if (command.icon) {
            finish(true, {{"icon", quick_apps::Icon(app)}});
          } else {
            // Prepare/revalidate the host-owned shortcut off-lock. A launch
            // commits under the disconnect mutex immediately before OS dispatch.
            // Disconnect cancels all uncommitted work; an already committed OS
            // action cannot be recalled. No shell call holds the global lock.
            const bool accepted = quick_apps::Launch(app, [&] {
              std::lock_guard lock(automation_mutex_);
              if (!current() || std::chrono::steady_clock::now() > deadline) return false;
              epoch->last_apps_committed = id;
              return true;
            });
            finish(accepted, accepted ? json{{"accepted", true}} : json("LAUNCH_FAILED"));
          }
        } catch (...) { finish(false, "APPS_UNAVAILABLE"); }
#endif
      })) reply(false, "BUSY");
    } else if (method == "terminal_pty") {
#ifdef _WIN32
      const auto args=request.at("arguments");
      if(!args.is_object()||!args.contains("operation")||!args["operation"].is_string()||args.size()>5){reply(false,"INVALID_ARGUMENT");return;}
      for(auto it=args.begin();it!=args.end();++it)if(it.key()!="operation"&&it.key()!="session"&&it.key()!="bytes"&&it.key()!="columns"&&it.key()!="rows"){reply(false,"INVALID_ARGUMENT");return;}
      const auto operation=args["operation"].get<std::string>();
      if(operation!="start"&&operation!="input"&&operation!="poll"&&operation!="resize"&&operation!="close"){reply(false,"INVALID_ARGUMENT");return;}
      std::string bytes;short columns=100,rows=30;
      if(operation=="input"&&(!args.contains("bytes")||!terminal::pty::Decode(args["bytes"],bytes))){reply(false,"INVALID_ARGUMENT");return;}
      if(operation=="start"||operation=="resize"){
        if(!args.contains("columns")||!args["columns"].is_number_unsigned()||!args.contains("rows")||!args["rows"].is_number_unsigned()||args["columns"].get<uint64_t>()<2||args["columns"].get<uint64_t>()>500||args["rows"].get<uint64_t>()<2||args["rows"].get<uint64_t>()>300){reply(false,"INVALID_ARGUMENT");return;}
        columns=args["columns"].get<short>();rows=args["rows"].get<short>();
      }
      std::lock_guard execution(automation_mutex_);
      if(automation_closing_||!controller_transport_epochs_.IsCurrent(remote_id,epoch)||ControllerEvents(remote_id)!=source||!IsAuthorizedController(remote_id))return;
      if(unattended_host_||!RemoteSystemUserContext()||!terminal::pty::Process{}.Available()){reply(false,"USER_SESSION_REQUIRED");return;}
      if(id<=epoch->last_pty_request){reply(false,"STALE_REQUEST");return;}epoch->last_pty_request=id;
      if(operation=="start"){
        if(epoch->pty_session)epoch->pty_session->Stop();
        epoch->pty_session=terminal::pty::Host::Start(columns,rows);epoch->pty_id=id;
        if(!epoch->pty_session){reply(false,"PTY_LIMIT");return;}
      }else{
        if(!args.contains("session")||!args["session"].is_number_unsigned()||args["session"].get<uint64_t>()!=epoch->pty_id||!epoch->pty_session){reply(false,"STALE_SESSION");return;}
        if(operation=="input"&&!epoch->pty_session->Input(std::move(bytes))){reply(false,"INPUT_REJECTED");return;}
        if(operation=="resize"&&!epoch->pty_session->Resize(columns,rows)){reply(false,"RESIZE_REJECTED");return;}
        if(operation=="close")epoch->pty_session->Stop();
      }
      auto snapshot = epoch->pty_session->Poll();
      // Close acknowledges the accepted cancellation immediately; Stop is async.
      if (operation == "close") snapshot.state = "closed";
      reply(true,{{"version",2},{"session",epoch->pty_id},{"state",snapshot.state},{"bytes",terminal::pty::Encode(snapshot.bytes)},{"exit_code",snapshot.code},{"error",snapshot.error},{"accepted",true}});
#else
      reply(false,"WINDOWS_REQUIRED");
#endif
    } else if (method == "terminal") {
#ifdef _WIN32
      const auto args = request.at("arguments");
      if (!args.is_object() || !args.contains("operation") || !args["operation"].is_string()) { reply(false, "INVALID_ARGUMENT"); return; }
      const auto operation = args["operation"].get<std::string>();
      std::lock_guard execution(automation_mutex_);
      if (automation_closing_ || !controller_transport_epochs_.IsCurrent(remote_id, epoch) ||
          ControllerEvents(remote_id) != source || !IsAuthorizedController(remote_id)) return;
      if (unattended_host_ || !RemoteSystemUserContext()) { reply(false, "USER_SESSION_REQUIRED"); return; }
      if (id <= epoch->last_terminal_request) { reply(false, "STALE_REQUEST"); return; }
      epoch->last_terminal_request = id;
      if (operation == "start") {
        if (epoch->terminal_session) epoch->terminal_session->Stop();
        epoch->terminal_session = terminal::HostSession::Start(); epoch->terminal_id = id;
        if (!epoch->terminal_session) { reply(false, "TERMINAL_LIMIT"); return; }
      } else {
        if (!args.contains("session") || !args["session"].is_number_unsigned() ||
            args["session"].get<uint64_t>() != epoch->terminal_id || !epoch->terminal_session) { reply(false, "STALE_SESSION"); return; }
        if (operation == "input") {
          if (!args.contains("text") || !args["text"].is_string() ||
              !epoch->terminal_session->Input(args["text"].get<std::string>())) { reply(false, "INPUT_REJECTED"); return; }
        } else if (operation == "close") epoch->terminal_session->Stop();
        else if (operation != "poll") { reply(false, "INVALID_ARGUMENT"); return; }
      }
      const auto snapshot = epoch->terminal_session->Poll();
      // Some legacy command-line programs ignore CP65001. Replace malformed
      // byte sequences before the common reply serializer sees them.
      auto result = json{{"session", epoch->terminal_id}, {"state", snapshot.state},
          {"output", snapshot.output}, {"exit_code", snapshot.exit_code},
          {"truncated", snapshot.truncated}, {"error", snapshot.error}};
      reply(true, json::parse(result.dump(-1, ' ', false, json::error_handler_t::replace)));
#else
      reply(false, "WINDOWS_REQUIRED");
#endif
    } else if (method == "terminal_sessions") {
#ifdef _WIN32
      std::lock_guard execution(automation_mutex_);
      if (automation_closing_ || !controller_transport_epochs_.IsCurrent(remote_id, epoch) ||
          ControllerEvents(remote_id) != source || !IsAuthorizedController(remote_id)) return;
      if (unattended_host_ || !RemoteSystemUserContext() || !terminal::pty::Process{}.Available()) {
        reply(false, "USER_SESSION_REQUIRED"); return;
      }
      if (!epoch->terminal_sessions)
        epoch->terminal_sessions = std::make_unique<terminal::sessions::Manager>(epoch.get());
      const auto result = epoch->terminal_sessions->Handle(epoch.get(), request.at("arguments"));
      reply(result.value("ok", false), result);
#else
      reply(false, "WINDOWS_REQUIRED");
#endif
    } else if (method == "system") {
      const auto command = SystemOperationRequest::Parse(request.at("arguments"));
      if (!command || id > UINT32_MAX) { reply(false, "INVALID_ARGUMENT"); return; }
      std::lock_guard lock(automation_mutex_);
      if (automation_closing_ || automation_tasks_.size() >= 32) { reply(false, "BUSY"); return; }
      // Never execute a replayed destructive request. IDs increase for each
      // controller transport; disconnect clears this bounded per-peer state.
      if (!controller_transport_epochs_.IsCurrent(remote_id, epoch)) return;
      if (id <= epoch->last_system_request) { reply(false, "STALE_REQUEST"); return; }
      epoch->last_system_request = id;
      const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
      automation_tasks_.push_back([this, source, remote_id, command = *command, reply, deadline, epoch] {
        // Serialize validation and the complete side effect with disconnect
        // invalidation/restoration. No stale task can acquire a mute lease or
        // perform a power command after its transport has been torn down.
        std::lock_guard execution(automation_mutex_);
        if (automation_closing_ || !controller_transport_epochs_.IsCurrent(remote_id, epoch)) return;
        const auto& operation = command.operation;
        if (std::chrono::steady_clock::now() > deadline) { reply(false, "REQUEST_EXPIRED"); return; }
        if (ControllerEvents(remote_id) != source || !IsAuthorizedController(remote_id)) return;
#if defined(_WIN32) || defined(__APPLE__) || (defined(__linux__) && !defined(__OHOS__))
        if (operation == "status") {
          const auto state = QueryScreenLock();
          json result{{"lock_state", state == ScreenLockState::locked ? "locked"
              : state == ScreenLockState::unlocked ? "unlocked" : "unknown"}};
#ifdef _WIN32
          result["interactive_stage"] = WindowsInputStage();
          result["service_available"] = local_service_available_.load();
          result["send_sas_available"] = local_service_available_.load();
          if (!unattended_host_ && RemoteSystemUserContext())
            if (const auto muted = QueryRemoteSpeakerMute()) result["speaker_muted"] = *muted;
          result["speaker_muted_by_remote"] = remote_speaker_mute_.Active();
          result["lock_on_disconnect"] = config_center_->IsLockOnDisconnect();
#else
          result["send_sas_available"] = false;
#endif
          reply(true, std::move(result));
        } else if (operation == "lock") {
          reply(true, {{"accepted", LockScreen()}});
        } else if (operation == "send_sas") {
#ifdef _WIN32
          if (!local_service_available_.load()) { reply(false, "SERVICE_UNAVAILABLE"); return; }
          pending_windows_service_sas_.store(true);
          reply(true, {{"accepted", true}, {"state", "queued"}});
#else
          reply(false, "UNSUPPORTED_OPERATION");
#endif
        } else {
#ifdef _WIN32
          if (unattended_host_ || !RemoteSystemUserContext()) {
            reply(false, "USER_SESSION_REQUIRED"); return;
          }
          bool accepted = false;
          if (operation == "speaker_mute") {
            accepted = remote_speaker_mute_.Set(remote_id, command.enabled,
                                                command.restore_on_disconnect);
          } else if (operation == "lock_on_disconnect") {
            // This is the existing host policy, so network loss/crash is covered
            // too, and multiple controllers retain the last-controller rule.
            accepted = config_center_->SetLockOnDisconnect(command.enabled) == 0;
          } else if (operation == "reboot" || operation == "shutdown") {
            // The reply reports OS acceptance, never completion. Windows may
            // close the transport before that reply reaches the controller.
            accepted = RequestRemotePower(operation == "reboot");
          }
          if (!accepted) { reply(false, "SYSTEM_OPERATION_FAILED"); return; }
          reply(true, {{"accepted", true}, {"operation", operation},
                       {"enabled", command.enabled}});
#else
          reply(false, "UNSUPPORTED_OPERATION");
#endif
        }
#else
        reply(false, "UNSUPPORTED_OPERATION");
#endif
      });
    } else {
      reply(false, "UNSUPPORTED_OPERATION");
    }
  } catch (...) {
    reply(false, "INVALID_ARGUMENT");
  }
}

void GuiRuntime::ProcessAutomationRequests() {
#ifdef _WIN32
  // Retry same-endpoint recovery after temporary audio-device loss without
  // allowing a new session to overwrite the saved baseline.
  remote_speaker_mute_.RetryRestore();
#endif
  std::function<void()> task;
  {
    std::lock_guard lock(automation_mutex_);
    if (automation_tasks_.empty() || automation_closing_) return;
    task = std::move(automation_tasks_.front());
    automation_tasks_.pop_front();
  }
  try { task(); } catch (...) {}
}
} // namespace crossdesk
