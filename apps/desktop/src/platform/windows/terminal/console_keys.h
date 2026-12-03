#pragma once
#include <windows.h>
#include <algorithm>
#include <cstdint>
#include <string>
namespace crossdesk::terminal::bridge {
// The bridge consumes INPUT_RECORD/KEY_EVENT_RECORD using ReadConsoleInputW.
// VT input mode is for byte-stream ReadFile/ReadConsole consumers and must be
// disabled here to keep terminal input in the Win32 key-record path.
inline DWORD RawKeyRecordInputMode(DWORD mode){return (mode|ENABLE_WINDOW_INPUT|ENABLE_EXTENDED_FLAGS)&~(ENABLE_LINE_INPUT|ENABLE_ECHO_INPUT|ENABLE_PROCESSED_INPUT|ENABLE_VIRTUAL_TERMINAL_INPUT|ENABLE_QUICK_EDIT_MODE);}
class Keys {
 wchar_t high_=0;
 static std::string Utf8(const wchar_t* value,int length){char bytes[8];int n=WideCharToMultiByte(CP_UTF8,0,value,length,bytes,sizeof(bytes),nullptr,nullptr);return n?std::string(bytes,n):std::string{};}
 public:
 std::string Encode(const KEY_EVENT_RECORD& key){
  if(!key.bKeyDown)return {};
  std::string result,one;const auto c=key.uChar.UnicodeChar;
  const bool ctrl=(key.dwControlKeyState&(LEFT_CTRL_PRESSED|RIGHT_CTRL_PRESSED))!=0;
  const bool alt=(key.dwControlKeyState&(LEFT_ALT_PRESSED|RIGHT_ALT_PRESSED))!=0;
  const bool shift=(key.dwControlKeyState&SHIFT_PRESSED)!=0;
  if(c>=0xd800&&c<=0xdbff){high_=c;return {};}
  if(c>=0xdc00&&c<=0xdfff&&high_){wchar_t pair[]={high_,c};high_=0;one=Utf8(pair,2);}
  else {
   if(high_){one=Utf8(&high_,1);high_=0;}
   if(c)one+=Utf8(&c,1);
   else if(ctrl&&(key.wVirtualKeyCode==VK_SPACE||key.wVirtualKeyCode=='2'))one.push_back('\0');
   else {
    std::string final,number;
    switch(key.wVirtualKeyCode){case VK_UP:final="A";break;case VK_DOWN:final="B";break;case VK_RIGHT:final="C";break;case VK_LEFT:final="D";break;case VK_HOME:final="H";break;case VK_END:final="F";break;
    case VK_INSERT:number="2";break;case VK_DELETE:number="3";break;case VK_PRIOR:number="5";break;case VK_NEXT:number="6";break;
    case VK_F1:final="P";break;case VK_F2:final="Q";break;case VK_F3:final="R";break;case VK_F4:final="S";break;
    case VK_F5:number="15";break;case VK_F6:number="17";break;case VK_F7:number="18";break;case VK_F8:number="19";break;case VK_F9:number="20";break;case VK_F10:number="21";break;case VK_F11:number="23";break;case VK_F12:number="24";break;default:break;}
    int modifier=1+(shift?1:0)+(alt?2:0)+(ctrl?4:0);
    if(!final.empty())one+="\x1b"+std::string(modifier==1&&key.wVirtualKeyCode>=VK_F1&&key.wVirtualKeyCode<=VK_F4?"O":"[")+(modifier==1?"":"1;"+std::to_string(modifier))+final;
    if(!number.empty())one+="\x1b["+number+(modifier==1?"":";"+std::to_string(modifier))+"~";
   }
  }
  // AltGr is represented as Ctrl+Alt and must not acquire an ESC prefix.
   if(c&&alt&&!ctrl)one.insert(0,1,'\x1b');
   for(unsigned i=0;i<(key.wRepeatCount?key.wRepeatCount:1);++i)result+=one;
  return result;
 }
};

// Windows Terminal uses the ConPTY win32-input-mode extension (CSI ... _)
// when conhost requests mode 9001. Do not pass those key-record packets as
// literal command text into the remote shell: decode keydown character payloads
// while preserving normal VT sequences. Packets may span console records.
class Win32InputDecoder {
 public:
  std::string Feed(const std::string& bytes,uint64_t now){
   std::string out;
   if(!pending_.empty()&&now>=last_byte_&&now-last_byte_>=500)Drain(out,true);
   for(char c:bytes){pending_.push_back(c);last_byte_=now;Drain(out,false);}
   return out;
  }
  std::string Flush(uint64_t now){
   std::string out;
   if(!pending_.empty()&&now>=last_byte_&&now-last_byte_>=500)Drain(out,true);
   return out;
  }
 private:
  std::string pending_;uint64_t last_byte_=0;Keys keys_;
  static bool Number(const std::string& s,unsigned& n){
   if(s.empty()){n=0;return true;}n=0;
   for(unsigned char c:s){if(c<'0'||c>'9'||n>1000000)return false;n=n*10+(c-'0');}
   return true;
  }
  std::string DecodePacket(const std::string& body){
   unsigned v[6]{};size_t start=0,count=0;
   for(size_t i=0;i<=body.size();++i)if(i==body.size()||body[i]==';'){
    if(count>=6||!Number(body.substr(start,i-start),v[count]))return {};
    ++count;start=i+1;
   }
   if(count<4||v[0]>255||v[1]>0xffff||v[2]>0xffff||v[3]>1)return {};
   const unsigned repeat=count>5&&v[5]?v[5]:1;
   if(repeat>32||!v[3])return {};
   KEY_EVENT_RECORD key{};key.bKeyDown=TRUE;key.wRepeatCount=static_cast<WORD>(repeat);
   key.wVirtualKeyCode=static_cast<WORD>(v[0]);key.wVirtualScanCode=static_cast<WORD>(v[1]);
   key.uChar.UnicodeChar=static_cast<wchar_t>(v[2]);key.dwControlKeyState=count>4?v[4]:0;
   if(!key.uChar.UnicodeChar){
    if(v[0]==VK_RETURN)key.uChar.UnicodeChar='\r';
    else if(v[0]==VK_TAB)key.uChar.UnicodeChar='\t';
    else if(v[0]==VK_BACK)key.uChar.UnicodeChar='\x7f';
    else if(v[0]==VK_ESCAPE)key.uChar.UnicodeChar='\x1b';
   }
   // The same encoder handles both native records and Win32-VT records; do
   // not silently drop their repeat counts, F keys, Delete or modifiers.
   return keys_.Encode(key);
  }
  void Drain(std::string& out,bool final){
   while(!pending_.empty()){
    if(pending_[0]!='\x1b'){out.push_back(pending_[0]);pending_.erase(0,1);continue;}
    if(pending_.size()==1){if(final){out.push_back(pending_[0]);pending_.clear();}return;}
    if(pending_[1]!='['){out.push_back(pending_[0]);pending_.erase(0,1);continue;}
    size_t end=2;while(end<pending_.size()&&end<96&&static_cast<unsigned char>(pending_[end])>=0x20&&static_cast<unsigned char>(pending_[end])<=0x3f)++end;
    if(end==pending_.size()&&end<96&&!final)return;
    if(end>=pending_.size()||end>=96){out.push_back(pending_[0]);pending_.erase(0,1);continue;}
    if(pending_[end]=='_'){
     auto decoded=DecodePacket(pending_.substr(2,end-2));out+=decoded;
    }else out.append(pending_,0,end+1);
    pending_.erase(0,end+1);
   }
  }
};
} // namespace crossdesk::terminal::bridge
