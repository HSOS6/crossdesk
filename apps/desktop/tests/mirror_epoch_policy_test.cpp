#include "runtime/mirror_epoch_policy.h"
#include <cassert>
#include <iostream>

using crossdesk::MirrorEpochPolicy;
using Controllers = MirrorEpochPolicy::Controllers;

int main() {
  MirrorEpochPolicy policy;
  // No service channel: data/status cannot manufacture controller authority.
  assert(!policy.Data("a", 1));
  assert(policy.Status({{"a", 1}}).empty());
  policy.Attached();
  // First attachment permits the service data callback to beat its first tick.
  assert(policy.Data("a", 2));
  assert(policy.Status({{"a", 1}}) == Controllers({{"a", 2}}));
  assert(!policy.Data("a", 1));
  assert(policy.Data("a", 2));
  assert(policy.Data("a", 3));
  assert(policy.Status({{"a", 2}}) == Controllers({{"a", 3}}));
  assert(policy.Status({{"a", 3}}) == Controllers({{"a", 3}}));

  // Epochs are globally allocated, but data ordering between controllers is
  // independent: a newer controller must not invalidate another live epoch.
  assert(policy.Data("b", 8));
  assert(policy.Data("a", 3));
  assert(policy.Data("c", 6));
  assert(policy.Status({{"a", 3}, {"b", 8}, {"c", 6}}).size() == 3);

  // Removing a controller leaves a tombstone: both old data and an old status
  // row must fail to resurrect the withdrawn generation.
  assert(policy.Status({{"b", 8}, {"c", 6}}).count("a") == 0);
  assert(!policy.Data("a", 2));
  assert(!policy.Data("a", 3));
  assert(policy.Status({{"a", 3}, {"b", 8}, {"c", 6}}).count("a") == 0);
  assert(policy.Data("a", 9));
  assert(policy.Status({{"a", 9}, {"b", 8}, {"c", 6}}).at("a") == 9);

  // A data-first connection after an earlier snapshot survives heartbeats:
  // omitted controller sections are not reapplied as full status snapshots.
  assert(policy.Data("d", 10));
  assert(policy.Active().at("d") == 10);
  assert(policy.Active().at("d") == 10);

  // Detach revokes all admission, including frames already batched behind it.
  policy.Detached();
  assert(policy.Active().empty());
  assert(!policy.Data("a", 9));
  assert(!policy.Data("x", 100));
  assert(policy.Status({{"x", 100}}).empty());
  policy.Attached();
  assert(!policy.Data("a", 9));
  assert(!policy.Data("x", 101));
  // The new channel may be the same service (old numeric epochs), or a newly
  // started process whose global epoch counter reset. Only status can seed it.
  assert(policy.Status({{"a", 1}}) == Controllers({{"a", 1}}));
  assert(policy.Data("a", 1));
  policy.Detached();
  policy.Attached();
  assert(policy.Status({{"a", 1}}).at("a") == 1);
  assert(policy.Data("a", 1));
  policy.Detached();
  policy.Attached();
  assert(policy.Status({}).empty());
  assert(policy.Data("new", 2));

  // A full status built before a concurrent new admission can arrive after its
  // data. Its watermark cannot revoke that newer generation merely by omission.
  assert(policy.Data("concurrent", 5));
  assert(policy.Status({{"new", 2}}, 2).at("concurrent") == 5);
  assert(policy.Status({{"new", 2}}, 5).count("concurrent") == 0);
  assert(!policy.Data("concurrent", 5));

  assert(!policy.Data("", 3));
  assert(!policy.Data(std::string(129, 'x'), 3));
  assert(!policy.Data("new", 0));
  std::cout << "PASS mirror IPC sequences: data-before-status, stale data/status, "
               "per-controller ordering, revoke tombstones, detach/reattach, "
               "service epoch reset and omitted-controller heartbeats\n";
}
