#pragma once
// One bounded, persistent remote command interpreter. All pipe/process work is
// outside the UI thread. The transport owns the lease and must call Stop on loss.
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#ifdef _WIN32
#include <windows.h>
#endif
namespace crossdesk::terminal {
class HostSession : public std::enable_shared_from_this<HostSession> {
 public:
  struct Snapshot { std::string output, state, error; unsigned exit_code = 0; bool truncated = false; };
  static constexpr size_t kOutputLimit = 256 * 1024, kInputLimit = 8192;
  static std::shared_ptr<HostSession> Start() {
    auto session = std::shared_ptr<HostSession>(new HostSession);
    if (live_.fetch_add(1) >= 8) { --live_; return {}; }
    try {
      std::thread([session] {
        try { session->Run(); } catch (...) {
          session->Stop();
          try { session->Finish("failed", "TERMINAL_RESOURCE_ERROR"); } catch (...) {}
        }
        --live_;
      }).detach();
    } catch (...) { --live_; return {}; }
    return session;
  }
  // Nonblocking: actual termination and handle cleanup happen on the worker.
  void Stop() {
    std::lock_guard lock(gate_); stopped_ = true;
#ifdef _WIN32
    if (job_handle_) TerminateJobObject(job_handle_, 1);
#endif
    cv_.notify_all();
  }
  bool Input(const std::string& input) {
    if (input.empty() || input.size() > 4096 || input.find('\0') != std::string::npos) return false;
    std::lock_guard lock(mutex_);
    if (stopped_ || state_ != "running" || queued_bytes_ + input.size() > kInputLimit) return false;
    queued_bytes_ += input.size(); input_.push_back(input); cv_.notify_one(); return true;
  }
  Snapshot Poll() {
    std::lock_guard lock(mutex_);
    last_poll_ = std::chrono::steady_clock::now();
    size_t count = (output_.size() < 8192 ? output_.size() : 8192);
    // Hold a partial UTF-8 suffix even when this poll reaches the current
    // buffer end: a pipe read can split a codepoint at any byte boundary.
    if (count && (count < output_.size() || state_ == "running" || state_ == "starting")) {
      size_t lead = count - 1;
      while (lead && (static_cast<unsigned char>(output_[lead]) & 0xc0) == 0x80) --lead;
      const auto byte = static_cast<unsigned char>(output_[lead]);
      const size_t expected = byte >= 0xc2 && byte <= 0xdf ? 2 : byte >= 0xe0 && byte <= 0xef ? 3 : byte >= 0xf0 && byte <= 0xf4 ? 4 : 1;
      if (count - lead < expected) count = lead;
    }
    // Drain all bounded output before publishing final exit to the polling UI.
    const auto visible_state = state_ == "exited" && count < output_.size() ? "running" : state_;
    Snapshot value{output_.substr(0, count), visible_state, error_, exit_code_, truncated_};
    output_.erase(0, count); truncated_ = false; return value;
  }
 private:
  inline static std::atomic<unsigned> live_{0};
  std::atomic<bool> stopped_{false};
#ifdef _WIN32
  HANDLE job_handle_ = nullptr; // gate_ protects assignment, termination and close
#endif
  std::mutex gate_, mutex_;
  std::condition_variable cv_;
  std::deque<std::string> input_;
  size_t queued_bytes_ = 0;
  std::string output_, state_ = "starting", error_;
  unsigned exit_code_ = 0;
  bool truncated_ = false;
  std::chrono::steady_clock::time_point last_poll_ = std::chrono::steady_clock::now();
  void Finish(const std::string& state, const std::string& error = {}, unsigned code = 0) {
    std::lock_guard lock(mutex_); state_ = state; error_ = error; exit_code_ = code;
  }
  void Run() {
#ifndef _WIN32
    Finish("failed", "WINDOWS_REQUIRED");
#else
    HANDLE in_read = nullptr, in_write = nullptr, out_read = nullptr, out_write = nullptr;
    HANDLE job = nullptr;
    PROCESS_INFORMATION process{};
    auto close = [](HANDLE& h) { if (h && h != INVALID_HANDLE_VALUE) CloseHandle(h); h = nullptr; };
    auto cleanup = [&] { std::lock_guard lock(gate_); job_handle_ = nullptr; close(in_read); close(in_write); close(out_read); close(out_write); close(process.hThread); close(process.hProcess); close(job); };
    struct CleanupGuard { decltype(cleanup)& fn; ~CleanupGuard() { fn(); } } cleanup_guard{cleanup};
    SECURITY_ATTRIBUTES sa{sizeof(sa), nullptr, TRUE};
    if (!CreatePipe(&in_read, &in_write, &sa, 65536) ||
        !CreatePipe(&out_read, &out_write, &sa, 65536) ||
        !SetHandleInformation(in_write, HANDLE_FLAG_INHERIT, 0) ||
        !SetHandleInformation(out_read, HANDLE_FLAG_INHERIT, 0)) {
      cleanup(); Finish("failed", "PIPE_FAILED"); return;
    }
    job = CreateJobObjectW(nullptr, nullptr);
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limit{};
    limit.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS;
    limit.BasicLimitInformation.ActiveProcessLimit = 16;
    if (!job || !SetInformationJobObject(job, JobObjectExtendedLimitInformation, &limit, sizeof(limit))) {
      cleanup(); Finish("failed", "JOB_FAILED"); return;
    }
    // Explicit inherited handle list: no credentials, sockets or service handles
    // from other threads in the host may leak into the shell.
    SIZE_T bytes = 0;
    InitializeProcThreadAttributeList(nullptr, 1, 0, &bytes);
    std::unique_ptr<unsigned char[]> storage(new unsigned char[bytes]);
    auto attributes = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(storage.get());
    if (!InitializeProcThreadAttributeList(attributes, 1, 0, &bytes)) { cleanup(); Finish("failed", "SPAWN_FAILED"); return; }
    HANDLE inherited[] = {in_read, out_write};
    STARTUPINFOEXW si{}; si.StartupInfo.cb = sizeof(si);
    si.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    si.StartupInfo.hStdInput = in_read; si.StartupInfo.hStdOutput = out_write; si.StartupInfo.hStdError = out_write;
    si.lpAttributeList = attributes;
    bool created = false;
    wchar_t directory[MAX_PATH]{};
    if (GetSystemDirectoryW(directory, MAX_PATH) &&
        UpdateProcThreadAttribute(attributes, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, inherited, sizeof(inherited), nullptr, nullptr)) {
      const std::wstring executable = std::wstring(directory) + L"\\cmd.exe";
      // UTF-8 codepage for the common native tools. Full-screen console programs
      // require ConPTY and are deliberately outside this line terminal contract.
      std::wstring command = L"\"" + executable + L"\" /D /Q /K chcp 65001>nul";
      std::lock_guard admission(gate_);
      if (!stopped_) created = CreateProcessW(executable.c_str(), command.data(), nullptr, nullptr, TRUE,
          CREATE_NO_WINDOW | CREATE_SUSPENDED | EXTENDED_STARTUPINFO_PRESENT, nullptr, nullptr, &si.StartupInfo, &process) != FALSE;
      if (created) job_handle_ = job;
      if (created && (!AssignProcessToJobObject(job, process.hProcess) || ResumeThread(process.hThread) == DWORD(-1))) {
        TerminateProcess(process.hProcess, 1); created = false;
      }
    }
    DeleteProcThreadAttributeList(attributes);
    close(in_read); close(out_write);
    if (!created) { cleanup(); Finish(stopped_ ? "closed" : "failed", stopped_ ? "" : "SPAWN_FAILED"); return; }
    close(process.hThread);
    Finish("running");
    std::atomic<DWORD> writer_id{0};
    std::thread writer([&] {
      writer_id.store(GetCurrentThreadId());
      for (;;) {
        std::string text;
        {
          std::unique_lock lock(mutex_);
          cv_.wait_for(lock, std::chrono::milliseconds(50), [&] { return stopped_ || !input_.empty(); });
          if (stopped_) break;
          if (input_.empty()) continue;
          text = std::move(input_.front()); input_.pop_front(); queued_bytes_ -= text.size();
        }
        // Do not let disconnect race a write. Stop signals immediately; killing
        // the process below cancels a blocked write to a shell that stopped reading.
        if (stopped_) break;
        DWORD written = 0;
        if (!WriteFile(in_write, text.data(), static_cast<DWORD>(text.size()), &written, nullptr) || written != text.size()) break;
      }
    });
    auto stop_writer = [&] {
      stopped_ = true; cv_.notify_all();
      if (job) TerminateJobObject(job, 1);
      if (writer.joinable()) {
        if (HANDLE thread = OpenThread(THREAD_TERMINATE, FALSE, writer_id.load())) {
          CancelSynchronousIo(thread); CloseHandle(thread);
        }
        writer.join();
      }
    };
    struct WriterGuard { decltype(stop_writer)& fn; ~WriterGuard() { fn(); } } writer_guard{stop_writer};
    const auto started = std::chrono::steady_clock::now();
    bool exited = false;
    DWORD code = 0;
    while (!stopped_) {
      {
        std::lock_guard lock(mutex_);
        const auto now = std::chrono::steady_clock::now();
        if (now - last_poll_ > std::chrono::seconds(30) || now - started > std::chrono::minutes(30)) {
          error_ = "SESSION_TIMEOUT"; stopped_ = true; break;
        }
      }
      DWORD available = 0;
      if (PeekNamedPipe(out_read, nullptr, 0, nullptr, &available, nullptr) && available) {
        char buffer[8192]; DWORD read = 0;
        if (ReadFile(out_read, buffer, (available < sizeof(buffer) ? available : sizeof(buffer)), &read, nullptr) && read) {
          std::lock_guard lock(mutex_);
          // Latin control bytes except CR/LF/TAB are not fed into the UI.
          for (DWORD i = 0; i < read; ++i) if (static_cast<unsigned char>(buffer[i]) >= 32 || buffer[i] == '\r' || buffer[i] == '\n' || buffer[i] == '\t') output_.push_back(buffer[i]);
          if (output_.size() > kOutputLimit) { output_.erase(0, output_.size() - kOutputLimit); truncated_ = true; }
        }
      } else if (WaitForSingleObject(process.hProcess, 0) == WAIT_OBJECT_0) {
        GetExitCodeProcess(process.hProcess, &code); exited = true; break;
      }
      std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }
    stopped_ = true; cv_.notify_all();
    TerminateJobObject(job, 1);
    // std::thread::native_handle is a pthread_t on MinGW; obtain a real
    // Windows thread handle for cancellation instead.
    if (HANDLE thread = OpenThread(THREAD_TERMINATE, FALSE, writer_id.load())) {
      CancelSynchronousIo(thread); CloseHandle(thread);
    }
    writer.join();
    cleanup();
    std::lock_guard lock(mutex_);
    state_ = exited ? "exited" : "closed"; exit_code_ = code;
    input_.clear(); queued_bytes_ = 0;
#endif
  }
};
} // namespace crossdesk::terminal
