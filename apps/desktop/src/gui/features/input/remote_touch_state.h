#pragma once
#include <remote_action.h>
#include <algorithm>
#include <map>
#include <memory>
#include <cstdint>
#include <chrono>
#include <string>
#include <vector>

namespace crossdesk {
// Admission, not a data callback, owns epoch renewal. A signaling handler can
// survive disconnect/reconnect, so pointer identity alone is not a session ID.
template<class Source> struct TouchTransportState {
  std::weak_ptr<Source> source;
  uint64_t epoch = 0;
  bool closing = false;
  void Connected(const std::shared_ptr<Source>& current, uint64_t& next) {
    if (!epoch || closing || source.lock() != current) {
      source = current; epoch = ++next; closing = false;
    }
  }
  bool Matches(const std::shared_ptr<Source>& current, uint64_t queued) const {
    return current && !closing && queued && epoch == queued && source.lock() == current;
  }
  // At most one state-only diagnostic per second, shared by ingress/execution.
  bool Diagnose() {
    const auto now = std::chrono::steady_clock::now();
    if (diagnostic_ != std::chrono::steady_clock::time_point{} && now - diagnostic_ < std::chrono::seconds(1)) return false;
    diagnostic_ = now; return true;
  }
 private:
  std::chrono::steady_clock::time_point diagnostic_{};
};
struct TouchGeometry {
  int display_id = 0, left = 0, top = 0, width = 0, height = 0;
  bool operator==(const TouchGeometry& other) const {
    return display_id == other.display_id && left == other.left && top == other.top && width == other.width && height == other.height;
  }
};
struct TouchPoint {
  int id = 0, x = 0, y = 0;
  TouchPhase phase = TouchPhase::update;
  bool canceled = false;
};
// Pure full-frame validation/coordinate adapter. State advances only after OS acceptance.
class RemoteTouchState {
 public:
  enum class Result { ready, stale, busy, invalid, geometry_changed };
  Result Prepare(const std::string& id, const TouchFrame& frame, const TouchGeometry& geometry,
                 std::vector<std::vector<TouchPoint>>& frames) const {
    frames.clear();
    if (!ValidTouchFrame(frame) || id.empty()) return Result::invalid;
    if (!owner_.empty() && owner_ != id) return Result::busy;
    const auto previous = sequences_.find(id);
    if (previous != sequences_.end() && int32_t(frame.seq - previous->second) <= 0) return Result::stale;
    if (frame.cancel) { frames.push_back(CancelFrame()); return Result::ready; }
    if (geometry.width <= 0 || geometry.height <= 0 || frame.display_id != geometry.display_id) return Result::invalid;
    if (!active_.empty() && !(geometry == geometry_)) return Result::geometry_changed;
    std::map<int, TouchPoint> points;
    bool has_up = false;
    for (const auto& c : frame.contacts) {
      const bool exists = active_.count(c.id) != 0;
      if ((c.phase == TouchPhase::down) == exists) return Result::invalid;
      const int x = geometry.left + int((int64_t(c.x) * (geometry.width - 1) + 32767) / 65535);
      const int y = geometry.top + int((int64_t(c.y) * (geometry.height - 1) + 32767) / 65535);
      points.emplace(c.id, TouchPoint{c.id, x, y, c.phase, false});
      has_up |= c.phase == TouchPhase::up;
    }
    for (const auto& item : active_) if (!points.count(item.first)) return Result::invalid;
    // UP must use the previous successful UPDATE coordinates. For any UP, send
    // a complete pre-frame with UPDATE at final positions, then the ending frame.
    // New DOWNs are emitted once in pre-frame and UPDATE in the final frame.
    if (has_up) {
      std::vector<TouchPoint> before;
      for (const auto& item : points) {
        auto point = item.second;
        if (point.phase == TouchPhase::up) point.phase = TouchPhase::update;
        before.push_back(point);
      }
      frames.push_back(std::move(before));
    }
    std::vector<TouchPoint> final;
    for (const auto& item : points) {
      auto point = item.second;
      if (has_up && point.phase == TouchPhase::down) point.phase = TouchPhase::update;
      final.push_back(point);
    }
    frames.push_back(std::move(final));
    return Result::ready;
  }
  void CommitIntermediate(const std::string& id, const std::vector<TouchPoint>& points, const TouchGeometry& geometry) {
    owner_ = id; geometry_ = geometry; active_.clear();
    for (auto point : points) if (point.phase != TouchPhase::up) { point.phase = TouchPhase::update; active_[point.id] = point; }
    if (active_.empty()) owner_.clear();
  }
  void Commit(const std::string& id, const TouchFrame& frame, const std::vector<TouchPoint>& points, const TouchGeometry& geometry) {
    CommitIntermediate(id, points, geometry); sequences_[id] = frame.seq;
    last_frame_ = std::chrono::steady_clock::now();
  }
  std::vector<TouchPoint> CancelFrame() const {
    std::vector<TouchPoint> result;
    for (const auto& item : active_) { auto p = item.second; p.phase = TouchPhase::up; p.canceled = true; result.push_back(p); }
    return result;
  }
  std::vector<TouchPoint> Heartbeat() const {
    std::vector<TouchPoint> result;
    for (const auto& item : active_) result.push_back(item.second);
    return result;
  }
  void CancelCommitted() { active_.clear(); owner_.clear(); }
  void Forget(const std::string& id) { sequences_.erase(id); }
  bool TimedOut() const {
    return Active() && std::chrono::steady_clock::now() - last_frame_ > std::chrono::milliseconds(1500);
  }
  bool Active() const { return !active_.empty(); }
  const std::string& Owner() const { return owner_; }
  const TouchGeometry& Geometry() const { return geometry_; }
 private:
  std::string owner_;
  std::map<int, TouchPoint> active_;
  std::map<std::string, uint32_t> sequences_;
  TouchGeometry geometry_;
  std::chrono::steady_clock::time_point last_frame_{};
};
} // namespace crossdesk
