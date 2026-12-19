package dev.pgrazor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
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
 * Minimal, rate-limited HTTPS client and pure JSON parsers for the {@code query2.php}/{@code raids.php}
 * public city map family ({@code nycpokemap.com}, {@code sydneypogomap.com}, {@code sgpokemap.com},
 * {@code vanpokemap.com}, {@code londonpogomap.com}).
 *
 * <p>Every city enforces its own 30 s Pokémon cooldown (60 s for city-wide raids), 5 s intra-client
 * gap, 2 s cross-caller spacing, and shared per-host HTTP 429/403 exponential backoff. Zero Android
 * dependencies so all bounds, URLs, rate-limiters, and parsers run offline on the JVM.
 */
final class NycPokeMapClient {
    static final String NAME = "CityMaps";
    private static final String USER_AGENT = "PGRazor/0.1 (+https://github.com/jpitty03/PGRazor)";

    enum City {
        NYC("NYC", "NYCPokeMap", "https://nycpokemap.com", 40.45, 41.00, -74.35, -73.55),
        SYDNEY("SYD", "SydneyPogoMap", "https://sydneypogomap.com", -34.10, -33.65, 150.80, 151.40),
        SINGAPORE("SG", "SGPokeMap", "https://sgpokemap.com", 1.15, 1.50, 103.60, 104.10),
        VANCOUVER("VAN", "VanPokeMap", "https://vanpokemap.com", 49.05, 49.38, -123.35, -122.75),
        LONDON("LON", "LondonPogoMap", "https://londonpogomap.com", 51.35, 51.68, -0.35, 0.15);

        final String tag, label, baseUrl, referer;
        final double minLat, maxLat, minLon, maxLon;
        final BackoffState backoff = new BackoffState();
        final RateLimiter nearbyLimiter = new RateLimiter(backoff);
        final RateLimiter feedLimiter = new RateLimiter(backoff);

        City(String tag, String label, String baseUrl, double minLat, double maxLat, double minLon, double maxLon) {
            this.tag = tag;
            this.label = label;
            this.baseUrl = baseUrl;
            this.referer = baseUrl + "/";
            this.minLat = minLat;
            this.maxLat = maxLat;
            this.minLon = minLon;
            this.maxLon = maxLon;
        }

        boolean inBounds(double lat, double lon) {
            return NearbyData.validPosition(lat, lon)
                && lat >= minLat && lat <= maxLat
                && lon >= minLon && lon <= maxLon;
        }

        String boundsParam(double lat, double lon, double radiusKm) {
            double r = Math.max(0.1, Math.min(MAX_SEARCH_RADIUS_KM, radiusKm));
            double dLat = r / 111.0;
            double cosLat = Math.max(0.2, Math.cos(Math.toRadians(lat)));
            double dLon = r / (111.0 * cosLat);
            double south = Math.max(minLat, lat - dLat), north = Math.min(maxLat, lat + dLat);
            double west = Math.max(minLon, lon - dLon), east = Math.min(maxLon, lon + dLon);
            return String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", west, east, south, north);
        }

        String nearbyUrl(double lat, double lon, double radiusKm, long nowUnixMs) {
            double r = Math.max(0.2, Math.min(NEARBY_MAX_RADIUS_KM, radiusKm));
            return baseUrl + "/query2.php?bounds=" + boundsParam(lat, lon, r) + "&since=0&time=" + Math.max(0L, nowUnixMs);
        }

        String raidsUrl(long nowUnixMs) {
            return baseUrl + "/raids.php?time=" + Math.max(0L, nowUnixMs);
        }

        static City forPosition(double lat, double lon) {
            for (City c : values()) if (c.inBounds(lat, lon)) return c;
            return null;
        }

        static City byName(String name) {
            if (name == null || name.isEmpty() || "ALL".equalsIgnoreCase(name)) return null;
            for (City c : values()) if (c.name().equalsIgnoreCase(name) || c.tag.equalsIgnoreCase(name)) return c;
            return null;
        }
    }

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

    /** Per-host backoff state shared between Nearby and Feeds callers for that city. */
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

    private final Object lock = new Object();
    private HttpURLConnection connection;
    private long epoch;

    void cancel() {
        HttpURLConnection current;
        synchronized (lock) { epoch++; current = connection; }
        if (current != null) { try { current.disconnect(); } catch (Exception ignored) {} }
    }

    static long monotonicMs() { return System.nanoTime() / 1_000_000L; }

    /**
     * Resolves which cities to query for a Feeds request. Local radius queries (>0 km) only query the
     * single city matching (lat, lon) so distant cities never receive wasted requests.
     */
    static List<City> targetCities(City selected, double lat, double lon, double radiusKm) {
        if (radiusKm > 0 && Double.isFinite(radiusKm)) {
            if (selected != null) return selected.inBounds(lat, lon) ? Collections.singletonList(selected) : Collections.emptyList();
            City here = City.forPosition(lat, lon);
            return here != null ? Collections.singletonList(here) : Collections.emptyList();
        }
        return selected != null ? Collections.singletonList(selected) : Arrays.asList(City.values());
    }

    /** Validation message preventing overly broad or out-of-coverage queries, or null when safe. */
    static String missingSearchRequirement(City selected, PogoFeedFilters f, double lat, double lon, double radiusKm) {
        if (f == null) return "Invalid filters.";
        boolean local = radiusKm > 0 && Double.isFinite(radiusKm);
        if (local) {
            boolean covered = selected != null ? selected.inBounds(lat, lon) : City.forPosition(lat, lon) != null;
            if (!covered) {
                return selected != null
                    ? "Current location is outside " + selected.tag + ". Choose All " + selected.tag + " or move there."
                    : "Current location is outside supported cities (NYC/SYD/SG/VAN/LON). Tap All Cities.";
            }
        }
        boolean hasSpecies = PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode()) && !f.getSpeciesList().isEmpty();
        boolean hasBulk = f.hasBulkTargets();
        boolean isHundo = (!f.hasExactIv() && f.getMinIv() >= 100) || "15/15/15".equals(f.getExactIv());
        if (local && !hasSpecies && !hasBulk && !isHundo && radiusKm > MAX_UNFILTERED_BOUNDS_KM)
            return "Pick species, set 100% IV, paste Bulk CSV, or use \u2264 3 km radius.";
        if (!local && !hasSpecies && !hasBulk && !isHundo)
            return "For city-wide search, pick species, paste Bulk CSV, set 100% IV, or set \u2264 3 km radius.";
        return null;
    }

    /** Builds one consolidated {@code query2.php} URL for {@code city}. */
    static String searchUrl(City city, double lat, double lon, double radiusKm, PogoFeedFilters f, long nowUnixMs) {
        Set<Integer> mons = new LinkedHashSet<>();
        if (f.hasBulkTargets()) {
            for (PogoFeedFilters.BulkTarget t : f.getBulkTargets()) mons.add(t.speciesId);
        } else if (PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode())) {
            mons.addAll(f.getSpeciesList());
        }
        StringBuilder url = new StringBuilder(city.baseUrl).append("/query2.php?mons=");
        boolean first = true;
        for (int id : mons) {
            if (!first) url.append(',');
            url.append(id);
            first = false;
        }
        int serverMinIv = serverMinIv(f);
        boolean alwaysHundoOnly = serverMinIv >= 100 && mons.isEmpty();
        if (mons.isEmpty() && !alwaysHundoOnly && radiusKm > 0 && Double.isFinite(radiusKm) && city.inBounds(lat, lon)) {
            url.append("&bounds=").append(city.boundsParam(lat, lon, Math.min(radiusKm, MAX_SEARCH_RADIUS_KM)));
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
                int[] p = t.pattern;
                if (p == null) return 0;
                int minSum = (p[0] >= 0 ? p[0] : 0) + (p[1] >= 0 ? p[1] : 0) + (p[2] >= 0 ? p[2] : 0);
                lowest = Math.min(lowest, (minSum * 100) / 45);
            }
            return Math.max(0, lowest);
        }
        if (f.hasExactIv()) {
            int[] p = PogoFeedFilters.parseExactIv(f.getExactIv());
            if (p != null) {
                int minSum = (p[0] >= 0 ? p[0] : 0) + (p[1] >= 0 ? p[1] : 0) + (p[2] >= 0 ? p[2] : 0);
                return Math.max(0, (minSum * 100) / 45);
            }
        }
        return Math.max(0, f.getMinIv());
    }

    // ------------------------------------------------------------------ HTTP transport

    private String getRespectful(City city, RateLimiter limiter, Endpoint kind, String address) throws RequestException {
        long nowMono = monotonicMs();
        long wait = limiter.tryAcquire(kind, nowMono);
        if (wait > 0) {
            long sec = (wait + 999L) / 1000L;
            boolean serverBackoff = limiter.isServerBackedOff(nowMono);
            throw new RequestException(city.label + " cooling down (" + sec + "s)", serverBackoff ? 429 : 0, wait);
        }
        long mine;
        synchronized (lock) { mine = epoch; }
        HttpURLConnection http;
        try { http = (HttpURLConnection) new URL(address).openConnection(); }
        catch (IOException e) { throw new RequestException("Could not reach " + city.label, 0, 0); }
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
            http.setRequestProperty("Referer", city.referer);
            http.setRequestProperty("User-Agent", USER_AGENT);
            int code = http.getResponseCode();
            if (code == 429) {
                long retry = Math.max(MIN_REQUEST_GAP_MS, IflowNearbyClient.retryAfterMs(http.getHeaderField("Retry-After")));
                long backoff = limiter.recordFailure(429, retry, monotonicMs());
                throw new RequestException(city.label + " asked to slow down", 429, backoff);
            }
            if (code == 401 || code == 403) {
                long backoff = limiter.recordFailure(code, MIN_REQUEST_GAP_MS, monotonicMs());
                throw new RequestException(city.label + " refused the request (HTTP " + code + ")", code, backoff);
            }
            if (code != 200) {
                long backoff = limiter.recordFailure(code, 0, monotonicMs());
                throw new RequestException(city.label + " is unavailable (HTTP " + code + ")", code, backoff);
            }
            byte[] bytes;
            try (InputStream in = http.getInputStream()) { bytes = readBounded(in); }
            synchronized (lock) { if (mine != epoch) throw new RequestException("Cancelled", 0, 0); }
            limiter.recordSuccess();
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (SocketTimeoutException e) {
            limiter.recordFailure(0, 0, monotonicMs());
            throw new RequestException(city.label + " timed out", 0, 0);
        } catch (IOException e) {
            synchronized (lock) { if (mine != epoch) throw new RequestException("Cancelled", 0, 0); }
            limiter.recordFailure(0, 0, monotonicMs());
            throw new RequestException("Could not reach " + city.label, 0, 0);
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

    interface CityFetcher { PogoFeedData.Snapshot fetch(City city) throws RequestException; }

    PogoFeedData.Snapshot fetchPokemon(City city, double lat, double lon, double radiusKm, PogoFeedFilters filters,
                                        JSONObject speciesNames) throws RequestException {
        String missing = missingSearchRequirement(city, filters, lat, lon, radiusKm);
        if (missing != null) throw new RequestException(missing, 0, 0);
        long now = System.currentTimeMillis();
        String body = getRespectful(city, city.feedLimiter, Endpoint.POKEMON, searchUrl(city, lat, lon, radiusKm, filters, now));
        return parseFeedPokemon(city, body, filters, lat, lon, radiusKm, now, speciesNames);
    }

    PogoFeedData.Snapshot fetchPokemonBatch(List<City> cities, double lat, double lon, double radiusKm,
                                            PogoFeedFilters filters, JSONObject speciesNames) throws RequestException {
        return fetchBatch(cities, Endpoint.POKEMON, FEED_REFRESH_SECONDS,
            c -> fetchPokemon(c, lat, lon, radiusKm, filters, speciesNames));
    }

    PogoFeedData.Snapshot fetchRaids(City city, double lat, double lon, double radiusKm, JSONObject spec,
                                      JSONObject speciesNames) throws RequestException {
        if (radiusKm > 0 && Double.isFinite(radiusKm) && !city.inBounds(lat, lon))
            throw new RequestException("Current location is outside " + city.tag + ". Choose All " + city.tag + " or move there.", 0, 0);
        long now = System.currentTimeMillis();
        String body = getRespectful(city, city.feedLimiter, Endpoint.RAIDS, city.raidsUrl(now));
        return parseFeedRaids(city, body, spec, lat, lon, radiusKm, now, speciesNames);
    }

    PogoFeedData.Snapshot fetchRaidsBatch(List<City> cities, double lat, double lon, double radiusKm,
                                          JSONObject spec, JSONObject speciesNames) throws RequestException {
        return fetchBatch(cities, Endpoint.RAIDS, (int) (MIN_RAIDS_GAP_MS / 1000L),
            c -> fetchRaids(c, lat, lon, radiusKm, spec, speciesNames));
    }

    /** Queries {@code cities} sequentially, skipping any in cooldown and failing cleanly if zero cities ran. */
    static PogoFeedData.Snapshot fetchBatch(List<City> cities, Endpoint ep, int refreshSec,
                                            CityFetcher fetcher) throws RequestException {
        List<PogoFeedData.Entry> all = new ArrayList<>();
        List<String> skipped = new ArrayList<>(), failed = new ArrayList<>();
        RequestException lastErr = null;
        long minSkipWait = Long.MAX_VALUE;
        int ok = 0;
        for (City city : cities) {
            if (Thread.currentThread().isInterrupted()) throw new RequestException("Cancelled", 0, 0);
            long wait = city.feedLimiter.remainingWaitMs(ep, monotonicMs());
            if (wait > 0) {
                skipped.add(city.tag + " (" + ((wait + 999L) / 1000L) + "s)");
                minSkipWait = Math.min(minSkipWait, wait);
                continue;
            }
            try {
                PogoFeedData.Snapshot s = fetcher.fetch(city);
                ok++;
                for (PogoFeedData.Entry e : s.entries) if (all.size() < PogoFeedData.MAX_ENTRIES) all.add(e);
            } catch (RequestException re) {
                if ("Cancelled".equals(re.getMessage())) throw re;
                lastErr = re;
                failed.add(city.tag);
            }
        }
        if (ok == 0) {
            if (lastErr != null) throw lastErr;
            throw new RequestException(skipped.isEmpty()
                ? "No supported cities in range."
                : "Cooldown: " + join(skipped, ", "), 0, minSkipWait < Long.MAX_VALUE ? minSkipWait : 0);
        }
        return new PogoFeedData.Snapshot(all, System.currentTimeMillis(), refreshSec, batchNote(skipped, failed));
    }

    private static String batchNote(List<String> skipped, List<String> failed) {
        List<String> parts = new ArrayList<>();
        if (!skipped.isEmpty()) parts.add("Cooldown: " + join(skipped, ", "));
        if (!failed.isEmpty()) parts.add("Unavailable: " + join(failed, ", "));
        return parts.isEmpty() ? "" : join(parts, " \u00b7 ");
    }

    // ------------------------------------------------------------------ Pure parsers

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

        static Spawn parse(City city, JSONObject p, long nowUnixMs, boolean requireExpiry) {
            if (p == null) return null;
            Integer dex = intField(p.opt("pokemon_id"));
            Double la = numField(p.opt("lat")), lo = numField(p.opt("lng"));
            if (dex == null || dex < 1 || dex > NearbyData.MAX_SPECIES || la == null || lo == null || !city.inBounds(la, lo)) return null;
            long exp = expiryMs(p.opt("despawn"), nowUnixMs, MAX_EXPIRY_AHEAD_MS);
            if (requireExpiry ? exp <= nowUnixMs : (exp > 0 && exp <= nowUnixMs)) return null;
            Integer cp = boundedInt(p.opt("cp"), 1, 99999), level = boundedInt(p.opt("level"), 1, 55);
            return new Spawn(dex, la, lo, exp, cp != null ? cp : -1, level != null ? level : -1,
                boundedInt(p.opt("attack"), 0, 15), boundedInt(p.opt("defence"), 0, 15), boundedInt(p.opt("stamina"), 0, 15),
                intOr(p.opt("size"), -1), intOr(p.opt("form"), -1), intOr(p.opt("costume"), -1),
                intOr(p.opt("gender"), -1), intOr(p.opt("disguise"), 0), intOr(p.opt("mighty"), 0));
        }
    }

    /** Parses one {@code query2.php} payload from {@code city} into a bounded Nearby snapshot. */
    static NearbyData.ProviderSnapshot parseNearby(City city, String body, long generation, long nowUnixMs, long fetchedMs,
                                                   double lat, double lon, double radiusKm) throws NearbyProvider.Failure {
        JSONArray arr = requireArray(body, "pokemons");
        if (arr == null) throw new NearbyProvider.Failure(city.label + " sent an unexpected response", 0, 0);
        List<NearbyData.ProviderRecord> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && out.size() < NearbyProvider.MAX_RECORDS; i++) {
            NearbyData.ProviderRecord r = nearbyRecord(city, arr.optJSONObject(i), nowUnixMs, fetchedMs);
            if (r != null) out.add(r);
        }
        return new NearbyData.ProviderSnapshot(NAME, generation, fetchedMs, lat, lon, Math.min(NEARBY_MAX_RADIUS_KM, radiusKm),
            new NearbyData.Capabilities(false, false), out, Collections.<NearbyItem.Fort>emptyList());
    }

    static NearbyData.ProviderRecord nearbyRecord(City city, JSONObject p, long nowUnixMs, long fetchedMs) {
        Spawn sp = Spawn.parse(city, p, nowUnixMs, false);
        if (sp == null) return null;
        NearbyData.Ivs ivs = sp.hasIvs ? NearbyData.Ivs.of(sp.a, sp.d, sp.s) : null;
        NearbyData.Details details = new NearbyData.Details(NearbyData.Source.PROVIDER,
            sp.cp > 0 ? sp.cp : null, sp.level > 0 ? sp.level : null, ivs, null, null);
        Integer gender = sp.gender >= 1 && sp.gender <= 3 ? sp.gender : null;
        return new NearbyData.ProviderRecord(NAME, syntheticId(city, sp.dex, sp.lat, sp.lon, sp.exp), null, sp.dex, null, null,
            gender, sp.lat, sp.lon, NearbyData.Accuracy.EXACT, sp.exp, fetchedMs, details.empty() ? null : details);
    }

    /** Parses one {@code query2.php} response from {@code city} into filtered Feed entries. */
    static PogoFeedData.Snapshot parseFeedPokemon(City city, String body, PogoFeedFilters f, double centerLat, double centerLon,
                                                  double radiusKm, long nowUnixMs, JSONObject speciesNames) throws RequestException {
        JSONArray arr = requireArray(body, "pokemons");
        if (arr == null) throw new RequestException(city.label + " sent an unexpected response.", 0, 0);
        Set<Integer> allowedSpecies = null;
        if (!f.hasBulkTargets() && PogoFeedFilters.MODE_ALLOWLIST.equals(f.getSpeciesMode()) && !f.getSpeciesList().isEmpty()) {
            allowedSpecies = new HashSet<>(f.getSpeciesList());
        }
        boolean filterRadius = radiusKm > 0 && Double.isFinite(radiusKm) && city.inBounds(centerLat, centerLon);
        double maxMeters = radiusKm * 1000.0;
        List<PogoFeedData.Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length() && out.size() < PogoFeedData.MAX_ENTRIES; i++) {
            Spawn sp = Spawn.parse(city, arr.optJSONObject(i), nowUnixMs, true);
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
            String id = syntheticId(city, sp.dex, sp.lat, sp.lon, sp.exp);
            if (!seen.add(id)) continue;
            String name = speciesLabel(speciesNames, sp.dex);
            List<String> parts = new ArrayList<>();
            if (sp.cp > 0) parts.add("CP " + sp.cp);
            if (sp.level > 0) parts.add("Lv " + sp.level);
            if (sp.hasIvs) parts.add(sp.a + "/" + sp.d + "/" + sp.s);
            if (sp.disguise > 0) parts.add("Disguise: " + speciesLabel(speciesNames, sp.disguise));
            if (sp.mighty == 1) parts.add("Mighty");
            parts.add(city.tag);
            PogoFeedData.Attrs attrs = new PogoFeedData.Attrs(sp.form, sp.costume, sp.gender, sp.size, sp.a, sp.d, sp.s, -1, -1, -1);
            out.add(new PogoFeedData.Entry(id, PogoFeedData.Kind.POKEMON, name, join(parts, " \u00b7 "),
                sp.lat, sp.lon, sp.dex, sp.cp, sp.level, sp.ivPct, sp.exp, sp.hasStats, 0, 0L, false, false, attrs));
        }
        return new PogoFeedData.Snapshot(out, nowUnixMs, FEED_REFRESH_SECONDS, "");
    }

    /** Parses {@code raids.php} from {@code city} into filtered Feed raid entries. */
    static PogoFeedData.Snapshot parseFeedRaids(City city, String body, JSONObject spec, double centerLat, double centerLon,
                                                double radiusKm, long nowUnixMs, JSONObject speciesNames) throws RequestException {
        JSONArray arr = requireArray(body, "raids");
        if (arr == null) throw new RequestException(city.label + " sent an unexpected raids response.", 0, 0);
        Set<Integer> wantedTiers = intSet(spec == null ? null : spec.optJSONArray("tiers"));
        Set<Integer> wantedBosses = bossSet(spec == null ? null : spec.optJSONArray("bosses"));
        boolean filterByBoss = spec != null && "boss".equals(spec.optString("filter_by", "tier"));
        String exMode = spec == null ? "all" : spec.optString("exclusive_mode", "all");
        String statusFilter = spec == null ? "active" : spec.optString("status", "");
        boolean filterRadius = radiusKm > 0 && Double.isFinite(radiusKm) && city.inBounds(centerLat, centerLon);
        double maxMeters = radiusKm * 1000.0;

        List<PogoFeedData.Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String prefix = city.tag.toLowerCase(Locale.ROOT) + "-raid";
        for (int i = 0; i < arr.length() && out.size() < PogoFeedData.MAX_ENTRIES; i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            Double la = numField(r.opt("lat")), lo = numField(r.opt("lng"));
            Integer level = boundedInt(r.opt("level"), 1, 20);
            if (la == null || lo == null || !city.inBounds(la, lo) || level == null) continue;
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

            String id = String.format(Locale.ROOT, "%s:%d:%.6f,%.6f:%d", prefix, level, la, lo, end);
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
            parts.add(city.tag);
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

    private static String syntheticId(City city, int dex, double lat, double lon, long expMs) {
        return String.format(Locale.ROOT, "%s:%d:%.6f,%.6f:%d", city.tag.toLowerCase(Locale.ROOT), dex, lat, lon, expMs);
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

    /** Multi-city Nearby enrichment adapter (NYC/SYD/SG/VAN/LON); idle with 0 requests elsewhere. */
    static final class NearbyAdapter implements NearbyProvider {
        private final NycPokeMapClient client = new NycPokeMapClient();

        public String name() { return NAME; }
        public boolean networked() { return true; }
        public NearbyData.Capabilities capabilities() { return new NearbyData.Capabilities(false, false); }
        public boolean readyAt(double lat, double lon) { return City.forPosition(lat, lon) != null; }
        public String notReadyReason() { return "NYC/SYD/SG/VAN/LON only"; }
        public long minIntervalMs() { return MIN_REQUEST_GAP_MS; }
        public boolean refreshOnMove() { return false; }
        public void cancel() { client.cancel(); }

        public NearbyData.ProviderSnapshot fetch(long generation, double lat, double lon, double radiusKm,
                                                 List<NearbyData.NativeRow> natives, long nowUnixMs, long nowMonotonicMs) throws Exception {
            City city = City.forPosition(lat, lon);
            if (city == null) throw new Failure(notReadyReason(), 0, 0);
            try {
                String body = client.getRespectful(city, city.nearbyLimiter, Endpoint.POKEMON, city.nearbyUrl(lat, lon, radiusKm, nowUnixMs));
                return parseNearby(city, body, generation, nowUnixMs, nowMonotonicMs, lat, lon, radiusKm);
            } catch (RequestException e) {
                throw new Failure(e.getMessage(), e.status, e.retryAfterMs);
            }
        }
    }
}
