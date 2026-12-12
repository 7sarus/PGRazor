package dev.pgrazor;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/**
 * Passive handling for the game in Android's picture-in-picture window. There is no entry point in
 * the Root build (the quick-menu row is hidden); this only tracks the small window while Android
 * shows it. Android's own controls on the small window (tap it, then the expand button) bring the
 * game back to full screen; so does a double tap, because those controls proved unreliable with an
 * emulator's mouse: a double tap resizes the small window, which {@link #watch} takes as the request.
 */
final class PipMode {
    private PipMode() {}

    /** True while the game is shown in the small window. */
    static boolean active(Activity activity) {
        return Build.VERSION.SDK_INT >= 24 && activity != null && activity.isInPictureInPictureMode();
    }

    /** True when a pause of {@code activity} happens inside the small window. */
    static boolean keeps(Activity activity) { return active(activity); }

    private static int baseWidth, baseHeight;
    private static long settledAt;

    /**
     * Called every Pad tick while the game is small: once the window has settled, a change of its size
     * (a double tap or a pinch) returns the game to full screen.
     */
    static void watch(Activity activity, boolean started) {
        long now = SystemClock.elapsedRealtime();
        if (started) { baseWidth = baseHeight = 0; settledAt = now + 1500; return; }
        if (now < settledAt) return;
        int w = activity.getWindow().getDecorView().getWidth(), h = activity.getWindow().getDecorView().getHeight();
        if (w <= 0 || h <= 0) return;
        if (baseWidth == 0) { baseWidth = w; baseHeight = h; return; }
        if (Math.abs(w - baseWidth) * 25 <= baseWidth && Math.abs(h - baseHeight) * 25 <= baseHeight) return;
        settledAt = now + 3000; baseWidth = baseHeight = 0;
        expand(activity);
    }

    /** Brings the game back to full screen, as tapping its launcher icon does. */
    static void expand(Activity activity) {
        try {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(activity.getPackageName());
            if (launch == null) launch = new Intent(activity, activity.getClass());
            activity.startActivity(launch);
            Control.event("pip", "expand requested");
        } catch (RuntimeException failed) {
            Control.event("pip", "expand failed: " + failed.getClass().getSimpleName());
        }
    }

}
