package dev.pgrazor.root;

import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The NoZygisk injection flow. Everything runs through {@link RootShell} on a worker thread: the
 * game is launched if needed, its pid and start ticks are read, the staged dex/payload/bootstrap
 * are copied into the game's cache (owned by the game uid so the bootstrap can read them), and the
 * bundled injector binary ptrace-loads libpgrazor-bootstrap.so into the running game. The
 * injector prints one JSON line; its passed/failure/stage fields become the user-facing summary.
 *
 * <p>Asset layout (written by rooted_installer.build_installer under {@code assets/pgrazor-inject/}):
 * classes.dex, payload.zip, pgrazor-inject, libpgrazor-bootstrap.so.
 */
final class Injector {
    /** Where the staged game-side files live inside the game's private cache. */
    static final String GAME_CACHE = "cache/pgrazor";
    /** App-private staging directory the assets are unpacked to before root copies them out. */
    private static final String APP_STAGE = "pgrazor-inject-stage";
    private static final String[] ASSETS = {"classes.dex", "payload.zip", "pgrazor-inject", "libpgrazor-bootstrap.so"};
    private static final long INJECT_TIMEOUT_MS = 180_000L;
    /** Root-only: the adb shell user can replace files in /data/local/tmp, and root runs this one. */
    private static final String BINARY_DIR = "/data/adb/pgrazor";

    private Injector() {}

    interface Callback {
        void line(String message);
        void done(boolean success, String summary);
        /** The library is in this process ("pid:startTicks"); injecting it again would not help. */
        default void loaded(String key) {}
    }

    /** Serializes manual and watchdog injections so they never stage into the game cache at once. */
    private static final Object FLOW_LOCK = new Object();

    /** Full flow; blocking. Call from a worker thread, never the main thread. */
    static void inject(Context context, Callback callback) {
        synchronized (FLOW_LOCK) {
            String game = InstallerConfig.GAME_PACKAGE;
            callback.line("Checking root…");
            RootShell.Result root = RootShell.run("id -u", 10_000L);
            if (!root.ok()) {
                callback.done(false, "No root access: " + (root.output.isEmpty() ? "su unavailable" : root.output));
                return;
            }

            callback.line("Looking for the game process…");
            String pid = findGame(game);
            if (pid == null) {
                callback.line("Game is not running; launching it…");
                RootShell.Result launch = launchGame(context, game);
                if (!launch.ok()) {
                    callback.done(false, "Could not launch the game: " + launch.output);
                    return;
                }
                long deadline = System.currentTimeMillis() + 90_000L;
                while (pid == null && System.currentTimeMillis() < deadline) {
                    sleep(1500L);
                    pid = findGame(game);
                }
            }
            if (pid == null) {
                callback.done(false, "The game process never appeared (90 s waiting).");
                return;
            }
            injectIntoRunningGame(context, game, pid, callback);
        }
    }

    /** Watchdog flow: {@link AutoInjectService} has just seen this process on screen, so nothing is looked up again. */
    static void injectWatched(Context context, String pid, Callback callback) {
        synchronized (FLOW_LOCK) {
            // The module or the Start button may have put it there, also while this waited for the lock.
            if (RootShell.run("grep -q libpgrazor- /proc/" + pid + "/maps", 10_000L).ok()) {
                callback.done(true, "PGRazor is already in the game.");
                return;
            }
            injectIntoRunningGame(context, InstallerConfig.GAME_PACKAGE, pid, callback);
        }
    }

    private static RootShell.Result launchGame(Context context, String game) {
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(game);
        if (intent != null && intent.getComponent() != null) {
            // Prefer am start over monkey: Droidloom has no /dev/uinput, so monkey exits -5.
            return RootShell.run(
                "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "
                + intent.getComponent().flattenToShortString(),
                20_000L);
        }
        return RootShell.run("monkey -p " + game + " -c android.intent.category.LAUNCHER 1", 20_000L);
    }

    /** Everything after the pid is known: start ticks, staging, ptrace load, summary. */
    private static void injectIntoRunningGame(Context context, String game, String pid, Callback callback) {
        callback.line("Game pid " + pid + "; reading start ticks…");
        RootShell.Result stat = RootShell.run("cat /proc/" + pid + "/stat", 10_000L);
        String ticks = startTicks(stat.output);
        if (ticks == null) {
            callback.done(false, "Could not read the game's start ticks (did it exit?).");
            return;
        }

        callback.line("Staging mod files into the game cache…");
        RootShell.Result stage;
        try {
            stage = stageAssets(context, game, pid);
        } catch (IOException copyFailed) {
            callback.done(false, "Could not stage the mod files: " + copyFailed.getMessage());
            return;
        }
        if (!stage.ok()) {
            callback.done(false, "Staging failed: " + stage.output);
            return;
        }

        String library = "/data/data/" + game + "/" + GAME_CACHE + "/libpgrazor-bootstrap.so";
        String payload = "/data/data/" + game + "/" + GAME_CACHE + "/payload.zip";
        String dex = "/data/data/" + game + "/" + GAME_CACHE + "/classes.dex";
        String dataDir = "/data/data/" + game;

        callback.line("Injecting (waits for the game engine, up to 60 s)…");
        String[] learned = learnRoute(context);
        String[] fallback = "fd".equals(learned[0]) ? new String[] {"path", "attach"} : new String[] {"fd", "seize"};
        RootShell.Result result = null;
        for (String[] route : new String[][] {learned, fallback}) {
            if (result != null) callback.line("First attempt failed; retrying with the " + route[0] + "/" + route[1] + " route\u2026");
            result = RootShell.run(injectCommand(pid, ticks, library, payload, dex, dataDir, game, route[0], route[1]),
                INJECT_TIMEOUT_MS);
            if (result.ok()) rememberRoute(context, route[0], route[1]);
            // The other route only helps when attaching failed: not when the engine never loaded or the game died.
            if (result.ok() || !result.started || result.output.contains("\"stage\":\"engine_wait\"")
                || !ticks.equals(startTicks(RootShell.run("cat /proc/" + pid + "/stat", 10_000L).output))) break;
        }
        boolean passed = result.ok();
        String summary = summarize(result);
        String key = passed ? InjectOutcome.key(result.output) : null;
        if (key != null) {
            callback.loaded(key);
            callback.line("Loaded; waiting for PGRazor to start\u2026");
            String startup = InjectOutcome.startup(
                RootShell.run(InjectOutcome.waitCommand(game, key), 30_000L).output, key);
            if (startup == null) {
                summary += " PGRazor has not confirmed that it started; check the game.";
            } else if (!"ok".equals(startup)) {
                passed = false;
                summary = "Loaded into the game, but PGRazor stayed off: " + startup;
            }
        }
        callback.done(passed, summary);
    }

    /**
     * The (route, trace) combination that worked last time on this device, so the common case
     * skips the guaranteed-slow failed first attempt. Defaults to fd/seize, which is the
     * fastest when PTRACE_SEIZE is permitted. Stored in the app-private preferences and only
     * ever updated after a passed injection, so a single fluke cannot poison it.
     */
    static final String[] DEFAULT_ROUTE = {"fd", "seize"};

    static String[] learnRoute(Context context) {
        String route = AutoInjectService.prefs(context).getString("lastRoute", "fd");
        String trace = AutoInjectService.prefs(context).getString("lastTrace", "seize");
        /* Only the four documented combinations are valid; anything else falls back. */
        boolean valid = ("fd".equals(route) || "path".equals(route))
            && ("seize".equals(trace) || "attach".equals(trace));
        return valid ? new String[] {route, trace} : DEFAULT_ROUTE.clone();
    }

    static void rememberRoute(Context context, String route, String trace) {
        AutoInjectService.prefs(context).edit()
            .putString("lastRoute", route)
            .putString("lastTrace", trace)
            .apply();
    }

    private static String injectCommand(String pid, String ticks, String library, String payload,
            String dex, String dataDir, String game, String route, String trace) {
        // --package lets the injector relocate to the game's current main process if this pid
        // exits or restarts while the engine is still loading (e.g. an update mid-launch).
        return BINARY_DIR + "/pgrazor-inject --pid " + pid + " --start " + ticks
            + " --library " + library + " --entry pgrazor_inject_bootstrap"
            + " --payload " + payload + " --dex " + dex + " --data " + dataDir
            + " --package " + game
            + " --route " + route + " --trace " + trace + " --engine-wait 60000";
    }

    /** Unpacks the bundled assets, then has root copy them into the game's cache with game ownership. */
    private static RootShell.Result stageAssets(Context context, String game, String pid) throws IOException {
        File stageDir = new File(context.getFilesDir(), APP_STAGE);
        // The directory may not exist yet (fresh install, or cleared data): create it before
        // writing the .tmp files into it, or the first FileOutputStream dies with ENOENT.
        if (!stageDir.isDirectory() && !stageDir.mkdirs() && !stageDir.isDirectory()) {
            throw new IOException("Cannot create " + stageDir);
        }
        for (String name : ASSETS) {
            File target = new File(stageDir, name);
            File temp = new File(target.getPath() + ".tmp");
            try (InputStream in = context.getAssets().open(InstallerConfig.INJECT_DIR + "/" + name);
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                out.getFD().sync();
            }
            // Only an existing stale file needs deleting; a missing one is the fresh-install case.
            if (target.exists() && !target.delete()) throw new IOException("Cannot replace " + target);
            if (!temp.renameTo(target)) throw new IOException("Cannot stage " + target);
        }
        String src = context.getFilesDir().getPath() + "/" + APP_STAGE;
        // Some root managers confine their su sessions to a different /data mount view, so
        // /data/data/<game> may not be visible there. The /proc/<pid>/root prefix always resolves
        // into the game's own mount namespace, so prefer it and fall back to the plain path.
        String gameRoot = "/data/data/" + game;
        String procRoot = "/proc/" + pid + "/root" + gameRoot;
        // The bootstrap (running as the game) reads dex + payload from this cache; route fd lets the
        // injector open the .so itself, but the path fallback still needs game read access.
        String cache = "$C/" + GAME_CACHE;
        String script = "if [ -d " + procRoot + " ]; then C=" + procRoot + "; else C=" + gameRoot + "; fi"
            + " && U=$(stat -c %u /proc/" + pid + ")"
            + " && rm -rf " + cache + " && mkdir -p " + cache
            + " && cp " + src + "/classes.dex " + src + "/payload.zip " + src + "/libpgrazor-bootstrap.so " + cache + "/"
            + " && chown $U:$U " + cache + "/*"
            + " && chmod 400 " + cache + "/*"
            // Only the relabel is best effort; a failed copy above must fail the staging.
            + " && { chcon -R \"$(ls -dZ $C/cache | awk '{print $1}')\" " + cache + " 2>/dev/null || true; }"
            + " && mkdir -p -m 700 " + BINARY_DIR
            + " && cp " + src + "/pgrazor-inject " + BINARY_DIR + "/pgrazor-inject.tmp"
            + " && chmod 700 " + BINARY_DIR + "/pgrazor-inject.tmp"
            + " && mv -f " + BINARY_DIR + "/pgrazor-inject.tmp " + BINARY_DIR + "/pgrazor-inject"
            + " && ls -la " + cache;
        return RootShell.run(script, 60_000L);
    }

    private static String findGame(String game) {
        RootShell.Result result = RootShell.run("pidof " + game, 8_000L);
        String output = result.output.trim();
        if (output.isEmpty()) return null;
        // pidof lists EVERY process of the package, including ":suffix" children (webview,
        // safety-net) that never map the game engine. Pair each pid with its argv[0] and prefer
        // an exact package-name match; fall back to pidof's first pid so behaviour never
        // regresses to "game not found".
        RootShell.Result argv = RootShell.run(
            "for p in " + output + "; do printf '%s %s\\n' \"$p\" \"$(tr '\\0' ' ' < /proc/$p/cmdline 2>/dev/null)\"; done",
            8_000L);
        String first = null;
        if (argv.ok()) {
            for (String line : argv.output.split("\\r?\\n")) {
                int space = line.indexOf(' ');
                if (space <= 0) continue;
                String pid = line.substring(0, space);
                if (!pid.matches("\\d+")) continue;
                if (first == null) first = pid;
                if (line.substring(space + 1).trim().equals(game)) return pid;
            }
        }
        // pidof prints space-separated pids; take the first.
        int space = output.indexOf(' ');
        String head = space > 0 ? output.substring(0, space) : output;
        if (head.matches("\\d+")) return head;
        return first;
    }

    /** /proc/pid/stat field 22 (start ticks). Field 2 is (comm) and may contain spaces, so split after the last ')'. */
    static String startTicks(String statOutput) {
        int close = statOutput.lastIndexOf(')');
        if (close < 0) return null;
        String[] fields = statOutput.substring(close + 1).trim().split("\\s+");
        // After (comm) the remainder starts at field 3; start time is field 22 -> index 19.
        return fields.length >= 20 ? fields[19] : null;
    }

    /** Parses the injector's JSON report line into a one-line summary. */
    static String summarize(RootShell.Result result) {
        String output = result.output;
        int start = output.indexOf("{\"event\":\"pgrazor_inject\"");
        if (start >= 0) {
            int end = output.indexOf('\n', start);
            String line = end > start ? output.substring(start, end) : output.substring(start);
            try {
                JSONObject json = new JSONObject(line);
                String stage = json.optString("stage", "?");
                String detail = json.optString("detail", "");
                if (json.optBoolean("passed")) {
                    return "Injected into pid " + json.optInt("pid") + " (stage " + stage + ")."
                        + (detail.isEmpty() ? "" : " " + detail);
                }
                return "Injection failed at stage " + stage + ": " + json.optString("failure", "?")
                    + " (errno " + json.optInt("errno") + ") " + detail;
            } catch (Exception parse) {
                return "Injector reported: " + line;
            }
        }
        if (result.timedOut) return "The injector timed out; the game may still be loading. Try again once it is on the map.";
        if (!result.started) return "Could not run the injector: " + output;
        String tail = output.trim();
        if (tail.length() > 300) tail = tail.substring(tail.length() - 300);
        return "Injector exited " + result.code + ": " + tail;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
