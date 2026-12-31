package dev.pgrazor.root;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads what the injector and the injected game report. No Android types, so it runs on a plain JVM. */
final class InjectOutcome {
    private static final Pattern TARGET = Pattern.compile("\"pid\":(\\d+),\"start\":(\\d+)");

    private InjectOutcome() {}

    /** Stat line and priority of the game's main process, not its ":suffix" children; empty when not running. */
    static String probeCommand(String game) {
        return "for p in $(pidof " + game + "); do [ \"$(tr -d '\\0' < /proc/$p/cmdline)\" = " + game + " ] || continue;"
            + " cat /proc/$p/stat; echo ADJ=$(cat /proc/$p/oom_score_adj); done";
    }

    /** On screen. Android also starts the game in the background for its jobs, where the engine never loads. */
    static boolean open(String probe) { return (probe + "\n").contains("ADJ=0\n"); }

    /** "pid:startTicks" of the process the injector ended up in; it can follow a restarting game. */
    static String key(String injectorOutput) {
        Matcher match = TARGET.matcher(injectorOutput);
        return match.find() ? match.group(1) + ":" + match.group(2) : null;
    }

    /** Waits up to 15 s for RootedRuntime's outcome line for exactly this process. */
    static String waitCommand(String game, String key) {
        String log = "/data/data/" + game + "/code_cache/pgrazor-root/trace.log";
        String pid = key.substring(0, key.indexOf(':'));
        return "i=0; L=; while [ $i -lt 15 ]; do"
            + " L=$(grep -hF ' outcome " + key + " ' /proc/" + pid + "/root" + log + " " + log + " 2>/dev/null | tail -n 1);"
            + " [ -n \"$L\" ] && break; i=$((i+1)); sleep 1; done; echo \"$L\"";
    }

    /** "ok", the reason PGRazor stayed off, or null when the game has not said yet. */
    static String startup(String output, String key) {
        String marker = " outcome " + key + " ";
        int at = output.lastIndexOf(marker);
        return at < 0 ? null : output.substring(at + marker.length()).split("\n", 2)[0].trim();
    }
}
