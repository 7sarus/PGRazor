#pragma once
#include <stdint.h>
#include <cstring>
#include "shared_metadata.h"

namespace pgr_battery {

// Battery usage transport frame (slot 20): "B3|<lowRes>|<fps20>|<lowQuality>|<blackScreen>|<minimalMap>"
struct Config {
  bool res = false;
  bool fps = false;
  bool quality = false;
  bool dark = false;
  bool minimal_map = false;
  bool valid = false;

  bool any() const { return res || fps || quality || dark || minimal_map; }
};

inline Config parse(const char *s, uint32_t len) {
  Config c;
  if (!s || len != 12) return c;
  if (std::memcmp(s, "B3|", 3) != 0) return c;
  if (s[4] != '|' || s[6] != '|' || s[8] != '|' || s[10] != '|') return c;
  for (int i = 3; i <= 11; i += 2) {
    if (s[i] != '0' && s[i] != '1') return c;
  }
  c.res = s[3] == '1';
  c.fps = s[5] == '1';
  c.quality = s[7] == '1';
  c.dark = s[9] == '1';
  c.minimal_map = s[11] == '1';
  c.valid = true;
  return c;
}

}  // namespace pgr_battery

// Battery usage. Transport string slot 20 carries "B3|<low resolution>|<20 fps>|<low quality>|<black
// screen>|<minimal map>" (each 0 or 1). While a setting is on, this module keeps the game's Unity graphics
// at the lower value, re-applied every few seconds because the game sets some of them itself:
//   black screen:   PGRazor's black screen covers the game, so a 0.25 render scale (frame rate kept);
//   low resolution: the URP asset's renderScale at most 0.5 (the 3D view is drawn smaller, then scaled up);
//   20 fps:         Application.targetFrameRate 20 (the game's own default is 30 on Android);
//   low quality:    no fog, HDR, opaque-texture copy, MSAA or URP shadows (zero shadow distance),
//                   QualitySettings.lodBias at most 0.5, and three of the game's own render steps skipped
//                   through validated hooks: the angled ground-shadow pass, Vista water reflections and the
//                   encounter's dense ground cover. The hooks call straight through while it is off.
//                   In encounters, the grass tufts, clovers, flowers and props' blob shadows are switched
//                   off too (they are separate objects, not part of the ground cover).
//   minimal map:    switches off GameMapTile roads, outlines, 3D buildings, water, parks, piers, extra
//                   layers and tile decorations while keeping ground, PokéStops, Gyms and spawns intact.
// The game's own value is remembered before the first change (and again whenever the game changes it)
// and put back when the setting is turned off, the config goes stale, or the module stops.
void pgr_battery_tick(uint64_t tid, const PgrSharedMetadataOutput *metadata);
void pgr_battery_stop(uint64_t tid);
