package dev.pgrazor.root;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Pure-View visual primitives matching the obsidian + mint-teal design system from pokked
 * (canmockclean): zero Compose/AndroidX dependencies so rooted_installer.py stays offline javac/d8.
 */
final class InstallerUi {
    // Core obsidian + mint-teal palette.
    static final int BG = Color.rgb(10, 14, 18);              // #0A0E12
    static final int SURFACE = Color.rgb(18, 24, 31);         // #12181F
    static final int CARD = Color.rgb(24, 32, 41);            // #182029
    static final int CARD_ALT = Color.rgb(30, 39, 50);        // #1E2732
    static final int TERMINAL = Color.rgb(12, 16, 21);        // #0C1015
    static final int BORDER = Color.rgb(42, 54, 68);          // #2A3644

    static final int ACCENT = Color.rgb(112, 239, 222);       // #70EFDE
    static final int ACCENT_SOFT = Color.rgb(26, 61, 58);     // #1A3D3A
    static final int ON_ACCENT = Color.rgb(7, 43, 39);        // #072B27
    static final int OK = Color.rgb(112, 239, 222);           // #70EFDE
    static final int WARN = Color.rgb(246, 193, 119);         // #F6C177
    static final int WARN_SOFT = Color.rgb(58, 44, 24);       // #3A2C18
    static final int ERR = Color.rgb(255, 122, 115);          // #FF7A73
    static final int ERR_SOFT = Color.rgb(59, 26, 29);        // #3B1A1D

    static final int TEXT = Color.rgb(234, 240, 244);         // #EAF0F4
    static final int MUTED = Color.rgb(155, 167, 180);        // #9BA7B4
    static final int FAINT = Color.rgb(107, 120, 134);        // #6B7886

    private InstallerUi() {}

    static int dp(Context c, float value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rounded(Context c, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable roundedStroke(Context c, int color, int strokeColor, float radiusDp) {
        GradientDrawable d = rounded(c, color, radiusDp);
        d.setStroke(Math.max(1, dp(c, 1)), strokeColor);
        return d;
    }

    static Drawable ripple(Context c, int color, float radiusDp) {
        GradientDrawable bg = rounded(c, color, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(44, 255, 255, 255)), bg, bg);
    }

    static Drawable rippleStroke(Context c, int color, int strokeColor, float radiusDp) {
        GradientDrawable bg = roundedStroke(c, color, strokeColor, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(44, 255, 255, 255)), bg, bg);
    }

    static TextView text(Context c, String value, float sp, int color, boolean bold) {
        TextView tv = new TextView(c);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        return tv;
    }

    static TextView mono(Context c, String value, float sp, int color) {
        TextView tv = new TextView(c);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.MONOSPACE);
        return tv;
    }

    static TextView pill(Context c, String value, int bgColor, int fgColor, boolean useMono) {
        TextView tv = useMono ? mono(c, value, 11, fgColor) : text(c, value, 11, fgColor, true);
        tv.setPadding(dp(c, 12), dp(c, 5), dp(c, 12), dp(c, 5));
        tv.setBackground(rounded(c, bgColor, 999));
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    static LinearLayout card(Context c, int bgColor, float radiusDp, int padDp) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, padDp);
        box.setPadding(p, p, p, p);
        box.setBackground(rounded(c, bgColor, radiusDp));
        return box;
    }

    static LinearLayout actionButton(Context c, String label, int bgColor, int fgColor, View.OnClickListener onClick) {
        LinearLayout btn = new LinearLayout(c);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setMinimumHeight(dp(c, 48));
        btn.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        btn.setBackground(ripple(c, bgColor, 14));
        btn.setClickable(true);
        btn.setFocusable(true);
        TextView tv = text(c, label, 13.5f, fgColor, true);
        tv.setSingleLine(true);
        btn.addView(tv);
        btn.setOnClickListener(onClick);
        return btn;
    }

    static void styleButton(Context c, LinearLayout btn, String label, int bgColor, int fgColor, boolean enabled) {
        btn.setEnabled(enabled);
        btn.setAlpha(enabled ? 1f : 0.42f);
        btn.setBackground(ripple(c, bgColor, 14));
        if (btn.getChildCount() > 0 && btn.getChildAt(0) instanceof TextView) {
            TextView tv = (TextView) btn.getChildAt(0);
            tv.setText(label);
            tv.setTextColor(fgColor);
        }
    }

    /** Crisp geometric Pokéball emblem matching ic_pokked_logo.xml from canmockclean. */
    static final class EmblemView extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path donut = new Path();
        private int tint = ACCENT;

        EmblemView(Context c) {
            super(c);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            donut.setFillType(Path.FillType.EVEN_ODD);
        }

        void setTint(int color) {
            if (tint == color) return;
            tint = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h) / 24f;
            float cx = w / 2f, cy = h / 2f;
            stroke.setColor(tint);
            stroke.setStrokeWidth(1.6f * s);
            fill.setColor(tint);

            // Outer ring (r=9)
            canvas.drawCircle(cx, cy, 9f * s, stroke);
            // Horizontal belt split around center donut
            canvas.drawLine(cx - 9f * s, cy, cx - 3.6f * s, cy, stroke);
            canvas.drawLine(cx + 3.6f * s, cy, cx + 9f * s, cy, stroke);
            // Center donut (outer 3.6, inner hollow 1.8)
            donut.reset();
            donut.addCircle(cx, cy, 3.6f * s, Path.Direction.CW);
            donut.addCircle(cx, cy, 1.8f * s, Path.Direction.CW);
            canvas.drawPath(donut, fill);
        }
    }

    /** Lightweight 24dp vector-style navigation icons drawn on Canvas (zero R.java coupling). */
    static final class TabIcon extends Drawable {
        static final int HOME = 0, MODULE = 1, DIAG = 2, ABOUT = 3;
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int color;

        TabIcon(int kind, int color) {
            this.kind = kind;
            this.color = color;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void setTintColor(int c) {
            if (color == c) return;
            color = c;
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            float ox = b.left + (b.width() - 24f * s) / 2f;
            float oy = b.top + (b.height() - 24f * s) / 2f;
            p.setColor(color);
            p.setStrokeWidth(1.9f * s);
            p.setStyle(Paint.Style.STROKE);

            if (kind == HOME) {
                Path path = new Path();
                path.moveTo(ox + 4 * s, oy + 11 * s);
                path.lineTo(ox + 12 * s, oy + 4 * s);
                path.lineTo(ox + 20 * s, oy + 11 * s);
                path.moveTo(ox + 6 * s, oy + 10 * s);
                path.lineTo(ox + 6 * s, oy + 19 * s);
                path.lineTo(ox + 18 * s, oy + 19 * s);
                path.lineTo(ox + 18 * s, oy + 10 * s);
                canvas.drawPath(path, p);
            } else if (kind == MODULE) {
                canvas.drawRoundRect(new RectF(ox + 4 * s, oy + 5 * s, ox + 20 * s, oy + 19 * s), 3 * s, 3 * s, p);
                canvas.drawLine(ox + 4 * s, oy + 10 * s, ox + 20 * s, oy + 10 * s, p);
                canvas.drawLine(ox + 12 * s, oy + 10 * s, ox + 12 * s, oy + 19 * s, p);
            } else if (kind == DIAG) {
                canvas.drawRoundRect(new RectF(ox + 3.5f * s, oy + 5 * s, ox + 20.5f * s, oy + 19 * s), 2.5f * s, 2.5f * s, p);
                Path chev = new Path();
                chev.moveTo(ox + 7.5f * s, oy + 10 * s);
                chev.lineTo(ox + 10.5f * s, oy + 12.5f * s);
                chev.lineTo(ox + 7.5f * s, oy + 15 * s);
                canvas.drawPath(chev, p);
                canvas.drawLine(ox + 12.5f * s, oy + 15 * s, ox + 16.5f * s, oy + 15 * s, p);
            } else {
                canvas.drawCircle(ox + 12 * s, oy + 12 * s, 8.5f * s, p);
                canvas.drawLine(ox + 12 * s, oy + 11 * s, ox + 12 * s, oy + 16.5f * s, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(ox + 12 * s, oy + 7.8f * s, 1.15f * s, p);
            }
        }

        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
