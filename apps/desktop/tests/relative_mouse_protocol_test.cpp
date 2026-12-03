#include <cassert>
#include <iostream>
#include <nlohmann/json.hpp>
#include <remote_action.h>

int main() {
  using namespace crossdesk; using nlohmann::json;
  const json valid={{"type",17},{"relative_mouse",{{"version",1},{"dx",-32767},{"dy",32767},{"s",-120},{"flag",0}}}};
  RemoteAction action{}; assert(action.from_json(valid.dump()));
  assert(action.type==relative_mouse && action.rm.dx==-32767 && action.rm.dy==32767);
  assert(json::parse(action.to_json())==valid);
  for(const char* field:{"version","dx","dy","s","flag"}) {
    auto value=valid;value["relative_mouse"][field]=1.0;assert(!action.from_json(value.dump()));
    value=valid;value["relative_mouse"].erase(field);assert(!action.from_json(value.dump()));
  }
  for(auto item: {std::pair<const char*,int>{"dx",32768},{"dy",-32768},{"s",121},{"flag",9},{"version",2}}){
    auto value=valid;value["relative_mouse"][item.first]=item.second;assert(!action.from_json(value.dump()));
  }
  auto extra=valid;extra["other"]=0;assert(!action.from_json(extra.dump()));
  extra=valid;extra["relative_mouse"]["seq"]=0;assert(!action.from_json(extra.dump()));
  extra=valid;extra["type"]=17.0;assert(!action.from_json(extra.dump()));
  extra=valid;extra["type"]=uint64_t(4294967313ULL);assert(!action.from_json(extra.dump()));
  extra=valid;extra["type"]=int64_t(-4294967279LL);assert(!action.from_json(extra.dump()));
  extra=valid;extra["relative_mouse"]["dx"]=UINT64_MAX;assert(!action.from_json(extra.dump()));
  RemoteAction host=MakeHostInformation("test",{},false);
  assert(!host.i.supports_relative_mouse);host.i.supports_relative_mouse=true;
  RemoteAction parsed{};assert(parsed.from_json(host.to_json()));assert(parsed.i.supports_relative_mouse);
  auto legacy=json::parse(host.to_json());legacy["host_info"].erase("supports_relative_mouse");FreeRemoteAction(parsed);
  assert(parsed.from_json(legacy.dump()));assert(!parsed.i.supports_relative_mouse);
  FreeRemoteAction(host);FreeRemoteAction(parsed);
  std::cout<<"Relative mouse strict protocol tests passed\n";
}
