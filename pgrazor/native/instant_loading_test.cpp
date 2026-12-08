#include "instant_loading.h"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstring>

using namespace pgr_instant_loading;

int main() {
  // 1. Config parsing + ugly inputs.
  {
    const Config on = parse("I1|1", 4);
    const Config off = parse("I1|0", 4);
    assert(on.valid && on.enabled);
    assert(off.valid && !off.enabled);

    const char *const bads[] = {
        nullptr, "", "I1|", "I1|2", "I1|-1", "I1|10", "i1|1", "E1|1", "I1|1\n", "I1|1\x01"};
    for (const char *bad : bads) {
      const uint32_t len = bad ? uint32_t(std::strlen(bad)) : 0;
      const Config c = parse(bad, len);
      assert(!c.valid && !c.enabled);
    }
    const char nul_tail[] = {'I', '1', '|', '1', '\0'};
    assert(!parse(nul_tail, 5).valid);
  }

  // 2. Throttle clamping bounds + non-finite safety.
  {
    assert(clamp_target(10.0, 0.0) == 0.0);
    assert(clamp_target(0.0, 0.0) == 0.0);
    assert(clamp_target(-2.0, 0.0) == -2.0);
    assert(clamp_target(30.0, 5.0) == 5.0);
    assert(clamp_target(3.0, 5.0) == 3.0);
    assert(clamp_target(0.0, 5.0) == 5.0);
    assert(clamp_target(50.0, 10.0) == 10.0);
    assert(clamp_target(5.0, 10.0) == 5.0);
    assert(std::isnan(clamp_target(NAN, 5.0)));
    assert(std::isinf(clamp_target(INFINITY, 5.0)));
  }

  // 3. ThrottleKnob apply/reapply/restore lifecycle.
  {
    ThrottleKnob k;
    double write_val = -1.0;

    // Vanilla 30s -> lowers to 5s and records original.
    assert(k.apply_on(30.0, kMaxIntervalS, write_val));
    assert(write_val == 5.0 && k.applied && k.original == 30.0);

    // Next tick still 5s -> idempotent no-op.
    assert(!k.apply_on(5.0, kMaxIntervalS, write_val));

    // Game re-merged settings back to 45s -> captures new original and clamps to 5s.
    assert(k.apply_on(45.0, kMaxIntervalS, write_val));
    assert(write_val == 5.0 && k.original == 45.0);

    // Turning off restores 45s once.
    assert(k.restore_off(write_val));
    assert(write_val == 45.0 && !k.applied);
    assert(!k.restore_off(write_val));

    // Already faster than target (2s < 5s) -> no change applied.
    assert(!k.apply_on(2.0, kMaxIntervalS, write_val));
    assert(!k.applied);
  }

  // 4. Jump detection (empty, bounds, NaN, threshold).
  {
    assert(!jump_exceeded(false, 0.0, 0.0, 35.6762, 139.6503, kJumpRefreshMeters));
    assert(!jump_exceeded(true, NAN, 0.0, 35.6762, 139.6503, kJumpRefreshMeters));
    assert(!jump_exceeded(true, 91.0, 0.0, 35.6762, 139.6503, kJumpRefreshMeters));
    assert(!jump_exceeded(true, 35.6762, 181.0, 35.6762, 139.6503, kJumpRefreshMeters));
    assert(!jump_exceeded(true, 35.6762, 139.6503, 35.6762, 139.6503, kJumpRefreshMeters));
    assert(!jump_exceeded(true, 35.6762, 139.6503, 35.6767, 139.6503, kJumpRefreshMeters));
    assert(jump_exceeded(true, 35.6762, 139.6503, 35.6782, 139.6503, kJumpRefreshMeters));
  }

  // 5. RefreshTracker: background deferral, pending jump across cooldown, retry backoff, and reset.
  {
    RefreshTracker t;

    // Backgrounded toggle-on defers refresh until active == true.
    assert(!t.poll(true, false, true, 35.6762, 139.6503, 1000));
    assert(t.pending);
    assert(t.poll(true, true, true, 35.6762, 139.6503, 2000));
    t.record_attempt(2000, 3000, true);
    assert(!t.pending);

    // Jump >= 100m inside the 3000ms cooldown window must stay pending and fire once cooldown expires.
    assert(!t.poll(true, true, true, 35.6782, 139.6503, 3000));
    assert(t.pending);
    assert(!t.poll(true, true, true, 35.6782, 139.6503, 4999));
    assert(t.poll(true, true, true, 35.6782, 139.6503, 5000));

    // Failed invoke keeps pending armed and backs off for another cooldown window.
    t.record_attempt(5000, 3000, false);
    assert(t.pending);
    assert(!t.poll(true, true, true, 35.6782, 139.6503, 7999));
    assert(t.poll(true, true, true, 35.6782, 139.6503, 8000));
    t.record_attempt(8000, 3000, true);
    assert(!t.pending);

    // Turning off clears session state but preserves cooldown against rapid off/on toggle spam.
    assert(!t.poll(false, true, true, 35.6782, 139.6503, 9000));
    assert(!t.was_enabled && !t.pending && !t.has_prev);
    assert(!t.poll(true, true, true, 35.6782, 139.6503, 10000));
    assert(t.pending);
    assert(t.poll(true, true, true, 35.6782, 139.6503, 11000));
    t.record_attempt(11000, 3000, true);

    // Skipping poll during a transient stale snapshot preserves was_enabled so recovery
    // does not fire an unsolicited refresh unless coordinates jumped.
    assert(!t.poll(true, true, true, 35.6782, 139.6503, 15000));
    assert(!t.pending);
    assert(t.poll(true, true, true, 35.6805, 139.6503, 16000));
  }

  std::puts("instant_loading_test: PASS");
  return 0;
}
