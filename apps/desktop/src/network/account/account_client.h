/*
 * CrossDesk account service client (desktop).
 *
 * Wraps the six account endpoints exposed by the self-hosted account service:
 * register, login, logout, me, devices (list/add/remove). Requests run on
 * worker threads; every result is delivered on the UI thread from Poll(), which
 * never blocks. The account UI therefore stays responsive and only the UI
 * thread mutates the cached session or the Slint properties.
 *
 * TLS uses the root CA that minirtc already bakes in (kBakedRootCaPem). The PEM
 * is copied to the cache directory and handed to cpp-httplib through
 * set_ca_cert_path(); server certificate and host name verification stay on.
 */

#ifndef _ACCOUNT_CLIENT_H_
#define _ACCOUNT_CLIENT_H_

#include <cstdint>
#include <filesystem>
#include <functional>
#include <future>
#include <map>
#include <string>
#include <vector>

namespace crossdesk {
namespace account {

// Default endpoint shared with Android and the web account client. The public
// HTTPS origin is fronted by the signaling proxy and uses the OS trust store.
constexpr const char* kAccountBaseUrl = "https://desk.xinjianya.top";

struct Device {
  std::string id;
  std::string note;
  // 设备上线时自己上报的名字（账号里没改过备注时用它）
  std::string name;
  // Facts the device announced about itself (platform, board, cpu, nic,
  // memory, os, gpu). Empty for devices that never reported them.
  std::map<std::string, std::string> info;
  bool online = false;
  long long added_at = 0;
  long long online_since = 0;
  long long last_seen = 0;
};

struct Session {
  std::string username;
  std::string token;
  long long expires_at = 0;

  bool valid() const { return !token.empty(); }
  void Clear() {
    username.clear();
    token.clear();
    expires_at = 0;
  }
};

struct Result {
  enum class Kind {
    Register,
    Login,
    Logout,
    Me,
    Devices,
    AddDevice,
    RemoveDevice,
    Announce,
  };

  Kind kind = Kind::Login;
  bool ok = false;
  // Non-zero when the server answered; zero for transport/TLS failures.
  int http_status = 0;
  // Machine readable: server error code (e.g. "invalid_credentials",
  // "username_taken", "device_unknown") or a local code ("network",
  // "invalid_json", "http_500"). Empty on success.
  std::string error;
  std::string username;
  std::string token;
  long long expires_at = 0;
  std::vector<Device> devices;
};

class AccountClient {
 public:
  using Callback = std::function<void(const Result&)>;

  // cache_dir: PathManager("CrossDesk").GetCachePath(); the session file
  // (account.json) and the extracted CA PEM live there.
  explicit AccountClient(std::filesystem::path cache_dir,
                         std::string base_url = kAccountBaseUrl);
  ~AccountClient();

  AccountClient(const AccountClient&) = delete;
  AccountClient& operator=(const AccountClient&) = delete;

  // All request methods must be called on the UI thread. The callback runs on
  // the UI thread from Poll().
  void Register(const std::string& username, const std::string& password,
                Callback callback);
  void Login(const std::string& username, const std::string& password,
             Callback callback);
  void Logout(Callback callback);
  void FetchMe(Callback callback);
  void FetchDevices(Callback callback);
  void AddDevice(const std::string& device_id, const std::string& note,
                 Callback callback);
  void RemoveDevice(const std::string& device_id, Callback callback);
  // Announce local device metadata without an account token. The optional
  // callback lets the caller retry after a transient transport failure.
  void Announce(const std::string& device_id, const std::string& name,
                const std::map<std::string, std::string>& info = {},
                Callback callback = {});

  // UI thread: deliver finished results. Returns true when a callback ran, so
  // the caller can re-sync the panel once per batch.
  bool Poll();

  // Loads a persisted session. An expired token is discarded.
  bool Restore();
  // Drops the cached session and the persisted token.
  void Forget();

  const Session& session() const { return session_; }
  bool signed_in() const { return session_.valid(); }

  // Joins outstanding worker threads; safe to call more than once.
  void Stop();

  // Nine ASCII digits, matching the signaling server device id format.
  static bool ValidDeviceId(const std::string& device_id);
  // Nine digits, digits-only input accepted from the panel.
  static std::string NormalizeDeviceId(const std::string& input);

 private:
  struct Pending {
    std::future<Result> future;
    Callback callback;
  };

  using Request = std::function<Result()>;

  void Submit(Result::Kind kind, Request request, Callback callback);
  void ApplyResult(Result& result);
  bool SaveSession() const;
  std::filesystem::path SessionPath() const;
  std::filesystem::path CaCertPath() const;
  bool PrepareCaCert();

  std::filesystem::path cache_dir_;
  std::string base_url_;
  std::string ca_cert_path_;
  Session session_;
  std::vector<Pending> pending_;
  bool stopped_ = false;
};

}  // namespace account
}  // namespace crossdesk

#endif
