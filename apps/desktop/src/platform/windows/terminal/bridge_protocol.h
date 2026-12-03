#pragma once
#ifdef _WIN32
#include <windows.h>
#include <sddl.h>
#include <cstdint>
#include <string>
#include <vector>
namespace crossdesk::terminal::bridge {
constexpr uint32_t kMagic=0x32545043, kMaxPayload=16384;
enum Kind : uint32_t { input=1, output=2, resize=3, exit=4, close=5, error=6 };
struct Header { uint32_t magic=kMagic,kind=0,size=0; };
inline bool Transfer(HANDLE pipe,void* data,DWORD size,bool write,HANDLE stop=nullptr,DWORD timeout=10000){
 auto bytes=static_cast<char*>(data);
 while(size){
  OVERLAPPED operation{};operation.hEvent=CreateEventW(nullptr,TRUE,FALSE,nullptr);if(!operation.hEvent)return false;
  DWORD n=0;bool ok=false;
  if(!stop||WaitForSingleObject(stop,0)!=WAIT_OBJECT_0){
   BOOL immediate=write?WriteFile(pipe,bytes,size,&n,&operation):ReadFile(pipe,bytes,size,&n,&operation);
   if(immediate)ok=true;
   else if(GetLastError()==ERROR_IO_PENDING){
    HANDLE events[]={operation.hEvent,stop};
    DWORD wait=WaitForMultipleObjects(stop?2:1,events,FALSE,timeout);
    if(wait==WAIT_OBJECT_0)ok=GetOverlappedResult(pipe,&operation,&n,FALSE)!=FALSE;
    else {CancelIoEx(pipe,&operation);GetOverlappedResult(pipe,&operation,&n,TRUE);}
   }
  }
  CloseHandle(operation.hEvent);if(!ok||!n)return false;bytes+=n;size-=n;timeout=10000;
 }return true;
}
inline bool Send(HANDLE pipe,Kind kind,const std::string& bytes,HANDLE stop=nullptr){
 if(bytes.size()>kMaxPayload)return false;
 Header header{kMagic,static_cast<uint32_t>(kind),static_cast<uint32_t>(bytes.size())};
 return Transfer(pipe,&header,sizeof(header),true,stop)&&Transfer(pipe,const_cast<char*>(bytes.data()),header.size,true,stop);
}
inline bool Receive(HANDLE pipe,Kind& kind,std::string& bytes,HANDLE stop=nullptr){
 Header header{};if(!Transfer(pipe,&header,sizeof(header),false,stop,INFINITE)||header.magic!=kMagic||header.size>kMaxPayload||header.kind<input||header.kind>error)return false;
 kind=static_cast<Kind>(header.kind);bytes.resize(header.size);return Transfer(pipe,bytes.data(),header.size,false,stop);
}
inline std::wstring ImagePath(HANDLE process){std::wstring path(32768,L'\0');DWORD size=static_cast<DWORD>(path.size());if(!QueryFullProcessImageNameW(process,0,path.data(),&size))return {};path.resize(size);return path;}
struct HandleGuard {HANDLE handle;~HandleGuard(){if(handle&&handle!=INVALID_HANDLE_VALUE)CloseHandle(handle);}};
struct LocalGuard {void* pointer;~LocalGuard(){if(pointer)LocalFree(pointer);}};
inline std::vector<unsigned char> User(HANDLE process){
 HANDLE token=nullptr;if(!OpenProcessToken(process,TOKEN_QUERY,&token))return {};HandleGuard guard{token};DWORD size=0;GetTokenInformation(token,TokenUser,nullptr,0,&size);
 std::vector<unsigned char> value(size);if(!size||!GetTokenInformation(token,TokenUser,value.data(),size,&size))value.clear();return value;
}
inline bool Peer(HANDLE pipe,bool server,const std::wstring& expected){
 ULONG pid=0;if(!(server?GetNamedPipeClientProcessId(pipe,&pid):GetNamedPipeServerProcessId(pipe,&pid)))return false;
 DWORD own_session=0,peer_session=0;if(!ProcessIdToSessionId(GetCurrentProcessId(),&own_session)||!ProcessIdToSessionId(pid,&peer_session)||own_session!=peer_session)return false;
 HANDLE process=OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION,FALSE,pid);if(!process)return false;
 HandleGuard guard{process};const auto image=ImagePath(process);const auto user=User(process);const auto own=User(GetCurrentProcess());
 return !user.empty()&&!own.empty()&&!image.empty()&&_wcsicmp(image.c_str(),expected.c_str())==0&&EqualSid(reinterpret_cast<const TOKEN_USER*>(user.data())->User.Sid,reinterpret_cast<const TOKEN_USER*>(own.data())->User.Sid);
}
inline bool ValidName(const std::wstring& name){
 const std::wstring prefix=L"\\\\.\\pipe\\CrossDesk.Terminal.";
 return name.size()==prefix.size()+32&&name.compare(0,prefix.size(),prefix)==0&&name.find_first_not_of(L"0123456789abcdef",prefix.size())==std::wstring::npos;
}
// Caller performs ConnectNamedPipe on an owned worker and cancels it on timeout.
// Explicit user-only DACL + local-only pipe; peer image/session validated after connect.
inline HANDLE CreateServer(const std::wstring& name){
 if(!ValidName(name))return INVALID_HANDLE_VALUE;const auto own=User(GetCurrentProcess());if(own.empty())return INVALID_HANDLE_VALUE;
 LPWSTR sid=nullptr;if(!ConvertSidToStringSidW(reinterpret_cast<const TOKEN_USER*>(own.data())->User.Sid,&sid))return INVALID_HANDLE_VALUE;
 LocalGuard sid_guard{sid};const std::wstring sddl=L"D:P(A;;GA;;;"+std::wstring(sid)+L")";
 PSECURITY_DESCRIPTOR sd=nullptr;if(!ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl.c_str(),SDDL_REVISION_1,&sd,nullptr))return INVALID_HANDLE_VALUE;
 SECURITY_ATTRIBUTES sa{sizeof(sa),sd,FALSE};
 HANDLE pipe=CreateNamedPipeW(name.c_str(),PIPE_ACCESS_DUPLEX|FILE_FLAG_FIRST_PIPE_INSTANCE|FILE_FLAG_OVERLAPPED,PIPE_TYPE_BYTE|PIPE_READMODE_BYTE|PIPE_WAIT|PIPE_REJECT_REMOTE_CLIENTS,1,65536,65536,0,&sa);LocalFree(sd);return pipe;
}
} // namespace crossdesk::terminal::bridge
#endif
