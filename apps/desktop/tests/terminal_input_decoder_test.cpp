#include "platform/windows/terminal/console_keys.h"
#include <cassert>
#include <iostream>
using crossdesk::terminal::bridge::Win32InputDecoder;

static std::string Key(unsigned vk, unsigned unicode, unsigned mods = 0) {
  return "\x1b[" + std::to_string(vk) + ";0;" + std::to_string(unicode) +
         ";1;" + std::to_string(mods) + ";1_";
}

int main() {
  Win32InputDecoder decoder;
  const uint64_t t = 1000;
  // A literal ESC is ambiguous with the prefix of a VT sequence. It must be
  // withheld briefly, then emitted on an idle poll, not wait for another key.
  assert(decoder.Feed("\x1b", t).empty());
  assert(decoder.Flush(t + 499).empty());
  assert(decoder.Flush(t + 500) == "\x1b");

  // If the next packet arrives after the timeout it is a separate character,
  // not part of the old Escape sequence.
  assert(decoder.Feed("\x1b", t + 600).empty());
  assert(decoder.Feed(Key('A', 'a'), t + 1100) == "\x1b" "a");

  // A normal CSI sequence survives arbitrary packet/read boundaries.
  assert(decoder.Feed("\x1b[", t + 1200).empty());
  assert(decoder.Feed("A", t + 1201) == "\x1b[A");
  assert(decoder.Feed("", t + 1202).empty());
  // The CSI is complete on its final byte; it was never converted as key text.
  assert(decoder.Feed("", t + 1203).empty());

  // A partially received Win32 key packet is retained until complete, even if
  // the first byte was an Escape. Its payload must not leak as shell text.
  const auto packet = Key('A', 'a');
  assert(decoder.Feed(packet.substr(0, 5), t + 1300).empty());
  assert(decoder.Feed(packet.substr(5), t + 1301) == "a");

  // AltGr Ctrl+Alt emits the character without an extra ESC prefix.
  const auto altgr = Key('Q', '@', 0x000c);
  assert(decoder.Feed(altgr, t + 1400) == "@");

  assert(decoder.Feed("\x1b[65;0;97;1;0;3_", t + 1500) == "aaa");
  assert(decoder.Feed(Key(VK_F5, 0), t + 1501) == "\x1b[15~");
  assert(decoder.Feed(Key(VK_DELETE, 0, LEFT_CTRL_PRESSED), t + 1502) == "\x1b[3;5~");
  assert(decoder.Feed(Key(VK_SPACE, 0, LEFT_CTRL_PRESSED), t + 1503) == std::string(1, '\0'));
  assert(decoder.Feed(Key('C', 3, LEFT_CTRL_PRESSED), t + 1504) == std::string(1, '\3'));
  assert(decoder.Feed(Key(VK_ESCAPE, 0), t + 1505) == "\x1b");
  assert(decoder.Feed(Key('A', 'a', LEFT_ALT_PRESSED), t + 1506) == "\x1b" "a");
  assert(decoder.Feed(Key(0, 0xd83d), t + 1507).empty());
  assert(decoder.Feed(Key(0, 0xde00), t + 1508) == "\xf0\x9f\x98\x80");
  const DWORD raw = crossdesk::terminal::bridge::RawKeyRecordInputMode(
      ENABLE_QUICK_EDIT_MODE | ENABLE_VIRTUAL_TERMINAL_INPUT | ENABLE_ECHO_INPUT | ENABLE_LINE_INPUT);
  assert((raw & ENABLE_EXTENDED_FLAGS) && !(raw & (ENABLE_QUICK_EDIT_MODE | ENABLE_VIRTUAL_TERMINAL_INPUT | ENABLE_ECHO_INPUT | ENABLE_LINE_INPUT)));
  std::cout << "PASS decoder idle ESC deadline, split packets, repeat, F5/Delete, Ctrl+C/NUL, Alt/AltGr, surrogate and raw mode\n";
}
