package dev.pgrazor;

import android.app.Activity;
import android.graphics.Bitmap;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Draggable PvP card, shown for the whole battle: the opponent's Pokémon, the attacks it has used, and the best switches. */
final class PvpCounterOverlay extends LinearLayout {
    private static final String[] SLOTS = {"Fast", "Charged", "Charged"};
    private final LiveFeedIcons icons;
    private final ImageView icon;
    private final TextView name, types, moves, advice;
    private String lastRaw;
    private boolean closed;

    PvpCounterOverlay(Activity activity) {
        super(activity);
        icons = new LiveFeedIcons(activity);
        setOrientation(VERTICAL);
        int pad = SettingsUi.dp(activity, 12), gap = SettingsUi.dp(activity, 8);
        setPadding(pad, pad, pad, pad);
        icon = new ImageView(activity);
        name = SettingsUi.text(activity, "", (int) Theme.TYPE_BODY, 0);
        name.setTypeface(Theme.medium());
        types = SettingsUi.text(activity, "", (int) Theme.TYPE_MICRO, 0);
        moves = SettingsUi.text(activity, "", (int) Theme.TYPE_META, 0);
        advice = SettingsUi.text(activity, "", (int) Theme.TYPE_META, 0);
        advice.setTypeface(Theme.medium());
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(VERTICAL);
        titles.addView(name);
        titles.addView(types);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams iconSize = new LayoutParams(SettingsUi.dp(activity, 40), SettingsUi.dp(activity, 40));
        iconSize.rightMargin = gap;
        header.addView(icon, iconSize);
        header.addView(titles, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        addView(header);
        for (TextView section : new TextView[]{moves, advice}) {
            LayoutParams below = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            below.topMargin = gap;
            addView(section, below);
        }
        setVisibility(GONE);
        applyTheme();
    }

    void applyTheme() {
        setBackground(SettingsUi.shape(getContext(), SettingsUi.statusSurface(), Theme.RADIUS_CONTROL, Theme.border()));
        name.setTextColor(Theme.ink());
        types.setTextColor(Theme.muted());
        moves.setTextColor(Theme.ink());
        lastRaw = null;  // the coloured parts are drawn again on the next refresh
    }

    void refresh(boolean allowed) {
        boolean visible = !closed && allowed && Control.pvpHidesOverlays();
        String raw = Control.pvpHint();
        if (visible && !raw.equals(lastRaw)) {
            lastRaw = raw;
            try { show(raw.isEmpty() ? new JSONObject() : new JSONObject(raw)); }
            catch (JSONException ignored) { show(new JSONObject()); }
        }
        int wanted = visible ? VISIBLE : GONE;
        if (getVisibility() != wanted) setVisibility(wanted);
    }

    private void show(JSONObject o) {
        JSONObject foe = o.optJSONObject("foe");
        if (foe == null) {
            icon.setVisibility(GONE);
            name.setText("Waiting for the opponent");
            types.setText("PvP battle");
            moves.setVisibility(GONE);
        } else {
            int dex = foe.optInt("dex");
            Bitmap picture = icons.pokemon(dex);
            icon.setImageBitmap(picture);
            icon.setVisibility(picture == null ? GONE : VISIBLE);
            name.setText(pokemon(foe));
            JSONArray t = foe.optJSONArray("types");
            String first = t == null ? "" : PokemonTypes.name(t.optInt(0)), second = t == null ? "" : PokemonTypes.name(t.optInt(1));
            types.setText(second.isEmpty() || second.equals(first) ? first : first + " · " + second);
            moves.setText(attacks(foe.optJSONArray("moves")));
            moves.setVisibility(VISIBLE);
        }
        String tip = advice(o);
        advice.setText(tip);
        advice.setTextColor("counter".equals(o.optString("kind")) ? Theme.accent() : "safe".equals(o.optString("kind")) ? Theme.warn() : Theme.ink());
        advice.setVisibility(tip.isEmpty() ? GONE : VISIBLE);
        setContentDescription("Opponent: " + name.getText() + ", " + types.getText()
            + (foe == null ? "" : ". " + moves.getText()) + (tip.isEmpty() ? "" : ". " + tip) + ". Drag to move.");
    }

    /** One line per attack slot; a dot in the attack's type colour once it has been used. */
    private static CharSequence attacks(JSONArray seen) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (int i = 0; i < SLOTS.length; i++) {
            JSONObject move = seen == null ? null : seen.optJSONObject(i);
            int type = move == null ? 0 : move.optInt("type");
            boolean used = move != null && move.has("name");
            if (i > 0) out.append('\n');
            int start = out.length();
            out.append(used ? "● " : "○ ");
            out.setSpan(new ForegroundColorSpan(used ? PokemonTypes.color(type) : Theme.faint()), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (used) {
                String label = move.optString("name");
                out.append(label.isEmpty() ? "Unnamed attack" : label);
            }
            start = out.length();
            out.append(used ? "  " + SLOTS[i] + " · " + PokemonTypes.name(type) : SLOTS[i] + ": not used yet");
            out.setSpan(new ForegroundColorSpan(Theme.faint()), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private static String advice(JSONObject o) {
        String kind = o.optString("kind");
        if (kind.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        boolean stay = "stay".equals(kind);
        if (stay) out.append("Stay: ").append(pokemon(o));
        JSONArray options = o.optJSONArray("options");
        for (int i = 0; options != null && i < options.length(); i++) {
            JSONObject option = options.optJSONObject(i);
            if (option == null) continue;
            if (out.length() > 0) out.append('\n');
            out.append(i + 1).append(". ");
            if (!stay) out.append("counter".equals(option.optString("kind")) ? "Counter: " : "Safe: ");
            out.append(pokemon(option));
            double ratio = option.optDouble("ratio", 0);
            if (ratio > 0) out.append(String.format(java.util.Locale.US, " · %.1fx", ratio));
        }
        return out.toString();
    }

    private static String pokemon(JSONObject o) {
        int dex = o.optInt("dex"), hp = o.optInt("hp", -1);
        return ShundoSniper.speciesName(dex, "#" + dex) + (hp < 0 ? "" : " (" + hp + "%)");
    }

    void close() {
        closed = true;
        setVisibility(GONE);
    }
}
