#include "platform/windows/terminal/console_keys.h"
#include <cassert>
#include <iostream>
int main(){
 using crossdesk::terminal::bridge::Keys;
 const DWORD input_mode=ENABLE_VIRTUAL_TERMINAL_INPUT|ENABLE_LINE_INPUT|ENABLE_ECHO_INPUT|ENABLE_PROCESSED_INPUT;
 const DWORD raw=crossdesk::terminal::bridge::RawKeyRecordInputMode(input_mode);
 assert((raw&ENABLE_VIRTUAL_TERMINAL_INPUT)==0&&(raw&ENABLE_LINE_INPUT)==0&&(raw&ENABLE_ECHO_INPUT)==0&&(raw&ENABLE_PROCESSED_INPUT)==0);
 crossdesk::terminal::bridge::Win32InputDecoder decoder;auto text=decoder.Feed("\x1b[65;30;65;1;16;1_",1);assert(text=="A");assert(decoder.Feed("\x1b[A",2)=="\x1b[A");
 Keys keys;KEY_EVENT_RECORD key{};key.bKeyDown=TRUE;key.wRepeatCount=1;
 key.wVirtualKeyCode='A';key.uChar.UnicodeChar='A';key.dwControlKeyState=SHIFT_PRESSED;assert(keys.Encode(key)=="A");
 key.wVirtualKeyCode=VK_RETURN;key.uChar.UnicodeChar='\r';key.dwControlKeyState=0;assert(keys.Encode(key)=="\r");
 key.wVirtualKeyCode=VK_UP;key.uChar.UnicodeChar=0;assert(keys.Encode(key)=="\x1b[A");
 key.wVirtualKeyCode=VK_SPACE;key.dwControlKeyState=LEFT_CTRL_PRESSED;assert(keys.Encode(key)==std::string(1,'\0'));
 std::cout<<"PASS Win32 console record input mode and key encoding\n";
}
