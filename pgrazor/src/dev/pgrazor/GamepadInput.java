package dev.pgrazor;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/** Receives external gamepad (and joystick) events and routes them into PGRazor's existing motion/settings. */
public final class GamepadInput implements View.OnGenericMotionListener, View.OnKeyListener {
    public interface Host {
        void setOverlaysHidden(boolean hidden);
        boolean overlaysHidden();
        void cycleWalkSpeed();
        void toggleQuickMenu();
        void openSettings();
        void toggleVgp();
        void toggleSpoofing();
    }

    private static final double DEADZONE = 0.15;

    private final Host host;

    public GamepadInput(Host host) { this.host = host; }

    /** No-op host for tests or callers that only need axis normalization. */
    public GamepadInput() {
        this(new Host() {
            public void setOverlaysHidden(boolean hidden) { }
            public boolean overlaysHidden() { return false; }
            public void cycleWalkSpeed() { }
            public void toggleQuickMenu() { }
            public void openSettings() { }
            public void toggleVgp() { }
            public void toggleSpoofing() { }
        });
    }

    /** Alias used by some callers/tests. */
    public static double[] deadzone(double x, double y) { return applyDeadzone(x, y); }

    /** Alias matching the scope doc's event method name. */
    public boolean onGenericMotionEvent(View view, MotionEvent event) { return onGenericMotion(view, event); }

    /** Radial deadzone with rescaling so the usable range still reaches full deflection. */
    public static double[] applyDeadzone(double x, double y) {
        double mag = Math.hypot(x, y);
        if (mag < DEADZONE) return new double[] { 0.0, 0.0 };
        double scale = (mag - DEADZONE) / (1.0 - DEADZONE);
        if (scale > 1.0) scale = 1.0;
        return new double[] { x * scale / mag, y * scale / mag };
    }

    private static double axis(MotionEvent event, int axis) {
        return event.getAxisValue(axis);
    }

    @Override
    public boolean onGenericMotion(View view, MotionEvent event) {
        if (!Control.gamepadEnabled()) return false;
        if ((event.getSource() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0) return false;
        double x = axis(event, MotionEvent.AXIS_X) + axis(event, MotionEvent.AXIS_HAT_X);
        double y = axis(event, MotionEvent.AXIS_Y) + axis(event, MotionEvent.AXIS_HAT_Y);
        if (x > 1.0) x = 1.0; if (x < -1.0) x = -1.0;
        if (y > 1.0) y = 1.0; if (y < -1.0) y = -1.0;
        double[] dz = applyDeadzone(x, y);
        x = dz[0]; y = dz[1];
        long now = SystemClock.elapsedRealtime();
        boolean handled = false;
        if (Control.cameraRelative()) {
            long gesture = Control.beginCameraGesture();
            if (gesture >= 0) handled = Control.applyCameraInput(gesture, x, -y, now);
        }
        if (!handled) Control.engine.input(x, -y);
        return true;
    }

    @Override
    public boolean onKey(View view, int keyCode, KeyEvent event) {
        if (!Control.gamepadEnabled()) return false;
        if ((event.getSource() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0) return false;
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_B:
                host.setOverlaysHidden(!host.overlaysHidden());
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                host.cycleWalkSpeed();
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                host.toggleQuickMenu();
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
                host.toggleVgp();
                return true;
            case KeyEvent.KEYCODE_BUTTON_R1:
                host.toggleSpoofing();
                return true;
            case KeyEvent.KEYCODE_BUTTON_START:
                host.openSettings();
                return true;
            default:
                return false;
        }
    }
}