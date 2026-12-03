#pragma once
#include <cstdint>
#include <map>
#include <limits>
#include <string>

namespace crossdesk {
// UI-thread admission for service-to-GUI IPC. Epochs increase globally within
// one service process; a new IPC attachment may belong to a restarted service.
// A reattachment therefore requires a fresh authoritative status snapshot.
class MirrorEpochPolicy {
 public:
  using Controllers = std::map<std::string, uint64_t>;
  void Attached() {
    attached_ = true;
    waiting_status_ = ever_attached_;
    ever_attached_ = true;
    // Keep tombstones until a fresh status establishes the new service domain.
  }
  void Detached() {
    attached_ = false;
    waiting_status_ = true;
    for (auto& [_, entry] : seen_) entry.active = false;
  }
  bool Data(const std::string& id, uint64_t epoch) {
    if (!attached_ || waiting_status_ || !Valid(id, epoch)) return false;
    auto found = seen_.find(id);
    if (found != seen_.end()) {
      if (epoch < found->second.epoch ||
          (epoch == found->second.epoch && !found->second.active)) return false;
    }
    seen_[id] = {epoch, true};
    return true;
  }
  // Return the effective snapshot. A stale row must never overwrite an epoch
  // already admitted by an earlier data message. Removed rows leave tombstones.
  Controllers Status(const Controllers& snapshot,
                     uint64_t watermark = (std::numeric_limits<uint64_t>::max)()) {
    if (!attached_) return {};
    if (waiting_status_) {
      seen_.clear();
      waiting_status_ = false;
    }
    // Data can overtake a status while it is being constructed. An omitted
    // generation newer than that snapshot's cutoff has not been revoked.
    for (auto& [id, entry] : seen_)
      if (!snapshot.count(id) && entry.epoch <= watermark) entry.active = false;
    for (const auto& [id, epoch] : snapshot) {
      if (!Valid(id, epoch) || epoch > watermark) continue;
      auto found = seen_.find(id);
      if (found == seen_.end() || epoch > found->second.epoch)
        seen_[id] = {epoch, true};
      // Equal active epochs remain active; equal revoked epochs stay revoked.
    }
    return Active();
  }
  Controllers Active() const {
    Controllers effective;
    for (const auto& [id, entry] : seen_)
      if (entry.active) effective.emplace(id, entry.epoch);
    return effective;
  }
  bool AttachedNow() const { return attached_; }
 private:
  static bool Valid(const std::string& id, uint64_t epoch) {
    return epoch && !id.empty() && id.size() <= 128;
  }
  struct Entry { uint64_t epoch; bool active; };
  std::map<std::string, Entry> seen_;
  bool attached_ = false, ever_attached_ = false, waiting_status_ = false;
};
} // namespace crossdesk
