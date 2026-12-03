#include "runtime/network_monitor.h"

#include <utility>

#if defined(__linux__) && !defined(__ANDROID__) && !defined(__OHOS__)
#include <cerrno>
#include <cstring>
#include <sys/socket.h>
#include <poll.h>
#include <unistd.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#endif

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <iphlpapi.h>
#endif

namespace crossdesk {

NetworkMonitor::NetworkMonitor(std::unique_ptr<NetworkChangeSource> source,
                               Callback callback, Duration debounce)
    : source_(std::move(source)), callback_(std::move(callback)),
      debounce_(debounce < Duration::zero() ? Duration::zero() : debounce) {}

NetworkMonitor::~NetworkMonitor() { Stop(); }

bool NetworkMonitor::Start() {
  std::lock_guard lifecycle_lock(lifecycle_mutex_);
  {
    std::lock_guard lock(mutex_);
    if (started_) return true;
    if (!source_ || !callback_) return false;
    stopping_ = false;
    accepting_ = true;
    gui_detail::ClearNetworkChange(&pending_);
  }

  try {
    worker_ = std::thread([this] { Run(); });
  } catch (...) {
    std::lock_guard lock(mutex_);
    accepting_ = false;
    stopping_ = true;
    return false;
  }

  bool registered = false;
  try {
    registered = source_->Start([this] { OnChange(); });
  } catch (...) {
    registered = false;
  }
  if (!registered) {
    {
      std::lock_guard lock(mutex_);
      accepting_ = false;
      stopping_ = true;
      gui_detail::ClearNetworkChange(&pending_);
    }
    // A source must clean up partial registrations on failure; Stop is
    // deliberately called as an additional idempotent safeguard.
    try {
      source_->Stop();
    } catch (...) {
    }
    changed_.notify_all();
    if (worker_.joinable()) worker_.join();
    return false;
  }

  {
    std::lock_guard lock(mutex_);
    started_ = true;
  }
  return true;
}

void NetworkMonitor::Stop() {
  std::lock_guard lifecycle_lock(lifecycle_mutex_);
  {
    std::lock_guard lock(mutex_);
    if (!started_ && !worker_.joinable()) return;
    accepting_ = false;
    stopping_ = true;
    started_ = false;
    gui_detail::ClearNetworkChange(&pending_);
  }

  // Disable and quiesce OS callbacks before joining the consumer worker. This
  // prevents callbacks from capturing a destroyed monitor during teardown.
  try {
    if (source_) source_->Stop();
  } catch (...) {
  }
  changed_.notify_all();
  if (worker_.joinable()) worker_.join();
}

void NetworkMonitor::OnChange() {
  {
    std::lock_guard lock(mutex_);
    if (!accepting_ || stopping_) return;
    gui_detail::ScheduleNetworkChange(&pending_,
                                     gui_detail::NetworkChangeDebounce::Clock::now(),
                                     debounce_);
  }
  changed_.notify_one();
}

void NetworkMonitor::Run() {
  std::unique_lock lock(mutex_);
  while (!stopping_) {
    changed_.wait(lock, [this] { return stopping_ || pending_.pending; });
    if (stopping_) break;

    const auto revision = pending_.revision;
    const auto deadline = pending_.deadline;
    if (changed_.wait_until(lock, deadline, [this, revision] {
          return stopping_ || pending_.revision != revision;
        })) {
      continue;
    }
    if (!gui_detail::NetworkChangeDebounceDue(
            pending_, gui_detail::NetworkChangeDebounce::Clock::now())) {
      continue;
    }
    gui_detail::ClearNetworkChange(&pending_);
    lock.unlock();
    try {
      if (callback_) callback_();
    } catch (...) {
      // A consumer exception must not terminate the monitor thread.
    }
    lock.lock();
  }
}

#ifdef _WIN32
namespace {

class WindowsNetworkChangeSource final : public NetworkChangeSource {
 public:
  ~WindowsNetworkChangeSource() override { Stop(); }

  bool Start(Notification notification) override {
    std::lock_guard lifecycle_lock(lifecycle_mutex_);
    {
      std::lock_guard lock(mutex_);
      if (accepting_) return true;
      notification_ = std::move(notification);
      accepting_ = true;
    }

    HANDLE interface_handle = nullptr;
    const DWORD interface_error = NotifyIpInterfaceChange(
        AF_UNSPEC, &OnInterfaceChange, this, FALSE, &interface_handle);
    if (interface_error != NO_ERROR) {
      ResetNotification();
      return false;
    }

    HANDLE address_handle = nullptr;
    const DWORD address_error = NotifyUnicastIpAddressChange(
        AF_UNSPEC, &OnAddressChange, this, FALSE, &address_handle);
    if (address_error != NO_ERROR) {
      CancelMibChangeNotify2(interface_handle);
      WaitForCallbacks();
      ResetNotification();
      return false;
    }

    {
      std::lock_guard lock(mutex_);
      interface_handle_ = interface_handle;
      address_handle_ = address_handle;
    }
    return true;
  }

  void Stop() override {
    std::lock_guard lifecycle_lock(lifecycle_mutex_);
    HANDLE interface_handle = nullptr;
    HANDLE address_handle = nullptr;
    {
      std::lock_guard lock(mutex_);
      accepting_ = false;
      notification_ = {};
      interface_handle = std::exchange(interface_handle_, nullptr);
      address_handle = std::exchange(address_handle_, nullptr);
    }
    if (interface_handle) CancelMibChangeNotify2(interface_handle);
    if (address_handle) CancelMibChangeNotify2(address_handle);
    WaitForCallbacks();
  }

 private:
  static VOID CALLBACK OnInterfaceChange(PVOID context,
                                         PMIB_IPINTERFACE_ROW,
                                         MIB_NOTIFICATION_TYPE) {
    static_cast<WindowsNetworkChangeSource*>(context)->Dispatch();
  }
  static VOID CALLBACK OnAddressChange(PVOID context,
                                       PMIB_UNICASTIPADDRESS_ROW,
                                       MIB_NOTIFICATION_TYPE) {
    static_cast<WindowsNetworkChangeSource*>(context)->Dispatch();
  }

  void Dispatch() {
    Notification notification;
    {
      std::lock_guard lock(mutex_);
      if (!accepting_ || !notification_) return;
      ++callbacks_in_flight_;
      notification = notification_;
    }
    try {
      notification();
    } catch (...) {
    }
    {
      std::lock_guard lock(mutex_);
      --callbacks_in_flight_;
    }
    callbacks_finished_.notify_all();
  }

  void WaitForCallbacks() {
    std::unique_lock lock(mutex_);
    callbacks_finished_.wait(lock, [this] { return callbacks_in_flight_ == 0; });
  }

  void ResetNotification() {
    std::lock_guard lock(mutex_);
    accepting_ = false;
    notification_ = {};
  }

  std::mutex lifecycle_mutex_;
  std::mutex mutex_;
  std::condition_variable callbacks_finished_;
  Notification notification_;
  HANDLE interface_handle_ = nullptr;
  HANDLE address_handle_ = nullptr;
  unsigned callbacks_in_flight_ = 0;
  bool accepting_ = false;
};

}  // namespace
#endif

#if defined(__linux__) && !defined(__ANDROID__) && !defined(__OHOS__)
namespace {

class LinuxNetworkChangeSource final : public NetworkChangeSource {
 public:
  ~LinuxNetworkChangeSource() override { Stop(); }

  bool Start(Notification notification) override {
    std::lock_guard lifecycle_lock(lifecycle_mutex_);
    std::lock_guard lock(mutex_);
    if (worker_.joinable()) return true;
    if (!notification) return false;
    const int socket = ::socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
    if (socket < 0) return false;
    sockaddr_nl address{};
    address.nl_family = AF_NETLINK;
    address.nl_groups = RTMGRP_LINK | RTMGRP_IPV4_IFADDR | RTMGRP_IPV6_IFADDR |
                        RTMGRP_IPV4_ROUTE | RTMGRP_IPV6_ROUTE;
    if (::bind(socket, reinterpret_cast<sockaddr*>(&address), sizeof(address)) != 0) {
      ::close(socket);
      return false;
    }
    notification_ = std::move(notification);
    socket_ = socket;
    stopping_ = false;
    try {
      worker_ = std::thread([this] { Run(); });
    } catch (...) {
      stopping_ = true;
      notification_ = {};
      socket_ = -1;
      ::close(socket);
      return false;
    }
    return true;
  }

  void Stop() override {
    std::lock_guard lifecycle_lock(lifecycle_mutex_);
    std::thread worker;
    int socket = -1;
    {
      std::lock_guard lock(mutex_);
      if (!worker_.joinable()) return;
      stopping_ = true;
      notification_ = {};
      socket = socket_;
      worker = std::move(worker_);
    }
    // Run polls with a bounded timeout, so no other thread closes/reuses its fd.
    if (worker.joinable()) worker.join();
    {
      std::lock_guard lock(mutex_);
      if (socket_ == socket) socket_ = -1;
    }
    if (socket >= 0) ::close(socket);
  }

 private:
  void Run() {
    alignas(nlmsghdr) unsigned char buffer[8192];
    for (;;) {
      int socket = -1;
      {
        std::lock_guard lock(mutex_);
        if (stopping_) break;
        socket = socket_;
      }
      if (socket < 0) break;
      pollfd descriptor{socket, POLLIN, 0};
      const int ready = ::poll(&descriptor, 1, 250);
      if (ready == 0 || (ready < 0 && errno == EINTR)) continue;
      if (ready < 0 || (descriptor.revents & (POLLERR | POLLHUP | POLLNVAL))) {
        std::lock_guard lock(mutex_);
        if (stopping_) break;
        continue;
      }
      if (!(descriptor.revents & POLLIN)) continue;
      const auto received = ::recv(socket, buffer, sizeof(buffer), 0);
      if (received <= 0) {
        if (received < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)) continue;
        std::lock_guard lock(mutex_);
        if (stopping_) break;
        continue;
      }
      bool changed = false;
      int remaining = static_cast<int>(received);
      for (auto* header = reinterpret_cast<nlmsghdr*>(buffer);
           NLMSG_OK(header, remaining); header = NLMSG_NEXT(header, remaining)) {
        switch (header->nlmsg_type) {
          case RTM_NEWLINK: case RTM_DELLINK:
          case RTM_NEWADDR: case RTM_DELADDR:
          case RTM_NEWROUTE: case RTM_DELROUTE:
            changed = true;
            break;
          default:
            break;
        }
        if (changed) break;
      }
      if (!changed) continue;
      Notification notification;
      {
        std::lock_guard lock(mutex_);
        if (stopping_) break;
        notification = notification_;
      }
      if (notification) {
        try { notification(); } catch (...) {}
      }
    }
  }

  std::mutex lifecycle_mutex_;
  std::mutex mutex_;
  Notification notification_;
  std::thread worker_;
  int socket_ = -1;
  bool stopping_ = true;
};

}  // namespace
#endif

std::unique_ptr<NetworkChangeSource> CreatePlatformNetworkChangeSource() {
#ifdef _WIN32
  return std::make_unique<WindowsNetworkChangeSource>();
#elif defined(__linux__) && !defined(__ANDROID__) && !defined(__OHOS__)
  return std::make_unique<LinuxNetworkChangeSource>();
#else
  return {};
#endif
}

}  // namespace crossdesk
