package dev.pgrazor.root;

/** Injector report and startup outcome parsing; the wait script is exported for a shell fixture. */
public final class InjectOutcomeTest {
    private static void check(boolean value) { if (!value) throw new AssertionError("Inject outcome"); }
    public static void main(String[] args) {
        if (args.length > 0) { System.out.print(InjectOutcome.waitCommand("example.game", args[0])); return; }
        check("41:907".equals(InjectOutcome.key("noise\n{\"event\":\"pgrazor_inject\",\"pid\":41,\"start\":907,\"jvmFound\":0}")));
        check(InjectOutcome.key("") == null);
        check(InjectOutcome.key("{\"pid\":-1,\"start\":2}") == null);
        check("ok".equals(InjectOutcome.startup("173 outcome 41:907 ok\r\n", "41:907")));
        check("bridge hooks incomplete".equals(InjectOutcome.startup("173 outcome 41:907 bridge hooks incomplete", "41:907")));
        check(InjectOutcome.startup("173 outcome 41:9071 ok", "41:907") == null);  // another process
        check("ok".equals(InjectOutcome.startup("173 outcome 41:907 ok\n[command exited but its output stream stayed open]", "41:907")));
        check(InjectOutcome.startup("", "41:907") == null);
        String probe = "41 (a) S 1\nADJ=0";
        check(InjectOutcome.open(probe));
        check(!InjectOutcome.open("41 (a) S 1\nADJ=905") && !InjectOutcome.open("ADJ=\n"));
        System.out.println("PASS inject outcome");
    }
}
