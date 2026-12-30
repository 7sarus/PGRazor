#include "pvp_combat.cpp"

#include <cassert>
#include <cstdio>
#include <cstring>
#include <map>
#include <string>
#include <vector>

namespace fake {

struct Obj {
    void *klass = nullptr;
    bool alive = true;
    int32_t current_state = 0;
    int32_t shields = 0;
    void *shield_btn = nullptr;
    void *gesture = nullptr;
    uint8_t enabled = 0;
    void *tap = nullptr;
    void *charge_btn = nullptr;
    bool blocked = false;
    bool charged = false;
    bool visible = false;
    bool interactable = false;
};

int k_vsseeker, k_npc, k_rocket, k_rshield, k_rvui, k_rvgest, k_rvcharge, k_bool;
int m_alive, m_inter, m_shield, m_blocked, m_charged, m_visible, m_charge, m_fast;
int f_shields, f_sbtn, f_cstate, f_gest, f_en, f_tap, f_cbtn;

struct BoxBool {
    void *klass = &k_bool;
    uint8_t val = 0;
};

std::map<void *, void *> roots;
uintptr_t next_handle = 1;
unsigned allocated = 0, freed = 0;
BoxBool box_pool[64];
size_t box_idx = 0;

bool dailies_active = false;
int smart_charge_ret = -2;
int smart_shield_ret = -1;
int shield_clicks = 0;
int charge_taps = 0;
int fast_taps = 0;
void *last_fast_tap = nullptr;
bool throw_on_fast = false;
int ex_token = 1;

bool snap_fresh = true;
int active_flag = 1;
int pvp_allowed_flag = 1;
std::string cfg_str = "P1|7";
uint64_t seq = 1;
std::vector<std::string> statuses;

void *gc_new(void *o, int) {
    if (!o) return nullptr;
    void *h = reinterpret_cast<void *>(next_handle++);
    roots[h] = o;
    ++allocated;
    return h;
}
void *gc_target(void *h) {
    auto it = roots.find(h);
    return it == roots.end() ? nullptr : it->second;
}
void gc_free(void *h) {
    if (!h) return;
    if (roots.erase(h)) ++freed;
}
void *obj_class(void *o) {
    return o ? *reinterpret_cast<void **>(o) : nullptr;
}
void *obj_unbox(void *o) {
    return &static_cast<BoxBool *>(o)->val;
}
void field_get(void *o, void *f, void *out) {
    auto *obj = static_cast<Obj *>(o);
    if (f == &f_shields) *reinterpret_cast<int32_t *>(out) = obj->shields;
    else if (f == &f_sbtn) *reinterpret_cast<void **>(out) = obj->shield_btn;
    else if (f == &f_cstate) *reinterpret_cast<int32_t *>(out) = obj->current_state;
    else if (f == &f_gest) *reinterpret_cast<void **>(out) = obj->gesture;
    else if (f == &f_en) *reinterpret_cast<uint8_t *>(out) = obj->enabled;
    else if (f == &f_tap) *reinterpret_cast<void **>(out) = obj->tap;
    else if (f == &f_cbtn) *reinterpret_cast<void **>(out) = obj->charge_btn;
}
void *box_bool(bool v) {
    BoxBool &b = box_pool[box_idx++ % 64];
    b.klass = &k_bool;
    b.val = v ? 1 : 0;
    return &b;
}
void *invoke(void *m, void *o, void **params, void **exc) {
    *exc = nullptr;
    if (m == &m_alive) {
        auto *obj = static_cast<Obj *>(params[0]);
        return box_bool(obj && obj->alive);
    }
    auto *obj = static_cast<Obj *>(o);
    if (m == &m_inter) return box_bool(obj->interactable);
    if (m == &m_blocked) return box_bool(obj->blocked);
    if (m == &m_charged) return box_bool(obj->charged);
    if (m == &m_visible) return box_bool(obj->visible);
    if (m == &m_shield) { ++shield_clicks; return nullptr; }
    if (m == &m_charge) { ++charge_taps; return nullptr; }
    if (m == &m_fast) {
        if (throw_on_fast) { *exc = &ex_token; return nullptr; }
        ++fast_taps;
        last_fast_tap = params ? params[0] : nullptr;
        return nullptr;
    }
    return nullptr;
}

int tr_sample(PgrRuntimeTransportSample *out) {
    std::memset(out, 0, sizeof(*out));
    out->version = 1;
    out->size = sizeof(*out);
    out->snapshot_fresh = snap_fresh ? 1u : 0u;
    out->snapshot_seq = seq;
    return 0;
}
int tr_get_bool(uint32_t id, int *out) {
    if (id == 3) *out = active_flag;
    else if (id == 42) *out = pvp_allowed_flag;
    else *out = 0;
    return 0;
}
int tr_get_string(uint32_t id, char *out, uint32_t cap, uint32_t *len) {
    if (id != 33) { *len = 0; return 0; }
    uint32_t n = static_cast<uint32_t>(cfg_str.size());
    if (n >= cap) return -1;
    std::memcpy(out, cfg_str.data(), n);
    out[n] = '\0';
    *len = n;
    return 0;
}
int tr_emit(uint32_t opcode, const int64_t *, uint32_t, const PgrRuntimeTransportString *strs, uint32_t ns) {
    if (opcode == 62 && ns == 1 && strs[0].ptr) {
        statuses.emplace_back(strs[0].ptr, strs[0].len);
    }
    return 0;
}

PgrRuntimeTransportApi tr_api{
    PGR_TRANSPORT_API_VERSION, sizeof(PgrRuntimeTransportApi),
    nullptr, nullptr, tr_emit, tr_get_bool, nullptr, nullptr, tr_get_string, nullptr, nullptr, tr_sample, nullptr
};

}  // namespace fake

bool pgr_dailies_training_battle() { return fake::dailies_active; }
int pgr_smart_battle_pick_charge(void *const *, const bool *, int, int) { return fake::smart_charge_ret; }
int pgr_smart_battle_shield(void *const *, int, int, int) { return fake::smart_shield_ret; }
const void *pgrazor_runtime_transport_api(uint32_t v) { return v == 1 ? &fake::tr_api : nullptr; }

static PgrPvpCombatConfig make_cfg() {
    PgrPvpCombatConfig c{};
    c.version = PGR_PVP_API_VERSION;
    c.size = sizeof(c);
    c.state_open = PGR_PVP_STATE_OPEN;
    c.gchandle_new = reinterpret_cast<void *>(&fake::gc_new);
    c.gchandle_get_target = reinterpret_cast<void *>(&fake::gc_target);
    c.gchandle_free = reinterpret_cast<void *>(&fake::gc_free);
    c.object_get_class = reinterpret_cast<void *>(&fake::obj_class);
    c.object_unbox = reinterpret_cast<void *>(&fake::obj_unbox);
    c.runtime_invoke = reinterpret_cast<void *>(&fake::invoke);
    c.field_get_value = reinterpret_cast<void *>(&fake::field_get);
    c.m_alive = &fake::m_alive;
    c.m_interactable = &fake::m_inter;
    c.m_shield = &fake::m_shield;
    c.vm_blocked = &fake::m_blocked;
    c.vm_charged = &fake::m_charged;
    c.vm_visible = &fake::m_visible;
    c.vm_charge = &fake::m_charge;
    c.vm_fast = &fake::m_fast;
    c.f_shields = &fake::f_shields;
    c.f_button = &fake::f_sbtn;
    c.f_current_state = &fake::f_cstate;
    c.vf_gesture = &fake::f_gest;
    c.vf_enabled = &fake::f_en;
    c.vf_tap = &fake::f_tap;
    c.vf_button = &fake::f_cbtn;
    c.class_vsseeker = &fake::k_vsseeker;
    c.class_npc = &fake::k_npc;
    c.class_rshield = &fake::k_rshield;
    c.class_rvui = &fake::k_rvui;
    c.class_rvgest = &fake::k_rvgest;
    c.class_rvcharge = &fake::k_rvcharge;
    c.class_bool = &fake::k_bool;
    return c;
}

int main() {
    // 1. Parser boundary & ugly input tests.
    assert(pgr_pvp_parse_config(nullptr, 0) == 0);
    assert(pgr_pvp_parse_config("", 0) == 0);
    assert(pgr_pvp_parse_config("P1|", 3) == 0);
    assert(pgr_pvp_parse_config("P1|0", 4) == 0);
    assert(pgr_pvp_parse_config("P1|7", 4) == 7);
    assert(pgr_pvp_parse_config("P1|8", 4) == 8);
    assert(pgr_pvp_parse_config("P1|15", 5) == 15);
    assert(pgr_pvp_parse_config("P1|16", 5) == 16);
    assert(pgr_pvp_parse_config("P1|31", 5) == 31);
    assert(pgr_pvp_parse_config("P1|32", 5) == 0);
    assert(pgr_pvp_parse_config("P1|1\n", 5) == 0);
    assert(pgr_pvp_parse_config("P1|\x01", 4) == 0);
    assert(pgr_pvp_parse_config("P2|3", 4) == 0);

    const auto *api = static_cast<const PgrPvpCombatApi *>(pgrazor_pvp_combat_api(1));
    assert(api != nullptr);
    assert(api->configure(nullptr) == PGR_PVP_ERR_NULL_ARG);
    {
        auto bad = make_cfg();
        bad.class_vsseeker = nullptr;
        bad.class_npc = nullptr;
        assert(api->configure(&bad) == PGR_PVP_ERR_BAD_CONFIG);
    }
    auto cfg = make_cfg();
    assert(api->configure(&cfg) == PGR_PVP_OK);
    assert(api->configure(&cfg) == PGR_PVP_OK);  // idempotent

    const uint64_t tid = static_cast<uint64_t>(static_cast<pid_t>(gettid()));
    assert(api->tick(tid, 0) == PGR_PVP_OK);

    // 2. Scope filtering: reject InvasionCombatState / unknown; accept VsSeeker & Npc.
    fake::Obj rocket_scope{&fake::k_rocket};
    api->observe(PGR_PVP_OBS_SCOPE_ENTER, &rocket_scope, 0, tid);
    assert(pgr_pvp_combat_active() == 0);

    fake::Obj vs_scope{&fake::k_vsseeker};
    api->observe(PGR_PVP_OBS_SCOPE_ENTER, &vs_scope, 0, tid);
    assert(pgr_pvp_combat_active() == 1);

    // Build live vNext battle scene.
    fake::Obj tap_obj{nullptr};
    fake::Obj gest_obj{&fake::k_rvgest};
    gest_obj.enabled = 1;
    gest_obj.tap = &tap_obj;
    fake::Obj vui_obj{&fake::k_rvui};
    vui_obj.gesture = &gest_obj;
    fake::Obj cbtn_obj{nullptr};
    cbtn_obj.interactable = true;
    fake::Obj charge_obj{&fake::k_rvcharge};
    charge_obj.charge_btn = &cbtn_obj;
    fake::Obj sbtn_obj{nullptr};
    sbtn_obj.interactable = true;
    fake::Obj shield_obj{&fake::k_rshield};
    shield_obj.current_state = PGR_PVP_STATE_OPEN;
    shield_obj.shields = 2;
    shield_obj.shield_btn = &sbtn_obj;

    api->observe(PGR_PVP_OBS_VNEXT_UPDATE, &vui_obj, 0, tid);
    api->observe(PGR_PVP_OBS_CHARGE, &charge_obj, 0, tid);

    // Yield while EZ Dailies Team Leader training runs.
    fake::dailies_active = true;
    api->tick(tid, 0);
    assert(fake::fast_taps == 0 && fake::charge_taps == 0);
    fake::dailies_active = false;

    // Gate off when pvpAllowed == 0 or mask == 0 ("P1|0").
    fake::pvp_allowed_flag = 0;
    api->tick(tid, 0);
    assert(fake::fast_taps == 0 && fake::charge_taps == 0 && fake::shield_clicks == 0);
    fake::pvp_allowed_flag = 1;
    fake::cfg_str = "P1|0";
    api->tick(tid, 0);
    assert(fake::fast_taps == 0 && fake::charge_taps == 0 && fake::shield_clicks == 0);

    // Mask bit 0 only ("P1|1"): fast attack fires, charged and shield stay blocked.
    fake::cfg_str = "P1|1";
    charge_obj.charged = true;
    charge_obj.visible = true;
    api->observe(PGR_PVP_OBS_SHIELD_PROMPT, &shield_obj, 1, tid);
    api->tick(tid, 0);
    assert(fake::fast_taps == 1 && fake::last_fast_tap == &tap_obj);
    assert(fake::charge_taps == 0 && fake::shield_clicks == 0);

    // Mask bit 1 only ("P1|2"): charged fires, quick and shield do not.
    g_next_action_ms = 0;
    fake::cfg_str = "P1|2";
    api->tick(tid, 0);
    assert(fake::charge_taps == 1 && fake::fast_taps == 1 && fake::shield_clicks == 0);

    // Mask bit 2 only ("P1|4"): shield fires when Smart battling approves, not when declined.
    g_next_action_ms = 0;
    fake::cfg_str = "P1|4";
    fake::smart_shield_ret = 0;
    api->observe(PGR_PVP_OBS_SHIELD_PROMPT, &shield_obj, 1, tid);
    api->tick(tid, 0);
    assert(fake::shield_clicks == 0);

    g_next_action_ms = 0;
    fake::smart_shield_ret = 1;
    api->observe(PGR_PVP_OBS_SHIELD_PROMPT, &shield_obj, 1, tid);
    api->tick(tid, 0);
    assert(fake::shield_clicks == 1 && fake::fast_taps == 1 && fake::charge_taps == 1);
    g_next_action_ms = 0;
    api->tick(tid, 0);
    assert(fake::shield_clicks == 1);

    // Mask bit 3 only ("P1|8"): minigame-only bit keeps scope active without pressing quick, charged, or shield.
    g_next_action_ms = 0;
    fake::cfg_str = "P1|8";
    api->tick(tid, 0);
    PgrPvpCombatSample mini_only_sample{};
    assert(api->sample(&mini_only_sample) == PGR_PVP_OK && mini_only_sample.active_mask == 8u);
    assert(pgr_pvp_combat_active() == 1);
    assert(fake::fast_taps == 1 && fake::charge_taps == 1 && fake::shield_clicks == 1);
    assert(pgr_pvp_parse_config("P1|15", 5) == 15u && pgr_pvp_parse_config("P1|16", 5) == 16u &&
           pgr_pvp_parse_config("P1|31", 5) == 31u && pgr_pvp_parse_config("P1|32", 5) == 0u &&
           pgr_pvp_parse_config("P1|01", 5) == 0u && pgr_pvp_parse_config("P1|-1", 5) == 0u);

    // Null handle target from GC drops UI/shield cleanly rather than faulting.
    fake::cfg_str = "P1|7";
    fake::roots[g_vui_handle] = nullptr;
    g_next_action_ms = 0;
    api->tick(tid, 0);
    PgrPvpCombatSample dropped_sample{};
    assert(api->sample(&dropped_sample) == PGR_PVP_OK && dropped_sample.failed == 0 && dropped_sample.ui_active == 0);

    // NpcCombatState manual training scope works identically; exit clears roots.
    fake::Obj npc_scope{&fake::k_npc};
    api->observe(PGR_PVP_OBS_SCOPE_ENTER, &npc_scope, 0, tid);
    assert(pgr_pvp_combat_active() == 1);
    api->observe(PGR_PVP_OBS_SCOPE_EXIT, &npc_scope, 0, tid);
    assert(pgr_pvp_combat_active() == 0);
    assert(fake::allocated == fake::freed);

    // Managed fault latches failed and stops actions without leaking roots.
    api->observe(PGR_PVP_OBS_SCOPE_ENTER, &vs_scope, 0, tid);
    api->observe(PGR_PVP_OBS_VNEXT_UPDATE, &vui_obj, 0, tid);
    g_next_action_ms = 0;
    fake::throw_on_fast = true;
    api->tick(tid, 0);
    PgrPvpCombatSample sample{};
    assert(api->sample(&sample) == PGR_PVP_OK && sample.failed == 1);
    api->stop(tid);
    assert(pgr_pvp_combat_active() == 0);
    assert(fake::allocated == fake::freed);

    std::printf("PASS pvp_combat_test\n");
    return 0;
}
