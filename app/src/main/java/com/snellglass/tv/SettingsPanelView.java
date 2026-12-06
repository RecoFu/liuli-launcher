package com.snellglass.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.util.List;

/** 右側設定面板：整塊自己畫，選取列由遙控器上下移動、左右改值。 */
final class SettingsPanelView extends View {
    private final Settings settings;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private List<Settings.Item> rows;
    private float[] rowY = new float[0], rowH = new float[0];
    private int selected;
    private float scroll, scrollTarget, contentH;
    private int fps;

    /** 畫好的面板交給 GL 當貼圖（見 MainActivity：畫面上只留 GL 一個圖層）。[lock]＝讀寫這張圖時要拿的鎖。 */
    interface Sink {
        void onPanel(android.graphics.Bitmap bitmap, Object lock);
    }

    private final Object lock = new Object();
    private android.graphics.Bitmap bmp;
    private Canvas bmpCanvas;
    Sink sink;

    private static final int INK = 0xFF1D1D1F, MUTED = 0xFF7A7A80, CHIP = 0xFFECECEF, LINE = 0xFFD2D2D7;

    SettingsPanelView(Context ctx, Settings settings) {
        super(ctx);
        this.settings = settings;
        rows = settings.visibleItems();
    }

    Settings.Item current() {
        return rows.get(selected);
    }

    void move(int dir) {
        int n = rows.size();
        selected = Math.max(0, Math.min(n - 1, selected + dir));
        invalidate();
    }

    /** 數值變動後呼叫：可見項目可能改變，維持同一個項目被選取。 */
    void refresh() {
        Settings.Item cur = rows.get(selected);
        rows = settings.visibleItems();
        int i = rows.indexOf(cur);
        selected = i >= 0 ? i : Math.min(selected, rows.size() - 1);
        invalidate();
    }

    void setFps(int fps) {
        if (this.fps != fps) {
            this.fps = fps;
            invalidate();
        }
    }

    private int chipRows(Settings.Item it) {
        if (it.swatches) return 1;
        int n = it.options.length;
        return (n + 2) / 3;
    }

    private void layout(float u) {
        int n = rows.size();
        if (rowY.length != n) {
            rowY = new float[n];
            rowH = new float[n];
        }
        float y = 0;
        for (int i = 0; i < n; i++) {
            Settings.Item it = rows.get(i);
            float h;
            if (it.action) h = 48f * u;
            else if (it.options != null) h = 34f * u + chipRows(it) * 34f * u;
            else h = 52f * u;
            if (it.hint != null) h += 16f * u;
            rowY[i] = y;
            rowH[i] = h;
            y += h + 4f * u;
        }
        contentH = y;
    }

    /** 不畫到視窗上（視窗被 GL 圖層整個蓋住），改畫進一張圖交給 GL。 */
    @Override
    protected void onDraw(Canvas unused) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || sink == null) return;
        synchronized (lock) {
            if (bmp == null || bmp.getWidth() != w || bmp.getHeight() != h) {
                bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
                bmpCanvas = new Canvas(bmp);
            }
            bmp.eraseColor(0);
            paint(bmpCanvas);
        }
        sink.onPanel(bmp, lock);
    }

    private void paint(Canvas c) {
        float w = getWidth(), h = getHeight();
        float u = w / 300f;
        layout(u);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xF2F6F6F8);
        rf.set(0, 0, w, h);
        c.drawRoundRect(rf, 20f * u, 20f * u, paint);

        // 標題
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        paint.setColor(INK);
        paint.setTextSize(17f * u);
        paint.setTextAlign(Paint.Align.LEFT);
        c.drawText("設定", 18f * u, 31f * u, paint);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(10.5f * u);
        paint.setColor(MUTED);
        paint.setTextAlign(Paint.Align.RIGHT);
        if (fps > 0) c.drawText(fps + " fps", w - 18f * u, 30f * u, paint);

        float top = 44f * u, bottom = h - 34f * u;
        float viewH = bottom - top;

        // 讓選取列留在可視範圍內
        float sy = rowY[selected], sh = rowH[selected];
        float margin = 26f * u;
        if (sy - margin < scrollTarget) scrollTarget = sy - margin;
        if (sy + sh + margin > scrollTarget + viewH) scrollTarget = sy + sh + margin - viewH;
        scrollTarget = Math.max(0, Math.min(Math.max(0, contentH - viewH), scrollTarget));
        scroll += (scrollTarget - scroll) * 0.3f;
        if (Math.abs(scrollTarget - scroll) < 0.5f) scroll = scrollTarget;
        else postInvalidateOnAnimation();

        c.save();
        c.clipRect(0, top, w, bottom);
        c.translate(0, top - scroll);
        for (int i = 0; i < rows.size(); i++) {
            if (rowY[i] + rowH[i] < scroll || rowY[i] > scroll + viewH) continue;
            drawRow(c, rows.get(i), rowY[i], rowH[i], w, u, i == selected);
        }
        c.restore();

        // 操作提示
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(10.5f * u);
        paint.setColor(MUTED);
        c.drawText("▲▼ 選項　◀▶ 調整　返回：隱藏面板", w / 2f, h - 13f * u, paint);
    }

    private void drawRow(Canvas c, Settings.Item it, float y, float h, float w, float u, boolean sel) {
        float padX = 18f * u;
        if (sel) {
            rf.set(7f * u, y, w - 7f * u, y + h);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            c.drawRoundRect(rf, 12f * u, 12f * u, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f * u);
            paint.setColor(INK);
            c.drawRoundRect(rf, 12f * u, 12f * u, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        if (it.action) {
            rf.set(padX, y + 8f * u, w - padX, y + h - 8f * u);
            paint.setColor(sel ? INK : CHIP);
            c.drawRoundRect(rf, 9f * u, 9f * u, paint);
            paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(12.5f * u);
            paint.setColor(sel ? 0xFFFFFFFF : INK);
            c.drawText(sel ? it.label + "（按 OK）" : it.label, w / 2f, rf.centerY() + 4.5f * u, paint);
            return;
        }

        // 標題與數值
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(13f * u);
        paint.setColor(INK);
        c.drawText(it.label, padX, y + 21f * u, paint);

        float bodyY = y + 31f * u;
        if (it.options == null) {
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTextSize(12f * u);
            paint.setColor(sel ? INK : MUTED);
            c.drawText(settings.valueText(it), w - padX, y + 21f * u, paint);

            float x0 = padX + 2f * u, x1 = w - padX - 2f * u, ty = bodyY + 7f * u;
            float f = (settings.v[it.id] - it.min) / (it.max - it.min);
            float kx = x0 + (x1 - x0) * Math.max(0f, Math.min(1f, f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(3.5f * u);
            paint.setColor(LINE);
            c.drawLine(x0, ty, x1, ty, paint);
            paint.setColor(INK);
            c.drawLine(x0, ty, kx, ty, paint);
            c.drawCircle(kx, ty, (sel ? 7.5f : 6f) * u, paint);
            bodyY += 20f * u;
        } else if (it.swatches) {
            int cur = Math.round(settings.v[it.id]);
            float r = 12f * u, cy = bodyY + 15f * u;
            for (int i = 0; i < it.options.length; i++) {
                float cx = padX + r + 2f * u + i * 34f * u;
                int col = Settings.TINT_COLORS[i];
                if (i == cur) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(2.2f * u);
                    paint.setColor(INK);
                    c.drawCircle(cx, cy, r + 3.5f * u, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                if ((col >>> 24) == 0) {
                    paint.setColor(0xFFFFFFFF);
                    c.drawCircle(cx, cy, r, paint);
                    paint.setStrokeWidth(1.6f * u);
                    paint.setColor(0xFFB0B0B6);
                    c.drawLine(cx - r * 0.68f, cy + r * 0.68f, cx + r * 0.68f, cy - r * 0.68f, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    c.drawCircle(cx, cy, r, paint);
                    paint.setStyle(Paint.Style.FILL);
                } else {
                    paint.setColor(col);
                    c.drawCircle(cx, cy, r, paint);
                }
            }
            bodyY += 34f * u;
        } else {
            int cur = Math.round(settings.v[it.id]);
            int n = it.options.length;
            int perRow = n <= 3 ? n : 3;
            float gap = 6f * u;
            float cw = (w - 2f * padX - (perRow - 1) * gap) / perRow;
            paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < n; i++) {
                float x = padX + (i % perRow) * (cw + gap);
                float yy = bodyY + (i / perRow) * 34f * u;
                rf.set(x, yy, x + cw, yy + 28f * u);
                paint.setColor(i == cur ? INK : CHIP);
                c.drawRoundRect(rf, 8f * u, 8f * u, paint);
                paint.setColor(i == cur ? 0xFFFFFFFF : INK);
                float ts = 12f * u;
                paint.setTextSize(ts);
                float tw = paint.measureText(it.options[i]);
                if (tw > cw - 8f * u) paint.setTextSize(ts * (cw - 8f * u) / tw);
                c.drawText(it.options[i], rf.centerX(), rf.centerY() + paint.getTextSize() * 0.36f, paint);
            }
            bodyY += chipRows(it) * 34f * u;
        }

        if (it.hint != null) {
            paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTextSize(10.5f * u);
            paint.setColor(MUTED);
            c.drawText(it.hint, padX, bodyY + 10f * u, paint);
        }
    }
}
