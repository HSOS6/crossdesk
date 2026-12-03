#pragma once
#include <mutex>
namespace crossdesk::pf {
// Use the same lock for this commit and for epoch removal on disconnect.
template<class Mutex, class Check, class Effect>
bool WithPortLease(Mutex& mutex, Check check, Effect effect) {
  std::lock_guard lock(mutex);
  if (!check()) return false;
  effect();
  return true;
}
}
