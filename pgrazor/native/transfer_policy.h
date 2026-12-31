#pragma once
#include <cstdint>
#include <cstdio>
#include <cstring>

// Same order as the Always keep checkboxes in SettingsPanel.
constexpr int32_t PGR_TRANSFER_KEEP_HATCHED = 1 << 14;
constexpr int32_t PGR_TRANSFER_KEEP_GBL = 1 << 15;
constexpr int32_t PGR_TRANSFER_PROTECT_MASK = (PGR_TRANSFER_KEEP_GBL << 1) - 1;

struct PgrTransferInput {
    uint32_t version, size;
    int32_t attack, defense, stamina, species;
    // keep_iv: 0 keeps the original 90% cutoff (callers that predate the setting); otherwise
    // PGR_TRANSFER_KEEP_IV_SET | percent (0..100) keeps every Pokemon at or above that IV percent.
    // Bits 16..21 carry the keep-level setting (0 off, 1..50), which pgr_level_keep checks after decide.
    // Bit 9 (PGR_TRANSFER_KEEP_CUSTOM_SET) adds an x/x/x custom IV pattern packed in bits 10..15 and 22..28.
    uint32_t protect, known, flags, keep_all, keep_count, keep_iv;
    const int32_t *keep_ids;
};
struct PgrTransferApi {
    uint32_t version, size;
    int (*decide)(const PgrTransferInput *);
};
const void *pgrazor_transfer_policy_api(uint32_t version);

enum : uint32_t {
    PGR_TRANSFER_KEEP_IV_SET = 0x100u,
    PGR_TRANSFER_KEEP_IV_DEFAULT = 90u,
    PGR_TRANSFER_KEEP_CUSTOM_SET = 0x200u,
    PGR_TRANSFER_KEEP_CUSTOM_MAX = 4912u // 17*17*17 - 1 (each slot 0..15 or 16 = wildcard x)
};

// A decimal number in s[from, to) without leading zeros, at most max; -1 otherwise.
inline int pgr_transfer_number(const char *s, uint32_t from, uint32_t to, int max) {
    if (to <= from || to - from > 3 || (to - from > 1 && s[from] == '0')) return -1;
    int value = 0;
    for (uint32_t i = from; i < to; ++i) {
        if (s[i] < '0' || s[i] > '9') return -1;
        value = value * 10 + (s[i] - '0');
    }
    return value <= max ? value : -1;
}
// Parses "<a/d/s>" in s[from, to) where each slot is 0..15 or x/X (16); returns packed code or -1.
inline int pgr_transfer_custom_iv_parse(const char *s, uint32_t from, uint32_t to) {
    uint32_t slashes[2]{};
    int count = 0;
    for (uint32_t i = from; i < to; ++i) {
        if (s[i] == '/') {
            if (count >= 2) return -1;
            slashes[count++] = i;
        }
    }
    if (count != 2) return -1;
    const uint32_t starts[3] = {from, slashes[0] + 1, slashes[1] + 1};
    const uint32_t ends[3] = {slashes[0], slashes[1], to};
    int vals[3]{};
    for (int i = 0; i < 3; ++i) {
        if (ends[i] == starts[i] + 1 && (s[starts[i]] == 'x' || s[starts[i]] == 'X')) vals[i] = 16;
        else vals[i] = pgr_transfer_number(s, starts[i], ends[i], 15);
        if (vals[i] < 0) return -1;
    }
    return vals[0] * 289 + vals[1] * 17 + vals[2];
}
// Transport string slot 25 -> keep_iv: "K1|<percent>", "K2|<percent>|<level>", or
// "K3|<percent>|<level>|<a/d/s>". Anything else returns 0 (the original 90% cutoff).
inline uint32_t pgr_transfer_keep_iv_parse(const char *s, uint32_t n) {
    if (!s || n < 4 || n > 24 || s[0] != 'K' || s[2] != '|') return 0;
    if (s[1] == '1') {
        const int percent = pgr_transfer_number(s, 3, n, 100);
        return percent < 0 ? 0 : PGR_TRANSFER_KEEP_IV_SET | uint32_t(percent);
    }
    if (s[1] == '2') {
        uint32_t bar = 3;
        while (bar < n && s[bar] != '|') ++bar;
        const int percent = pgr_transfer_number(s, 3, bar, 100);
        const int level = bar < n ? pgr_transfer_number(s, bar + 1, n, 50) : -1;
        if (percent < 0 || level < 0) return 0;
        return PGR_TRANSFER_KEEP_IV_SET | uint32_t(percent) | (uint32_t(level) << 16);
    }
    if (s[1] != '3') return 0;
    uint32_t bar1 = 3;
    while (bar1 < n && s[bar1] != '|') ++bar1;
    uint32_t bar2 = bar1 < n ? bar1 + 1 : n;
    while (bar2 < n && s[bar2] != '|') ++bar2;
    const int percent = pgr_transfer_number(s, 3, bar1, 100);
    const int level = bar1 < bar2 ? pgr_transfer_number(s, bar1 + 1, bar2, 50) : -1;
    const int code = bar2 < n ? pgr_transfer_custom_iv_parse(s, bar2 + 1, n) : -1;
    if (percent < 0 || level < 0 || code < 0) return 0;
    return PGR_TRANSFER_KEEP_IV_SET | PGR_TRANSFER_KEEP_CUSTOM_SET | uint32_t(percent) |
           (uint32_t(level) << 16) | ((uint32_t(code) & 0x3fu) << 10) | ((uint32_t(code) >> 6) << 22);
}
// The percent a keep_iv value stands for, or -1 when it is malformed.
inline int pgr_transfer_keep_iv_percent(uint32_t keep_iv) {
    if (keep_iv == 0) return int(PGR_TRANSFER_KEEP_IV_DEFAULT);
    if ((keep_iv & 0xe0000000u) || !(keep_iv & PGR_TRANSFER_KEEP_IV_SET) || (keep_iv & 0xffu) > 100 ||
        ((keep_iv >> 16) & 0x3fu) > 50) return -1;
    if (keep_iv & PGR_TRANSFER_KEEP_CUSTOM_SET) {
        const uint32_t code = ((keep_iv >> 10) & 0x3fu) | (((keep_iv >> 22) & 0x7fu) << 6);
        if (code > PGR_TRANSFER_KEEP_CUSTOM_MAX) return -1;
    } else if (keep_iv & 0x1fc0fc00u) {
        return -1;
    }
    return int(keep_iv & 0xffu);
}
// The keep-level a keep_iv value carries: 1..50 keeps every Pokemon at or above that level; 0 is off.
inline int pgr_transfer_keep_level(uint32_t keep_iv) {
    return pgr_transfer_keep_iv_percent(keep_iv) < 0 ? 0 : int((keep_iv >> 16) & 0x3fu);
}
// Whether a Pokemon's IVs match the custom x/x/x rule in keep_iv.
inline bool pgr_transfer_keep_custom_matches(uint32_t keep_iv, int attack, int defense, int stamina) {
    if (pgr_transfer_keep_iv_percent(keep_iv) < 0 || !(keep_iv & PGR_TRANSFER_KEEP_CUSTOM_SET)) return false;
    if (attack < 0 || attack > 15 || defense < 0 || defense > 15 || stamina < 0 || stamina > 15) return false;
    const uint32_t code = ((keep_iv >> 10) & 0x3fu) | (((keep_iv >> 22) & 0x7fu) << 6);
    const int a = int(code / 289u), d = int((code / 17u) % 17u), s = int(code % 17u);
    return (a == 16 || a == attack) && (d == 16 || d == defense) && (s == 16 || s == stamina);
}
// Formats the custom x/x/x pattern into buf (e.g. "0/15/15" or "x/15/x"); false when unset/invalid.
inline bool pgr_transfer_keep_custom_format(uint32_t keep_iv, char *buf, uint32_t capacity) {
    if (!buf || !capacity || pgr_transfer_keep_iv_percent(keep_iv) < 0 || !(keep_iv & PGR_TRANSFER_KEEP_CUSTOM_SET))
        return false;
    const uint32_t code = ((keep_iv >> 10) & 0x3fu) | (((keep_iv >> 22) & 0x7fu) << 6);
    const int v[3] = {int(code / 289u), int((code / 17u) % 17u), int(code % 17u)};
    char p[3][4]{};
    for (int i = 0; i < 3; ++i) {
        if (v[i] == 16) std::snprintf(p[i], sizeof(p[i]), "x");
        else std::snprintf(p[i], sizeof(p[i]), "%d", v[i]);
    }
    std::snprintf(buf, capacity, "%s/%s/%s", p[0], p[1], p[2]);
    return true;
}
