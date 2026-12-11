package dev.pgrazor;

/** Shiny Sniper's timing and stop decisions, kept free of Android so they can be tested on their own. */
final class ShundoPacing {
    private ShundoPacing() {}

    // The feed lists about 4000 spawns and the sniper checks about 90 an hour, so a full queue can wait
    // 5 minutes. A short queue (a species filter, a quiet feed) or a failed read looks again after 1 minute.
    static final long FEED_MS = 300_000, FEED_SOON_MS = 60_000;
    static final int FEED_LOW_QUEUE = 20;

    // LivePokeMap flags tourist accounts that pull wide viewports continuously at a fixed cadence,
    // so default to 5 minutes and add +/-20% jitter.
    static final int[] LIVE_INTERVALS = {30, 60, 180, 300, 600};
    static final String[] LIVE_INTERVAL_LABELS = {"30 seconds", "1 minute", "3 minutes", "5 minutes", "10 minutes"};
    static final int LIVE_DEFAULT_S = 300;
    static final double LIVE_JITTER_FRACTION = 0.2;
    static final long LIVE_FLOOR_MS = 15_000;

    // Measured: a healthy 44-minute run never had more than 2 empty stops in a row.
    static final int EMPTY_STOPS_LIMIT = 4;
    // A search that ran this few times had the map hidden (a menu was open), so it says nothing about the map.
    static final int EMPTY_MIN_SCANS = 30;

    /** A location adapter alone is not enough: native searches also need a verified account and items. */
    static String waitReason(boolean locationReady, boolean locationKnown, boolean active,
                             boolean accountAllowed, boolean gameplayReady) {
        if (!locationReady || !locationKnown) return "Waiting for the game map";
        if (!active) return "Paused: return to the game and enable location";
        if (!accountAllowed) return "Waiting for game account; open Switch account for details";
        if (!gameplayReady) return "Waiting for game readiness";
        return "";
    }

    /** How long after the last feed read the next one is due. */
    static long feedDelay(int queued, boolean lastReadFailed) {
        return lastReadFailed || queued < FEED_LOW_QUEUE ? FEED_SOON_MS : FEED_MS;
    }

    /** Valid LivePokeMap refresh interval in seconds, else {@link #LIVE_DEFAULT_S}. */
    static int liveInterval(String raw) {
        for (int s : LIVE_INTERVALS) if (String.valueOf(s).equals(raw)) return s;
        return LIVE_DEFAULT_S;
    }

    /**
     * Milliseconds until the next LivePokeMap poll, honoring the user setting, server cadence floor,
     * and +/-20% jitter.
     */
    static long liveDelay(int intervalSeconds, long serverRefreshMs, double jitterUnit) {
        int chosen = liveInterval(String.valueOf(intervalSeconds));
        long base = Math.max(chosen * 1000L, Math.max(0L, serverRefreshMs));
        double clamped = Double.isFinite(jitterUnit) ? Math.max(0.0, Math.min(1.0, jitterUnit)) : 0.5;
        double scale = 1.0 + (clamped * 2.0 - 1.0) * LIVE_JITTER_FRACTION;
        return Math.max(LIVE_FLOOR_MS, Math.round(base * scale));
    }

    /**
     * Next LivePokeMap poll deadline after changing the interval, counted from {@code lastLiveMs}
     * so lengthening the interval does not fire an immediate extra poll while shortening runs as soon as due.
     */
    static long rescheduleLive(long lastLiveMs, int intervalSeconds, double jitterUnit) {
        return lastLiveMs <= 0 ? 0L : lastLiveMs + liveDelay(intervalSeconds, 0L, jitterUnit);
    }

    /** Counts stops in a row where the map showed no wild Pokémon at all, the sign the map stopped loading. */
    static final class EmptyStops {
        private int inARow;

        /** Records a spawn that was not found; true once enough stops in a row have been empty. */
        boolean missed(int wildSeen, int scans) {
            if (wildSeen > 0) inARow = 0;
            else if (scans >= EMPTY_MIN_SCANS) inARow++;
            return inARow >= EMPTY_STOPS_LIMIT;
        }

        void reset() { inARow = 0; }
    }

    /**
     * Normalizes an exact IV pattern ({@code a/d/s}, each {@code 0..15} or {@code x}/{@code X} wildcard).
     * Returns {@code ""} for empty/whitespace-only (filter off), canonical lowercase form when valid,
     * or {@code null} when malformed.
     */
    static String normalizeExactIv(String raw) {
        if (raw == null) return "";
        for (int i = 0; i < raw.length(); i++) if (raw.charAt(i) < ' ') return null;
        if (raw.trim().isEmpty()) return "";
        int[] iv = parseExactIv(raw);
        if (iv == null) return null;
        return (iv[0] < 0 ? "x" : iv[0]) + "/" + (iv[1] < 0 ? "x" : iv[1]) + "/" + (iv[2] < 0 ? "x" : iv[2]);
    }

    /** Parses a non-empty {@code a/d/s} IV pattern into {@code int[3]} ({@code -1} = wildcard {@code x}), else {@code null}. */
    static int[] parseExactIv(String raw) {
        if (raw == null) return null;
        for (int i = 0; i < raw.length(); i++) if (raw.charAt(i) < ' ') return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        String[] parts = trimmed.split("/", -1);
        if (parts.length != 3) return null;
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            String p = parts[i].trim();
            if ("x".equalsIgnoreCase(p)) {
                out[i] = -1;
                continue;
            }
            if (!p.matches("0|[1-9][0-9]?")) return null;
            int v = Integer.parseInt(p);
            if (v > 15) return null;
            out[i] = v;
        }
        return out;
    }

    /** Lowest possible IV percent (0..100) consistent with {@code pattern}. */
    static int exactIvFloor(int[] pattern) {
        int sum = 0;
        for (int v : pattern) sum += Math.max(0, v);
        return (int) Math.floor(sum * 100.0 / 45.0);
    }

    /** Highest possible IV percent (0..100) consistent with {@code pattern}. */
    static int exactIvCeiling(int[] pattern) {
        int sum = 0;
        for (int v : pattern) sum += v < 0 ? 15 : v;
        return (int) Math.ceil(sum * 100.0 / 45.0);
    }

    /** Whether a spawn's known IVs match {@code pattern}. */
    static boolean exactIvMatches(int[] pattern, boolean known, double iv, int atk, int def, int sta) {
        if (pattern == null || !known) return false;
        if (atk < 0 || atk > 15 || def < 0 || def > 15 || sta < 0 || sta > 15) {
            if (iv >= 99.99) { atk = def = sta = 15; }
            else if (iv >= 0.0 && iv <= 0.01) { atk = def = sta = 0; }
            else return false;
        }
        return (pattern[0] < 0 || pattern[0] == atk)
            && (pattern[1] < 0 || pattern[1] == def)
            && (pattern[2] < 0 || pattern[2] == sta);
    }
}
