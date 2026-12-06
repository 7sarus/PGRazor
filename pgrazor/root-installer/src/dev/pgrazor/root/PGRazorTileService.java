package dev.pgrazor.root;

import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Quick Settings tile that reflects and toggles the live {@code PGRazor: On / Off} state. */
public final class PGRazorTileService extends TileService {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean toggling = new AtomicBoolean(false);
    private volatile boolean listening;

    @Override public void onTileAdded() {
        refreshTile(false);
    }

    @Override public void onStartListening() {
        listening = true;
        refreshTile(true);
    }

    @Override public void onStopListening() {
        listening = false;
    }

    @Override public void onClick() {
        if (isLocked()) {
            unlockAndRun(this::startToggle);
            return;
        }
        startToggle();
    }

    @Override public void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void refreshTile(boolean requireListening) {
        if (toggling.get() || worker.isShutdown()) return;
        try {
            worker.execute(() -> {
                if ((requireListening && !listening) || toggling.get()) return;
                RootStatus detected = RootStatus.detect(this);
                handler.post(() -> {
                    if ((!requireListening || listening) && !toggling.get()) applyStatus(detected);
                });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private void startToggle() {
        if (worker.isShutdown() || !toggling.compareAndSet(false, true)) return;
        Tile tile = getQsTile();
        if (tile != null && Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle("Switching\u2026");
            tile.updateTile();
        }
        try {
            worker.execute(() -> {
                try {
                    RootStatus current = RootStatus.detect(this);
                    if (current.canToggle()) {
                        boolean turnOn = current.injectionOff;
                        if (current.setInjection(turnOn).ok()) {
                            current.injectionOff = !turnOn;
                        } else {
                            current = RootStatus.detect(this);
                        }
                    }
                    final RootStatus resolved = current;
                    handler.post(() -> applyStatus(resolved));
                } finally {
                    toggling.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            toggling.set(false);
        }
    }

    private void applyStatus(RootStatus status) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("PGRazor");
        if (tile.getIcon() == null) {
            int iconId = getResources().getIdentifier("ic_qs_pgrazor", "drawable", getPackageName());
            if (iconId != 0) tile.setIcon(Icon.createWithResource(this, iconId));
        }
        int resolvedState = RootModuleState.tileState(status.canToggle(), status.injectionOff);
        tile.setState(resolvedState == 2 ? Tile.STATE_ACTIVE
            : (resolvedState == 1 ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE));
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(RootModuleState.tileSubtitle(
                status.rooted, status.moduleInstalled(), status.canToggle(), status.injectionOff));
        }
        tile.updateTile();
    }
}
