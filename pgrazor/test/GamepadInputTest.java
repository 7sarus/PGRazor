import android.view.KeyEvent;
import dev.pgrazor.GamepadInput;
import java.util.ArrayList;
import java.util.List;

public final class GamepadInputTest {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        double[] zero = GamepadInput.applyDeadzone(0.0, 0.0);
        check(zero[0] == 0.0 && zero[1] == 0.0, "zero not zeroed");
        double[] bad = GamepadInput.applyDeadzone(Double.NaN, 1.0);
        check(bad[0] == 0.0 && bad[1] == 0.0, "NaN not zeroed");
        double[] small = GamepadInput.applyDeadzone(0.1, 0.0);
        check(small[0] == 0.0 && small[1] == 0.0, "deadzone not applied");
        double[] full = GamepadInput.applyDeadzone(1.0, 0.0);
        check(Math.abs(full[0] - 1.0) <= 1e-9 && full[1] == 0.0, "full deflection wrong");
        double[] diagStick = GamepadInput.applyDeadzone(1.0, 1.0);
        check(Math.hypot(diagStick[0], diagStick[1]) <= 1.0 + 1e-9, "diagonal stick exceeds unit circle");

        check(GamepadInput.hasUniqueBindings(), "duplicate or missing gamepad bindings");
        check(GamepadInput.actionForKeyCode(KeyEvent.KEYCODE_BUTTON_R1) == GamepadInput.Action.OVERLAYS_TOGGLE,
            "R1 must toggle overlays");
        check(GamepadInput.actionForKeyCode(KeyEvent.KEYCODE_BUTTON_L2) == GamepadInput.Action.VGP_STOPS_ONLY_TOGGLE,
            "L2 must toggle VGP Pokestops-only");

        double[] diag = GamepadInput.dpadVector(true, false, false, true);
        check(Math.abs(diag[0] - Math.sqrt(0.5)) < 1e-9 && Math.abs(diag[1] + Math.sqrt(0.5)) < 1e-9,
            "diagonal dpad not normalized");
        double[] opp = GamepadInput.dpadVector(true, true, true, true);
        check(opp[0] == 0.0 && opp[1] == 0.0, "opposite dpad keys must cancel");

        List<String> events = new ArrayList<>();
        List<double[]> moves = new ArrayList<>();
        List<Boolean> dashes = new ArrayList<>();
        final boolean[] hidden = { false };
        GamepadInput gp = new GamepadInput(new GamepadInput.Host() {
            public void onMove(double x, double y, boolean dashing) { moves.add(new double[] { x, y }); dashes.add(dashing); }
            public void setOverlaysHidden(boolean h) { hidden[0] = h; events.add("overlays:" + h); }
            public boolean overlaysHidden() { return hidden[0]; }
            public void cycleWalkSpeed() { events.add("speed"); }
            public void toggleQuickMenu() { events.add("quickmenu"); }
            public void toggleSettings() { events.add("settings"); }
            public void toggleVgp() { events.add("vgp"); }
            public void toggleVgpPokestopsOnly() { events.add("vgp-stops-only"); }
            public void toggleAutoThrow() { events.add("autothrow"); }
            public void openMap() { events.add("map"); }
            public void toggleIdleWalking() { events.add("idle"); }
            public void stopWalkOrCloseMenu() { events.add("stop"); }
        });

        // Neutral motion before any stick activity must not emit (0, 0) moves.
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 100);
        check(moves.isEmpty(), "idle motion should not emit onMove");

        // Bound button consumes DOWN & UP, ignores key repeat.
        check(gp.handleKey(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.ACTION_DOWN, 0, 110), "R1 down not handled");
        check(gp.handleKey(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.ACTION_DOWN, 1, 120), "R1 repeat not handled");
        check(gp.handleKey(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.ACTION_UP, 0, 130), "R1 up not handled");
        check(events.size() == 1 && "overlays:true".equals(events.get(0)), "R1 triggered wrong count: " + events);

        // Unbound key passes through.
        check(!gp.handleKey(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 0, 140), "unbound key consumed");

        // L2 trigger sends both key + axis -> single VGP Pokestops-only toggle until full release.
        check(gp.handleKey(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.ACTION_DOWN, 0, 150), "L2 down not handled");
        gp.handleMotion(0, 0, 0, 0, 1.0, 1.0, 0, 0, 155);
        check(gp.handleKey(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.ACTION_UP, 0, 160), "L2 up not handled");
        gp.handleMotion(0, 0, 0, 0, 0.8, 0.8, 0, 0, 165);
        gp.handleMotion(0, 0, 0, 0, 0.0, 0.0, 0, 0, 170);
        check(events.size() == 2 && "vgp-stops-only".equals(events.get(1)), "L2 double-fired: " + events);

        // R2 axis trigger fires once with hysteresis.
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0.9, 0, 180);
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0.4, 0, 185);
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0.9, 0, 190);
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0.0, 0, 195);
        check(events.size() == 3 && "autothrow".equals(events.get(2)), "R2 hysteresis failed: " + events);

        // Full reset() clears trigger latches so re-enabling mid-hold allows a fresh press.
        gp.handleMotion(0, 0, 0, 0, 1.0, 0, 0, 0, 200);
        check(events.size() == 4, "L2 axis press failed");
        gp.reset();
        gp.handleMotion(0, 0, 0, 0, 1.0, 0, 0, 0, 210);
        check(events.size() == 5, "L2 after reset failed to re-trigger");
        gp.reset();

        // Double-tap same direction within DASH_TAP_WINDOW_MS emits a one-shot dash pulse.
        gp.handleMotion(0, 0, 1.0, 0, 0, 0, 0, 0, 1000);
        check(!dashes.get(dashes.size() - 1), "first tap must not dash");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 1100);
        gp.handleMotion(0, 0, 1.0, 0, 0, 0, 0, 0, 1250);
        check(dashes.get(dashes.size() - 1), "double-tap same direction must emit dash pulse");
        // Continued hold / steering while held must NOT re-trigger dash.
        gp.handleMotion(0, 0, 1.0, -1.0, 0, 0, 0, 0, 1300);
        check(!dashes.get(dashes.size() - 1), "hold after dash pulse must not re-dash");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 1500);
        check(!dashes.get(dashes.size() - 1), "release must not dash");

        // Third tap immediately after dash ends must not dash again without a fresh double-tap.
        gp.handleMotion(0, 0, 1.0, 0, 0, 0, 0, 0, 1550);
        check(!dashes.get(dashes.size() - 1), "tap after dash release must not re-dash");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 1600);

        // Double-tap different direction within window must not dash.
        gp.handleMotion(0, 0, -1.0, 0, 0, 0, 0, 0, 1700);
        check(!dashes.get(dashes.size() - 1), "different direction within window must not dash");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 1750);

        // Slow second tap outside DASH_TAP_WINDOW_MS must not dash.
        gp.handleMotion(0, 0, -1.0, 0, 0, 0, 0, 0, 1700 + GamepadInput.DASH_TAP_WINDOW_MS + 10);
        check(!dashes.get(dashes.size() - 1), "slow repeat must not dash");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 2200);

        // Stick deflection just above the 0.15 deadzone must still emit motion without resetting.
        int countSmall = moves.size();
        gp.handleMotion(0.155, 0, 0, 0, 0, 0, 0, 0, 2300);
        check(moves.size() == countSmall + 1 && moves.get(moves.size() - 1)[0] > 0.0, "near-deadzone stick dropped");
        gp.handleMotion(0, 0, 0, 0, 0, 0, 0, 0, 2400);

        // DPAD key double-press also dashes and stops cleanly.
        int countBefore = moves.size();
        check(gp.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, 0, 3000), "DPAD_DOWN 1st down");
        check(gp.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP, 0, 3080), "DPAD_DOWN 1st up");
        check(gp.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, 0, 3180), "DPAD_DOWN 2nd down");
        check(dashes.get(dashes.size() - 1), "DPAD double-tap must dash");
        check(gp.handleKey(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP, 0, 3400), "DPAD_DOWN 2nd up");
        check(moves.size() == countBefore + 4 && !dashes.get(dashes.size() - 1) && moves.get(moves.size() - 1)[1] == 0.0,
            "DPAD dash release mismatch");

        System.out.println("GamepadInputTest OK");
    }
}
