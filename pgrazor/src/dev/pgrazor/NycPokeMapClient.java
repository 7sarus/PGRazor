package dev.pgrazor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Minimal, rate-limited HTTPS client and pure JSON parsers for NYCPokeMap ({@code nycpokemap.com}).
 *
 * <p>Covers both NYC Nearby enrichment ({@code query2.php?bounds=...}, active only when coordinates are
 * inside NYC) and user-triggered Feeds searches (Pokémon via {@code query2.php} and Raids via
 * {@code raids.php}). Shares one global rate limiter so combined Nearby + Feeds usage strictly honours
 * at least the site's own 30 s Pokémon cadence (60 s for city-wide raids), drops expired/malformed rows,
 * and backs off on HTTP 429/403 without any anti-bot bypass. Zero Android dependencies so it tests offline.
 */
final class NycPokeMapClient {
    static final String NAME = "NYCPokeMap";
    private static final String BASE_URL = "https://nycpokemap.com";
    private static final String REFERER = "https://nycpokemap.com/";
    private static final String USER_AGENT = "PGRazor/0.1 (+https://github.com/jpitty03/PGRazor)";

    /** Generous bounding box covering the five NYC boroughs + immediate waterfront. */
    static final double NYC_MIN_LAT = 40.45, NYC_MAX_LAT = 41.00;
    static final double NYC_MIN_LON = -74.35, NYC_MAX_LON = -73.55;

    static final double NEARBY_MAX_RADIUS_KM = 2.0;
    static final double MAX_SEARCH_RADIUS_KM = 25.0;
    /** Max local radius allowed when querying all species via bounds without species/IV/bulk filters. */
    static final double MAX_UNFILTERED_BOUNDS_KM = 3.0;

    static final long MIN_REQUEST_GAP_MS = 30_000L;
    static final long MIN_RAIDS_GAP_MS = 60_000L;
    static final long MIN_CROSS_ENDPOINT_GAP_MS = 5_000L;
    static final long MAX_BACKOFF_MS = 300_000L;
    static final long MAX_EXPIRY_AHEAD_MS = 2 * 60 * 60 * 1000L;
    static final long MAX_RAID_AHEAD_MS = 4 * 60 * 60 * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 10_000, READ_TIMEOUT_MS = 15_000;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int FEED_REFRESH_SECONDS = 30;

    enum Endpoint { POKEMON, RAIDS }

    /** Raised on validation, cooldown, network or parse failures with a user-safe message. */
    static final class RequestException extends Exception {
        final int status;
        final long retryAfterMs;
        RequestException(String message, int status, long retryAfterMs) {
            super(message);
            this.status = status;
            this.retryAfterMs = retryAfterMs;
        }
    }

    /**
     * Thread-safe backoff state shared across Nearby and Feeds callers so a 429/403 backs off everything
     * together, while separate {@link RateLimiter}s keep Nearby polls from starving manual Feeds searches.
     */
    static final class BackoffState {
        private long lastGlobalMs, backoffUntilMs;
        private int consecutiveErrors;

        synchronized long floorUntilMs() {
            return Math.max(backoffUntilMs, lastGlobalMs > 0 ? lastGlobalMs + 2_000L : 0L);
        }
        synchronized boolean isBackedOff(long nowMs) { return backoffUntilMs > nowMs; }
        synchronized void markRequest(long nowMs) { lastGlobalMs = nowMs; }
        synchronized void recordSuccess() { consecutiveErrors = 0; }
        synchronized long recordFailure(int status, long retryAfterMs, long nowMs) {
            consecutiveErrors++;
            long exp = MIN_REQUEST_GAP_MS;
            for (int i = 1; i < consecutiveErrors && exp < MAX_BACKOFF_MS; i++) exp = Math.min(MAX_BACKOFF_MS, exp * 2);
            long minWait = (status == 429 || status == 403 || status == 503) ? Math.max(exp, retryAfterMs) : Math.max(MIN_CROSS_ENDPOINT_GAP_MS, retryAfterMs);
            long wait = Math.min(3_600_000L, Math.max(0L, minWait));
            backoffUntilMs = Math.max(backoffUntilMs, nowMs + wait);
            return wait;
        }
    }

    /** Thread-safe per-caller cooldown + cross-endpoint spacing backed by shared {@link BackoffState}. */
    static final class RateLimiter {
        private final BackoffState backoff;
        private long lastAnyMs, lastPokemonMs, lastRaidsMs;

        RateLimiter() { this(new BackoffState()); }
        RateLimiter(BackoffState backoff) { this.backoff = backoff; }

        synchronized long remainingWaitMs(Endpoint kind, long nowMs) {
            long until = Math.max(backoff.floorUntilMs(), lastAnyMs > 0 ? lastAnyMs + MIN_CROSS_ENDPOINT_GAP_MS : 0);
            if (kind == Endpoint.POKEMON && lastPokemonMs > 0)
                until = Math.max(until, lastPokemonMs + MIN_REQUEST_GAP_MS);
            if (kind == Endpoint.RAIDS && lastRaidsMs > 0)
                until = Math.max(until, lastRaidsMs + MIN_RAIDS_GAP_MS);
            return Math.max(0L, until - nowMs);
        }

        /** Reserves a request slot if allowed, else returns the positive wait time in ms. */
        synchronized long tryAcquire(Endpoint kind, long nowMs) {
            long wait = remainingWaitMs(kind, nowMs);
            if (wait > 0) return wait;
            lastAnyMs = nowMs;
            if (kind == Endpoint.POKEMON) lastPokemonMs = nowMs;
            else lastRaidsMs = nowMs;
            backoff.markRequest(nowMs);
            return 0L;
        }

        void recordSuccess() { backoff.recordSuccess(); }
        long recordFailure(int status, long retryAfterMs, long nowMs) { return backoff.recordFailure(status, retryAfterMs, nowMs); }
        boolean isServerBackedOff(long nowMs) { return backoff.isBackedOff(nowMs); }
    }

    static final BackoffState SHARED_BACKOFF = new BackoffState();
    static final RateLimiter NEARBY_LIMITER = new RateLimiter(SHARED_BACKOFF);
    static final RateLimiter FEED_LIMITER = new RateLimiter(SHARED_BACKOFF);

    private final Object lock = new Object();
    private HttpURLConnection connection;
    private long epoch;

    void cancel() {
        HttpURLConnection current;
        synchronized (lock) { epoch++; current = connection; }
        if (current != null) { try { current.disconnect(); } catch (Exception ignored) {} }
    }

    static long monotonicMs() { return System.nanoTime() / 1_000_000L; }

    /** True only when (lat, lon) is finite and within NYC coverage bounds. */
    static boolean inNyc(double lat, double lon) {
        return NearbyData.validPosition(lat, lon)
            && lat >= NYC_MIN_LAT && lat <= NYC_MAX_LAT
            && lon >= NYC_MIN_LON && lon <= NYC_MAX_LON;
    }

    /** Clamps bounding box [west, east, south, north] around (lat, lon) within NYC limits. */
    static String boundsParam(double lat, double lon, double radiusKm) {
        double r = Math.max(0.1, Math.min(MAX_SEARCH_RADIUS_KM, radiusKm));
        double dLat = r / 111.0;
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
        double dLon = r / (111.0 * cosLat);
        double south = Math.max(NYC_MIN_LAT, lat - dLat), north = Math.min(NYC_MAX_LAT, lat + dLat);
        double west = Math.max(NYC_MIN_LON, lon - dLon), east = Math.min(NYC_MAX_LON, lon + dLon);
        return String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", west, east, south, north);
    }

    static String nearbyUrl(double lat, double lon, double radiusKm, long nowUnixMs) {
        double r = Math.max(0.2, Math.min(NEARBY_MAX_RADIUS_KM, radiusKm));
        return BASE_URL + "/query2.php?bounds=" + boundsParam(lat, lon, r) + "&since=0&time=" + Math.max(0L, nowUnixMs);
    }

    static String raidsUrl(long nowUnixMs) {
        return BASE_URL + "/raids.php?time=" + Math.max(0L, nowUnixMs);
    }

    /** Validation message preventing overly broad city-wide unfiltered queries, or null when safe. */
    static String missingSearchRequirement(PogoFeedFilters f, double lat, double lon, double radiusKm) {
        if (f == null) return "Invalid filters.";
        boolean local = radiusKm > 0 && Double.isFinite(radiusKm);
        if (local && !inNyc(lat, lon))
            return "Current location is outside NYC. Tap All NYC or move into NYC.";
        boolean hasSpecies = PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode()) && !f.getSpeciesList().isEmpty();
        boolean hasBulk = f.hasBulkTargets();
        boolean isHundo = (!f.hasExactIv() && f.getMinIv() >= 100) || "15/15/15".equals(f.getExactIv());
        if (local && !hasSpecies && !hasBulk && !isHundo && radiusKm > MAX_UNFILTERED_BOUNDS_KM)
            return "Pick species, set 100% IV, paste Bulk CSV, or use \u2264 3 km radius.";
        if (!local && !hasSpecies && !hasBulk && !isHundo)
            return "For All NYC, pick species, paste Bulk CSV, set 100% IV, or set \u2264 3 km radius in NYC.";
        return null;
    }

    /** Builds one consolidated {@code query2.php} URL covering species/bulk/IV/level/bounds filters. */
    static String searchUrl(double lat, double lon, double radiusKm, PogoFeedFilters f, long nowUnixMs) {
        Set<Integer> mons = new LinkedHashSet<>();
        if (f.hasBulkTargets()) {
            for (PogoFeedFilters.BulkTarget t : f.getBulkTargets()) mons.add(t.speciesId);
        } else if (PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode())) {
            mons.addAll(f.getSpeciesList());
        }
        StringBuilder url = new StringBuilder(BASE_URL).append("/query2.php?mons=");
        boolean first = true;
        for (int id : mons) {
            if (!first) url.append(',');
            url.append(id);
            first = false;
        }
        int serverMinIv = serverMinIv(f);
        boolean alwaysHundoOnly = serverMinIv >= 100 && mons.isEmpty();
        // query2.php ignores mons= and minIV= whenever bounds= is present (dumping the whole box);
        // only send bounds= for local unfiltered scans; alwaysHundo=1/mons= let parseFeedPokemon filter radius.
        if (mons.isEmpty() && !alwaysHundoOnly && radiusKm > 0 && Double.isFinite(radiusKm) && inNyc(lat, lon)) {
            url.append("&bounds=").append(boundsParam(lat, lon, Math.min(radiusKm, MAX_SEARCH_RADIUS_KM)));
        }
        if (serverMinIv > 0) url.append("&minIV=").append(serverMinIv);
        if (f.getMinLevel() > 0) url.append("&minLevel=").append(f.getMinLevel());
        if (alwaysHundoOnly) url.append("&alwaysHundo=1");
        url.append("&since=0&time=").append(Math.max(0L, nowUnixMs));
        return url.toString();
    }

    /** Lowest integer IV% needed so bulk targets (including wildcards like x/15/15) aren't dropped server-side. */
    static int serverMinIv(PogoFeedFilters f) {
        if (f.hasBulkTargets()) {
            int lowest = 100;
            for (PogoFeedFilters.BulkTarget t : f.getBulkTargets()) {
                int[] p = ShundoPacing.parseExactIv(t.exactIv);
                if (p == null) return 0;
                int minSum = (p[0] >= 0 ? p[0] : 0) + (p[1] >= 0 ? p[1] : 0) + (p[2] >= 0 ? p[2] : 0);
                lowest = Math.min(lowest, (minSum * 100) / 45);
            }
            return Math.max(0, lowest);
        }
        if (f.hasExactIv()) {
            int[] p = ShundoPacing.parseExactIv(f.getExactIv());
            if (p != null) {
                int minSum = (p[0] >= 0 ? p[0] : 0) + (p[1] >= 0 ? p[1] : 0) + (p[2] >= 0 ? p[2] : 0);
                return Math.max(0, (minSum * 100) / 45);
            }
        }
        return Math.max(0, f.getMinIv());
    }

    // ------------------------------------------------------------------ HTTP transport

    private String getRespectful(RateLimiter limiter, Endpoint kind, String address) throws RequestException {
        long nowMono = monotonicMs();
        long wait = limiter.tryAcquire(kind, nowMono);
        if (wait > 0) {
            long sec = (wait + 999L) / 1000L;
            boolean serverBackoff = limiter.isServerBackedOff(nowMono);
            throw new RequestException("NYCPokeMap cooling down (" + sec + "s)", serverBackoff ? 429 : 0, wait);
        }
        long mine;
        synchronized (lock) { mine = epoch; }
        HttpURLConnection http;
        try { http = (HttpURLConnection) new URL(address).openConnection(); }
        catch (IOException e) { throw new RequestException("Could not reach NYCPokeMap", 0, 0); }
        synchronized (lock) {
            if (mine != epoch) throw new RequestException("Cancelled", 0, 0);
            connection = http;
        }
        try {
            http.setConnectTimeout(CONNECT_TIMEOUT_MS);
            http.setReadTimeout(READ_TIMEOUT_MS);
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setRequestProperty("Accept", "application/json");
            http.setRequestProperty("Referer", REFERER);
            http.setRequestProperty("User-Agent", USER_AGENT);
            int code = http.getResponseCode();
            if (code == 429) {
                long retry = Math.max(MIN_REQUEST_GAP_MS, IflowNearbyClient.retryAfterMs(http.getHeaderField("Retry-After")));
                long backoff = limiter.recordFailure(429, retry, monotonicMs());
                throw new RequestException("NYCPokeMap asked to slow down", 429, backoff);
            }
            if (code == 401 || code == 403) {
                long backoff = limiter.recordFailure(code, MIN_REQUEST_GAP_MS, monotonicMs());
                throw new RequestException("NYCPokeMap refused the request (HTTP " + code + ")", code, backoff);
            }
            if (code != 200) {
                long backoff = limiter.recordFailure(code, 0, monotonicMs());
                throw new RequestException("NYCPokeMap is unavailable (HTTP " + code + ")", code, backoff);
            }
            byte[] bytes;
            try (InputStream in = http.getInputStream()) { bytes = readBounded(in); }
            synchronized (lock) { if (mine != epoch) throw new RequestException("Cancelled", 0, 0); }
            limiter.recordSuccess();
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (SocketTimeoutException e) {
            limiter.recordFailure(0, 0, monotonicMs());
            throw new RequestException("NYCPokeMap timed out", 0, 0);
        } catch (IOException e) {
            synchronized (lock) { if (mine != epoch) throw new RequestException("Cancelled", 0, 0); }
            limiter.recordFailure(0, 0, monotonicMs());
            throw new RequestException("Could not reach NYCPokeMap", 0, 0);
        } finally {
            try { http.disconnect(); } catch (Exception ignored) {}
            synchronized (lock) { if (connection == http) connection = null; }
        }
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + n > MAX_RESPONSE_BYTES) throw new IOException("Response too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ Network entry points

    PogoFeedData.Snapshot fetchPokemon(double lat, double lon, double radiusKm, PogoFeedFilters filters,
                                        JSONObject speciesNames) throws RequestException {
        String missing = missingSearchRequirement(filters, lat, lon, radiusKm);
        if (missing != null) throw new RequestException(missing, 0, 0);
        long now = System.currentTimeMillis();
        String body = getRespectful(FEED_LIMITER, Endpoint.POKEMON, searchUrl(lat, lon, radiusKm, filters, now));
        return parseFeedPokemon(body, filters, lat, lon, radiusKm, now, speciesNames);
    }

    PogoFeedData.Snapshot fetchRaids(double lat, double lon, double radiusKm, JSONObject spec,
                                      JSONObject speciesNames) throws RequestException {
        if (radiusKm > 0 && Double.isFinite(radiusKm) && !inNyc(lat, lon))
            throw new RequestException("Current location is outside NYC. Tap All NYC or move into NYC.", 0, 0);
        long now = System.currentTimeMillis();
        String body = getRespectful(FEED_LIMITER, Endpoint.RAIDS, raidsUrl(now));
        return parseFeedRaids(body, spec, lat, lon, radiusKm, now, speciesNames);
    }

    // ------------------------------------------------------------------ Pure parsers

    /** Parses one {@code query2.php} payload into a bounded Nearby snapshot. */
    static NearbyData.ProviderSnapshot parseNearby(String body, long generation, long nowUnixMs, long fetchedMs,
                                                   double lat, double lon, double radiusKm) throws NearbyProvider.Failure {
        JSONArray arr = requireArray(body, "pokemons");
        if (arr == null) throw new NearbyProvider.Failure("NYCPokeMap sent an unexpected response", 0, 0);
        List<NearbyData.ProviderRecord> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && out.size() < NearbyProvider.MAX_RECORDS; i++) {
            NearbyData.ProviderRecord r = nearbyRecord(arr.optJSONObject(i), nowUnixMs, fetchedMs);
            if (r != null) out.add(r);
        }
        return new NearbyData.ProviderSnapshot(NAME, generation, fetchedMs, lat, lon, Math.min(NEARBY_MAX_RADIUS_KM, radiusKm),
            new NearbyData.Capabilities(false, false), out, Collections.<NearbyItem.Fort>emptyList());
    }

    private static final class Spawn {
        final int dex, cp, level, a, d, s, size, form, costume, gender, disguise, mighty;
        final double lat, lon, ivPct;
        final long exp;
        final boolean hasIvs, hasStats;

        private Spawn(int dex, double lat, double lon, long exp, int cp, int level, Integer a, Integer d, Integer s,
                      int size, int form, int costume, int gender, int disguise, int mighty) {
            this.dex = dex; this.lat = lat; this.lon = lon; this.exp = exp; this.cp = cp; this.level = level;
            this.hasIvs = a != null && d != null && s != null;
            this.a = a != null ? a : -1; this.d = d != null ? d : -1; this.s = s != null ? s : -1;
            this.ivPct = hasIvs ? (this.a + this.d + this.s) * 100.0 / 45.0 : -1.0;
            this.hasStats = hasIvs || cp > 0 || level > 0;
            this.size = size; this.form = form; this.costume = costume; this.gender = gender;
            this.disguise = disguise; this.mighty = mighty;
        }

        static Spawn parse(JSONObject p, long nowUnixMs, boolean requireExpiry) {
            if (p == null) return null;
            Integer dex = intField(p.opt("pokemon_id"));
            Double la = numField(p.opt("lat")), lo = numField(p.opt("lng"));
            if (dex == null || dex < 1 || dex > NearbyData.MAX_SPECIES || la == null || lo == null || !inNyc(la, lo)) return null;
            long exp = expiryMs(p.opt("despawn"), nowUnixMs, MAX_EXPIRY_AHEAD_MS);
            if (requireExpiry ? exp <= nowUnixMs : (exp > 0 && exp <= nowUnixMs)) return null;
            Integer cp = boundedInt(p.opt("cp"), 1, 99999), level = boundedInt(p.opt("level"), 1, 55);
            return new Spawn(dex, la, lo, exp, cp != null ? cp : -1, level != null ? level : -1,
                boundedInt(p.opt("attack"), 0, 15), boundedInt(p.opt("defence"), 0, 15), boundedInt(p.opt("stamina"), 0, 15),
                intOr(p.opt("size"), -1), intOr(p.opt("form"), -1), intOr(p.opt("costume"), -1),
                intOr(p.opt("gender"), -1), intOr(p.opt("disguise"), 0), intOr(p.opt("mighty"), 0));
        }
    }

    static NearbyData.ProviderRecord nearbyRecord(JSONObject p, long nowUnixMs, long fetchedMs) {
        Spawn sp = Spawn.parse(p, nowUnixMs, false);
        if (sp == null) return null;
        NearbyData.Ivs ivs = sp.hasIvs ? NearbyData.Ivs.of(sp.a, sp.d, sp.s) : null;
        NearbyData.Details details = new NearbyData.Details(NearbyData.Source.PROVIDER,
            sp.cp > 0 ? sp.cp : null, sp.level > 0 ? sp.level : null, ivs, null, null);
        Integer gender = sp.gender >= 1 && sp.gender <= 3 ? sp.gender : null;
        return new NearbyData.ProviderRecord(NAME, syntheticId(sp.dex, sp.lat, sp.lon, sp.exp), null, sp.dex, null, null,
            gender, sp.lat, sp.lon, NearbyData.Accuracy.EXACT, sp.exp, fetchedMs, details.empty() ? null : details);
    }

    /** Parses one {@code query2.php} response into filtered Feed entries. */
    static PogoFeedData.Snapshot parseFeedPokemon(String body, PogoFeedFilters f, double centerLat, double centerLon,
                                                  double radiusKm, long nowUnixMs, JSONObject speciesNames) throws RequestException {
        JSONArray arr = requireArray(body, "pokemons");
        if (arr == null) throw new RequestException("NYCPokeMap sent an unexpected response.", 0, 0);
        Set<Integer> allowedSpecies = null;
        if (!f.hasBulkTargets() && PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode()) && !f.getSpeciesList().isEmpty()) {
            allowedSpecies = new HashSet<>(f.getSpeciesList());
        }
        boolean filterRadius = radiusKm > 0 && Double.isFinite(radiusKm) && inNyc(centerLat, centerLon);
        double maxMeters = radiusKm * 1000.0;
        List<PogoFeedData.Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length() && out.size() < PogoFeedData.MAX_ENTRIES; i++) {
            Spawn sp = Spawn.parse(arr.optJSONObject(i), nowUnixMs, true);
            if (sp == null) continue;
            if (filterRadius && NearbyData.distanceMeters(centerLat, centerLon, sp.lat, sp.lon) > maxMeters) continue;
            if (f.hasBulkTargets()) {
                if (!f.matchesBulk(sp.dex, sp.hasIvs, sp.ivPct, sp.a, sp.d, sp.s)) continue;
                if (!matchesLevelSize(f, sp.level, sp.size)) continue;
            } else {
                if (allowedSpecies != null && !allowedSpecies.contains(sp.dex)) continue;
                if (f.hasExactIv()) {
                    if (!f.matchesExactIv(sp.hasIvs, sp.ivPct, sp.a, sp.d, sp.s)) continue;
                } else if (f.getMinIv() > 0 || f.getMaxIv() < 100) {
                    if (!sp.hasIvs || sp.ivPct + 1e-6 < f.getMinIv() || sp.ivPct - 1e-6 > f.getMaxIv()) continue;
                }
                if (!matchesLevelSize(f, sp.level, sp.size)) continue;
            }
            String id = syntheticId(sp.dex, sp.lat, sp.lon, sp.exp);
            if (!seen.add(id)) continue;
            String name = speciesLabel(speciesNames, sp.dex);
            List<String> parts = new ArrayList<>();
            if (sp.cp > 0) parts.add("CP " + sp.cp);
            if (sp.level > 0) parts.add("Lv " + sp.level);
            if (sp.hasIvs) parts.add(sp.a + "/" + sp.d + "/" + sp.s);
            if (sp.disguise > 0) parts.add("Disguise: " + speciesLabel(speciesNames, sp.disguise));
            if (sp.mighty == 1) parts.add("Mighty");
            parts.add("NYC");
            PogoFeedData.Attrs attrs = new PogoFeedData.Attrs(sp.form, sp.costume, sp.gender, sp.size, sp.a, sp.d, sp.s, -1, -1, -1);
            out.add(new PogoFeedData.Entry(id, PogoFeedData.Kind.POKEMON, name, join(parts, " \u00b7 "),
                sp.lat, sp.lon, sp.dex, sp.cp, sp.level, sp.ivPct, sp.exp, sp.hasStats, 0, 0L, false, false, attrs));
        }
        return new PogoFeedData.Snapshot(out, nowUnixMs, FEED_REFRESH_SECONDS, "");
    }

    /** Parses {@code raids.php} into filtered Feed raid entries. */
    static PogoFeedData.Snapshot parseFeedRaids(String body, JSONObject spec, double centerLat, double centerLon,
                                                double radiusKm, long nowUnixMs, JSONObject speciesNames) throws RequestException {
        JSONArray arr = requireArray(body, "raids");
        if (arr == null) throw new RequestException("NYCPokeMap sent an unexpected raids response.", 0, 0);
        Set<Integer> wantedTiers = intSet(spec == null ? null : spec.optJSONArray("tiers"));
        Set<Integer> wantedBosses = bossSet(spec == null ? null : spec.optJSONArray("bosses"));
        boolean filterByBoss = spec != null && "boss".equals(spec.optString("filter_by", "tier"));
        String exMode = spec == null ? "all" : spec.optString("exclusive_mode", "all");
        String statusFilter = spec == null ? "active" : spec.optString("status", "");
        boolean filterRadius = radiusKm > 0 && Double.isFinite(radiusKm) && inNyc(centerLat, centerLon);
        double maxMeters = radiusKm * 1000.0;

        List<PogoFeedData.Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length() && out.size() < PogoFeedData.MAX_ENTRIES; i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            Double la = numField(r.opt("lat")), lo = numField(r.opt("lng"));
            Integer level = boundedInt(r.opt("level"), 1, 20);
            if (la == null || lo == null || !inNyc(la, lo) || level == null) continue;
            if (filterRadius && NearbyData.distanceMeters(centerLat, centerLon, la, lo) > maxMeters) continue;
            long end = expiryMs(r.opt("raid_end"), nowUnixMs, MAX_RAID_AHEAD_MS);
            if (end <= nowUnixMs) continue;
            long start = expiryMs(r.opt("raid_start"), nowUnixMs, MAX_RAID_AHEAD_MS);
            int boss = intOr(r.opt("pokemon_id"), 0);
            boolean egg = boss <= 0 || (start > nowUnixMs);
            if ("active".equals(statusFilter) && egg) continue;
            if ("egg".equals(statusFilter) && !egg) continue;
            boolean ex = intOr(r.opt("is_exclusive"), 0) == 1 || intOr(r.opt("ex_raid_eligible"), 0) == 1;
            if ("ex_only".equals(exMode) && !ex) continue;
            if ("normal_only".equals(exMode) && ex) continue;
            if (filterByBoss) {
                if (!wantedBosses.isEmpty() && (egg || !wantedBosses.contains(boss))) continue;
            } else if (!wantedTiers.isEmpty() && !wantedTiers.contains(level)) continue;

            String id = String.format(Locale.ROOT, "nyc-raid:%d:%.6f,%.6f:%d", level, la, lo, end);
            if (!seen.add(id)) continue;
            int cp = boundedInt(r.opt("cp"), 1, 999999) != null ? intOr(r.opt("cp"), -1) : -1;
            int team = Math.max(0, Math.min(3, intOr(r.opt("team"), 0)));
            String tierLabel = "Tier " + level;
            String name = egg ? "Egg \u00b7 " + tierLabel : speciesLabel(speciesNames, boss);
            List<String> parts = new ArrayList<>();
            if (!egg) parts.add(tierLabel);
            if (cp > 0) parts.add("CP " + cp);
            if (ex) parts.add("EX");
            String gym = cleanText(r.optString("gym_name", ""), 72);
            if (!gym.isEmpty()) parts.add(gym);
            parts.add("NYC");
            out.add(new PogoFeedData.Entry(id, PogoFeedData.Kind.RAID, name, join(parts, " \u00b7 "),
                la, lo, egg ? -1 : boss, cp, level, -1, end, false, team, egg ? start : 0L, !egg, false, PogoFeedData.Attrs.UNKNOWN));
        }
        return new PogoFeedData.Snapshot(out, nowUnixMs, (int) (MIN_RAIDS_GAP_MS / 1000L), "");
    }

    private static boolean matchesLevelSize(PogoFeedFilters f, int level, int size) {
        if (f.getMinLevel() > 0 || f.getMaxLevel() < 50) {
            if (level <= 0 || level < f.getMinLevel() || level > f.getMaxLevel()) return false;
        }
        if (f.isFilterXxs() && !f.isFilterXxl() && size != 1) return false;
        if (f.isFilterXxl() && !f.isFilterXxs() && size != 5) return false;
        if (f.isFilterXxs() && f.isFilterXxl() && size != 1 && size != 5) return false;
        return true;
    }

    private static JSONArray requireArray(String body, String key) {
        if (body == null || body.isEmpty()) return null;
        try { return new JSONObject(body).optJSONArray(key); }
        catch (JSONException | RuntimeException e) { return null; }
    }

    static long expiryMs(Object value, long nowUnixMs, long maxAheadMs) {
        if (!(value instanceof Number)) return 0L;
        double d = ((Number) value).doubleValue();
        if (!Double.isFinite(d) || d <= 0) return 0L;
        long raw = (long) d;
        long ms = raw < 10_000_000_000L ? raw * 1000L : raw;
        if (ms > nowUnixMs + maxAheadMs) return 0L;
        return ms;
    }

    private static String syntheticId(int dex, double lat, double lon, long expMs) {
        return String.format(Locale.ROOT, "nyc:%d:%.6f,%.6f:%d", dex, lat, lon, expMs);
    }

    private static String speciesLabel(JSONObject names, int dex) {
        if (names != null) {
            String n = cleanText(names.optString(Integer.toString(dex), ""), 48);
            if (!n.isEmpty()) return n;
        }
        return "#" + dex;
    }

    static String cleanText(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            sb.append(c < 32 || c == 127 ? ' ' : c);
        }
        return sb.toString().trim();
    }

    private static Set<Integer> intSet(JSONArray a) {
        if (a == null || a.length() == 0) return Collections.emptySet();
        Set<Integer> s = new HashSet<>();
        for (int i = 0; i < a.length(); i++) { int v = a.optInt(i, -1); if (v > 0) s.add(v); }
        return s;
    }

    private static Set<Integer> bossSet(JSONArray a) {
        if (a == null || a.length() == 0) return Collections.emptySet();
        Set<Integer> s = new HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) { int v = o.optInt("pokemon_id", -1); if (v > 0) s.add(v); }
        }
        return s;
    }

    private static Integer intField(Object v) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return Double.isFinite(d) && d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE ? (int) d : null;
    }
    private static Integer boundedInt(Object v, int min, int max) {
        Integer n = intField(v);
        return n != null && n >= min && n <= max ? n : null;
    }
    private static int intOr(Object v, int fallback) { Integer n = intField(v); return n != null ? n : fallback; }
    private static Double numField(Object v) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return Double.isFinite(d) ? d : null;
    }
    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) { if (i > 0) sb.append(sep); sb.append(items.get(i)); }
        return sb.toString();
    }

    // ------------------------------------------------------------------ NearbyProvider adapter

    /** NYC-only Nearby enrichment adapter; idle and makes 0 requests outside NYC bounds. */
    static final class NearbyAdapter implements NearbyProvider {
        private final NycPokeMapClient client = new NycPokeMapClient();

        public String name() { return NAME; }
        public boolean networked() { return true; }
        public NearbyData.Capabilities capabilities() { return new NearbyData.Capabilities(false, false); }
        public boolean readyAt(double lat, double lon) { return inNyc(lat, lon); }
        public String notReadyReason() { return "NYC only"; }
        public long minIntervalMs() { return MIN_REQUEST_GAP_MS; }
        public boolean refreshOnMove() { return false; }
        public void cancel() { client.cancel(); }

        public NearbyData.ProviderSnapshot fetch(long generation, double lat, double lon, double radiusKm,
                                                 List<NearbyData.NativeRow> natives, long nowUnixMs, long nowMonotonicMs) throws Exception {
            if (!inNyc(lat, lon)) throw new Failure("NYC only", 0, 0);
            try {
                String body = client.getRespectful(NEARBY_LIMITER, Endpoint.POKEMON, nearbyUrl(lat, lon, radiusKm, nowUnixMs));
                return parseNearby(body, generation, nowUnixMs, nowMonotonicMs, lat, lon, radiusKm);
            } catch (RequestException e) {
                throw new Failure(e.getMessage(), e.status, e.retryAfterMs);
            }
        }
    }
}
