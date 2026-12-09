#pragma once
#include <cstdint>
#include <cstring>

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
