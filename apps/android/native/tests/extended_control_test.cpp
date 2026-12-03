#include "../extended_control.h"
#include <cassert>
#include <iostream>
using nlohmann::json;
using namespace crossdesk::android_controller;
int main() {
  json system={{"type","automation"},{"version",1},{"id",1},{"method","system"},{"arguments",{{"operation","status"}}}};
  assert(ValidExtendedRequest(system));
  for(const char* op:{"lock","send_sas","reboot","shutdown"}) { system["arguments"]={{"operation",op}}; assert(ValidExtendedRequest(system)); }
  system["arguments"]={{"operation","speaker_mute"},{"enabled",true},{"restore_on_disconnect",true}};
  assert(ValidExtendedRequest(system));
  system["arguments"]["enabled"]=1; assert(!ValidExtendedRequest(system));
  system["arguments"]={{"operation","lock_on_disconnect"},{"enabled",false}}; assert(ValidExtendedRequest(system));
  system["arguments"]["command"]="shutdown -s"; assert(!ValidExtendedRequest(system));
  system["arguments"]={{"operation","shell"},{"command","whoami"}}; assert(!ValidExtendedRequest(system));
  system["arguments"]={{"operation","status"}}; system["id"]=0; assert(!ValidExtendedRequest(system));
  system["id"]=4294967296LL; assert(!ValidExtendedRequest(system));
  system["id"]=1; system["method"]="desktop"; assert(!ValidExtendedRequest(system));
  system["method"]="capabilities";system.erase("arguments"); assert(ValidExtendedRequest(system));
  json apps={{"type","automation"},{"version",1},{"id",0x50000001},{"method","apps"},{"arguments",{{"operation","list"}}}};
  assert(ValidExtendedRequest(apps));
  apps["arguments"]={{"operation","launch"},{"app_id","qa-0123456789abcdef0123456789abcdef"}};
  assert(ValidExtendedRequest(apps));
  for(const auto& bad:{json("qa-0123456789ABCDEF0123456789abcdef"),json("qa-0123456789abcdef0123456789abcde"),json("C:\\\\Windows\\\\System32\\\\calc.exe")}){
    apps["arguments"]["app_id"]=bad;assert(!ValidExtendedRequest(apps));
  }
  apps["arguments"]={{"operation","launch"},{"app_id","qa-0123456789abcdef0123456789abcdef"},{"command","calc.exe"}};
  assert(!ValidExtendedRequest(apps));
  apps["arguments"]={{"operation","icon"},{"app_id","qa-0123456789abcdef0123456789abcdef"}};
  assert(!ValidExtendedRequest(apps));
  apps["arguments"]={{"operation","list"},{"app_id","qa-0123456789abcdef0123456789abcdef"}};
  assert(!ValidExtendedRequest(apps));
  json stream={{"type","deskhub_preview"},{"version",2},{"request_id",1},{"fps",60},{"quality",2},
    {"frame_rate",60},{"preference",1},{"audio",true},{"width",0},{"height",0},{"max_bitrate_bps",30000000}};
  assert(ValidExtendedRequest(stream));
  stream["frame_rate"]=90;assert(!ValidExtendedRequest(stream));stream["frame_rate"]=60;
  stream["max_bitrate_bps"]=100000001;assert(!ValidExtendedRequest(stream));stream["max_bitrate_bps"]=0;
  stream["width"]=1920;assert(!ValidExtendedRequest(stream));stream["height"]=1080;assert(ValidExtendedRequest(stream));
  stream["command"]="anything";assert(!ValidExtendedRequest(stream));
  assert(!ValidExtendedRequest(json::array())); assert(!ValidExtendedRequest(nullptr));
  assert(ValidExtendedReply({{"type","automation_result"},{"version",1},{"id",1},{"ok",true},{"result",json::object()}}));
  assert(ValidExtendedReply({{"type","deskhub_preview_status"},{"version",2},{"request_id",1},{"accepted",false}}));
  assert(!ValidExtendedReply({{"type","automation_result"},{"version",1},{"id",1},{"ok","true"}}));
  assert(!ValidExtendedReply({{"type","arbitrary"},{"version",1},{"id",1},{"ok",true}}));
  json touch={{"type","touch_input_status"},{"version",1},{"seq",1},{"accepted",false},{"error","TOUCH_INPUT_UNAVAILABLE"}};
  assert(ValidExtendedReply(touch));
  touch["error"]="DISPLAY_UNAVAILABLE";assert(ValidExtendedReply(touch));
  touch["accepted"]=true;assert(!ValidExtendedReply(touch));
  touch["error"]="";assert(ValidExtendedReply(touch));
  for(const auto& invalid: {json(0),json(-1),json(4294967296LL),json(1.0),json("1"),json(true)}){
    touch["seq"]=invalid;assert(!ValidExtendedReply(touch));
  }
  touch["seq"]=4294967295LL;assert(ValidExtendedReply(touch));
  touch["version"]=2;assert(!ValidExtendedReply(touch));touch["version"]=1;
  touch["accepted"]=false;touch["error"]="";assert(!ValidExtendedReply(touch));
  touch["error"]="arbitrary";assert(!ValidExtendedReply(touch));
  touch["error"]="TOUCH_INPUT_UNAVAILABLE";touch["accepted"]=0;assert(!ValidExtendedReply(touch));
  touch["accepted"]=false;touch["extra"]=1;assert(!ValidExtendedReply(touch));
  touch.erase("extra");touch["win32_error"]=5;touch["route"]="local";assert(ValidExtendedReply(touch));
  touch["win32_error"]=-1;assert(!ValidExtendedReply(touch));touch["win32_error"]=5;
  touch["route"]="arbitrary";assert(!ValidExtendedReply(touch));touch["route"]="service";assert(ValidExtendedReply(touch));
  touch.erase("error");assert(!ValidExtendedReply(touch));
  json pty={{"type","automation"},{"version",1},{"id",1879048193},{"method","terminal_pty"},
    {"arguments",{{"operation","start"},{"session",1879048193},{"columns",100},{"rows",30}}}};
  assert(ValidExtendedRequest(pty));
  pty["arguments"]["session"]=1;assert(!ValidExtendedRequest(pty));
  pty["arguments"]["operation"]="resize";assert(ValidExtendedRequest(pty));
  for(const auto& bad:{json(1),json(501),json(10.5),json("100")}){
    pty["arguments"]["columns"]=bad;assert(!ValidExtendedRequest(pty));
  }
  pty["arguments"]={{"operation","input"},{"session",1},{"bytes",json::array({0,127,255})}};
  assert(ValidExtendedRequest(pty));
  for(const auto& bad:{json(-1),json(256),json(1.0),json(true),json("1")}){
    pty["arguments"]["bytes"]=json::array({bad});assert(!ValidExtendedRequest(pty));
  }
  pty["arguments"]["bytes"]=json::array();assert(!ValidExtendedRequest(pty));
  for(int i=0;i<16384;i++)pty["arguments"]["bytes"].push_back(255);
  assert(ValidExtendedRequest(pty));pty["arguments"]["bytes"].push_back(0);assert(!ValidExtendedRequest(pty));
  for(const char* op:{"poll","close"}){
    pty["arguments"]={{"operation",op},{"session",1}};assert(ValidExtendedRequest(pty));
    pty["arguments"]["command"]="whoami";assert(!ValidExtendedRequest(pty));
  }
  std::cout << "extended_control_test: all assertions passed\n";
}
