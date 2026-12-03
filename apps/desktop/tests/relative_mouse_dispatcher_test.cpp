#include <cassert>
#include <condition_variable>
#include <iostream>
#include <mutex>
#include <vector>
#include "gui/features/input/remote_input_dispatcher.h"
#include "gui/features/input/remote_mouse_buttons.h"

int main(){
  using namespace crossdesk;
  std::mutex mutex;std::condition_variable entered,proceed;
  bool started=false,allow=false;std::vector<int> dxs;unsigned repairs=0;
  RemoteInputDispatcher queue([&](const std::string&,const RemoteAction& action){
    if(action.type==keyboard){std::unique_lock lock(mutex);started=true;entered.notify_one();proceed.wait(lock,[&]{return allow;});}
    if(action.type==relative_mouse){dxs.push_back(action.rm.dx);if(action.rm.flag==left_up)return InputOutcome::failed;}
    return InputOutcome::applied;
  },[](const std::string&){return InputOutcome::applied;},{},{},[&](const std::string&,unsigned mask){repairs|=mask;return InputOutcome::applied;});
  queue.Connect("peer");RemoteAction block{};block.type=keyboard;block.k={65,0,false,key_down};
  assert(queue.Push("peer",block)==RemoteInputDispatcher::Result::queued);
  {std::unique_lock lock(mutex);entered.wait(lock,[&]{return started;});}
  RemoteAction move{};move.type=relative_mouse;move.rm={3,-2,0,MouseFlag::move};
  assert(queue.Push("peer",move)==RemoteInputDispatcher::Result::queued);
  move.rm.dx=5;assert(queue.Push("peer",move)==RemoteInputDispatcher::Result::queued);
  RemoteAction up{};up.type=relative_mouse;up.rm={0,0,0,left_up};assert(queue.Push("peer",up)==RemoteInputDispatcher::Result::queued);
  move.rm.dx=32768;assert(queue.Push("peer",move)==RemoteInputDispatcher::Result::rejected);
  {std::lock_guard lock(mutex);allow=true;}proceed.notify_one();queue.WaitIdle();
  assert(dxs==std::vector<int>({3,5,0}));assert(repairs==1);assert(!queue.HasPendingReleases());
  queue.Disconnect("peer");queue.WaitIdle();queue.Stop();
  // A desktop transition may reject normal injection. Pure targeted cleanup
  // retries until release is confirmed and cannot release another peer's drag.
  RemoteMouseButtons owners;unsigned attempts=0;
  assert(owners.Apply("owner",left_down,[]{return InputOutcome::applied;})==InputOutcome::applied);
  assert(owners.ReleaseController("stranger",[&](unsigned){assert(false);return 0u;},1));
  assert(!owners.ReleaseController("owner",[&](unsigned mask){assert(mask==1);attempts++;return 0u;},1));
  assert(owners.Apply("other",left_down,[]{assert(false);return InputOutcome::applied;})==InputOutcome::ignored);
  assert(owners.ReleaseController("owner",[&](unsigned mask){attempts++;return mask;},1));assert(attempts==2);
  assert(owners.Apply("other",left_down,[]{return InputOutcome::applied;})==InputOutcome::applied);
  assert(owners.ReleaseController("other",[](unsigned mask){return mask;}));
  std::cout<<"Relative deltas remain ordered/non-coalesced; button-up cleanup passed\n";
}
