#include "battery_config.h"
#include <cassert>
#include <cstring>

using pgr_battery::Config;
using pgr_battery::parse;

int main() {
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
    assert(c.valid && !c.res && !c.fps && !c.quality && !c.dark && c.minimal_map && c.any());
  }
  // Empty, legacy B2, wrong separators, out-of-range digits, and ugly byte tails must fail closed.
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
  return 0;
}
