#include "controller_protocol.h"
#include <cassert>
#include <cmath>
#include <limits>
#include <string>

int main() {
  using namespace crossdesk;
  for (int quality = -1; quality <= 3; ++quality)
    for (int rate : {0, 24, 30, 60, 90, 120, 144, 165})
      for (int preference = -1; preference <= 3; ++preference) {
        const auto message = android_controller::VideoSettingsMessage(quality, rate, preference, UINT32_MAX);
        const bool valid = quality >= 0 && quality <= 2 && IsVideoFrameRate(rate) && preference >= 0 && preference <= 2;
        assert(message.empty() != valid);
        if (!valid) continue;
        // Decode the actual Android outgoing message with the desktop's wire parser.
        RemoteAction desktop{};
        assert(desktop.from_json(message) && desktop.type == video_settings);
        assert(desktop.vs.quality == quality && desktop.vs.frame_rate == rate && desktop.vs.preference == preference);
        assert(desktop.vs.request_id == UINT32_MAX && !desktop.vs.accepted);
        desktop.type = video_settings_status; desktop.vs.accepted = true;
        RemoteAction reply{}; assert(reply.from_json(desktop.to_json()));
        assert(reply.type == video_settings_status && reply.vs.accepted && reply.vs.request_id == UINT32_MAX);
      }
  // The merged wire: touch_frame = 17 carries normalized float contacts and a
  // display id; an empty contacts frame cancels the gesture. relative_mouse is
  // now enum value 20 and ControlType::touch no longer exists.
  RemoteAction touch{};
  touch.type = touch_frame; touch.touch_display = 1;
  touch.contacts = {{0, TouchPhase::down, .25f, .5f}, {1, TouchPhase::move, .5f, .75f}};
  RemoteAction decoded{}; assert(decoded.from_json(touch.to_json()));
  assert(decoded.type == static_cast<ControlType>(17) && decoded.touch_display == 1 &&
         decoded.contacts.size() == 2 && decoded.contacts[0].phase == TouchPhase::down &&
         std::abs(decoded.contacts[1].y - .75f) < 1e-6f);
  RemoteAction cancel{}; cancel.type = touch_frame; cancel.touch_display = 1;
  assert(cancel.to_json().find("\"contacts\":[]") != std::string::npos);
  RemoteAction relative{};
  relative.type = relative_mouse; relative.rm = {10, -10, 1, MouseFlag::move};
  RemoteAction relativeDecoded{}; assert(relativeDecoded.from_json(relative.to_json()));
  assert(relativeDecoded.type == static_cast<ControlType>(20) &&
         relativeDecoded.rm.dx == 10 && relativeDecoded.rm.dy == -10 &&
         relativeDecoded.rm.s == 1 && relativeDecoded.rm.flag == MouseFlag::move);
  MiniRtcNetTrafficStats stats{};
  stats.video_inbound_stats.bitrate = 8'000'000; stats.video_inbound_stats.loss_rate = .02f;
  stats.audio_inbound_stats.bitrate = 64'000; stats.audio_outbound_stats.bitrate = 128'000;
  stats.data_inbound_stats.bitrate = 2000; stats.data_outbound_stats.bitrate = 3000;
  stats.total_inbound_stats.bitrate = UINT32_MAX; stats.total_outbound_stats.bitrate = 131'000;
  stats.total_inbound_stats.loss_rate = 1.2f; stats.rtt_ms = 40; stats.srtp_active = true;
  auto json = android_controller::NetworkReport(stats, MiniRtcTraversalRelay);
  assert(json.at("mode") == 1 && json.at("srtp") == true && json.at("rtt") == 40);
  assert(json.at("video").at("inbound") == 8'000'000 && json.at("audio").at("outbound") == 128'000);
  assert(json.at("data").at("inbound") == 2000 && json.at("data").at("outbound") == 3000);
  assert(json.at("total").at("inbound").get<uint32_t>() == UINT32_MAX);
  assert(std::abs(json.at("total").at("loss").get<double>() - 1.2) < .001);
  stats.rtt_ms = -1; stats.srtp_active = false;
  json = android_controller::NetworkReport(stats, MiniRtcTraversalUnknown);
  assert(json.at("mode") == 2 && json.at("srtp") == false && json.at("rtt") == -1);
}
