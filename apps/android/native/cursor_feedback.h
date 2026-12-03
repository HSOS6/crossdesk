#pragma once
#include <optional>
#include <string>
#include <string_view>
#include <remote_action.h>
#include <stream_names.h>

namespace crossdesk::android_controller {
// Cursor feedback belongs to the mouse stream. Never accept keyboard/mouse
// injection commands received from a host as controller-side callbacks.
inline std::optional<std::string> CursorFeedback(std::string_view stream,std::string_view payload) {
  if(stream!=kMouseStream||payload.size()>128*1024)return std::nullopt;
  RemoteAction action{};
  if(!action.from_json(std::string(payload)))return std::nullopt;
  std::optional<std::string> result;
  if(action.type==ControlType::cursor_state)result=action.to_json();
  FreeRemoteAction(action);
  return result;
}
}
