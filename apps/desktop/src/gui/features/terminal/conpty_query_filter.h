#pragma once
#include <string>
#include <utility>
#include <vector>

namespace crossdesk::terminal::pty {
// ConPTY emits a few terminal queries on its output stream. A real terminal
// emulator answers those out of band; relaying them to WT and sending WT's
// answer back through a line shell can leak the CPR into the prompt. Filter
// only known query sequences and return bounded local replies; preserve all
// other bytes verbatim, including sequences split across pipe reads.
class QueryFilter {
 public:
  struct Result { std::string display; std::vector<std::string> replies; };
  Result Feed(const char* data, size_t size) {
    Result result;
    for (size_t i = 0; i < size; ++i) {
      pending_.push_back(data[i]);
      Drain(result, false);
    }
    Drain(result, false);
    return result;
  }
  Result Flush() {
    Result result;
    Drain(result, true);
    return result;
  }
 private:
  std::string pending_;
  static constexpr size_t kMaxQuery = 16;
  void Drain(Result& out, bool final) {
    while (!pending_.empty()) {
      if (pending_[0] != '\x1b') { out.display.push_back(pending_[0]); pending_.erase(0, 1); continue; }
      if (pending_.size() == 1) { if (final) { out.display.push_back(pending_[0]); pending_.clear(); } return; }
      if (pending_[1] != '[') { out.display.push_back(pending_[0]); pending_.erase(0, 1); continue; }
      size_t end = 2;
      while (end < pending_.size() && end < kMaxQuery &&
             static_cast<unsigned char>(pending_[end]) >= 0x20 &&
             static_cast<unsigned char>(pending_[end]) <= 0x3f) ++end;
      if (end == pending_.size() && end < kMaxQuery && !final) return;
      if (end >= pending_.size() || end >= kMaxQuery) {
        out.display.push_back(pending_[0]); pending_.erase(0, 1); continue;
      }
      const char final_byte = pending_[end];
      const std::string body = pending_.substr(2, end - 2);
      const std::string sequence = pending_.substr(0, end + 1);
      if (final_byte == 'n' && (body == "6" || body == "?6")) {
        out.replies.emplace_back("\x1b[1;1R");
      } else if (final_byte == 'c' && (body.empty() || body == "0")) {
        out.replies.emplace_back("\x1b[?1;0c");
      } else if (final_byte == 'c' && body == ">0") {
        out.replies.emplace_back("\x1b[>0;1;0c");
      } else {
        out.display += sequence;
      }
      pending_.erase(0, end + 1);
    }
  }
};
} // namespace crossdesk::terminal::pty
