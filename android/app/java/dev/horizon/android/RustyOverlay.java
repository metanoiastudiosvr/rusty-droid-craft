package dev.horizon.android;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * External in-game Rusty Droid Craft overlay attached over {@link GameActivity}:
 * <ul>
 *   <li>Floating draggable Rusty Droid pill (Control Center, F1–F12 toggle, Quick Layout Edit)</li>
 *   <li>Floating draggable F1–F12 function keys + F3 combo quick bar</li>
 *   <li>16-bit Rusted Metal Control Center (Button Look, Tint, Scale, Scheme, Toggles, Custom Buttons, Quick Tools)</li>
 *   <li>Full-screen live drag-and-drop Touch Layout Editor with per-button Size, Opacity, Hide/Show, and Create Button</li>
 * </ul>
 */
final class RustyOverlay extends FrameLayout {
    interface Host {
        void onTouchConfigSaved(TouchConfig config);
        void onSendKey(String token, boolean down);
        void onSendF3Combo(char ch);
        void onToggleKeyboard();
        void onReturnToLauncher();
    }

    // 16-bit Rusted Metal palette
    private static final int COL_BG_DARK = 0xEE181412;
    private static final int COL_CARD = 0xEB26201C;
    private static final int COL_CARD_HI = 0xF2332B25;
    private static final int COL_BORDER = 0xFF0A0807;
    private static final int COL_ACCENT = 0xFFC2541A;
    private static final int COL_ACCENT_HI = 0xFFE67E45;
    private static final int COL_RESTFUL = 0xFF2B6F6C;
    private static final int COL_GREEN = 0xFF3C8527;
    private static final int COL_DANGER = 0xFFB8382C;
    private static final int COL_INK = 0xFFF7EFE8;
    private static final int COL_INK_SOFT = 0xFFCCB8A8;

    private static final int DRAG_PILL = 0;
    private static final int DRAG_FBAR = 1;
    private static final int DRAG_RESTFUL = 2;

    private final GameActivity activity;
    private final String instanceFolder;
    private final Host host;
    private final float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TouchConfig config;

    // Floating external pill
    private LinearLayout pillContainer;
    private TextView restfulPillBtn;
    private TextView fBarPillBtn;
    private final Runnable dimPillTask = () -> {
        if (pillContainer != null && config.pillAutoDim && !isModalOpen()) {
            pillContainer.animate().alpha(0.42f).setDuration(300).start();
        }
    };

    // Floating Restful Mod quick bar (J, H, G, F7, M, C, N)
    private LinearLayout restfulBarContainer;
    private LinearLayout restfulBarKeysWrap;
    private TextView restfulZoomBtn;
    private boolean zoomLatched = false;

    // Floating F1-F12 bar
    private LinearLayout fBarContainer;
    private LinearLayout fBarKeysWrap;
    private LinearLayout fBarCombosRow;
    private boolean fBarCombosOpen = false;
    private float fBarX = 0.5f;
    private float fBarY = 0.12f;

    // Control Center modal
    private FrameLayout menuScrim;
    private LinearLayout menuContentHost;
    private TextView[] tabButtons;
    private int activeTab = 0;

    // Live Layout Editor
    private FrameLayout editorContainer;
    private LayoutEditorView editorView;
    private LinearLayout editorInspector;
    private TextView editorTitle;
    private TextView editorSnapBtn;

    RustyOverlay(GameActivity activity, String instanceFolder, Host host) {
        super(activity);
        this.activity = activity;
        this.instanceFolder = instanceFolder;
        this.host = host;
        this.dp = activity.getResources().getDisplayMetrics().density;
        this.config = TouchConfig.load(activity, instanceFolder);

        setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildFloatingPill();
        buildRestfulBar();
        buildFBar();
        if (config.restfulBarVisible) {
            restfulBarContainer.setVisibility(View.VISIBLE);
        }
        if (config.fBarVisible) {
            fBarContainer.setVisibility(View.VISIBLE);
        }
        updateRestfulPillVisual();
        updateFBarPillVisual();
        post(this::repositionFloatingViews);
        schedulePillDim();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseZoomLatch();
        super.onDetachedFromWindow();
    }

    boolean isModalOpen() {
        return (menuScrim != null && menuScrim.getVisibility() == View.VISIBLE)
                || (editorContainer != null && editorContainer.getVisibility() == View.VISIBLE);
    }

    boolean handleBackPressed() {
        if (editorContainer != null && editorContainer.getVisibility() == View.VISIBLE) {
            closeLayoutEditor(false);
            return true;
        }
        if (menuScrim != null && menuScrim.getVisibility() == View.VISIBLE) {
            closeMenu();
            return true;
        }
        return false;
    }

    void onViewportChanged() {
        post(() -> {
            rebuildRestfulBarKeys();
            rebuildFBarKeys();
            repositionFloatingViews();
            if (editorView != null) {
                editorView.invalidate();
            }
        });
    }

    void openMenu() {
        wakePill();
        releaseZoomLatch();
        if (editorContainer != null && editorContainer.getVisibility() == View.VISIBLE) {
            closeLayoutEditor(false);
        }
        if (menuScrim == null) {
            buildMenuModal();
        }
        config = TouchConfig.load(activity, instanceFolder);
        renderMenuTab();
        menuScrim.setVisibility(View.VISIBLE);
        menuScrim.setAlpha(0f);
        menuScrim.animate().alpha(1f).setDuration(140).start();
    }

    void closeMenu() {
        if (menuScrim != null) {
            menuScrim.setVisibility(View.GONE);
        }
        schedulePillDim();
    }

    void toggleRestfulBar() {
        wakePill();
        boolean show = restfulBarContainer.getVisibility() != View.VISIBLE;
        if (!show) {
            releaseZoomLatch();
        }
        config.restfulBarVisible = show;
        restfulBarContainer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            rebuildRestfulBarKeys();
            post(this::repositionFloatingViews);
        }
        updateRestfulPillVisual();
        persistQuietly();
        schedulePillDim();
    }

    private void toggleZoomLatch() {
        zoomLatched = !zoomLatched;
        host.onSendKey("key.keyboard.c", zoomLatched);
        updateZoomButtonVisual();
    }

    private void releaseZoomLatch() {
        if (zoomLatched) {
            zoomLatched = false;
            host.onSendKey("key.keyboard.c", false);
            updateZoomButtonVisual();
        }
    }

    private void updateZoomButtonVisual() {
        if (restfulZoomBtn == null) return;
        restfulZoomBtn.setText(zoomLatched ? "Zoom ON" : "Zoom C");
        restfulZoomBtn.setBackground(pixelBox(zoomLatched ? COL_GREEN : COL_CARD_HI, COL_BORDER, 2));
        restfulZoomBtn.setTextColor(Color.WHITE);
    }

    void toggleFBar() {
        wakePill();
        boolean show = fBarContainer.getVisibility() != View.VISIBLE;
        config.fBarVisible = show;
        fBarContainer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            rebuildFBarKeys();
            post(this::repositionFloatingViews);
        }
        updateFBarPillVisual();
        persistQuietly();
        schedulePillDim();
    }

    // -------------------------------------------------------------------------
    // Floating External Rusty Droid Pill (Draggable, Edge-Safe, Auto-Dimming)
    // -------------------------------------------------------------------------

    private void buildFloatingPill() {
        pillContainer = new LinearLayout(activity);
        pillContainer.setOrientation(LinearLayout.HORIZONTAL);
        pillContainer.setGravity(Gravity.CENTER_VERTICAL);
        pillContainer.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 2));
        pillContainer.setPadding(dp(4), dp(3), dp(4), dp(3));

        // Drag handle grip
        TextView grip = makeLabel("::", 12, COL_INK_SOFT, true);
        grip.setPadding(dp(5), dp(4), dp(5), dp(4));
        attachDrag(grip, pillContainer, DRAG_PILL);
        pillContainer.addView(grip);

        // Main Rusty Droid button
        TextView rdBtn = makeChip("RD", COL_ACCENT, COL_INK, 12);
        rdBtn.setOnClickListener(v -> {
            if (menuScrim != null && menuScrim.getVisibility() == View.VISIBLE) {
                closeMenu();
            } else {
                openMenu();
            }
        });
        attachDragOrClick(rdBtn, pillContainer, DRAG_PILL, rdBtn::performClick);
        pillContainer.addView(rdBtn, marginRight(dp(4)));

        // Dedicated Restful Mod quick bar toggle button
        restfulPillBtn = makeChip("Restful", COL_CARD_HI, COL_INK, 11);
        restfulPillBtn.setOnClickListener(v -> toggleRestfulBar());
        attachDragOrClick(restfulPillBtn, pillContainer, DRAG_PILL, restfulPillBtn::performClick);
        pillContainer.addView(restfulPillBtn, marginRight(dp(4)));

        // Dedicated F1-F12 bar toggle button
        fBarPillBtn = makeChip("F1-12", COL_CARD_HI, COL_INK, 11);
        fBarPillBtn.setOnClickListener(v -> toggleFBar());
        attachDragOrClick(fBarPillBtn, pillContainer, DRAG_PILL, fBarPillBtn::performClick);
        pillContainer.addView(fBarPillBtn, marginRight(dp(4)));

        // Quick Layout Editor button
        TextView editBtn = makeChip("Edit", COL_CARD_HI, COL_INK_SOFT, 11);
        editBtn.setOnClickListener(v -> openLayoutEditor());
        attachDragOrClick(editBtn, pillContainer, DRAG_PILL, editBtn::performClick);
        pillContainer.addView(editBtn);

        updateRestfulPillVisual();
        updateFBarPillVisual();

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(pillContainer, lp);
    }

    private void updateRestfulPillVisual() {
        if (restfulPillBtn == null) return;
        boolean on = restfulBarContainer != null && restfulBarContainer.getVisibility() == View.VISIBLE;
        restfulPillBtn.setBackground(pixelBox(on ? COL_RESTFUL : COL_CARD_HI, COL_BORDER, 2));
        restfulPillBtn.setTextColor(on ? Color.WHITE : COL_INK);
    }

    private void updateFBarPillVisual() {
        if (fBarPillBtn == null) return;
        boolean on = fBarContainer != null && fBarContainer.getVisibility() == View.VISIBLE;
        fBarPillBtn.setBackground(pixelBox(on ? COL_GREEN : COL_CARD_HI, COL_BORDER, 2));
        fBarPillBtn.setTextColor(on ? Color.WHITE : COL_INK);
    }

    private void wakePill() {
        handler.removeCallbacks(dimPillTask);
        if (pillContainer != null) {
            pillContainer.animate().cancel();
            pillContainer.setAlpha(1f);
        }
    }

    private void schedulePillDim() {
        handler.removeCallbacks(dimPillTask);
        if (config.pillAutoDim && !isModalOpen()) {
            handler.postDelayed(dimPillTask, 3200);
        }
    }

    // -------------------------------------------------------------------------
    // Floating Draggable Restful Mod Quick Bar (J, H, G, F7, M, C, N)
    // -------------------------------------------------------------------------

    private void buildRestfulBar() {
        restfulBarContainer = new LinearLayout(activity);
        restfulBarContainer.setOrientation(LinearLayout.VERTICAL);
        restfulBarContainer.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 2));
        restfulBarContainer.setPadding(dp(6), dp(5), dp(6), dp(5));
        restfulBarContainer.setVisibility(View.GONE);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = makeLabel(":: RESTFUL", 11, COL_ACCENT_HI, true);
        handle.setPadding(dp(4), dp(2), dp(8), dp(2));
        attachDrag(handle, restfulBarContainer, DRAG_RESTFUL);
        header.addView(handle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = makeChip("X", COL_DANGER, Color.WHITE, 10);
        closeBtn.setOnClickListener(v -> toggleRestfulBar());
        header.addView(closeBtn);

        restfulBarContainer.addView(header, marginBottom(dp(5)));

        restfulBarKeysWrap = new LinearLayout(activity);
        restfulBarKeysWrap.setOrientation(LinearLayout.VERTICAL);
        restfulBarContainer.addView(restfulBarKeysWrap);

        rebuildRestfulBarKeys();

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(restfulBarContainer, lp);
    }

    private void rebuildRestfulBarKeys() {
        if (restfulBarKeysWrap == null) return;
        restfulBarKeysWrap.removeAllViews();
        restfulZoomBtn = null;
        int widthPx = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        // Portrait cover screen -> 2 compact rows (4 + 3); unfolded Z Fold 8 / landscape -> 1 row of 7.
        int cols = (widthPx / dp) < 560 ? 4 : 7;
        String[][] buttons = {
            {"Menu J", "key.keyboard.j"},
            {"Waypoints H", "key.keyboard.h"},
            {"Coords G", "key.keyboard.g"},
            {"Lights F7", "key.keyboard.f7"},
            {"Map M", "key.keyboard.m"},
            {"Zoom C", "key.keyboard.c"},
            {"Noclip N", "key.keyboard.n"}
        };
        LinearLayout row = null;
        for (int i = 0; i < buttons.length; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                restfulBarKeysWrap.addView(row, i > 0 ? marginTop(dp(4)) : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            String label = buttons[i][0];
            String token = buttons[i][1];
            int bg = i == 0 ? COL_ACCENT : COL_CARD_HI;
            TextView keyBtn = makeKeyButton(label, bg);
            keyBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
            if ("key.keyboard.c".equals(token)) {
                // Restful Zoom checks host.is_down(ZOOM): toggle-hold so players can aim with their thumb while zoomed.
                restfulZoomBtn = keyBtn;
                updateZoomButtonVisual();
                keyBtn.setOnClickListener(v -> toggleZoomLatch());
            } else {
                attachKeyHold(keyBtn, token);
            }
            boolean lastInRow = (i % cols == cols - 1) || (i == buttons.length - 1);
            row.addView(keyBtn, lastInRow ? new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) : marginRight(dp(4)));
        }
    }

    // -------------------------------------------------------------------------
    // Floating Draggable F1–F12 Function Keys + F3 Combos Bar
    // -------------------------------------------------------------------------

    private void buildFBar() {
        fBarContainer = new LinearLayout(activity);
        fBarContainer.setOrientation(LinearLayout.VERTICAL);
        fBarContainer.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 2));
        fBarContainer.setPadding(dp(6), dp(5), dp(6), dp(5));
        fBarContainer.setVisibility(View.GONE);

        // Header bar: drag handle, title, Combos toggle, Close
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView handle = makeLabel(":: F1-F12", 11, COL_ACCENT_HI, true);
        handle.setPadding(dp(4), dp(2), dp(8), dp(2));
        attachDrag(handle, fBarContainer, DRAG_FBAR);
        header.addView(handle);

        TextView combosToggle = makeChip("F3 Combos", COL_CARD_HI, COL_INK_SOFT, 10);
        combosToggle.setOnClickListener(v -> {
            fBarCombosOpen = !fBarCombosOpen;
            fBarCombosRow.setVisibility(fBarCombosOpen ? View.VISIBLE : View.GONE);
            combosToggle.setBackground(pixelBox(fBarCombosOpen ? COL_ACCENT : COL_CARD_HI, COL_BORDER, 2));
            combosToggle.setTextColor(fBarCombosOpen ? Color.WHITE : COL_INK_SOFT);
            post(this::repositionFloatingViews);
        });
        header.addView(combosToggle, marginRight(dp(6)));

        TextView kbBtn = makeChip("KB", COL_CARD_HI, COL_INK, 10);
        kbBtn.setOnClickListener(v -> host.onToggleKeyboard());
        header.addView(kbBtn, marginRight(dp(6)));

        TextView closeBtn = makeChip("X", COL_DANGER, Color.WHITE, 10);
        closeBtn.setOnClickListener(v -> toggleFBar());
        header.addView(closeBtn);

        fBarContainer.addView(header, marginBottom(dp(5)));

        fBarKeysWrap = new LinearLayout(activity);
        fBarKeysWrap.setOrientation(LinearLayout.VERTICAL);
        fBarContainer.addView(fBarKeysWrap);

        fBarCombosRow = new LinearLayout(activity);
        fBarCombosRow.setOrientation(LinearLayout.VERTICAL);
        fBarCombosRow.setVisibility(View.GONE);
        fBarCombosRow.setPadding(0, dp(5), 0, 0);
        buildFBarCombos();
        fBarContainer.addView(fBarCombosRow);

        rebuildFBarKeys();

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(fBarContainer, lp);
    }

    private void rebuildFBarKeys() {
        if (fBarKeysWrap == null) return;
        fBarKeysWrap.removeAllViews();
        int widthPx = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        // Portrait cover screen -> 2 crisp rows of 6; landscape / unfolded Z Fold 8 -> 1 row of 12.
        int cols = (widthPx / dp) < 560 ? 6 : 12;
        LinearLayout row = null;
        for (int i = 1; i <= 12; i++) {
            if ((i - 1) % cols == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                fBarKeysWrap.addView(row, i > 1 ? marginTop(dp(4)) : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            final String token = "key.keyboard.f" + i;
            TextView keyBtn = makeKeyButton("F" + i, i == 3 ? COL_ACCENT : COL_CARD_HI);
            attachKeyHold(keyBtn, token);
            row.addView(keyBtn, marginRight(dp(3)));
        }
    }

    private void buildFBarCombos() {
        fBarCombosRow.removeAllViews();
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        String[][] f3Combos = {
            {"F3+G", "g"}, {"F3+B", "b"}, {"F3+H", "h"},
            {"F3+A", "a"}, {"F3+N", "n"}, {"F3+D", "d"}
        };
        for (String[] pair : f3Combos) {
            final char ch = pair[1].charAt(0);
            TextView b = makeChip(pair[0], COL_CARD_HI, COL_ACCENT_HI, 10);
            b.setOnClickListener(v -> host.onSendF3Combo(ch));
            row1.addView(b, marginRight(dp(3)));
        }
        fBarCombosRow.addView(row1, marginBottom(dp(4)));

        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        String[][] quickKeys = {
            {"Tab", "key.keyboard.tab"},
            {"Q Drop", "action:key.drop"},
            {"Shift", "key.keyboard.left.shift"},
            {"Ctrl", "key.keyboard.left.control"},
            {"Esc", "key.keyboard.escape"}
        };
        for (String[] pair : quickKeys) {
            TextView b = makeChip(pair[0], COL_CARD_HI, COL_INK, 10);
            attachKeyHold(b, pair[1]);
            row2.addView(b, marginRight(dp(3)));
        }
        fBarCombosRow.addView(row2);
    }

    private void attachKeyHold(TextView view, String token) {
        view.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.setAlpha(0.65f);
                host.onSendKey(token, true);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.setAlpha(1f);
                host.onSendKey(token, false);
                return true;
            }
            return true;
        });
    }

    private void repositionFloatingViews() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (pillContainer != null) {
            int pw = pillContainer.getWidth();
            int ph = pillContainer.getHeight();
            float px = Math.max(dp(4), Math.min(w - pw - dp(4), config.pillX * w));
            float py = Math.max(dp(4), Math.min(h - ph - dp(4), config.pillY * h));
            pillContainer.setX(px);
            pillContainer.setY(py);
        }
        if (restfulBarContainer != null && restfulBarContainer.getVisibility() == View.VISIBLE) {
            int rw = restfulBarContainer.getWidth();
            int rh = restfulBarContainer.getHeight();
            float rx = Math.max(dp(4), Math.min(w - rw - dp(4), config.restfulBarX * w - rw * 0.5f));
            float ry = Math.max(dp(4), Math.min(h - rh - dp(4), config.restfulBarY * h));
            restfulBarContainer.setX(rx);
            restfulBarContainer.setY(ry);
        }
        if (fBarContainer != null && fBarContainer.getVisibility() == View.VISIBLE) {
            int fw = fBarContainer.getWidth();
            int fh = fBarContainer.getHeight();
            float fx = Math.max(dp(4), Math.min(w - fw - dp(4), fBarX * w - fw * 0.5f));
            float fy = Math.max(dp(4), Math.min(h - fh - dp(4), fBarY * h));
            fBarContainer.setX(fx);
            fBarContainer.setY(fy);
        }
    }

    // -------------------------------------------------------------------------
    // Rusty Droid Control Center (16-Bit Modal with 3 Clean Tabs)
    // -------------------------------------------------------------------------

    private void buildMenuModal() {
        menuScrim = new FrameLayout(activity);
        menuScrim.setBackgroundColor(0xA80B0807);
        menuScrim.setClickable(true);
        menuScrim.setVisibility(View.GONE);
        menuScrim.setOnClickListener(v -> closeMenu());

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 3));
        panel.setPadding(dp(12), dp(10), dp(12), dp(10));
        panel.setClickable(true);

        // Header
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = makeLabel("RUSTY DROID CONTROLS", 15, COL_ACCENT_HI, true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(title, titleLp);

        TextView close = makeChip("Close", COL_CARD_HI, COL_INK, 12);
        close.setOnClickListener(v -> closeMenu());
        head.addView(close);
        panel.addView(head, marginBottom(dp(8)));

        // Tabs row
        LinearLayout tabsRow = new LinearLayout(activity);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] names = {"Controls & Look", "Buttons & Custom", "Quick Tools"};
        tabButtons = new TextView[names.length];
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView tb = makeChip(names[i], COL_CARD, COL_INK_SOFT, 11);
            tb.setGravity(Gravity.CENTER);
            tb.setOnClickListener(v -> {
                activeTab = idx;
                renderMenuTab();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i + 1 < names.length) tlp.rightMargin = dp(6);
            tabsRow.addView(tb, tlp);
            tabButtons[i] = tb;
        }
        panel.addView(tabsRow, marginBottom(dp(8)));

        ScrollView scroll = new ScrollView(activity);
        menuContentHost = new LinearLayout(activity);
        menuContentHost.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(menuContentHost, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        panel.addView(scroll, slp);

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int panelW = Math.min(dp(560), (int) (screenW * 0.92f));
        int panelH = Math.min(dp(540), (int) (screenH * 0.88f));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(panelW, panelH, Gravity.CENTER);
        menuScrim.addView(panel, plp);
        addView(menuScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void renderMenuTab() {
        for (int i = 0; i < tabButtons.length; i++) {
            boolean on = (i == activeTab);
            tabButtons[i].setBackground(pixelBox(on ? COL_ACCENT : COL_CARD, COL_BORDER, 2));
            tabButtons[i].setTextColor(on ? Color.WHITE : COL_INK_SOFT);
        }
        menuContentHost.removeAllViews();
        if (activeTab == 0) {
            renderControlsAndLookTab();
        } else if (activeTab == 1) {
            renderButtonsAndCustomTab();
        } else {
            renderQuickToolsTab();
        }
    }

    private void renderControlsAndLookTab() {
        // Primary action: Live Layout Editor
        TextView editLayoutBtn = makePrimaryButton("EDIT BUTTON LAYOUT (DRAG, RESIZE, HIDE, CREATE)");
        editLayoutBtn.setOnClickListener(v -> openLayoutEditor());
        menuContentHost.addView(editLayoutBtn, marginBottom(dp(10)));

        // Button Look / Style selector
        menuContentHost.addView(makeSectionHeader("BUTTON LOOK & STYLE"));
        menuContentHost.addView(makeChoiceWrap(TouchConfig.STYLE_LABELS, config.styleIndex(), idx -> {
            config.buttonStyle = TouchConfig.STYLE_IDS[idx];
            saveAndApplyLive();
            renderMenuTab();
        }), marginBottom(dp(8)));

        // Button Color Tint swatches
        menuContentHost.addView(makeSectionHeader("BUTTON COLOR TINT"));
        LinearLayout swatches = new LinearLayout(activity);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TouchConfig.TINT_VALUES.length; i++) {
            final int tint = TouchConfig.TINT_VALUES[i];
            boolean chosen = (config.buttonTint & 0xFFFFFF) == tint;
            TextView sw = makeChip(TouchConfig.TINT_NAMES[i],
                    chosen ? (0xFF000000 | tint) : COL_CARD,
                    chosen ? (tint == 0xFFFFFF || tint == 0xF5C84C || tint == 0x4CE4F2 ? Color.BLACK : Color.WHITE) : (0xFF000000 | tint),
                    10);
            sw.setOnClickListener(v -> {
                config.buttonTint = tint;
                saveAndApplyLive();
                renderMenuTab();
            });
            swatches.addView(sw, marginRight(dp(5)));
        }
        HorizontalScrollView swScroll = new HorizontalScrollView(activity);
        swScroll.setHorizontalScrollBarEnabled(false);
        swScroll.addView(swatches);
        menuContentHost.addView(swScroll, marginBottom(dp(10)));

        // Control Scheme
        menuContentHost.addView(makeSectionHeader("CONTROL SCHEME"));
        String[] schemes = {
            "Joystick + Crosshair", "Joystick + Tap World", "D-Pad + Tap World", "D-Pad + Crosshair"
        };
        menuContentHost.addView(makeChoiceWrap(schemes, config.schemeIndex(), idx -> {
            config.setSchemeIndex(idx);
            saveAndApplyLive();
            renderMenuTab();
        }), marginBottom(dp(10)));

        // Size & Sensitivity Sliders
        menuContentHost.addView(makeSectionHeader("SIZE & SENSITIVITY"));
        menuContentHost.addView(makeSliderRow("Global Button Scale", config.buttonScale, 0.5f, 2.0f, true, v -> {
            config.buttonScale = v;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeSliderRow("Camera Sensitivity", config.sensitivity, 0.25f, 3.0f, false, v -> {
            config.sensitivity = v;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeSliderRow("Horizontal Sensitivity", config.sensitivityHorizontal, 0.25f, 3.0f, false, v -> {
            config.sensitivityHorizontal = v;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeSliderRow("Vertical Sensitivity", config.sensitivityVertical, 0.25f, 3.0f, false, v -> {
            config.sensitivityVertical = v;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeSliderRow("Gyro Aim Speed", config.gyroSpeed, 0.25f, 3.0f, false, v -> {
            config.gyroSpeed = v;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeSliderRow("Touch Marker Size", config.circleSize, 16f, 64f, false, v -> {
            config.circleSize = v;
            saveAndApplyLive();
        }));

        // Gameplay & Overlay Toggles
        menuContentHost.addView(makeSectionHeader("TOGGLES & BEHAVIOR"));
        menuContentHost.addView(makeToggleRow("Show F1–F12 Quick Keys Bar",
                fBarContainer.getVisibility() == View.VISIBLE, checked -> {
                    config.fBarVisible = checked;
                    fBarContainer.setVisibility(checked ? View.VISIBLE : View.GONE);
                    if (checked) {
                        rebuildFBarKeys();
                        post(this::repositionFloatingViews);
                    }
                    updateFBarPillVisual();
                    saveAndApplyLive();
                }));
        menuContentHost.addView(makeToggleRow("Hide All Touch Controls", config.controlsHidden, checked -> {
            config.controlsHidden = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Left-Handed Layout (Mirror)", config.leftHanded, checked -> {
            config.leftHanded = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Gyroscope Camera Aiming", config.gyro, checked -> {
            config.gyro = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Dynamic Floating Joystick", config.dynamicJoystick, checked -> {
            config.dynamicJoystick = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Sprint Button", config.sprintButton, checked -> {
            config.sprintButton = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Sprint Toggle (Tap vs Hold)", config.sprintToggle, checked -> {
            config.sprintToggle = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Sprint by Pushing Joystick Rim", config.sprintWithJoystick, checked -> {
            config.sprintWithJoystick = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Crosshair World Tap Gestures", config.crosshairGestures, checked -> {
            config.crosshairGestures = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Drag Attack Button to Look", config.attackButtonLook, checked -> {
            config.attackButtonLook = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Swap Jump & Sneak (D-Pad)", config.swapJumpSneak, checked -> {
            config.swapJumpSneak = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Swap Offhand Button", config.offhandButton, checked -> {
            config.offhandButton = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Auto Raise Shield Button", config.shieldButton, checked -> {
            config.shieldButton = checked;
            saveAndApplyLive();
        }));
        menuContentHost.addView(makeToggleRow("Auto-Dim Floating RD Pill", config.pillAutoDim, checked -> {
            config.pillAutoDim = checked;
            saveAndApplyLive();
        }));
    }

    private void renderButtonsAndCustomTab() {
        TextView addBtn = makePrimaryButton("+ CREATE CUSTOM BUTTON");
        addBtn.setOnClickListener(v -> showCustomButtonDialog(-1));
        menuContentHost.addView(addBtn, marginBottom(dp(10)));

        // Custom buttons section
        menuContentHost.addView(makeSectionHeader("YOUR CUSTOM BUTTONS (" + config.customButtons.size() + "/32)"));
        if (config.customButtons.isEmpty()) {
            TextView empty = makeLabel(
                    "No custom buttons yet. Tap '+ CREATE CUSTOM BUTTON' to map any key (F1–F12, Drop, Tab, Zoom, Mod keys) onto your screen.",
                    12, COL_INK_SOFT, false);
            empty.setPadding(dp(4), dp(4), dp(4), dp(10));
            menuContentHost.addView(empty);
        } else {
            for (int i = 0; i < config.customButtons.size(); i++) {
                final int idx = i;
                TouchConfig.CustomButton b = config.customButtons.get(i);
                LinearLayout row = makeCardRow();
                LinearLayout info = new LinearLayout(activity);
                info.setOrientation(LinearLayout.VERTICAL);
                info.addView(makeLabel(b.displayLabel(), 13, COL_INK, true));
                info.addView(makeLabel(b.key, 10, COL_INK_SOFT, false));
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView edit = makeChip("Edit", COL_CARD_HI, COL_INK, 11);
                edit.setOnClickListener(v -> showCustomButtonDialog(idx));
                row.addView(edit, marginRight(dp(5)));

                TextView move = makeChip("Place", COL_ACCENT, Color.WHITE, 11);
                move.setOnClickListener(v -> {
                    openLayoutEditor();
                    if (editorView != null) {
                        editorView.select(true, idx);
                    }
                });
                row.addView(move, marginRight(dp(5)));

                TextView del = makeChip("Del", COL_DANGER, Color.WHITE, 11);
                del.setOnClickListener(v -> {
                    config.customButtons.remove(idx);
                    saveAndApplyLive();
                    renderMenuTab();
                });
                row.addView(del);
                menuContentHost.addView(row, marginBottom(dp(5)));
            }
        }

        // Built-in buttons visibility (Scheme / Show / Hide)
        menuContentHost.addView(makeSectionHeader("SHOW / HIDE BUILT-IN BUTTONS"));
        for (int c = 0; c < TouchConfig.CONTROLS; c++) {
            final int ctrl = c;
            LinearLayout row = makeCardRow();
            row.addView(makeLabel(TouchConfig.CONTROL_NAMES[c], 12, COL_INK, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            String[] visLabels = {"Auto", "Show", "Hide"};
            for (int vMode = 0; vMode < 3; vMode++) {
                final int mode = vMode;
                boolean active = config.buttonVisibility[c] == mode;
                int bg = !active ? COL_CARD_HI : (mode == TouchConfig.VIS_HIDDEN ? COL_DANGER
                        : (mode == TouchConfig.VIS_SHOWN ? COL_GREEN : COL_ACCENT));
                TextView pill = makeChip(visLabels[mode], bg, active ? Color.WHITE : COL_INK_SOFT, 10);
                pill.setOnClickListener(v -> {
                    config.buttonVisibility[ctrl] = mode;
                    saveAndApplyLive();
                    renderMenuTab();
                });
                row.addView(pill, mode < 2 ? marginRight(dp(4)) : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            menuContentHost.addView(row, marginBottom(dp(4)));
        }
    }

    private void renderQuickToolsTab() {
        menuContentHost.addView(makeSectionHeader("RESTFUL MOD (BUNDLED)"));
        addQuickAction("Toggle Floating Restful Bar (J / H / G / F7 / M / C / N)", () -> {
            toggleRestfulBar();
            closeMenu();
        });
        addQuickAction("Open Restful Menu (J)", () -> {
            closeMenu();
            tapKey("key.keyboard.j");
        });
        addQuickAction("Open Waypoints (H)", () -> {
            closeMenu();
            tapKey("key.keyboard.h");
        });
        addQuickAction("Share Coords to Chat (G)", () -> {
            closeMenu();
            tapKey("key.keyboard.g");
        });
        addQuickAction("Toggle Spawn Light Overlay (F7)", () -> {
            closeMenu();
            tapKey("key.keyboard.f7");
        });
        addQuickAction("Toggle Minimap (M)", () -> {
            closeMenu();
            tapKey("key.keyboard.m");
        });
        addQuickAction(zoomLatched ? "Release Zoom (C)" : "Toggle Zoom (C)", () -> {
            closeMenu();
            toggleZoomLatch();
        });
        addQuickAction("Toggle Noclip (N)", () -> {
            closeMenu();
            tapKey("key.keyboard.n");
        });

        menuContentHost.addView(makeSectionHeader("IN-GAME QUICK ACTIONS"));
        addQuickAction("Toggle F1–F12 Function Keys Bar", () -> {
            toggleFBar();
            closeMenu();
        });
        addQuickAction("Open Android Soft Keyboard", () -> {
            closeMenu();
            host.onToggleKeyboard();
        });
        addQuickAction("Toggle HUD (F1)", () -> {
            closeMenu();
            tapKey("key.keyboard.f1");
        });
        addQuickAction("Take Screenshot (F2)", () -> {
            closeMenu();
            tapKey("key.keyboard.f2");
        });
        addQuickAction("Toggle Debug Overlay (F3)", () -> {
            closeMenu();
            tapKey("key.keyboard.f3");
        });
        addQuickAction("Switch Camera View (F5)", () -> {
            closeMenu();
            tapKey("key.keyboard.f5");
        });
        addQuickAction("Chunk Borders (F3 + G)", () -> {
            closeMenu();
            host.onSendF3Combo('g');
        });
        addQuickAction("Entity Hitboxes (F3 + B)", () -> {
            closeMenu();
            host.onSendF3Combo('b');
        });
        addQuickAction("Reload Chunks (F3 + A)", () -> {
            closeMenu();
            host.onSendF3Combo('a');
        });
        addQuickAction("Gamemode Switcher (F3 + N)", () -> {
            closeMenu();
            host.onSendF3Combo('n');
        });

        menuContentHost.addView(makeSectionHeader("MAINTENANCE & SESSION"));
        TextView resetBtn = makeChip("Reset Touch Layout to Defaults", COL_CARD_HI, COL_ACCENT_HI, 12);
        resetBtn.setGravity(Gravity.CENTER);
        resetBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        resetBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Reset Touch Layout?")
                .setMessage("Restore default positions, sizes, opacity, and visibility for built-in controls? Your custom buttons will be kept.")
                .setPositiveButton("Reset", (d, w) -> {
                    config.resetLayoutsOnly();
                    for (int i = 0; i < TouchConfig.CONTROLS; i++) {
                        config.buttonVisibility[i] = TouchConfig.VIS_SCHEME;
                    }
                    config.buttonScale = 1.0f;
                    config.controlsHidden = false;
                    saveAndApplyLive();
                    renderMenuTab();
                    Toast.makeText(activity, "Touch layout reset", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show());
        menuContentHost.addView(resetBtn, marginBottom(dp(8)));

        TextView exitBtn = makeChip("Return to Rusty Droid Craft Launcher", COL_DANGER, Color.WHITE, 12);
        exitBtn.setGravity(Gravity.CENTER);
        exitBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        exitBtn.setOnClickListener(v -> new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Return to Launcher?")
                .setMessage("Pause and save your world first if you are in singleplayer.")
                .setPositiveButton("Exit to Launcher", (d, w) -> host.onReturnToLauncher())
                .setNegativeButton("Stay in Game", null)
                .show());
        menuContentHost.addView(exitBtn);
    }

    private void addQuickAction(String title, Runnable action) {
        TextView btn = makeChip(title, COL_CARD, COL_INK, 12);
        btn.setPadding(dp(12), dp(10), dp(12), dp(10));
        btn.setOnClickListener(v -> action.run());
        menuContentHost.addView(btn, marginBottom(dp(5)));
    }

    private void tapKey(String token) {
        host.onSendKey(token, true);
        handler.postDelayed(() -> host.onSendKey(token, false), 65);
    }

    // -------------------------------------------------------------------------
    // Create / Edit Custom Button Dialog
    // -------------------------------------------------------------------------

    private void showCustomButtonDialog(int editIndex) {
        if (editIndex < 0 && config.customButtons.size() >= TouchConfig.MAX_CUSTOM) {
            Toast.makeText(activity, "Maximum 32 custom buttons reached", Toast.LENGTH_SHORT).show();
            return;
        }
        TouchConfig.CustomButton existing = editIndex >= 0 ? config.customButtons.get(editIndex) : null;

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(12), dp(18), dp(6));

        TextView keyHint = new TextView(activity);
        keyHint.setText("Key or Minecraft Action:");
        keyHint.setTextSize(13);
        body.addView(keyHint);

        Spinner keySpinner = new Spinner(activity);
        String[] presetLabels = new String[TouchConfig.PRESET_KEYS.length];
        int selectedIdx = 0;
        for (int i = 0; i < TouchConfig.PRESET_KEYS.length; i++) {
            presetLabels[i] = TouchConfig.PRESET_KEYS[i][0];
            if (existing != null && TouchConfig.PRESET_KEYS[i][1].equals(existing.key)) {
                selectedIdx = i;
            }
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                activity, android.R.layout.simple_spinner_dropdown_item, presetLabels);
        keySpinner.setAdapter(adapter);
        keySpinner.setSelection(selectedIdx);
        body.addView(keySpinner);

        TextView labelHint = new TextView(activity);
        labelHint.setText("Button Label (leave blank for default):");
        labelHint.setPadding(0, dp(10), 0, dp(2));
        labelHint.setTextSize(13);
        body.addView(labelHint);

        EditText labelInput = new EditText(activity);
        labelInput.setSingleLine(true);
        labelInput.setHint("e.g. Drop, Zoom, Map, F3");
        if (existing != null && existing.label != null) {
            labelInput.setText(existing.label);
        }
        body.addView(labelInput);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(existing == null ? "Create Custom Button" : "Edit Custom Button")
                .setView(body)
                .setPositiveButton(existing == null ? "Create" : "Save", (d, w) -> {
                    int pos = keySpinner.getSelectedItemPosition();
                    String keyToken = TouchConfig.PRESET_KEYS[pos][1];
                    String customLabel = labelInput.getText().toString().trim();
                    if (customLabel.isEmpty()) {
                        customLabel = TouchConfig.PRESET_KEYS[pos][2];
                    }
                    if (existing == null) {
                        TouchConfig.CustomButton created = new TouchConfig.CustomButton(
                                keyToken, customLabel, config.customButtons.size());
                        config.customButtons.add(created);
                        saveAndApplyLive();
                        if (editorContainer != null && editorContainer.getVisibility() == View.VISIBLE) {
                            editorView.select(true, config.customButtons.size() - 1);
                            refreshEditorInspector();
                        } else if (menuScrim != null && menuScrim.getVisibility() == View.VISIBLE) {
                            renderMenuTab();
                        }
                    } else {
                        existing.key = keyToken;
                        existing.label = customLabel;
                        saveAndApplyLive();
                        if (editorView != null) {
                            editorView.invalidate();
                            refreshEditorInspector();
                        }
                        if (menuScrim != null && menuScrim.getVisibility() == View.VISIBLE) {
                            renderMenuTab();
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // -------------------------------------------------------------------------
    // Full-Screen Live Interactive Layout Editor
    // -------------------------------------------------------------------------

    void openLayoutEditor() {
        closeMenu();
        wakePill();
        releaseZoomLatch();
        config = TouchConfig.load(activity, instanceFolder);
        if (editorContainer == null) {
            buildLayoutEditor();
        } else {
            // Rebind fresh TouchConfig instance to editor view.
            editorContainer.removeView(editorView);
            editorView = new LayoutEditorView(activity, config, new LayoutEditorView.Listener() {
                @Override
                public void onSelectionChanged(boolean isCustom, int index) {
                    refreshEditorInspector();
                }

                @Override
                public void onLayoutModified() {
                    positionEditorInspector();
                }
            });
            editorContainer.addView(editorView, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        pillContainer.setVisibility(View.GONE);
        restfulBarContainer.setVisibility(View.GONE);
        fBarContainer.setVisibility(View.GONE);
        editorContainer.setVisibility(View.VISIBLE);
        refreshEditorInspector();
    }

    private void closeLayoutEditor(boolean save) {
        if (save) {
            saveAndApplyLive();
            Toast.makeText(activity, "Touch layout applied!", Toast.LENGTH_SHORT).show();
        } else {
            config = TouchConfig.load(activity, instanceFolder);
        }
        if (editorContainer != null) {
            editorContainer.setVisibility(View.GONE);
        }
        pillContainer.setVisibility(View.VISIBLE);
        if (config.restfulBarVisible) {
            restfulBarContainer.setVisibility(View.VISIBLE);
        }
        if (config.fBarVisible) {
            fBarContainer.setVisibility(View.VISIBLE);
        }
        schedulePillDim();
    }

    private void buildLayoutEditor() {
        editorContainer = new FrameLayout(activity);
        editorContainer.setVisibility(View.GONE);

        editorView = new LayoutEditorView(activity, config, new LayoutEditorView.Listener() {
            @Override
            public void onSelectionChanged(boolean isCustom, int index) {
                refreshEditorInspector();
            }

            @Override
            public void onLayoutModified() {
                positionEditorInspector();
            }
        });
        editorContainer.addView(editorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top toolbar
        LinearLayout toolbar = new LinearLayout(activity);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 2));
        toolbar.setPadding(dp(8), dp(6), dp(8), dp(6));

        TextView addBtn = makeChip("+ New", COL_GREEN, Color.WHITE, 11);
        addBtn.setOnClickListener(v -> showCustomButtonDialog(-1));
        toolbar.addView(addBtn, marginRight(dp(5)));

        editorSnapBtn = makeChip("Snap: Off", COL_CARD_HI, COL_INK_SOFT, 11);
        editorSnapBtn.setOnClickListener(v -> {
            editorView.snapToGrid = !editorView.snapToGrid;
            editorSnapBtn.setText(editorView.snapToGrid ? "Snap: On" : "Snap: Off");
            editorSnapBtn.setBackground(pixelBox(editorView.snapToGrid ? COL_ACCENT : COL_CARD_HI, COL_BORDER, 2));
            editorSnapBtn.setTextColor(editorView.snapToGrid ? Color.WHITE : COL_INK_SOFT);
        });
        toolbar.addView(editorSnapBtn, marginRight(dp(5)));

        TextView resetBtn = makeChip("Reset", COL_CARD_HI, COL_INK_SOFT, 11);
        resetBtn.setOnClickListener(v -> {
            config.resetLayoutsOnly();
            editorView.invalidate();
            refreshEditorInspector();
        });
        toolbar.addView(resetBtn, marginRight(dp(5)));

        TextView cancelBtn = makeChip("Cancel", COL_CARD_HI, COL_INK, 11);
        cancelBtn.setOnClickListener(v -> closeLayoutEditor(false));
        toolbar.addView(cancelBtn, marginRight(dp(5)));

        TextView saveBtn = makeChip("Save & Apply", COL_ACCENT, Color.WHITE, 11);
        saveBtn.setOnClickListener(v -> closeLayoutEditor(true));
        toolbar.addView(saveBtn);

        HorizontalScrollView toolScroll = new HorizontalScrollView(activity);
        toolScroll.setHorizontalScrollBarEnabled(false);
        toolScroll.addView(toolbar);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tlp.topMargin = dp(8);
        editorContainer.addView(toolScroll, tlp);

        // Floating selected-button inspector
        editorInspector = new LinearLayout(activity);
        editorInspector.setOrientation(LinearLayout.VERTICAL);
        editorInspector.setBackground(pixelBox(COL_BG_DARK, COL_BORDER, 2));
        editorInspector.setPadding(dp(10), dp(8), dp(10), dp(8));

        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                Math.min(dp(460), (int) (getResources().getDisplayMetrics().widthPixels * 0.92f)),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        ilp.bottomMargin = dp(10);
        editorContainer.addView(editorInspector, ilp);

        addView(editorContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void positionEditorInspector() {
        if (editorInspector == null || editorView == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) editorInspector.getLayoutParams();
        boolean buttonLow = editorView.isSelectedInBottomHalf();
        int wantedGravity = (buttonLow ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
        if (lp.gravity != wantedGravity) {
            lp.gravity = wantedGravity;
            lp.topMargin = buttonLow ? dp(54) : 0;
            lp.bottomMargin = buttonLow ? 0 : dp(10);
            editorInspector.setLayoutParams(lp);
        }
    }

    private void refreshEditorInspector() {
        if (editorInspector == null || editorView == null) return;
        editorInspector.removeAllViews();
        TouchConfig.Placement p = editorView.selectedPlacement();
        if (p == null) {
            editorInspector.addView(makeLabel(
                    "Drag any button to move it. Tap a button to resize, change opacity, or hide it.",
                    11, COL_INK_SOFT, false));
            positionEditorInspector();
            return;
        }
        positionEditorInspector();

        // Title + visibility / custom actions row
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String name = editorView.selectedIsCustom
                ? "Custom: " + config.customButtons.get(editorView.selectedIndex).displayLabel()
                : TouchConfig.CONTROL_NAMES[editorView.selectedIndex];
        editorTitle = makeLabel(name, 12, COL_ACCENT_HI, true);
        top.addView(editorTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (editorView.selectedIsCustom) {
            final int cIdx = editorView.selectedIndex;
            TextView editKey = makeChip("Key/Label", COL_CARD_HI, COL_INK, 10);
            editKey.setOnClickListener(v -> showCustomButtonDialog(cIdx));
            top.addView(editKey, marginRight(dp(5)));

            TextView del = makeChip("Delete", COL_DANGER, Color.WHITE, 10);
            del.setOnClickListener(v -> {
                config.customButtons.remove(cIdx);
                editorView.select(false, -1);
            });
            top.addView(del);
        } else {
            final int ctrl = editorView.selectedIndex;
            String[] vis = {"Auto", "Show", "Hide"};
            for (int m = 0; m < 3; m++) {
                final int mode = m;
                boolean on = config.buttonVisibility[ctrl] == mode;
                int bg = !on ? COL_CARD_HI : (mode == TouchConfig.VIS_HIDDEN ? COL_DANGER
                        : (mode == TouchConfig.VIS_SHOWN ? COL_GREEN : COL_ACCENT));
                TextView btn = makeChip(vis[mode], bg, on ? Color.WHITE : COL_INK_SOFT, 10);
                btn.setOnClickListener(v -> {
                    config.buttonVisibility[ctrl] = mode;
                    editorView.invalidate();
                    refreshEditorInspector();
                });
                top.addView(btn, m < 2 ? marginRight(dp(4)) : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        editorInspector.addView(top, marginBottom(dp(6)));

        // Per-button Size & Opacity sliders
        editorInspector.addView(makeSliderRow("Size", p.size, 0.045f, 0.45f, true, v -> {
            p.size = v;
            p.sanitize();
            editorView.invalidate();
        }));
        editorInspector.addView(makeSliderRow("Opacity", p.opacity, 0.0f, 1.0f, true, v -> {
            p.opacity = v;
            p.sanitize();
            editorView.invalidate();
        }));
    }

    // -------------------------------------------------------------------------
    // Persistence & Live Engine Sync
    // -------------------------------------------------------------------------

    private void saveAndApplyLive() {
        config.save(activity, instanceFolder);
        host.onTouchConfigSaved(config);
    }

    private void persistQuietly() {
        config.save(activity, instanceFolder);
    }

    // -------------------------------------------------------------------------
    // Drag Helpers & 16-Bit UI Builders
    // -------------------------------------------------------------------------

    private void attachDrag(View handle, View target, int dragTarget) {
        final float[] start = new float[4];
        handle.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (dragTarget == DRAG_PILL) wakePill();
                start[0] = ev.getRawX();
                start[1] = ev.getRawY();
                start[2] = target.getX();
                start[3] = target.getY();
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                moveClamped(target, start[2] + (ev.getRawX() - start[0]),
                        start[3] + (ev.getRawY() - start[1]), dragTarget);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (dragTarget == DRAG_PILL || dragTarget == DRAG_RESTFUL) {
                    persistQuietly();
                }
                if (dragTarget == DRAG_PILL) {
                    schedulePillDim();
                }
                return true;
            }
            return false;
        });
    }

    private void attachDragOrClick(View view, View target, int dragTarget, Runnable onClick) {
        final float[] start = new float[4];
        final boolean[] moved = new boolean[1];
        final float slop = dp(8);
        view.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (dragTarget == DRAG_PILL) wakePill();
                start[0] = ev.getRawX();
                start[1] = ev.getRawY();
                start[2] = target.getX();
                start[3] = target.getY();
                moved[0] = false;
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - start[0];
                float dy = ev.getRawY() - start[1];
                if (!moved[0] && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                    moved[0] = true;
                }
                if (moved[0]) {
                    moveClamped(target, start[2] + dx, start[3] + dy, dragTarget);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (moved[0]) {
                    if (dragTarget == DRAG_PILL || dragTarget == DRAG_RESTFUL) persistQuietly();
                } else {
                    onClick.run();
                }
                if (dragTarget == DRAG_PILL) schedulePillDim();
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                if (dragTarget == DRAG_PILL) schedulePillDim();
                return true;
            }
            return false;
        });
    }

    private void moveClamped(View target, float nx, float ny, int dragTarget) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float clampedX = Math.max(dp(4), Math.min(w - target.getWidth() - dp(4), nx));
        float clampedY = Math.max(dp(4), Math.min(h - target.getHeight() - dp(4), ny));
        target.setX(clampedX);
        target.setY(clampedY);
        if (dragTarget == DRAG_PILL) {
            config.pillX = clampedX / w;
            config.pillY = clampedY / h;
        } else if (dragTarget == DRAG_RESTFUL) {
            config.restfulBarX = (clampedX + target.getWidth() * 0.5f) / w;
            config.restfulBarY = clampedY / h;
        } else {
            fBarX = (clampedX + target.getWidth() * 0.5f) / w;
            fBarY = clampedY / h;
        }
    }

    private interface FloatConsumer { void accept(float v); }
    private interface IntConsumer { void accept(int v); }
    private interface BoolConsumer { void accept(boolean v); }

    private View makeChoiceWrap(String[] labels, int selected, IntConsumer onPick) {
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                col.addView(row, i > 0 ? marginTop(dp(5)) : new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            final int idx = i;
            boolean on = (i == selected);
            TextView btn = makeChip(labels[i], on ? COL_ACCENT : COL_CARD, on ? Color.WHITE : COL_INK, 11);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(8), dp(8), dp(8), dp(8));
            btn.setOnClickListener(v -> onPick.accept(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 0 && i + 1 < labels.length) lp.rightMargin = dp(6);
            row.addView(btn, lp);
        }
        return col;
    }

    private View makeSliderRow(String label, float current, float min, float max, boolean asPercent, FloatConsumer onChange) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(pixelBox(COL_CARD, COL_BORDER, 2));
        box.setPadding(dp(10), dp(6), dp(10), dp(6));

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView nameView = makeLabel(label, 12, COL_INK, true);
        TextView valView = makeLabel(formatVal(current, asPercent), 11, COL_ACCENT_HI, true);
        head.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(valView);
        box.addView(head);

        SeekBar bar = new SeekBar(activity);
        bar.setMax(100);
        int init = Math.round(((current - min) / Math.max(0.0001f, max - min)) * 100f);
        bar.setProgress(Math.max(0, Math.min(100, init)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float val = min + (max - min) * (progress / 100f);
                valView.setText(formatVal(val, asPercent));
                if (fromUser) {
                    onChange.accept(val);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(bar);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(5);
        box.setLayoutParams(lp);
        return box;
    }

    private View makeToggleRow(String label, boolean initial, BoolConsumer onToggle) {
        LinearLayout row = makeCardRow();
        row.addView(makeLabel(label, 12, COL_INK, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(activity);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((btn, checked) -> onToggle.accept(checked));
        row.addView(sw);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout makeCardRow() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(pixelBox(COL_CARD, COL_BORDER, 2));
        row.setPadding(dp(10), dp(7), dp(10), dp(7));
        return row;
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = makeLabel(text, 11, COL_ACCENT_HI, true);
        tv.setPadding(dp(2), dp(6), dp(2), dp(4));
        return tv;
    }

    private TextView makePrimaryButton(String text) {
        TextView tv = makeChip(text, COL_ACCENT, Color.WHITE, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(11), dp(12), dp(11));
        return tv;
    }

    private TextView makeKeyButton(String label, int bg) {
        TextView tv = makeChip(label, bg, Color.WHITE, 11);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(36));
        tv.setPadding(dp(6), dp(7), dp(6), dp(7));
        return tv;
    }

    private TextView makeChip(String text, int bg, int fg, int sp) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setBackground(pixelBox(bg, COL_BORDER, 2));
        tv.setPadding(dp(8), dp(5), dp(8), dp(5));
        return tv;
    }

    private TextView makeLabel(String text, int sp, int fg, boolean bold) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL);
        return tv;
    }

    private GradientDrawable pixelBox(int fill, int stroke, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(2));
        d.setColor(fill);
        d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private static String formatVal(float val, boolean asPercent) {
        if (asPercent) {
            return Math.round(val * 100f) + "%";
        }
        return String.format(java.util.Locale.US, "%.2f", val);
    }

    private int dp(int v) {
        return Math.round(v * dp);
    }

    private static LinearLayout.LayoutParams marginRight(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = px;
        return lp;
    }

    private static LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private static LinearLayout.LayoutParams marginTop(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px;
        return lp;
    }
}
