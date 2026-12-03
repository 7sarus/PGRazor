package dev.pgrazor;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import java.util.EnumSet;

/** Receives external gamepad (and joystick) events and routes them into PGRazor's existing motion/settings. */
public final class GamepadInput implements View.OnGenericMotionListener, View.OnKeyListener {
    public interface Host {
        void onMove(double x, double y, boolean dash);
        void setOverlaysHidden(boolean hidden);
        boolean overlaysHidden();
        void cycleWalkSpeed();
        void toggleQuickMenu();
        void toggleSettings();
        void toggleVgp();
        void toggleVgpPokestopsOnly();
        void toggleAutoThrow();
        void openMap();
        void toggleIdleWalking();
        void stopWalkOrCloseMenu();
    }

    /** Unique actions bound to physical gamepad controls (no duplicate bindings). */
    public enum Action {
        OVERLAYS_TOGGLE,
        WALK_SPEED_CYCLE,
        QUICK_MENU_TOGGLE,
        SETTINGS_TOGGLE,
        VGP_TOGGLE,
        VGP_STOPS_ONLY_TOGGLE,
        AUTO_THROW_TOGGLE,
        WORLD_MAP_OPEN,
        IDLE_WALK_TOGGLE,
        STOP_WALK_OR_CLOSE
    }

    public static final long DASH_TAP_WINDOW_MS = 350;
    private static final double DEADZONE = 0.15;
    private static final double TRIGGER_PRESS = 0.5;
    private static final double TRIGGER_RELEASE = 0.3;
    private static final int DPAD_UP = 1, DPAD_DOWN = 2, DPAD_LEFT = 4, DPAD_RIGHT = 8;
    private static final int[] BOUND_KEYCODES = {
        KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L1,
        KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_L2,
        KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_BUTTON_X,
        KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_A,
        KeyEvent.KEYCODE_BUTTON_B
    };

    private final Host host;
    private int dpadMask;
    private boolean stickActive;
    private int lastTapBucket = -1;
    private long lastTapMs = -1;
    private final boolean[] trigKeyDown = new boolean[2], trigAxisDown = new boolean[2];

    public GamepadInput(Host host) { this.host = host; }

    /** Clears all held directional, dash, and trigger state (used on disable, focus loss, or Pad close). */
    public void reset() {
        dpadMask = 0;
        stickActive = false;
        lastTapBucket = -1;
        lastTapMs = -1;
        trigKeyDown[0] = trigKeyDown[1] = false;
        trigAxisDown[0] = trigAxisDown[1] = false;
    }

    /** Radial deadzone with rescaling so the usable range still reaches full deflection. */
    public static double[] applyDeadzone(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) return new double[] { 0.0, 0.0 };
        double mag = Math.hypot(x, y);
        if (mag < DEADZONE) return new double[] { 0.0, 0.0 };
        double scale = (mag - DEADZONE) / (1.0 - DEADZONE);
        if (scale > 1.0) scale = 1.0;
        return new double[] { x * scale / mag, y * scale / mag };
    }

    /** Unit-clamped screen-space vector for digital D-pad key presses (x right, y down). */
    public static double[] dpadVector(boolean up, boolean down, boolean left, boolean right) {
        double x = (right ? 1.0 : 0.0) - (left ? 1.0 : 0.0);
        double y = (down ? 1.0 : 0.0) - (up ? 1.0 : 0.0);
        double mag = Math.hypot(x, y);
        return mag > 1.0 ? new double[] { x / mag, y / mag } : new double[] { x, y };
    }

    /** Sane-default Android / 8BitDo Micro button bindings, one unique action per button. */
    public static Action actionForKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_R1: return Action.OVERLAYS_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_L1: return Action.VGP_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_R2: return Action.AUTO_THROW_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_L2: return Action.VGP_STOPS_ONLY_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_START: return Action.SETTINGS_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return Action.QUICK_MENU_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_X: return Action.WALK_SPEED_CYCLE;
            case KeyEvent.KEYCODE_BUTTON_Y: return Action.WORLD_MAP_OPEN;
            case KeyEvent.KEYCODE_BUTTON_A: return Action.IDLE_WALK_TOGGLE;
            case KeyEvent.KEYCODE_BUTTON_B: return Action.STOP_WALK_OR_CLOSE;
            default: return null;
        }
    }

    /** Verifies every bound keycode maps to a distinct action with zero duplicates. */
    public static boolean hasUniqueBindings() {
        EnumSet<Action> seen = EnumSet.noneOf(Action.class);
        for (int code : BOUND_KEYCODES) {
            Action mapped = actionForKeyCode(code);
            if (mapped == null || !seen.add(mapped)) return false;
        }
        return seen.size() == BOUND_KEYCODES.length;
    }

    private static double axis(MotionEvent event, int axis) {
        return event.getAxisValue(axis);
    }

    private static double clamp(double value) {
        return Math.max(-1.0, Math.min(1.0, value));
    }

    private static int directionBucket(double x, double y) {
        if (Math.hypot(x, y) <= 1e-6) return -1;
        int bucket = (int) Math.round(Math.atan2(y, x) / (Math.PI / 4.0));
        return (bucket + 8) % 8;
    }

    private void invoke(Action action) {
        switch (action) {
            case OVERLAYS_TOGGLE: host.setOverlaysHidden(!host.overlaysHidden()); break;
            case WALK_SPEED_CYCLE: host.cycleWalkSpeed(); break;
            case QUICK_MENU_TOGGLE: host.toggleQuickMenu(); break;
            case SETTINGS_TOGGLE: host.toggleSettings(); break;
            case VGP_TOGGLE: host.toggleVgp(); break;
            case VGP_STOPS_ONLY_TOGGLE: host.toggleVgpPokestopsOnly(); break;
            case AUTO_THROW_TOGGLE: host.toggleAutoThrow(); break;
            case WORLD_MAP_OPEN: host.openMap(); break;
            case IDLE_WALK_TOGGLE: host.toggleIdleWalking(); break;
            case STOP_WALK_OR_CLOSE: host.stopWalkOrCloseMenu(); break;
        }
    }

    /** Deduplicates L2/R2 across key and analog trigger events (slot 0 = L2, slot 1 = R2). */
    private void handleTriggerKey(int slot, int action, int repeatCount, Action mapped) {
        boolean was = trigKeyDown[slot] || trigAxisDown[slot];
        trigKeyDown[slot] = action == KeyEvent.ACTION_DOWN;
        if (!was && trigKeyDown[slot] && repeatCount == 0) invoke(mapped);
    }

    private void handleTriggerAxis(int slot, double value, Action mapped) {
        boolean was = trigKeyDown[slot] || trigAxisDown[slot];
        if (value >= TRIGGER_PRESS) trigAxisDown[slot] = true;
        else if (value < TRIGGER_RELEASE) trigAxisDown[slot] = false;
        if (!was && trigAxisDown[slot]) invoke(mapped);
    }

    private void emitMove(double x, double y, long nowMs) {
        int bucket = directionBucket(x, y);
        if (bucket < 0) {
            if (stickActive) {
                stickActive = false;
                host.onMove(0.0, 0.0, false);
            }
            return;
        }
        boolean dash = false;
        if (!stickActive) {
            dash = nowMs >= 0 && lastTapMs >= 0 && nowMs >= lastTapMs
                && (nowMs - lastTapMs) <= DASH_TAP_WINDOW_MS && bucket == lastTapBucket;
            if (dash) {
                lastTapBucket = -1;
                lastTapMs = -1;
            } else {
                lastTapBucket = bucket;
                lastTapMs = nowMs;
            }
            stickActive = true;
        }
        host.onMove(x, y, dash);
    }

    private void applyDpadKeys(long nowMs) {
        double[] vec = dpadVector(
            (dpadMask & DPAD_UP) != 0,
            (dpadMask & DPAD_DOWN) != 0,
            (dpadMask & DPAD_LEFT) != 0,
            (dpadMask & DPAD_RIGHT) != 0);
        emitMove(vec[0], vec[1], nowMs);
    }

    private static int dpadBit(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return DPAD_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DPAD_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return DPAD_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return DPAD_RIGHT;
            default: return 0;
        }
    }

    /** Pure key-state transition helper, testable without constructing Android MotionEvent/Control. */
    public boolean handleKey(int keyCode, int action, int repeatCount, long nowMs) {
        int bit = dpadBit(keyCode);
        if (bit != 0) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (repeatCount == 0 && (dpadMask & bit) == 0) { dpadMask |= bit; applyDpadKeys(nowMs); }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if ((dpadMask & bit) != 0) { dpadMask &= ~bit; applyDpadKeys(nowMs); }
                return true;
            }
            return false;
        }

        Action mapped = actionForKeyCode(keyCode);
        if (mapped == null) return false;
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;

        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2) { handleTriggerKey(0, action, repeatCount, mapped); return true; }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_R2) { handleTriggerKey(1, action, repeatCount, mapped); return true; }

        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) invoke(mapped);
        return true;
    }

    /** Pure axis-state transition helper, testable without Android MotionEvent/Control. */
    public void handleMotion(double axisX, double axisY, double hatX, double hatY,
                             double lTrigger, double lBrake, double rTrigger, double rGas, long nowMs) {
        handleTriggerAxis(0, Math.max(lTrigger, lBrake), Action.VGP_STOPS_ONLY_TOGGLE);
        handleTriggerAxis(1, Math.max(rTrigger, rGas), Action.AUTO_THROW_TOGGLE);

        double x = clamp(axisX + hatX);
        double y = clamp(axisY + hatY);
        double[] dz = applyDeadzone(x, y);
        if (dz[0] != 0.0 || dz[1] != 0.0) {
            emitMove(dz[0], dz[1], nowMs);
        } else if (dpadMask != 0) {
            applyDpadKeys(nowMs);
        } else {
            emitMove(0.0, 0.0, nowMs);
        }
    }

    @Override
    public boolean onGenericMotion(View view, MotionEvent event) {
        if (!Control.gamepadEnabled()) return false;
        if ((event.getSource() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0) return false;
        handleMotion(
            axis(event, MotionEvent.AXIS_X), axis(event, MotionEvent.AXIS_Y),
            axis(event, MotionEvent.AXIS_HAT_X), axis(event, MotionEvent.AXIS_HAT_Y),
            axis(event, MotionEvent.AXIS_LTRIGGER), axis(event, MotionEvent.AXIS_BRAKE),
            axis(event, MotionEvent.AXIS_RTRIGGER), axis(event, MotionEvent.AXIS_GAS),
            event.getEventTime());
        return true;
    }

    @Override
    public boolean onKey(View view, int keyCode, KeyEvent event) {
        if (!Control.gamepadEnabled()) return false;
        int source = event.getSource();
        if ((source & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_DPAD)) == 0) return false;
        return handleKey(keyCode, event.getAction(), event.getRepeatCount(), event.getEventTime());
    }
}
