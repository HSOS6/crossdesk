#include "gui/features/terminal/conpty_host.h"
#include <chrono>
#include <iostream>
#include <string>
#include <thread>
using crossdesk::terminal::pty::Host;
using namespace std::chrono_literals;

static bool WaitRunning(const std::shared_ptr<Host>& host) {
  for (int i = 0; i < 500; ++i) {
    if (host->Poll().state == "running") return true;
    std::this_thread::sleep_for(10ms);
  }
  return false;
}
static std::shared_ptr<Host> StartWithRedirectedParent() {
  // Deliberately retain the runner's valid redirected standard handles. They
  // must not become cmd.exe's streams; the child must use its own ConPTY.
  auto host=Host::Start(100,30);
  const bool running=host&&WaitRunning(host);
  if(!running&&host)host->Stop();
  return running?host:std::shared_ptr<Host>{};
}

int main() {
  auto overflow = StartWithRedirectedParent();
  if (!overflow) { std::cerr << "ConPTY unavailable, child did not attach to pseudo-console, or PTY limit\n"; return 77; }
  if (overflow->Input("")) { overflow->Stop(); return 2; }
  const std::string flood =
      "for /L %i in (1,1,100000) do @echo BACKPRESSURE_0123456789012345678901234567890123456789\r";
  if (!overflow->Input(flood)) { overflow->Stop(); std::cerr << "flood rejected\n"; return 3; }
  // Intentionally stop consuming output. The worker must enforce its 256 KiB
  // output limit and stop, rather than allowing unbounded buffering.
  std::this_thread::sleep_for(3s);
  auto snapshot = overflow->Poll();
  if (snapshot.state != "failed" || snapshot.error != "PTY_OUTPUT_BACKPRESSURE") {
    overflow->Stop();
    std::cerr << "expected bounded backpressure failure; got state=" << snapshot.state
              << " error=" << snapshot.error << "\n";
    return 4;
  }
  overflow->Stop();

  auto drain = StartWithRedirectedParent();
  if (!drain) return 5;
  const std::string rows =
      "for /L %i in (1,1,600) do @echo TAIL_PAYLOAD_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789\r";
  if (!drain->Input(rows) || !drain->Input("echo TAIL_COMPLETE_600\rexit /b 9\r")) {
    drain->Stop(); std::cerr << "drain input rejected\n"; return 6;
  }
  std::string all;
  bool exited = false;
  unsigned exit_code = 0;
  for (int i = 0; i < 1000; ++i) {
    snapshot = drain->Poll();
    all += snapshot.bytes;
    if (snapshot.state == "failed") {
      drain->Stop(); std::cerr << "unexpected drain failure: " << snapshot.error << "\n"; return 7;
    }
    if (snapshot.state == "exited") { exited = true; exit_code = snapshot.code; break; }
    std::this_thread::sleep_for(10ms);
  }
  drain->Stop();
  if (!exited || exit_code != 9 || all.find("TAIL_COMPLETE_600") == std::string::npos ||
      all.size() <= 16384) {
    std::cerr << "exit tail lost: exited=" << exited << " code=" << exit_code
              << " bytes=" << all.size() << "\n";
    return 8;
  }
  std::cout << "PASS real local ConPTY startup/input, bounded output backpressure, and >16 KiB exit-tail drain ("
            << all.size() << " bytes)\n";
}
