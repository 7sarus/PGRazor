#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

static_assert(sizeof(void *) == 8, "PvP combat native ABI requires LP64");

enum PgrPvpCombatInfo {
    PGR_PVP_API_VERSION  = 1,
    PGR_PVP_MAX_CHARGES  = 4,
    PGR_PVP_STATE_OPEN   = 2,
    PGR_PVP_STATE_CLOSED = 3
};

enum PgrPvpCombatObserve {
    PGR_PVP_OBS_SCOPE_ENTER   = 0,  // obj=VsSeekerCombatState or NpcCombatState
    PGR_PVP_OBS_SCOPE_EXIT    = 1,  // obj=scope; clears when matching live scope
    PGR_PVP_OBS_VNEXT_UPDATE  = 2,  // obj=CombatVNextGuiController
    PGR_PVP_OBS_VNEXT_CLOSE   = 3,  // obj=CombatVNextGuiController
    PGR_PVP_OBS_CHARGE        = 4,  // obj=ChargeAttackDisplayVNext
    PGR_PVP_OBS_SHIELD_PROMPT = 5,  // obj=ShieldModalGuiController, aux=show (0/1)
    PGR_PVP_OBS_SHIELD_MANUAL = 6,  // obj=ShieldModalGuiController
    PGR_PVP_OBS_SHIELD_CLOSE  = 7   // obj=ShieldModalGuiController
};

enum PgrPvpCombatStatus {
    PGR_PVP_OK                = 0,
    PGR_PVP_ERR_NULL_ARG      = 1,
    PGR_PVP_ERR_BAD_CONFIG    = 2,
    PGR_PVP_ERR_ALREADY_BOUND = 3,
    PGR_PVP_ERR_NOT_INSTALLED = 4,
    PGR_PVP_ERR_NO_CLOCK      = 5
};

struct PgrPvpCombatConfig {
    uint32_t version;             // == PGR_PVP_API_VERSION
    uint32_t size;                // == sizeof(PgrPvpCombatConfig)
    int32_t  state_open;          // GuiController open enum value (2)
    uint32_t reserved0;

    void *gchandle_new;
    void *gchandle_get_target;
    void *gchandle_free;
    void *object_get_class;
    void *object_unbox;
    void *runtime_invoke;
    void *field_get_value;

    void *m_alive;                // UnityEngine.Object.op_Implicit(Object) -> bool
    void *m_interactable;         // UnityEngine.UI.Selectable.IsInteractable() -> bool
    void *m_shield;               // ShieldModalGuiController.ShieldUiClicked() -> void
    void *vm_blocked;             // CombatVNextGuiController.get_IsInputBlocked() -> bool
    void *vm_charged;             // ChargeAttackDisplayVNext.get_IsCharged() -> bool
    void *vm_visible;             // ChargeAttackDisplayVNext.get_IsVisible() -> bool
    void *vm_charge;              // ChargeAttackDisplayVNext.ChargeAttackButtonTapped() -> void
    void *vm_fast;                // CombatVNextGestureHandler.HandleTap(TapGesture) -> void

    void *f_shields;              // ShieldModalGuiController shields remaining (int32)
    void *f_button;               // ShieldModalGuiController shield Button
    void *f_current_state;        // GuiController.currentState (int32)
    void *vf_gesture;             // CombatVNextGuiController gesture field
    void *vf_enabled;             // BattleGestureHandlerVNext enabled (bool)
    void *vf_tap;                 // BattleGestureHandlerVNext TapGesture
    void *vf_button;              // ChargeAttackDisplayVNext Button

    void *class_vsseeker;         // VsSeekerCombatState
    void *class_npc;              // NpcCombatState
    void *class_rshield;          // ShieldModalGuiController
    void *class_rvui;             // CombatVNextGuiController
    void *class_rvgest;           // CombatVNextGestureHandler
    void *class_rvcharge;         // ChargeAttackDisplayVNext
    void *class_bool;             // System.Boolean
};

struct PgrPvpCombatSample {
    uint32_t version;
    uint32_t size;
    uint32_t ready;
    uint32_t scope_active;
    uint32_t ui_active;
    uint32_t shield;
    uint32_t failed;
    uint32_t charges;
    uint32_t owned_roots;
    uint32_t active_mask;         // 0..7 when active & pvpAllowed, else 0
    uint64_t action_serial;
    uint64_t scope_serial;
};

struct PgrPvpCombatApi {
    uint32_t version;
    uint32_t size;
    int (*configure)(const PgrPvpCombatConfig *cfg);
    int (*observe)(uint32_t kind, void *obj, int32_t aux, uint64_t tid);
    int (*tick)(uint64_t tid, int stopping);
    int (*stop)(uint64_t tid);
    int (*sample)(PgrPvpCombatSample *out);
};

// Parse transport slot 33 ("P1|<0..31>") into a 5-bit PvP mask (bit 16 = counter overlay). Returns 0 on invalid input.
static inline uint32_t pgr_pvp_parse_config(const char *s, size_t len) {
    if (!s || (len != 4 && len != 5) || s[0] != 'P' || s[1] != '1' || s[2] != '|') return 0u;
    if (len == 4) {
        if (s[3] < '0' || s[3] > '9') return 0u;
        return static_cast<uint32_t>(s[3] - '0');
    }
    if (s[3] < '1' || s[3] > '3' || s[4] < '0' || s[4] > '9') return 0u;
    const uint32_t val = static_cast<uint32_t>((s[3] - '0') * 10 + (s[4] - '0'));
    return val <= 31u ? val : 0u;
}

const void *pgrazor_pvp_combat_api(uint32_t version);

// Weak helper for rocket_swap.cpp (linked into core, omitted in isolated encounter_host_test).
int pgr_pvp_combat_active() __attribute__((weak));

#ifdef __cplusplus
}
#endif
