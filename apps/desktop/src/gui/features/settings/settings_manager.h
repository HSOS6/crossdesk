#ifndef CROSSDESK_GUI_SETTINGS_MANAGER_H_
#define CROSSDESK_GUI_SETTINGS_MANAGER_H_

#include <cstdint>
#include <mutex>
#include <memory>
#include <memory>
#ifdef _WIN32
#include "runtime/stable_device_identity.h"
#endif
#include <optional>
#include <string>
#include <unordered_map>

#include "thumbnail.h"
#include "common/credential_cache.h"

namespace crossdesk {

class GuiRuntime;

// Owns persistent GUI settings and recent-connection aliases. GuiRuntime keeps
// only the runtime/UI state that consumes these values.
class SettingsManager {
public:
  explicit SettingsManager(GuiRuntime &owner);

  int Save();
  int Load();
  bool PrepareIdentityForConnection();
  bool IdentityFailed() const { return identity_failed_; }
  std::string ActiveIdentity() const;
  bool ApplyHostIdentity(const std::string& identity, bool self_hosted);
  // Clears the cached self-hosted device id after the server rejects the local
  // signing key bound to it. The next connection registers a fresh id with the
  // current key instead of retrying an unusable credential forever.
  bool ResetSelfHostedIdentity();

  bool UpgradeHistory();
  bool SelectHistoryServer();
  void ApplyPreviewPreference();
  const std::filesystem::path& HistoryDirectory() const { return history_directory_; }
  int SaveRecentConnectionAliases() const;
  std::string RecentConnectionDisplayName(
      const Thumbnail::RecentConnection &connection) const;
  void SetRecentConnectionAlias(const std::string &remote_id,
                                const std::string &alias);
  void EraseRecentConnectionAlias(const std::string &remote_id);

  // Loads the cached self-hosted identity into the owner's active connection
  // fields. Returns true only when a non-empty identity was restored.
  bool LoadCachedSelfHostedIdentity();
  // Restores the public-server identity kept in the in-memory cache fields.
  // This must run when switching away from a self-hosted server so signal
  // callbacks are matched against the identity used by the replacement peer.
  bool ActivateCachedPublicIdentity();
  void PersistSelfHostedIdentity(const char *client_id);

  // Password rotation is deliberately persisted in two phases. The active
  // credential remains usable while the pending credential records the value
  // that may already have been committed by the server. On the next launch the
  // caller can try the pending credential first and safely fall back to the
  // active credential when the request never reached the server.
  bool StagePendingPasswordChange(const std::string &identity,
                                  bool self_hosted,
                                  const std::string &server_host,
                                  int server_port,
                                  const std::string &request_id);
  std::string PendingPasswordChangeIdentity(
      bool self_hosted, const std::string &server_host,
      int server_port, std::string* request_id = nullptr) const;
  bool PromotePendingPasswordChange();
  bool ClearPendingPasswordChange();

private:
  using Aliases = std::unordered_map<std::string, std::string>;
  static int WriteAliases(const std::filesystem::path& path, const Aliases& aliases);
  static int ReadAliases(const std::filesystem::path& path, Aliases& aliases);
  std::filesystem::path ConfiguredHistoryDirectory() const;
  bool MoveLegacyHistory(const std::filesystem::path& directory);

  using CacheV1 = credential_cache::CacheV1;
  using CacheV2 = credential_cache::CacheV2;
  using CacheV3 = credential_cache::CacheV3;

  int SaveLocked();
  bool ReadV3Locked();
  bool ReadV2Locked();
  void ActivateIdentity(const char *identity, bool self_hosted);

#ifdef _WIN32
  bool UsesStableIdentity() const;
  bool ReconcileStableIdentityLocked();
  std::unique_ptr<StableDeviceIdentity> stable_identity_;
#endif
  bool identity_failed_ = false;
  GuiRuntime &owner_;
  CacheV1 cache_v1_{};
  CacheV2 cache_v2_{};
  CacheV3 cache_v3_{};
  mutable std::mutex cache_mutex_;
  std::shared_ptr<Thumbnail> legacy_history_;
  std::filesystem::path history_directory_;
  std::map<std::filesystem::path, std::shared_ptr<Thumbnail>> history_stores_;
  std::optional<bool> save_previews_;
  Aliases recent_connection_aliases_;
};

} // namespace crossdesk

#endif // CROSSDESK_GUI_SETTINGS_MANAGER_H_
