package dev.pgrazor.root;

/** Fixed-path launch-time switch commands, shared by the installer and the JVM/shell fixtures. */
final class RootToggleCommand {
    private RootToggleCommand() {}
    static final String OK_PREFIX = "PGRAZOR_TOGGLE_OK";
    static final String LAUNCH_OK = "PGRAZOR_LAUNCH_OK=1";
    private static final String PATHS = "L=/data/adb/modules/pgrazor\nU=/data/adb/modules_update/pgrazor\nF=pgrazor/injection-off\n"
        + "fail(){ echo PGRAZOR_TOGGLE_FAIL=$1; exit 1; }\n";
    private static final String GUARD = PATHS
        + "[ -f \"$L/module.prop\" ] || fail not_installed\n"
        + "[ -f \"$L/pgrazor/toggle-v1\" ] || fail no_toggle_marker\n"
        + "[ ! -e \"$L/disable\" ] || fail disabled\n"
        + "[ ! -e \"$L/remove\" ] || fail removal_pending\n"
        + "if [ -d \"$U\" ]; then [ -d \"$U/pgrazor\" ] || fail staged_payload_missing; fi\n";
    static final String LIVE_INJECTION_PROBE =
        "if [ -f /data/adb/modules/pgrazor/pgrazor/injection-off ]; then echo MODOFF=1; else echo MODOFF=0; fi";

    static boolean validComponent(String component) {
        return component != null && component.matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+");
    }

    private static String writeFlags(boolean on, String suffix) {
        String action = on ? "rm -f" : "touch";
        String verify = on ? "[ ! -e" : "[ -f";
        return action + " \"$L/$F\" || fail write_live" + suffix + "\n"
            + "if [ -d \"$U/pgrazor\" ]; then " + action + " \"$U/$F\" || fail write_staged" + suffix + "; fi\n"
            + verify + " \"$L/$F\" ] || fail verify_live" + suffix + "\n"
            + "if [ -d \"$U/pgrazor\" ]; then " + verify + " \"$U/$F\" ] || fail verify_staged" + suffix + "; fi\n";
    }

    static String command(boolean on) {
        return GUARD
            + writeFlags(on, "")
            + "am force-stop com.nianticlabs.pokemongo || fail force_stop\n"
            + "echo " + OK_PREFIX + (on ? "=on\n" : "=off\n");
    }

    /** Re-arms {@code injection-off} without stopping the game (recovery when a launch times out). */
    static String rearmOffCommand() {
        return GUARD
            + writeFlags(false, "")
            + "echo " + OK_PREFIX + "=rearmed_off\n";
    }

    /** Clears live {@code injection-off} for one launch, starts the game, then re-arms vanilla. */
    static String launchWithDexCommand(String component) {
        if (!validComponent(component)) throw new IllegalArgumentException("Invalid component: " + component);
        return GUARD
            + "am force-stop com.nianticlabs.pokemongo || fail force_stop\n"
            + "rm -f \"$L/$F\" || fail clear_live\n"
            + "[ ! -e \"$L/$F\" ] || fail verify_clear_live\n"
            + "out=$(am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n '" + component + "' 2>&1)\n"
            + "rc=$?\n"
            + "[ -z \"$out\" ] || printf '%s\\n' \"$out\"\n"
            + writeFlags(false, "_rearm")
            + "[ $rc -eq 0 ] || fail launch\n"
            + "case \"$out\" in *Error:*) fail launch;; esac\n"
            + "echo " + LAUNCH_OK + "\n";
    }
    static String preserveOffCommand() {
        return PATHS
            + "[ -d \"$U/pgrazor\" ] || fail no_staged_payload\n"
            + "touch \"$U/$F\" || fail write_staged\n"
            + "[ -f \"$U/$F\" ] || fail verify_staged\n"
            + "echo " + OK_PREFIX + "=preserved_off\n";
    }
    static boolean hasLine(String output, String line) {
        if (output != null) for (String value : output.split("\\r?\\n")) if (line.equals(value.trim())) return true;
        return false;
    }
    static boolean injectionOffFromProbe(String output) { return hasLine(output, "MODOFF=1"); }
    static boolean confirmed(boolean on, String output) { return hasLine(output, OK_PREFIX + (on ? "=on" : "=off")); }
}
