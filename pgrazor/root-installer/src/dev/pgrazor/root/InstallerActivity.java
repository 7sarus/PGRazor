package dev.pgrazor.root;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.TileService;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * PGRazor Root installer redesigned around the obsidian + mint-teal pokked UI from canmockclean.
 * Uses pure Android Views + Canvas icons so rooted_installer.py stays offline javac/d8/aapt.
 * Adaptive navigation: bottom bar on phones, left rail on tablets (>=600 dp wide).
 */
public final class InstallerActivity extends Activity {
    private static final int TAB_HOME = 0, TAB_LOGS = 1, TAB_SETTINGS = 2, TAB_ABOUT = 3;
    private static final String[] TAB_NAMES = {"Home", "Logs", "Settings", "About"};
    private static final int[] TAB_ICONS = {
        InstallerUi.TabIcon.HOME, InstallerUi.TabIcon.DIAG,
        InstallerUi.TabIcon.SETTINGS, InstallerUi.TabIcon.ABOUT
    };

    private static final int FILTER_ALL = 0, FILTER_INJECT = 1, FILTER_PROBE = 2, FILTER_ERROR = 3;
    private static final String[] FILTER_NAMES = {"ALL", "INJECT", "PROBE", "ERROR"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final List<String> SESSION_LOGS = new ArrayList<>();
    private final List<String> logLines = SESSION_LOGS;
    private final View[] pages = new View[4];
    private final LinearLayout[] navItems = new LinearLayout[4];
    private final ImageView[] navIconViews = new ImageView[4];
    private final InstallerUi.TabIcon[] navIcons = new InstallerUi.TabIcon[4];
    private final TextView[] navLabels = new TextView[4];
    private final TextView[] filterPills = new TextView[4];

    private int activeTab = TAB_HOME;
    private int activeFilter = FILTER_ALL;
    private boolean isTablet;

    // Header
    private TextView rootPill;

    // Home tab
    private LinearLayout heroCard;
    private TextView heroStatus;
    private TextView heroSub;
    private TextView ptracePill;
    private TextView zygiskPill;
    private TextView heroTarget;
    private TextView heroMode;
    private InstallerUi.EmblemView heroEmblem;
    private Switch autoInjectSwitch;
    private TextView autoInjectSub;
    private LinearLayout startBtn;
    private LinearLayout homeLaunchBtn;
    private LinearLayout killGameBtn;

    // Settings tab (UI toggles + module controls)
    private TextView moduleStatusRows;
    private LinearLayout checkBtn;
    private LinearLayout installBtn;
    private LinearLayout toggleBtn;
    private LinearLayout rebootBtn;
    private LinearLayout launchVanillaBtn;
    private LinearLayout launchPgrBtn;
    private TextView launchNote;

    // Diagnostics tab
    private TextView metricManager;
    private TextView metricManagerSub;
    private TextView metricGame;
    private TextView metricGameSub;
    private TextView metricModule;
    private TextView metricModuleSub;
    private TextView diagLogView;
    private ScrollView diagLogScroll;

    // State
    private boolean pendingLogged;
    private boolean resumed;
    private boolean pausedOnce;
    private long syncedCacheAt;
    private volatile boolean busy;
    private volatile boolean injecting;
    private volatile boolean injectActive;
    private volatile String injectStateLabel = "Idle";
    private int injectSeq;
    private RootStatus status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        InstallerUi.applyTheme(this);
        if (state != null) activeTab = Math.max(0, Math.min(pages.length - 1, state.getInt("activeTab", TAB_HOME)));
        if (getWindow() != null) {
            getWindow().setStatusBarColor(InstallerUi.BG);
            getWindow().setNavigationBarColor(InstallerUi.SURFACE);
            getWindow().getDecorView().setSystemUiVisibility(0);
        }

        isTablet = getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(isTablet ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        outer.setBackgroundColor(InstallerUi.BG);

        FrameLayout contentHost = new FrameLayout(this);
        contentHost.setBackgroundColor(InstallerUi.BG);

        pages[TAB_HOME] = buildHomePage();
        pages[TAB_LOGS] = buildDiagnosticsPage();
        pages[TAB_SETTINGS] = buildSettingsPage();
        pages[TAB_ABOUT] = buildAboutPage();
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == activeTab ? View.VISIBLE : View.GONE);
            contentHost.addView(pages[i], new FrameLayout.LayoutParams(-1, -1));
        }

        View navBar = buildNavigation();
        if (isTablet) {
            navBar.setMinimumWidth(InstallerUi.dp(this, 88));
            outer.addView(navBar, new LinearLayout.LayoutParams(-2, -1));
            outer.addView(contentHost, new LinearLayout.LayoutParams(0, -1, 1f));
        } else {
            outer.addView(contentHost, new LinearLayout.LayoutParams(-1, 0, 1f));
            outer.addView(navBar, new LinearLayout.LayoutParams(-1, -2));
        }

        outer.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            int left = insets.getSystemWindowInsetLeft();
            int right = insets.getSystemWindowInsetRight();
            if (isTablet) {
                navBar.setPadding(left, top, 0, bottom);
                contentHost.setPadding(0, top, right, bottom);
            } else {
                contentHost.setPadding(left, top, right, 0);
                navBar.setPadding(left, 0, right, bottom);
            }
            return insets.consumeSystemWindowInsets();
        });

        setContentView(outer);
        selectTab(activeTab);
        renderLogs();
        refreshUiState();
        if (InstallerConfig.INJECT_DIR != null && AutoInjectService.isEnabled(this)) {
            AutoInjectService.start(this);
        }
        refresh();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("activeTab", activeTab);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (pausedOnce) {
            pausedOnce = false;
            refresh();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        pausedOnce = true;
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !busy && status != null && RootTileCache.savedAt(this) > syncedCacheAt) {
            refresh();
        }
    }

    private View buildNavigation() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(isTablet ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(InstallerUi.SURFACE);
        nav.setGravity(Gravity.CENTER);
        int pad = InstallerUi.dp(this, isTablet ? 8 : 6);
        nav.setPadding(pad, pad, pad, pad);

        for (int i = 0; i < 4; i++) {
            final int tab = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(InstallerUi.dp(this, 6), InstallerUi.dp(this, 8),
                InstallerUi.dp(this, 6), InstallerUi.dp(this, 8));
            item.setClickable(true);
            item.setFocusable(true);
            item.setOnClickListener(v -> selectTab(tab));

            FrameLayout pillWrap = new FrameLayout(this);
            InstallerUi.TabIcon icon = new InstallerUi.TabIcon(TAB_ICONS[i], InstallerUi.MUTED);
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            pillWrap.addView(iv, new FrameLayout.LayoutParams(
                InstallerUi.dp(this, 22), InstallerUi.dp(this, 22), Gravity.CENTER));
            item.addView(pillWrap, new LinearLayout.LayoutParams(
                InstallerUi.dp(this, 56), InstallerUi.dp(this, 32)));

            TextView label = InstallerUi.text(this, TAB_NAMES[i], 11, InstallerUi.MUTED, false);
            label.setGravity(Gravity.CENTER_HORIZONTAL);
            label.setSingleLine(true);
            label.setPadding(0, InstallerUi.dp(this, 4), 0, 0);
            item.addView(label, new LinearLayout.LayoutParams(-2, -2));

            navItems[i] = item;
            navIconViews[i] = iv;
            navIcons[i] = icon;
            navLabels[i] = label;

            LinearLayout.LayoutParams lp = isTablet
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1f);
            if (isTablet) { lp.topMargin = InstallerUi.dp(this, 6); lp.bottomMargin = InstallerUi.dp(this, 6); }
            nav.addView(item, lp);
        }
        return nav;
    }

    private void selectTab(int tab) {
        activeTab = tab;
        for (int i = 0; i < 4; i++) {
            boolean selected = i == tab;
            pages[i].setVisibility(selected ? View.VISIBLE : View.GONE);
            FrameLayout pillWrap = (FrameLayout) navItems[i].getChildAt(0);
            pillWrap.setBackground(selected
                ? InstallerUi.rounded(this, InstallerUi.ACCENT_SOFT, 999) : null);
            navIcons[i].setTintColor(selected ? InstallerUi.ACCENT : InstallerUi.MUTED);
            navLabels[i].setTextColor(selected ? InstallerUi.ACCENT : InstallerUi.MUTED);
        }
    }

    private View buildHomePage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int hPad = InstallerUi.dp(this, isTablet ? 28 : 16);
        int vPad = InstallerUi.dp(this, 16);
        col.setPadding(hPad, vPad, hPad, InstallerUi.dp(this, 10));

        // Top Header: Emblem + PGRazor + ROOT pill
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        InstallerUi.EmblemView smallEmblem = new InstallerUi.EmblemView(this);
        header.addView(smallEmblem, new LinearLayout.LayoutParams(
            InstallerUi.dp(this, 34), InstallerUi.dp(this, 34)));
        TextView title = InstallerUi.text(this, "PGRazor", 22, InstallerUi.TEXT, true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        titleLp.leftMargin = InstallerUi.dp(this, 12);
        header.addView(title, titleLp);
        rootPill = InstallerUi.pill(this, "ROOT: CHECKING", InstallerUi.CARD_ALT, InstallerUi.MUTED, false);
        header.addView(rootPill);
        col.addView(header);

        // Hero Status Card
        heroCard = InstallerUi.card(this, InstallerUi.CARD, 22, 20);
        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);

        heroStatus = InstallerUi.text(this, "Status: CHECKING", 20, InstallerUi.TEXT, true);
        heroText.addView(heroStatus);
        heroSub = InstallerUi.text(this, "Probing root, Zygisk and target game…", 13, InstallerUi.MUTED, false);
        heroSub.setPadding(0, InstallerUi.dp(this, 4), 0, InstallerUi.dp(this, 10));
        heroText.addView(heroSub);

        LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        ptracePill = InstallerUi.pill(this, "ptrace • Idle", InstallerUi.TERMINAL, InstallerUi.MUTED, true);
        zygiskPill = InstallerUi.pill(this, "zygisk • —", InstallerUi.TERMINAL, InstallerUi.MUTED, true);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, -2);
        pLp.rightMargin = InstallerUi.dp(this, 8);
        pills.addView(ptracePill, pLp);
        pills.addView(zygiskPill);
        heroText.addView(pills);

        heroTarget = InstallerUi.text(this,
            "Target: " + InstallerConfig.GAME_PACKAGE + " (" + InstallerConfig.GAME_VERSION_NAME + ")",
            12, InstallerUi.TEXT, false);
        heroTarget.setPadding(0, InstallerUi.dp(this, 10), 0, 0);
        heroText.addView(heroTarget);

        heroMode = InstallerUi.text(this,
            InstallerConfig.INJECT_DIR != null
                ? "Mode: ptrace ELF bootstrap (no Zygisk, no reboot)"
                : "Mode: Zygisk module",
            11.5f, InstallerUi.FAINT, false);
        heroMode.setPadding(0, InstallerUi.dp(this, 2), 0, 0);
        heroText.addView(heroMode);

        heroRow.addView(heroText, new LinearLayout.LayoutParams(0, -2, 1f));
        heroEmblem = new InstallerUi.EmblemView(this);
        LinearLayout.LayoutParams embLp = new LinearLayout.LayoutParams(
            InstallerUi.dp(this, isTablet ? 92 : 68), InstallerUi.dp(this, isTablet ? 92 : 68));
        embLp.leftMargin = InstallerUi.dp(this, 12);
        heroRow.addView(heroEmblem, embLp);
        heroCard.addView(heroRow);

        // Controls Box (Auto Injection toggle + Start / Launch row)
        LinearLayout controlsCol = new LinearLayout(this);
        controlsCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout toggleCard = InstallerUi.card(this, InstallerUi.CARD, 18, 14);
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout toggleLabels = new LinearLayout(this);
        toggleLabels.setOrientation(LinearLayout.VERTICAL);
        TextView autoTitle = InstallerUi.text(this, "Auto Injection", 15, InstallerUi.TEXT, true);
        autoInjectSub = InstallerUi.text(this,
            InstallerConfig.INJECT_DIR != null
                ? "Re-injects automatically when game starts"
                : "Unavailable in Zygisk-only build",
            12, InstallerUi.MUTED, false);
        toggleLabels.addView(autoTitle);
        toggleLabels.addView(autoInjectSub);
        toggleRow.addView(toggleLabels, new LinearLayout.LayoutParams(0, -2, 1f));

        autoInjectSwitch = new Switch(this);
        autoInjectSwitch.setEnabled(InstallerConfig.INJECT_DIR != null);
        autoInjectSwitch.setChecked(InstallerConfig.INJECT_DIR != null && AutoInjectService.isEnabled(this));
        autoInjectSwitch.setThumbTintList(ColorStateList.valueOf(InstallerUi.ACCENT));
        autoInjectSwitch.setTrackTintList(ColorStateList.valueOf(InstallerUi.ACCENT_SOFT));
        autoInjectSwitch.setOnCheckedChangeListener((btn, checked) -> setAutoInject(checked));
        toggleRow.addView(autoInjectSwitch);
        toggleCard.addView(toggleRow);
        controlsCol.addView(toggleCard);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(-1, -2);
        arLp.topMargin = InstallerUi.dp(this, 10);
        startBtn = InstallerUi.actionButton(this, "\u25B6  Start", InstallerUi.ACCENT, InstallerUi.ON_ACCENT,
            v -> { if (injecting || injectActive) stopGame(true); else runInject(); });
        homeLaunchBtn = InstallerUi.actionButton(this, "Launch Game", InstallerUi.CARD_ALT, InstallerUi.TEXT, v -> launchGame(false));
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, -2, 1f);
        b1.rightMargin = InstallerUi.dp(this, 8);
        actionRow.addView(startBtn, b1);
        actionRow.addView(homeLaunchBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        controlsCol.addView(actionRow, arLp);

        killGameBtn = InstallerUi.actionButton(this, "Kill Game", InstallerUi.ERR_SOFT, InstallerUi.ERR,
            v -> stopGame(injecting || injectActive));
        LinearLayout.LayoutParams killLp = new LinearLayout.LayoutParams(-1, -2);
        killLp.topMargin = InstallerUi.dp(this, 8);
        controlsCol.addView(killGameBtn, killLp);

        if (isTablet) {
            LinearLayout split = new LinearLayout(this);
            split.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
            sLp.topMargin = InstallerUi.dp(this, 14);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, -2, 1.75f);
            hLp.rightMargin = InstallerUi.dp(this, 14);
            split.addView(heroCard, hLp);
            split.addView(controlsCol, new LinearLayout.LayoutParams(0, -2, 1f));
            col.addView(split, sLp);
        } else {
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-1, -2);
            hLp.topMargin = InstallerUi.dp(this, 14);
            col.addView(heroCard, hLp);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, -2);
            cLp.topMargin = InstallerUi.dp(this, 12);
            col.addView(controlsCol, cLp);
        }

        // Footer version pinned below controls with logs living only in the Logs tab.
        col.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1f));
        TextView footer = InstallerUi.text(this,
            "Version " + InstallerConfig.PGRAZOR_VERSION, 11.5f, InstallerUi.FAINT, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, InstallerUi.dp(this, 8), 0, 0);
        col.addView(footer);
        return col;
    }

    private View buildSettingsPage() {
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int hPad = InstallerUi.dp(this, isTablet ? 28 : 16);
        col.setPadding(hPad, InstallerUi.dp(this, 18), hPad, InstallerUi.dp(this, 18));

        TextView heading = InstallerUi.text(this, "Settings", 22, InstallerUi.TEXT, true);
        heading.setPadding(0, 0, 0, InstallerUi.dp(this, 14));
        col.addView(heading);

        // Appearance card (UI toggles)
        LinearLayout appCard = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        appCard.addView(InstallerUi.text(this, "Appearance", 14, InstallerUi.ACCENT, true));
        LinearLayout matRow = new LinearLayout(this);
        matRow.setOrientation(LinearLayout.HORIZONTAL);
        matRow.setGravity(Gravity.CENTER_VERTICAL);
        matRow.setPadding(0, InstallerUi.dp(this, 8), 0, 0);
        LinearLayout matLabels = new LinearLayout(this);
        matLabels.setOrientation(LinearLayout.VERTICAL);
        matLabels.addView(InstallerUi.text(this, "Material colors", 14.5f, InstallerUi.TEXT, true));
        matLabels.addView(InstallerUi.text(this,
            InstallerUi.materialSupported()
                ? "Follow Android wallpaper palette (off = obsidian & teal)"
                : "Requires Android 12 or newer",
            12, InstallerUi.MUTED, false));
        matRow.addView(matLabels, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch matSwitch = new Switch(this);
        boolean matOn = InstallerUi.isMaterialEnabled(this);
        matSwitch.setEnabled(InstallerUi.materialSupported());
        matSwitch.setChecked(matOn);
        matSwitch.setThumbTintList(ColorStateList.valueOf(matOn ? InstallerUi.ACCENT : InstallerUi.MUTED));
        matSwitch.setTrackTintList(ColorStateList.valueOf(matOn ? InstallerUi.ACCENT_SOFT : InstallerUi.CARD_ALT));
        matSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (checked == InstallerUi.isMaterialEnabled(this)) return;
            InstallerUi.setMaterialEnabled(this, checked);
            recreate();
        });
        matRow.addView(matSwitch);
        appCard.addView(matRow);
        col.addView(appCard);

        // Status snapshot card
        LinearLayout statusCard = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, -2);
        scLp.topMargin = InstallerUi.dp(this, 14);
        TextView sTitle = InstallerUi.text(this, "Environment Status", 14, InstallerUi.ACCENT, true);
        sTitle.setPadding(0, 0, 0, InstallerUi.dp(this, 10));
        statusCard.addView(sTitle);
        moduleStatusRows = InstallerUi.mono(this, "Checking device…", 12, InstallerUi.TEXT);
        moduleStatusRows.setLineSpacing(InstallerUi.dp(this, 5), 1f);
        statusCard.addView(moduleStatusRows);
        col.addView(statusCard, scLp);

        // Zygisk fallback card
        LinearLayout modCard = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(-1, -2);
        mcLp.topMargin = InstallerUi.dp(this, 14);
        TextView mTitle = InstallerUi.text(this, "Zygisk Module Fallback", 14, InstallerUi.ACCENT, true);
        TextView mSub = InstallerUi.text(this,
            "Use this if ptrace is blocked on your device or you prefer boot-time Zygisk loading.",
            12.5f, InstallerUi.MUTED, false);
        mSub.setPadding(0, InstallerUi.dp(this, 4), 0, InstallerUi.dp(this, 12));
        modCard.addView(mTitle);
        modCard.addView(mSub);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        checkBtn = InstallerUi.actionButton(this, "Re-check", InstallerUi.CARD_ALT, InstallerUi.TEXT, v -> refresh());
        installBtn = InstallerUi.actionButton(this, "Install module", InstallerUi.ACCENT, InstallerUi.ON_ACCENT, v -> confirmInstall());
        LinearLayout.LayoutParams r1a = new LinearLayout.LayoutParams(0, -2, 1f);
        r1a.rightMargin = InstallerUi.dp(this, 8);
        row1.addView(checkBtn, r1a);
        row1.addView(installBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        modCard.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(-1, -2);
        r2Lp.topMargin = InstallerUi.dp(this, 10);
        toggleBtn = InstallerUi.actionButton(this, "PGRazor: On / Off", InstallerUi.CARD_ALT, InstallerUi.TEXT, v -> confirmToggle());
        rebootBtn = InstallerUi.actionButton(this, "Reboot", InstallerUi.ERR_SOFT, InstallerUi.ERR, v -> confirmReboot());
        LinearLayout.LayoutParams r2a = new LinearLayout.LayoutParams(0, -2, 1f);
        r2a.rightMargin = InstallerUi.dp(this, 8);
        row2.addView(toggleBtn, r2a);
        row2.addView(rebootBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        modCard.addView(row2, r2Lp);
        col.addView(modCard, mcLp);

        // Launch actions card
        LinearLayout launchCard = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, -2);
        lLp.topMargin = InstallerUi.dp(this, 14);
        TextView lTitle = InstallerUi.text(this, "Launch Actions", 14, InstallerUi.ACCENT, true);
        lTitle.setPadding(0, 0, 0, InstallerUi.dp(this, 10));
        launchCard.addView(lTitle);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        launchVanillaBtn = InstallerUi.actionButton(this, "Launch Pokémon GO", InstallerUi.CARD_ALT, InstallerUi.TEXT, v -> launchGame(false));
        launchPgrBtn = InstallerUi.actionButton(this, "Launch PGRazor", InstallerUi.ACCENT_SOFT, InstallerUi.ACCENT, v -> launchGame(true));
        LinearLayout.LayoutParams r3a = new LinearLayout.LayoutParams(0, -2, 1f);
        r3a.rightMargin = InstallerUi.dp(this, 8);
        row3.addView(launchVanillaBtn, r3a);
        row3.addView(launchPgrBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        launchCard.addView(row3);

        launchNote = InstallerUi.text(this, "", 12, InstallerUi.WARN, false);
        launchNote.setPadding(0, InstallerUi.dp(this, 8), 0, 0);
        launchNote.setVisibility(View.GONE);
        launchCard.addView(launchNote);
        col.addView(launchCard, lLp);

        sc.addView(col);
        return sc;
    }

    private View buildDiagnosticsPage() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int hPad = InstallerUi.dp(this, isTablet ? 28 : 16);
        col.setPadding(hPad, InstallerUi.dp(this, 18), hPad, InstallerUi.dp(this, 14));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = InstallerUi.text(this, "Diagnostics & Logs", 22, InstallerUi.TEXT, true);
        top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout copyBtn = InstallerUi.actionButton(this, "Copy", InstallerUi.CARD_ALT, InstallerUi.TEXT, v -> copyLogs());
        LinearLayout clearBtn = InstallerUi.actionButton(this, "Clear", InstallerUi.CARD_ALT, InstallerUi.MUTED, v -> clearLogs());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-2, -2);
        cLp.rightMargin = InstallerUi.dp(this, 8);
        top.addView(copyBtn, cLp);
        top.addView(clearBtn);
        col.addView(top);

        // 3 metric cards row
        LinearLayout metrics = new LinearLayout(this);
        metrics.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
        mLp.topMargin = InstallerUi.dp(this, 14);
        metricManager = InstallerUi.text(this, "—", 14.5f, InstallerUi.TEXT, true);
        metricManagerSub = InstallerUi.text(this, "Checking…", 11, InstallerUi.MUTED, false);
        metricGame = InstallerUi.text(this, InstallerConfig.GAME_VERSION_NAME, 14.5f, InstallerUi.ACCENT, true);
        metricGameSub = InstallerUi.text(this, "Checking…", 11, InstallerUi.MUTED, false);
        metricModule = InstallerUi.text(this, "—", 14.5f, InstallerUi.TEXT, true);
        metricModuleSub = InstallerUi.text(this, "Checking…", 11, InstallerUi.MUTED, false);
        metrics.addView(metricCard("ROOT MANAGER", metricManager, metricManagerSub), metricLp(true));
        metrics.addView(metricCard("TARGET GAME", metricGame, metricGameSub), metricLp(true));
        metrics.addView(metricCard("ZYGISK / MODULE", metricModule, metricModuleSub), metricLp(false));
        col.addView(metrics, mLp);

        // Filter pills
        LinearLayout filters = new LinearLayout(this);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(-1, -2);
        fLp.topMargin = InstallerUi.dp(this, 14);
        for (int i = 0; i < FILTER_NAMES.length; i++) {
            final int filter = i;
            TextView pill = InstallerUi.pill(this, FILTER_NAMES[i],
                i == activeFilter ? InstallerUi.ACCENT_SOFT : InstallerUi.CARD,
                i == activeFilter ? InstallerUi.ACCENT : InstallerUi.MUTED, false);
            pill.setClickable(true);
            pill.setFocusable(true);
            pill.setOnClickListener(v -> { activeFilter = filter; renderLogs(); updateFilterPills(); });
            filterPills[i] = pill;
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-2, -2);
            pLp.rightMargin = InstallerUi.dp(this, 8);
            filters.addView(pill, pLp);
        }
        col.addView(filters, fLp);

        // Full terminal card
        LinearLayout termCard = InstallerUi.card(this, InstallerUi.CARD, 20, 14);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        tLp.topMargin = InstallerUi.dp(this, 12);
        diagLogScroll = makeTerminalScroll();
        diagLogView = InstallerUi.mono(this, "", 11.5f, InstallerUi.TEXT);
        diagLogView.setTextIsSelectable(true);
        diagLogScroll.addView(diagLogView);
        termCard.addView(diagLogScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        col.addView(termCard, tLp);
        return col;
    }

    private LinearLayout.LayoutParams metricLp(boolean marginRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (marginRight) lp.rightMargin = InstallerUi.dp(this, 8);
        return lp;
    }

    private LinearLayout metricCard(String label, TextView value, TextView sub) {
        LinearLayout card = InstallerUi.card(this, InstallerUi.CARD, 16, 12);
        card.addView(InstallerUi.text(this, label, 9.5f, InstallerUi.FAINT, true));
        value.setPadding(0, InstallerUi.dp(this, 4), 0, InstallerUi.dp(this, 2));
        value.setSingleLine(true);
        card.addView(value);
        sub.setSingleLine(true);
        card.addView(sub);
        return card;
    }

    private View buildAboutPage() {
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int hPad = InstallerUi.dp(this, isTablet ? 28 : 16);
        col.setPadding(hPad, InstallerUi.dp(this, 18), hPad, InstallerUi.dp(this, 18));

        TextView heading = InstallerUi.text(this, "About", 22, InstallerUi.TEXT, true);
        heading.setPadding(0, 0, 0, InstallerUi.dp(this, 14));
        col.addView(heading);

        // Manager card
        LinearLayout mgr = InstallerUi.card(this, InstallerUi.CARD, 22, 20);
        LinearLayout mgrRow = new LinearLayout(this);
        mgrRow.setOrientation(LinearLayout.HORIZONTAL);
        mgrRow.setGravity(Gravity.CENTER_VERTICAL);
        mgrRow.addView(new InstallerUi.EmblemView(this), new LinearLayout.LayoutParams(
            InstallerUi.dp(this, 56), InstallerUi.dp(this, 56)));
        LinearLayout mgrText = new LinearLayout(this);
        mgrText.setOrientation(LinearLayout.VERTICAL);
        mgrText.setPadding(InstallerUi.dp(this, 16), 0, 0, 0);
        mgrText.addView(InstallerUi.text(this, "PGRazor Root Manager", 18, InstallerUi.TEXT, true));
        mgrText.addView(InstallerUi.text(this, "ptrace & Zygisk Injection Host", 13, InstallerUi.MUTED, false));
        mgrText.addView(InstallerUi.mono(this, InstallerConfig.PGRAZOR_VERSION, 12, InstallerUi.ACCENT));
        mgrRow.addView(mgrText);
        mgr.addView(mgrRow);
        col.addView(mgr);

        // System environment card
        LinearLayout sys = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.topMargin = InstallerUi.dp(this, 14);
        sys.addView(InstallerUi.text(this, "System Environment", 14, InstallerUi.ACCENT, true));
        String abis = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
            ? Build.SUPPORTED_ABIS[0] : "unknown";
        addKv(sys, "Device Model", Build.MANUFACTURER + " " + Build.MODEL);
        addKv(sys, "Android Version", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        addKv(sys, "Kernel", System.getProperty("os.version", "unknown"));
        addKv(sys, "Primary ABI", abis);
        col.addView(sys, sLp);

        // Injection subsystem card
        LinearLayout sub = InstallerUi.card(this, InstallerUi.CARD, 20, 18);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = InstallerUi.dp(this, 14);
        sub.addView(InstallerUi.text(this, "Injection Subsystem", 14, InstallerUi.ACCENT, true));
        TextView subBody = InstallerUi.text(this,
            "Hybrid arm64-v8a build: standalone ptrace ELF bootstrap (pgrazor-inject + libpgrazor-bootstrap.so) "
                + "with bundled Zygisk module fallback. Official game APK and signing certificate remain unmodified.",
            12.5f, InstallerUi.MUTED, false);
        subBody.setPadding(0, InstallerUi.dp(this, 6), 0, 0);
        sub.addView(subBody);
        addKv(sub, "Target Package", InstallerConfig.GAME_PACKAGE);
        addKv(sub, "Supported Game", InstallerConfig.GAME_VERSION_NAME + " (" + InstallerConfig.GAME_VERSION_CODE + ")");
        addKv(sub, "Cert SHA-256", InstallerConfig.GAME_CERT_SHA256.substring(0, 16) + "…");
        col.addView(sub, subLp);

        sc.addView(col);
        return sc;
    }

    private void addKv(LinearLayout owner, String key, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, InstallerUi.dp(this, 8), 0, 0);
        row.addView(InstallerUi.text(this, key, 12.5f, InstallerUi.FAINT, false),
            new LinearLayout.LayoutParams(InstallerUi.dp(this, 128), -2));
        row.addView(InstallerUi.mono(this, value, 11.5f, InstallerUi.TEXT),
            new LinearLayout.LayoutParams(0, -2, 1f));
        owner.addView(row);
    }

    private ScrollView makeTerminalScroll() {
        ScrollView sv = new ScrollView(this);
        int pad = InstallerUi.dp(this, 12);
        sv.setBackground(InstallerUi.roundedStroke(this, InstallerUi.TERMINAL, InstallerUi.BORDER, 14));
        sv.setClipToOutline(true);
        sv.setPadding(pad, pad, pad, pad);
        sv.setClipToPadding(true);
        sv.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                && (v.canScrollVertically(-1) || v.canScrollVertically(1))) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false;
        });
        return sv;
    }

    // ------------------------------------------------------------------ actions

    private void refresh() {
        if (busy) return;
        setBusy(true);
        log("Checking root, Zygisk, module and game status…");
        new Thread(() -> {
            RootStatus detected = RootStatus.detect(this);
            handler.post(() -> {
                status = detected;
                if (!detected.rawProbe.isEmpty()) log("Probe:\n" + detected.rawProbe);
                if (detected.rebootNeeded && !pendingLogged) log("A module change is pending. Reboot to activate it.");
                pendingLogged = detected.rebootNeeded;
                if (!detected.rooted) {
                    log("No root access. Grant root to this app in your root manager, then Re-check.");
                } else if (!detected.managerSupported) {
                    log("No supported root manager (needs Magisk 27+, KernelSU or APatch).");
                } else {
                    if (!detected.gameDetectNote.isEmpty()) log(detected.gameDetectNote);
                    if (!detected.zygiskActive && InstallerConfig.INJECT_DIR == null) {
                        log("Zygisk is required: " + detected.zygiskLabel);
                    } else if (!detected.zygiskActive) {
                        log("Zygisk inactive (" + detected.zygiskLabel + "); ptrace injection can still load PGRazor.");
                    }
                    if (detected.gameInstalled && !detected.gameViaRoot && !detected.gameCertTrusted) {
                        log("ERROR: Installed Pokémon GO is not Niantic-signed.");
                    } else if (detected.gameInstalled && !detected.gameViaRoot && !detected.gameVersionMatch) {
                        log("ERROR: Installed game is not " + InstallerConfig.GAME_VERSION_NAME + ".");
                    } else if (!detected.gameInstalled) {
                        log("Pokémon GO is not installed.");
                    }
                }
                setBusy(false);
                syncedCacheAt = RootTileCache.save(InstallerActivity.this, detected);
                notifyTile();
            });
        }, "pgrazor-root-detect").start();
    }

    private void runInject() {
        if (busy || InstallerConfig.INJECT_DIR == null || status == null || !status.rooted) return;
        final int seq = ++injectSeq;
        injectActive = false;
        injecting = true;
        injectStateLabel = "Injecting";
        setBusy(true);
        log("Starting ptrace injection…");
        new Thread(() -> Injector.inject(InstallerActivity.this, new Injector.Callback() {
            @Override public void line(String message) {
                handler.post(() -> {
                    if (seq != injectSeq) return;
                    log(message);
                });
            }
            @Override public void done(boolean success, String summary) {
                handler.post(() -> {
                    if (seq != injectSeq) return;
                    injecting = false;
                    injectActive = success;
                    injectStateLabel = success ? "Injected" : "Failed";
                    log((success ? "OK: " : "FAILED: ") + summary);
                    setBusy(false);
                });
            }
        }), "pgrazor-inject").start();
    }

    private void stopGame(boolean cancelInject) {
        if (status == null || !status.rooted || (busy && !injecting)) return;
        if (!cancelInject && !status.gameInstalled) return;
        if (cancelInject) {
            ++injectSeq;
            injecting = false;
            injectActive = false;
            injectStateLabel = "Idle";
        }
        setBusy(true);
        log(cancelInject ? "Stopping injection and closing Pokémon GO…" : "Killing Pokémon GO…");
        // Bracket first char so pkill never matches its own su shell command line.
        final String cmd = (cancelInject ? "pkill -f '[p]grazor-inject' 2>/dev/null || true; " : "")
            + "am force-stop " + InstallerConfig.GAME_PACKAGE;
        new Thread(() -> {
            RootShell.Result r = RootShell.run(cmd, cancelInject ? 15_000L : 10_000L);
            handler.post(() -> {
                if (!r.output.isEmpty()) log(r.output);
                log(r.ok()
                    ? (cancelInject ? "OK: Stopped injection and closed Pokémon GO." : "OK: Killed Pokémon GO.")
                    : (cancelInject ? "FAILED: Could not stop Pokémon GO." : "FAILED: Could not kill Pokémon GO."));
                setBusy(false);
            });
        }, "pgrazor-stop").start();
    }

    private void setAutoInject(boolean enabled) {
        if (InstallerConfig.INJECT_DIR == null) return;
        if (AutoInjectService.isEnabled(this) == enabled) return;
        AutoInjectService.setEnabled(this, enabled);
        if (enabled) {
            AutoInjectService.start(this);
            log("Auto Injection ON — watching for Pokémon GO.");
        } else {
            stopService(new Intent(this, AutoInjectService.class));
            log("Auto Injection OFF.");
        }
        refreshUiState();
    }

    private void confirmInstall() {
        if (busy || status == null || !status.canInstall()) return;
        new AlertDialog.Builder(this)
            .setTitle("Install PGRazor Root module?")
            .setMessage(status.moduleInstalled()
                ? "Updates the module with " + status.managerLabel + ". Pokémon GO will close; most updates apply live without reboot."
                : "Installs the Zygisk module with " + status.managerLabel + ". Needs a reboot to activate.")
            .setPositiveButton("Install", (d, w) -> install())
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void install() {
        if (busy || status == null || !status.canInstall()) return;
        setBusy(true);
        log("Installing module with " + status.managerLabel + "…");
        final RootStatus target = status;
        new Thread(() -> {
            File zip;
            try {
                zip = extractModule();
            } catch (IOException copyFailed) {
                handler.post(() -> { log("FAILED: Could not stage module: " + copyFailed.getMessage()); setBusy(false); });
                return;
            }
            final RootShell.Result outcome = target.install(zip);
            handler.post(() -> {
                if (!outcome.output.isEmpty()) log(outcome.output);
                if (outcome.ok() && RootToggleCommand.hasLine(outcome.output, RootStatus.LIVE_APPLIED)) {
                    log("OK: Module updated live. Reopen Pokémon GO.");
                } else if (outcome.ok()) {
                    log("OK: Module installed. Reboot to activate it.");
                } else if (outcome.timedOut) {
                    log("ERROR: Install timed out; check root manager.");
                } else {
                    log("FAILED: Install exit " + outcome.code + ".");
                }
                setBusy(false);
                refresh();
            });
        }, "pgrazor-root-install").start();
    }

    private void confirmToggle() {
        if (busy || status == null || !status.canToggle()) return;
        final boolean on = status.injectionOff;
        new AlertDialog.Builder(this)
            .setTitle(on ? "Turn PGRazor on?" : "Turn PGRazor off?")
            .setMessage("Pokémon GO will close. PGRazor will be " + (on ? "on" : "off") + " on next launch.")
            .setPositiveButton(on ? "Turn on" : "Turn off", (d, w) -> setInjection(on, null))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void setInjection(boolean on, Intent launchAfter) {
        if (busy || status == null || !status.canToggle()) return;
        final RootStatus target = status;
        setBusy(true);
        new Thread(() -> {
            RootShell.Result result = target.setInjection(on);
            handler.post(() -> {
                if (!result.output.isEmpty()) log(result.output);
                if (result.ok()) {
                    target.injectionOff = !on;
                    syncedCacheAt = RootTileCache.save(InstallerActivity.this, target);
                    notifyTile();
                    if (launchAfter != null) {
                        openGame(launchAfter, on ? "OK: PGRazor on — launched Pokémon GO."
                            : "OK: PGRazor off — launched vanilla Pokémon GO.");
                    } else {
                        log("OK: PGRazor is " + (on ? "on" : "off") + ".");
                    }
                } else {
                    log("FAILED: Could not confirm module switch.");
                }
                setBusy(false);
                refresh();
            });
        }, "pgrazor-root-toggle").start();
    }

    private void launchGame(boolean wantPGRazor) {
        if (busy || status == null || !status.gameInstalled) return;
        if (wantPGRazor && !canLaunchPGRazor()) return;
        Intent launch = getPackageManager().getLaunchIntentForPackage(InstallerConfig.GAME_PACKAGE);
        if (launch == null) { log("FAILED: No launcher activity for Pokémon GO."); return; }
        if (wantPGRazor) {
            if (!status.injectionOff) { openGame(launch, "OK: Launched Pokémon GO with PGRazor."); return; }
            confirmSwitchAndLaunch(true, launch);
            return;
        }
        if (status.canToggle() && !status.injectionOff) { confirmSwitchAndLaunch(false, launch); return; }
        openGame(launch, status.moduleActive() && !status.canToggle()
            ? "Launched Pokémon GO (module cannot be paused)." : "Launched Pokémon GO (vanilla).");
    }

    private void confirmSwitchAndLaunch(boolean turnOn, Intent launch) {
        new AlertDialog.Builder(this)
            .setTitle(turnOn ? "Turn PGRazor on?" : "Turn PGRazor off?")
            .setMessage(turnOn
                ? "Closes and reopens Pokémon GO with PGRazor enabled."
                : "Closes and reopens vanilla Pokémon GO.")
            .setPositiveButton(turnOn ? "Turn on & launch" : "Turn off & launch", (d, w) -> setInjection(turnOn, launch))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void openGame(Intent launch, String successLog) {
        if (!resumed || isFinishing() || isDestroyed()) {
            log("Open Pokémon GO from your launcher.");
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(launch); log(successLog); }
        catch (RuntimeException e) { log("FAILED: " + e.getMessage()); }
    }

    private void confirmReboot() {
        if (busy || status == null || !status.rooted) return;
        new AlertDialog.Builder(this)
            .setTitle("Reboot now?")
            .setMessage("Reboot this device now? Pokémon GO and other apps will close.")
            .setPositiveButton("Reboot", (d, w) -> {
                if (busy || status == null || !status.rooted) return;
                setBusy(true);
                log("Rebooting…");
                new Thread(() -> {
                    RootShell.Result r = RootStatus.reboot();
                    handler.post(() -> { if (!r.ok() && !r.output.isEmpty()) log(r.output); setBusy(false); });
                }, "pgrazor-root-reboot").start();
            })
            .setNegativeButton("Later", null)
            .show();
    }

    private File extractModule() throws IOException {
        File out = new File(getFilesDir(), InstallerConfig.MODULE_ASSET);
        File temp = new File(out.getPath() + ".tmp");
        try (InputStream in = getAssets().open(InstallerConfig.MODULE_ASSET);
             FileOutputStream os = new FileOutputStream(temp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
            os.getFD().sync();
        }
        if (out.exists() && !out.delete()) throw new IOException("Cannot replace " + out);
        if (!temp.renameTo(out)) throw new IOException("Cannot stage " + out);
        return out;
    }

    private void notifyTile() {
        TileService.requestListeningState(this, new ComponentName(this, PGRazorTileService.class));
    }

    private boolean canLaunchPGRazor() {
        return !busy && status != null && status.pgrLaunchBlockedReason() == null;
    }

    // ------------------------------------------------------------------ rendering

    private void setBusy(boolean value) {
        busy = value;
        refreshUiState();
    }

    private void refreshUiState() {
        // Header ROOT pill
        if (status == null) {
            rootPill.setText("ROOT: CHECKING");
            rootPill.setBackground(InstallerUi.rounded(this, InstallerUi.CARD_ALT, 999));
            rootPill.setTextColor(InstallerUi.MUTED);
        } else if (status.rooted) {
            rootPill.setText("ROOT: OK");
            rootPill.setBackground(InstallerUi.rounded(this, InstallerUi.ACCENT_SOFT, 999));
            rootPill.setTextColor(InstallerUi.ACCENT);
        } else {
            rootPill.setText("ROOT: DENIED");
            rootPill.setBackground(InstallerUi.rounded(this, InstallerUi.ERR_SOFT, 999));
            rootPill.setTextColor(InstallerUi.ERR);
        }

        // Hero status card
        boolean canInject = !busy && InstallerConfig.INJECT_DIR != null
            && status != null && status.rooted && status.gameInstalled;
        int heroBg = InstallerUi.CARD;
        int statusFg = InstallerUi.TEXT;
        int embColor = InstallerUi.ACCENT;
        String headline = "Status: CHECKING";
        String sub = "Probing root, Zygisk and target game…";
        if (status != null) {
            if (!status.rooted) {
                heroBg = InstallerUi.ERR_SOFT; statusFg = InstallerUi.ERR; embColor = InstallerUi.ERR;
                headline = "Status: NO ROOT";
                sub = "Grant root access to PGRazor in your root manager";
            } else if (injectActive) {
                heroBg = InstallerUi.ACCENT_SOFT; statusFg = InstallerUi.ACCENT; embColor = InstallerUi.ACCENT;
                headline = "Status: RUNNING";
                sub = "ptrace injection active";
            } else if (injecting) {
                heroBg = InstallerUi.WARN_SOFT; statusFg = InstallerUi.WARN; embColor = InstallerUi.WARN;
                headline = "Status: INJECTING";
                sub = "Attaching to Pokémon GO…";
            } else if ("Failed".equals(injectStateLabel)) {
                heroBg = InstallerUi.ERR_SOFT; statusFg = InstallerUi.ERR; embColor = InstallerUi.ERR;
                headline = "Status: ERROR";
                sub = "Check Logs tab for details";
            } else if (status.moduleActive() && !status.injectionOff) {
                heroBg = InstallerUi.ACCENT_SOFT; statusFg = InstallerUi.ACCENT; embColor = InstallerUi.ACCENT;
                headline = "Status: ACTIVE";
                sub = "Zygisk module enabled for Pokémon GO";
            } else if (status.gameInstalled) {
                headline = "Status: READY";
                sub = InstallerConfig.INJECT_DIR != null
                    ? "Ready to ptrace-inject into Pokémon GO"
                    : "Ready to install Zygisk module";
            } else {
                headline = "Status: STOPPED";
                sub = "Install Pokémon GO " + InstallerConfig.GAME_VERSION_NAME + " to continue";
            }
        }
        heroCard.setBackground(InstallerUi.rounded(this, heroBg, 22));
        heroStatus.setText(headline);
        heroStatus.setTextColor(statusFg);
        heroSub.setText(sub);
        heroEmblem.setTint(embColor);

        ptracePill.setText("ptrace • " + injectStateLabel);
        ptracePill.setTextColor(injectActive ? InstallerUi.ACCENT
            : "Failed".equals(injectStateLabel) ? InstallerUi.ERR : InstallerUi.MUTED);
        String zLabel = status == null ? "—" : !status.moduleInstalled() ? "None"
            : status.injectionOff ? "Off" : status.moduleActive() ? "On" : "Pending";
        zygiskPill.setText("zygisk • " + zLabel);
        zygiskPill.setTextColor(status != null && status.moduleActive() && !status.injectionOff
            ? InstallerUi.ACCENT : InstallerUi.MUTED);

        // Home buttons
        boolean showStop = injecting || injectActive;
        boolean canStop = (!busy || injecting) && status != null && status.rooted;
        InstallerUi.styleButton(this, startBtn,
            showStop ? "\u25A0  Stop" : "\u25B6  Start",
            showStop ? InstallerUi.ERR_SOFT : InstallerUi.ACCENT,
            showStop ? InstallerUi.ERR : InstallerUi.ON_ACCENT,
            showStop ? canStop : canInject);
        InstallerUi.styleButton(this, homeLaunchBtn, "Launch Game", InstallerUi.CARD_ALT, InstallerUi.TEXT,
            !busy && status != null && status.gameInstalled);
        InstallerUi.styleButton(this, killGameBtn, "Kill Game", InstallerUi.ERR_SOFT, InstallerUi.ERR,
            canStop && status.gameInstalled);
        autoInjectSwitch.setEnabled(!busy && InstallerConfig.INJECT_DIR != null);
        boolean autoOn = autoInjectSwitch.isChecked();
        String lastAuto = AutoInjectService.prefs(this).getString(AutoInjectService.KEY_LAST, "");
        if (InstallerConfig.INJECT_DIR != null) {
            autoInjectSub.setText(autoOn && !lastAuto.isEmpty() ? "Last: " + lastAuto
                : "Re-injects automatically when game starts");
            autoInjectSub.setTextColor(autoOn && lastAuto.startsWith("FAILED") ? InstallerUi.ERR : InstallerUi.MUTED);
        }
        autoInjectSwitch.setThumbTintList(ColorStateList.valueOf(autoOn ? InstallerUi.ACCENT : InstallerUi.MUTED));
        autoInjectSwitch.setTrackTintList(ColorStateList.valueOf(autoOn ? InstallerUi.ACCENT_SOFT : InstallerUi.CARD_ALT));

        // Module tab
        if (status != null) {
            SpannableStringBuilder styled = new SpannableStringBuilder();
            status.describe((label, value, ok) -> {
                if (styled.length() > 0) styled.append('\n');
                styled.append(label);
                int start = styled.length();
                styled.append(value);
                styled.setSpan(new ForegroundColorSpan(ok ? InstallerUi.OK : InstallerUi.ERR),
                    start, styled.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            });
            moduleStatusRows.setText(styled);
        }
        InstallerUi.styleButton(this, checkBtn, "Re-check", InstallerUi.CARD_ALT, InstallerUi.TEXT, !busy);
        InstallerUi.styleButton(this, installBtn,
            status != null && status.moduleInstalled() ? "Update module" : "Install module",
            InstallerUi.ACCENT, InstallerUi.ON_ACCENT, !busy && status != null && status.canInstall());
        String tLabel = status != null && status.toggleSupported
            ? (status.injectionOff ? "PGRazor: Off" : "PGRazor: On") : "PGRazor: On / Off";
        InstallerUi.styleButton(this, toggleBtn, tLabel, InstallerUi.CARD_ALT, InstallerUi.TEXT,
            !busy && status != null && status.canToggle());
        InstallerUi.styleButton(this, rebootBtn,
            status != null && status.rebootNeeded ? "Reboot now" : "Reboot",
            InstallerUi.ERR_SOFT, InstallerUi.ERR, !busy && status != null && status.rooted);
        InstallerUi.styleButton(this, launchVanillaBtn, "Launch Pokémon GO", InstallerUi.CARD_ALT, InstallerUi.TEXT,
            !busy && status != null && status.gameInstalled);
        InstallerUi.styleButton(this, launchPgrBtn, "Launch PGRazor", InstallerUi.ACCENT_SOFT, InstallerUi.ACCENT,
            canLaunchPGRazor());

        String note = null;
        if (status != null && status.gameInstalled) {
            String blocked = status.pgrLaunchBlockedReason();
            if (blocked != null) note = "Launch PGRazor unavailable: " + blocked;
            else if (status.moduleActive() && !status.canToggle()) {
                note = "This module cannot be paused; Launch Pokémon GO will still load PGRazor.";
            }
        }
        launchNote.setText(note == null ? "" : note);
        launchNote.setVisibility(note == null ? View.GONE : View.VISIBLE);

        // Diagnostics metric cards
        if (status != null) {
            metricManager.setText(status.manager == RootStatus.Manager.NONE ? "None" : status.manager.name());
            metricManager.setTextColor(status.managerSupported ? InstallerUi.ACCENT : InstallerUi.ERR);
            metricManagerSub.setText(status.rooted ? "su granted" : "not granted");
            metricGame.setText(status.gameInstalled ? (status.gameVersionName.isEmpty() ? "Installed" : status.gameVersionName) : "Missing");
            metricGame.setTextColor(status.gameSupported() || status.gameViaRoot ? InstallerUi.ACCENT : InstallerUi.ERR);
            metricGameSub.setText(status.gameViaRoot ? "verified via root" : status.gameSupported() ? "supported" : "check version");
            metricModule.setText(status.moduleInstalled() ? (status.moduleVersion() != null ? status.moduleVersion() : "Installed") : "None");
            metricModule.setTextColor(status.moduleActive() ? InstallerUi.ACCENT : InstallerUi.MUTED);
            metricModuleSub.setText(status.zygiskActive ? status.zygiskLabel : "no Zygisk");
        }
    }

    private void updateFilterPills() {
        for (int i = 0; i < filterPills.length; i++) {
            boolean sel = i == activeFilter;
            filterPills[i].setBackground(InstallerUi.rounded(this, sel ? InstallerUi.ACCENT_SOFT : InstallerUi.CARD, 999));
            filterPills[i].setTextColor(sel ? InstallerUi.ACCENT : InstallerUi.MUTED);
        }
    }

    private void log(String message) {
        String entry = "[" + clock.format(new Date()) + "] " + message;
        logLines.add(entry);
        if (logLines.size() > 300) logLines.remove(0);
        renderLogs();
    }

    private void renderLogs() {
        diagLogView.setText(formatLogs(activeFilter));
        diagLogScroll.post(() -> diagLogScroll.fullScroll(View.FOCUS_DOWN));
    }

    private CharSequence formatLogs(int filter) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (String line : logLines) {
            String low = line.toLowerCase(Locale.US);
            if (filter == FILTER_INJECT && !(low.contains("inject") || low.contains("ptrace") || low.contains("staging"))) continue;
            if (filter == FILTER_PROBE && !(low.contains("probe") || low.contains("root=") || low.contains("zyg"))) continue;
            if (filter == FILTER_ERROR && !(low.contains("error") || low.contains("failed") || low.contains("denied"))) continue;
            if (out.length() > 0) out.append('\n');
            int start = out.length();
            out.append(line);
            int color = InstallerUi.TEXT;
            if (low.contains("failed") || low.contains("error") || low.contains("denied")) color = InstallerUi.ERR;
            else if (low.contains("ok:") || low.contains("active") || low.contains("stage complete") || low.contains("updated live")) color = InstallerUi.ACCENT;
            else if (low.contains("probe:") || low.contains("checking")) color = InstallerUi.MUTED;
            out.setSpan(new ForegroundColorSpan(color), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (out.length() == 0) {
            out.append(filter == FILTER_ALL ? "Ready. Tap Start to inject." : "No matching log entries.");
            out.setSpan(new ForegroundColorSpan(InstallerUi.FAINT), 0, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private void copyLogs() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText("PGRazor logs", formatLogs(activeFilter).toString()));
        Toast.makeText(this, "Logs copied", Toast.LENGTH_SHORT).show();
    }

    private void clearLogs() {
        logLines.clear();
        renderLogs();
    }
}
