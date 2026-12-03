#pragma once
#include "forward.h"
namespace crossdesk::pf {
struct Mapping {int id=0;std::string name;int local=0,remote=0;bool desired=false;std::string target="127.0.0.1";};
class Mappings {
 public:
  std::vector<Mapping> rules;
  std::map<int,std::unique_ptr<Tunnel>> live;
  std::map<int,std::string> errors;
  Tunnel directory{false};
  std::filesystem::path file;
  std::string device,status;
  Json saved=Json::object();
  static bool Valid(const Mapping& r){in_addr address{};const bool loopback=!r.target.empty()&&(r.target=="localhost"||(InetPtonA(AF_INET,r.target.c_str(),&address)==1&&ntohl(address.s_addr)==INADDR_LOOPBACK));return r.id>0&&!r.name.empty()&&r.name.size()<=128&&r.local>0&&r.local<=65535&&r.remote>0&&r.remote<=65535&&loopback;}
  void Load(std::filesystem::path path,std::string peer){
    file=std::move(path);device=std::move(peer);rules.clear();saved=Json::object();
    std::error_code ec;if(!std::filesystem::exists(file,ec))return;
    if(ec||std::filesystem::file_size(file,ec)>65536||ec){status="映射配置无效或过大，未载入";return;}
    std::ifstream in(file);auto j=Json::parse(in,nullptr,false);
    if(!j.is_object()||j.size()>128){status="映射配置损坏，未载入";return;}
    auto item=j.find(device);std::vector<Mapping> loaded;std::set<int> ids;
    if(item!=j.end()){
      if(!item->is_array()||item->size()>16){status="映射配置无效，未载入";return;}
      try{for(const auto& x:*item){Mapping r{x.at("id").get<int>(),x.at("name").get<std::string>(),x.at("local").get<int>(),x.at("remote").get<int>(),x.value("desired",false),x.value("target",std::string("127.0.0.1"))};if(!Valid(r)||!ids.insert(r.id).second){status="映射配置无效，未载入";return;}loaded.push_back(std::move(r));}}
      catch(...){status="映射配置损坏，未载入";return;}
    }
    saved=std::move(j);rules=std::move(loaded);
  }
  bool Save(const std::vector<Mapping>& next){
    auto j=saved;auto a=Json::array();for(auto& r:next)a.push_back({{"id",r.id},{"name",r.name},{"local",r.local},{"target",r.target},{"remote",r.remote},{"desired",r.desired}});j[device]=std::move(a);
    if(file.empty()||j.size()>128||j.dump().size()>65536)return false;
    auto tmp=file;tmp+=L".new";std::ofstream out(tmp,std::ios::trunc);out<<j.dump();out.close();
    if(!out||!MoveFileExW(tmp.c_str(),file.c_str(),MOVEFILE_REPLACE_EXISTING|MOVEFILE_WRITE_THROUGH))return false;
    saved=std::move(j);return true;
  }
  const Mapping* Find(int id)const{for(auto& r:rules)if(r.id==id)return &r;return nullptr;}
  bool Put(int id,std::string name,int local,std::string target,int remote,const Tunnel::Send& send){
    auto next=rules;Mapping r{id,std::move(name),local,remote,false,std::move(target)};if(!id){int n=0;for(auto& x:next)n=(std::max)(n,x.id);if(n==INT_MAX||next.size()>=16)return false;r.id=n+1;}
    if(!Valid(r)){status="请填写有效名称、本地/目标端口及回环目标地址（127.0.0.1）";return false;}
    for(auto& x:next)if(x.id!=r.id&&x.local==local){status="本地端口已被另一条规则使用，请修改";return false;}
    auto it=std::find_if(next.begin(),next.end(),[&](const auto& x){return x.id==r.id;});if(it==next.end())next.push_back(r);else *it=r;
    if(!Save(next)){status="未能保存映射配置，原配置保持不变";return false;}Stop(id,send);rules=std::move(next);status="已保存；请手动开启映射";return true;
  }
  bool Remove(int id,const Tunnel::Send& send){auto next=rules;next.erase(std::remove_if(next.begin(),next.end(),[&](auto& r){return r.id==id;}),next.end());if(next.size()==rules.size()||!Save(next)){status="删除失败，原配置保持不变";return false;}Stop(id,send);rules=std::move(next);status="已删除";return true;}
  bool Duplicate(int id,const Tunnel::Send& send){auto r=Find(id);if(!r||rules.size()>=16)return false;auto next=rules;int n=0;for(auto& x:next)n=(std::max)(n,x.id);if(n==INT_MAX)return false;auto copy=*r;copy.id=n+1;copy.desired=false;copy.name=copy.name.substr(0,110)+" 副本";next.push_back(copy);if(!Save(next)){status="复制保存失败";return false;}rules=std::move(next);status="已创建停用副本；请编辑本地端口后开启";return true;}
  void Stop(int id,const Tunnel::Send& send){auto it=live.find(id);if(it!=live.end()){it->second->Stop(send);live.erase(it);}errors.erase(id);}
  void StopAll(const Tunnel::Send& send){for(auto& [_,t]:live)t->Stop(send);live.clear();Tunnel::DisableAll(send);auto next=rules;for(auto& r:next)r.desired=false;if(Save(next))rules=std::move(next);else status="运行已停止；期望状态保存失败，原持久配置保持不变";}
  bool Toggle(int id,const Tunnel::Send& send,bool connected=true){
    if(live.count(id)){Stop(id,send);PersistDesired(id,false);return true;}auto r=Find(id);if(!r)return false;
    if(!connected){errors[id]="连接不可用，请连接设备后开启映射";return false;}
    if(!directory.Supported()){errors[id]="对端仅支持旧 PF1 或未确认 PF2；需升级双端，未回退";return false;}
    // A disabled copy must not block the original rule from restarting.
    for(auto& [other,_]:live){auto x=Find(other);if(x&&other!=id&&x->local==r->local){errors[id]="本地端口已被运行中的规则使用";return false;}}
    auto t=std::make_unique<Tunnel>(false);t->AdoptCapabilities(directory);
    if(!t->Start(r->local,r->target,r->remote,id,send)){errors[id]="未能开始双端规则协商";return false;}
    errors.erase(id);live[id]=std::move(t);PersistDesired(id,true);return true;
  }
  void PersistDesired(int id,bool desired){auto next=rules;for(auto& r:next)if(r.id==id)r.desired=desired;if(Save(next))rules=std::move(next);else status="运行状态已改变；期望状态保存失败，原持久配置保持不变";}
  void Receive(const Json& p,const Tunnel::Send& send){if(p.is_object()&&p.value("type",Json{})=="pf2"&&p.value("op",Json{})=="hello_ack")directory.Receive(p,{},send);for(auto& [_,t]:live)t->Receive(p,{},send);}
  void Tick(const Tunnel::Send& send){directory.Tick(send,false);int total=0;for(auto& [_,t]:live)total+=t->Active();for(auto it=live.begin();it!=live.end();){auto& t=*it->second;int before=t.Active();t.Tick(send,total<16);total+=t.Active()-before;if(t.Failed()){errors[it->first]=t.status;it=live.erase(it);}else ++it;}}
};
}
