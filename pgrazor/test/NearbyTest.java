package dev.pgrazor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Nearby model, merger, fixture provider and controller rules, with a fake clock and synthetic data only. */
public final class NearbyTest {
    private static int checks;
    private static void check(boolean condition, String message) { checks++; if (!condition) throw new AssertionError(message); }

    static final class FakeClock implements NearbyController.Clock {
        long mono = 1_000_000, unix = 1_800_000_000_000L;
        public long monotonicMs() { return mono; }
        public long unixMs() { return unix; }
        void advance(long ms) { mono += ms; unix += ms; }
    }

    static final long NOW = 1_800_000_000_000L;
    static final double LAT = 37.7749, LON = -122.4194;

    static NearbyData.NativeRow nat(String id, int species, double lat, double lon, NearbyData.Details own) {
        return new NearbyData.NativeRow(id, species, null, null, null, lat, lon, NearbyData.Accuracy.EXACT, 0, 0, own);
    }
    static NearbyData.ProviderRecord rec(String id, int species, double lat, double lon, int cp, NearbyData.Ivs ivs) {
        return new NearbyData.ProviderRecord("P", "row", id, species, null, null, lat, lon, NearbyData.Accuracy.EXACT, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, cp, 20, ivs, Boolean.TRUE, null));
    }
    static NearbyData.NativeSnapshot snap(NearbyData.NativeRow... rows) {
        return new NearbyData.NativeSnapshot(1, 1, 0, rows.length == 0 ? NearbyData.Status.EMPTY : NearbyData.Status.READY, true, "", Arrays.asList(rows));
    }
    static NearbyData.ProviderSnapshot feed(boolean trustedIds, NearbyData.ProviderRecord... records) {
        return new NearbyData.ProviderSnapshot("P", 1, 0, LAT, LON, 2, new NearbyData.Capabilities(trustedIds, false), Arrays.asList(records));
    }
    /** Lets time pass the way the dialog does: a touch every second. */
    static void pass(FakeClock clock, NearbyController c, long ms) {
        for (long done = 0; done < ms; done += 1000) { clock.advance(Math.min(1000, ms - done)); c.touch(); }
    }
    static double[] at(double north, double east) { return NearbyFixtureProvider.offset(LAT, LON, north, east); }

    public static void main(String[] args) throws Exception {
        ids();
        parsing();
        merging();
        fixtures();
        iflow();
        nycPokeMap();
        combined();
        controller();
        System.out.println("NearbyTest: " + checks + " checks passed");
    }

    static void ids() {
        check("18446744073709551615".equals(NearbyData.normalizeEncounterId("18446744073709551615")), "Max unsigned ID kept exactly");
        check(NearbyData.normalizeEncounterId("18446744073709551616") == null, "Above 2^64-1 is rejected, not wrapped");
        check("9007199254740993".equals(NearbyData.normalizeEncounterId("9007199254740993")), "ID above 2^53 is not rounded");
        check("42".equals(NearbyData.normalizeEncounterId("00042")), "Leading zeros of a decimal ID normalize");
        for (String bad : new String[]{null, "", "-1", "+5", "1e5", "12a", "0", "000"}) check(NearbyData.normalizeEncounterId(bad) == null, "Rejects " + bad);
        check(NearbyData.Ivs.of(0, 0, 0) != null && NearbyData.Ivs.of(0, 0, 0).percent() == 0, "Zero IVs are a real 0%");
        check(NearbyData.Ivs.of(15, 15, 15).percent() == 100, "15/15/15 is 100%");
        check(NearbyData.Ivs.of(16, 0, 0) == null && NearbyData.Ivs.of(-1, 0, 0) == null, "Out-of-range IV rejected");
        check(Math.abs(NearbyData.distanceMeters(0, 179.9999, 0, -179.9999) - 22.2) < 0.5, "Distance wraps across the date line");
        check(NearbyData.validPosition(90, 180) && NearbyData.validPosition(-90, -180) && !NearbyData.validPosition(90.0001, 0)
            && !NearbyData.validPosition(Double.NaN, 0), "Coordinate boundaries");
    }

    static void parsing() throws Exception {
        JSONArray rows = new JSONArray()
            .put(new JSONObject().put("id", "18446744073709551615").put("species", 25).put("lat", LAT).put("lon", LON).put("form", 0).put("expires", NOW + 60000))
            .put(new JSONObject().put("id", "12345678901234567").put("species", 1).put("lat", LAT).put("lon", LON).put("cp", 10).put("iv", new JSONArray("[0,0,0]")).put("shiny", false))
            .put(new JSONObject().put("id", "7").put("species", 4).put("lat", 0.0).put("lon", 0.0))
            .put(new JSONObject().put("id", "8").put("species", 4).put("lat", 91).put("lon", 0))
            .put(new JSONObject().put("id", "9").put("species", 4).put("lat", 1).put("lon", 1).put("iv", new JSONArray("[1,2]")));
        String json = new JSONObject().put("session", 5).put("seq", 3).put("status", "ready").put("complete", true).put("rows", rows).toString();
        NearbyData.NativeSnapshot s = NearbyData.NativeSnapshot.parse(json, 77);
        check(s.rows.size() == 3, "Two malformed rows dropped (bad latitude, partial IV triplet): " + s.rows.size());
        check(!s.complete, "Dropping a row marks the snapshot incomplete");
        check("18446744073709551615".equals(s.rows.get(0).encounterId) && s.rows.get(0).own == null && s.rows.get(0).form == 0
            && s.rows.get(0).expiresAtUnixMs == NOW + 60000, "Map-only row keeps form 0 and has no details");
        NearbyData.Details own = s.rows.get(1).own;
        check(own != null && own.ivs != null && own.ivs.percent() == 0 && own.cp == 10 && Boolean.FALSE.equals(own.shiny), "True 0 IVs kept from own encounter");
        check(s.rows.get(2).lat == 0 && s.rows.get(2).lon == 0, "(0,0) is a valid position, not a missing-value sentinel");
        NearbyData.NativeSnapshot empty = NearbyData.NativeSnapshot.parse("{\"session\":5,\"seq\":4,\"status\":\"empty\",\"complete\":true}", 1);
        check(empty.status == NearbyData.Status.EMPTY && empty.rows.isEmpty() && empty.complete, "Valid empty snapshot");
        NearbyData.NativeSnapshot down = NearbyData.NativeSnapshot.parse("{\"session\":5,\"seq\":5,\"status\":\"unavailable\",\"message\":\"Map not loaded\"}", 1);
        check(down.status == NearbyData.Status.UNAVAILABLE && !down.complete && "Map not loaded".equals(down.message), "Unavailable is not empty");
        for (String bad : new String[]{"{}", "{\"session\":0,\"seq\":1,\"status\":\"empty\"}", "{\"session\":1,\"seq\":1,\"status\":\"maybe\"}",
                "{\"session\":1,\"seq\":1,\"status\":\"empty\",\"rows\":[{\"species\":1,\"lat\":1,\"lon\":1}]}",
                "{\"session\":1,\"seq\":1,\"status\":\"ready\",\"rows\":[]}"}) {
            boolean threw = false;
            try { NearbyData.NativeSnapshot.parse(bad, 1); } catch (Exception expected) { threw = true; }
            check(threw, "Malformed envelope rejected: " + bad);
        }
    }

    static void merging() {
        NearbyData.Ivs hundo = NearbyData.Ivs.of(15, 15, 15), low = NearbyData.Ivs.of(1, 2, 3);
        double[] p = at(0, 0), near = at(5, 0), far = at(20, 0);

        // Position-only unique match fills absent groups and never sets shiny.
        List<NearbyData.Row> rows = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, rec(null, 25, near[0], near[1], 500, hundo)), NOW);
        NearbyData.Row r = rows.get(0);
        check(r.match == NearbyData.Match.UNIQUE_POSITION && r.cp == 500 && r.cpSource == NearbyData.Source.PROVIDER && r.ivs.same(hundo), "Unique position match");
        check(r.shiny == null && r.usesProvider() && !r.providerVerified, "Provider never sets shiny; unverified stats");

        // Too far, or a different species: no match.
        check(NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, rec(null, 25, far[0], far[1], 500, hundo)), NOW).get(0).match == NearbyData.Match.NONE, "Beyond 12 m");
        check(NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, rec(null, 26, near[0], near[1], 500, hundo)), NOW).get(0).match == NearbyData.Match.NONE, "Other species");

        // Ambiguity, one native row with two candidates.
        double[] near2 = at(-5, 0);
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, rec(null, 25, near[0], near[1], 500, hundo), rec(null, 25, near2[0], near2[1], 600, low)), NOW).get(0);
        check(r.match == NearbyData.Match.CONFLICT && r.cp == null && r.ivs == null, "Two candidates leave details unknown");
        // Ambiguity the other way: one record near two native rows.
        rows = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null), nat("101", 25, near2[0], near2[1], null)), feed(false, rec(null, 25, near[0], near[1], 500, hundo)), NOW);
        check(rows.get(0).match == NearbyData.Match.CONFLICT && rows.get(1).match == NearbyData.Match.CONFLICT && rows.get(0).ivs == null, "One record, two native rows: ambiguous");

        // Exact trusted ID wins even if positions are far apart; differing trusted IDs never match.
        r = NearbyMerger.merge(snap(nat("18446744073709551615", 25, p[0], p[1], null)), feed(true, rec("18446744073709551615", 25, far[0], far[1], 700, hundo)), NOW).get(0);
        check(r.match == NearbyData.Match.EXACT_ID && r.cp == 700, "Exact ID match above 2^53");
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(true, rec("200", 25, near[0], near[1], 700, hundo)), NOW).get(0);
        check(r.match == NearbyData.Match.NONE && r.cp == null, "Conflicting trusted IDs never match by position");
        // Untrusted provider IDs (database row IDs) are ignored for exact matching.
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, rec("100", 25, far[0], far[1], 700, hundo)), NOW).get(0);
        check(r.match == NearbyData.Match.NONE, "Untrusted ID is not an exact match");
        // Duplicate provider rows for one ID: agreeing rows match, contradicting rows are a conflict.
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(true, rec("100", 25, near[0], near[1], 700, hundo), rec("100", 25, near[0], near[1], 700, hundo)), NOW).get(0);
        check(r.match == NearbyData.Match.EXACT_ID, "Agreeing duplicates");
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(true, rec("100", 25, near[0], near[1], 700, hundo), rec("100", 25, near[0], near[1], 300, low)), NOW).get(0);
        check(r.match == NearbyData.Match.CONFLICT && r.cp == null, "Contradicting duplicates");

        // Form conflict on an exact ID: details unknown.
        NearbyData.NativeRow alolan = new NearbyData.NativeRow("100", 19, 46, null, null, p[0], p[1], NearbyData.Accuracy.EXACT, 0, 0, null);
        NearbyData.ProviderRecord normal = new NearbyData.ProviderRecord("P", "x", "100", 19, 45, null, p[0], p[1], NearbyData.Accuracy.EXACT, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 100, null, hundo, null, null));
        check(NearbyMerger.merge(snap(alolan), feed(true, normal), NOW).get(0).match == NearbyData.Match.CONFLICT, "Form conflict");

        // Own encounter details win over contradicting feed values, group by group; IV triplets are never mixed.
        NearbyData.Details mine = new NearbyData.Details(NearbyData.Source.OWN_ENCOUNTER, 321, null, NearbyData.Ivs.of(0, 0, 0), false, null);
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], mine)), feed(false, rec(null, 25, near[0], near[1], 999, hundo)), NOW).get(0);
        check(r.cp == 321 && r.cpSource == NearbyData.Source.OWN_ENCOUNTER && r.ivs.percent() == 0 && r.ivSource == NearbyData.Source.OWN_ENCOUNTER, "Own stats override feed");
        check(r.level == 20 && r.levelSource == NearbyData.Source.PROVIDER && Boolean.FALSE.equals(r.shiny), "Absent level filled from feed; own shiny kept");

        // Expired provider records and expired native rows drop out; a percent alone is not a triplet.
        NearbyData.ProviderRecord expired = new NearbyData.ProviderRecord("P", "x", null, 25, null, null, near[0], near[1], NearbyData.Accuracy.EXACT, NOW - 1, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 500, null, hundo, null, null));
        check(NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, expired), NOW).get(0).match == NearbyData.Match.NONE, "Expired record ignored");
        NearbyData.NativeRow gone = new NearbyData.NativeRow("100", 25, null, null, null, p[0], p[1], NearbyData.Accuracy.EXACT, 0, NOW, null);
        check(NearbyMerger.merge(snap(gone), null, NOW).isEmpty(), "Expired native row hidden");
        NearbyData.ProviderRecord percentOnly = new NearbyData.ProviderRecord("P", "x", null, 25, null, null, near[0], near[1], NearbyData.Accuracy.EXACT, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, null, null, null, null, 91.1));
        r = NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, percentOnly), NOW).get(0);
        check(r.ivs == null && r.reportedPercent == 91.1, "Percent kept apart from the triplet");

        // Cell-approximate positions are never matched by position.
        NearbyData.ProviderRecord cell = new NearbyData.ProviderRecord("P", "x", null, 25, null, null, near[0], near[1], NearbyData.Accuracy.CELL_APPROXIMATE, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 500, null, hundo, null, null));
        check(NearbyMerger.merge(snap(nat("100", 25, p[0], p[1], null)), feed(false, cell), NOW).get(0).match == NearbyData.Match.NONE, "Cell centre not matched");

        // Matching across the date line.
        NearbyData.NativeRow east = new NearbyData.NativeRow("1", 25, null, null, null, 0, 179.99997, NearbyData.Accuracy.EXACT, 0, 0, null);
        NearbyData.ProviderRecord west = new NearbyData.ProviderRecord("P", "x", null, 25, null, null, 0, -179.99997, NearbyData.Accuracy.EXACT, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 500, null, hundo, null, null));
        check(NearbyMerger.merge(snap(east), feed(false, west), NOW).get(0).match == NearbyData.Match.UNIQUE_POSITION, "Date-line neighbours match");
        // A provider-only record never adds a row.
        check(NearbyMerger.merge(snap(), feed(false, rec(null, 25, near[0], near[1], 500, hundo)), NOW).isEmpty(), "Feed-only records are not shown");
    }

    static void fixtures() {
        double[] p = at(0, 0);
        NearbyFixtureProvider fx = new NearbyFixtureProvider(true, null);
        check(!fx.networked(), "Fixtures are offline");
        List<NearbyData.NativeRow> natives = Arrays.asList(nat("9007199254740993", 25, p[0], p[1], null),
            nat("5", 26, p[0] + 0.01, p[1], new NearbyData.Details(NearbyData.Source.OWN_ENCOUNTER, 50, null, null, null, null)));
        NearbyData.ProviderSnapshot a = fx.fetch(3, LAT, LON, 2, natives, NOW, 10), b = fx.fetch(3, LAT, LON, 2, natives, NOW, 10);
        check(a.records.size() == 1 && a.generation == 3, "Echo skips rows that have own details");
        check(a.records.get(0).details.ivs.same(b.records.get(0).details.ivs) && a.records.get(0).lat == b.records.get(0).lat, "Deterministic");
        List<NearbyData.Row> rows = NearbyMerger.merge(new NearbyData.NativeSnapshot(1, 1, 0, NearbyData.Status.READY, true, "", natives), a, NOW);
        check(rows.get(0).match == NearbyData.Match.UNIQUE_POSITION && rows.get(0).ivSource == NearbyData.Source.PROVIDER, "Fixture stats enrich the unknown row");
        check(rows.get(1).match == NearbyData.Match.NONE && rows.get(1).cpSource == NearbyData.Source.OWN_ENCOUNTER, "Own row untouched");
        NearbyFixtureProvider fixed = new NearbyFixtureProvider(false, Arrays.asList(new NearbyFixtureProvider.Fixture(25, null, 0, 0, 60000, null,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 10, null, null, null, null))));
        check(fixed.fetch(1, LAT, LON, 2, null, NOW, 0).records.get(0).expiresAtUnixMs == NOW + 60000, "Fixture lifetime relative to request");
    }

    /** The shape of a captured iFlowGo /api/v1/nearby response (2026-12-02), minimized; values are made up. */
    static String iflowBody(double[] a, double[] b, double[] c) {
        return "{\"center\":{\"lat\":" + LAT + ",\"lon\":" + LON + "},\"radius_km\":2.0,\"limit_per_layer\":100,"
            + "\"filters\":{\"pokemon_id\":null,\"min_iv\":null},\"counts\":{\"spawns\":5,\"raids\":0,\"quests\":0},\"spawns\":["
            + "{\"id\":\"1577810928593010737\",\"lat\":" + a[0] + ",\"lon\":" + a[1] + ",\"pokemon_id\":90,\"cp\":222,\"level\":9,"
            + "\"percent_iv\":13.33,\"attack_iv\":0,\"defense_iv\":0,\"stamina_iv\":6,\"gender\":1,\"expires_at\":\"2026-12-03T07:15:21+08:00\",\"distance_m\":5.0},"
            + "{\"id\":\"1577810928593010738\",\"lat\":" + b[0] + ",\"lon\":" + b[1] + ",\"pokemon_id\":79,\"cp\":259,\"level\":9,"
            + "\"percent_iv\":20.0,\"attack_iv\":1,\"defense_iv\":7,\"stamina_iv\":16,\"gender\":2,\"expires_at\":\"2026-12-02T22:50:15Z\",\"distance_m\":9.0},"
            + "{\"id\":\"1577810928593010739\",\"lat\":" + c[0] + ",\"lon\":" + c[1] + ",\"pokemon_id\":610,\"cp\":428,\"level\":12,"
            + "\"percent_iv\":55.56,\"attack_iv\":9,\"defense_iv\":9,\"stamina_iv\":7,\"gender\":2,\"expires_at\":\"not a time\",\"distance_m\":30.0},"
            + "{\"id\":1577810928593010740,\"lat\":" + c[0] + ",\"lon\":" + c[1] + ",\"pokemon_id\":1,\"cp\":10,\"level\":1,\"gender\":1},"
            + "{\"id\":\"x\",\"lat\":\"37.8\",\"lon\":" + c[1] + ",\"pokemon_id\":1}"
            + "],\"raids\":[],\"quests\":[],\"generated_at\":\"2026-12-02T22:53:22.367242+00:00\",\"response_ms\":4.19}";
    }

    static void iflow() throws Exception {
        long now = java.time.OffsetDateTime.parse("2026-12-02T23:00:00Z").toInstant().toEpochMilli();
        double[] a = at(5, 0), b = at(0, 9), c = at(-30, 0);
        NearbyData.ProviderSnapshot s = IflowNearbyClient.parse(iflowBody(a, b, c), 7, now, 1234, LAT, LON, 2);
        check(s.providerName.equals("iFlowGo") && s.generation == 7 && s.fetchedMs == 1234 && !s.capabilities.gameEncounterIds && !s.capabilities.accountCompatibleStats, "iFlowGo envelope and capabilities");
        check(s.records.size() == 3, "Numeric id and string lat records are skipped");
        NearbyData.ProviderRecord r0 = s.records.get(0), r1 = s.records.get(1), r2 = s.records.get(2);
        // The provider's IDs are its own: kept as record IDs, never as game encounter IDs.
        check(r0.recordId.equals("1577810928593010737") && r0.encounterId == null, "Provider ID is not an encounter ID");
        check(r0.speciesId == 90 && r0.gender == 1 && r0.details.cp == 222 && r0.details.level == 9, "Species, gender, CP, level");
        check(r0.details.ivs != null && r0.details.ivs.toString().equals("0/0/6") && r0.details.reportedPercent == null && r0.details.shiny == null, "Zero IVs kept; never shiny");
        check(r0.expiresAtUnixMs == java.time.OffsetDateTime.parse("2026-12-02T23:15:21Z").toInstant().toEpochMilli(), "Offset expiry converted");
        check(r1.details.ivs == null && Math.abs(r1.details.reportedPercent - 20.0) < 1e-9, "Invalid IV triplet: only the reported percentage");
        check(r1.expired(now), "Past expiry");
        check(r2.expiresAtUnixMs == 0, "Unparseable expiry is unknown");
        check(IflowNearbyClient.expiry("2026-12-03T07:15:21+08:00", now - 3 * 3600_000L) == 0, "Expiry hours ahead is not believed");
        for (String bad : new String[]{"", "[]", "{}", "{\"spawns\":{}}", "<html>"}) {
            boolean threw = false;
            try { IflowNearbyClient.parse(bad, 1, now, 0, LAT, LON, 2); } catch (NearbyProvider.Failure e) { threw = true; }
            check(threw, "Rejects envelope " + bad);
        }
        check(IflowNearbyClient.parse("{\"spawns\":[]}", 1, now, 0, LAT, LON, 2).records.isEmpty(), "Empty spawn list is valid");
        check(IflowNearbyClient.url(37.80870001, -122.4098, 2).endsWith("?lat=37.808700&lon=-122.409800&radius_km=2&layers=spawns,raids&limit=100"), "Request URL");
        check(IflowNearbyClient.url(1, 2, 9).contains("radius_km=2&") && IflowNearbyClient.url(1, 2, 0.5).contains("radius_km=0.50&"), "Radius capped at 2 km");
        check(IflowNearbyClient.retryAfterMs("30") == 30000 && IflowNearbyClient.retryAfterMs("99999") == 3600000
            && IflowNearbyClient.retryAfterMs("Wed, 21 Oct") == 0 && IflowNearbyClient.retryAfterMs(null) == 0, "Retry-After seconds only, capped");
        check(NearbyController.retryDelayMs(1, 0) == 15000 && NearbyController.retryDelayMs(2, 0) == 30000
            && NearbyController.retryDelayMs(9, 0) == NearbyController.MAX_RETRY_MS && NearbyController.retryDelayMs(1, 120000) == 120000, "Backoff");

        // Merge: position-only, same species within 12 m; gender must not contradict.
        NearbyData.NativeRow male = new NearbyData.NativeRow("10614322245620874703", 90, 0, 0, 1, LAT, LON, NearbyData.Accuracy.EXACT, 0, 0, null);
        List<NearbyData.Row> rows = NearbyMerger.merge(snap(male), s, now);
        check(rows.get(0).match == NearbyData.Match.UNIQUE_POSITION && rows.get(0).ivs.toString().equals("0/0/6")
            && rows.get(0).ivSource == NearbyData.Source.PROVIDER && !rows.get(0).providerVerified && rows.get(0).shiny == null, "iFlowGo enriches by position, unverified");
        NearbyData.NativeRow female = new NearbyData.NativeRow("10614322245620874703", 90, 0, 0, 2, LAT, LON, NearbyData.Accuracy.EXACT, 0, 0, null);
        check(!NearbyMerger.merge(snap(female), s, now).get(0).usesProvider(), "Different gender never matches");
        NearbyData.NativeRow unset = new NearbyData.NativeRow("10614322245620874703", 90, 0, 0, 0, LAT, LON, NearbyData.Accuracy.EXACT, 0, 0, null);
        check(NearbyMerger.merge(snap(unset), s, now).get(0).usesProvider(), "Unset native gender does not block a match");
    }

    static NearbyData.ProviderRecord feedRec(String feed, int species, double[] at, Integer gender, NearbyData.Ivs ivs) {
        return new NearbyData.ProviderRecord(feed, "r", null, species, null, null, gender, at[0], at[1], NearbyData.Accuracy.EXACT, 0, 0,
            new NearbyData.Details(NearbyData.Source.PROVIDER, 500, 20, ivs, null, null));
    }
    static NearbyData.ProviderSnapshot feedSnap(String name, List<NearbyData.ProviderRecord> records, List<NearbyItem.Fort> forts) {
        return new NearbyData.ProviderSnapshot(name, 1, 0, LAT, LON, 2, new NearbyData.Capabilities(false, false), records, forts);
    }
    static NearbyItem.Fort raidAt(String feed, double[] at, long start, long end, int boss) {
        NearbyItem.Fort f = new NearbyItem.Fort(NearbyItem.Fort.Type.GYM, at[0], at[1], feed);
        f.raidTier = "5"; f.raidStart = start; f.raidEnd = end; f.raidBoss = boss; f.raidEggFlag = boss == 0; f.name = feed + " gym";
        return f;
    }

    static void combined() throws Exception {
        long now = NOW;
        NearbyData.Ivs a = NearbyData.Ivs.of(15, 15, 15), b = NearbyData.Ivs.of(1, 2, 3);
        // Pokemon: Treecko loaded here; iFlowGo has it 5 m off; a Slakoth far away on both feeds (2 m apart);
        // a Wingull only on LivePokeMap; a second Treecko 8 m away on LivePokeMap (too close to the loaded one to list).
        NearbyData.NativeSnapshot loaded = snap(nat("100", 252, LAT, LON, null));
        double[] near = at(5, 0), slakA = at(300, 0), slakB = at(302, 0), wing = at(0, 400), close = at(0, 8);
        NearbyData.ProviderSnapshot iflow = feedSnap("iFlowGo", Arrays.asList(feedRec("iFlowGo", 252, near, null, a), feedRec("iFlowGo", 287, slakA, 1, null)), null);
        NearbyData.ProviderSnapshot lpm = feedSnap("LivePokeMap", Arrays.asList(feedRec("LivePokeMap", 287, slakB, 1, b), feedRec("LivePokeMap", 278, wing, null, null),
            feedRec("LivePokeMap", 252, close, null, b)), null);
        List<NearbyData.ProviderSnapshot> feeds = Arrays.asList(iflow, lpm);
        List<NearbyData.Row> rows = NearbyCombiner.enrich(loaded, feeds, now);
        check(rows.size() == 1 && rows.get(0).usesProvider() && rows.get(0).ivs.same(a) && rows.get(0).provider.providerName.equals("iFlowGo"), "First feed in priority enriches the loaded Pokemon");
        List<NearbyItem> reported = NearbyCombiner.reported(Arrays.asList(rows.get(0).base), feeds, now);
        check(reported.size() == 2, "Feed-only Pokemon listed once each; anything beside a loaded one of its species is not");
        NearbyItem slak = reported.get(0).dexId() == 287 ? reported.get(0) : reported.get(1);
        check(slak.feedSources.equals(Arrays.asList("iFlowGo", "LivePokeMap")) && slak.ivs() != null && slak.ivs().same(b), "Same spawn across feeds merged, keeping the IV triplet");
        check(!slak.inGame() && slak.row == null, "Reported Pokemon are not on the game map");
        NearbyData.ProviderRecord female = feedRec("LivePokeMap", 287, slakB, 2, b);
        List<NearbyItem> genders = NearbyCombiner.reported(new ArrayList<>(), Arrays.asList(feedSnap("iFlowGo", Arrays.asList(feedRec("iFlowGo", 287, slakA, 1, null)), null),
            feedSnap("LivePokeMap", Arrays.asList(female), null)), now);
        check(genders.size() == 2, "Different genders are different spawns");

        // Places: the game's gym keeps its own (no) raid; a feed raid elsewhere is added; a second feed fills its hatched boss.
        NearbyItem.Fort gameGym = new NearbyItem.Fort(NearbyItem.Fort.Type.GYM, LAT, LON, NearbyItem.GAME); gameGym.team = "Mystic"; gameGym.slots = 2;
        double[] gymPlus = at(5, 0), other = at(0, 600), otherPlus = at(3, 600), stopAt = at(0, 50);
        NearbyItem.Fort stop = new NearbyItem.Fort(NearbyItem.Fort.Type.STOP, stopAt[0], stopAt[1], NearbyItem.GAME);
        stop.incident = 2; stop.incidentEnd = now + 60_000;
        List<NearbyItem.Fort> forts = NearbyCombiner.places(Arrays.asList(gameGym, stop), Arrays.asList(
            feedSnap("iFlowGo", new ArrayList<>(), Arrays.asList(raidAt("iFlowGo", gymPlus, now - 60_000, now + 600_000, 150), raidAt("iFlowGo", other, now - 60_000, now + 600_000, 0))),
            feedSnap("LivePokeMap", new ArrayList<>(), Arrays.asList(raidAt("LivePokeMap", otherPlus, now - 60_000, now + 650_000, 249)))), now);
        check(forts.size() == 3, "Same gym across sources merged");
        NearbyItem.Fort g = forts.get(0), r = forts.get(2);
        check(g.kind(now) == NearbyItem.Kind.GYM && g.name.equals("iFlowGo gym") && g.team.equals("Mystic") && g.sources.equals(Arrays.asList("Game", "iFlowGo")), "Game gym: name filled, its raid state kept");
        check(r.kind(now) == NearbyItem.Kind.RAID && !r.egg(now) && r.raidBoss == 249 && r.sources.equals(Arrays.asList("iFlowGo", "LivePokeMap")), "Feed raid: boss filled by the other feed");
        check(forts.get(1).kind(now) == NearbyItem.Kind.ROCKET && "Leader".equals(forts.get(1).rocket(now)), "Rocket stop");
        check(raidAt("x", other, now + 60_000, now + 600_000, 0).egg(now) && raidAt("x", other, now - 60_000, now + 600_000, 0).kind(now) == NearbyItem.Kind.RAID, "Egg until it hatches");
        NearbyItem.Fort station = new NearbyItem.Fort(NearbyItem.Fort.Type.STATION, LAT, LON, "LivePokeMap"); station.stationEnd = now - 1;
        check(NearbyCombiner.places(null, Arrays.asList(feedSnap("LivePokeMap", new ArrayList<>(), Arrays.asList(station))), now).isEmpty(), "Ended Max Battle dropped");
        check(gameGym.sources.equals(Arrays.asList("Game")) && gameGym.name.isEmpty(), "Inputs are not modified");

        // The filter.
        NearbyItem raidItem = NearbyItem.place(r, now), gymItem = NearbyItem.place(g, now), mon = NearbyItem.loaded(rows.get(0));
        NearbyItem.Fort eggGym = raidAt(NearbyItem.GAME, other, now + 60_000, now + 600_000, 0);
        eggGym.team = "Valor"; eggGym.slots = 2;
        NearbyItem eggItem = NearbyItem.place(eggGym, now);
        int show = NearbyItem.SHOW_DEFAULT;
        check(NearbyItem.shown(raidItem, show, 0, now) && !NearbyItem.shown(gymItem, show, 0, now) && NearbyItem.shown(gymItem, show | NearbyItem.SHOW_GYMS, 0, now), "Kind bits");
        check(!NearbyItem.shown(raidItem, NearbyItem.SHOW_GYMS, 0, now) && !NearbyItem.shown(raidItem, NearbyItem.SHOW_POKEMON, 0, now), "Hatched raid hidden when only Gyms is selected");
        check(NearbyItem.shown(eggItem, NearbyItem.SHOW_GYMS, 0, now) && !NearbyItem.shown(eggItem, NearbyItem.SHOW_POKEMON, 0, now), "Gym with egg still shows under Gyms");
        NearbyItem eggAsGym = NearbyItem.filter(eggItem, NearbyItem.SHOW_GYMS, 0, now);
        check(eggAsGym != null && eggAsGym.kind == NearbyItem.Kind.GYM && eggAsGym.fort.team.equals("Valor") && eggAsGym.fort.slots == 2,
            "Egg gym displays as a Gym (team + open slots) when only Gyms is selected");
        NearbyItem eggAsRaid = NearbyItem.filter(eggItem, NearbyItem.SHOW_RAIDS | NearbyItem.SHOW_GYMS, 0, now);
        check(eggAsRaid != null && eggAsRaid.kind == NearbyItem.Kind.RAID, "Egg gym stays a Raid when Raids is also selected");
        check(NearbyItem.shown(mon, show, 100, now) && !NearbyItem.shown(slak, show, 50, now) && NearbyItem.shown(slak, show, 13, now), "Minimum IV");
        NearbyItem unknownIv = NearbyItem.loaded(NearbyMerger.merge(loaded, null, now).get(0));
        check(NearbyItem.shown(unknownIv, show, 0, now) && !NearbyItem.shown(unknownIv, show, 1, now), "Unknown IV hidden once a minimum is set");
        check(!NearbyItem.shown(mon, show & ~NearbyItem.SHOW_POKEMON, 0, now), "Pokemon off");

        // The game's map snapshot.
        String game = "{\"points\":[{\"kind\":\"gym\",\"id\":\"g1\",\"lat\":" + LAT + ",\"lon\":" + LON + ",\"team\":\"Team Valor\",\"slots\":3,\"tier\":\"_5\",\"egg\":true,"
            + "\"raidStart\":" + (now + 60_000) + ",\"raidEnd\":" + (now + 2_000_000) + "},{\"kind\":\"stop\",\"lat\":1,\"lon\":2,\"incident\":3,\"rocketKey\":\"giovanni\",\"incidentEnd\":" + (now + 5000) + "},"
            + "{\"kind\":\"station\",\"id\":\"st1\",\"name\":\"Ferry Spot\",\"lat\":3,\"lon\":4,\"level\":3,\"boss\":9,\"stationEnd\":" + (now + 600_000) + "},"
            + "{\"kind\":\"gym\",\"lat\":91,\"lon\":0},{\"kind\":\"route\",\"lat\":1,\"lon\":1}]}";
        List<NearbyItem.Fort> parsed = NearbyItem.parseGame(game);
        check(parsed.size() == 3 && parsed.get(0).team.equals("Valor") && parsed.get(0).egg(now) && parsed.get(0).tierLabel().equals("Tier 5")
            && "Giovanni".equals(parsed.get(1).rocket(now)) && "giovanni".equals(parsed.get(1).rocketKey) && "giovanni".equals(parsed.get(1).copy().rocketKey)
            && parsed.get(2).kind(now) == NearbyItem.Kind.MAX_BATTLE && parsed.get(2).battleLevel == 3 && parsed.get(2).stationBoss == 9
            && parsed.get(2).name.equals("Ferry Spot") && parsed.get(2).sources.equals(Arrays.asList("Game")),
            "Game snapshot parsed including Max Battle stations; bad points skipped");
        NearbyItem.Fort endedGameStation = new NearbyItem.Fort(NearbyItem.Fort.Type.STATION, LAT, LON, NearbyItem.GAME); endedGameStation.stationEnd = now - 1;
        check(NearbyCombiner.places(Arrays.asList(endedGameStation), Collections.<NearbyData.ProviderSnapshot>emptyList(), now).isEmpty(), "Ended game Max Battle dropped");
        check(NearbyItem.parseGame("").isEmpty() && NearbyItem.parseGame("{\"error\":\"x\"}").isEmpty() && NearbyItem.parseGame("nope").isEmpty(), "Unusable game snapshots");

        // LivePokeMap conversion.
        LiveFeedData.Snapshot lpmSnap = new LiveFeedData.Snapshot(Arrays.asList(
            new LiveFeedData.Entry("pokemon:123", LiveFeedData.Kind.POKEMON, "Slakoth", "", near[0], near[1], 287, 400, 20, 100, now + 60_000, true, 0, 0L, false, false,
                new LiveFeedData.Attrs(-1, -1, 2, -1, 15, 15, 15, -1, -1, -1)),
            new LiveFeedData.Entry("pokemon:124", LiveFeedData.Kind.POKEMON, "Ditto", "", near[0], near[1], 132, -1, -1, -1, now + 60_000, false),
            new LiveFeedData.Entry("raid:g", LiveFeedData.Kind.RAID, "Raid", "", other[0], other[1], -1, -1, 5, -1, now + 600_000, false, 2, now + 60_000, false),
            new LiveFeedData.Entry("gym:g", LiveFeedData.Kind.GYM, "Ferry Building", "", other[0], other[1], -1, -1, -1, -1, 0, false, 3, 0L, false),
            new LiveFeedData.Entry("station:s", LiveFeedData.Kind.STATION, "Station", "", gymPlus[0], gymPlus[1], 9, -1, 3, -1, now + 600_000, false)),
            now, 15, "");
        NearbyData.ProviderSnapshot conv = NearbyLivePokeMap.convert(lpmSnap, 4, 77, LAT, LON, 2);
        check(conv.providerName.equals("LivePokeMap") && conv.generation == 4 && conv.records.size() == 2 && conv.forts.size() == 3, "LivePokeMap sorted into Pokemon and places");
        NearbyData.ProviderRecord lp = conv.records.get(0);
        check(lp.encounterId == null && lp.recordId.equals("pokemon:123") && lp.gender == 2 && lp.details.ivs.same(a) && lp.details.cp == 400 && lp.details.level == 20
            && lp.details.shiny == null && lp.fetchedMs == 77, "LivePokeMap Pokemon with stats");
        check(conv.records.get(1).details == null, "No stats stays unknown");
        NearbyItem.Fort lr = conv.forts.get(0);
        check(lr.kind(now) == NearbyItem.Kind.RAID && lr.egg(now) && lr.team.equals("Valor") && lr.raidTier.equals("5"), "LivePokeMap raid egg");
        check(conv.forts.get(1).name.equals("Ferry Building") && conv.forts.get(1).team.equals("Instinct") && conv.forts.get(2).kind(now) == NearbyItem.Kind.MAX_BATTLE
            && conv.forts.get(2).stationBoss == 9, "LivePokeMap gym and Max Battle");

        // iFlowGo raids from the same response as spawns.
        String body = "{\"spawns\":[],\"raids\":[{\"id\":\"1262471108450418898\",\"lat\":37.808687,\"lon\":-122.410775,\"gym_name\":\"Pier 39\",\"image_url\":\"https://x\","
            + "\"raid_level\":3,\"ex_raid_eligible\":false,\"raid_battle_at\":\"2026-12-02T23:10:00Z\",\"raid_end_at\":\"2026-12-02T23:55:00Z\",\"raid_pokemon_id\":null,\"distance_m\":90.0},"
            + "{\"id\":\"2\",\"lat\":37.8,\"lon\":-122.4,\"raid_level\":5,\"raid_battle_at\":\"2026-12-02T22:30:00Z\",\"raid_end_at\":\"2026-12-02T23:15:00Z\",\"raid_pokemon_id\":150},"
            + "{\"id\":\"3\",\"lat\":37.8,\"lon\":-122.4,\"raid_level\":5,\"raid_battle_at\":\"2026-12-02T21:00:00Z\",\"raid_end_at\":\"2026-12-02T21:45:00Z\",\"raid_pokemon_id\":150}]}";
        long t = java.time.OffsetDateTime.parse("2026-12-02T23:00:00Z").toInstant().toEpochMilli();
        NearbyData.ProviderSnapshot ir = IflowNearbyClient.parse(body, 1, t, 0, LAT, LON, 2);
        check(ir.forts.size() == 2 && ir.forts.get(0).name.equals("Pier 39") && ir.forts.get(0).egg(t) && ir.forts.get(0).tierLabel().equals("Tier 3")
            && ir.forts.get(1).raidBoss == 150 && !ir.forts.get(1).egg(t), "iFlowGo raids: egg, hatched boss; ended raid dropped");

        // PogoMap.fr: the game's encounter IDs, stats only when scanned, an unverified timer left unknown.
        String spot = ",\"lat\":" + LAT + ",\"lon\":" + LON + ",\"expire_timestamp\":" + (now / 1000 + 600);
        String pm = "{\"data\":{\"pokemon\":[{\"id\":\"4934378019443892886\"" + spot + ",\"pokemon_id\":415,\"gender\":1,\"expire_timestamp_verified\":true,"
            + "\"cp\":179,\"level\":14,\"atk_iv\":14,\"def_iv\":8,\"sta_iv\":4},"
            + "{\"id\":\"8957355606167466968\"" + spot + ",\"pokemon_id\":459,\"gender\":3,\"expire_timestamp_verified\":false,"
            + "\"cp\":null,\"level\":null,\"atk_iv\":null,\"def_iv\":null,\"sta_iv\":null},"
            + "{\"id\":\"3\",\"lat\":null,\"lon\":2,\"pokemon_id\":1},{\"lat\":1,\"lon\":2,\"pokemon_id\":1}]}}";
        NearbyData.ProviderSnapshot pg = PogoMapClient.parse(pm, 6, now, 88, LAT, LON, 1);
        check(pg.providerName.equals("PogoMap.fr") && pg.generation == 6 && pg.radiusKm == 1 && pg.capabilities.gameEncounterIds && pg.records.size() == 2,
            "PogoMap.fr answer parsed; records without an ID or position skipped");
        NearbyData.ProviderRecord p0 = pg.records.get(0), p1 = pg.records.get(1);
        check(p0.encounterId.equals("4934378019443892886") && p0.speciesId == 415 && p0.gender == 1 && p0.details.cp == 179 && p0.details.level == 14
            && p0.details.ivs.same(NearbyData.Ivs.of(14, 8, 4)) && p0.expiresAtUnixMs == (now / 1000 + 600) * 1000 && p0.fetchedMs == 88, "PogoMap.fr Pokemon with stats");
        check(p1.details == null && p1.expiresAtUnixMs == 0 && p1.gender == 3, "PogoMap.fr: null stats stay unknown (not 0), unverified timer unknown");
        boolean refused = false;
        try { PogoMapClient.parse("{\"errors\":[{\"message\":\"x\"}]}", 1, now, 0, LAT, LON, 1); } catch (NearbyProvider.Failure e) { refused = true; }
        check(refused, "PogoMap.fr answer without data rejected");
        StringBuilder many = new StringBuilder("{\"data\":{\"pokemon\":[");
        for (int i = 599; i >= 0; i--) many.append("{\"id\":\"").append(i + 1).append("\",\"lat\":").append(LAT + i * 1e-5).append(",\"lon\":").append(LON).append(",\"pokemon_id\":1}").append(i > 0 ? "," : "]}}");
        NearbyData.ProviderSnapshot dense = PogoMapClient.parse(many.toString(), 1, now, 0, LAT, LON, 1);
        check(dense.records.size() == NearbyProvider.MAX_RECORDS && dense.records.get(0).encounterId.equals("1")
            && dense.records.get(NearbyProvider.MAX_RECORDS - 1).encounterId.equals(Integer.toString(NearbyProvider.MAX_RECORDS)), "PogoMap.fr: a dense answer keeps the nearest");
        JSONObject sent = new JSONObject(PogoMapClient.body(LAT, LON, 1)).getJSONObject("variables");
        check(sent.getDouble("minLat") < LAT && sent.getDouble("maxLat") > LAT && sent.getDouble("minLon") < LON && sent.getDouble("maxLon") > LON
            && Math.abs(sent.getDouble("maxLat") - sent.getDouble("minLat") - 2 / 111.0) < 1e-5
            && sent.getJSONObject("filters").getJSONObject("onlyIvOr").getJSONArray("iv").getInt(0) == -1, "PogoMap.fr request: a box around the location, every IV");
        JSONObject hundos = new JSONObject(PogoMapClient.body(new double[]{41, 51.5, -5.5, 9.75}, 100)).getJSONObject("variables");
        check(hundos.getDouble("minLat") == 41 && hundos.getDouble("maxLat") == 51.5 && hundos.getDouble("minLon") == -5.5 && hundos.getDouble("maxLon") == 9.75
            && hundos.getJSONObject("filters").getJSONObject("onlyIvOr").getJSONArray("iv").toString().equals("[100,100]")
            && new JSONObject(PogoMapClient.body(new double[]{41, 51.5, -5.5, 9.75}, 0)).getJSONObject("variables").getJSONObject("filters")
                .getJSONObject("onlyIvOr").getJSONArray("iv").getInt(0) == -1, "PogoMap.fr Sniper request: the box as given, the IV floor sent to the site");
        check(PogoMapClient.list(pm).length() == 4, "PogoMap.fr Sniper read: the site's records as they came");
        // Feeds > PogoMap.fr: the same records, read by the LivePokeMap screen's parser.
        LiveFeedData.Snapshot listed = LiveFeedData.parse(PogoMapClient.viewport(PogoMapClient.list(pm), false), now, 3, 3);
        check(listed.entries.size() == 2 && listed.effectiveKm == 3 && listed.refreshSeconds == 60 && listed.note.isEmpty(),
            "PogoMap.fr list: records without an ID or position skipped, refreshed once a minute");
        LiveFeedData.Entry l0 = listed.entries.get(0), l1 = listed.entries.get(1);
        check(l0.id.equals("pokemon:4934378019443892886") && l0.dexId == 415 && l0.cp == 179 && l0.level == 14 && l0.hasStats
            && Math.abs(l0.iv - 26 * 100.0 / 45) < 1e-9 && l0.attrs.atkIv == 14 && l0.attrs.defIv == 8 && l0.attrs.staIv == 4 && l0.attrs.gender == 1
            && l0.expiresAt == (now / 1000 + 600) * 1000, "PogoMap.fr list: a Pokemon with stats, as LivePokeMap's are");
        check(!l1.hasStats && l1.iv < 0 && l1.cp < 0 && l1.dexId == 459 && l1.expiresAt == (now / 1000 + 600) * 1000,
            "PogoMap.fr list: null stats stay unknown, the site's despawn estimate is kept");
        check(LiveFeedData.parse(PogoMapClient.viewport(PogoMapClient.list(pm), true), now, 0, 0).note.contains("only sends 100% IV"),
            "PogoMap.fr list: Global says it is 100% IV only");
        JSONObject known = new JSONObject(PogoMapClient.body(new double[]{41, 51.5, -5.5, 9.75}, new int[]{0, 96}, new int[]{20, 54}))
            .getJSONObject("variables").getJSONObject("filters").getJSONObject("onlyIvOr");
        check(known.getJSONArray("iv").toString().equals("[0,96]") && known.getJSONArray("level").toString().equals("[20,54]")
            && sent.getJSONObject("filters").getJSONObject("onlyIvOr").getJSONArray("level").toString().equals("[1,55]"),
            "PogoMap.fr list: the IV and level ranges are sent to the site; other reads keep its default level range");
        double[] around = PogoMapClient.box(LAT, LON, 5);
        check(Math.abs(around[1] - around[0] - 10 / 111.0) < 1e-9 && Math.abs((around[0] + around[1]) / 2 - LAT) < 1e-9
            && around[3] - around[2] >= around[1] - around[0], "PogoMap.fr list: the box holds the whole radius");
    }

    static String json(long session, long seq, String status, JSONArray rows) throws Exception {
        JSONObject o = new JSONObject().put("session", session).put("seq", seq).put("status", status).put("complete", true);
        if (rows != null) o.put("rows", rows);
        return o.toString();
    }
    static JSONArray one(String id, int species, double lat, double lon) throws Exception {
        return new JSONArray().put(new JSONObject().put("id", id).put("species", species).put("lat", lat).put("lon", lon));
    }

    static void controller() throws Exception {
        FakeClock clock = new FakeClock();
        NearbyController c = new NearbyController(clock);
        long closed = c.session();
        check(c.config(true).equals("Y1|" + closed + "|0"), "Closed view keeps the reader off");
        check(!c.accept(json(closed, 1, "empty", null)), "Snapshots are ignored while closed");
        c.open();
        long s = c.session();
        check(s != closed && c.config(true).equals("Y1|" + s + "|1") && c.config(false).endsWith("|0"), "Open view: on only while the game is live");
        check(c.view(LAT, LON).state == NearbyController.NativeState.WAITING, "Waiting before the first snapshot");
        check(!c.accept(json(closed, 1, "ready", one("1", 25, LAT, LON))), "Late snapshot from the previous session rejected");
        check(c.accept(json(s, 2, "ready", one("1", 25, LAT, LON))), "Current snapshot accepted");
        check(!c.accept(json(s, 2, "ready", one("2", 25, LAT, LON))) && !c.accept(json(s, 1, "empty", null)), "Out-of-order snapshots rejected");
        NearbyController.View v = c.view(LAT, LON);
        check(v.state == NearbyController.NativeState.READY && v.rows.size() == 1 && v.complete, "Ready view");

        // Unavailable keeps the last rows briefly, stale, then clears them; a valid empty snapshot clears at once.
        check(c.accept(json(s, 3, "unavailable", null)), "Unavailable accepted");
        v = c.view(LAT, LON);
        check(v.state == NearbyController.NativeState.STALE && v.rows.size() == 1, "Stale rows kept briefly");
        pass(clock, c, NearbyController.STALE_KEEP_MS + 1);
        v = c.view(LAT, LON);
        check(v.state == NearbyController.NativeState.UNAVAILABLE && v.rows.isEmpty(), "Stale rows cleared");
        check(c.accept(json(s, 4, "ready", one("1", 25, LAT, LON))) && c.accept(json(s, 5, "empty", null)), "Ready then empty");
        v = c.view(LAT, LON);
        check(v.state == NearbyController.NativeState.EMPTY && v.rows.isEmpty(), "Empty clears");

        // Fixture enrichment: accepted for this session only, removed when old.
        check(c.accept(json(s, 6, "ready", one("9007199254740993", 25, LAT, LON))), "Row for enrichment");
        NearbyFixtureProvider fx = new NearbyFixtureProvider(true, null);
        long token = c.beginFetch();
        NearbyData.ProviderSnapshot answer = fx.fetch(token, LAT, LON, 2, c.nativeRows(), clock.unixMs(), clock.monotonicMs());
        check(c.acceptProvider(answer), "Provider answer for the current session");
        v = c.view(LAT, LON);
        check(v.enriched == 1 && v.rows.get(0).usesProvider(), "Unknown stats become fixture stats");
        pass(clock, c, NearbyController.PROVIDER_FRESH_MS + 1);
        check(c.accept(json(s, 7, "ready", one("9007199254740993", 25, LAT, LON))), "Native keeps updating");
        v = c.view(LAT, LON);
        check(v.enriched == 0 && v.rows.size() == 1 && !v.rows.get(0).usesProvider(), "Stale enrichment removed, native row kept");

        // Teleport and account switch invalidate, and late answers are rejected.
        long before = c.beginFetch();
        check(!c.observe("acct-a", LAT, LON), "First look sets the anchor");
        check(!c.observe("acct-a", NearbyFixtureProvider.offset(LAT, LON, 50, 0)[0], LON), "Ordinary movement keeps the session");
        check(c.observe("acct-a", LAT + 0.01, LON), "Teleport invalidates");
        check(c.session() != before && !c.acceptProvider(fx.fetch(before, LAT, LON, 2, new ArrayList<>(), clock.unixMs(), clock.monotonicMs())), "Late provider answer rejected after teleport");
        check(c.view(LAT, LON).state == NearbyController.NativeState.WAITING, "Rows cleared after teleport");
        long s2 = c.session();
        check(c.observe("acct-b", LAT + 0.01, LON) && c.session() != s2, "Account switch invalidates");
        check(!c.accept(json(s2, 99, "ready", one("1", 25, LAT, LON))), "Late snapshot from before the switch rejected");
        c.close();
        check(c.config(true).endsWith("|0") && c.view(LAT, LON).rows.isEmpty(), "Closing turns the reader off and clears");

        // The lease: touching keeps the reader on; it lapses without touches and starts a new session.
        c.touch();
        long leased = c.session();
        pass(clock, c, 20_000);
        check(c.session() == leased && c.config(true).endsWith("|1"), "Touches keep the lease");
        check(c.accept(json(leased, 1, "ready", one("1", 25, LAT, LON))), "Leased session accepts");
        clock.advance(NearbyController.LEASE_MS + 1);
        check(c.config(true).endsWith("|0") && c.session() != leased && !c.accept(json(leased, 2, "ready", one("1", 25, LAT, LON))), "Lapsed lease: reader off, old session rejected");
        c.touch();
        check(c.view(LAT, LON).state == NearbyController.NativeState.WAITING && c.config(true).endsWith("|1"), "A new lease starts clean");
        check(NearbyController.PRIORITY.equals(java.util.Arrays.asList(IflowNearbyClient.NAME, NycPokeMapClient.NAME, NearbyLivePokeMap.NAME)), "Feed priority names");

        // Sorting: by distance in 25 m steps, then stable by encounter ID, so walking does not reshuffle rows.
        double[] n5 = at(5, 0), n20 = at(20, 0), n40 = at(40, 0);
        List<NearbyData.Row> rows = new ArrayList<>();
        rows.add(new NearbyData.Row(nat("30", 1, n40[0], n40[1], null), NearbyData.Match.NONE, null, false));
        rows.add(new NearbyData.Row(nat("200", 1, n5[0], n5[1], null), NearbyData.Match.NONE, null, false));
        rows.add(new NearbyData.Row(nat("100", 1, n20[0], n20[1], null), NearbyData.Match.NONE, null, false));
        NearbyController.sort(rows, LAT, LON);
        check(rows.get(0).base.encounterId.equals("100") && rows.get(1).base.encounterId.equals("200") && rows.get(2).base.encounterId.equals("30"), "Distance step then ID order");
    }

    static void nycPokeMap() throws Exception {
        final double NYC_LAT = 40.7549, NYC_LON = -73.9840;
        final double SYD_LAT = -33.8688, SYD_LON = 151.2093;
        final double SG_LAT = 1.3521, SG_LON = 103.8198;
        final double VAN_LAT = 49.2827, VAN_LON = -123.1207;
        final double LON_LAT = 51.5074, LON_LON = -0.1278;
        check(NycPokeMapClient.City.forPosition(NYC_LAT, NYC_LON) == NycPokeMapClient.City.NYC, "Midtown matches NYC");
        check(NycPokeMapClient.City.forPosition(SYD_LAT, SYD_LON) == NycPokeMapClient.City.SYDNEY, "Sydney matches SYD");
        check(NycPokeMapClient.City.forPosition(SG_LAT, SG_LON) == NycPokeMapClient.City.SINGAPORE, "Singapore matches SG");
        check(NycPokeMapClient.City.forPosition(VAN_LAT, VAN_LON) == NycPokeMapClient.City.VANCOUVER, "Vancouver matches VAN");
        check(NycPokeMapClient.City.forPosition(LON_LAT, LON_LON) == NycPokeMapClient.City.LONDON, "London matches LON");
        check(NycPokeMapClient.City.forPosition(LAT, LON) == null && NycPokeMapClient.City.forPosition(0, 0) == null
            && NycPokeMapClient.City.forPosition(Double.NaN, NYC_LON) == null, "Non-covered/NaN excluded");

        NycPokeMapClient.NearbyAdapter adapter = new NycPokeMapClient.NearbyAdapter();
        check(!adapter.readyAt(LAT, LON) && adapter.readyAt(NYC_LAT, NYC_LON) && adapter.readyAt(SYD_LAT, SYD_LON), "Adapter active only in supported cities");
        check(adapter.minIntervalMs() == 30_000L && !adapter.refreshOnMove(), "Adapter rate limits");
        boolean threwOut = false;
        try { adapter.fetch(1, LAT, LON, 2, null, NOW, 1); } catch (NearbyProvider.Failure f) { threwOut = adapter.notReadyReason().equals(f.getMessage()); }
        check(threwOut, "Fetch refuses outside covered cities without network");

        String nUrl = NycPokeMapClient.City.NYC.nearbyUrl(NYC_LAT, NYC_LON, 9, 1797450560000L);
        check(nUrl.startsWith("https://nycpokemap.com/query2.php?bounds=") && nUrl.endsWith("&since=0&time=1797450560000"), "NYC viewport URL");
        String sydUrl = NycPokeMapClient.City.SYDNEY.nearbyUrl(SYD_LAT, SYD_LON, 2, 1797450560000L);
        check(sydUrl.startsWith("https://sydneypogomap.com/query2.php?bounds="), "Sydney viewport URL");

        // RateLimiter enforces 30s Pokémon, 60s Raids, 5s cross-endpoint, and shared 429 exponential backoff.
        NycPokeMapClient.BackoffState bo = new NycPokeMapClient.BackoffState();
        NycPokeMapClient.RateLimiter rl = new NycPokeMapClient.RateLimiter(bo);
        NycPokeMapClient.RateLimiter rlFeed = new NycPokeMapClient.RateLimiter(bo);
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 10_000) == 0, "First Nearby Pokémon slot allowed");
        check(rlFeed.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 12_500) == 0, "Independent Feed Pokémon slot not starved by Nearby");
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 39_999) == 1, "Repeat Nearby Pokémon blocked until 30s");
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.RAIDS, 12_000) == 3_000, "Cross-endpoint 5s gap enforced");
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.RAIDS, 15_000) == 0, "Raids slot allowed after cross-gap");
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.RAIDS, 74_999) == 1, "Repeat Raids blocked until 60s");
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 40_000) == 0, "Pokémon allowed after 30s");
        long wait = rl.recordFailure(429, 45_000, 40_000);
        check(wait == 45_000 && rl.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 84_999) == 1
            && rlFeed.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 84_999) == 1, "429 Retry-After blocks both Nearby and Feed");
        rl.recordSuccess();
        check(rl.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, 85_000) == 0, "Unlocked after backoff");

        // Local radius targets only the player's city (0 wasted calls to distant cities).
        check(NycPokeMapClient.targetCities(null, SYD_LAT, SYD_LON, 10).equals(Collections.singletonList(NycPokeMapClient.City.SYDNEY)), "Local radius picks only matching city");
        check(NycPokeMapClient.targetCities(null, LAT, LON, 0).size() == 5, "All Cities queries all 5 domains when radius=0");

        // Nearby parser: boundary IVs (0..15), unknown stats (-1), expired/outside-city dropped, malformed rejected.
        long now = 1_797_450_500_000L;
        long nowSec = now / 1000L;
        String nycJson = "{\"pokemons\":["
            + "{\"pokemon_id\":1,\"lat\":40.7550,\"lng\":-73.9840,\"despawn\":" + (nowSec + 600) + ",\"cp\":639,\"attack\":1,\"defence\":9,\"stamina\":3,\"gender\":1,\"level\":24,\"size\":3},"
            + "{\"pokemon_id\":25,\"lat\":40.7551,\"lng\":-73.9841,\"despawn\":" + (nowSec + 300) + ",\"cp\":-1,\"attack\":-1,\"defence\":-1,\"stamina\":-1,\"gender\":0,\"level\":-1},"
            + "{\"pokemon_id\":132,\"lat\":40.7552,\"lng\":-73.9842,\"despawn\":" + (nowSec - 10) + ",\"cp\":100,\"attack\":15,\"defence\":15,\"stamina\":15,\"level\":10},"
            + "{\"pokemon_id\":6,\"lat\":37.7749,\"lng\":-122.4194,\"despawn\":" + (nowSec + 300) + ",\"cp\":500,\"attack\":15,\"defence\":15,\"stamina\":15,\"level\":20},"
            + "{\"pokemon_id\":7,\"lat\":40.7553,\"lng\":-73.9843,\"despawn\":" + (nowSec + 300) + ",\"cp\":500,\"attack\":16,\"defence\":15,\"stamina\":15,\"level\":20}"
            + "]}";
        NearbyData.ProviderSnapshot nSnap = NycPokeMapClient.parseNearby(NycPokeMapClient.City.NYC, nycJson, 3, now, 555, NYC_LAT, NYC_LON, 2);
        check(nSnap.records.size() == 3 && nSnap.records.get(0).details.ivs.toString().equals("1/9/3"), "Valid IVs parsed from defence key");
        check(nSnap.records.get(1).details == null && nSnap.records.get(1).gender == null, "Unknown -1 stats omitted cleanly");
        check(nSnap.records.get(2).details.ivs == null, "Out-of-range IV 16 dropped");
        for (String bad : new String[]{"", "{}", "<html>nope</html>", "{\"pokemons\":123}"}) {
            boolean threw = false;
            try { NycPokeMapClient.parseNearby(NycPokeMapClient.City.NYC, bad, 1, now, 0, NYC_LAT, NYC_LON, 2); } catch (NearbyProvider.Failure f) { threw = true; }
            check(threw, "Rejects malformed CityMaps envelope: " + bad);
        }

        // Feed validation + consolidated Bulk CSV query URL + multi-city parsing.
        PogoFeedFilters unfiltered = new PogoFeedFilters();
        check(NycPokeMapClient.missingSearchRequirement(null, unfiltered, NYC_LAT, NYC_LON, 0) != null, "Blocks unfiltered city-wide query");
        check(NycPokeMapClient.missingSearchRequirement(null, unfiltered, LAT, LON, 2) != null, "Blocks local search when outside supported cities");
        check(NycPokeMapClient.missingSearchRequirement(NycPokeMapClient.City.SYDNEY, unfiltered, NYC_LAT, NYC_LON, 2) != null, "Blocks local SYD search while standing in NYC");
        check(NycPokeMapClient.missingSearchRequirement(null, unfiltered, NYC_LAT, NYC_LON, 2) == null, "Allows <=3 km NYC local bounds");

        org.json.JSONObject names = new org.json.JSONObject("{\"1\":\"Bulbasaur\",\"16\":\"Pidgey\",\"38\":\"Ninetales\",\"122\":\"Mr. Mime\",\"132\":\"Ditto\",\"258\":\"Mudkip\"}");
        java.util.List<PogoFeedFilters.BulkTarget> bulk = PogoFeedFilters.parseBulkCsv("Mudkip,0/14/14\nAlolan Ninetales,0/14/12\nMr. Mime,x/15/15\n", names);
        org.json.JSONObject bfJson = new PogoFeedFilters().toStoredJson().put("bulk_targets", PogoFeedFilters.bulkTargetsToJson(bulk));
        PogoFeedFilters bf = PogoFeedFilters.fromJson(bfJson);
        check(NycPokeMapClient.missingSearchRequirement(null, bf, LAT, LON, 0) == null, "All-Cities Bulk CSV allowed even when outside cities");
        String fUrl = NycPokeMapClient.searchUrl(NycPokeMapClient.City.NYC, LAT, LON, 0, bf, now);
        check(fUrl.contains("mons=258,38,122") && fUrl.contains("minIV=57") && !fUrl.contains("bounds="), "Bulk CSV consolidated into one query2 URL");
        String fSydBulkUrl = NycPokeMapClient.searchUrl(NycPokeMapClient.City.SYDNEY, SYD_LAT, SYD_LON, 10, bf, now);
        check(fSydBulkUrl.startsWith("https://sydneypogomap.com/query2.php?mons=258,38,122") && !fSydBulkUrl.contains("bounds="), "Sydney Bulk URL omits bounds");
        String fUnfilteredUrl = NycPokeMapClient.searchUrl(NycPokeMapClient.City.NYC, NYC_LAT, NYC_LON, 2, unfiltered, now);
        check(fUnfilteredUrl.contains("bounds="), "Unfiltered local search uses viewport bounds=");
        PogoFeedFilters hundo100 = PogoFeedFilters.fromJson(new org.json.JSONObject().put("min_iv", 100));
        String fHundoLocalUrl = NycPokeMapClient.searchUrl(NycPokeMapClient.City.NYC, NYC_LAT, NYC_LON, 10, hundo100, now);
        check(fHundoLocalUrl.contains("alwaysHundo=1") && !fHundoLocalUrl.contains("bounds="), "100% IV search uses alwaysHundo=1 without bounds=");
        PogoFeedFilters mixedZero = PogoFeedFilters.fromJson(new org.json.JSONObject().put("min_iv", 100).put("exact_iv", "0/0/0"));
        check(NycPokeMapClient.missingSearchRequirement(NycPokeMapClient.City.NYC, mixedZero, NYC_LAT, NYC_LON, 0) != null, "min_iv=100 with exact_iv=0/0/0 rejected city-wide");
        check(!NycPokeMapClient.searchUrl(NycPokeMapClient.City.NYC, NYC_LAT, NYC_LON, 2, mixedZero, now).contains("alwaysHundo=1"), "exact_iv=0/0/0 overrides min_iv=100 cleanly");

        String bulkFeedJson = "{\"pokemons\":["
            + "{\"pokemon_id\":258,\"lat\":40.7550,\"lng\":-73.9840,\"despawn\":" + (nowSec + 400) + ",\"cp\":400,\"attack\":0,\"defence\":14,\"stamina\":14,\"level\":15,\"size\":1},"
            + "{\"pokemon_id\":258,\"lat\":40.7555,\"lng\":-73.9845,\"despawn\":" + (nowSec + 400) + ",\"cp\":410,\"attack\":1,\"defence\":14,\"stamina\":14,\"level\":15},"
            + "{\"pokemon_id\":122,\"lat\":40.7560,\"lng\":-73.9850,\"despawn\":" + (nowSec + 400) + ",\"cp\":900,\"attack\":7,\"defence\":15,\"stamina\":15,\"level\":22}"
            + "]}";
        PogoFeedData.Snapshot pSnap = NycPokeMapClient.parseFeedPokemon(NycPokeMapClient.City.NYC, bulkFeedJson, bf, LAT, LON, 0, now, names);
        check(pSnap.entries.size() == 2 && pSnap.entries.get(0).dexId == 258 && pSnap.entries.get(1).dexId == 122, "Bulk matches exact + wildcard IVs");
        check(pSnap.entries.get(0).details.contains("0/14/14") && pSnap.entries.get(0).id.startsWith("nyc:"), "Details show A/D/S and city id prefix");

        String sydJson = "{\"pokemons\":[{\"pokemon_id\":258,\"lat\":-33.8688,\"lng\":151.2093,\"despawn\":" + (nowSec + 400) + ",\"cp\":400,\"attack\":0,\"defence\":14,\"stamina\":14,\"level\":15}]}";
        PogoFeedData.Snapshot sydSnap = NycPokeMapClient.parseFeedPokemon(NycPokeMapClient.City.SYDNEY, sydJson, bf, LAT, LON, 0, now, names);
        check(sydSnap.entries.size() == 1 && sydSnap.entries.get(0).id.startsWith("syd:") && sydSnap.entries.get(0).details.endsWith("SYD"), "Sydney tag and id prefix separated from NYC");

        // Raids parser + ugly gym name sanitization + egg/ex filter.
        String raidsJson = "{\"raids\":["
            + "{\"gym_name\":\"Central\\nPark\\t\\u0001Gym\",\"lat\":40.768,\"lng\":-73.981,\"raid_start\":" + (nowSec - 60) + ",\"raid_end\":" + (nowSec + 1200) + ",\"pokemon_id\":150,\"level\":5,\"cp\":50000,\"team\":1,\"is_exclusive\":1},"
            + "{\"gym_name\":\"Egg Gym\",\"lat\":40.769,\"lng\":-73.982,\"raid_start\":" + (nowSec + 300) + ",\"raid_end\":" + (nowSec + 2400) + ",\"pokemon_id\":0,\"level\":5,\"cp\":-1,\"team\":2,\"is_exclusive\":0},"
            + "{\"gym_name\":\"Ended\",\"lat\":40.769,\"lng\":-73.982,\"raid_start\":" + (nowSec - 2000) + ",\"raid_end\":" + (nowSec - 10) + ",\"pokemon_id\":150,\"level\":5,\"cp\":50000,\"team\":1,\"is_exclusive\":0}"
            + "]}";
        org.json.JSONObject raidSpec = new org.json.JSONObject("{\"filter_by\":\"tier\",\"tiers\":[5],\"status\":\"active\",\"exclusive_mode\":\"ex_only\"}");
        PogoFeedData.Snapshot rSnap = NycPokeMapClient.parseFeedRaids(NycPokeMapClient.City.NYC, raidsJson, raidSpec, NYC_LAT, NYC_LON, 5, now, names);
        check(rSnap.entries.size() == 1 && rSnap.entries.get(0).raidBossLive && !rSnap.entries.get(0).details.contains("\n") && !rSnap.entries.get(0).details.contains("\u0001"), "Active EX raid kept and ugly gym control chars stripped");

        // Batch runner: skips cooling cities, keeps partial results when one city fails, and rejects if zero run.
        long liveMono = NycPokeMapClient.monotonicMs();
        check(NycPokeMapClient.City.LONDON.feedLimiter.tryAcquire(NycPokeMapClient.Endpoint.POKEMON, liveMono) == 0, "Seed LON cooldown");
        java.util.List<NycPokeMapClient.City> batchList = Arrays.asList(NycPokeMapClient.City.NYC, NycPokeMapClient.City.SYDNEY, NycPokeMapClient.City.LONDON);
        PogoFeedData.Snapshot bSnap = NycPokeMapClient.fetchBatch(batchList, NycPokeMapClient.Endpoint.POKEMON, 30, c -> {
            if (c == NycPokeMapClient.City.SYDNEY) throw new NycPokeMapClient.RequestException("SYD down", 503, 0);
            return pSnap;
        });
        check(bSnap.entries.size() == 2 && bSnap.note.contains("Cooldown: LON") && bSnap.note.contains("Unavailable: SYD"), "Batch keeps NYC results and reports cooling + failed cities");
        boolean rejectedAllSkipped = false;
        try { NycPokeMapClient.fetchBatch(Collections.singletonList(NycPokeMapClient.City.LONDON), NycPokeMapClient.Endpoint.POKEMON, 30, c -> pSnap); }
        catch (NycPokeMapClient.RequestException re) { rejectedAllSkipped = re.getMessage().contains("Cooldown: LON"); }
        check(rejectedAllSkipped, "Batch throws instead of returning fake empty snapshot when all cities skipped");
    }
}

/** Stands in for the keystore-backed session: PogoMapClient is only parsed here, never signed in. */
final class LiveFeedSession {
    boolean signedIn() { return false; }
    String token() { return null; }
    void save(String token) {}
    void clear() {}
}
