/*
 * CrossDesk account service client (desktop). See account_client.h.
 */

#include "network/account/account_client.h"

#include <httplib.h>
#include <nlohmann/json.hpp>

#include <algorithm>
#include <chrono>
#include <fstream>
#include <utility>

#include "baked_root_ca.h"
#include "rd_log.h"

namespace crossdesk {
namespace account {

namespace {

// The account service is small and self-hosted; short timeouts keep the panel
// from looking stuck when the server is unreachable.
constexpr int kConnectTimeoutSeconds = 8;
constexpr int kReadTimeoutSeconds = 15;
constexpr int kWriteTimeoutSeconds = 15;
constexpr int kMaxTimeoutMilliseconds = 25000;

constexpr const char* kSessionFile = "account.json";
constexpr const char* kCaCertFile = "account_ca.pem";

long long NowSeconds() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

bool ParseJsonObject(const std::string& body, nlohmann::json* out) {
  if (body.empty()) return false;
  try {
    *out = nlohmann::json::parse(body);
    return out->is_object();
  } catch (const std::exception&) {
    return false;
  }
}

std::string JsonString(const nlohmann::json& json, const char* key) {
  const auto it = json.find(key);
  if (it == json.end() || it->is_null()) return {};
  if (it->is_string()) return it->get<std::string>();
  return it->dump();
}

long long JsonInt(const nlohmann::json& json, const char* key) {
  const auto it = json.find(key);
  if (it == json.end() || !it->is_number()) return 0;
  return it->get<long long>();
}

bool JsonBool(const nlohmann::json& json, const char* key) {
  const auto it = json.find(key);
  if (it == json.end() || !it->is_boolean()) return false;
  return it->get<bool>();
}

httplib::Client MakeClient(const std::string& base_url,
                           const std::string& ca_cert_path) {
  httplib::Client client(base_url);
  client.set_connection_timeout(kConnectTimeoutSeconds);
  client.set_read_timeout(kReadTimeoutSeconds);
  client.set_write_timeout(kWriteTimeoutSeconds);
  client.set_max_timeout(std::chrono::milliseconds(kMaxTimeoutMilliseconds));
  client.set_follow_location(false);
#ifdef CPPHTTPLIB_OPENSSL_SUPPORT
  if (!ca_cert_path.empty()) {
    // Trust the baked root CA only; certificate and host name verification
    // stay enabled.
    client.set_ca_cert_path(ca_cert_path, std::string{});
  }
  client.enable_server_certificate_verification(true);
#else
  (void)ca_cert_path;
#endif
  return client;
}

void FillDevice(const nlohmann::json& entry, Device* device) {
  device->id = JsonString(entry, "id");
  device->note = JsonString(entry, "note");
  device->name = JsonString(entry, "name");
  if (const auto info = entry.find("info"); info != entry.end() && info->is_object()) {
    for (const auto& [key, value] : info->items())
      if (value.is_string() && key.size() <= 16) device->info[key] = value.get<std::string>();
  }
  device->online = JsonBool(entry, "online");
  device->added_at = JsonInt(entry, "added_at");
  device->online_since = JsonInt(entry, "online_since");
  device->last_seen = JsonInt(entry, "last_seen");
}

// Runs on a worker thread: builds its own client and touches no shared state.
Result RequestJson(Result::Kind kind, const std::string& base_url,
                   const std::string& ca_cert_path, const std::string& method,
                   const std::string& path, const std::string& body,
                   const std::string& token) {
  Result result;
  result.kind = kind;

  httplib::Client client = MakeClient(base_url, ca_cert_path);
  httplib::Headers headers{{"Accept", "application/json"}};
  if (!token.empty()) headers.emplace("Authorization", "Bearer " + token);

  httplib::Result response(nullptr, httplib::Error::Unknown);
  try {
    if (method == "GET") {
      response = client.Get(path, headers);
    } else if (method == "DELETE") {
      response = client.Delete(path, headers);
    } else {
      response = client.Post(path, headers, body, "application/json");
    }
  } catch (const std::exception& error) {
    LOG_WARN("Account: {} {} failed: {}", method, path, error.what());
    result.error = "network";
    return result;
  }

  if (!response) {
    LOG_WARN("Account: {} {} transport error={} ({})", method, path,
             static_cast<int>(response.error()),
             httplib::to_string(response.error()));
#ifdef CPPHTTPLIB_OPENSSL_SUPPORT
    if (response.error() == httplib::Error::SSLServerVerification ||
        response.error() == httplib::Error::SSLServerHostnameVerification) {
      LOG_WARN("Account: TLS verification failed; ssl_error={}, openssl={}",
               response.ssl_error(), response.ssl_openssl_error());
      result.error = "tls";
      return result;
    }
#endif
    result.error = "network";
    return result;
  }

  result.http_status = response->status;
  nlohmann::json json;
  const bool parsed = ParseJsonObject(response->body, &json);
  if (response->status < 200 || response->status >= 300) {
    result.error = parsed && !JsonString(json, "error").empty()
                       ? JsonString(json, "error")
                       : "http_" + std::to_string(response->status);
    LOG_INFO("Account: {} {} rejected: status={}, error={}", method, path,
             response->status, result.error);
    return result;
  }

  result.ok = true;
  if (!parsed) return result;

  result.username = JsonString(json, "username");
  result.token = JsonString(json, "token");
  result.expires_at = JsonInt(json, "expires_at");
  const auto devices = json.find("devices");
  if (devices != json.end() && devices->is_array()) {
    result.devices.reserve(devices->size());
    for (const auto& entry : *devices) {
      if (!entry.is_object()) continue;
      Device device;
      FillDevice(entry, &device);
      if (device.id.empty()) continue;
      result.devices.push_back(std::move(device));
    }
  }
  return result;
}

}  // namespace

AccountClient::AccountClient(std::filesystem::path cache_dir,
                             std::string base_url)
    : cache_dir_(std::move(cache_dir)), base_url_(std::move(base_url)) {
  // Direct connections to the self-hosted IP use MiniRTC's baked root CA.
  // The canonical HTTPS origin is publicly trusted and should use the system
  // trust store instead of pinning that IP-only certificate.
  if (base_url_.find(minirtc::kBakedRootCaHost) != std::string::npos &&
      PrepareCaCert())
    ca_cert_path_ = CaCertPath().string();
}

AccountClient::~AccountClient() { Stop(); }

std::filesystem::path AccountClient::SessionPath() const {
  return cache_dir_ / kSessionFile;
}

std::filesystem::path AccountClient::CaCertPath() const {
  return cache_dir_ / kCaCertFile;
}

// The account service uses a self-signed certificate signed by the same root CA
// that minirtc bakes into every client. Write that PEM next to the session file
// so cpp-httplib can verify the chain without disabling verification.
bool AccountClient::PrepareCaCert() {
  if (cache_dir_.empty()) return false;
  std::error_code directory_error;
  std::filesystem::create_directories(cache_dir_, directory_error);
  if (directory_error) {
    LOG_WARN("Account: could not create the cache directory: {}",
             directory_error.message());
    return false;
  }
  const std::string pem = minirtc::kBakedRootCaPem;
  if (pem.empty()) return false;
  const auto path = CaCertPath();
  // Rewrite only when the baked PEM differs; keeps the write off every start.
  {
    std::ifstream existing(path, std::ios::binary);
    if (existing) {
      const std::string content((std::istreambuf_iterator<char>(existing)),
                                std::istreambuf_iterator<char>());
      if (content == pem) return true;
    }
  }
  std::ofstream file(path, std::ios::binary | std::ios::trunc);
  if (!file) {
    LOG_WARN("Account: could not write the root CA file");
    return false;
  }
  file << pem;
  file.close();
  return static_cast<bool>(file);
}

bool AccountClient::ValidDeviceId(const std::string& device_id) {
  if (device_id.size() != 9) return false;
  return std::all_of(device_id.begin(), device_id.end(),
                     [](unsigned char c) { return c >= '0' && c <= '9'; });
}

std::string AccountClient::NormalizeDeviceId(const std::string& input) {
  std::string digits;
  digits.reserve(input.size());
  for (const unsigned char c : input) {
    if (c >= '0' && c <= '9') digits.push_back(static_cast<char>(c));
  }
  return digits.size() > 9 ? std::string{} : digits;
}

void AccountClient::Register(const std::string& username,
                             const std::string& password,
                             Callback callback) {
  const std::string payload =
      nlohmann::json{{"username", username}, {"password", password}}.dump();
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Register;
  Submit(kind,
         [base_url, ca_cert, payload, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "POST", "/api/register",
                              payload, std::string{});
         },
         std::move(callback));
}

void AccountClient::Login(const std::string& username,
                          const std::string& password, Callback callback) {
  const std::string payload =
      nlohmann::json{{"username", username}, {"password", password}}.dump();
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Login;
  Submit(kind,
         [base_url, ca_cert, payload, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "POST", "/api/login",
                              payload, std::string{});
         },
         std::move(callback));
}

void AccountClient::Logout(Callback callback) {
  const std::string token = session_.token;
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Logout;
  Submit(kind,
         [base_url, ca_cert, token, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "POST", "/api/logout",
                              std::string{}, token);
         },
         std::move(callback));
}

void AccountClient::FetchMe(Callback callback) {
  const std::string token = session_.token;
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Me;
  Submit(kind,
         [base_url, ca_cert, token, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "GET", "/api/me",
                              std::string{}, token);
         },
         std::move(callback));
}

void AccountClient::FetchDevices(Callback callback) {
  const std::string token = session_.token;
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Devices;
  Submit(kind,
         [base_url, ca_cert, token, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "GET", "/api/devices",
                              std::string{}, token);
         },
         std::move(callback));
}

void AccountClient::AddDevice(const std::string& device_id,
                              const std::string& note, Callback callback) {
  const std::string payload =
      nlohmann::json{{"device_id", device_id}, {"note", note}}.dump();
  const std::string token = session_.token;
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::AddDevice;
  Submit(kind,
         [base_url, ca_cert, payload, token, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "POST", "/api/devices",
                              payload, token);
         },
         std::move(callback));
}

void AccountClient::Announce(const std::string& device_id,
                             const std::string& name,
                             const std::map<std::string, std::string>& info,
                             Callback callback) {
  nlohmann::json body{{"device_id", device_id}, {"name", name}};
  if (!info.empty()) body["info"] = info;
  const std::string payload = body.dump();
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const Result::Kind kind = Result::Kind::Announce;
  Submit(kind,
         [base_url, ca_cert, payload, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "POST",
                              "/api/devices/announce", payload,
                              std::string{});
         },
         std::move(callback));
}

void AccountClient::RemoveDevice(const std::string& device_id,
                                 Callback callback) {
  const std::string token = session_.token;
  const std::string base_url = base_url_;
  const std::string ca_cert = ca_cert_path_;
  const std::string path = "/api/devices/" + device_id;
  const Result::Kind kind = Result::Kind::RemoveDevice;
  Submit(kind,
         [base_url, ca_cert, path, token, kind]() -> Result {
           return RequestJson(kind, base_url, ca_cert, "DELETE", path,
                              std::string{}, token);
         },
         std::move(callback));
}

void AccountClient::Submit(Result::Kind kind, Request request,
                           Callback callback) {
  if (stopped_) {
    Result aborted;
    aborted.kind = kind;
    aborted.error = "stopped";
    if (callback) callback(aborted);
    return;
  }
  try {
    pending_.push_back(Pending{std::async(std::launch::async, std::move(request)),
                               std::move(callback)});
  } catch (const std::exception& error) {
    LOG_WARN("Account: could not start the request: {}", error.what());
    Result failed;
    failed.kind = kind;
    failed.error = "network";
    if (callback) callback(failed);
  }
}

bool AccountClient::Poll() {
  bool delivered = false;
  for (auto it = pending_.begin(); it != pending_.end();) {
    if (it->future.wait_for(std::chrono::milliseconds(0)) !=
        std::future_status::ready) {
      ++it;
      continue;
    }
    Result result;
    try {
      result = it->future.get();
    } catch (const std::exception& error) {
      LOG_WARN("Account: request failed: {}", error.what());
      result.error = "network";
    } catch (...) {
      LOG_WARN("Account: request failed with an unknown error");
      result.error = "network";
    }
    Callback callback = std::move(it->callback);
    it = pending_.erase(it);
    ApplyResult(result);
    delivered = true;
    if (callback) callback(result);
  }
  return delivered;
}

// Session changes always happen on the UI thread, after the result arrives.
void AccountClient::ApplyResult(Result& result) {
  if (!result.ok) {
    if (result.http_status == 401 && session_.valid() &&
        result.kind != Result::Kind::Login) {
      // The token expired or was revoked on the server.
      LOG_INFO("Account: the server rejected the session; signing out");
      Forget();
    }
    return;
  }
  switch (result.kind) {
    case Result::Kind::Register:
    case Result::Kind::Login:
    case Result::Kind::Me:
      if (result.token.empty()) result.token = session_.token;
      if (result.username.empty()) result.username = session_.username;
      if (result.expires_at == 0) result.expires_at = session_.expires_at;
      if (result.token.empty()) return;
      session_.username = result.username;
      session_.token = result.token;
      session_.expires_at = result.expires_at;
      if (!SaveSession())
        LOG_WARN("Account: could not persist the session token");
      break;
    case Result::Kind::Logout:
      Forget();
      break;
    default:
      break;
  }
}

bool AccountClient::SaveSession() const {
  if (cache_dir_.empty()) return false;
  std::error_code directory_error;
  std::filesystem::create_directories(cache_dir_, directory_error);
  nlohmann::json json{{"username", session_.username},
                      {"token", session_.token},
                      {"expires_at", session_.expires_at}};
  const auto path = SessionPath();
  const auto temporary = path.string() + ".tmp";
  {
    std::ofstream file(temporary, std::ios::binary | std::ios::trunc);
    if (!file) return false;
    file << json.dump(2);
    if (!file) return false;
  }
  std::error_code error;
  std::filesystem::rename(temporary, path, error);
  if (error) {
    std::error_code ignored;
    std::filesystem::remove(temporary, ignored);
    return false;
  }
  return true;
}

bool AccountClient::Restore() {
  if (cache_dir_.empty()) return false;
  std::ifstream file(SessionPath(), std::ios::binary);
  if (!file) return false;
  nlohmann::json json;
  try {
    file >> json;
  } catch (const std::exception&) {
    LOG_WARN("Account: the stored session is not valid JSON; discarding");
    Forget();
    return false;
  }
  if (!json.is_object()) {
    Forget();
    return false;
  }
  Session restored;
  restored.username = JsonString(json, "username");
  restored.token = JsonString(json, "token");
  restored.expires_at = JsonInt(json, "expires_at");
  if (!restored.valid() ||
      (restored.expires_at > 0 && restored.expires_at <= NowSeconds())) {
    LOG_INFO("Account: the stored session is expired or incomplete; discarding");
    Forget();
    return false;
  }
  session_ = std::move(restored);
  return true;
}

void AccountClient::Forget() {
  session_.Clear();
  if (cache_dir_.empty()) return;
  std::error_code error;
  std::filesystem::remove(SessionPath(), error);
}

void AccountClient::Stop() {
  stopped_ = true;
  for (auto& pending : pending_) {
    if (pending.future.valid()) pending.future.wait();
  }
  pending_.clear();
}

}  // namespace account
}  // namespace crossdesk
