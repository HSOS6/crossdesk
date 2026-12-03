#include <cassert>
#include <condition_variable>
#include <iostream>
#include <mutex>
#include <vector>
#include "gui/features/input/remote_input_dispatcher.h"
using namespace crossdesk;
int main(){
  std::mutex mutex;std::condition_variable entered,proceed;bool blocked=false,allow=false;int releases=0;std::vector<uint32_t> seq;
  RemoteInputDispatcher queue([&](const std::string&,const RemoteAction& action){
    if(action.type==keyboard){std::unique_lock lock(mutex);blocked=true;entered.notify_one();proceed.wait(lock,[&]{return allow;});}
    if(action.type==touch){seq.push_back(action.touch.seq);if(action.touch.cancel)return InputOutcome::failed;}
    return InputOutcome::applied;
  },[&](const std::string&){++releases;return InputOutcome::applied;});
  queue.Connect("A");RemoteAction key{};key.type=keyboard;key.k={65,0,false,key_down};assert(queue.Push("A",key)==RemoteInputDispatcher::Result::queued);
  {std::unique_lock lock(mutex);entered.wait(lock,[&]{return blocked;});}
  RemoteAction frame{};frame.type=touch;frame.touch={1,0,false,{{0,0,0,TouchPhase::down}}};
  assert(queue.Push("A",frame)==RemoteInputDispatcher::Result::queued);frame.touch.seq++;frame.touch.contacts[0].phase=TouchPhase::update;
  assert(queue.Push("A",frame)==RemoteInputDispatcher::Result::queued);frame.touch={3,0,true,{}};assert(queue.Push("A",frame)==RemoteInputDispatcher::Result::queued);
  {std::lock_guard lock(mutex);allow=true;}proceed.notify_one();queue.WaitIdle();assert(seq==std::vector<uint32_t>({1,2,3}));assert(releases==1);
  queue.Disconnect("A");queue.WaitIdle();assert(releases==2);queue.Stop();
  std::cout<<"PASS touch queue preserves frames; failed cancel triggers full cleanup; disconnect releases\n";
}
