# Internal Reference: `verbose-pac.dc.js`

- **Source file:** `/home/thomas/Downloads/verbose-pac.dc.js` (769 KB, 1,885 lines, minified esbuild output with inline CModule source blocks)
- **Target runtime:** Frida on ARM64 Android
- **Game version references:** Pokémon GO `0.441.1` (`PokemonProto` / `PokemonDisplayProto` defines) and `0.441.2` (`NpcBoss` actor ID note)
- **Entry point:** `rpc.exports = { init: IM }`

## 1. Architecture Overview

The bundle is a single-file Frida agent combining minified TypeScript/JavaScript automation modules with inline C compiled at runtime via Frida's `CModule`. Rather than routing hot loops through Frida JS↔IL2CPP bridges, it pushes four latency- or pointer-sensitive paths into C:

1. **ARM64 Fault Step-Over (`native_step_over`, lines 2–254)**
2. **Battle & Raid Event Reader (`ReadEventHit` / `ReadBattleSnapshot` / `ReadRaidSignals` / `ReadActorState` / `ReadBattleStateIds`, lines 307–710)**
3. **Battle Party Planner & Move Scorer (`PartyPlanner`, lines 740–1754)**
4. **Managed List Predicates & Selectors (`CheckIsValid` / `selectBuddyPokemonId`, lines 286–302 and 1758–1885)**

```mermaid
flowchart LR
    JS["Minified JS Modules<br/>(CommonEvents / SponsorModule)"] --> RPC["rpc.exports.init"]
    JS --> CM1["CModule: native_step_over<br/>(SIGSEGV/SIGBUS handler)"]
    JS --> CM2["CModule: Battle Reader<br/>(Single-pass event scan)"]
    JS --> CM3["CModule: PartyPlanner<br/>(19-type scoring + shield burn)"]
    JS --> CM4["CModule: List Predicates<br/>(Buddy, Egg, Favorite, Healthy)"]
    CM2 --> GM["In-process IL2CPP Objects"]
    CM3 --> GM
    CM4 --> GM
```

## 2. Embedded CModules

### 2.1 `native_step_over` (lines 2–254)
ARM64 signal handler designed to catch near-null `SIGSEGV` (11) / `SIGBUS` (7) faults inside agent-initiated calls into game code and advance `PC` by `+4`:
- **Reason codes (`1–9`):** `1` disabled, `2` wrong signal, `3` thread not entered via `native_step_over_enter(tid)`, `4` unexpected `si_code` (only `1` or `2`), `5` fault address `>= W_LIMIT`, `6` PC outside game code range, `7` instruction fetch fault, `8` instruction not decoded, `9` stepped over.
- **Decoded instruction classes (`may_step_over`):** unsigned-immediate load/store, unscaled-immediate load/store, and offset load/store pair (`LDP`/`STP`). Writeback forms are refused because skipping them would drop the base-register update.
- **Safety detail:** GP load destinations (`rt`, `rt2`, excluding `XZR=31`) are zeroed so the callee never receives a stale pointer. SIMD destinations are left untouched.
- **Dry-run logging:** supports a `W_DRY_RUN` mode that logs binary records to a caller-opened `W_LOG_FD` and forwards the signal to the previous handler (`libsigchain`).
- **Frida quirk documented in source:** the state block (`ST`) is mapped **below 4 GiB** because the CModule generated 32-bit absolute stores (measured fault at `0x540063e0` when storing to `0x7a541563e0`, while loads worked).

### 2.2 Battle & Raid Event Reader (lines 307–710)
Reads `BattleStateOutProto`, `BattleStateProto`, `RepeatedField<BattleEventProto>`, and `BattleActorProto` directly from memory to avoid per-field managed lookups on every tick:
- **`ReadBattleSnapshot`**: single reverse pass over the events list filling `turn`, `startTurn`, `endTurn`, `npcSwapTurn`, `attackTurn`/`Begin`/`End`/`VoteEnd`, `selectTurn`/`Begin`/`End`, `quitOrEnd`, `uiMode`, `attackChargeType`, `attackMoveType`, `lastOppAttackMoveType`, `lastOppAttackType`, `lastOppAttackTurn`, and `quitOrEndTurn`. Uses a generous upper bound so stuck `PendingPokemonSelect` consensus events stay visible to invasion loops.
- **`ReadRaidSignals`**: extracts `bossCharge`, `bossAbility`, and `dodgeSuccess`. Compares against a **caller-owned UTF-16 copy** of the `NpcBoss` actor ID rather than caching a managed string pointer (source notes that on `0.441.2`, caching the managed pointer matched only 1 of 4 boss charges after state rebuilds).
- **`ReadBattleStateIds`**: replaces two managed field lookups per update (`BattleStateProto` and local actor `CurrentActorId`).
- **`ReadActorState`**: reads actor state tuple into `int64_t[2]`.
- Struct layouts are exported via `Define_BattleSnapshot*_Offset`, `Define_RaidSignals*_Offset`, `Define_ActorStateRead*_Offset`, and `Define_EventHitProgress_Offset`.

### 2.3 `PartyPlanner` (lines 740–1754)
In-process C team selector for Rocket/Leader/Raid lineups:
- **Writable state workaround:** Frida compiles CModule static data read-only, so all mutable buffers live in a `Memory.alloc` block passed via `g_state` (guarded by a compile-time size check).
- **Direct lookup tables:** 19×19 type effectiveness matrix (`TYPE_COUNT = 19`) and direct move-ID index table (`MOVE_LOOKUP_SIZE = 1024`).
- **Two-pass species resolution:** streams the bag once to collect one representative per unique species, asks JS to query the game master (`SetSpeciesInfo` / `SetMoveTypes`), then runs candidate scoring and `PickBestCombo`.
- **Scoring model:** expected clear speed using real move damage, STAB, dual-type effectiveness, faint penalty (`PARTY_TTL_REF`, `PARTY_FAINT_PENALTY`), charge-move minigame wall time (`PARTY_CHARGE_MINIGAME_MS`), and optional **distinct-species constraint** (`PARTY_DISTINCT_SPECIES`). Leader mode adds **shield-burn credit** (`PARTY_SHIELD_COUNT`, `PARTY_SHIELD_REF_SECONDS`, min/max factor) and mild CP fragility weighting (`PARTY_LEADER_CP_*`).
- **Fainted handling:** keeps fainted Pokémon eligible (ranked slightly lower via `PARTY_FAINTED_RANK_FACTOR`) because the party heals before battle; excluding them would prevent top counters from ever being picked and healed.
- **Diagnostics:** exports `GetDebugScored`, `GetDebugNoSpecies`, `GetDebugNoFast`, `GetDebugReplaced`, `GetDebugDropped`, and per-slot top-candidate getters (`GetSlotTop*`).

### 2.4 Inline Collection Predicates (lines 286–302, 1758–1885)
Tiny CModule delegates injected into generic `IEnumerable`/list filters to scan Pokémon and buddy collections without JS callback overhead:
- **Buddy history day-bucket filter** (`OFF_BUDDYHISTORY_LASTSETTIMESTAMPMS = 0x60`, `OFF_BUDDYHISTORY_POKEMONID = 0x10`)
- **Egg filter** (`OFF_POKEMON_ISEGG = 0x50`)
- **Favorite filter** (`OFF_POKEMON_FAVORITE = 0xB0`)
- **Healthy/battle-eligible filter** (skips eggs, bad Pokémon, gym-deployed `0x40`, station-deployed `0x1D0`, blacklist IDs, and optionally fainted/injured using stamina `0x30` / maxStamina `0x34`)

## 3. Hardcoded `PokemonProto` Offsets Noted (`0.441.1`)

| Define | Offset | Field |
| :--- | :--- | :--- |
| `OFF_POKEMON_ID` | `0x20` | Instance ID |
| `OFF_POKEMON_POKEMONID` | `0x28` | Species dex ID |
| `OFF_POKEMON_CP` | `0x2C` | CP |
| `OFF_POKEMON_STAMINA` | `0x30` | Current HP |
| `OFF_POKEMON_MAXSTAMINA` | `0x34` | Max HP |
| `OFF_POKEMON_MOVE1` | `0x38` | Fast move |
| `OFF_POKEMON_MOVE2` | `0x3C` | Charged move 1 |
| `OFF_POKEMON_DEPLOYEDFORTID` | `0x40` | Gym deployed fort ID |
| `OFF_POKEMON_ISEGG` | `0x50` | `isEgg` |
| `OFF_POKEMON_IVATK` | `0x70` | Attack IV |
| `OFF_POKEMON_IVDEF` | `0x74` | Defense IV |
| `OFF_POKEMON_CPM` | `0x7C` | CP multiplier |
| `OFF_POKEMON_FAVORITE` | `0xB0` | `favorite` |
| `OFF_POKEMON_DISPLAY` | `0xD8` | `PokemonDisplayProto` |
| `OFF_POKEMON_ISBAD` | `0xE0` | `isBad` |
| `OFF_POKEMON_MOVE3` | `0x114` | Charged move 2 |
| `OFF_POKEMON_DEPLOYEDSTATIONID` | `0x1D0` | Station deployed ID |
| `OFF_POKEMONDISPLAY_FORM` | `0x1C` | Form enum (`PokemonDisplayProto`) |

*Unverified against PGRazor's `pgrazor/native/schema/game/0.441.2.json` — treat as reference only and always validate against `current.json`.*

## 4. JS Automation & Event Surface

- **Internal events:** `CommonEvents.{configReadyForCallback, enableFarmPokeBall, enableFarmPokemon, il2cppCallbackReady}`, `SponsorModule.{enterWorldMap, playerHashIdReady, sponsorError, sponsorSuccess}`
- **Major subsystems touched (254 `Niantic.Holoholo.*` / `UnityEngine.*` references):** encounters & throws (`EncounterGuiController`, `PokeballThrow`, `UseItemForEncounter`, `ResearchEncounter`, `IncidentEncounter`), stops/farming (`MapPokestop`, `GatherNearbyPokestops`, `TroyDisk`), combat (`InvasionCombatState`, `CombatChallengeMapPromptGui`, `NpcTrainerInterstitialGui`), buddy (`BuddyPokemonService`, `BuddyHistoryService`, `IBuddyRpcService`), gifting/friends (`IGiftingService`, `IGiftingRpcService`, `IFriendsRpcService`, `IStickerService`), quests/passes (`IQuestService`, `IQuestStampCardService`, `QuestRpcService`, `ClaimEventPassRewards`), eggs/incubators (`EggHatchService`, `IIncubatorService`), inventory/evolution (`ItemBagImpl`, `PokemonBagImpl`, `EvolvePokemon`, `megaEvolvePokemon`), cutscenes (`PokemonCutsceneService`, `PlayEvolveCutscene`, `PlayMegaEvolveCutscene`, `PlayPurifyCutscene`), location/speed (`NativeLocationProvider`, `SpeedService`, `SpeedLimitGpsClassifier`), non-combat/adventure effects (`UseNonCombatMove`).
- **Keyword density (rough module footprint):** buddy (376), gift (278), quest (250), location (238), egg (100), evolve (79), transfer (78), hatch (66), heal (62), invasion (55), walk (34), shield (33), shiny (26), incense (23), grunt (22), dodge (7), minigame (5), cutscene (5).

## 5. Takeaways for PGRazor

- **Already stronger in PGRazor:** PGRazor runs compiled native C++ (`libpgrazor-core.so`) with explicit signature/RVA validation (`debug_get_method_info`) and GC-handle pinning rather than Frida CModules, so we do **not** need Frida's below-4 GiB state hack, read-only CModule `g_state` workaround, or a `SIGSEGV` step-over handler.
- **Directly useful ideas to consider:**
  1. **Copy `NpcBoss` actor ID to UTF-16** before matching boss charge/ability events in raids so state rebuilds never break pointer identity.
  2. **Single-pass reverse scan (`ReadBattleSnapshot`)** across `RepeatedField<BattleEventProto>` instead of repeated per-signal walks.
  3. **Fainted-but-eligible team scoring** (`PARTY_FAINTED_RANK_FACTOR`) in `smart_battle.cpp`: line 315 currently skips `hp <= 0`, so fainted top counters stay excluded and unhealed (only safe to allow when Smart Healing with revives is enabled).
  4. **Shield-burn credit & distinct-species scoring** for Team Leader / Rocket team planning, plus explicit `GetDebug*` counters for why candidates were dropped.

## 6. Caveats

- Minified single-bundle artifact with no source repo, commit hash, or test suite attached; JS-side timing/retry details were not fully deobfuscated.
- Offset defines are labeled `0.441.1` / `0.441.2` and must be cross-checked against PGRazor's `0.441.2.json` schema before any use.
