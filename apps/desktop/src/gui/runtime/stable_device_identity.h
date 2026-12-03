#pragma once
#ifdef _WIN32
#include <filesystem>
#include <memory>
#include <string>
#include "common/credential_cache.h"
namespace crossdesk {
// User-local cloud credentials only. History encryption and trust/LAN keys stay local.
class StableDeviceIdentity {
 public:
  struct Endpoint { std::string host; int port; bool self_hosted; };
  static std::filesystem::path DefaultDirectory();
  StableDeviceIdentity(std::filesystem::path directory, std::filesystem::path local);
  ~StableDeviceIdentity();
  // Fills `cache` with the identity stored for these two servers. Returns true
  // when the caller must rewrite its own per-folder mirror (first bind, server
  // scope change, or a changed/promoted credential).
  bool Reconcile(credential_cache::CacheV3& cache, Endpoint public_server, Endpoint self_server);
  void Save(const credential_cache::CacheV3& cache);
  // Clears the stored self-hosted identity so the next login registers a fresh
  // device id. Used after the server rejects the signing key bound to a cached
  // identity copied from another install.
  void ResetSelfHosted(Endpoint public_server, Endpoint self_server);
  static bool ReadLocal(const std::filesystem::path&, credential_cache::CacheV3&);
 private:
  struct Impl;
  std::unique_ptr<Impl> impl_;
};
}
#endif
