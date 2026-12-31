package dev.horizon.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * Full-screen interactive drag-and-drop touch layout editor rendered directly over the live game.
 * Draws all 14 built-in controls plus custom buttons in their exact normalized coordinates,
 * mirrors properly for left-handed mode, previews the selected button style & tint, and notifies
 * {@link Listener} whenever a button is selected or moved.
 */
final class LayoutEditorView extends View {
    interface Listener {
        void onSelectionChanged(boolean isCustom, int index);
        void onLayoutModified();
    }

    private final TouchConfig config;
    private final Listener listener;

    private final Paint scrimPaint = new Paint();
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiddenBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bevelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    boolean snapToGrid = false;
    boolean selectedIsCustom = false;
    int selectedIndex = -1;

    private boolean dragging = false;
    private float dragOffsetX = 0f;
    private float dragOffsetY = 0f;

    LayoutEditorView(Context context, TouchConfig config, Listener listener) {
        super(context);
        this.config = config;
        this.listener = listener;

        float dp = context.getResources().getDisplayMetrics().density;
        scrimPaint.setColor(0x96100D0B);

        gridPaint.setColor(0x28FFFFFF);
        gridPaint.setStrokeWidth(Math.max(1f, dp * 0.75f));

        centerPaint.setColor(0x55E67E45);
        centerPaint.setStrokeWidth(Math.max(1f, dp));
        centerPaint.setPathEffect(new DashPathEffect(new float[] {6f * dp, 6f * dp}, 0f));

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1.5f, dp * 1.5f));

        hiddenBorderPaint.setStyle(Paint.Style.STROKE);
        hiddenBorderPaint.setStrokeWidth(Math.max(1.5f, dp * 1.5f));
        hiddenBorderPaint.setColor(0xAAFF7A7A);
        hiddenBorderPaint.setPathEffect(new DashPathEffect(new float[] {5f * dp, 4f * dp}, 0f));

        selectedPaint.setStyle(Paint.Style.STROKE);
        selectedPaint.setStrokeWidth(Math.max(2.5f, dp * 2.5f));
        selectedPaint.setColor(0xFFFF8833);

        textPaint.setColor(Color.WHITE);
        textPaint.setTypeface(Typeface.MONOSPACE);
        textPaint.setFakeBoldText(true);
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    void select(boolean isCustom, int index) {
        selectedIsCustom = isCustom;
        selectedIndex = index;
        invalidate();
        listener.onSelectionChanged(isCustom, index);
    }

    boolean isSelectedInBottomHalf() {
        TouchConfig.Placement p = selectedPlacement();
        return p != null && p.y > 0.52f;
    }

    TouchConfig.Placement selectedPlacement() {
        int m = config.modeIndex();
        if (selectedIndex < 0) return null;
        if (selectedIsCustom) {
            if (selectedIndex < config.customButtons.size()) {
                return config.customButtons.get(selectedIndex).layouts[m];
            }
            return null;
        }
        if (selectedIndex < TouchConfig.CONTROLS) {
            return config.layouts[m][config.slotFor(selectedIndex)];
        }
        return null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Subtle dark scrim so the live game remains visible underneath for exact alignment.
        canvas.drawRect(0f, 0f, w, h, scrimPaint);

        // Alignment grid (20 columns x 10 rows) + center crosshairs.
        for (int i = 1; i < 20; i++) {
            float x = w * (i / 20f);
            canvas.drawLine(x, 0f, x, h, gridPaint);
        }
        for (int j = 1; j < 10; j++) {
            float y = h * (j / 10f);
            canvas.drawLine(0f, y, w, y, gridPaint);
        }
        canvas.drawLine(w * 0.5f, 0f, w * 0.5f, h, centerPaint);
        canvas.drawLine(0f, h * 0.5f, w, h * 0.5f, centerPaint);

        int m = config.modeIndex();
        // Draw all 14 built-in controls (hidden ones appear dimly dashed so you can unhide them).
        for (int c = 0; c < TouchConfig.CONTROLS; c++) {
            TouchConfig.Placement p = config.layouts[m][config.slotFor(c)];
            boolean visible = config.isControlVisible(c);
            boolean selected = !selectedIsCustom && selectedIndex == c;
            drawControlItem(canvas, w, h, p, TouchConfig.CONTROL_SHORT[c],
                    c == 0 && !"dpad".equals(config.mode), visible, selected, false);
        }
        // Draw all custom buttons on top.
        for (int i = 0; i < config.customButtons.size(); i++) {
            TouchConfig.CustomButton b = config.customButtons.get(i);
            TouchConfig.Placement p = b.layouts[m];
            boolean selected = selectedIsCustom && selectedIndex == i;
            drawControlItem(canvas, w, h, p, b.displayLabel(),
                    false, p.opacity > 0.01f, selected, true);
        }
    }

    private void drawControlItem(
            Canvas canvas, int w, int h, TouchConfig.Placement p,
            String label, boolean isJoystick, boolean visible, boolean selected, boolean isCustom) {
        float cx = (config.leftHanded ? (1f - p.x) : p.x) * w;
        float cy = p.y * h;
        float scaledSize = Math.max(0.045f, Math.min(0.45f, p.size * config.buttonScale));
        float side = scaledSize * h;
        float half = side * 0.5f;
        rect.set(cx - half, cy - half, cx + half, cy + half);

        int tint = config.buttonTint & 0x00FFFFFF;
        int tr = (tint >> 16) & 0xFF;
        int tg = (tint >> 8) & 0xFF;
        int tb = tint & 0xFF;
        int alpha = visible ? Math.max(70, Math.round(p.opacity * 255f)) : 52;

        if (isJoystick || "circle".equals(config.buttonStyle)) {
            fillPaint.setColor(Color.argb(Math.max(40, alpha / 2), 20, 17, 15));
            canvas.drawCircle(cx, cy, half, fillPaint);
            borderPaint.setColor(Color.argb(alpha, tr, tg, tb));
            canvas.drawCircle(cx, cy, half, visible ? borderPaint : hiddenBorderPaint);
            if (isJoystick) {
                fillPaint.setColor(Color.argb(alpha, tr, tg, tb));
                canvas.drawCircle(cx, cy, half * 0.34f, fillPaint);
            }
        } else if ("rusty-pixel".equals(config.buttonStyle)) {
            fillPaint.setColor(Color.argb(Math.min(235, alpha + 35), 46, 38, 33));
            canvas.drawRect(rect, fillPaint);
            bevelPaint.setColor(Color.argb(alpha, tr, tg, tb));
            canvas.drawRect(rect.left + 3f, rect.top + 3f, rect.right - 3f, rect.top + 7f, bevelPaint);
            borderPaint.setColor(Color.argb(230, 12, 9, 7));
            canvas.drawRect(rect, visible ? borderPaint : hiddenBorderPaint);
        } else if ("glass".equals(config.buttonStyle)) {
            fillPaint.setColor(Color.argb(Math.max(55, alpha / 2 + 25), 26, 24, 34));
            canvas.drawRoundRect(rect, 6f, 6f, fillPaint);
            borderPaint.setColor(Color.argb(alpha, tr, tg, tb));
            canvas.drawRoundRect(rect, 6f, 6f, visible ? borderPaint : hiddenBorderPaint);
        } else if ("minimal".equals(config.buttonStyle)) {
            fillPaint.setColor(Color.argb(Math.max(45, alpha / 3), 0, 0, 0));
            canvas.drawRect(rect, fillPaint);
            borderPaint.setColor(Color.argb(alpha, tr, tg, tb));
            canvas.drawRect(rect, visible ? borderPaint : hiddenBorderPaint);
        } else {
            // Classic Minecraft Stone preview.
            fillPaint.setColor(Color.argb(Math.min(220, alpha + 20), 96, 96, 96));
            canvas.drawRect(rect, fillPaint);
            borderPaint.setColor(Color.argb(alpha, tr, tg, tb));
            canvas.drawRect(rect, visible ? borderPaint : hiddenBorderPaint);
        }

        if (isCustom && !selected) {
            bevelPaint.setColor(0xCC55D967);
            canvas.drawRect(rect.left, rect.top, rect.left + 6f, rect.top + 6f, bevelPaint);
        }

        if (selected) {
            float pad = 4f;
            canvas.drawRect(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad, selectedPaint);
        }

        String caption = visible ? label : (label + " (OFF)");
        float textSize = Math.max(11f, Math.min(side * 0.28f, 34f));
        textPaint.setTextSize(textSize);
        float maxW = Math.max(12f, side - 8f);
        float measured = textPaint.measureText(caption);
        if (measured > maxW) {
            textPaint.setTextSize(Math.max(9f, textSize * (maxW / measured)));
        }
        textPaint.setColor(visible ? Color.argb(Math.max(140, alpha), tr, tg, tb) : 0xCCFF9E9E);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float ty = cy - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(caption, cx, ty, textPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return true;

        float nx = event.getX() / w;
        float ny = event.getY() / h;
        int action = event.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            if (hitTestAndSelect(nx, ny, w, h)) {
                TouchConfig.Placement p = selectedPlacement();
                if (p != null) {
                    float displayX = config.leftHanded ? (1f - p.x) : p.x;
                    dragOffsetX = displayX - nx;
                    dragOffsetY = p.y - ny;
                    dragging = true;
                }
            } else {
                dragging = false;
                select(false, -1);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE && dragging) {
            TouchConfig.Placement p = selectedPlacement();
            if (p != null) {
                float targetDisplayX = Math.max(0.025f, Math.min(0.975f, nx + dragOffsetX));
                float targetY = Math.max(0.025f, Math.min(0.975f, ny + dragOffsetY));
                if (snapToGrid) {
                    targetDisplayX = Math.round(targetDisplayX * 40f) / 40f;
                    targetY = Math.round(targetY * 20f) / 20f;
                }
                p.x = config.leftHanded ? (1f - targetDisplayX) : targetDisplayX;
                p.y = targetY;
                p.sanitize();
                invalidate();
                listener.onLayoutModified();
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            return true;
        }
        return true;
    }

    private boolean hitTestAndSelect(float nx, float ny, int w, int h) {
        int m = config.modeIndex();
        float aspect = (float) w / Math.max(1f, h);

        // Hit-test custom buttons first (drawn on top, reverse order).
        for (int i = config.customButtons.size() - 1; i >= 0; i--) {
            if (contains(config.customButtons.get(i).layouts[m], nx, ny, aspect)) {
                select(true, i);
                return true;
            }
        }
        // Hit-test built-in controls (smaller buttons before large Move joystick).
        for (int c = TouchConfig.CONTROLS - 1; c >= 0; c--) {
            TouchConfig.Placement p = config.layouts[m][config.slotFor(c)];
            if (contains(p, nx, ny, aspect)) {
                select(false, c);
                return true;
            }
        }
        return false;
    }

    private boolean contains(TouchConfig.Placement p, float nx, float ny, float aspect) {
        float cx = config.leftHanded ? (1f - p.x) : p.x;
        float scaledH = Math.max(0.065f, Math.min(0.45f, p.size * config.buttonScale));
        float scaledW = scaledH / Math.max(0.1f, aspect);
        return Math.abs(nx - cx) <= scaledW * 0.5f && Math.abs(ny - p.y) <= scaledH * 0.5f;
    }
}
