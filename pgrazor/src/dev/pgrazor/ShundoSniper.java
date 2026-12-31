package dev.pgrazor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Shiny Sniper: walks or teleports to wild Pokémon from the PoGoCoordinates feed only (100% IV by default;
 * a lower Min IV widens the search for players who want shinies whatever their IVs), has the
 * native half (shundo.cpp) open each one in a background encounter to see whether it is shiny, and catches
 * only shinies, or with "Catch non-shiny too" everything that matches. Opening an encounter is not a cooldown action, so it teleports freely, nearest first. A
 * shiny is held in its encounter where it was found until the cooldown estimate there reaches zero (an
 * open encounter outlives the spawn timer), then caught; after that the search goes on. Autopilot can run alongside walking searches. It is never saved as on: it is off
 * after every restart.
 */
public final class ShundoSniper {
    private ShundoSniper() {}
    static final long MIN_LEFT_MS = 150_000, RESULT_TIMEOUT_MS = 180_000, POGO_MS = 30_000,
        SETTLE_MS = 2_000, RETRY_MS = 60_000;
    // Every start waits this long before the first move, whatever the gap, so the card can show where
    // the first spawn is (and the player can stop) before anything moves.
    static final long START_DELAY_MS = 3_000;
    static final int MAX_CANDIDATES = 6000, RECENT = 8, MAX_SPECIES = 500;
    // The shortest time between two teleports, chosen by the user (seconds; 0 = right away).
    static final int[] GAPS = {0, 10, 30, 60, 90};
    static final String[] GAP_LABELS = {"Right away", "10 seconds", "30 seconds", "60 seconds", "90 seconds"};
    // A spawn with an encounter id is checked in about 2 s, so "Right away" can mean hundreds of teleports an
    // hour: a new install starts at 10 seconds.
    static final int DEFAULT_GAP = 10;
    // How far from where the sniper started a spawn may be, in km; 0 is no limit.
    static final int[] MAX_KMS = {0, 1, 5, 10, 25, 50, 100, 500};
    static final String[] MAX_KM_LABELS = {"No limit", "1 km", "5 km", "10 km", "25 km", "50 km", "100 km", "500 km"};
    // The lowest IV a spawn may have (percent; 0 = any), used as the PoGoCoordinates search floor.
    static final int[] MIN_IVS = {100, 90, 80, 0};
    static final String[] MIN_IV_LABELS = {"100% only", "90% or more", "80% or more", "Any IV"};
    // Sole source: the PoGoCoordinates feed (its own sign-in lives under Feeds; no PGRazor Discord sign-in).

    /**
     * One spawn from a feed; coordinates are NaN until PoGoCoordinates reveals them. A spot is a
     * spawn listed without an encounter id: its encounter field holds a spot key ("s" + 16 hex digits) and
     * native finds it by species and place, then checks its IVs.
     */
    static final class Target {
        final String key, encounter, name, source, revealCode; final int dex; long expiresAt; final boolean spot; double lat, lon;
        ShundoPacing.Timer timer;
        Target(String key, String encounter, int dex, String name, String source, double lat, double lon, long expiresAt, String revealCode) {
            this(key, encounter, dex, name, source, lat, lon, expiresAt, revealCode, false);
        }
        Target(String key, String encounter, int dex, String name, String source, double lat, double lon, long expiresAt, String revealCode, boolean spot) {
            this.key = key; this.encounter = encounter; this.dex = dex; this.name = name; this.source = source;
            this.lat = lat; this.lon = lon; this.expiresAt = expiresAt; this.revealCode = revealCode; this.spot = spot;
            timer = ShundoPacing.Timer.fromFeed(spot ? "spot" : null, expiresAt);
        }
        boolean located() { return CooldownState.valid(lat, lon); }
    }

    private static final Object LOCK = new Object();
    private static volatile boolean enabled;
    private static boolean catchNonShiny, backgroundsOnly;
    // The species to search for (dex numbers); empty means every species.
    private static final ShundoSpeciesFilter filter = new ShundoSpeciesFilter(MAX_SPECIES);
    private static final java.util.TreeSet<Integer> species = filter.chosen;
    // Never searched for, whatever the species list says.
    private static final java.util.TreeSet<Integer> excluded = filter.excluded;
    // Exclude a Pokémon's whole evolution family once the sniper has caught it.
    private static boolean excludeCaught;
    private static int gapSeconds = DEFAULT_GAP;
    private static boolean walkToTargets;
    private static volatile boolean encounterIdOnly;
    private static int maxKm;
    private static int minIv = 100;
    private static String exactIv = "";
    private static int[] exactIvPattern;
    // Minutes waited past the cooldown estimate before a held catch: the estimate is not the server's timer,
    // and a catch on the dot fled (Community Day report). Only the sniper uses it.
    static final int[] EXTRA_MINS = {0, 1, 2, 3, 5};
    static final int DEFAULT_EXTRA_MIN = 2;
    private static int extraMin = DEFAULT_EXTRA_MIN;
    // Empty keeps the default berry order. Scoped to Sniper catches only.
    private static String berryOverride = "";
    private static long lastTeleport;  // when the last teleport was made, ms
    // Where the player was when this run found the map, and when its first move may happen.
    private static double startLat = Double.NaN, startLon = Double.NaN;
    private static long startAt;
    private static volatile String readinessWait = "";
    // The spawn being checked: the request number and encounter id native reads, and when it was sent.
    private static long request, targetSince, nextPick, nextPogo;
    private static final ShundoPacing.EmptyStops emptyStops = new ShundoPacing.EmptyStops();
    private static Target target;
    // Keep a queued move or an unfinished walk separate from the encounter exposed by config().
    private static Target destination;
    // A mode change applies to the next selection, including while an encounter is held.
    private static boolean walkingTarget;
    private static ShundoWalk walk;
    // A Pokémon to catch, held in its encounter (targetShiny: a shiny); go once a catch here needs no cooldown.
    private static boolean holding, go, targetShiny, targetBackground;
    // The wild Pokemon the last "not found" saw, and where: the same ones seen again after a jump of over
    // 1 km mean the game stopped following teleports (seen after some fresh launches; a restart fixes it).
    private static Set<String> lastMissingSeen = new HashSet<>();
    private static double lastMissingLat = Double.NaN, lastMissingLon = Double.NaN;
    private static final Map<String, Target> candidates = new LinkedHashMap<>();
    // Spawns already picked (encounter id -> its despawn time, ms), so each is checked once. An id is only
    // kept until shortly after its spawn despawns (it cannot appear again) and is saved per account, so a
    // game restart does not check live spawns twice.
    private static final Map<String, Long> attempted = new LinkedHashMap<>();
    private static final ArrayDeque<Target> passed = new ArrayDeque<>();
    // Where spawns already picked were (dex, lat, lon, despawn), so a spot that a feed with ids (or another
    // spot feed) already sent the sniper to is not checked twice. In memory only; ids cover restarts.
    private static final ArrayDeque<double[]> triedPlaces = new ArrayDeque<>();
    static final int MAX_TRIED_PLACES = 2000;
    static final double SAME_SPAWN_KM = 0.05;
    static final long SAME_SPAWN_MS = 180_000;
    static final long TRIED_GRACE_MS = 5 * 60_000, TRIED_UNKNOWN_MS = 60 * 60_000;
    static final String TRIED_FILE = "shundo-tried.txt";
    private static boolean triedLoaded;
    private static final ArrayDeque<String> recent = new ArrayDeque<>();
    private static int checked, shinies, caught, visits, missed;
    private static double targetKm;
    // The on-map card (ShundoOverlay): shown once the sniper is started; its close button stops the
    // sniper and hides it.
    private static volatile boolean overlayShown;
    private static String status = "";
    private static volatile String pogoNote = "";
    private static String lastPogoLogged = "";  // last pogoNote sent to the run log (worker thread only)
    private static ScheduledExecutorService worker;
    private static PogoFeedClient pogo;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context app;
    private static volatile JSONObject speciesNames;  // dex number -> name, loaded once on the worker

    public static void read(Properties p) {
        synchronized (LOCK) {
            species.clear(); species.addAll(parseSpecies(p.getProperty("shundoSpecies", "")));
            excluded.clear(); excluded.addAll(parseSpecies(p.getProperty("shundoExcludeSpecies", "")));
            excludeCaught = "true".equals(p.getProperty("shundoExcludeCaught"));
            gapSeconds = gap(p.getProperty("shundoGap", String.valueOf(DEFAULT_GAP)));
            walkToTargets = "true".equals(p.getProperty("shundoWalk"));
            applyEncounterIdOnly("true".equals(p.getProperty("shundoEncounterIdOnly")));
            maxKm = maxKm(p.getProperty("shundoMaxKm", "0"));
            minIv = minIv(p.getProperty("shundoMinIv", "100"));
            String normExact = PogoFeedFilters.normalizeExactIv(p.getProperty("shundoExactIv", ""));
            exactIv = normExact != null ? normExact : "";
            exactIvPattern = PogoFeedFilters.parseExactIv(exactIv);
            catchNonShiny = "true".equals(p.getProperty("shundoCatchAll", p.getProperty("shundoCatchNonShiny")));
            berryOverride = BerryPriority.standardOrEmpty(p.getProperty("shundoBerries", ""));
            backgroundsOnly = "true".equals(p.getProperty("shundoBackgrounds"));
            extraMin = extraMin(p.getProperty("shundoExtraMin", String.valueOf(DEFAULT_EXTRA_MIN)));
        }
    }
    public static void write(Properties p) {
        synchronized (LOCK) {
            p.setProperty("shundoSpecies", speciesList());
            p.setProperty("shundoExcludeSpecies", excludedList());
            p.setProperty("shundoExcludeCaught", String.valueOf(excludeCaught));
            p.setProperty("shundoGap", String.valueOf(gapSeconds));
            p.setProperty("shundoWalk", String.valueOf(walkToTargets));
            p.setProperty("shundoEncounterIdOnly", String.valueOf(encounterIdOnly));
            p.setProperty("shundoMaxKm", String.valueOf(maxKm));
            p.setProperty("shundoMinIv", String.valueOf(minIv));
            p.setProperty("shundoExactIv", exactIv);
            p.setProperty("shundoCatchNonShiny", String.valueOf(catchNonShiny)); // legacy backup key
            p.setProperty("shundoCatchAll", String.valueOf(catchNonShiny));
            p.setProperty("shundoBerries", berryOverride);
            p.setProperty("shundoBackgrounds", String.valueOf(backgroundsOnly));
            p.setProperty("shundoExtraMin", String.valueOf(extraMin));
        }
    }
    /** A saved gap if it is one of GAPS, else 0 (right away). */
    static int gap(String raw) {
        for (int g : GAPS) if (String.valueOf(g).equals(raw)) return g;
        return 0;
    }
    /** A saved distance if it is one of MAX_KMS, else 0 (no limit). */
    static int maxKm(String raw) {
        for (int km : MAX_KMS) if (String.valueOf(km).equals(raw)) return km;
        return 0;
    }
    /** A saved IV floor if it is one of MIN_IVS, else 100. */
    static int minIv(String raw) {
        for (int iv : MIN_IVS) if (String.valueOf(iv).equals(raw)) return iv;
        return 100;
    }
    private static String minIvLabel() {
        synchronized (LOCK) {
            if (!exactIv.isEmpty()) return "Min IV: (Exact IV set)";
            for (int i = 0; i < MIN_IVS.length; i++) if (MIN_IVS[i] == minIv) return "Min IV: " + MIN_IV_LABELS[i];
            return "Min IV: " + MIN_IV_LABELS[0];
        }
    }
    private static String exactIvLabel() {
        synchronized (LOCK) { return "Exact IV: " + (exactIv.isEmpty() ? "Off" : exactIv); }
    }
    // Under LOCK: the IV words of the idle line ("0/15/15 IV ", "100% IV ", "90%+ IV ", or nothing for any IV).
    private static String ivWords() {
        if (!exactIv.isEmpty()) return exactIv + " IV ";
        return minIv >= 100 ? "100% IV " : minIv > 0 ? minIv + "%+ IV " : "";
    }
    // Under LOCK: whether a feed row's IV passes the active IV rule (exact x/x/x overrides minIv).
    private static boolean ivOk(boolean known, double iv, int atk, int def, int sta) {
        if (exactIvPattern != null) return PogoFeedFilters.exactIvMatches(exactIvPattern, known, iv, atk, def, sta);
        return minIv <= 0 || (known && iv >= minIv);
    }
    private static String maxKmLabel() {
        synchronized (LOCK) {
            for (int i = 0; i < MAX_KMS.length; i++) if (MAX_KMS[i] == maxKm) return "Max distance from start: " + MAX_KM_LABELS[i];
            return "Max distance from start: " + MAX_KM_LABELS[0];
        }
    }
    /** A saved extra wait if it is one of EXTRA_MINS, else the default. */
    static int extraMin(String raw) {
        for (int m : EXTRA_MINS) if (String.valueOf(m).equals(raw)) return m;
        return DEFAULT_EXTRA_MIN;
    }
    private static String extraLabel() {
        synchronized (LOCK) { return "Extra wait after cooldown: " + (extraMin == 0 ? "None" : "+" + extraMin + " min"); }
    }
    private static String gapLabel() {
        synchronized (LOCK) {
            for (int i = 0; i < GAPS.length; i++) if (GAPS[i] == gapSeconds) return "Time between teleports: " + GAP_LABELS[i];
            return "Time between teleports: " + GAP_LABELS[0];
        }
    }
    /** The dex numbers of a comma list, ignoring anything that isn't one (1..2000), at most MAX_SPECIES. */
    static java.util.TreeSet<Integer> parseSpecies(String raw) {
        java.util.TreeSet<Integer> ids = new java.util.TreeSet<>();
        if (raw == null || raw.length() > 10_000) return ids;
        for (String token : raw.split(",")) {
            if (ids.size() >= MAX_SPECIES) break;
            String t = token.trim();
            if (!t.matches("[1-9][0-9]{0,3}")) continue;
            int id = Integer.parseInt(t);
            if (id <= 2000) ids.add(id);
        }
        return ids;
    }
    static String speciesList() {
        synchronized (LOCK) { return ShundoSpeciesFilter.list(species); }
    }
    static String excludedList() {
        synchronized (LOCK) { return ShundoSpeciesFilter.list(excluded); }
    }
    // The species picker's save: drops queued spawns of species no longer wanted and re-reads the feeds
    // now, so spawns of newly added species come in without waiting for the next poll.
    static void setSpecies(String value) {
        int count;
        synchronized (LOCK) {
            species.clear(); species.addAll(parseSpecies(value)); count = species.size();
            pogoNote = "";
            if (count > 0) candidates.values().removeIf(t -> !species.contains(t.dex));
            nextPogo = 0; pogoTurn = 0;
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        Control.event("shundo-sniper", "species " + (count == 0 ? "all" : count + " selected"));
    }
    // The exclude picker's save: applies the player's edits, since a catch can exclude a family while the
    // picker is open. Otherwise like setSpecies, and gives up a walk to a species just excluded.
    // False, with nothing changed, when the list would get too long.
    static boolean editExcluded(String opened, String saved) {
        int count;
        synchronized (LOCK) {
            if (!filter.editExcluded(parseSpecies(opened), parseSpecies(saved))) return false;
            count = excluded.size();
            pogoNote = "";
            candidates.values().removeIf(t -> excluded.contains(t.dex));
            if (walk != null && destination != null && excluded.contains(destination.dex)) {
                walk.cancel(Control.engine); walk = null; destination = null;
            }
            nextPogo = 0; pogoTurn = 0;
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        Control.event("shundo-sniper", "excluded species " + count);
        return true;
    }
    // Under LOCK, after a confirmed catch: excludes the family; returns what to add to the result line.
    private static String excludeCaughtFamily(int dex) {
        if (!excludeCaught) return "";
        if (!filter.excludeFamily(dex)) {
            Control.event("shundo-sniper", "exclude list full, family of #" + dex + " not added");
            return " · not excluded, the list is full";
        }
        candidates.values().removeIf(t -> excluded.contains(t.dex));
        main.post(Control::saveSettings);  // it takes Control's lock, which must not be taken under LOCK
        Control.event("shundo-sniper", "excluded the family of #" + dex);
        return " · family excluded";
    }
    // The Min IV picker's save: queued spawns below a raised floor were listed by the feeds without their IV
    // kept, so the queue is dropped and the feeds read again now with the new floor.
    static void setMinIv(int value, Runnable after) {
        synchronized (LOCK) {
            if (minIv == value) { if (after != null) after.run(); return; }
            if (catchNonShiny && value < minIv) offerPassed();
            minIv = value; candidates.clear();
            pogoNote = "";
            nextPogo = 0; pogoTurn = 0;
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        if (after != null) after.run();
        Control.event("shundo-sniper", "min iv " + (value == 0 ? "any" : value + "%"));
    }
    static void setExactIv(String normalized, Runnable after) {
        synchronized (LOCK) {
            if (exactIv.equals(normalized)) { if (after != null) after.run(); return; }
            if (catchNonShiny) offerPassed();
            exactIv = normalized;
            exactIvPattern = PogoFeedFilters.parseExactIv(normalized);
            candidates.clear();
            pogoNote = "";
            nextPogo = 0; pogoTurn = 0;
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        if (after != null) after.run();
        Control.event("shundo-sniper", "exact iv " + (normalized.isEmpty() ? "off" : normalized));
    }
    private static String berries() {
        synchronized (LOCK) { return berryOverride; }
    }
    private static void selectBerry(int id) {
        synchronized (LOCK) {
            String next = BerryPriority.select(berryOverride, id, BerryPriority::validVgpId);
            if (next.equals(berryOverride)) return;
            berryOverride = next;
        }
        Control.saveSettings();
    }
    // Under LOCK, including when importing settings. A held encounter already has a real ID.
    private static void applyEncounterIdOnly(boolean on) {
        if (encounterIdOnly == on) return;
        encounterIdOnly = on;
        if (on) {
            candidates.values().removeIf(t -> t.spot);
            if (destination != null && destination.spot) {
                if (walk != null) walk.cancel(Control.engine);
                walk = null; destination = null;
            }
            if (target != null && target.spot && !holding && !go) done("Skipped spawn without an encounter ID");
        }
        if (enabled && target == null && destination == null) status = looking();
    }
    // Under LOCK: which PoGoCoordinates search runs next (see pogoSpecies).
    private static int pogoTurn;
    /**
     * The species for the next PoGoCoordinates search: empty for all species, null to skip (none of the
     * chosen species is searchable). The service caps each search (25 for VIP), so with a few species
     * each search asks for one of them in turn and gets its own full share; with many, up to 100 per
     * search, in turn.
     */
    static List<Integer> pogoSpecies() {
        synchronized (LOCK) {
            List<Integer> ids = filter.searchIds();
            if (ids == null || ids.isEmpty()) return ids;
            int chunk = ids.size() <= 6 ? 1 : 100, chunks = (ids.size() + chunk - 1) / chunk;
            int i = Math.floorMod(pogoTurn++, chunks);
            return new ArrayList<>(ids.subList(i * chunk, Math.min(ids.size(), (i + 1) * chunk)));
        }
    }
    /** A wild Zorua copies the buddy's look, shiny flag included, so its own shininess can't be checked. */
    static final int ZORUA = 570;
    // Under LOCK: whether a spawn of this species is wanted.
    private static boolean wanted(int dex) { return (catchNonShiny || dex != ZORUA) && filter.wants(dex); }
    // Under LOCK: the idle line, naming the species filter when one is set.
    private static String looking() {
        if (filter.nothingLeft()) return "Every chosen species is excluded";
        java.util.TreeSet<Integer> left = filter.remaining();
        if (!catchNonShiny && left.size() == 1 && left.first() == ZORUA) return "Zorua needs \"Catch non-shiny too\"";
        String within = maxKm > 0 ? " within " + maxKm + " km" : "";
        String iv = ivWords();
        return species.isEmpty() ? "Looking for " + iv + "Pokémon" + within
            : left.size() == 1 ? "Looking for " + iv + cachedName(left.first()) + within
            : "Looking for " + iv + "Pokémon (" + left.size() + " species)" + within;
    }
    // A species name only if the table is already loaded (this runs on the main thread too).
    private static String cachedName(int dex) {
        JSONObject names = speciesNames;
        String name = names == null ? "" : names.optString(Integer.toString(dex), "");
        return name.isEmpty() ? "#" + dex : name;
    }
    private static String startLabel() { return enabled ? "Stop Shiny Sniper" : "Start Shiny Sniper"; }
    private static String speciesLabel() {
        synchronized (LOCK) { return "Species: " + (species.isEmpty() ? "All" : species.size() + " selected"); }
    }
    private static String excludedLabel() {
        synchronized (LOCK) { return "Exclude species: " + (excluded.isEmpty() ? "None" : excluded.size() + " selected"); }
    }
    public static boolean active() { return enabled; }
    private static boolean walkingLocked() { return destination == null && target == null ? walkToTargets : walkingTarget; }
    static boolean pausesVgp() { synchronized (LOCK) { return enabled && !walkingLocked(); } }
    // Another catch can finish before a queued sighting becomes our destination. Match the
    // exact encounter, so a second spawn of the same species nearby stays eligible.
    static void noteWildCatch(String rawId, long despawn) {
        if (!enabled) return;
        String id = ShundoPacing.encounterId(rawId);
        if (id == null) return;
        synchronized (LOCK) {
            if (!enabled || !walkingLocked()) return;
            long now = System.currentTimeMillis();
            attempted.put(id, despawn > now ? despawn : now + TRIED_UNKNOWN_MS);
            if (attempted.size() % 128 == 0) pruneTried(now);
            passed.removeIf(t -> id.equals(t.encounter));
            candidates.remove(id);
            if (destination != null && id.equals(destination.encounter)) {
                if (walk != null) walk.cancel(Control.engine);
                walk = null; destination = null; status = looking();
            } else if (target != null && !go && id.equals(target.encounter)) {
                done(target.name + " · already caught");
            }
        }
    }
    /** The card's black screen: it covers the game (PGRazor's overlays stay on top) while the sniper runs. */
    private static volatile boolean dark;
    static boolean dark() { return dark && enabled; }
    static void setDark(boolean on) {
        if (on && !enabled) on = false;
        if (dark == on) return;
        dark = on;
        Control.event("shundo-sniper", "black screen " + (on ? "ON" : "OFF"));
    }

    /** Transport slot 19: request, held target, keep-IV floor, background filter, and optional berry override. */
    public static String config() {
        synchronized (LOCK) {
            if (!enabled) return "S1|0|0|0|0|-1|0";
            Target selected = target;
            if (selected == null && walkingTarget) selected = destination;
            if (selected == null) return "S1|0|0|0|1|-1|0";
            long check = target == null ? 0 : request;
            int send = target != null && go ? 1 : 0;
            int keep = catchNonShiny ? PogoFeedFilters.effectiveMinIv(minIv, exactIvPattern) : -1;
            int bg = backgroundsOnly ? 1 : 0;
            String targetConfig = selected.spot
                ? String.format(Locale.US, "S2|%d|%d|%.7f|%.7f|%d|1|%d|%d|%d", check, selected.dex, selected.lat, selected.lon, send, keep, bg, spotFloor(selected))
                : "S1|" + check + "|" + selected.encounter + "|" + send + "|1|" + keep + "|" + bg;
            return check == 0 || berryOverride.isEmpty() ? targetConfig : targetConfig + "|B=" + berryOverride;
        }
    }

    static void setCatchNonShiny(boolean on) {
        synchronized (LOCK) {
            if (catchNonShiny == on) return;
            catchNonShiny = on;
            if (on) { offerPassed(); candidates.clear(); nextPogo = 0; }
            else if (target != null && holding && !targetShiny && !go) { pass(); done(target.name + " · let go"); }
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        Control.event("shundo-sniper", "catch non-shiny " + (on ? "ON" : "OFF"));
    }
    static void setBackgroundsOnly(boolean on) {
        synchronized (LOCK) {
            if (backgroundsOnly == on) return;
            backgroundsOnly = on;
            if (!on) { offerPassed(); candidates.clear(); nextPogo = 0; }
            else if (target != null && holding && !targetBackground && !go) { pass(); done(target.name + " · let go"); }
            if (enabled && target == null && destination == null) status = looking();
        }
        Control.saveSettings();
        Control.event("shundo-sniper", "backgrounds only " + (on ? "ON" : "OFF"));
    }
    private static int spotFloor(Target t) { return 100; }
    static boolean runningOrPending() {
        synchronized (LOCK) { return enabled || resumeAt != 0; }
    }
    private static void pass() { passed.addLast(target); while (passed.size() > MAX_TRIED_PLACES) passed.removeFirst(); }
    private static void offerPassed() {
        for (Target t : passed) {
            attempted.remove(t.encounter);
            triedPlaces.removeIf(place -> (int) place[0] == t.dex && place[1] == t.lat && place[2] == t.lon);
        }
        passed.clear(); saveTried();
    }
    private static String checkedNote(String message) {
        if (message.equals("No background")) return "shiny, no background";
        if (message.equals("Below Min IV or no background")) return "below Min IV or no background";
        if (message.equals("Below Min IV")) return "below Min IV";
        return message;
    }
    private static String held() { return (targetShiny ? "Shiny " : "") + target.name + (targetBackground ? " (background)" : "") + (targetShiny ? "!" : ":"); }

    static void setEnabled(Context context, boolean on) {
        if(on&&!Control.desiredEnabled()){Toast.makeText(context,Control.NEEDS_SPOOFING,Toast.LENGTH_SHORT).show();return;}
        if(on&&AutoRaid.running()){Toast.makeText(context,"Stop Auto-Raid first.",Toast.LENGTH_SHORT).show();return;}
        if(on&&AutoRocket.running()){Toast.makeText(context,"Stop Auto Rocket first.",Toast.LENGTH_SHORT).show();return;}
        if(on&&AutoMax.running()){Toast.makeText(context,"Stop Auto Max first.",Toast.LENGTH_SHORT).show();return;}
        if(on&&AutoGym.running()){Toast.makeText(context,"Stop Auto Gym first.",Toast.LENGTH_SHORT).show();return;}
        if(on&&StampRally.running()){Toast.makeText(context,"Stop PokéStop Tour first.",Toast.LENGTH_SHORT).show();return;}
        synchronized (LOCK) {
            resumeAt = 0;  // pressing Start or closing the card replaces a pending automatic start
            if (on == enabled) return;
            if (on) { app = context.getApplicationContext(); startLocked(); }
            else { enabled = false; resetRunLocked(); status = ""; stopWorker(); }
        }
        Control.event("shundo-sniper", on ? "ON" : "OFF");
    }

    // Under LOCK: forget the spawn in progress and every timer, as a fresh start does.
    private static void resetRunLocked() {
        dark = false; readinessWait = "";
        pogoNote = "";
        holding = go = targetShiny = targetBackground = false; targetSince = 0;
        if (walk != null) walk.cancel(Control.engine);
        walk = null; destination = target = null;
        candidates.clear(); nextPick = nextPogo = 0;
        startLat = startLon = Double.NaN; startAt = 0;
    }

    // Under LOCK, with app set: what pressing Start does.
    private static void startLocked() {
        enabled = true; resetRunLocked();
        status = looking();
        overlayShown = true;
        if (!triedLoaded) { triedLoaded = true; loadTried(System.currentTimeMillis()); }
        pogo = new PogoFeedClient(LiveFeedSession.pogoCoordinates(app));
        worker = Executors.newSingleThreadScheduledExecutor();
        worker.scheduleWithFixedDelay(ShundoSniper::tick, 0, 1, TimeUnit.SECONDS);
    }

    // When the map gets stuck the sniper stops, then starts again by itself after a random 5 to 10 minutes,
    // as pressing Start does (that brings the map back). 0 = no automatic start pending.
    static final long RESUME_MIN_MS = 5 * 60_000L, RESUME_MAX_MS = 10 * 60_000L;
    private static long resumeAt;

    /** The wait before the automatic start: RESUME_MIN_MS..RESUME_MAX_MS for random in [0, 1). */
    static long resumeDelay(double random) {
        double r = random < 0 || random >= 1 || Double.isNaN(random) ? 0.5 : random;
        return RESUME_MIN_MS + (long) (r * (RESUME_MAX_MS - RESUME_MIN_MS));
    }

    private static void resumeLater(long delay) {
        main.postDelayed(() -> {
            Context context;
            synchronized (LOCK) {
                if (resumeAt == 0 || enabled || System.currentTimeMillis() < resumeAt - 1000) return;
                resumeAt = 0; context = app;
            }
            if (context == null) return;
            Control.event("shundo-sniper", "RESUME after stuck map");
            setEnabled(context, true);
        }, delay);
    }

    // Under LOCK: stops the feed worker and its network clients.
    private static void stopWorker() {
        if (worker != null) worker.shutdownNow();
        if (pogo != null) pogo.cancel();
        worker = null; pogo = null;
        lastMissingSeen = new HashSet<>(); lastMissingLat = lastMissingLon = Double.NaN;
        emptyStops.reset();
    }

    /** Native "shundo-sniper" events for the spawn being checked. */
    public static void publish(String detail) {
        try {
            JSONObject o = new JSONObject(detail);
            if ("blocked".equals(o.optString("phase"))) { blockedToast(o.optString("what")); return; }
            synchronized (LOCK) {
                if (target == null || o.optLong("request") != request) return;
                String phase = o.optString("phase"), name = target.name, message = o.optString("message");
                switch (phase) {
                    case "throttle": case "refresh-failed": case "blocked": case "block-unavailable": case "probe": case "probe-error": case "spawn": return;  // diagnostics, not a result
                    case "matched": {
                        // A spot's real encounter id: never check it again from a feed that has ids.
                        String id = ShundoPacing.encounterId(o.optString("id"));
                        if (id != null) { attempted.put(id, target.expiresAt > 0 ? target.expiresAt : System.currentTimeMillis() + TRIED_UNKNOWN_MS); candidates.remove(id); saveTried(); }
                        return;
                    }
                    case "not-hundo": missed++; done(name + " " + ivs(o) + " · not the " + spotFloor(target) + "% IV one"); return;
                    case "looking": targetSince = System.currentTimeMillis(); status = "Checking " + name + " (" + target.source + ")"; return;
                    case "shiny": {
                        targetShiny = true; targetBackground = o.optBoolean("background"); shinies++; holding = true; go = false; targetSince = System.currentTimeMillis();
                        status = held() + " Waiting for cooldown"; return;
                    }
                    case "keep": {
                        checked++; targetShiny = false; targetBackground = o.optBoolean("background");
                        if (!catchNonShiny || (o.optBoolean("zorua") && !wanted(ZORUA))) { pass(); done(name + " " + ivs(o) + " · not shiny"); return; }
                        holding = true; go = false; targetSince = System.currentTimeMillis(); status = held() + " Waiting for cooldown"; return;
                    }
                    case "checked": checked++; lastMissingSeen = new HashSet<>(); lastMissingLat = lastMissingLon = Double.NaN; emptyStops.reset(); pass(); done(name + " " + ivs(o) + " · " + checkedNote(message)); return;
                    case "caught": caught++; done(name + (targetShiny ? " · shiny, caught (" : " · caught (") + message + ")"
                        + excludeCaughtFamily(o.optInt("species") == ZORUA ? ZORUA : target.dex)); return;
                    case "fled": done(name + (targetShiny ? " · shiny, " : " · ") + message.toLowerCase(Locale.US)); return;
                    case "missing": {
                        // A direct refusal tells us nothing about whether the map loaded.
                        if (o.optInt("closed_replies", 0) > 0) {
                            missed++;
                            done(name + " · encounter closed repeatedly");
                            return;
                        }
                        Set<String> seen = new HashSet<>();
                        JSONArray ids = o.optJSONArray("ids");
                        for (int i = 0; ids != null && i < ids.length(); i++) seen.add(ids.optString(i));
                        boolean moved = CooldownState.valid(lastMissingLat, lastMissingLon)
                            && CooldownState.distance(lastMissingLat, lastMissingLon, target.lat, target.lon) > 1;
                        boolean stuck = moved && !seen.isEmpty() && !java.util.Collections.disjoint(seen, lastMissingSeen);
                        // An empty map has no ids to compare, so the check above cannot see it: count those stops.
                        boolean empty = emptyStops.missed(o.optInt("seen", seen.size()), o.optInt("scans"));
                        lastMissingSeen = seen; lastMissingLat = target.lat; lastMissingLon = target.lon;
                        missed++;
                        done(name + " · not found here");
                        if ((stuck || empty) && app != null) {
                            enabled = false; resetRunLocked(); stopWorker();
                            long delay = resumeDelay(Math.random());
                            resumeAt = System.currentTimeMillis() + delay;
                            status = "Map stuck. Starting again at " + android.text.format.DateFormat.getTimeFormat(app).format(new java.util.Date(resumeAt)) + ".";
                            Control.event("shundo-sniper", (stuck ? "OFF: game not following teleports" : "OFF: map not loading") + "; resume in " + delay / 1000 + " s");
                            resumeLater(delay);
                        } else if (stuck || empty) {
                            enabled = false; stopWorker();
                            status = stuck ? "Stopped: the game stopped following teleports. Restart Pokémon GO, then turn Shiny Sniper on again."
                                : "Stopped: the map stopped loading Pokémon. Restart Pokémon GO, then turn Shiny Sniper on again.";
                            Control.event("shundo-sniper", stuck ? "OFF: game not following teleports" : "OFF: map not loading");
                        }
                        return;
                    }
                    default: done(name + " · " + (message.isEmpty() ? phase : message));
                }
            }
        } catch (Exception ignored) {}
    }
    private static long lastBlockedToast;
    // A tap the player made on the map while the sniper runs was ignored: say so, at most every 3 s.
    private static void blockedToast(String what) {
        long now = System.currentTimeMillis();
        if (app == null || now - lastBlockedToast < 3000) return;
        lastBlockedToast = now;
        String thing = "pokestop".equals(what) ? "PokéStop" : "gym".equals(what) ? "Gym" : "Pokémon";
        main.post(() -> Toast.makeText(app, "Shiny Sniper is running: " + thing + " taps are blocked. Stop it from its card to play.",
            Toast.LENGTH_SHORT).show());
    }
    private static String ivs(JSONObject o) {
        JSONArray iv = o.optJSONArray("iv");
        return iv == null || iv.length() != 3 ? "" : iv.optInt(0) + "/" + iv.optInt(1) + "/" + iv.optInt(2);
    }
    // Under LOCK: the check is over; the next target waits a moment for the game to settle.
    private static void done(String line) {
        recent.addFirst(line); while (recent.size() > RECENT) recent.removeLast();
        target = null; holding = go = targetShiny = targetBackground = false; status = looking(); nextPick = System.currentTimeMillis() + SETTLE_MS;
    }

    private static void tick() {
        try {
            synchronized (LOCK) { if (!enabled) return; }
            long now = System.currentTimeMillis();
            if (!checkReadiness()) return;
            double lat = Control.currentLatitude(), lon = Control.currentLongitude();
            synchronized (LOCK) {
                if (!enabled) return;
                // The start delay counts from when the map is ready, not from the tap.
                if (!CooldownState.valid(startLat, startLon) && CooldownState.valid(lat, lon)) { startLat = lat; startLon = lon; startAt = now + START_DELAY_MS; }
                if (destination != null) {
                    if (walk != null) advanceWalk(now, lat, lon);
                    return;
                }
                if (target != null) {
                    if (holding) {
                        // Only time the submitted catch. Waiting for cooldown can legitimately take longer.
                        if (go && now - targetSince > RESULT_TIMEOUT_MS) {
                            enabled = false; resumeAt = 0; resetRunLocked(); stopWorker();
                            status = "Stopped. Catch result unknown. Check the game before restarting.";
                            Control.event("shundo-sniper", status);
                        } else hold(now);
                        return;
                    }
                    if (now - targetSince > RESULT_TIMEOUT_MS) done(target.name + " · no answer from the game");
                    else return;
                }
            }
            fetch(now, lat, lon);
            if (now >= nextPick) {
                // The user's minimum time between teleports, counted from the last one, and the start delay.
                long wait;
                synchronized (LOCK) {
                    if (!enabled) return;
                    wait = (walkToTargets ? startAt : Math.max(lastTeleport + gapSeconds * 1000L, startAt)) - now;
                    if (wait > 0) {
                        double[] km = {0};
                        Target next = nearest(now, lat, lon, km, null);
                        long seconds = (wait + 999) / 1000;
                        status = next == null ? (walkToTargets ? "Starting in " : "Next teleport in ") + seconds + " s"
                            : "Next: " + next.name + " · " + km(km[0]) + " away · in " + seconds + " s";
                    }
                }
                if (wait <= 0) pick(now, lat, lon);
            }
        } catch (Throwable error) {
            Control.event("shundo-sniper", "tick failed: " + error);
        }
    }

    private static boolean checkReadiness() {
        String wait = ShundoPacing.waitReason(Control.canEnable(), Control.locationKnown(), Control.active(),
                AccountProfiles.allowed(), Control.automationReady());
        if (!wait.equals(readinessWait)) {
            readinessWait = wait;
            Control.event("shundo-sniper", wait.isEmpty() ? "readiness restored" : wait);
        }
        return wait.isEmpty();
    }

    // Under LOCK: a held shiny is caught once the cooldown estimate where it is (the player stays put)
    // reaches zero. An open encounter outlives the spawn timer, so it is held however long that takes.
    private static void hold(long now) {
        if (go) return;
        long wait = Cooldown.remainingWith(extraMin * 60_000L);
        if (wait <= 0) { go = true; targetSince = now; status = held() + " Catching…"; return; }
        long seconds = (wait + 999) / 1000;
        status = String.format(Locale.US, "%s Catching in %d:%02d (cooldown)", held(), seconds / 60, seconds % 60);
    }

    // Network on the worker thread, outside LOCK. Each feed keeps its own pace and backoff.
    // Sets the PoGoCoordinates status line and sends it to the built-in run log when it changes,
    // so fetch outcomes (signed out / seen count / errors) are visible outside the sniper card.
    private static void logPogoNote(String note) {
        pogoNote = note;
        if (!note.equals(lastPogoLogged)) { lastPogoLogged = note; Control.event("shundo-sniper", note); }
    }
    private static void fetch(long now, double lat, double lon) {
        PogoFeedClient pogoClient; int ivFloor, ivCeil; String exact;
        synchronized (LOCK) {
            pogoClient = pogo; exact = exactIvPattern != null ? exactIv : "";
            if (exactIvPattern != null) {
                ivFloor = PogoFeedFilters.exactIvFloor(exactIvPattern);
                ivCeil = PogoFeedFilters.exactIvCeiling(exactIvPattern);
            } else {
                ivFloor = minIv; ivCeil = 100;
            }
        }
        if (pogoClient != null && now >= nextPogo) {
            nextPogo = now + POGO_MS;
            // All species: nearest first within 1000 km. Chosen species: the service filters them, worldwide.
            // With a distance limit, both search only that far from the start, so every result (each costs a
            // reveal before its coordinates are known) can be used. Coordinates stay hidden until revealed.
            try {
                if (!pogoClient.signedIn()) { logPogoNote("PoGoCoordinates: sign in under Feeds"); nextPogo = now + RETRY_MS; return; }
                List<Integer> ids = pogoSpecies();
                if (ids == null) { logPogoNote("PoGoCoordinates: chosen species not searchable"); return; }
                double centerLat = lat, centerLon = lon; int limitKm;
                synchronized (LOCK) {
                    limitKm = maxKm;
                    if (limitKm > 0 && CooldownState.valid(startLat, startLon)) { centerLat = startLat; centerLon = startLon; }
                }
                PogoFeedData.Snapshot s;
                if (ids.isEmpty() && ivCeil >= 100 && exact.isEmpty()) s = pogoClient.fetch(centerLat, centerLon, limitKm > 0 ? Math.min(limitKm, 1000) : 1000, ivFloor);
                else {
                    // Exact IV goes to the server as raw a/d/s (as Feeds does): a percent band returns only
                    // the nearest ~25 in band, so an exact pattern almost never appears in the page.
                    double radius = ids.isEmpty() ? (limitKm > 0 ? Math.min(limitKm, 1000) : 1000)
                        : (limitKm > 0 ? Math.min(limitKm, 1000) : Double.POSITIVE_INFINITY);
                    s = pogoClient.fetch(centerLat, centerLon, radius, PogoFeedFilters.forSearch(exact, ivFloor, ivCeil, ids));
                }
                int added = 0, raw = 0, withStats = 0, withComponents = 0;
                for (PogoFeedData.Entry e : s.entries) {
                    if (e.kind == PogoFeedData.Kind.POKEMON) { raw++; if (e.hasStats) withStats++; if (e.attrs.hasIvComponents()) withComponents++; }
                    boolean ok; synchronized (LOCK) { ok = ivOk(e.hasStats, e.iv, e.attrs.atkIv, e.attrs.defIv, e.attrs.staIv); }
                    if (e.kind == PogoFeedData.Kind.POKEMON && ok && wanted(e.dexId)) added += add(e.id, e.dexId, speciesName(e.dexId, e.name), "PoGoCoordinates", e.lat, e.lon, e.expiresAt, e.revealCode);
                }
                // Internal comparison vs Feeds: what the service returned (raw) vs what our IV rule kept (ok).
                Control.event("shundo-sniper", "feed raw=" + raw + " stats=" + withStats + " components=" + withComponents + " ok=" + added + " | " + s.note.replace('\n', ' '));
                logPogoNote("PoGoCoordinates: " + added + " seen" + (ids.size() == 1 ? " (" + speciesName(ids.get(0), "#" + ids.get(0)) + ")" : ""));
            } catch (PogoFeedClient.FeedException e) {
                logPogoNote("PoGoCoordinates: " + (e.getMessage() == null ? "unavailable" : e.getMessage()));
                nextPogo = now + Math.max(POGO_MS, e.retryAfterMs);
            } catch (Exception e) { logPogoNote("PoGoCoordinates: unavailable"); nextPogo = now + RETRY_MS; }
        }
    }
    /** The species name from the bundled list (the feeds sometimes send only "#517"), else the feed's. */
    static String speciesName(int dex, String fallback) {
        JSONObject names = speciesNames;
        Context assets = app != null ? app : Control.application();   // Hot raids uses this with the sniper off
        if (names == null && assets != null) {
            try (java.io.InputStream in = PgAssets.open(assets, "pgrazor/map-icons/pokemon-names.json")) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[4096]; int count;
                while ((count = in.read(buffer)) != -1 && bytes.size() <= 2 * 1024 * 1024) bytes.write(buffer, 0, count);
                speciesNames = names = new JSONObject(bytes.toString("UTF-8"));
            } catch (Exception ignored) { speciesNames = names = new JSONObject(); }
        }
        String name = names == null || dex <= 0 ? "" : names.optString(Integer.toString(dex), "");
        return name.isEmpty() ? fallback : name;
    }
    // Under LOCK: forgets spawns whose despawn (plus a grace period) has passed.
    private static void pruneTried(long now) {
        attempted.values().removeIf(expires -> expires + TRIED_GRACE_MS < now);
    }
    // Under LOCK: "<encounter id> <despawn ms>" per line, written to a temp file and renamed into place.
    private static void saveTried() {
        if (app == null) return;
        java.io.File file = AccountProfiles.file(app, TRIED_FILE), temp = new java.io.File(file.getPath() + ".tmp");
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Long> e : attempted.entrySet()) out.append(e.getKey()).append(' ').append(e.getValue()).append('\n');
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(temp)) {
            stream.write(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException e) { return; }
        if (!temp.renameTo(file)) temp.delete();
    }
    // Under LOCK: reads the saved list, keeping only well-formed, unexpired entries.
    private static void loadTried(long now) {
        java.io.File file = AccountProfiles.file(app, TRIED_FILE);
        if (!file.isFile() || file.length() > 1_000_000) return;
        try {
            String text = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                String[] part = line.trim().split(" ");
                if (part.length != 2 || ShundoPacing.encounterId(part[0]) == null) continue;
                try { attempted.put(part[0], Long.parseLong(part[1])); } catch (NumberFormatException ignored) { }
            }
        } catch (java.io.IOException ignored) { }
        pruneTried(now);
    }
    // Under LOCK: whether a located spawn is past the max distance from the start (unknown start: not).
    private static boolean outOfRange(double lat, double lon) {
        return maxKm > 0 && CooldownState.valid(startLat, startLon) && CooldownState.valid(lat, lon)
            && CooldownState.distance(startLat, startLon, lat, lon) > maxKm;
    }
    private static int add(String id, int dex, String name, String source, double lat, double lon, long expiresAt, String revealCode) {
        return add(id, dex, name, source, lat, lon, expiresAt, revealCode, ShundoPacing.Timer.fromFeed(null, expiresAt));
    }
    private static int add(String id, int dex, String name, String source, double lat, double lon,
                           long expiresAt, String revealCode, ShundoPacing.Timer timer) {
        String encounter = ShundoPacing.encounterId(id);
        if (encounter == null) return 0;
        synchronized (LOCK) {
            if (attempted.containsKey(encounter)) return 0;  // already checked; a feed refresh lists it again
            if (!wanted(dex)) return 0;
            Target known = candidates.get(encounter);
            if (known != null) {
                if (timer.replaces(known.timer, known.expiresAt, expiresAt)) {
                    known.expiresAt = expiresAt;
                    known.timer = timer;
                }
                if (!known.located() && CooldownState.valid(lat, lon)) { known.lat = lat; known.lon = lon; }
                if (known.located() && outOfRange(known.lat, known.lon)) { candidates.remove(encounter); return 0; }
                return 1;
            }
            if (outOfRange(lat, lon)) return 0;  // neither queued nor counted: the sniper won't go there
            if (candidates.size() >= MAX_CANDIDATES) return 0;
            Target added = new Target(id, encounter, dex, name == null || name.isEmpty() ? "Pokémon" : name, source, lat, lon, expiresAt, revealCode);
            added.timer = timer;
            if (added.located()) {
                if (triedHere(added)) return 0;  // checked already as a spot
                candidates.values().removeIf(t -> t.spot && sameSpawn(t, added));  // the id is the better lead
            }
            candidates.put(encounter, added);
            return 1;
        }
    }
    /** Two leads for one spawn: same species, within 50 m, despawning within three minutes of each other. */
    static boolean sameSpawn(Target a, Target b) {
        return a.dex == b.dex && (a.expiresAt <= 0 || b.expiresAt <= 0 || Math.abs(a.expiresAt - b.expiresAt) <= SAME_SPAWN_MS)
            && CooldownState.distance(a.lat, a.lon, b.lat, b.lon) <= SAME_SPAWN_KM;
    }
    // Under LOCK: whether the sniper already went to this spawn (by place, for leads without a shared id).
    private static boolean triedHere(Target t) {
        long now = System.currentTimeMillis();
        triedPlaces.removeIf(p -> p[3] + TRIED_GRACE_MS < now);
        for (double[] p : triedPlaces)
            if ((int) p[0] == t.dex && CooldownState.distance(p[1], p[2], t.lat, t.lon) <= SAME_SPAWN_KM
                && (t.expiresAt <= 0 || Math.abs((long) p[3] - t.expiresAt) <= SAME_SPAWN_MS)) return true;
        return false;
    }

    // The nearest unchecked spawn with time left to reach and check it.
    // None located yet: reveal one PoGoCoordinates row (they come nearest first) when its quota allows.
    private static void pick(long now, double lat, double lon) {
        Target best, locked; double bestKm; boolean walking;
        synchronized (LOCK) {
            if (!enabled || destination != null || target != null) return;
            walking = walkToTargets;
            if (walking && Control.engine.speedKmh == 0) {
                status = "Walking paused · increase speed to continue";
                return;
            }
            double[] km = {0}; Target[] reveal = {null};
            best = nearest(now, lat, lon, km, reveal); bestKm = km[0]; locked = reveal[0];
            if (best == null) {
                status = looking();
                if (locked == null) return;
            } else {
                walkingTarget = walking;
                destination = best;
            }
        }
        if (best == null) { reveal(locked); return; }
        main.post(() -> travel(best, bestKm, walking));
    }

    private static void travel(Target chosen, double km, boolean walking) {
        boolean ready = checkReadiness();
        boolean busy = walking && (Control.engine.walking || Control.gameRoutesRunning() || Control.automationPlanning());
        synchronized (LOCK) {
            // The player can stop, restart, or change settings while this is queued on the UI thread.
            if (destination != chosen) return;
            if (!ready || busy || walking != walkToTargets || candidates.get(chosen.encounter) != chosen
                    || (walking && !ShundoWalk.reachable(km, Control.engine.speedKmh,
                        System.currentTimeMillis(), chosen.expiresAt, MIN_LEFT_MS))) {
                destination = null;
                if (busy) status = "Waiting for the current walk or route to finish";
                return;
            }
        }
        // Control saves location under its own lock. Never call it with LOCK held.
        if (walking) Control.walkRoute(new double[][]{{chosen.lat, chosen.lon}});
        else Control.teleport(chosen.lat, chosen.lon);
        long now = System.currentTimeMillis();
        ShundoWalk leg = walking ? new ShundoWalk(Control.engine.routeGeneration(), chosen.expiresAt) : null;
        synchronized (LOCK) {
            if (destination != chosen) {
                if (leg != null) leg.cancel(Control.engine);
                return;
            }
            targetKm = km;
            if (walking) {
                walk = leg;
                status = "Walking to " + chosen.name + " · " + km(km);
            } else {
                lastTeleport = now;
                beginCheck(now);
            }
        }
        Control.event("shundo-sniper", String.format(Locale.US, "%s %s %s %.6f,%.6f from %s, %.1f km, %s left timer=%s",
            walking ? "walk" : "target", chosen.encounter, chosen.name, chosen.lat, chosen.lon, chosen.source, km,
            chosen.expiresAt > 0 ? (chosen.expiresAt - now) / 1000 + " s" : "unknown", chosen.timer.name().toLowerCase(Locale.US)));
    }

    // Under LOCK. Manual movement or a replacement route takes precedence over the sniper.
    private static void advanceWalk(long now, double lat, double lon) {
        switch (walk.state(Control.engine, now)) {
            case INTERRUPTED:
                enabled = false; resetRunLocked(); stopWorker();
                status = "Stopped because movement changed";
                break;
            case EXPIRED:
                walk.cancel(Control.engine);
                status = "Skipped " + destination.name + " · out of time";
                candidates.remove(destination.encounter);
                walk = null; destination = null;
                break;
            case WALKING:
                double left = CooldownState.distance(lat, lon, destination.lat, destination.lon);
                status = Control.engine.speedKmh == 0 ? "Walking paused · increase speed to continue"
                    : "Walking to " + destination.name + " · " + (left < 1 ? Math.round(left * 1000) + " m" : km(left));
                break;
            case ARRIVED:
                beginCheck(now);
                break;
        }
    }

    // Only an arrival consumes a sighting and starts the native encounter timeout.
    private static void beginCheck(long now) {
        target = destination; destination = null; walk = null;
        request++; targetSince = now; visits++;
        candidates.remove(target.encounter);
        long expiry = target.expiresAt > 0 ? target.expiresAt : now + TRIED_UNKNOWN_MS;
        attempted.put(target.encounter, expiry);
        triedPlaces.addLast(new double[]{target.dex, target.lat, target.lon, expiry});
        while (triedPlaces.size() > MAX_TRIED_PLACES) triedPlaces.removeFirst();
        pruneTried(now);
        // Walks arrive on the worker. Teleports arrive on the UI thread, so queue their disk write.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            worker.execute(() -> { synchronized (LOCK) { saveTried(); } });
        } else saveTried();
        status = String.format(Locale.US, "Checking %s (%s, %.1f km)", target.name, target.source, targetKm);
    }
    // Give confirmed wild deadlines under five minutes priority after all travel checks.
    private static boolean prefer(Target t, double km, Target best, double bestKm, long now) {
        if (best == null) return true;
        long urgent = now + 5 * 60_000L;
        long a = t.timer == ShundoPacing.Timer.REPORTED && t.expiresAt <= urgent ? t.expiresAt : Long.MAX_VALUE;
        long b = best.timer == ShundoPacing.Timer.REPORTED && best.expiresAt <= urgent ? best.expiresAt : Long.MAX_VALUE;
        return a == b ? km < bestKm : a < b;
    }
    // Under LOCK: drops spawns that can no longer be used and returns the preferred target, its distance
    // in km[0]. reveal, when given, gets the first PoGoCoordinates row whose location is still hidden.
    private static Target nearest(long now, double lat, double lon, double[] km, Target[] reveal) {
        Target best = null, spot = null; double bestKm = Double.MAX_VALUE, spotKm = Double.MAX_VALUE;
        for (Iterator<Target> it = candidates.values().iterator(); it.hasNext(); ) {
            Target t = it.next();
            if (attempted.containsKey(t.encounter) || !wanted(t.dex) || (t.expiresAt > 0 && t.expiresAt - now < MIN_LEFT_MS)) { it.remove(); continue; }
            if (!t.located()) { if (reveal != null && reveal[0] == null && t.revealCode != null) reveal[0] = t; continue; }
            // Kept rather than dropped, so raising the limit during a run brings it back.
            if (maxKm > 0 && CooldownState.valid(startLat, startLon) && CooldownState.distance(startLat, startLon, t.lat, t.lon) > maxKm) continue;
            double d = CooldownState.distance(lat, lon, t.lat, t.lon);
            if (walkToTargets) {
                if (!ShundoWalk.reachable(d, Control.engine.speedKmh, now, t.expiresAt, MIN_LEFT_MS)) continue;
                // Walking time dominates the extra map wait for a spot without an encounter ID.
                if (d < bestKm) { bestKm = d; best = t; }
                continue;
            }
            // A spawn listed with its encounter id is checked in about 2 s wherever it is; a spot has to wait
            // about 30 s for the map. So the nearest one with an id goes before any spot.
            if (t.spot) { if (d < spotKm) { spotKm = d; spot = t; } }
            else if (d < bestKm) { bestKm = d; best = t; }
        }
        if (best == null) { best = spot; bestKm = spotKm; }
        km[0] = bestKm;
        return best;
    }
    static String km(double km) { return km < 100 ? String.format(Locale.US, "%.1f km", km) : String.format(Locale.US, "%,.0f km", km); }
    private static void reveal(Target t) {
        PogoFeedClient client; synchronized (LOCK) { client = pogo; }
        if (client == null || client.revealWaitMs() > 0) return;
        try {
            double[] ll = client.revealOne(t.encounter, t.revealCode);
            synchronized (LOCK) {
                if (client != pogo || candidates.get(t.encounter) != t) return;
                if (ll != null && ll.length == 2 && CooldownState.valid(ll[0], ll[1])) { t.lat = ll[0]; t.lon = ll[1]; }
                else candidates.remove(t.encounter);
            }
        } catch (Exception e) {
            synchronized (LOCK) { if (client != pogo) return; candidates.remove(t.encounter); }
            logPogoNote("PoGoCoordinates: couldn't reveal a location");
        }
    }

    /** Start or stop from the on-map card. */
    static void toggle(Activity activity) { setEnabled(activity, !enabled); }
    static boolean overlayShown() { return overlayShown; }
    /** The card's close button: stops the sniper if it is running and hides the card. */
    static void closeOverlay(Activity activity) { if (runningOrPending()) setEnabled(activity, false); overlayShown = false; }
    /** One line for the card: the spawn being checked (and for how long), a held Pokémon, or the idle state. */
    static String overlayStep() {
        synchronized (LOCK) {
            if (!enabled) return resumeAt != 0 || status.startsWith("Stopped") ? status : "Stopped";
            if (!readinessWait.isEmpty()) return readinessWait;
            if (target != null && !holding) {
                long s = Math.max(0, (System.currentTimeMillis() - targetSince) / 1000);
                // How far the player now is from where this run started.
                String away = CooldownState.valid(startLat, startLon) ? km(CooldownState.distance(startLat, startLon, target.lat, target.lon)) + " from start" : km(targetKm);
                return String.format(Locale.US, "Checking %s · %s · %d s", target.name, away, s);
            }
            return status.isEmpty() ? looking() : status;
        }
    }
    /** The card's counts: visits, checked, shiny, caught, missed. */
    static int[] overlayCounts() {
        synchronized (LOCK) { return new int[]{visits, checked, shinies, caught, missed}; }
    }

    static String overlayStats() {
        synchronized (LOCK) {
            return visits + " visits · " + checked + " checked · " + shinies + " shiny · " + caught + " caught"
                + (missed > 0 ? " · " + missed + " missed" : "");
        }
    }

    static String statusText() {
        synchronized (LOCK) {
            StringBuilder b = new StringBuilder();
            if (!status.isEmpty()) b.append(status);
            if (enabled && !pogoNote.isEmpty()) b.append('\n').append(pogoNote);
            b.append(b.length() > 0 ? "\n" : "").append("This session: checked ").append(checked).append(" · shiny ").append(shinies).append(" · caught ").append(caught);
            for (String line : recent) b.append("\n• ").append(line);
            return b.toString();
        }
    }

    static void plateauDisconnected() {}
    static final class DialogState {}
    static final class DialogSession {
        void show(Activity activity, DialogState state) { ShundoSniper.show(activity); }
        DialogState save() { return null; }
        void close() {}
    }
    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Context ui = Theme.wrap(activity);
        LinearLayout body = new LinearLayout(ui); body.setOrientation(LinearLayout.VERTICAL);
        int pad = Theme.dp(ui, 16); body.setPadding(pad, pad, pad, pad);
        // It teleports and catches far more than a player could: say so before the controls.
        TextView warning = new TextView(ui);
        warning.setText("Constant teleporting and remote catching raise the risk of an account warning or ban. Use an alt account, not your main.");
        warning.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        warning.setPadding(0, 0, 0, pad / 2);
        body.addView(warning);
        // Source: PoGoCoordinates only; its own sign-in is under Feeds. No PGRazor Discord sign-in needed.
        TextView source = new TextView(ui); source.setText("Source: PoGoCoordinates only (sign in under Feeds if asked)."); body.addView(source);
        android.widget.Button on = new android.widget.Button(ui); on.setAllCaps(false); on.setText(startLabel()); body.addView(on);
        TextView help = new TextView(ui);
        help.setText("Walks or teleports to Pokémon matching your IV filter and checks each (shiny only unless Catch non-shiny is on). Held in encounter until your cooldown ends, then caught. Autopilot can run while walking and pauses in teleport mode.");
        CheckBox catchNonShinyBox = new CheckBox(ui); catchNonShinyBox.setText("Catch non-shiny too (needed for Zorua)");
        synchronized (LOCK) { catchNonShinyBox.setChecked(catchNonShiny); }
        body.addView(help); body.addView(catchNonShinyBox);
        BerryPriorityPicker.Source berrySource = new BerryPriorityPicker.Source("Shiny Sniper berries", "Default",
            ShundoSniper::berries, ShundoSniper::selectBerry);
        android.widget.Button berryButton = new android.widget.Button(ui); berryButton.setAllCaps(false);
        Runnable updateBerries = () -> berryButton.setText("Berry override: " + berrySource.summary());
        BerryPriorityPicker berryPicker = new BerryPriorityPicker(activity, updateBerries, berrySource);
        berryButton.setOnClickListener(v -> berryPicker.show());
        updateBerries.run();
        body.addView(berryButton);
        TextView berryHelp = new TextView(ui);
        berryHelp.setText("Default tries Golden Razz, then Razz. Pick Pinap first for extra Candy. If all your choices run out, Sniper throws without a berry.");
        body.addView(berryHelp);
        CheckBox backgroundBox = new CheckBox(ui); backgroundBox.setText("Backgrounds only");
        synchronized (LOCK) { backgroundBox.setChecked(backgroundsOnly); }
        body.addView(backgroundBox);
        TextView backgroundHelp = new TextView(ui); backgroundHelp.setText("Catches only Pokémon with a location or special background."); body.addView(backgroundHelp);
        android.widget.Button speciesButton = new android.widget.Button(ui); speciesButton.setAllCaps(false);
        speciesButton.setText(speciesLabel()); body.addView(speciesButton);
        PokemonSpeciesDialog.Session editors = new PokemonSpeciesDialog.Session();
        editors.bind(SpeciesPickerDraft.Setting.SNIPER, speciesButton, activity, "Shiny Sniper species", MAX_SPECIES,
            ShundoSniper::speciesList, ShundoSniper::setSpecies, () -> speciesButton.setText(speciesLabel()), "All species (no selection)");
        android.widget.Button excludeButton = new android.widget.Button(ui); excludeButton.setAllCaps(false);
        excludeButton.setText(excludedLabel()); body.addView(excludeButton);
        editors.bindEdits(SpeciesPickerDraft.Setting.SNIPER_EXCLUDE, excludeButton, activity, "Species to exclude", MAX_SPECIES,
            ShundoSniper::excludedList, (opened, saved) -> {
                if (!editExcluded(opened, saved)) Toast.makeText(activity, "Not saved: a catch filled the exclude list. Choose at most "
                    + MAX_SPECIES + " species.", Toast.LENGTH_LONG).show();
            }, () -> excludeButton.setText(excludedLabel()), "None excluded");
        CheckBox excludeCaughtBox = new CheckBox(ui); excludeCaughtBox.setText("Exclude a species after catching it");
        synchronized (LOCK) { excludeCaughtBox.setChecked(excludeCaught); }
        body.addView(excludeCaughtBox);
        TextView excludeHelp = new TextView(ui); excludeHelp.setText("Also excludes its whole evolution family.");
        body.addView(excludeHelp);
        excludeCaughtBox.setOnCheckedChangeListener((v, checked) -> {
            synchronized (LOCK) { excludeCaught = checked; }
            Control.saveSettings();
            Control.event("shundo-sniper", "exclude caught " + (checked ? "ON" : "OFF"));
        });
        android.widget.Button minIvButton = new android.widget.Button(ui); minIvButton.setAllCaps(false);
        minIvButton.setText(minIvLabel()); body.addView(minIvButton);
        android.widget.Button exactIvButton = new android.widget.Button(ui); exactIvButton.setAllCaps(false);
        exactIvButton.setText(exactIvLabel()); body.addView(exactIvButton);
        minIvButton.setOnClickListener(v -> {
            AlertDialog choose = ChoiceList.attach(Theme.builder(ui).setTitle("Min IV")
                .setNegativeButton("Cancel", null).create(), MIN_IV_LABELS, i -> {
                    setExactIv("", () -> exactIvButton.setText(exactIvLabel()));
                    setMinIv(MIN_IVS[i], () -> minIvButton.setText(minIvLabel()));
                });
            DialogLifecycle.bind(activity, choose, null);
            choose.setOnShowListener(d -> Theme.chrome(choose));
            choose.show();
        });
        exactIvButton.setOnClickListener(v -> {
            android.widget.EditText edit = new android.widget.EditText(ui);
            edit.setSingleLine(true);
            edit.setHint("e.g. 0/15/15 or x/15/15");
            synchronized (LOCK) { edit.setText(exactIv); }
            AlertDialog prompt = Theme.builder(ui).setTitle("Exact IV").setView(edit)
                .setPositiveButton("Save", null).setNeutralButton("Clear", null).setNegativeButton("Cancel", null).create();
            DialogLifecycle.bind(activity, prompt, null);
            prompt.setOnShowListener(d -> {
                Theme.style(edit); Theme.chrome(prompt);
                prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w -> {
                    String norm = PogoFeedFilters.normalizeExactIv(edit.getText().toString());
                    if (norm == null) { edit.setError("Use a/d/s, 0-15 or x"); return; }
                    setExactIv(norm, () -> { exactIvButton.setText(exactIvLabel()); minIvButton.setText(minIvLabel()); });
                    prompt.dismiss();
                });
                prompt.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(w -> {
                    setExactIv("", () -> { exactIvButton.setText(exactIvLabel()); minIvButton.setText(minIvLabel()); });
                    prompt.dismiss();
                });
            });
            prompt.show();
        });
        CheckBox walkBox = new CheckBox(ui); walkBox.setText("Walk to each Pokémon");
        synchronized (LOCK) { walkBox.setChecked(walkToTargets); }
        body.addView(walkBox);
        TextView walkHelp = new TextView(ui);
        walkHelp.setText("Uses your current speed and skips targets too far away to reach in time. Autopilot can catch other Pokémon and spin stops. Changes apply to the next target.");
        body.addView(walkHelp);
        android.widget.Button gapButton = new android.widget.Button(ui); gapButton.setAllCaps(false);
        gapButton.setText(gapLabel()); body.addView(gapButton);
        Runnable travelOptions = () -> {
            boolean walking = walkBox.isChecked();
            walkHelp.setVisibility(walking ? android.view.View.VISIBLE : android.view.View.GONE);
            gapButton.setEnabled(!walking);
            gapButton.setAlpha(walking ? 0.4f : 1f);
        };
        travelOptions.run();
        walkBox.setOnCheckedChangeListener((v, checked) -> {
            synchronized (LOCK) { walkToTargets = checked; }
            travelOptions.run();
            Control.saveSettings();
        });
        gapButton.setOnClickListener(v -> {
            AlertDialog choose = ChoiceList.attach(Theme.builder(ui).setTitle("Time between teleports")
                .setNegativeButton("Cancel", null).create(), GAP_LABELS, i -> {
                    synchronized (LOCK) { gapSeconds = GAPS[i]; }
                    Control.saveSettings(); gapButton.setText(gapLabel());
                    Control.event("shundo-sniper", "teleport gap " + GAPS[i] + " s");
                });
            DialogLifecycle.bind(activity, choose, null);
            choose.setOnShowListener(d -> Theme.chrome(choose));
            choose.show();
        });
        android.widget.Button maxKmButton = new android.widget.Button(ui); maxKmButton.setAllCaps(false);
        maxKmButton.setText(maxKmLabel()); body.addView(maxKmButton);
        maxKmButton.setOnClickListener(v -> {
            AlertDialog choose = ChoiceList.attach(Theme.builder(ui).setTitle("Max distance from start")
                .setNegativeButton("Cancel", null).create(), MAX_KM_LABELS, i -> {
                    synchronized (LOCK) {
                        maxKm = MAX_KMS[i];
                        pogoNote = "";
                        if (maxKm > 0 && CooldownState.valid(startLat, startLon))
                            candidates.values().removeIf(t -> t.located() && CooldownState.distance(startLat, startLon, t.lat, t.lon) > maxKm);
                        nextPogo = 0; pogoTurn = 0;
                        if (enabled && target == null && destination == null) status = looking();
                    }
                    Control.saveSettings(); maxKmButton.setText(maxKmLabel());
                    Control.event("shundo-sniper", "max distance " + (MAX_KMS[i] == 0 ? "off" : MAX_KMS[i] + " km"));
                });
            DialogLifecycle.bind(activity, choose, null);
            choose.setOnShowListener(d -> Theme.chrome(choose));
            choose.show();
        });
        android.widget.Button extraButton = new android.widget.Button(ui); extraButton.setAllCaps(false);
        extraButton.setText(extraLabel()); body.addView(extraButton);
        extraButton.setOnClickListener(v -> {
            String[] labels = new String[EXTRA_MINS.length];
            for (int i = 0; i < labels.length; i++) labels[i] = EXTRA_MINS[i] == 0 ? "None" : "+" + EXTRA_MINS[i] + " min";
            AlertDialog choose = ChoiceList.attach(Theme.builder(ui).setTitle("Extra wait after cooldown")
                .setNegativeButton("Cancel", null).create(), labels, i -> {
                    synchronized (LOCK) { extraMin = EXTRA_MINS[i]; }
                    Control.saveSettings(); extraButton.setText(extraLabel());
                    Control.event("shundo-sniper", "extra wait " + EXTRA_MINS[i] + " min");
                });
            DialogLifecycle.bind(activity, choose, null);
            choose.setOnShowListener(d -> Theme.chrome(choose));
            choose.show();
        });
        TextView state = new TextView(ui); state.setText(statusText()); state.setPadding(0, pad / 2, 0, 0); body.addView(state);
        on.setOnClickListener(v -> {
            setEnabled(activity, !enabled); on.setText(startLabel()); state.setText(statusText());
        });
        catchNonShinyBox.setOnCheckedChangeListener((v, checked) -> {
            setCatchNonShiny(checked);
        });
        backgroundBox.setOnCheckedChangeListener((v, checked) -> setBackgroundsOnly(checked));

        ScrollView scroll = new ScrollView(ui); scroll.addView(body);
        AlertDialog dialog = Theme.builder(ui).setTitle("Shiny Sniper").setView(scroll).setPositiveButton("Done", null).create();
        Runnable refresh = new Runnable() {
            public void run() {
                if (!dialog.isShowing()) return;
                on.setText(startLabel());
                state.setText(statusText());
                excludeButton.setText(excludedLabel());  // a catch can add to it while this is open
                main.postDelayed(this, 1000);
            }
        };
        DialogLifecycle.bind(activity, dialog, () -> {
            main.removeCallbacks(refresh);
            berryPicker.close();
        });
        dialog.setOnShowListener(d -> {
            Theme.style(body); Theme.chrome(dialog);
            warning.setTextColor(Theme.warn());
            Theme.card(dialog);
            main.post(refresh);
        });
        dialog.show();
    }
}
