import dev.pgrazor.PogoFeedFilters;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Validation and serialisation checks for the shared display-filter model. Uses only synthesised
 * values (no captured account data). Standalone {@code main}; compile with PogoFeedFilters.java and an
 * {@code org.json} implementation on the classpath.
 */
public final class PogoFeedFiltersTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectReject(JSONObject o, String why) {
        boolean threw = false;
        try { PogoFeedFilters.fromJson(o); } catch (org.json.JSONException e) { threw = true; }
        check(threw, "Expected rejection: " + why);
    }

    public static void main(String[] args) throws Exception {
        // --- defaults: 21-key viewport, 8-key shinies, every default broad/off ---
        JSONObject def = new PogoFeedFilters().toViewportJson();
        check(def.length() == 21, "viewport carries all 21 keys");
        check(!def.getBoolean("show_all"), "default show_all false");
        check(def.getInt("min_iv") == 0 && def.getInt("max_iv") == 100, "default IV range broad");
        check(def.getInt("min_level") == 0 && def.getInt("max_level") == 50, "default level range broad");
        check("off".equals(def.getString("species_filter_mode")), "default species mode off");
        check(def.getJSONArray("species_filter_list").length() == 0, "default species list empty");
        check(def.getInt("pvp_max_rank") == 10, "default pvp_max_rank 10");
        check(!def.getBoolean("always_show_perfect") && !def.getBoolean("always_show_zero")
                && !def.getBoolean("always_show_rare") && !def.getBoolean("always_show_size"), "always-show off");
        check(!def.getBoolean("filter_xxs") && !def.getBoolean("filter_xxl"), "size filters off");
        check(!def.getBoolean("show_pvp_great") && !def.getBoolean("show_pvp_ultra")
                && !def.getBoolean("show_pvp_little"), "pvp toggles off");
        check(!def.getBoolean("show_my_shinies") && !def.getBoolean("shiny_only")
                && !def.getBoolean("show_my_backgrounds") && !def.getBoolean("background_only"), "feature toggles off");

        JSONObject defShiny = new PogoFeedFilters().toShiniesJson();
        check(defShiny.length() == 8, "my shinies carries exactly the 8-key subset");
        check(defShiny.has("species_filter_mode") && defShiny.has("species_filter_list")
                && defShiny.has("min_iv") && defShiny.has("max_iv") && defShiny.has("min_level")
                && defShiny.has("max_level") && defShiny.has("filter_xxs") && defShiny.has("filter_xxl"),
                "my shinies subset keys are exactly the captured eight");

        // --- captured-shape round trip, species de-duplication, order preservation ---
        JSONObject captured = new JSONObject("{\"show_all\":false,\"min_iv\":41,\"max_iv\":100,"
                + "\"min_level\":0,\"max_level\":50,\"always_show_perfect\":true,\"always_show_zero\":false,"
                + "\"always_show_rare\":true,\"always_show_size\":false,\"filter_xxs\":false,\"filter_xxl\":false,"
                + "\"species_filter_mode\":\"allowlist\",\"species_filter_list\":[415,242,113,774,415],"
                + "\"show_pvp_great\":false,\"show_pvp_ultra\":false,\"show_pvp_little\":false,\"pvp_max_rank\":10,"
                + "\"show_my_shinies\":true,\"shiny_only\":false,\"show_my_backgrounds\":true,\"background_only\":false}");
        PogoFeedFilters f = PogoFeedFilters.fromJson(captured);
        JSONObject vp = f.toViewportJson();
        check(vp.getInt("min_iv") == 41 && vp.getBoolean("always_show_perfect") && vp.getBoolean("always_show_rare"),
                "captured viewport values survive the round trip");
        check("allowlist".equals(vp.getString("species_filter_mode")), "allowlist mode survives");
        JSONArray list = vp.getJSONArray("species_filter_list");
        check(list.length() == 4 && list.getInt(0) == 415 && list.getInt(3) == 774,
                "species list de-duplicated with order preserved");
        check(vp.getBoolean("show_my_shinies") && vp.getBoolean("show_my_backgrounds"),
                "shiny/background toggles survive");
        JSONObject shy = f.toShiniesJson();
        check(shy.length() == 8 && shy.getInt("min_iv") == 41 && "allowlist".equals(shy.getString("species_filter_mode")),
                "shinies subset reflects the same filters");

        // --- rejection of malformed input and out-of-range values ---
        expectReject(new JSONObject().put("show_all", "yes"), "boolean given a string");
        expectReject(new JSONObject().put("min_iv", "41"), "number given a string");
        expectReject(new JSONObject().put("min_iv", 150), "min_iv above 100");
        expectReject(new JSONObject().put("max_level", 51), "max_level above 50");
        expectReject(new JSONObject().put("min_iv", 41.5), "fractional IV");
        expectReject(new JSONObject().put("min_iv", 80).put("max_iv", 50), "inverted IV range");
        expectReject(new JSONObject().put("min_level", 40).put("max_level", 30), "inverted level range");
        expectReject(new JSONObject().put("species_filter_mode", "blocklist"), "unknown species mode");
        expectReject(new JSONObject().put("species_filter_list", new JSONArray().put(0)), "species id below 1");
        expectReject(new JSONObject().put("species_filter_list", new JSONArray().put(1026)), "species id above max");
        expectReject(new JSONObject().put("pvp_max_rank", 0), "pvp rank below guard");
        expectReject(new JSONObject().put("pvp_max_rank", 100001), "pvp rank above guard");
        JSONArray oversized = new JSONArray();
        for (int i = 0; i < PogoFeedFilters.MAX_SPECIES_ID + 1; i++) oversized.put(1);
        expectReject(new JSONObject().put("species_filter_list", oversized), "oversized species array");

        // --- unknown keys ignored; null yields defaults ---
        PogoFeedFilters tolerant = PogoFeedFilters.fromJson(new JSONObject().put("totally_unknown", 5).put("min_iv", 50));
        check(tolerant.toViewportJson().getInt("min_iv") == 50, "unknown keys ignored, known key applied");
        check(PogoFeedFilters.fromJson(null).toViewportJson().length() == 21, "null argument yields defaults");

        // --- exact_iv (a/d/s with x wildcards) ---
        PogoFeedFilters emptyExact = new PogoFeedFilters();
        check(!emptyExact.hasExactIv() && "".equals(emptyExact.getExactIv()), "default exact_iv is empty");
        check("".equals(emptyExact.toStoredJson().getString("exact_iv")), "toStoredJson includes exact_iv");
        check(emptyExact.matchesExactIv(false, -1, -1, -1, -1), "off exact_iv matches any row");

        PogoFeedFilters pvp = PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", "0/15/15"));
        check(pvp.hasExactIv() && "0/15/15".equals(pvp.getExactIv()), "0/15/15 parses");
        check(pvp.toViewportJson().length() == 21 && !pvp.toViewportJson().has("exact_iv"), "viewport json keeps 21 wire keys");
        check("0/15/15".equals(pvp.toStoredJson().getString("exact_iv")), "stored json preserves exact_iv");
        check(pvp.matchesExactIv(true, 66.7, 0, 15, 15), "0/15/15 matches exact component stats");
        check(!pvp.matchesExactIv(true, 66.7, 15, 15, 0), "0/15/15 rejects permuted stats");
        check(!pvp.matchesExactIv(false, 66.7, 0, 15, 15), "0/15/15 rejects unknown stats");
        check(!pvp.matchesExactIv(true, 66.7, -1, -1, -1), "0/15/15 rejects missing component stats");

        PogoFeedFilters wild = PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", " X / 15 / 15 "));
        check("x/15/15".equals(wild.getExactIv()), "uppercase and spaces normalize to canonical x/15/15");
        check(wild.matchesExactIv(true, 33.3, 0, 15, 15), "x/15/15 matches 0/15/15");
        check(wild.matchesExactIv(true, 100.0, 15, 15, 15), "x/15/15 matches 15/15/15");
        check(!wild.matchesExactIv(true, 64.4, 0, 14, 15), "x/15/15 rejects 0/14/15");

        // --- forSearch (sniper search shape): exact pattern carried, band kept when no pattern ---
        PogoFeedFilters searchExact = PogoFeedFilters.forSearch("0/14/11", 55, 56, java.util.Arrays.asList(333));
        check(searchExact.hasExactIv() && "0/14/11".equals(searchExact.getExactIv()), "forSearch carries exact_iv for raw mode");
        check(searchExact.getMinIv() == 55 && searchExact.getMaxIv() == 56, "forSearch keeps percent bounds alongside exact");
        check(PogoFeedFilters.MODE_ALLOWLIST.equals(searchExact.getSpeciesMode())
                && searchExact.getSpeciesList().equals(java.util.Arrays.asList(333)), "forSearch species allowlist");
        PogoFeedFilters searchBand = PogoFeedFilters.forSearch("", 90, 100, java.util.Collections.<Integer>emptyList());
        check(!searchBand.hasExactIv() && searchBand.getMinIv() == 90 && searchBand.getMaxIv() == 100, "forSearch without exact keeps percent band");
        check("off".equals(searchBand.getSpeciesMode()) && searchBand.getSpeciesList().isEmpty(), "forSearch empty species means all");
        check(PogoFeedFilters.forSearch(null, 0, 100, null).getMinIv() == 0, "forSearch nulls fall back to broad");

        PogoFeedFilters allWild = PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", "X/x/X"));
        check("x/x/x".equals(allWild.getExactIv()), "x/x/x normalizes to lowercase");
        check(allWild.matchesExactIv(true, 55.6, 5, 10, 10), "x/x/x matches known stats");
        check(!allWild.matchesExactIv(false, -1, -1, -1, -1), "x/x/x rejects unknown stats");

        PogoFeedFilters hundo = PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", "15/15/15"));
        check(hundo.matchesExactIv(true, 100.0, -1, -1, -1), "15/15/15 matches 100% without components");
        PogoFeedFilters nundo = PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", "0/0/0"));
        check(nundo.matchesExactIv(true, 0.0, -1, -1, -1), "0/0/0 matches 0% without components");
        check("".equals(PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", "   ")).getExactIv()), "whitespace clears exact_iv");
        check("".equals(PogoFeedFilters.fromJson(new JSONObject().put("exact_iv", JSONObject.NULL)).getExactIv()), "null exact_iv clears");

        for (String bad : new String[]{"16/0/0", "-1/0/0", "01/0/0", "0/15", "0/15/15/1", "abc", "100", "0/15/15\n", "0/\t15/15", "0/15/15\u0001"}) {
            expectReject(new JSONObject().put("exact_iv", bad), "bad exact_iv: " + bad);
        }
        expectReject(new JSONObject().put("exact_iv", 100), "exact_iv given a number");
        expectReject(new JSONObject().put("exact_iv", true), "exact_iv given a boolean");

        // --- bulk_targets CSV parsing, grouping, round-trip, and boundary rejections ---
        JSONObject names = new JSONObject()
                .put("29", "Nidoran\u2640")
                .put("32", "Nidoran\u2642")
                .put("38", "Ninetales")
                .put("122", "Mr. Mime")
                .put("150", "Mewtwo")
                .put("184", "Azumarill")
                .put("258", "Mudkip")
                .put("333", "Swablu")
                .put("386", "Deoxys")
                .put("618", "Stunfisk")
                .put("669", "Flab\u00e9b\u00e9")
                .put("892", "Urshifu");

        check(PogoFeedFilters.parseBulkCsv("", names).isEmpty(), "empty CSV gives 0 rules");
        check(PogoFeedFilters.parseBulkCsv("pokemon,a/d/s\r\n   \r\n", names).isEmpty(), "header-only CSV gives 0 rules");

        String csv = "pokemon,a/d/s\r\n"
                + "Mudkip, 0/14/14\r\n"
                + "Azumarill,0/15/15\r\n"
                + "Swablu,0/14/14\r\n"
                + "#258,0/14/14\r\n"
                + "258,0/15/15\r\n"
                + "\"Mr. Mime\",\"X/15/15\"\r\n"
                + "Flabebe,0/15/15\r\n"
                + "Nidoran\u2640,0/15/15\r\n"
                + "Nidoran\u2642,0/15/15\r\n";
        java.util.List<PogoFeedFilters.BulkTarget> targets = PogoFeedFilters.parseBulkCsv(csv, names);
        check(targets.size() == 8, "dedupes identical (258,0/14/14) while keeping multiple IVs for same species");
        check(targets.get(0).speciesId == 258 && "0/14/14".equals(targets.get(0).exactIv), "first target Mudkip 0/14/14");
        check(targets.get(4).speciesId == 122 && "x/15/15".equals(targets.get(4).exactIv), "quoted Mr. Mime normalizes");
        check(targets.get(5).speciesId == 669 && targets.get(6).speciesId == 29 && targets.get(7).speciesId == 32,
                "accents and gender symbols resolve");

        JSONObject withBulk = new JSONObject()
                .put("min_level", 15).put("max_level", 40).put("shiny_only", true)
                .put("bulk_targets", PogoFeedFilters.bulkTargetsToJson(targets));
        PogoFeedFilters bulkFilters = PogoFeedFilters.fromJson(withBulk);
        check(bulkFilters.hasBulkTargets() && bulkFilters.getBulkTargets().size() == 8, "fromJson preserves bulk_targets");
        check(bulkFilters.toViewportJson().length() == 21 && !bulkFilters.toViewportJson().has("bulk_targets"),
                "viewport json still keeps exact 21 wire keys");
        PogoFeedFilters roundTripBulk = PogoFeedFilters.fromJson(bulkFilters.toStoredJson());
        check(roundTripBulk.getBulkTargets().size() == 8, "toStoredJson round-trips bulk_targets");

        java.util.List<PogoFeedFilters> groups = bulkFilters.bulkSearchGroups();
        check(groups.size() == 3, "8 targets collapse into 3 distinct IV search groups");
        check("0/14/14".equals(groups.get(0).getExactIv())
                && groups.get(0).getSpeciesList().equals(java.util.Arrays.asList(258, 333))
                && PogoFeedFilters.MODE_ALLOWLIST.equals(groups.get(0).getSpeciesMode())
                && groups.get(0).getMinLevel() == 15 && groups.get(0).getMaxLevel() == 40 && groups.get(0).isShinyOnly(),
                "0/14/14 group carries species allowlist and level/shiny flags");
        check("0/15/15".equals(groups.get(1).getExactIv())
                && groups.get(1).getSpeciesList().equals(java.util.Arrays.asList(184, 258, 669, 29, 32)),
                "0/15/15 group preserves order");
        check("x/15/15".equals(groups.get(2).getExactIv())
                && groups.get(2).getSpeciesList().equals(java.util.Arrays.asList(122)),
                "x/15/15 group carries Mr. Mime");

        String formatted = PogoFeedFilters.formatBulkCsv(targets, names);
        check(PogoFeedFilters.parseBulkCsv(formatted, names).size() == 8, "formatBulkCsv round-trips through parseBulkCsv");

        java.util.List<PogoFeedFilters.BulkTarget> variants = PogoFeedFilters.parseBulkCsv(
                "Alolan Ninetales,0/14/12\n"
                        + "ninetalesalola,0/13/12\n"
                        + "ninetalesalola-shadow,0/15/15\n"
                        + "Ninetales Alolan Shadow,0/12/12\n"
                        + "Ninetales (Alolan),1/15/15\n"
                        + "Galarian Stunfisk,0/12/15\n"
                        + "stunfiskgalarian,0/13/15\n"
                        + "Mudkip-shadow,0/14/14\n"
                        + "deoxysdefense,10/15/15\n"
                        + "urshifurapidstrike,15/15/15\n"
                        + "mewtwoa,10/14/14\n"
                        + "nidoran_f,0/15/15\n", names);
        check(variants.size() == 12
                && variants.get(0).speciesId == 38 && variants.get(1).speciesId == 38
                && variants.get(2).speciesId == 38 && variants.get(3).speciesId == 38
                && variants.get(4).speciesId == 38 && variants.get(5).speciesId == 618
                && variants.get(6).speciesId == 618 && variants.get(7).speciesId == 258
                && variants.get(8).speciesId == 386 && variants.get(9).speciesId == 892
                && variants.get(10).speciesId == 150 && variants.get(11).speciesId == 29,
                "PvPoke speciesIds, regional, parenthesized, and shadow variants resolve to base species IDs");

        StringBuilder atCap = new StringBuilder();
        for (int i = 1; i <= PogoFeedFilters.MAX_BULK_TARGETS; i++) atCap.append(i).append(",0/15/15\n");
        check(PogoFeedFilters.parseBulkCsv(atCap.toString(), names).size() == PogoFeedFilters.MAX_BULK_TARGETS, "max bulk cap accepted");
        atCap.append("201,0/15/15\n");
        boolean rejectedCap = false;
        try { PogoFeedFilters.parseBulkCsv(atCap.toString(), names); } catch (IllegalArgumentException e) { rejectedCap = true; }
        check(rejectedCap, "bulk CSV above MAX_BULK_TARGETS rejected");

        for (String badCsv : new String[]{
                "Mudkip", "Mudkip,0/15/15,extra", "\"Mudkip,0/15/15", "Missingno,0/15/15",
                "0,0/15/15", "1026,0/15/15", "Mudkip,16/0/0", "Mudkip,100",
                "Mudkip,0/\t15/15", "Mudkip,0/15/15\u0001"}) {
            boolean rejected = false;
            try { PogoFeedFilters.parseBulkCsv(badCsv, names); } catch (IllegalArgumentException e) { rejected = true; }
            check(rejected, "bad bulk CSV rejected: " + badCsv);
        }
        expectReject(new JSONObject().put("bulk_targets", "not-array"), "bulk_targets not array");
        expectReject(new JSONObject().put("bulk_targets", new JSONArray().put(new JSONObject().put("species_id", 0).put("exact_iv", "0/15/15"))), "bulk_targets id 0");
        expectReject(new JSONObject().put("bulk_targets", new JSONArray().put(new JSONObject().put("species_id", 258).put("exact_iv", ""))), "bulk_targets empty iv");

        // --- trickle cursor & PvP searchPlan ---
        check(PogoFeedFilters.safeBulkIndex(0, 0) == 0 && PogoFeedFilters.safeBulkIndex(-1, 3) == 2
                && PogoFeedFilters.safeBulkIndex(5, 3) == 2, "safeBulkIndex wraps negatives and counts cleanly");
        check(!new PogoFeedFilters().hasStatsCriteria(), "default filters have no stats criteria");
        check(new PogoFeedFilters().searchPlan().equals(java.util.Collections.<String>singletonList(null)),
                "no leagues selected runs single null stats search");
        PogoFeedFilters pvpOnly = PogoFeedFilters.fromJson(new JSONObject().put("show_pvp_great", true).put("show_pvp_ultra", true));
        check(!pvpOnly.hasStatsCriteria() && pvpOnly.searchPlan().equals(java.util.Arrays.asList("great", "ultra")),
                "PvP-only skips redundant null stats search");
        PogoFeedFilters pvpWithIv = PogoFeedFilters.fromJson(new JSONObject().put("show_pvp_great", true).put("min_iv", 90));
        check(pvpWithIv.hasStatsCriteria() && pvpWithIv.searchPlan().equals(java.util.Arrays.asList(null, "great")),
                "PvP + min_iv runs null stats search first then great");

        check("".equals(PogoFeedFilters.normalizeExactIv(null)), "null exact IV clears");
        check("".equals(PogoFeedFilters.normalizeExactIv("   ")), "blank exact IV clears");
        check("0/15/15".equals(PogoFeedFilters.normalizeExactIv(" 0 / 15 / 15 ")), "exact IV trims spaces");
        check("x/15/x".equals(PogoFeedFilters.normalizeExactIv("X/15/x")), "exact IV lowercases wildcard X");
        check("x/x/x".equals(PogoFeedFilters.normalizeExactIv("x/x/x")), "all-wildcard exact IV is accepted");
        check(PogoFeedFilters.normalizeExactIv("16/0/0") == null, "IV over 15 rejected");
        check(PogoFeedFilters.normalizeExactIv("-1/0/0") == null, "negative IV rejected");
        check(PogoFeedFilters.normalizeExactIv("01/0/0") == null, "leading zero rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15") == null, "too few parts rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15/15/1") == null, "too many parts rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15/15\n") == null, "newline rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15/1\u0001") == null, "control char rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15/\"15\"") == null, "quotes rejected");
        check(PogoFeedFilters.normalizeExactIv("0/15/\t1") == null, "non-digit rejected");

        int[] pvpPattern = PogoFeedFilters.parseExactIv("0/15/15");
        check(pvpPattern != null && PogoFeedFilters.exactIvFloor(pvpPattern) == 66 && PogoFeedFilters.exactIvCeiling(pvpPattern) == 67, "0/15/15 floor/ceil");
        check(PogoFeedFilters.exactIvMatches(pvpPattern, true, 66.7, 0, 15, 15), "0/15/15 exact match");
        check(!PogoFeedFilters.exactIvMatches(pvpPattern, true, 66.7, 15, 15, 0), "0/15/15 rejects wrong order");
        check(!PogoFeedFilters.exactIvMatches(pvpPattern, true, 66.7, -1, -1, -1), "0/15/15 rejects missing component IVs");
        check(!PogoFeedFilters.exactIvMatches(pvpPattern, false, 66.7, 0, 15, 15), "unknown stats rejected");

        int[] wildPattern = PogoFeedFilters.parseExactIv("0/x/15");
        check(wildPattern != null && PogoFeedFilters.exactIvFloor(wildPattern) == 33 && PogoFeedFilters.exactIvCeiling(wildPattern) == 67, "0/x/15 floor/ceil");
        check(PogoFeedFilters.exactIvMatches(wildPattern, true, 46.7, 0, 6, 15), "0/x/15 matches any defense 0..15");
        check(!PogoFeedFilters.exactIvMatches(wildPattern, true, 50.0, 1, 6, 15), "0/x/15 rejects non-zero attack");

        int[] hundoPattern = PogoFeedFilters.parseExactIv("15/15/15");
        check(hundoPattern != null && PogoFeedFilters.exactIvFloor(hundoPattern) == 100 && PogoFeedFilters.exactIvCeiling(hundoPattern) == 100, "15/15/15 is 100..100");
        check(PogoFeedFilters.effectiveMinIv(100, hundoPattern) == 100
                && PogoFeedFilters.effectiveMinIv(0, hundoPattern) == 100, "15/15/15 keeps 100% floor");
        check(PogoFeedFilters.exactIvMatches(hundoPattern, true, 100.0, -1, -1, -1), "15/15/15 matches 100% feed row without components");
        int[] fifteenFifteenX = PogoFeedFilters.parseExactIv("15/15/x");
        check(fifteenFifteenX != null && PogoFeedFilters.effectiveMinIv(100, fifteenFifteenX) == 66,
                "15/15/x lowers effective min IV below 100 even when Min IV is 100");
        check(PogoFeedFilters.exactIvMatches(fifteenFifteenX, true, 100.0, 15, 15, 15), "15/15/x matches 15/15/15");
        check(PogoFeedFilters.exactIvMatches(fifteenFifteenX, true, 88.9, 15, 15, 10), "15/15/x matches 15/15/10");
        check(!PogoFeedFilters.exactIvMatches(fifteenFifteenX, true, 97.8, 15, 14, 15), "15/15/x rejects 15/14/15");
        check(!PogoFeedFilters.exactIvMatches(fifteenFifteenX, true, 88.9, -1, -1, -1), "15/15/x rejects missing non-hundo components");
        check(PogoFeedFilters.effectiveMinIv(100, null) == 100 && PogoFeedFilters.effectiveMinIv(80, null) == 80,
                "null pattern falls back to Min IV");
        int[] nundoPattern = PogoFeedFilters.parseExactIv("0/0/0");
        check(nundoPattern != null && PogoFeedFilters.exactIvFloor(nundoPattern) == 0 && PogoFeedFilters.exactIvCeiling(nundoPattern) == 0, "0/0/0 is 0..0");
        check(PogoFeedFilters.exactIvMatches(nundoPattern, true, 0.0, -1, -1, -1), "0/0/0 matches 0% feed row without components");

        System.out.println("PASS: live feed filters defaults, validation, de-duplication and 21/8-key serialisation");
    }
}
