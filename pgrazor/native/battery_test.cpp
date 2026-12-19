// Standalone NDK fixture: compile with -ldl -rdynamic -fexceptions -I<dobby>/include.
// Tests B3 config parsing plus minimal_map() hiding, visibility gating, throttled pruning,
// managed-exception isolation, and restore/cleanup against a fake IL2CPP universe.
#include <cassert>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <map>
#include <string>
#include <vector>
#include "battery.cpp"

namespace {

enum ClassId {
  C_APP,
  C_QUALITY,
  C_GRAPHICS,
  C_RENDER,
  C_URP,
  C_OBJECT,
  C_RENDERER,
  C_MESH_RENDERER,
  C_DECORATOR,
  C_MAP_TILE,
  C_GAMEOBJECT,
  C_COMPONENT,
};

struct FakeClass {
  ClassId id;
  int type_token;
};

struct FakeMethod {
  ClassId owner;
  const char *name;
  unsigned params;
  int getter_index;  // >= 0 for GameMapTile get_*MeshRenderer
};

struct FakeObj {
  FakeClass *klass;
  bool flag = true;     // enabled (Renderer) or activeSelf (GameObject)
  bool alive = true;
  FakeObj *go = nullptr;
  FakeObj *deco = nullptr;
  FakeObj *renderers[10]{};
  int comp_go_calls = 0;
};

template <size_t N>
struct FakeArray {
  uint8_t pad[0x18]{};
  uintptr_t len = 0;
  void *items[N]{};
};
static_assert(offsetof(FakeArray<4>, items) == 0x20, "IL2CPP array elements start at +0x20");

struct FakeTypeObj {
  ClassId target;
};

FakeClass c_app{C_APP, 1}, c_quality{C_QUALITY, 2}, c_graphics{C_GRAPHICS, 3}, c_render{C_RENDER, 4},
    c_urp{C_URP, 5}, c_object{C_OBJECT, 6}, c_renderer{C_RENDERER, 7}, c_mesh{C_MESH_RENDERER, 8},
    c_decorator{C_DECORATOR, 9}, c_tile{C_MAP_TILE, 10}, c_go{C_GAMEOBJECT, 11}, c_comp{C_COMPONENT, 12};

FakeTypeObj t_tile{C_MAP_TILE}, t_decorator{C_DECORATOR}, t_renderer{C_RENDERER};

std::vector<FakeMethod> method_table;
std::map<uintptr_t, void *> roots;
uintptr_t next_root = 1;
unsigned gc_allocs = 0, gc_frees = 0;

bool snap_fresh = true, snap_fault = false;
int map_shown = 0;
std::string battery_cfg = "B3|0|0|0|0|0";
std::vector<std::string> emitted_events;

int target_fps = 30;
int fake_thread = 1;
int fake_exception = 1;

bool throw_on_find = false;
FakeObj *throw_on_setter_obj = nullptr;
FakeMethod *throw_on_tile_getter = nullptr;

int find_tile_calls = 0, alive_calls = 0, dead_restore_calls = 0;

FakeArray<8> tile_array{};
FakeArray<4> empty_array{};

alignas(8) int box_int = 0;
alignas(8) float box_float = 1.0f;
alignas(8) uint8_t box_bool = 0;

FakeMethod *reg(ClassId owner, const char *name, unsigned params, int g = -1) {
  method_table.push_back({owner, name, params, g});
  return &method_table.back();
}

void init_methods() {
  method_table.reserve(64);
  reg(C_APP, "get_targetFrameRate", 0);
  reg(C_APP, "set_targetFrameRate", 1);
  reg(C_QUALITY, "get_lodBias", 0);
  reg(C_QUALITY, "set_lodBias", 1);
  reg(C_GRAPHICS, "get_currentRenderPipeline", 0);
  reg(C_RENDER, "get_fog", 0);
  reg(C_RENDER, "set_fog", 1);
  reg(C_URP, "get_renderScale", 0);
  reg(C_URP, "set_renderScale", 1);
  reg(C_URP, "get_msaaSampleCount", 0);
  reg(C_URP, "set_msaaSampleCount", 1);
  reg(C_URP, "get_supportsMainLightShadows", 0);
  reg(C_URP, "set_supportsMainLightShadows", 1);
  reg(C_URP, "get_supportsAdditionalLightShadows", 0);
  reg(C_URP, "set_supportsAdditionalLightShadows", 1);
  reg(C_URP, "get_shadowDistance", 0);
  reg(C_URP, "set_shadowDistance", 1);
  reg(C_URP, "get_supportsHDR", 0);
  reg(C_URP, "set_supportsHDR", 1);
  reg(C_URP, "get_supportsCameraOpaqueTexture", 0);
  reg(C_URP, "set_supportsCameraOpaqueTexture", 1);
  reg(C_OBJECT, "FindObjectsOfType", 1);
  reg(C_OBJECT, "get_name", 0);
  reg(C_OBJECT, "op_Implicit", 1);
  reg(C_RENDERER, "get_enabled", 0);
  reg(C_RENDERER, "set_enabled", 1);
  reg(C_GAMEOBJECT, "get_activeSelf", 0);
  reg(C_GAMEOBJECT, "SetActive", 1);
  reg(C_COMPONENT, "get_gameObject", 0);
  reg(C_MAP_TILE, "get_DecorationsParent", 0);
  for (int i = 0; i < kMapGetterCount; ++i) {
    reg(C_MAP_TILE, kMapRendererGetters[i], 0, i);
  }
}

void *fake_thread_current() { return &fake_thread; }
uintptr_t fake_gchandle_new(void *obj, int pinned) {
  assert(obj && !pinned);
  uintptr_t h = next_root++;
  roots[h] = obj;
  ++gc_allocs;
  return h;
}
void *fake_gchandle_get_target(uintptr_t h) { return roots.count(h) ? roots.at(h) : nullptr; }
void fake_gchandle_free(uintptr_t h) {
  if (!h) return;
  assert(roots.erase(h) == 1);
  ++gc_frees;
}
void *fake_object_class(void *o) { return o ? static_cast<FakeObj *>(o)->klass : nullptr; }
void *fake_object_unbox(void *o) { return o; }
void *fake_class_get_type(void *k) { return k ? &static_cast<FakeClass *>(k)->type_token : nullptr; }

void *fake_lookup_method(void *k, const char *name, int count) {
  if (!k || !name) return nullptr;
  auto *fc = static_cast<FakeClass *>(k);
  for (auto &m : method_table) {
    if (m.owner == fc->id && std::strcmp(m.name, name) == 0 && int(m.params) == count) return &m;
  }
  return nullptr;
}
unsigned fake_param_count(void *m) { return static_cast<FakeMethod *>(m)->params; }

void *fake_invoke(void *m, void *o, void **args, void **ex) {
  *ex = nullptr;
  auto *fn = static_cast<FakeMethod *>(m);
  if (fn->owner == C_APP && std::strcmp(fn->name, "get_targetFrameRate") == 0) {
    box_int = target_fps;
    return &box_int;
  }
  if (fn->owner == C_APP && std::strcmp(fn->name, "set_targetFrameRate") == 0) {
    target_fps = *static_cast<int *>(args[0]);
    return nullptr;
  }
  if (fn->owner == C_QUALITY && std::strcmp(fn->name, "get_lodBias") == 0) {
    box_float = 1.0f;
    return &box_float;
  }
  if (fn->owner == C_GRAPHICS && std::strcmp(fn->name, "get_currentRenderPipeline") == 0) return nullptr;
  if (fn->owner == C_RENDER && std::strcmp(fn->name, "get_fog") == 0) {
    box_bool = 0;
    return &box_bool;
  }
  if (fn->owner == C_OBJECT && std::strcmp(fn->name, "FindObjectsOfType") == 0) {
    auto *tobj = static_cast<FakeTypeObj *>(args[0]);
    if (tobj->target == C_MAP_TILE) {
      ++find_tile_calls;
      if (throw_on_find) {
        *ex = &fake_exception;
        return nullptr;
      }
      return &tile_array;
    }
    return &empty_array;
  }
  if (fn->owner == C_OBJECT && std::strcmp(fn->name, "op_Implicit") == 0) {
    ++alive_calls;
    auto *fo = static_cast<FakeObj *>(args[0]);
    box_bool = (fo && fo->alive) ? 1 : 0;
    return &box_bool;
  }
  if (fn->owner == C_MAP_TILE) {
    auto *tile = static_cast<FakeObj *>(o);
    if (throw_on_tile_getter == fn) {
      *ex = &fake_exception;
      return nullptr;
    }
    if (fn->getter_index >= 0) return tile->renderers[fn->getter_index];
    if (std::strcmp(fn->name, "get_DecorationsParent") == 0) return tile->deco;
  }
  if (fn->owner == C_COMPONENT && std::strcmp(fn->name, "get_gameObject") == 0) {
    auto *comp = static_cast<FakeObj *>(o);
    ++comp->comp_go_calls;
    return comp->go;
  }
  if ((fn->owner == C_RENDERER && std::strcmp(fn->name, "get_enabled") == 0) ||
      (fn->owner == C_GAMEOBJECT && std::strcmp(fn->name, "get_activeSelf") == 0)) {
    box_bool = static_cast<FakeObj *>(o)->flag ? 1 : 0;
    return &box_bool;
  }
  if ((fn->owner == C_RENDERER && std::strcmp(fn->name, "set_enabled") == 0) ||
      (fn->owner == C_GAMEOBJECT && std::strcmp(fn->name, "SetActive") == 0)) {
    auto *fo = static_cast<FakeObj *>(o);
    const bool v = *static_cast<uint8_t *>(args[0]) != 0;
    if (v && !fo->alive) ++dead_restore_calls;
    if (throw_on_setter_obj == fo) {
      *ex = &fake_exception;
      return nullptr;
    }
    fo->flag = v;
    return nullptr;
  }
  return nullptr;
}

int fake_resolve_class(const PgrMetaClassQuery *q, PgrMetaClassResult *out) {
  struct Entry {
    const char *ns, *name;
    FakeClass *cls;
  } const map[] = {
      {"UnityEngine", "Application", &c_app},
      {"UnityEngine", "QualitySettings", &c_quality},
      {"UnityEngine.Rendering", "GraphicsSettings", &c_graphics},
      {"UnityEngine", "RenderSettings", &c_render},
      {"UnityEngine.Rendering.Universal", "UniversalRenderPipelineAsset", &c_urp},
      {"UnityEngine", "Object", &c_object},
      {"UnityEngine", "Renderer", &c_renderer},
      {"UnityEngine", "MeshRenderer", &c_mesh},
      {"Niantic.Holoholo.Encounter", "EncounterDecorator", &c_decorator},
      {"Niantic.Holoholo.Map", "GameMapTile", &c_tile},
      {"UnityEngine", "GameObject", &c_go},
      {"UnityEngine", "Component", &c_comp},
  };
  for (const auto &e : map) {
    if (std::strcmp(q->name_space, e.ns) == 0 && std::strcmp(q->name, e.name) == 0) {
      out->klass = e.cls;
      return 0;
    }
  }
  return -1;
}
int fake_validate_method(const PgrMetaMethodQuery *, PgrMetaMethodResult *) { return -1; }

int fake_sample(PgrRuntimeTransportSample *out) {
  *out = {};
  out->snapshot_fresh = snap_fresh;
  out->fault = snap_fault;
  out->snapshot_seq = 1;
  return 0;
}
int fake_get_string(uint32_t slot, char *out, uint32_t cap, uint32_t *len) {
  assert(slot == 20 && battery_cfg.size() < cap);
  *len = static_cast<uint32_t>(battery_cfg.size());
  std::memcpy(out, battery_cfg.data(), *len);
  return 0;
}
int fake_get_bool(uint32_t slot, int *out) {
  assert(slot == 38);
  *out = map_shown;
  return 0;
}
int fake_emit(uint32_t op, const int64_t *, uint32_t n, const PgrRuntimeTransportString *s, uint32_t count) {
  assert(op == 19 && n == 0 && count == 2 && std::string(s[0].ptr, s[0].len) == "battery");
  emitted_events.emplace_back(s[1].ptr, s[1].len);
  return 0;
}

PgrBootBinding fake_boot{};
int fake_boot_snapshot(PgrBootBinding *out) {
  *out = fake_boot;
  return 0;
}
PgrBootApi boot_api{PGR_BOOT_API_VERSION, sizeof(PgrBootApi), nullptr, fake_boot_snapshot};
PgrMetaApi meta_api{};
PgrRuntimeTransportApi tr_api{};

bool has_event_substr(const std::string &needle) {
  for (const auto &e : emitted_events) {
    if (e.find(needle) != std::string::npos) return true;
  }
  return false;
}

void test_parser() {
  using pgr_battery::Config;
  using pgr_battery::parse;
  {
    const char *s = "B3|0|0|0|0|0";
    Config c = parse(s, static_cast<uint32_t>(std::strlen(s)));
    assert(c.valid && !c.any());
  }
  {
    const char *s = "B3|1|1|1|1|1";
    Config c = parse(s, static_cast<uint32_t>(std::strlen(s)));
    assert(c.valid && c.res && c.fps && c.quality && c.dark && c.minimal_map && c.any());
  }
  {
    const char *s = "B3|0|0|0|0|1";
    Config c = parse(s, static_cast<uint32_t>(std::strlen(s)));
    assert(c.valid && !c.res && !c.fps && !c.quality && !c.dark && c.minimal_map && !c.world && c.any());
  }
  {
    const char *s = "B3|0|0|0|0|0|1";
    Config c = parse(s, static_cast<uint32_t>(std::strlen(s)));
    assert(c.valid && !c.res && !c.fps && !c.quality && !c.dark && !c.minimal_map && c.world && c.any());
  }
  const char *const bads[] = {
      nullptr,
      "",
      "B2|1|0|1|0",
      "B3|1|0|1|0",
      "B3|1|0|1|0|2",
      "B3|1|0|1|0|-1",
      "B3|1|0|1|0|1x",
      "b3|1|0|1|0|1",
      "B3|1|0|1|0;\x01",
      "B3|1|0|1|0|1\n",
      "B3|1|0|1|0|\x01",
  };
  for (const char *b : bads) {
    uint32_t len = b ? static_cast<uint32_t>(std::strlen(b)) : 0u;
    Config c = parse(b, len);
    assert(!c.valid && !c.any());
  }
  assert(!parse("B3|1|0|1|0|1\0extra", 13).valid);
}

void test_minimal_map_runtime() {
  init_methods();
  fake_boot = {};
  fake_boot.version = PGR_BOOT_BINDING_VERSION;
  fake_boot.size = sizeof(PgrBootBinding);
  fake_boot.status = PGR_BOOT_OK;
  fake_boot.handle = RTLD_DEFAULT;
  fake_boot.runtime.runtime_invoke = reinterpret_cast<void *>(fake_invoke);
  fake_boot.runtime.thread_current = reinterpret_cast<void *>(fake_thread_current);
  fake_boot.runtime.gchandle_new = reinterpret_cast<void *>(fake_gchandle_new);
  fake_boot.runtime.gchandle_get_target = reinterpret_cast<void *>(fake_gchandle_get_target);
  fake_boot.runtime.gchandle_free = reinterpret_cast<void *>(fake_gchandle_free);
  fake_boot.runtime.object_unbox = reinterpret_cast<void *>(fake_object_unbox);
  fake_boot.runtime.object_get_class = reinterpret_cast<void *>(fake_object_class);
  fake_boot.meta.class_get_method_from_name = reinterpret_cast<void *>(fake_lookup_method);
  fake_boot.meta.method_get_param_count = reinterpret_cast<void *>(fake_param_count);
  fake_boot.meta.class_get_type = reinterpret_cast<void *>(fake_class_get_type);
  meta_api.version = PGR_MD_API_VERSION;
  meta_api.size = sizeof(PgrMetaApi);
  meta_api.resolve_class = fake_resolve_class;
  meta_api.validate_method = fake_validate_method;
  tr_api.sample = fake_sample;
  tr_api.get_string = fake_get_string;
  tr_api.get_bool = fake_get_bool;
  tr_api.emit = fake_emit;

  const uint64_t tid = uint64_t(gettid());

  // Tile 1: all 10 renderers + DecorationsParent as a Component pointing to deco1_go.
  FakeObj tile1_go{&c_go}, deco1_go{&c_go}, deco1_comp{&c_comp};
  deco1_comp.go = &deco1_go;
  FakeObj tile1{&c_tile};
  tile1.go = &tile1_go;
  tile1.deco = &deco1_comp;
  FakeObj r1[kMapGetterCount];
  for (int i = 0; i < kMapGetterCount; ++i) {
    r1[i] = FakeObj{i % 2 == 0 ? &c_mesh : &c_renderer};
    tile1.renderers[i] = &r1[i];
  }

  // Tile 2: DecorationsParent is tile2's own GameObject -> MUST NOT be deactivated.
  // Also one renderer starts disabled (skip), one throws in its getter, one is active.
  FakeObj tile2_go{&c_go};
  FakeObj tile2{&c_tile};
  tile2.go = &tile2_go;
  tile2.deco = &tile2_go;
  FakeObj r2_disabled{&c_mesh, false}, r2_active{&c_mesh, true};
  tile2.renderers[0] = &r2_disabled;
  tile2.renderers[1] = &r2_active;

  tile_array.len = 2;
  tile_array.items[0] = &tile1;
  tile_array.items[1] = &tile2;

  auto tick = [&](bool expect_ok = true) {
    next_apply = 0;
    pgr_battery_tick(tid, nullptr);
    if (expect_ok && faulted) {
      for (const auto &ev : emitted_events) std::fprintf(stderr, "EV: %s\n", ev.c_str());
    }
    if (expect_ok) assert(!faulted);
  };

  // 1. vgpMapVisible == 0: minimal_map must skip FindObjectsOfType while fps=1 still runs.
  battery_cfg = "B3|0|1|0|0|1";
  map_shown = 0;
  emitted_events.clear();
  tick();
  assert(find_tile_calls == 0);
  assert(target_fps == 20);
  assert(map_hidden_renderers.empty() && map_hidden_objects.empty());

  // 2. vgpMapVisible == 1: hide all 10 renderers on tile1 + r2_active on tile2 + deco1_go; skip tile2_go.
  map_shown = 1;
  emitted_events.clear();
  tick();
  assert(find_tile_calls == 1);
  for (int i = 0; i < kMapGetterCount; ++i) assert(!r1[i].flag);
  assert(!r2_active.flag && !r2_disabled.flag);
  assert(!deco1_go.flag);
  assert(tile2_go.flag);  // dec_go == tile_go was never disabled!
  assert(map_hidden_renderers.size() == 11 && map_hidden_objects.size() == 1);
  assert(has_event_substr("minimal map hidden: 11 renderers, 1 decoration groups"));

  // 3. Steady-state tick: dec_go already inactive on tile1 so comp_get_go(tile1) is skipped; prune is throttled.
  tile1.comp_go_calls = 0;
  tile2.comp_go_calls = 0;
  alive_calls = 0;
  tick();
  assert(tile1.comp_go_calls == 0);
  assert(tile2.comp_go_calls == 1);
  assert(alive_calls == 0);

  // 4. Managed exceptions on FindObjectsOfType / tile getter / setter never fault battery.cpp.
  emitted_events.clear();
  throw_on_find = true;
  target_fps = 30;  // verify other knobs still recover on subsequent ticks
  tick();
  assert(target_fps == 20);
  assert(!has_event_substr("Battery usage stopped"));
  throw_on_find = false;

  // Test throwing getter + throwing setter on a fresh tile renderer: must not leak handle or fault.
  FakeObj r2_throw{&c_mesh, true};
  tile2.renderers[2] = &r2_throw;
  throw_on_tile_getter = static_cast<FakeMethod *>(fake_lookup_method(&c_tile, kMapRendererGetters[3], 0));
  throw_on_setter_obj = &r2_throw;
  const uintptr_t expected_live_handles = roots.size();
  tick();
  assert(r2_throw.flag);
  assert(map_hidden_renderers.count(&r2_throw) == 0);
  assert(roots.size() == expected_live_handles);
  throw_on_tile_getter = nullptr;
  throw_on_setter_obj = nullptr;
  tile2.renderers[2] = nullptr;

  // 5. Destroy one renderer & deco1_go, verify throttled prune fires on tick kMapPruneEvery (15).
  r1[9].alive = false;
  deco1_go.alive = false;
  while (map_ticks != kMapPruneEvery - 1) tick();
  alive_calls = 0;
  tick();  // hits kMapPruneEvery -> prunes r1[9] and deco1_go
  assert(alive_calls >= 12);
  assert(map_ticks == 0);
  assert(map_hidden_renderers.count(&r1[9]) == 0);
  assert(map_hidden_objects.count(&deco1_go) == 0);
  assert(map_hidden_renderers.size() == 10);

  // 6. Destroy r1[8] AFTER last prune, drop vgpMapVisible to 0, toggle minimal map OFF,
  // and inject one managed exception during restore on r1[7]:
  // restore MUST run despite vgpMapVisible==0, skip dead r1[8], free all handles, and count only successes (8).
  r1[8].alive = false;
  throw_on_setter_obj = &r1[7];
  dead_restore_calls = 0;
  emitted_events.clear();
  battery_cfg = "B3|0|0|0|0|0";
  map_shown = 0;
  tick();
  assert(target_fps == 30);
  assert(dead_restore_calls == 0);
  assert(!r1[7].flag);
  for (int i = 0; i < 7; ++i) assert(r1[i].flag);
  assert(r2_active.flag);
  assert(map_hidden_renderers.empty() && map_hidden_objects.empty());
  assert(roots.empty() && gc_allocs == gc_frees);
  assert(has_event_substr("minimal map shown again (8 renderers, 0 decoration groups)"));
  throw_on_setter_obj = nullptr;

  // 7. Re-enable minimal map, then stop via pgr_battery_stop: everything restored and roots freed.
  r1[8].alive = true;
  r1[9].alive = true;
  r1[7].flag = true;
  r1[8].flag = true;
  r1[9].flag = true;
  battery_cfg = "B3|0|0|0|0|1";
  map_shown = 1;
  tick();
  assert(map_hidden_renderers.size() == 11);
  pgr_battery_stop(tid);
  assert(map_hidden_renderers.empty() && roots.empty() && gc_allocs == gc_frees);
  for (int i = 0; i < kMapGetterCount; ++i) assert(r1[i].flag);
  std::puts("PASS: B3 config parser, minimal_map visibility gate, throttle, exception isolation, and restore");
}

}  // namespace

extern "C" void *il2cpp_type_get_object(void *type) {
  int tok = *static_cast<int *>(type);
  if (tok == c_tile.type_token) return &t_tile;
  if (tok == c_decorator.type_token) return &t_decorator;
  if (tok == c_renderer.type_token) return &t_renderer;
  return nullptr;
}
extern "C" uintptr_t il2cpp_array_length(void *array) {
  return array ? static_cast<FakeArray<1> *>(array)->len : 0;
}
extern "C" int il2cpp_string_length(void *) { return 0; }
int pgrazor_hook(void *, void *, void **) { return -1; }
extern "C" const void *pgrazor_runtime_bootstrap_api(uint32_t v) { return v == 1 ? &boot_api : nullptr; }
extern "C" const void *pgrazor_runtime_metadata_api(uint32_t v) { return v == 1 ? &meta_api : nullptr; }
extern "C" const void *pgrazor_runtime_transport_api(uint32_t v) { return v == 1 ? &tr_api : nullptr; }

int main() {
  test_parser();
  test_minimal_map_runtime();
  return 0;
}
