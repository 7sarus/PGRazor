#pragma once
#include <cmath>
#include <cstdint>
#include <cstring>

struct PgrSharedMetadataOutput;

// Instant map loading: lowers MapContentHandler.fetchThrottle (SpaceTimeThrottle) intervals to
// 0 s min / 5 s max / 10 m distance while enabled (restoring the game's original values when turned
// off or stopped), and triggers an immediate map refresh when toggled on or after a >= 100 m jump.
// Setting rides transport string slot 31 ("I1|0" or "I1|1"). Unity owner thread only.
void pgr_instant_loading_tick(uint64_t tid, const PgrSharedMetadataOutput *metadata);
void pgr_instant_loading_stop(uint64_t tid);

namespace pgr_instant_loading {

inline constexpr double kMinIntervalS = 0.0;
inline constexpr double kMaxIntervalS = 5.0;
inline constexpr double kMinDistanceM = 10.0;
inline constexpr double kJumpRefreshMeters = 100.0;

struct Config {
  bool valid = false;
  bool enabled = false;
};

// "I1|0" or "I1|1"; anything else is invalid (off).
inline Config parse(const char *s, uint32_t n) {
  Config c;
  if (!s || n != 4 || std::memcmp(s, "I1|", 3) != 0 || (s[3] != '0' && s[3] != '1')) return c;
  c.valid = true;
  c.enabled = s[3] == '1';
  return c;
}

// Lowers finite throttle thresholds to `target` without raising an already faster positive limit.
// When `target <= 0`, any positive finite interval is lowered to 0. Non-finite inputs are left alone.
inline double clamp_target(double current, double target) {
  if (!std::isfinite(current) || !std::isfinite(target)) return current;
  if (target <= 0.0) return current > 0.0 ? 0.0 : current;
  return (current > target || current <= 0.0) ? target : current;
}

struct ThrottleKnob {
  bool applied = false;
  double original = 0.0;
  double ours = 0.0;

  bool apply_on(double now, double target, double &out_write) {
    if (!std::isfinite(now)) return false;
    if (applied && now == ours) return false;
    const double want = clamp_target(now, target);
    if (!std::isfinite(want) || want == now) {
      applied = false;
      return false;
    }
    original = now;
    ours = want;
    applied = true;
    out_write = want;
    return true;
  }

  bool restore_off(double now, double &out_write) {
    if (!applied) return false;
    applied = false;
    if (!std::isfinite(now) || now != ours) return false;
    out_write = original;
    return true;
  }
};

inline bool valid_coord(double lat, double lon) {
  return std::isfinite(lat) && std::isfinite(lon) && std::fabs(lat) <= 90.0 && std::fabs(lon) <= 180.0;
}

inline double distance_m(double lat1, double lon1, double lat2, double lon2) {
  if (!valid_coord(lat1, lon1) || !valid_coord(lat2, lon2)) return INFINITY;
  constexpr double kDegToRad = 3.14159265358979323846 / 180.0;
  const double a = lat1 * kDegToRad;
  const double b = lat2 * kDegToRad;
  const double dlat = (lat2 - lat1) * kDegToRad * 0.5;
  const double dlon = (lon2 - lon1) * kDegToRad * 0.5;
  const double sin_lat = std::sin(dlat);
  const double sin_lon = std::sin(dlon);
  const double h = sin_lat * sin_lat + std::cos(a) * std::cos(b) * sin_lon * sin_lon;
  return 12742000.0 * std::asin(std::sqrt(std::fmin(1.0, h)));
}

inline bool jump_exceeded(bool has_prev, double prev_lat, double prev_lon, double lat, double lon,
                          double threshold_m) {
  if (!has_prev || !std::isfinite(threshold_m) || threshold_m <= 0.0) return false;
  if (!valid_coord(prev_lat, prev_lon) || !valid_coord(lat, lon)) return false;
  return distance_m(prev_lat, prev_lon, lat, lon) >= threshold_m;
}

// Tracks pending immediate refreshes across cooldown windows and backgrounded ticks so a teleport
// inside the cooldown window fires as soon as the cooldown clears and the game is active.
struct RefreshTracker {
  bool was_enabled = false;
  bool pending = false;
  bool has_prev = false;
  double prev_lat = 0.0;
  double prev_lon = 0.0;
  uint64_t next_at = 0;

  void reset_session() {
    was_enabled = false;
    pending = false;
    has_prev = false;
    prev_lat = 0.0;
    prev_lon = 0.0;
  }

  bool poll(bool enabled, bool active, bool has_coords, double lat, double lon, uint64_t now) {
    if (!enabled) {
      reset_session();
      return false;
    }
    const bool valid = has_coords && valid_coord(lat, lon);
    const bool jumped = valid && jump_exceeded(has_prev, prev_lat, prev_lon, lat, lon, kJumpRefreshMeters);
    if (!was_enabled || jumped) pending = true;
    was_enabled = true;
    if (valid) {
      prev_lat = lat;
      prev_lon = lon;
      has_prev = true;
    }
    return active && pending && now > 0 && now >= next_at;
  }

  void record_attempt(uint64_t now, uint64_t cooldown_ms, bool done) {
    next_at = now + cooldown_ms;
    if (done) pending = false;
  }
};

}  // namespace pgr_instant_loading
