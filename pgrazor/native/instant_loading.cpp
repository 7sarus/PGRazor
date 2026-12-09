#include "instant_loading.h"
#include "runtime_bootstrap.h"
#include "runtime_metadata.h"
#include "runtime_transport.h"
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <string>
#include <time.h>
#include <unistd.h>

namespace {
using namespace pgr_instant_loading;

struct Failure { const char *where; };
void require(bool ok, const char *where) { if (!ok) throw Failure{where}; }
template<class F> F fn(const void *p) { require(p, "missing runtime export"); return reinterpret_cast<F>(const_cast<void*>(p)); }

PgrBootBinding boot{};
bool initialized = false, busy = false, faulted = false;
uint64_t owner = 0, next_apply = 0;
constexpr uint64_t kApplyEveryMs = 1000;
constexpr uint64_t kRefreshCooldownMs = 3000;

void *handler_class = nullptr, *throttle_class = nullptr;
void *o_find = nullptr, *o_alive = nullptr, *type_object = nullptr, *array_length = nullptr;
void *f_fetch_throttle = nullptr, *f_min_interval = nullptr, *f_max_interval = nullptr, *f_min_distance = nullptr;
void *m_set_force_immediate = nullptr, *m_force_refresh = nullptr;

uintptr_t handler_root = 0;
ThrottleKnob min_interval, max_interval, min_distance;
RefreshTracker tracker;
std::string last_logged;

struct FieldSpec {
  ThrottleKnob *knob;
  void **field;
  double target;
};
constexpr FieldSpec kSpecs[3] = {
    {&min_interval, &f_min_interval, kMinIntervalS},
    {&max_interval, &f_max_interval, kMaxIntervalS},
    {&min_distance, &f_min_distance, kMinDistanceM},
};

uint64_t clock_ms() {
  timespec t{};
  if (clock_gettime(CLOCK_BOOTTIME, &t) != 0 || t.tv_sec < 0) return 0;
  return uint64_t(t.tv_sec) * 1000 + uint64_t(t.tv_nsec) / 1000000;
}

void *exp(const char *name) {
  std::string n = "il2cpp_";
  n += name;
  void *p = dlsym(boot.handle, n.c_str());
  require(p, name);
  return p;
}

void *try_klass(void *o) {
  return o ? fn<void*(*)(void*)>(boot.runtime.object_get_class)(o) : nullptr;
}

std::string typename_of(const void *type) {
  char *p = fn<char*(*)(const void*)>(boot.meta.type_get_name)(type);
  require(p, "type name");
  std::string s = p;
  fn<void(*)(void*)>(boot.meta.mem_free)(p);
  return s;
}

const PgrMetaApi *metadata() {
  const auto *api = static_cast<const PgrMetaApi*>(pgrazor_runtime_metadata_api(1));
  require(api && api->resolve_class, "metadata API");
  return api;
}

void *cls(const char *ns, const char *name) {
  PgrMetaClassQuery q{};
  q.version = 1;
  q.size = sizeof(q);
  q.name_space = ns;
  q.name = name;
  q.canonical_match = PGR_MD_MATCH_EXACT;
  PgrMetaClassResult out{};
  require(metadata()->resolve_class(&q, &out) == 0, name);
  return const_cast<void*>(out.klass);
}

void *method(void *k, const char *name, int count) {
  void *m = fn<void*(*)(void*, const char*, int)>(boot.meta.class_get_method_from_name)(k, name, count);
  require(m, name);
  require(fn<unsigned(*)(void*)>(boot.meta.method_get_param_count)(m) == unsigned(count), name);
  return m;
}

void *opt_method(void *k, const char *name, int count) {
  void *m = fn<void*(*)(void*, const char*, int)>(boot.meta.class_get_method_from_name)(k, name, count);
  if (!m) return nullptr;
  return fn<unsigned(*)(void*)>(boot.meta.method_get_param_count)(m) == unsigned(count) ? m : nullptr;
}

void *field_info(void *k, const char *name, const char *type) {
  void *f = fn<void*(*)(void*, const char*)>(boot.meta.class_get_field_from_name)(k, name);
  require(f, name);
  require(typename_of(fn<void*(*)(void*)>(boot.meta.field_get_type)(f)) == type, name);
  require(!(fn<int(*)(void*)>(boot.meta.field_get_flags)(f) & 0x10), name);
  return f;
}

bool try_invoke(void *m, void *o, void **args = nullptr, void **out = nullptr) {
  void *ex = nullptr;
  void *v = fn<void*(*)(void*, void*, void**, void**)>(boot.runtime.runtime_invoke)(m, o, args, &ex);
  if (out) *out = v;
  return ex == nullptr;
}

template<class T> bool try_unbox(void *o, T &out) {
  if (!o) return false;
  auto p = fn<void*(*)(void*)>(boot.runtime.object_unbox)(o);
  if (!p) return false;
  std::memcpy(&out, p, sizeof(out));
  return true;
}

struct Root {
  uintptr_t h = 0;
  Root() = default;
  explicit Root(void *v) {
    if (v) h = fn<uintptr_t(*)(void*, int)>(boot.runtime.gchandle_new)(v, 0);
  }
  Root(const Root&) = delete;
  Root& operator=(const Root&) = delete;
  ~Root() { reset(); }
  void reset() {
    if (h) {
      fn<void(*)(uintptr_t)>(boot.runtime.gchandle_free)(h);
      h = 0;
    }
  }
  void *get() const { return h ? fn<void*(*)(uintptr_t)>(boot.runtime.gchandle_get_target)(h) : nullptr; }
};

const PgrRuntimeTransportApi *transport() {
  return static_cast<const PgrRuntimeTransportApi*>(pgrazor_runtime_transport_api(1));
}

void event(const std::string &message) {
  auto tr = transport();
  if (!tr) return;
  PgrRuntimeTransportString s[] = {{"instant-loading", 15}, {message.c_str(), uint32_t(message.size())}};
  tr->emit(19, nullptr, 0, s, 2);
}

struct TransportState {
  bool fresh = false;
  bool torn = false;
  bool enabled = false;
  bool active = false;
  bool has_coords = false;
  double lat = 0.0, lon = 0.0;
};

TransportState read_transport() {
  TransportState state;
  auto tr = transport();
  if (!tr) return state;
  for (int attempt = 0; attempt < 3; ++attempt) {
    PgrRuntimeTransportSample a{}, b{};
    char text[16]{};
    uint32_t len = 0;
    double lat = 0.0, lon = 0.0;
    int active = 0, map = 0, has_lat = 0, has_lon = 0;
    if (tr->sample(&a) || !a.snapshot_fresh || a.fault) return state;
    const int rc_str = tr->get_string(31, text, sizeof(text), &len);
    const int rc_active = tr->get_bool(3, &active);
    const int rc_map = tr->get_bool(38, &map);
    const int rc_lat = tr->get_double(0, &lat, &has_lat);
    const int rc_lon = tr->get_double(1, &lon, &has_lon);
    if (tr->sample(&b) || !b.snapshot_fresh || b.fault) return state;
    if (a.snapshot_seq != b.snapshot_seq || a.generation != b.generation) continue;
    if (rc_str != 0) return state;
    const Config cfg = parse(text, len);
    state.fresh = true;
    state.enabled = cfg.valid && cfg.enabled;
    state.active = rc_active == 0 && active == 1 && rc_map == 0 && map == 1;
    if (rc_lat == 0 && rc_lon == 0 && has_lat && has_lon && valid_coord(lat, lon)) {
      state.has_coords = true;
      state.lat = lat;
      state.lon = lon;
    }
    return state;
  }
  state.torn = true;
  return state;
}

void bind() {
  void *obj = cls("UnityEngine", "Object");
  o_find = method(obj, "FindObjectsOfType", 2);
  o_alive = method(obj, "op_Implicit", 1);
  type_object = exp("type_get_object");
  array_length = exp("array_length");

  handler_class = cls("Niantic.Holoholo.Map", "MapContentHandler");
  f_fetch_throttle = field_info(handler_class, "fetchThrottle", "Niantic.Holoholo.SpaceTimeThrottle");
  m_set_force_immediate = opt_method(handler_class, "set_ForceImmediateGetObjects", 1);
  m_force_refresh = opt_method(handler_class, "ForceRefreshVisibleCells", 0);

  throttle_class = cls("Niantic.Holoholo", "SpaceTimeThrottle");
  f_min_interval = field_info(throttle_class, "minIntervalS", "System.Double");
  f_max_interval = field_info(throttle_class, "maxIntervalS", "System.Double");
  f_min_distance = field_info(throttle_class, "minDistanceM", "System.Double");
}

bool alive(void *o) {
  if (!o) return false;
  void *a[] = {o};
  void *res = nullptr;
  uint8_t ok = 0;
  return try_invoke(o_alive, nullptr, a, &res) && try_unbox(res, ok) && ok != 0;
}

void reset_knobs() {
  min_interval = {};
  max_interval = {};
  min_distance = {};
}

void drop_handler() {
  if (handler_root) {
    fn<void(*)(uintptr_t)>(boot.runtime.gchandle_free)(handler_root);
    handler_root = 0;
  }
}

void *ensure_handler() {
  if (handler_root) {
    void *cur = fn<void*(*)(uintptr_t)>(boot.runtime.gchandle_get_target)(handler_root);
    if (cur && try_klass(cur) == handler_class && alive(cur)) return cur;
    drop_handler();
  }
  Root type(fn<void*(*)(void*)>(type_object)(fn<void*(*)(void*)>(boot.meta.class_get_type)(handler_class)));
  if (!type.get()) return nullptr;
  uint8_t inactive = 0;
  void *args[] = {type.get(), &inactive};
  void *raw_list = nullptr;
  if (!try_invoke(o_find, nullptr, args, &raw_list)) return nullptr;
  Root list(raw_list);
  if (!list.get()) return nullptr;
  const uintptr_t n = fn<uintptr_t(*)(void*)>(array_length)(list.get());
  if (n < 1 || n > 5000) return nullptr;
  void *first = nullptr;
  std::memcpy(&first, static_cast<char*>(list.get()) + 0x20, sizeof(first));
  if (!first || try_klass(first) != handler_class || !alive(first)) return nullptr;
  const uintptr_t h = fn<uintptr_t(*)(void*, int)>(boot.runtime.gchandle_new)(first, 0);
  if (!h) return nullptr;
  handler_root = h;
  return first;
}

double read_double(void *o, void *field) {
  double v = 0.0;
  fn<void(*)(void*, void*, void*)>(boot.runtime.field_get_value)(o, field, &v);
  return v;
}

void write_double(void *o, void *field, double v) {
  fn<void(*)(void*, void*, void*)>(boot.runtime.field_set_value)(o, field, &v);
}

bool held() {
  return min_interval.applied || max_interval.applied || min_distance.applied;
}

bool trigger_refresh(void *handler) {
  if (!m_force_refresh) return true;
  if (m_set_force_immediate) {
    uint8_t yes = 1;
    void *a[] = {&yes};
    if (!try_invoke(m_set_force_immediate, handler, a)) return false;
  }
  if (try_invoke(m_force_refresh, handler)) return true;
  if (m_set_force_immediate) {
    uint8_t no = 0;
    void *a[] = {&no};
    try_invoke(m_set_force_immediate, handler, a);
  }
  return false;
}

void apply(const TransportState &st, uint64_t now) {
  if (!st.enabled && !held() && !handler_root) {
    if (st.fresh) tracker.reset_session();
    return;
  }

  void *handler = ensure_handler();
  if (!handler) {
    if (!st.enabled) {
      reset_knobs();
      if (st.fresh) tracker.reset_session();
    }
    return;
  }

  void *throttle_ptr = nullptr;
  fn<void(*)(void*, void*, void*)>(boot.runtime.field_get_value)(handler, f_fetch_throttle, &throttle_ptr);
  Root throttle(throttle_ptr);
  void *throttle_obj = throttle.get();
  if (!throttle_obj || try_klass(throttle_obj) != throttle_class) {
    if (!st.enabled) {
      drop_handler();
      reset_knobs();
      if (st.fresh) tracker.reset_session();
    }
    return;
  }

  bool changed = false;
  double vals[3]{};
  for (int i = 0; i < 3; ++i) {
    void *f = *kSpecs[i].field;
    vals[i] = read_double(throttle_obj, f);
    double next_val = 0.0;
    const bool write = st.enabled ? kSpecs[i].knob->apply_on(vals[i], kSpecs[i].target, next_val)
                                  : kSpecs[i].knob->restore_off(vals[i], next_val);
    if (write) {
      write_double(throttle.get(), f, next_val);
      vals[i] = next_val;
      changed = true;
    }
  }

  if (st.enabled) {
    bool refreshed = false;
    if (tracker.poll(true, st.active, st.has_coords, st.lat, st.lon, now)) {
      const bool done = trigger_refresh(handler);
      tracker.record_attempt(now, kRefreshCooldownMs, done);
      refreshed = done && m_force_refresh != nullptr;
    }
    if (changed || refreshed) {
      char msg[192];
      std::snprintf(msg, sizeof(msg), "min %.1fs, max %.1fs, dist %.1fm%s",
                    vals[0], vals[1], vals[2], refreshed ? " (refreshed)" : "");
      if (last_logged != msg) { last_logged = msg; event(msg); }
    }
    return;
  }

  if (st.fresh) tracker.reset_session();
  if (changed) {
    char msg[160];
    std::snprintf(msg, sizeof(msg), "restored min %.1fs, max %.1fs, dist %.1fm",
                  vals[0], vals[1], vals[2]);
    if (last_logged != msg) { last_logged = msg; event(msg); }
  }
  drop_handler();
  reset_knobs();
}

}  // namespace

void pgr_instant_loading_tick(uint64_t tid, const PgrSharedMetadataOutput *) {
  if (busy || faulted || !tid || tid != uint64_t(gettid()) || (owner && owner != tid)) return;
  struct Guard {
    Guard() { busy = true; }
    ~Guard() { busy = false; }
  } guard;

  const uint64_t now = clock_ms();
  if (!now || now < next_apply) return;
  next_apply = now + kApplyEveryMs;

  const TransportState st = read_transport();
  if (st.torn) return;
  if (!st.enabled && !held() && !handler_root) {
    if (st.fresh) tracker.reset_session();
    return;
  }

  try {
    if (!initialized) {
      auto api = static_cast<const PgrBootApi*>(pgrazor_runtime_bootstrap_api(1));
      boot.version = 1;
      boot.size = sizeof(boot);
      require(api && api->snapshot(&boot) == 0, "runtime unavailable");
      bind();
      owner = tid;
      initialized = true;
    }
    require(fn<void*(*)()>(boot.runtime.thread_current)() != nullptr, "owner thread not attached");
    apply(st, now);
  } catch (const Failure &f) {
    faulted = true;
    drop_handler();
    reset_knobs();
    tracker.reset_session();
    event(std::string("Instant map loading stopped: ") + f.where);
  } catch (...) {
    faulted = true;
    drop_handler();
    reset_knobs();
    tracker.reset_session();
    event("Instant map loading stopped after an unexpected error");
  }
}

void pgr_instant_loading_stop(uint64_t tid) {
  if (!initialized || faulted || tid != owner || tid != uint64_t(gettid())) return;
  try {
    if (fn<void*(*)()>(boot.runtime.thread_current)() != nullptr) {
      apply(TransportState{}, clock_ms());
    }
  } catch (...) {}
  drop_handler();
  reset_knobs();
  tracker = {};
  last_logged.clear();
}
