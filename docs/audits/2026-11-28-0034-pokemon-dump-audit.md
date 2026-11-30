# Code Audit — `feature/pokemon-dump`

- **Timestamp:** `2026-11-28T00:34:00+05:30`
- **Branch:** `feature/pokemon-dump` (19 files changed vs `main`)

**What this feature does:** `feature/pokemon-dump` adds a one-shot export of every owned Pokémon to JSON and PvPoke CSV files. The native side reads the live bag on the game thread and streams bounded JSON chunks over the runtime transport (`slot 28`, `FRAME_VERSION = 26`); the Java side reassembles them and writes the files to `Downloads/PGRazor/` via `MediaStore`.

**Assumed load:** One user on one device, one export at a time. The game can hold up to 30,000 Pokémon. The export runs in a single tick burst (native) plus a few transport events (Java).

---

## Must fix

### 1. C++ JSON encoder silently drops control characters ([pokemon_dump.cpp](../../pgrazor/native/pokemon_dump.cpp))

- **Status:** Fixed in `pgr_pokemon_dump_json_string` ([pokemon_dump.h](../../pgrazor/native/pokemon_dump.h)).
- **What this is:** The C++ JSON string encoder previously skipped any byte below `0x20` (`if(c>=32) out+=char(c)`).
- **Problem:** A Pokémon nickname containing a tab, newline, or other control character produced different JSON than the Java side, which escapes them as `\u00xx` ([PokemonDump.java](../../pgrazor/src/dev/pgrazor/PokemonDump.java#L78)). The JSON spec requires control characters to be escaped, not dropped.
- **Fix:** Escape control characters instead of dropping them:
  ```cpp
  for (unsigned char c : s) {
    if (c == '"' || c == '\\') { out += '\\'; out += char(c); }
    else if (c < 32) { char buf[8]; std::snprintf(buf, sizeof(buf), "\\u%04x", c); out += buf; }
    else out += char(c);
  }
  ```
- **If skipped:** Nicknames with control chars silently lose those characters in the exported JSON.

---

## Should fix

### 2. `string()` hard-crashes on strings longer than 512 chars ([pokemon_dump.cpp](../../pgrazor/native/pokemon_dump.cpp#L71))

- **What this is:** The IL2CPP string reader requires `n >= 0 && n <= 512` and throws `Failure` if violated.
- **Problem:** Pokémon nicknames are capped at 12 characters by the game, and move names are well under 50, so 512 is safe today. If a future caller reads a longer string, it aborts the dump with an error toast.
- **Fix:** Raise the limit to 4096 or truncate/return empty on overflow instead of throwing.
- **If skipped:** No risk for current callers; risk appears if `string()` is reused for longer fields.

### 3. No native test for `level_half()` or `parse_token()` ([pokemon_dump_test.cpp](../../pgrazor/native/pokemon_dump_test.cpp))

- **What this is:** The C++ test file covers `pgr_format_pokemon_move_name`, `pgr_build_pokemon_dump_chunks`, and `pgr_pokemon_dump_json_string`, but not `level_half()` or `parse_token()`.
- **Problem:** `level_half()` uses floating-point tolerance matching and `parse_token()` parses transport commands; both are pure functions testable without IL2CPP.
- **Fix:** Expose and add assert-based tests for `level_half()` and `parse_token()` in `pokemon_dump_test.cpp`.
- **If skipped:** Regressions in token parsing or level matching are only caught during on-device testing.

### 4. Hardcoded IL2CPP array element offset `0x20 + i*8` ([pokemon_dump.cpp](../../pgrazor/native/pokemon_dump.cpp#L100))

- **What this is:** Array elements are read at a fixed byte offset: `0x20` for data start, `8` bytes per element (`arm64` pointer size).
- **Problem:** Matches standard `arm64` IL2CPP layout and the rest of PGRazor, but would read invalid pointers if a future Unity/IL2CPP update changes the array header size.
- **Fix:** Document the `0x20` offset assumption in a comment (or share an array-reader helper across native modules).
- **If skipped:** A future IL2CPP array layout change breaks array reads silently across the codebase.

---

## Nice to have

### 5. `PokemonDumpSettings.publish()` re-reads species names on every chunk ([PokemonDumpSettings.java](../../pgrazor/src/dev/pgrazor/PokemonDumpSettings.java#L89))

- **What this is:** `PokemonSpeciesDialog.readNames(app)` is called once per incoming transport chunk.
- **Problem:** For large bags split across many `192 KiB` chunks, the same species JSON asset is parsed repeatedly.
- **Fix:** Read species names once on the first chunk or in `request()` and reuse the cached `JSONObject` across chunks.
- **If skipped:** Minor redundant I/O per export with no user-visible impact.

---

**Verdict:** Finding 1 (control-character escaping in C++ JSON output) is fixed; remaining items are defensive hardening.

**Code scope:** No dead code, unused dependencies, or unnecessary abstractions in the changed files.

**Not checked:** Code outside the 19 changed files; live on-device run after this edit; `PokemonSpeciesDialog.readNames()` internals.
