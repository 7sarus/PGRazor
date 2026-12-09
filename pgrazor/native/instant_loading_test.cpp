// Standalone host/NDK fixture: compile with -ldl -rdynamic -fexceptions.
#include "instant_loading.cpp"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <map>
#include <string>
#include <vector>

using namespace pgr_instant_loading;

namespace fake {
struct FakeArray {
  uint8_t header[0x20]{};
  void *items[4]{};
};

int unity_obj_cls, handler_cls, throttle_cls;
int handler_type_token;
int type_obj_token;
int m_find_tok, m_alive_tok, m_set_imm_tok, m_refresh_tok;
int f_throttle_tok, f_min_i_tok, f_max_i_tok, f_min_d_tok;
int t_throttle_tok, t_double_tok;
int handler_obj, throttle_obj, ex_sentinel;
FakeArray found_list;

std::map<uintptr_t, void*> roots;
uintptr_t next_root = 1;
unsigned allocated = 0, freed = 0;

bool handler_alive = true;
bool throw_find = false;
bool throw_alive = false;
bool throw_refresh = false;
bool force_immediate = false;
int find_count = 1;
int find_calls = 0;
int refresh_calls = 0;
int set_imm_calls = 0;
uint8_t boxed_alive = 0;

double min_interval_v = 10.0, max_interval_v = 30.0, min_distance_v = 50.0;

std::string cfg = "I1|0";
bool snap_fresh = true;
bool snap_fault = false;
int active_flag = 1;
int map_flag = 1;
bool has_coords = true;
double cur_lat = 35.6762, cur_lon = 139.6503;
uint64_t seq = 1;
uint64_t gen = 1;
int tear_remaining = 0;
std::vector<std::string> events;

PgrRuntimeTransportApi transport_api{};
PgrMetaApi meta_api{};
PgrBootApi boot_api{};

uintptr_t root_new(void *p, int pin) {
  assert(p && !pin);
  uintptr_t h = next_root++;
  roots[h] = p;
  ++allocated;
  return h;
}
void *root_get(uintptr_t h) {
  return roots.count(h) ? roots.at(h) : nullptr;
}
void root_free(uintptr_t h) {
  assert(roots.erase(h) == 1);
  ++freed;
}
void *thread_current() { return reinterpret_cast<void*>(0x1); }
void *obj_class(void *o) {
  if (o == &handler_obj) return &handler_cls;
  if (o == &throttle_obj) return &throttle_cls;
  return nullptr;
}
void field_get(void *o, void *f, void *out) {
  if (f == &f_throttle_tok) {
    assert(o == &handler_obj);
    *static_cast<void**>(out) = &throttle_obj;
  } else if (f == &f_min_i_tok) {
    assert(o == &throttle_obj);
    *static_cast<double*>(out) = min_interval_v;
  } else if (f == &f_max_i_tok) {
    assert(o == &throttle_obj);
    *static_cast<double*>(out) = max_interval_v;
  } else if (f == &f_min_d_tok) {
    assert(o == &throttle_obj);
    *static_cast<double*>(out) = min_distance_v;
  } else {
    assert(false && "unexpected field_get");
  }
}
void field_set(void *o, void *f, void *val) {
  assert(o == &throttle_obj);
  const double v = *static_cast<const double*>(val);
  if (f == &f_min_i_tok) min_interval_v = v;
  else if (f == &f_max_i_tok) max_interval_v = v;
  else if (f == &f_min_d_tok) min_distance_v = v;
  else assert(false && "unexpected field_set");
}
void *unbox_ptr(void *o) { return o; }
void *invoke_fn(void *m, void *o, void **args, void **ex) {
  *ex = nullptr;
  if (m == &m_alive_tok) {
    if (throw_alive) { *ex = &ex_sentinel; return nullptr; }
    boxed_alive = (args && args[0] == &handler_obj && handler_alive) ? 1 : 0;
    return &boxed_alive;
  }
  if (m == &m_find_tok) {
    ++find_calls;
    if (throw_find) { *ex = &ex_sentinel; return nullptr; }
    found_list.items[0] = find_count > 0 ? &handler_obj : nullptr;
    return &found_list;
  }
  if (m == &m_set_imm_tok) {
    assert(o == &handler_obj && args && args[0]);
    ++set_imm_calls;
    force_immediate = *static_cast<uint8_t*>(args[0]) != 0;
    return nullptr;
  }
  if (m == &m_refresh_tok) {
    assert(o == &handler_obj);
    if (throw_refresh) { *ex = &ex_sentinel; return nullptr; }
    ++refresh_calls;
    return nullptr;
  }
  assert(false && "unexpected runtime_invoke");
  return nullptr;
}
void *cls_type(void *k) { return k == &handler_cls ? &handler_type_token : nullptr; }
char *type_name(const void *t) {
  if (t == &t_throttle_tok) return strdup("Niantic.Holoholo.SpaceTimeThrottle");
  if (t == &t_double_tok) return strdup("System.Double");
  return nullptr;
}
void *cls_field(void *k, const char *name) {
  if (k == &handler_cls && !std::strcmp(name, "fetchThrottle")) return &f_throttle_tok;
  if (k == &throttle_cls && !std::strcmp(name, "minIntervalS")) return &f_min_i_tok;
  if (k == &throttle_cls && !std::strcmp(name, "maxIntervalS")) return &f_max_i_tok;
  if (k == &throttle_cls && !std::strcmp(name, "minDistanceM")) return &f_min_d_tok;
  return nullptr;
}
int field_flags(void *) { return 0; }
void *field_type(void *f) { return f == &f_throttle_tok ? &t_throttle_tok : &t_double_tok; }
void *cls_method(void *k, const char *name, int count) {
  if (k == &unity_obj_cls && !std::strcmp(name, "FindObjectsOfType") && count == 2) return &m_find_tok;
  if (k == &unity_obj_cls && !std::strcmp(name, "op_Implicit") && count == 1) return &m_alive_tok;
  if (k == &handler_cls && !std::strcmp(name, "set_ForceImmediateGetObjects") && count == 1) return &m_set_imm_tok;
  if (k == &handler_cls && !std::strcmp(name, "ForceRefreshVisibleCells") && count == 0) return &m_refresh_tok;
  return nullptr;
}
unsigned method_params(void *m) {
  if (m == &m_find_tok) return 2;
  if (m == &m_alive_tok || m == &m_set_imm_tok) return 1;
  if (m == &m_refresh_tok) return 0;
  return 99;
}
int resolve_cls(const PgrMetaClassQuery *q, PgrMetaClassResult *out) {
  *out = {};
  if (!std::strcmp(q->name_space, "UnityEngine") && !std::strcmp(q->name, "Object")) {
    out->klass = &unity_obj_cls;
    return 0;
  }
  if (!std::strcmp(q->name_space, "Niantic.Holoholo.Map") && !std::strcmp(q->name, "MapContentHandler")) {
    out->klass = &handler_cls;
    return 0;
  }
  if (!std::strcmp(q->name_space, "Niantic.Holoholo") && !std::strcmp(q->name, "SpaceTimeThrottle")) {
    out->klass = &throttle_cls;
    return 0;
  }
  return -1;
}
int tr_sample(PgrRuntimeTransportSample *out) {
  *out = {};
  out->version = PGR_TRANSPORT_SAMPLE_VERSION;
  out->size = sizeof(*out);
  out->snapshot_fresh = snap_fresh ? 1u : 0u;
  out->fault = snap_fault ? 1u : 0u;
  out->generation = gen;
  if (tear_remaining > 0) {
    --tear_remaining;
    out->snapshot_seq = seq + uint64_t(tear_remaining + 1);
  } else {
    out->snapshot_seq = seq;
  }
  return 0;
}
int tr_get_string(uint32_t slot, char *buf, uint32_t cap, uint32_t *out_len) {
  assert(slot == 31);
  *out_len = uint32_t(cfg.size());
  if (cap < *out_len) return -1;
  if (*out_len) std::memcpy(buf, cfg.data(), *out_len);
  return 0;
}
int tr_get_bool(uint32_t field, int *out) {
  if (field == 3) *out = active_flag;
  else if (field == 38) *out = map_flag;
  else assert(false && "unexpected transport bool slot");
  return 0;
}
int tr_get_double(uint32_t field, double *out, int *has_val) {
  *has_val = has_coords ? 1 : 0;
  *out = field == 0 ? cur_lat : cur_lon;
  return 0;
}
int tr_emit(uint32_t op, const int64_t*, uint32_t n, const PgrRuntimeTransportString *s, uint32_t count) {
  assert(op == 19 && n == 0 && count == 2);
  assert(std::string(s[0].ptr, s[0].len) == "instant-loading");
  events.emplace_back(s[1].ptr, s[1].len);
  return 0;
}
int boot_snapshot(PgrBootBinding *out) {
  *out = {};
  out->version = PGR_BOOT_BINDING_VERSION;
  out->size = sizeof(*out);
  out->handle = dlopen(nullptr, RTLD_NOW);
  assert(out->handle != nullptr);
  out->meta.class_get_type = reinterpret_cast<void*>(cls_type);
  out->meta.type_get_name = reinterpret_cast<void*>(type_name);
  out->meta.mem_free = reinterpret_cast<void*>(std::free);
  out->meta.class_get_field_from_name = reinterpret_cast<void*>(cls_field);
  out->meta.field_get_flags = reinterpret_cast<void*>(field_flags);
  out->meta.field_get_type = reinterpret_cast<void*>(field_type);
  out->meta.class_get_method_from_name = reinterpret_cast<void*>(cls_method);
  out->meta.method_get_param_count = reinterpret_cast<void*>(method_params);
  out->runtime.runtime_invoke = reinterpret_cast<void*>(invoke_fn);
  out->runtime.thread_current = reinterpret_cast<void*>(thread_current);
  out->runtime.gchandle_new = reinterpret_cast<void*>(root_new);
  out->runtime.gchandle_get_target = reinterpret_cast<void*>(root_get);
  out->runtime.gchandle_free = reinterpret_cast<void*>(root_free);
  out->runtime.field_get_value = reinterpret_cast<void*>(field_get);
  out->runtime.field_set_value = reinterpret_cast<void*>(field_set);
  out->runtime.object_unbox = reinterpret_cast<void*>(unbox_ptr);
  out->runtime.object_get_class = reinterpret_cast<void*>(obj_class);
  return 0;
}
void init_apis() {
  transport_api.version = PGR_TRANSPORT_API_VERSION;
  transport_api.size = sizeof(transport_api);
  transport_api.sample = tr_sample;
  transport_api.get_string = tr_get_string;
  transport_api.get_bool = tr_get_bool;
  transport_api.get_double = tr_get_double;
  transport_api.emit = tr_emit;

  meta_api.version = PGR_MD_API_VERSION;
  meta_api.size = sizeof(meta_api);
  meta_api.resolve_class = resolve_cls;

  boot_api.version = PGR_BOOT_API_VERSION;
  boot_api.size = sizeof(boot_api);
  boot_api.snapshot = boot_snapshot;
}
}  // namespace fake

extern "C" void *il2cpp_type_get_object(void *type) {
  return type == &fake::handler_type_token ? &fake::type_obj_token : nullptr;
}
extern "C" uintptr_t il2cpp_array_length(void *arr) {
  assert(arr == &fake::found_list);
  return uintptr_t(fake::find_count);
}
extern "C" const void *pgrazor_runtime_transport_api(uint32_t v) {
  assert(v == 1);
  return &fake::transport_api;
}
extern "C" const void *pgrazor_runtime_metadata_api(uint32_t v) {
  assert(v == 1);
  return &fake::meta_api;
}
extern "C" const void *pgrazor_runtime_bootstrap_api(uint32_t v) {
  assert(v == 1);
  return &fake::boot_api;
}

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

    // Turning off restores 45s once when value is still ours.
    assert(k.restore_off(5.0, write_val));
    assert(write_val == 45.0 && !k.applied);
    assert(!k.restore_off(5.0, write_val));

    // Respawned handler with newer server baseline (15s != 5s) must not be clobbered on restore.
    assert(k.apply_on(30.0, kMaxIntervalS, write_val));
    write_val = -1.0;
    assert(!k.restore_off(15.0, write_val));
    assert(write_val == -1.0 && !k.applied);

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

  // 6. Runtime lifecycle, torn-snapshot retry/abort, map gating, rollback, exception isolation, and GC roots.
  {
    fake::init_apis();
    const uint64_t tid = uint64_t(gettid());

    // Wrong tid or rate-limit guard before init leaves state untouched.
    pgr_instant_loading_tick(tid + 1, nullptr);
    assert(!initialized);

    // Cold init with I1|1 lowers vanilla 10/30/50 -> 0/5/10 and refreshes.
    fake::cfg = "I1|1";
    pgr_instant_loading_tick(tid, nullptr);
    assert(initialized && !faulted && handler_root != 0 && held());
    assert(fake::min_interval_v == 0.0 && fake::max_interval_v == 5.0 && fake::min_distance_v == 10.0);
    assert(fake::refresh_calls == 1 && fake::force_immediate);
    assert(!fake::events.empty() && fake::events.back() == "min 0.0s, max 5.0s, dist 10.0m (refreshed)");

    // Immediate tick within kApplyEveryMs is throttled.
    const int prev_find = fake::find_calls;
    pgr_instant_loading_tick(tid, nullptr);
    assert(fake::find_calls == prev_find && fake::refresh_calls == 1);

    // Single tear recovers inside read_transport() retries.
    fake::tear_remaining = 1;
    const TransportState recovered = read_transport();
    assert(recovered.fresh && !recovered.torn && recovered.enabled);

    // Persistent tear (>= 3 attempts) returns early without restoring throttles or dropping handler.
    fake::events.clear();
    fake::tear_remaining = 10;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root != 0 && held());
    assert(fake::min_interval_v == 0.0 && fake::max_interval_v == 5.0 && fake::min_distance_v == 10.0);
    assert(fake::events.empty());
    fake::tear_remaining = 0;

    // Jump >= 100m with vgpMapVisible=0 stays deferred until vgpMapVisible=1; refresh failure rolls back flag.
    fake::map_flag = 0;
    fake::cur_lat = 35.6782;  // ~220 m north
    tracker.next_at = 0;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(fake::refresh_calls == 1 && tracker.pending);

    fake::map_flag = 1;
    fake::throw_refresh = true;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && tracker.pending && !fake::force_immediate && fake::refresh_calls == 1);

    fake::throw_refresh = false;
    tracker.next_at = 0;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && !tracker.pending && fake::force_immediate && fake::refresh_calls == 2);

    // Transient managed exceptions in FindObjectsOfType / op_Implicit do not latch faulted=true.
    fake::handler_alive = false;
    fake::throw_find = true;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root == 0);

    fake::handler_alive = true;
    fake::throw_find = false;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root != 0);

    fake::throw_alive = true;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root == 0);

    fake::throw_alive = false;
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root != 0 && fake::min_interval_v == 0.0);

    // Toggle OFF restores vanilla 10/30/50 and frees all GC handles.
    fake::events.clear();
    fake::cfg = "I1|0";
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(!faulted && handler_root == 0 && !held());
    assert(fake::min_interval_v == 10.0 && fake::max_interval_v == 30.0 && fake::min_distance_v == 50.0);
    assert(!fake::events.empty() && fake::events.back() == "restored min 10.0s, max 30.0s, dist 50.0m");
    assert(fake::roots.empty() && fake::allocated == fake::freed);

    // Re-enable then verify pgr_instant_loading_stop(tid) restores values and leaks zero GC roots.
    fake::cfg = "I1|1";
    next_apply = 0;
    pgr_instant_loading_tick(tid, nullptr);
    assert(fake::min_interval_v == 0.0 && handler_root != 0);
    pgr_instant_loading_stop(tid);
    assert(handler_root == 0 && !held());
    assert(fake::min_interval_v == 10.0 && fake::max_interval_v == 30.0 && fake::min_distance_v == 50.0);
    assert(fake::roots.empty() && fake::allocated == fake::freed);
  }

  std::puts("instant_loading_test: PASS");
  return 0;
}
