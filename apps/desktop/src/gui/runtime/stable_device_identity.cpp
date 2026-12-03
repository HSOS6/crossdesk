#include "stable_device_identity.h"
#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#include <shlobj.h>
#include <openssl/sha.h>
#include <openssl/crypto.h>
#include <nlohmann/json.hpp>
#include <algorithm>
#include <array>
#include <cstring>
#include <fstream>
#include <stdexcept>
#include "private_file.h"
namespace crossdesk {
namespace {
using Json=nlohmann::json;
using Cache=credential_cache::CacheV3;
void Require(bool ok) { if(!ok) throw std::runtime_error("Device identity store conflict or unavailable; original identity preserved"); }
bool Exists(const std::filesystem::path& p) { std::error_code ec; auto s=std::filesystem::symlink_status(p,ec); if(ec==std::errc::no_such_file_or_directory)return false; Require(!ec); return s.type()!=std::filesystem::file_type::not_found; }
template<size_t N> std::string Text(const char (&v)[N]) {auto end=static_cast<const char*>(std::memchr(v,0,N));Require(end);return {v,end};}
template<size_t N> void Put(char (&v)[N],const std::string& s) {Require(s.size()<N);std::memset(v,0,N);std::memcpy(v,s.data(),s.size());}
void Identity(const std::string& s) {Require(s.empty() || (s.size()==16 && s[9]=='@' && std::all_of(s.begin(),s.begin()+9,[](char c){return c>='0'&&c<='9';}) && std::all_of(s.begin()+10,s.end(),[](unsigned char c){return c>=33&&c<=126;})));}
std::string EndpointKey(StableDeviceIdentity::Endpoint e) {Require(!e.host.empty()&&e.host.size()<=255&&e.port>0&&e.port<=65535);for(char& c:e.host){Require(static_cast<unsigned char>(c)>32&&c!=127);if(c>='A'&&c<='Z')c+=32;}return Json::array({e.self_hosted,e.host,e.port}).dump();}
std::string Hash(const std::string& s){unsigned char digest[32];SHA256(reinterpret_cast<const unsigned char*>(s.data()),s.size(),digest);std::string out;for(auto c:digest){out+="0123456789abcdef"[c>>4];out+="0123456789abcdef"[c&15];}return out;}
std::string Crypt(const std::string& s,bool encrypt){DATA_BLOB input{static_cast<DWORD>(s.size()),reinterpret_cast<BYTE*>(const_cast<char*>(s.data()))},output{};BOOL ok=encrypt?CryptProtectData(&input,L"CrossDesk user-local cloud identity",nullptr,nullptr,nullptr,CRYPTPROTECT_UI_FORBIDDEN,&output):CryptUnprotectData(&input,nullptr,nullptr,nullptr,nullptr,CRYPTPROTECT_UI_FORBIDDEN,&output);Require(ok);std::string result(reinterpret_cast<char*>(output.pbData),output.cbData);SecureZeroMemory(output.pbData,output.cbData);LocalFree(output.pbData);return result;}
Json ReadProtected(const std::filesystem::path& p){auto plain=Crypt(private_file::Read(p),false);auto j=Json::parse(plain,nullptr,false);OPENSSL_cleanse(plain.data(),plain.size());Require(j.is_object());return j;}
void WriteProtected(const std::filesystem::path& p,const Json& j){auto plain=j.dump();auto encrypted=Crypt(plain,true);OPENSSL_cleanse(plain.data(),plain.size());private_file::Write(p,encrypted);}
Json Record(const Cache& cache,bool self){std::string id=self?Text(cache.base.self_hosted_id):Text(cache.base.client_id_with_password);Identity(id);Json r={{"identity",id},{"pending",""},{"request",""},{"host",""},{"port",0}};if(cache.pending_self_hosted==self&&!Text(cache.pending_identity).empty()){Identity(Text(cache.pending_identity));Require(!id.empty()&&Text(cache.pending_identity).substr(0,9)==id.substr(0,9));r["pending"]=Text(cache.pending_identity);r["request"]=Text(cache.pending_request_id);r["host"]=Text(cache.pending_server_host);r["port"]=cache.pending_server_port;Require(!r["request"].get<std::string>().empty());EndpointKey({r["host"],r["port"],self});}return r;}
void ValidateRecord(const Json& r){Require(r.is_object()&&r.size()==5);Identity(r.at("identity"));Identity(r.at("pending"));Require(r.at("request").is_string()&&r.at("request").get<std::string>().size()<64&&r.at("host").is_string()&&r.at("port").is_number_integer());if(!r.at("pending").get<std::string>().empty()){Require(!r.at("identity").get<std::string>().empty()&&r.at("identity").get<std::string>().substr(0,9)==r.at("pending").get<std::string>().substr(0,9));Require(!r.at("request").get<std::string>().empty());EndpointKey({r.at("host"),r.at("port"),false});}}
void Apply(Cache& c,const Json& r,bool self){ValidateRecord(r);if(self)Put(c.base.self_hosted_id,r.at("identity"));else Put(c.base.client_id_with_password,r.at("identity"));if(!r.at("pending").get<std::string>().empty()){Require(Text(c.pending_identity).empty());Put(c.pending_identity,r.at("pending"));Put(c.pending_request_id,r.at("request"));Put(c.pending_server_host,r.at("host"));c.pending_server_port=r.at("port");c.pending_self_hosted=self;}}
void ClearPending(Cache& c){std::memset(c.pending_identity,0,sizeof(c.pending_identity));std::memset(c.pending_request_id,0,sizeof(c.pending_request_id));std::memset(c.pending_server_host,0,sizeof(c.pending_server_host));c.pending_server_port=0;c.pending_self_hosted=false;}
}
struct StableDeviceIdentity::Impl {
 std::filesystem::path directory,local;
 HANDLE lock=INVALID_HANDLE_VALUE;
 std::array<std::string,2> endpoints;
 std::array<Json,2> expected;
 bool ready=false;
 ~Impl(){if(lock!=INVALID_HANDLE_VALUE)CloseHandle(lock);}
 std::filesystem::path Path(int i)const{return directory/(Hash(endpoints[i])+".bin");}
 Json Load(int i){if(!Exists(Path(i)))return Json();auto j=ReadProtected(Path(i));Require(j.at("version")==1&&j.at("endpoint")==endpoints[i]);ValidateRecord(j.at("record"));return j.at("record");}
 void Store(int i,const Json& r){WriteProtected(Path(i),{{"version",1},{"endpoint",endpoints[i]},{"record",r}});}
 void Marker(const Cache& cache){
   Json previous=Json::array({Record(cache,false),Record(cache,true)});
   Cache local_cache{};
   if(StableDeviceIdentity::ReadLocal(local,local_cache))previous=Json::array({Record(local_cache,false),Record(local_cache,true)});
   // Journal both pre-write local mirrors and committed records. A crash after
   // this atomic write but before a legacy cache write remains recoverable.
   WriteProtected(local/"cloud-identity-origin.bin",{{"version",1},{"endpoints",endpoints},{"records",Json::array({Record(cache,false),Record(cache,true)})},{"previous",previous}});
 }
};
std::filesystem::path StableDeviceIdentity::DefaultDirectory(){PWSTR value=nullptr;Require(SUCCEEDED(SHGetKnownFolderPath(FOLDERID_LocalAppData,0,nullptr,&value)));auto path=std::filesystem::path(value)/L"CrossDesk"/L"device-identity";CoTaskMemFree(value);return path;}
StableDeviceIdentity::StableDeviceIdentity(std::filesystem::path directory,std::filesystem::path local):impl_(std::make_unique<Impl>()){
 impl_->directory=std::move(directory);impl_->local=std::move(local);private_file::EnsureDirectory(impl_->directory);
 std::filesystem::create_directories(impl_->local);
 auto path=impl_->directory/L"identity.lock";impl_->lock=CreateFileW(path.c_str(),GENERIC_READ|GENERIC_WRITE,0,nullptr,OPEN_ALWAYS,FILE_FLAG_OPEN_REPARSE_POINT,nullptr);BY_HANDLE_FILE_INFORMATION info{};Require(impl_->lock!=INVALID_HANDLE_VALUE&&GetFileInformationByHandle(impl_->lock,&info)&&!(info.dwFileAttributes&(FILE_ATTRIBUTE_REPARSE_POINT|FILE_ATTRIBUTE_DIRECTORY))&&info.nNumberOfLinks==1);
}
StableDeviceIdentity::~StableDeviceIdentity()=default;
bool StableDeviceIdentity::ReadLocal(const std::filesystem::path& directory,Cache& result){
 for(int version=3;version>=1;--version){const char* name=version==3?"secure_cache_v3.enc":version==2?"secure_cache_v2.enc":"secure_cache.enc";auto path=directory/name;if(!Exists(path))continue;
 HANDLE file=CreateFileW(path.c_str(),GENERIC_READ,FILE_SHARE_READ,nullptr,OPEN_EXISTING,FILE_FLAG_OPEN_REPARSE_POINT,nullptr);Require(file!=INVALID_HANDLE_VALUE);BY_HANDLE_FILE_INFORMATION info{};bool valid=GetFileInformationByHandle(file,&info)&&!(info.dwFileAttributes&(FILE_ATTRIBUTE_REPARSE_POINT|FILE_ATTRIBUTE_DIRECTORY))&&info.nNumberOfLinks==1;size_t size=version==3?sizeof(Cache):version==2?sizeof(credential_cache::CacheV2):sizeof(credential_cache::CacheV1);valid=valid&&!info.nFileSizeHigh&&info.nFileSizeLow==size;std::string bytes(size,0);DWORD read=0;valid=valid&&ReadFile(file,bytes.data(),static_cast<DWORD>(size),&read,nullptr)&&read==size;CloseHandle(file);Require(valid);result={};if(version==3){std::memcpy(&result,bytes.data(),size);Require(credential_cache::Valid(result));}else if(version==2)std::memcpy(&result.base,bytes.data(),size);else {credential_cache::CacheV1 v{};std::memcpy(&v,bytes.data(),size);Put(result.base.client_id_with_password,Text(v.client_id_with_password));std::memcpy(result.base.key,v.key,16);std::memcpy(result.base.iv,v.iv,16);}
 OPENSSL_cleanse(bytes.data(),bytes.size());Record(result,false);Record(result,true);result.magic=credential_cache::kMagic;result.version=credential_cache::kVersion;result.checksum=credential_cache::Checksum(&result,offsetof(Cache,checksum));return true;
 }return false;
}
bool StableDeviceIdentity::Reconcile(Cache& cache,Endpoint public_server,Endpoint self_server){
 std::array<std::string,2> keys{EndpointKey(public_server),EndpointKey(self_server)};
 if(impl_->ready&&keys==impl_->endpoints)return false;
 const auto previous_keys=impl_->endpoints;
 const Cache incoming=cache;
 Json marker;auto marker_path=impl_->local/"cloud-identity-origin.bin";if(Exists(marker_path)){marker=ReadProtected(marker_path);Require(marker.at("version")==1&&marker.at("endpoints").is_array()&&marker.at("endpoints").size()==2&&marker.at("records").is_array()&&marker.at("records").size()==2);}
 std::array<Json,2> records{Record(cache,false),Record(cache,true)};impl_->endpoints=keys;
 for(int i=0;i<2;++i){auto stored=impl_->Load(i);if(!marker.is_null()&&marker["endpoints"][i]!=keys[i]){ // Proven local mirror belongs to another server. Never import it here.
   Require(records[i]==marker["records"][i]);records[i]=Record(Cache{},i==1);
 }
 const std::string local_id=records[i]["identity"].get<std::string>();
 const std::string stable_id=stored.is_null()?std::string():stored["identity"].get<std::string>();
 const bool known_mirror=!marker.is_null()&&marker["endpoints"][i]==keys[i]&&
     (records[i]==marker["records"][i] || (marker.contains("previous")&&marker["previous"].is_array()&&marker["previous"].size()==2&&records[i]==marker["previous"][i]));
 if(!stable_id.empty()){
   // The canonical identity already exists for this account/server pair. It may only
   // be replaced when the numeric device ID differs, unless this is a proven stale mirror.
   // A differing local mirror is stale when the canonical endpoint record exists; never overwrite the canonical ID from a copied package cache.
   records[i]=stored;
 }else if(local_id.empty()){
   records[i]=stored.is_null()?Record(Cache{},i==1):stored;
 }
 // else: the stable slot is empty (fresh machine, or a folder that ran with no
 // identity yet) and this folder has one. Adopt it instead of refusing, so a
 // single empty-folder launch can never lock out the real device ID.
 impl_->expected[i]=stored;
 }
 Cache merged=cache;ClearPending(merged);for(int i=0;i<2;++i)Apply(merged,records[i],i==1);cache=merged;impl_->ready=true;
 // All validation precedes writes; local marker commits only after stable records.
 Save(cache);
 // The caller must refresh its own (per-folder) cache file whenever the stable
 // identity or its server scope changed, otherwise a restart would read a stale
 // mirror. The first call counts as a change: it binds a scope for this folder.
 return keys!=previous_keys || std::memcmp(&incoming,&cache,sizeof(Cache))!=0;
}
void StableDeviceIdentity::ResetSelfHosted(Endpoint public_server, Endpoint self_server) {
  const std::array<std::string,2> keys{EndpointKey(public_server),EndpointKey(self_server)};
  if(!impl_->ready||keys!=impl_->endpoints){
    impl_->endpoints=keys;
    for(int i=0;i<2;++i){auto stored=impl_->Load(i);impl_->expected[i]=stored.is_null()?Record(Cache{},i==1):stored;}
    impl_->ready=true;
  }
  // Only the self-hosted slot is dropped; a rejected key cannot be recovered for
  // that identity, so the next login starts a fresh registration.
  const Json blank=Record(Cache{},true);
  impl_->expected[1]=blank;
  impl_->Store(1,blank);
}
void StableDeviceIdentity::Save(const Cache& cache){Require(impl_->ready);std::array<Json,2> records{Record(cache,false),Record(cache,true)};for(int i=0;i<2;++i){Require(impl_->Load(i)==impl_->expected[i]);if(!impl_->expected[i].is_null()&&!impl_->expected[i]["identity"].get<std::string>().empty())Require(records[i]["identity"].get<std::string>().substr(0,9)==impl_->expected[i]["identity"].get<std::string>().substr(0,9));if(!records[i]["pending"].get<std::string>().empty())Require(EndpointKey({records[i]["host"],records[i]["port"],i==1})==impl_->endpoints[i]);}for(int i=0;i<2;++i){if(records[i]!=impl_->expected[i]){impl_->Store(i,records[i]);impl_->expected[i]=records[i];}}impl_->Marker(cache);}
}
#endif
