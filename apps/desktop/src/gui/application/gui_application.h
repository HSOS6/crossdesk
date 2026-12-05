/*
 * @Author: DI JUNKUN
 * @Date: 2026-09-04
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _GUI_APPLICATION_H_
#define _GUI_APPLICATION_H_

#include <atomic>
#include <chrono>
#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <unordered_map>

#include <remote_action.h>

#include "application/signal_connection_indicator.h"
#include "rendering/video_geometry.h"
#include "runtime/cursor_state_provider.h"
#include "runtime/gui_runtime.h"

namespace crossdesk {

class UpdateChecker;
namespace account { class AccountClient; }
namespace updater { class Controller; }

// Slint application shell. GuiRuntime remains the owner of transport, media,
// device, clipboard, transfer and settings behavior.
class GuiApplication final : private GuiRuntime {
public:
  explicit GuiApplication(std::unique_ptr<ConfigCenter> config = nullptr);
  ~GuiApplication();

  int Run(bool login_launch = false);
#ifdef _WIN32
  int RunUnattended(void* stop_event, void* heartbeat);
#endif

  // Device tools that act on a connected session, for callers outside the
  // session window (the device page). `operation` is "reboot", "shutdown" or
  // "lock"; the result says whether the request was sent, not whether the
  // host carried it out. Both are UI-thread only.
  bool RequestRemoteSystemOperation(const std::string& remote_id,
                                    const std::string& operation);
  // 观看模式: mouse and keyboard stay local while the video keeps playing.
  void SetSessionViewOnly(const std::string& remote_id, bool view_only);

private:
  struct SlintUi;
  struct StreamView;
  StreamView* FindStreamView(const std::string& id);
  struct CursorDeliveryState {
    CursorState last_sent{};
    bool has_sent = false;
    bool feedback_pending = false;
    std::chrono::steady_clock::time_point last_sent_time{};
  };

  void InitializeLogger();
  bool InitializeSettings();
  void LoadHistoryWorkspace();
  bool InitializeSDL();
  void InitializeModules();
  void InitializeUi();
  void InitializeSystemTray();
  void PresentInitialMainWindow();
  void ShowMainWindow(const std::string& activation_token = {});
  bool MinimizeMainWindowToTray();
  void BindMainCallbacks(bool gallery_window = false);
  void BindTrustedDeviceCallbacks(bool gallery_window = false);
  void BindStreamCallbacks(StreamView& view);
  void Tick();
  void UpdateTickInterval();
#ifdef _WIN32
  void TickLocalHost();
  void PollHostPresence(uint64_t now);
  std::unique_ptr<ServiceQueryWorker> host_presence_worker_;
  uint64_t next_host_presence_query_ = 0;
  std::optional<bool> service_host_online_;
  bool service_host_in_other_session_ = false;
#endif
  void PollUpdateCheck();
  void PollAccount();
  void SyncAccountPanel();
  void RefreshAccountDevices();
  // 添加设备；ID 已在账号里时就是改名（服务端的 note 是 upsert 的）。
  void SubmitAccountDevice(const std::string& device_id,
                           const std::string& note);
  void SubmitAccountCredentials(const std::string& username,
                                const std::string& password, bool registration);
  // Main-window shell (2026-11).
  void BindShellCallbacks();
#ifdef _WIN32
  void OpenPortWindow(const std::string& device);
  void TickPortForward();
  bool SendPortFrame(const std::string& device, const nlohmann::json& packet, bool host);
  void OpenSessionTerminal(const std::string& device);
  void TickSessionTerminals();
#endif
  void SyncShell();
  void RebuildAccountDeviceRows(bool force = false);
  void RebuildFavoriteRows();
  void ShowQuickApps(const std::string& device_id);
  void RunDeviceTool(const std::string& device_id, const std::string& tool);
  void RunConnectedDeviceTool(const std::string& device_id, const std::string& tool);
  void ShowToast(const std::string& text);
  void ExportDiagnosticLogs();
  void PollDiagnosticExport();
  void ShareLocalCursorState();
  bool RequestPasswordChange(const std::string &password);
  void HandlePasswordChangeResult();
  void HandleCredentialRecovery();
  void SyncMainWindow();
  void ShowGalleryWindow();
  void CloseGalleryWindow();
  void SyncWindowGeometry(bool gallery_window);
  void ToggleGalleryFullscreen();
  void RestoreWindowGeometry(bool before_show = false,
                             bool gallery_window = false);
  void SyncGallery();
  void GalleryAction(const std::string& action, const std::string& value,
                     bool gallery_window = true);
  bool AddGalleryDevice(const std::string& id, const std::string& password,
                        const std::string& group, bool remember_password, bool direct = false);
  bool ImportGalleryRecent(const std::string& group);
  void DeviceGroupAction(const std::string& action, const std::string& value,
                         bool gallery_window);
  bool SaveDeviceGroups(const std::string& new_group, bool gallery_window);
  bool RenameGroup(const std::string& old_name, const std::string& new_name,
                   bool gallery_window);
  bool DeleteGroup(const std::string& name);
  void ReleasePressedInput(bool preserve_local_ui = false);
  void ReleasePressedMouseButtons(bool relative = false);
  void EndGameMouse(StreamView& view);
  bool FlushGameMouseMotion(StreamView& view);
  void ReleaseControl(bool preserve_local_ui = false);
  void SyncAudioPlayback();
  void SaveGalleryWindowState();
  void SyncAnnouncements();
  void SyncConnectionDialog();
  void SyncPlatformDialogs();
  void SyncStreamWindows();
  void InitializeStreamWindow(StreamView& view);
  void SyncStreamWindow(StreamView& view);
  void ShowStreamWindow(const std::shared_ptr<RemoteSession>& session);
#if defined(__APPLE__)
  void ShowWindowForDockReopen();
#endif
  void SyncStreamVideoFrame(StreamView& view, std::optional<double> timer_lateness_ms);
  void SyncSessionVideoStats();
  void ScheduleNextVideoFrame();
  void PresentPendingVideoFrame(std::optional<double> timer_lateness_ms = std::nullopt);
  // Posted from a decoder thread when a frame becomes presentable. Coalesces
  // multiple wakeups into one event-loop task so a busy UI cannot queue work
  // faster than it drains it.
  void RequestVideoPresent();
  void UpdateVideoFrameScheduler();
  void SyncStreamKeyboardFocus();
  bool RequestWindowFullscreen(StreamView& view);
  bool WindowFullscreenKeyDown();
  void SetStreamKeyboardFocus(StreamView& view, bool focused);
  bool AcceptStreamInput(StreamView& view);
  // Session window chrome: clock, signal bars, window modes, host operations.
  void SyncStreamChrome(StreamView& view);
  void ShowStreamNotice(StreamView& view, const std::string& text);
  bool SendSystemOperation(const std::shared_ptr<RemoteSession>& session,
                           gui_detail::SystemOperationKind kind, bool enabled,
                           bool restore_on_disconnect);
  void SetStreamViewOnly(StreamView& view, bool view_only);
  void SetStreamSmallWindow(StreamView& view, bool enabled);
  void PlaceStreamSmallWindow(StreamView& view);
  void SetStreamWindowFit(StreamView& view, int mode);
  void ApplyStreamWindowOpacity(StreamView& view);
  // Local chords (Ctrl+Alt+F ...). The native keyboard hook queues them; the
  // window-event path asks directly. Neither forwards the chord key.
  void ProcessSessionHotkeys();
  void HandleSessionHotkey(StreamView& view, SessionHotkey action);
  bool HandleStreamWindowHotkey(StreamView& view, const std::string& text,
                                bool pressed, bool control, bool alt, bool shift,
                                bool meta);
  void SyncIncomingControllers();
  void SyncTrustedDevices();
  void SyncFileTransferNotifications();
  void SyncClipboardFileNotification();
  void OpenFileManager(const std::string& remote);
  std::string SessionDisplayName(const std::string& remote);
  void CancelFileTransfer(uint32_t file_id);
#if (defined(__linux__) && !defined(__OHOS__)) && !defined(__APPLE__)
  void SyncXWaylandWindowActivation();
#endif
  void UpdateLocalization();
  void ResetSettingsUi(bool gallery_window = false);
  bool SaveClipboardSyncSetting(bool enabled);
  void SyncMacosModifierSwapSetting();
  bool ValidateSelfHostedSettingsFromUi(bool gallery_window = false);
  bool SaveSettingsFromUi(bool gallery_window = false);
  bool PersistSettingsFromUi(bool gallery_window);
  void StopIdConnections();
  bool CanChangeIpOnlyPolicy() const;
  bool SaveIpOnlyPolicy(bool only);
  void SyncIpOnlyPolicyUi();
#if _WIN32
  uint64_t next_ip_only_conflict_check_ = 0;
  bool ip_only_conflict_ = false;
#endif
  void ApplySettingsFromConfig(bool reconnect);
#if _WIN32 && CROSSDESK_PORTABLE
  void CheckPortableWindowsService();
  void StartPortableWindowsServiceInstall();
  void JoinPortableWindowsServiceInstallThread();
#endif
  void ConnectFromUi(const std::string &remote_id,
                     ConnectionIntent intent = ConnectionIntent::Desktop);
  void DisconnectSession(const std::string &remote_id);
  void CloseDisconnectedSessions();
  void ResetPointerMotion();
  std::optional<VideoPoint> MapRemotePointer(RemoteSession& session, float x, float y,
                                             bool apply_sensitivity = true);
  void SyncPointerShift(bool shift);
  void SendPointerInput(int button, int kind, float x, float y, bool shift,
                        bool relative = false);
  void SendScrollInput(float delta_x, float delta_y, float x, float y, bool shift,
                       bool relative = false);
  void SendKeyInput(const std::string &text, bool pressed, bool control,
                    bool alt, bool shift, bool meta);
  void Cleanup();

  void OpenFileDialog(const std::string& title,
                      std::function<void(std::string)> completion);
#if _WIN32
  void PollReceiveFolderDialog();
  void CancelReceiveFolderDialog();
#endif
  bool OpenUrl(const std::string &url);

  std::unique_ptr<SlintUi> ui_;
  std::unique_ptr<UpdateChecker> update_checker_;
  std::unique_ptr<account::AccountClient> account_client_;
  // Device facts are retried after transient account-service failures.
  bool announced_self_ = false;
  bool self_announce_in_flight_ = false;
  std::chrono::steady_clock::time_point next_self_announce_at_{};
#if CROSSDESK_HAS_UPDATER
  std::unique_ptr<updater::Controller> updater_;
#endif
  CursorStateProvider cursor_state_provider_;
  std::unordered_map<std::string, CursorDeliveryState>
      cursor_delivery_states_;
  uint32_t cursor_state_sequence_ = 0;
  std::chrono::steady_clock::time_point next_video_frame_time_{};
  std::chrono::steady_clock::time_point last_video_frame_gap_log_time_{};
  std::atomic<bool> video_present_queued_{false};
  std::atomic<bool> video_present_enabled_{false};
  SignalConnectionIndicator signal_connection_indicator_;
#if (defined(__linux__) && !defined(__OHOS__)) && !defined(__APPLE__)
  bool use_xwayland_gui_ = false;
  bool use_x11_custom_titlebar_ = false;
#endif
};

} // namespace crossdesk

#endif
