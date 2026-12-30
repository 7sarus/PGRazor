package dev.pgrazor;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.TextView;
import org.json.JSONObject;

/** Small draggable pill showing the suggested PvP party counter or safest switch. */
final class PvpCounterOverlay extends TextView {
    private String lastRaw = "";
    private String lastKind = "";
    private boolean closed;

    PvpCounterOverlay(Activity activity) {
        super(activity);
        setTextSize(12);
        setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        setGravity(Gravity.CENTER);
        setSingleLine(true);
        int hPad = SettingsUi.dp(activity, 12);
        int vPad = SettingsUi.dp(activity, 5);
        setPadding(hPad, vPad, hPad, vPad);
        setVisibility(GONE);
        applyTheme();
    }

    void applyTheme() {
        updateChrome(lastKind);
    }

    private void updateChrome(String kind) {
        int fill = Theme.acrylic() ? SettingsUi.statusSurface() : (Theme.surface() & 0x00ffffff) | 0xd9000000;
        int stroke;
        int fg;
        if ("counter".equals(kind)) {
            stroke = Theme.accent();
            fg = Theme.accent();
        } else if ("safe".equals(kind)) {
            stroke = Theme.warn();
            fg = Theme.warn();
        } else {
            stroke = Theme.faint();
            fg = Theme.ink();
        }
        GradientDrawable bg = SettingsUi.rounded(getContext(), fill, 10);
        bg.setStroke(Math.max(1, SettingsUi.dp(getContext(), 1)), stroke);
        setBackground(bg);
        setTextColor(fg);
    }

    void refresh(boolean allowed) {
        String raw = Control.pvpHint();
        boolean enabled = !closed && allowed && Control.desiredEnabled()
            && (Control.pvpOptionsSetting() & 16) != 0 && !raw.isEmpty();
        if (!enabled) {
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        if (!raw.equals(lastRaw)) {
            lastRaw = raw;
            String label = formatHint(raw);
            if (label == null) {
                lastKind = "";
                setVisibility(GONE);
                return;
            }
            setText(label);
            updateChrome(lastKind);
            setContentDescription(label + ". Drag to move.");
        }
        if (!lastKind.isEmpty() && getVisibility() != VISIBLE) setVisibility(VISIBLE);
    }

    private String formatHint(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            if (!o.optBoolean("show", false)) return null;
            String kind = o.optString("kind", "");
            int dex = o.optInt("dex", 0);
            int hp = o.optInt("hp", -1);
            double ratio = o.optDouble("ratio", 1.0);
            if (dex <= 0 || kind.isEmpty()) return null;
            lastKind = kind;
            String name = ShundoSniper.speciesName(dex, "#" + dex);
            String prefix = "counter".equals(kind) ? "Counter: "
                : "safe".equals(kind) ? "Safe: " : "Stay: ";
            StringBuilder sb = new StringBuilder(prefix).append(name);
            if (hp >= 0 && hp <= 100) sb.append(" (").append(hp).append("%)");
            if (!"stay".equals(kind) && Double.isFinite(ratio) && ratio >= 1.05) {
                sb.append(" · ").append(String.format(java.util.Locale.US, "%.1fx", ratio));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    void close() {
        closed = true;
        setVisibility(GONE);
    }
}
