#include "wake_on_lan.h"

#include <algorithm>
#include <array>
#include <charconv>
#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#else
#include <arpa/inet.h>
#include <sys/socket.h>
#include <unistd.h>
#endif

namespace crossdesk::wol {
std::string Send(const std::string& mac, const std::string& ipv4, const std::string& port) {
  std::array<unsigned char, 6> bytes{};
  if (mac.size() != 17 || (mac[2] != ':' && mac[2] != '-')) return "网卡 MAC 格式无效";
  for (size_t i = 0; i < bytes.size(); ++i) {
    const char* pos = mac.data() + 3 * i;
    const auto part = std::from_chars(pos, pos + 2, bytes[i], 16);
    if (part.ec != std::errc{} || part.ptr != pos + 2 || (i != 5 && pos[2] != mac[2])) return "网卡 MAC 格式无效";
  }
  if ((bytes[0] & 1) || std::all_of(bytes.begin(), bytes.end(), [](auto b) { return b == 0; })) return "需要有效的单播网卡 MAC";
  unsigned int number = 0;
  const auto parsed = std::from_chars(port.data(), port.data() + port.size(), number);
  if (parsed.ec != std::errc{} || parsed.ptr != port.data() + port.size() || !number || number > 65535) return "UDP 端口须为 1 至 65535";
#ifdef _WIN32
  WSADATA data{};
  if (WSAStartup(MAKEWORD(2, 2), &data)) return "网络初始化失败";
  struct Cleanup { ~Cleanup() { WSACleanup(); } } cleanup;
#endif
  sockaddr_in target{};
  target.sin_family = AF_INET;
  target.sin_port = htons(static_cast<unsigned short>(number));
  if (ipv4.find('\0') != std::string::npos || inet_pton(AF_INET, ipv4.c_str(), &target.sin_addr) != 1 || !target.sin_addr.s_addr) return "请输入有效的 IPv4 目标地址";
  const auto sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
#ifdef _WIN32
  if (sock == INVALID_SOCKET) return "无法创建 UDP 套接字";
#else
  if (sock < 0) return "无法创建 UDP 套接字";
#endif
  std::array<unsigned char, 102> packet{};
  std::fill_n(packet.begin(), 6, 0xff);
  for (int i = 0; i < 16; ++i) std::copy(bytes.begin(), bytes.end(), packet.begin() + 6 + 6*i);
  int broadcast = 1;
  bool sent = setsockopt(sock, SOL_SOCKET, SO_BROADCAST, reinterpret_cast<const char*>(&broadcast), sizeof(broadcast)) == 0 &&
      sendto(sock, reinterpret_cast<const char*>(packet.data()), static_cast<int>(packet.size()), 0, reinterpret_cast<const sockaddr*>(&target), sizeof(target)) == static_cast<int>(packet.size());
#ifdef _WIN32
  closesocket(sock);
#else
  close(sock);
#endif
  return sent ? "" : "唤醒包未发送，请检查网络与广播地址";
}
}
