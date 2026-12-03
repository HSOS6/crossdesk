#include <cassert>
#include <cstdint>
#include <iostream>
#include <nlohmann/json.hpp>
#include <preview_subscription.h>
#include <remote_action.h>
#include <video_frame_rates.h>

int main() {
  using crossdesk::ControlType;
  using crossdesk::HostInfo;
  using crossdesk::IsVideoFrameRate;
  using crossdesk::PreviewSubscription;
  using crossdesk::RemoteAction;
  using crossdesk::ValidVideoSettings;
  using crossdesk::VideoSettings;
  using nlohmann::json;

  constexpr int accepted_rates[] = {30, 60, 120, 144};
  for (const int rate : accepted_rates) assert(IsVideoFrameRate(rate));
  constexpr int64_t rejected_rates[] = {-1, 0, 29, 31, 59, 61, 90, 119,
                                        121, 143, 145, INT64_MAX};
  for (const int64_t rate : rejected_rates)
    assert(!IsVideoFrameRate(rate));

  for (const int rate : accepted_rates) {
    VideoSettings settings{1, rate, 2, 77, true};
    assert(ValidVideoSettings(settings));
    RemoteAction action{};
    action.type = ControlType::video_settings;
    action.vs = settings;
    const json encoded = json::parse(action.to_json());
    assert(encoded.at("type") == ControlType::video_settings);
    assert(encoded.at("video_settings").at("frame_rate") == rate);

    RemoteAction decoded{};
    assert(decoded.from_json(encoded.dump()));
    assert(decoded.type == ControlType::video_settings);
    assert(decoded.vs.frame_rate == rate);
    assert(decoded.vs.quality == settings.quality);
    assert(decoded.vs.preference == settings.preference);
    assert(decoded.vs.request_id == settings.request_id);
    assert(decoded.vs.accepted == settings.accepted);

    // Status messages use the same settings payload and validation path.
    action.type = ControlType::video_settings_status;
    const json status_json = json::parse(action.to_json());
    assert(status_json.at("type") == ControlType::video_settings_status);
    RemoteAction status{};
    assert(status.from_json(status_json.dump()));
    assert(status.type == ControlType::video_settings_status);
    assert(status.vs.frame_rate == rate);
  }

  for (const int rate : {-1, 0, 29, 31, 61, 90, 119, 121, 143, 145, 1000}) {
    VideoSettings settings{1, rate, 2, 1, false};
    assert(!ValidVideoSettings(settings));
    RemoteAction action{};
    action.type = ControlType::video_settings;
    action.vs = settings;
    assert(action.to_json().empty());

    json invalid = {{"type", ControlType::video_settings},
                    {"video_settings", {{"quality", 1}, {"frame_rate", rate},
                                        {"preference", 2}, {"request_id", 1},
                                        {"accepted", false}}}};
    RemoteAction decoded{};
    assert(!decoded.from_json(invalid.dump()));
  }
  for (const int quality : {-1, 3})
    assert(!ValidVideoSettings(VideoSettings{quality, 120, 1, 1, false}));
  for (const int preference : {-1, 3})
    assert(!ValidVideoSettings(VideoSettings{1, 120, preference, 1, false}));

  for (const int rate : {120, 144}) {
    json preview = {{"type", "deskhub_preview"}, {"version", 1},
                    {"request_id", 1}, {"fps", 60}, {"quality", 2},
                    {"frame_rate", rate}, {"preference", 1}, {"audio", false}};
    const auto parsed = PreviewSubscription::Parse(preview);
    assert(parsed.has_value());
    assert(parsed->frame_rate == rate);
    assert(parsed->ToJson().at("frame_rate") == rate);
  }
  json unsupported_preview = {{"type", "deskhub_preview"}, {"version", 1},
                             {"request_id", 1}, {"fps", 60}, {"quality", 2},
                             {"frame_rate", 90}, {"preference", 1}, {"audio", false}};
  assert(!PreviewSubscription::Parse(unsupported_preview));
  for (const int rate : {-1, 0, 29, 31, 61, 90, 145}) {
    auto preview = unsupported_preview;
    preview["frame_rate"] = rate;
    assert(!PreviewSubscription::Parse(preview));
  }

  // The host advertises a conservative default and only explicitly opts in.
  RemoteAction host = crossdesk::MakeHostInformation("frame-rate-test", {}, false);
  assert(host.type == ControlType::host_infomation);
  assert(!host.i.supports_high_frame_rate);
  RemoteAction decoded_host{};
  assert(decoded_host.from_json(host.to_json()));
  assert(!decoded_host.i.supports_high_frame_rate);
  crossdesk::FreeRemoteAction(decoded_host);

  host.i.supports_high_frame_rate = true;
  const json host_json = json::parse(host.to_json());
  assert(host_json.at("host_info").at("supports_high_frame_rate") == true);
  assert(decoded_host.from_json(host_json.dump()));
  assert(decoded_host.i.supports_high_frame_rate);
  crossdesk::FreeRemoteAction(decoded_host);

  json legacy_host = host_json;
  legacy_host["host_info"].erase("supports_high_frame_rate");
  assert(decoded_host.from_json(legacy_host.dump()));
  assert(!decoded_host.i.supports_high_frame_rate);
  crossdesk::FreeRemoteAction(decoded_host);
  crossdesk::FreeRemoteAction(host);

  std::cout << "PASS frame-rate set, settings JSON, high-rate host capability, "
               "legacy defaults, and preview subscriptions\n";
}
