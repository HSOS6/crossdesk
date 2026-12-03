#pragma once
#include <algorithm>
#include <cstdint>
#include <string>
#include <tuple>
#include <display_resolution.h>
namespace crossdesk {
struct ResolutionFollow {
  bool enabled=false;
  int64_t session=0;
  bool attempted=false;
  std::tuple<uint32_t,int,int,std::string> target;
  uint64_t stable=0;
  std::string feedback;
  void Reset() { *this = ResolutionFollow{}; }
  int Poll(uint64_t now,int64_t stamp,uint32_t screen,DisplayResolution local,const DisplayResolutionInfo& display,bool pending,bool failed) {
    if(!enabled)return -1;
    if(!stamp || stamp!=session){Reset();return -1;}
    auto next=std::make_tuple(screen,local.width,local.height,display.display_key);
    if(next!=target){target=next;stable=now;attempted=false;feedback.clear();}
    if(!screen || !ValidDisplayResolution(local)){feedback="无法读取本机屏幕分辨率";return -1;}
    if(pending){feedback="等待被控端确认";return -1;}
    if(now-stable<450)return -1;
    if(display.display_key.empty() || std::find(display.modes.begin(),display.modes.end(),local)==display.modes.end()){
      feedback="无匹配模式，保留被控端分辨率";return -1;
    }
    if(display.current==local){feedback="与控制端屏幕一致";return -1;}
    if(attempted){feedback=failed?"被控端未确认，保留当前模式":"被控端模式已变更";return -1;}
    attempted=true;feedback="等待被控端确认";
    return static_cast<int>(std::find(display.modes.begin(),display.modes.end(),local)-display.modes.begin());
  }
};
}
