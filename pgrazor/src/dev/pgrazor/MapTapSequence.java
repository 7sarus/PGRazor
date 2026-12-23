package dev.pgrazor;

/** Main-thread pairing of game-confirmed taps. Each delayed walk owns exactly one tap. */
public final class MapTapSequence {
    enum Result { WAIT, TELEPORT, IGNORE }
    static final class Tap {
        final int screenXY, epoch;
        final long time, motion;

        Tap(int screenXY, long time, int epoch, long motion) {
            this.screenXY = screenXY;
            this.time = time;
            this.epoch = epoch;
            this.motion = motion;
        }
    }

    private Tap pending;
    private double latitude, longitude, at = Double.NaN;
    private int epoch;

    boolean doubleTap(double lat, double lon, double time, int generation, long timeoutMs) {
        if (generation == epoch && Double.isFinite(at) && time - at < 40) return false;
        boolean paired = generation == epoch && Double.isFinite(at) && time > at && time - at <= timeoutMs && distance(latitude, longitude, lat, lon) <= 8;
        latitude = lat; longitude = lon; epoch = generation; at = paired ? Double.NaN : time;
        return paired;
    }

    private static double distance(double a, double b, double c, double d) {
        double x = Math.toRadians(c - a), y = Math.toRadians(d - b);
        double h = Math.sin(x / 2) * Math.sin(x / 2) + Math.cos(Math.toRadians(a)) * Math.cos(Math.toRadians(c)) * Math.sin(y / 2) * Math.sin(y / 2);
        return 6371000 * 2 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, h))));
    }

    Result offer(Tap tap, int timeoutMs, int slopPx) {
        Tap first = pending;
        if (first != null && first.epoch == tap.epoch && first.motion == tap.motion) {
            long elapsed = tap.time - first.time;
            if (elapsed < 40) return Result.IGNORE; // Duplicate callback or out-of-order sample.
            if (elapsed <= timeoutMs && nearby(first.screenXY, tap.screenXY, slopPx)) {
                pending = null;
                return Result.TELEPORT;
            }
        }
        pending = tap; // A different destination supersedes the previous pending walk.
        return Result.WAIT;
    }

    boolean consume(Tap tap) {
        if (pending != tap) return false;
        pending = null;
        return true;
    }

    private static boolean nearby(int a, int b, int slopPx) {
        // Native stores each pixel coordinate plus one. Missing positions cannot pair.
        if (a == 0 || b == 0) return false;
        long dx = (a >>> 16) - (b >>> 16);
        long dy = (a & 0xffff) - (b & 0xffff);
        return dx * dx + dy * dy < (long) slopPx * slopPx;
    }
}
