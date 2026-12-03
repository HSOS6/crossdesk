// Standalone Windows loopback test. Link wake_on_lan.cpp and ws2_32.
#include <winsock2.h>
#include <ws2tcpip.h>
#include <array>
#include <cassert>
#include <iostream>
#include "../src/gui/features/devices/wake_on_lan.h"

int main() {
  WSADATA data{};
  assert(WSAStartup(MAKEWORD(2, 2), &data) == 0);
  const SOCKET listener = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
  assert(listener != INVALID_SOCKET);
  sockaddr_in target{};
  target.sin_family = AF_INET;
  target.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  assert(bind(listener, reinterpret_cast<sockaddr*>(&target), sizeof(target)) == 0);
  int size = sizeof(target);
  assert(getsockname(listener, reinterpret_cast<sockaddr*>(&target), &size) == 0);
  const DWORD timeout = 1000;
  assert(setsockopt(listener, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char*>(&timeout), sizeof(timeout)) == 0);
  const auto port = std::to_string(ntohs(target.sin_port));
  using crossdesk::wol::Send;
  const char* mac = "02:ab:02:cd:04:ef";
  for (auto valid : {mac, "02-AB-02-CD-04-EF"}) {
    assert(Send(valid, "127.0.0.1", port).empty());
    std::array<unsigned char, 103> received{};
    assert(recv(listener, reinterpret_cast<char*>(received.data()), 103, 0) == 102);
    const unsigned char bytes[] = {2, 171, 2, 205, 4, 239};
    for (int i = 0; i < 102; ++i) assert(received[i] == (i < 6 ? 255 : bytes[(i-6)%6]));
  }
  for (auto bad : {"FF:FF:FF:FF:FF:FF", "00:00:00:00:00:00", "invalid", "02:AB-02:CD:04:EF", "02:AB:0G:CD:04:EF"})
    assert(!Send(bad, "127.0.0.1", port).empty());
  for (auto bad : {"", "0", "-1", "65536", "9foo"}) assert(!Send(mac, "127.0.0.1", bad).empty());
  for (auto bad : {"", "0.0.0.0", "300.1.1.1"}) assert(!Send(mac, bad, port).empty());
  closesocket(listener);
  WSACleanup();
  std::cout << "PASS: both MAC formats, 102 exact loopback bytes, invalid MAC/IP/ports\n";
}
