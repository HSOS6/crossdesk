#include "runtime/automation_frame_limit.h"
#include <cassert>
#include <iostream>
#include <string>
int main() {
  auto frame = [](std::size_t size, const std::string& method) {
    std::string s = "{\"type\":\"automation\",\"method\":\"" + method + "\",\"padding\":\"";
    s.append(size-s.size()-2, 'x'); s += "\"}"; return s;
  };
  unsigned parsed=0, handled=0;
  auto receive=[&](const std::string& s) {
    if(crossdesk::OversizedAutomationFrame(s)) return;
    ++parsed; ++handled;
  };
  receive(frame(100001,"terminal_pty"));
  receive(frame(100001,"terminal_\\u0070ty"));
  receive(frame(200000,"desktop"));
  assert(parsed==0 && handled==0);
  receive(frame(100000,"terminal_pty"));
  assert(parsed==1 && handled==1);
  assert(!crossdesk::OversizedAutomationFrame(std::string(200000,'x')));
  std::cout<<"PASS oversized automation preparse rejection, escaped method, boundary, unrelated payload\n";
}
