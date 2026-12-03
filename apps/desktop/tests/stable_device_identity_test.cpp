#include "runtime/stable_device_identity.h"
#include "private_file.h"
#include <windows.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <cstring>
#include <functional>
using namespace crossdesk;
using Cache=credential_cache::CacheV3;
namespace fs=std::filesystem;
void Check(bool b){if(!b)throw std::runtime_error("assertion failed");}
void Reject(const std::function<void()>& f){bool rejected=false;try{f();}catch(...){rejected=true;}Check(rejected);}
void Stamp(Cache& c){c.magic=credential_cache::kMagic;c.version=credential_cache::kVersion;c.checksum=credential_cache::Checksum(&c,offsetof(Cache,checksum));}
void Local(const fs::path& p,Cache c,int version=3){fs::create_directories(p);Stamp(c);std::ofstream f(p/(version==3?"secure_cache_v3.enc":version==2?"secure_cache_v2.enc":"secure_cache.enc"),std::ios::binary);if(version==3)f.write(reinterpret_cast<char*>(&c),sizeof(c));else if(version==2)f.write(reinterpret_cast<char*>(&c.base),sizeof(c.base));else{credential_cache::CacheV1 v{};std::memcpy(v.client_id_with_password,c.base.client_id_with_password,17);std::memcpy(v.key,c.base.key,16);std::memcpy(v.iv,c.base.iv,16);f.write(reinterpret_cast<char*>(&v),sizeof(v));}}
const StableDeviceIdentity::Endpoint pub{"public.example",9099,false},self{"private.example",443,true};
int main(){auto root=fs::temp_directory_path()/("crossdesk-identity-test-"+std::to_string(GetCurrentProcessId())+"-"+std::to_string(GetTickCount64()));try{
 fs::create_directory(root);Cache original{};std::strcpy(original.base.self_hosted_id,"123456789@Ab12Cd");std::strcpy(original.base.client_id_with_password,"987654321@Ef34Gh");std::memset(original.base.key,17,16);std::memset(original.base.iv,29,16);Local(root/"old",original);
 {StableDeviceIdentity s(root/"stable",root/"old");Cache c{};Check(StableDeviceIdentity::ReadLocal(root/"old",c));s.Reconcile(c,pub,self);Check(std::memcmp(c.base.key,original.base.key,16)==0);Reject([&]{StableDeviceIdentity locked(root/"stable",root/"other");});}
 Cache fresh{};std::memset(fresh.base.key,55,16);std::memset(fresh.base.iv,66,16);
 {StableDeviceIdentity s(root/"stable",root/"fresh");s.Reconcile(fresh,pub,self);Check(std::string(fresh.base.self_hosted_id)==original.base.self_hosted_id);Check(fresh.base.key[0]==55&&fresh.base.iv[0]==66);Local(root/"fresh",fresh);}
 {Cache bad=original;std::strcpy(bad.base.self_hosted_id,"111111111@Ab12Cd");StableDeviceIdentity s(root/"stable",root/"conflict");Check(s.Reconcile(bad,pub,self));Check(std::string(bad.base.self_hosted_id)==original.base.self_hosted_id);}
 // Updates may move the app folder and lose its origin marker while retaining an old key suffix for the same numeric device ID. The endpoint record remains canonical and must be adopted.
  {Cache copied=original;std::strcpy(copied.base.self_hosted_id,"123456789@OldKey");std::strcpy(copied.base.client_id_with_password,"987654321@OldKey");StableDeviceIdentity s(root/"stable",root/"update-folder");Check(s.Reconcile(copied,pub,self));Check(std::string(copied.base.self_hosted_id)==original.base.self_hosted_id);Check(std::string(copied.base.client_id_with_password)==original.base.client_id_with_password);}
  Cache rotated=fresh;std::strcpy(rotated.pending_identity,"123456789@New123");std::strcpy(rotated.pending_server_host,"private.example");std::strcpy(rotated.pending_request_id,"request-1");rotated.pending_server_port=443;rotated.pending_self_hosted=true;
 {StableDeviceIdentity s(root/"stable",root/"fresh");Cache c=fresh;s.Reconcile(c,pub,self);s.Save(rotated); /* crash before local mirror update */}
 {StableDeviceIdentity s(root/"stable",root/"fresh");Cache c=fresh;s.Reconcile(c,pub,self);Check(std::string(c.pending_identity)=="123456789@New123");Local(root/"fresh",c);std::strcpy(c.base.self_hosted_id,c.pending_identity);std::memset(c.pending_identity,0,sizeof(c.pending_identity));std::memset(c.pending_server_host,0,sizeof(c.pending_server_host));std::memset(c.pending_request_id,0,sizeof(c.pending_request_id));c.pending_server_port=0;c.pending_self_hosted=false;s.Save(c);Local(root/"fresh",c);}
 {StableDeviceIdentity s(root/"stable",root/"old");Cache c{};StableDeviceIdentity::ReadLocal(root/"old",c);s.Reconcile(c,pub,self);Check(std::string(c.base.self_hosted_id)=="123456789@New123");Check(c.base.key[0]==17);Local(root/"old",c);s.Reconcile(c,pub,{"other.example",443,true});Check(c.base.self_hosted_id[0]==0);Check(c.base.key[0]==17);}
 for(int v=1;v<=3;++v){auto p=root/("v"+std::to_string(v));Local(p,original,v);Cache c{};Check(StableDeviceIdentity::ReadLocal(p,c));Check(std::string(c.base.client_id_with_password)==original.base.client_id_with_password);Check(c.base.key[0]==17&&c.base.iv[0]==29);}
 // A first run from an empty folder must not lock out the real device ID: the
 // empty slot is unclaimed, so the next folder that has one adopts it.
 {auto stable=root/"stable-empty-first";auto blank=root/"blank";Local(blank,Cache{});
  {StableDeviceIdentity s(stable,blank);Cache c{};StableDeviceIdentity::ReadLocal(blank,c);s.Reconcile(c,pub,self);Check(c.base.self_hosted_id[0]==0);}
  auto realdev=root/"realdev";Local(realdev,original);
  {StableDeviceIdentity s(stable,realdev);Cache c{};StableDeviceIdentity::ReadLocal(realdev,c);Check(s.Reconcile(c,pub,self));Check(std::string(c.base.self_hosted_id)==original.base.self_hosted_id);}}
 // Reconcile must report whether it changed anything: the caller only rewrites
 // its per-folder mirror on a real change, so a stable identity is not re-saved
 // on every reconnect.
 {auto dir=root/"signals";Local(dir,original);Cache c{};StableDeviceIdentity::ReadLocal(dir,c);
  StableDeviceIdentity s(root/"stable-signals",dir);Check(s.Reconcile(c,pub,self));Check(!s.Reconcile(c,pub,self));
  Check(s.Reconcile(c,pub,{"third.example",443,true}));}
 Local(root/"corrupt",original);{std::ofstream f(root/"corrupt"/"secure_cache_v3.enc",std::ios::binary);f<<"bad";}Reject([&]{Cache c{};StableDeviceIdentity::ReadLocal(root/"corrupt",c);});
 for(auto& e:fs::directory_iterator(root/"stable")){if(e.path().extension()==".bin")private_file::Write(e.path(),"not-a-dpapi-blob");}
 Reject([&]{StableDeviceIdentity s(root/"stable",root/"fresh");Cache c{};s.Reconcile(c,pub,self);});
 // All fixtures are created by this test under its own unique temp directory.
 fs::remove_all(root);std::cout<<"PASS: migration v1/v2/v3, endpoint isolation, conflict, DPAPI corruption, pending recovery, local AES, stale mirrors, lock\n";return 0;
 }catch(const std::exception& e){std::cerr<<"FAIL: "<<e.what()<<"; fixture "<<root<<"\n";return 1;}}
