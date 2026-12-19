package dev.pgrazor;

public final class ShundoPacingTest {
    private static void check(boolean condition, String what) {
        if (!condition) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        check(ShundoPacing.waitReason(true,true,true,true,true).isEmpty(), "healthy search is unchanged");
        check(ShundoPacing.waitReason(true,true,true,false,false).contains("game account"), "location working during account handoff must not permit teleport");
        check(ShundoPacing.waitReason(true,true,true,true,false).contains("game readiness"), "native prerequisites are required");
        check(ShundoPacing.waitReason(true,true,false,true,true).startsWith("Paused"), "background or disabled location cannot teleport");
        check(!ShundoPacing.waitReason(false,true,true,true,true).isEmpty(), "adapter absent");
        check(!ShundoPacing.waitReason(true,false,true,true,true).isEmpty(), "location unknown");
        check(ShundoPacing.feedDelay(4000, false) == ShundoPacing.FEED_MS, "a full queue waits the long interval");
        check(ShundoPacing.feedDelay(ShundoPacing.FEED_LOW_QUEUE, false) == ShundoPacing.FEED_MS, "the threshold itself is not low");
        check(ShundoPacing.feedDelay(ShundoPacing.FEED_LOW_QUEUE - 1, false) == ShundoPacing.FEED_SOON_MS, "a short queue reads again soon");
        check(ShundoPacing.feedDelay(0, false) == ShundoPacing.FEED_SOON_MS, "an empty queue reads again soon");
        check(ShundoPacing.feedDelay(4000, true) == ShundoPacing.FEED_SOON_MS, "a failed read retries soon");

        check(ShundoPacing.LIVE_AREAS.length == ShundoPacing.LIVE_AREA_LABELS.length, "live area labels match options");
        check(ShundoPacing.liveArea("eu").equals("eu") && ShundoPacing.liveArea("moon").equals("world") && ShundoPacing.liveArea(null).equals("world") && ShundoPacing.liveArea("").equals("world"), "unknown live area is the whole world");
        check(ShundoPacing.liveArea("eu,na").equals("na,eu") && ShundoPacing.liveArea("eu,moon").equals("world") && ShundoPacing.liveArea("na,sa,eu,af,as,oc").equals("world"), "region lists are ordered; every region is the whole world");
        check(ShundoPacing.liveAreaLabel("world").equals("Whole world") && ShundoPacing.liveAreaLabel("eu").equals("Europe") && ShundoPacing.liveAreaLabel("na,eu").equals("2 regions"), "area labels");
        check(ShundoPacing.liveAreaPicked("na,eu", 2) && !ShundoPacing.liveAreaPicked("na,eu", 1) && !ShundoPacing.liveAreaPicked("world", 0), "picked regions");
        for (String a : ShundoPacing.LIVE_AREAS) {
            double[] b = ShundoPacing.liveBox(a, 0, Double.NaN, Double.NaN);
            check(b[0] < b[1] && b[2] < b[3] && b[0] >= -85 && b[1] <= 85 && b[2] >= -180 && b[3] <= 180, "area box is valid: " + a);
        }
        double[] world = ShundoPacing.liveBox("world", 0, 40, -100), eu = ShundoPacing.liveBox("eu", 0, 40, -100), both = ShundoPacing.liveBox("na,eu", 0, 40, -100);
        check(world[2] == -180 && world[3] == 180, "no limit and no area asks for the world");
        check(eu[0] <= 48.85 && eu[1] >= 48.85 && eu[2] <= 2.35 && eu[3] >= 2.35 && eu[3] - eu[2] < 100, "Europe holds Paris and is smaller than the world");
        check(both[2] == -168 && both[3] == 45 && both[0] == 7 && both[1] == 72, "two regions ask for the box around both");
        check(ShundoPacing.inLiveArea("na,eu", 48.85, 2.35) && ShundoPacing.inLiveArea("na,eu", 40.7, -74) && !ShundoPacing.inLiveArea("na,eu", 20, -20) && !ShundoPacing.inLiveArea("eu", 35.7, 139.7), "spawns between the picked regions are dropped");
        check(ShundoPacing.inLiveArea("world", 20, -20) && ShundoPacing.inLiveArea("as", 35.7, 139.7) && ShundoPacing.inLiveArea("oc", -33.9, 151.2), "world takes everything; Tokyo is Asia, Sydney Oceania");
        double[] near = ShundoPacing.liveBox("eu", 25, 40, -100);
        check(Math.abs((near[1] - near[0]) / 2 * 111 - 25) < 0.01 && near[0] < 40 && near[1] > 40, "a max distance wins over the area and spans it north to south");
        check((near[3] - near[2]) / 2 * 111 * Math.cos(Math.toRadians(near[1])) >= 24.99, "the distance box is wide enough at its narrow edge");
        check(ShundoPacing.liveBox("eu", 25, Double.NaN, Double.NaN)[3] == eu[3], "an unknown start uses the area");
        check(ShundoPacing.liveBox("oc", 500, -17, 179)[3] == 180 && ShundoPacing.liveBox("oc", 500, -17, 179)[2] == 110, "a box across the 180th meridian uses the area");
        check(ShundoPacing.liveBox("world", 500, 84, 10)[2] == -180, "a box past the pole uses the area");
        check(ShundoPacing.LIVE_INTERVALS.length == ShundoPacing.LIVE_INTERVAL_LABELS.length, "live interval labels match options");
        for (int s : new int[]{30, 60, 180, 300, 600})
            check(ShundoPacing.liveInterval(String.valueOf(s)) == s, "known live interval kept: " + s);
        check(ShundoPacing.liveInterval("45") == ShundoPacing.LIVE_DEFAULT_S, "unknown live interval defaults to 5 minutes");
        check(ShundoPacing.liveInterval("") == ShundoPacing.LIVE_DEFAULT_S, "empty live interval defaults to 5 minutes");
        check(ShundoPacing.liveInterval(null) == ShundoPacing.LIVE_DEFAULT_S, "null live interval defaults to 5 minutes");
        check(ShundoPacing.liveDelay(300, 15_000, 0.5) == 300_000, "neutral jitter preserves configured 5 minute delay");
        check(ShundoPacing.liveDelay(30, 15_000, 0.5) == 30_000, "explicit 30 second choice is honored");
        check(ShundoPacing.liveDelay(60, 15_000, 0.5) == 60_000, "explicit 1 minute choice is honored");
        check(ShundoPacing.liveDelay(180, 15_000, 0.5) == 180_000, "explicit 3 minute choice is honored");
        check(ShundoPacing.liveDelay(600, 15_000, 0.5) == 600_000, "explicit 10 minute choice is honored");
        check(ShundoPacing.liveDelay(30, 15_000, 0.0) == 24_000, "low jitter reduces delay by 20% above floor");
        check(ShundoPacing.liveDelay(30, 15_000, 1.0) == 36_000, "high jitter increases delay by 20%");
        check(ShundoPacing.liveDelay(30, 15_000, -5.0) == 24_000, "out-of-range low jitter is clamped");
        check(ShundoPacing.liveDelay(30, 15_000, 5.0) == 36_000, "out-of-range high jitter is clamped");
        check(ShundoPacing.liveDelay(30, 45_000, 0.5) == 45_000, "server refresh floor is respected");
        check(ShundoPacing.liveDelay(30, -10_000, 0.5) == 30_000, "negative server refresh is ignored");
        check(ShundoPacing.liveDelay(30, 15_000, Double.NaN) == 30_000, "non-finite jitter falls back to neutral");
        check(ShundoPacing.rescheduleLive(0, 600, 0.5) == 0, "unpolled session stays ready immediately");
        check(ShundoPacing.rescheduleLive(100_000, 600, 0.5) == 700_000, "lengthening interval waits from last poll without immediate fetch");
        check(ShundoPacing.rescheduleLive(100_000, 60, 0.5) == 160_000, "shortening interval becomes due once elapsed from last poll");

        ShundoPacing.EmptyStops stops = new ShundoPacing.EmptyStops();
        check(!stops.missed(0, 78) && !stops.missed(0, 78) && !stops.missed(0, 78), "three empty stops are not enough");
        check(stops.missed(0, 78), "the fourth empty stop in a row stops the sniper");

        stops = new ShundoPacing.EmptyStops();
        stops.missed(0, 78); stops.missed(0, 78); stops.missed(0, 78);
        check(!stops.missed(3, 78), "seeing wild Pokémon clears the count");
        check(!stops.missed(0, 78) && !stops.missed(0, 78) && !stops.missed(0, 78), "the count starts over after that");

        stops = new ShundoPacing.EmptyStops();
        stops.missed(0, 78); stops.missed(0, 78); stops.missed(0, 78);
        stops.reset();
        check(!stops.missed(0, 78), "a spawn found (reset) clears the count");

        stops = new ShundoPacing.EmptyStops();
        for (int i = 0; i < 10; i++) check(!stops.missed(0, ShundoPacing.EMPTY_MIN_SCANS - 1), "a hidden map never counts");
        stops.missed(0, 78); stops.missed(0, 78); stops.missed(0, 78);
        check(!stops.missed(0, 0), "a hidden map neither counts nor clears");
        check(stops.missed(0, 78), "the count carries on once the map is back");

        check("".equals(ShundoPacing.normalizeExactIv(null)), "null exact IV clears");
        check("".equals(ShundoPacing.normalizeExactIv("   ")), "blank exact IV clears");
        check("0/15/15".equals(ShundoPacing.normalizeExactIv(" 0 / 15 / 15 ")), "exact IV trims spaces");
        check("x/15/x".equals(ShundoPacing.normalizeExactIv("X/15/x")), "exact IV lowercases wildcard X");
        check("x/x/x".equals(ShundoPacing.normalizeExactIv("x/x/x")), "all-wildcard exact IV is accepted");
        check(ShundoPacing.normalizeExactIv("16/0/0") == null, "IV over 15 rejected");
        check(ShundoPacing.normalizeExactIv("-1/0/0") == null, "negative IV rejected");
        check(ShundoPacing.normalizeExactIv("01/0/0") == null, "leading zero rejected");
        check(ShundoPacing.normalizeExactIv("0/15") == null, "too few parts rejected");
        check(ShundoPacing.normalizeExactIv("0/15/15/1") == null, "too many parts rejected");
        check(ShundoPacing.normalizeExactIv("0/15/15\n") == null, "newline rejected");
        check(ShundoPacing.normalizeExactIv("0/15/1\u0001") == null, "control char rejected");
        check(ShundoPacing.normalizeExactIv("0/15/\"15\"") == null, "quotes rejected");
        check(ShundoPacing.normalizeExactIv("0/15/\t1") == null, "non-digit rejected");

        int[] pvp = ShundoPacing.parseExactIv("0/15/15");
        check(pvp != null && ShundoPacing.exactIvFloor(pvp) == 66 && ShundoPacing.exactIvCeiling(pvp) == 67, "0/15/15 floor/ceil");
        check(ShundoPacing.exactIvMatches(pvp, true, 66.7, 0, 15, 15), "0/15/15 exact match");
        check(!ShundoPacing.exactIvMatches(pvp, true, 66.7, 15, 15, 0), "0/15/15 rejects wrong order");
        check(!ShundoPacing.exactIvMatches(pvp, true, 66.7, -1, -1, -1), "0/15/15 rejects missing component IVs");
        check(!ShundoPacing.exactIvMatches(pvp, false, 66.7, 0, 15, 15), "unknown stats rejected");

        int[] wild = ShundoPacing.parseExactIv("0/x/15");
        check(wild != null && ShundoPacing.exactIvFloor(wild) == 33 && ShundoPacing.exactIvCeiling(wild) == 67, "0/x/15 floor/ceil");
        check(ShundoPacing.exactIvMatches(wild, true, 46.7, 0, 6, 15), "0/x/15 matches any defense 0..15");
        check(!ShundoPacing.exactIvMatches(wild, true, 50.0, 1, 6, 15), "0/x/15 rejects non-zero attack");

        int[] hundo = ShundoPacing.parseExactIv("15/15/15");
        check(hundo != null && ShundoPacing.exactIvFloor(hundo) == 100 && ShundoPacing.exactIvCeiling(hundo) == 100, "15/15/15 is 100..100");
        check(ShundoPacing.exactIvMatches(hundo, true, 100.0, -1, -1, -1), "15/15/15 matches 100% feed row without components");
        int[] nundo = ShundoPacing.parseExactIv("0/0/0");
        check(nundo != null && ShundoPacing.exactIvFloor(nundo) == 0 && ShundoPacing.exactIvCeiling(nundo) == 0, "0/0/0 is 0..0");
        check(ShundoPacing.exactIvMatches(nundo, true, 0.0, -1, -1, -1), "0/0/0 matches 0% feed row without components");
    }
}
