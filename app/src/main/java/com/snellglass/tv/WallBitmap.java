package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.Random;

/**
 * 產生可上下左右無縫重複的「海報牆」貼圖。
 * 配色不寫死：每張卡片的三個顏色是「相對主題色相的角色」（主色、鄰近色、對比色、中性色），換色相時整面牆照同一套關係重配。
 * 主色只佔一部分卡片，其餘是米白、炭黑和少量對比色，畫面才不會整片同一個顏色。
 */
final class WallBitmap {
    private WallBitmap() {}

    // 角色：{相對主題的色相差, 彩度, 明度}
    private static final float[][] ROLE = {
            {0f, 0.68f, 0.60f},      // 0 主色
            {0f, 0.58f, 0.82f},      // 1 主色・淺
            {0f, 0.62f, 0.36f},      // 2 主色・深
            {32f, 0.66f, 0.62f},     // 3 鄰近色（暖一邊）
            {-32f, 0.60f, 0.70f},    // 4 鄰近色（冷一邊）
            {180f, 0.82f, 0.58f},    // 5 對比色
            {180f, 0.64f, 0.82f},    // 6 對比色・淺
            {150f, 0.72f, 0.60f},    // 7 分裂對比
            {-150f, 0.66f, 0.64f},   // 8 分裂對比（另一邊）
            {24f, 0.26f, 0.91f},     // 9 米白（帶一點主題色）
            {0f, 0.10f, 0.17f},      // 10 炭黑
            {0f, 0f, 1f},            // 11 白
    };
    private static final int MAIN = 0, LIGHT = 1, DEEP = 2, NEAR = 3, NEAR2 = 4, CONTRA = 5, CONTRA_L = 6, SPLIT = 7, SPLIT2 = 8, CREAM = 9, COAL = 10, WHITE = 11;
    // 卡片配色：底、圖樣、點綴。對比色當底的只有兩組，其他都只拿它來點綴
    private static final int[][] SCHEME = {
            {CREAM, MAIN, CONTRA}, {MAIN, LIGHT, CONTRA_L}, {COAL, MAIN, CONTRA}, {LIGHT, DEEP, CONTRA},
            {DEEP, LIGHT, SPLIT}, {CREAM, NEAR, DEEP}, {NEAR, COAL, CREAM}, {CONTRA, COAL, CREAM},
            {COAL, CONTRA, MAIN}, {NEAR2, DEEP, CONTRA}, {CREAM, COAL, MAIN}, {CONTRA_L, CONTRA, DEEP},
            {MAIN, COAL, CREAM}, {LIGHT, MAIN, SPLIT2}, {CREAM, CONTRA, MAIN}, {DEEP, NEAR, CONTRA_L},
            {COAL, CREAM, NEAR}, {MAIN, WHITE, CONTRA},
    };
    private static final int PATTERNS = 11;
    // 每一欄的卡片高度比例（總和為 1，才能上下接起來）
    private static final float[][] SPLITS = {
            {0.27f, 0.22f, 0.29f, 0.22f},
            {0.21f, 0.31f, 0.20f, 0.28f},
            {0.30f, 0.24f, 0.24f, 0.22f},
            {0.23f, 0.20f, 0.33f, 0.24f},
            {0.26f, 0.28f, 0.19f, 0.27f},
    };
    /** 圖樣怎麼擺每次開機抽一次；同一次執行裡換色相不會跟著重排。 */
    private static final long SEED = System.nanoTime();

    private static int hsl(float h, float sat, float l) {
        h = ((h % 360f) + 360f) % 360f;
        sat = Math.max(0f, Math.min(1f, sat));
        float c = (1f - Math.abs(2f * l - 1f)) * sat, x = c * (1f - Math.abs((h / 60f) % 2f - 1f)), m = l - c * 0.5f;
        float r = h < 60f ? c : h < 120f ? x : h < 240f ? 0f : h < 300f ? x : c;
        float g = h < 60f ? x : h < 180f ? c : h < 240f ? x : 0f;
        float b = h < 120f ? 0f : h < 180f ? x : h < 300f ? c : x;
        return 0xFF000000 | Math.round((r + m) * 255f) << 16 | Math.round((g + m) * 255f) << 8 | Math.round((b + m) * 255f);
    }

    /** hue、sat＝設定裡的背景色相與鮮豔度（鮮豔度 0.5 是角色表原本的彩度）。 */
    static Bitmap make(int size, float hue, float sat) {
        float k = Math.max(0f, Math.min(1.3f, sat / 0.5f));      // 自動色彩抽到的 App 顏色可能很鮮豔：封頂
        int[] pal = new int[ROLE.length];
        for (int i = 0; i < pal.length; i++) pal[i] = hsl(hue + ROLE[i][0], ROLE[i][1] * k, ROLE[i][2]);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFF17171C);
        Random rnd = new Random(SEED);
        int cols = SPLITS.length;
        float cw = size / (float) cols;
        int lastScheme = -1, lastPattern = -1;
        for (int col = 0; col < cols; col++) {
            float y = -rnd.nextFloat() * size * 0.25f;
            for (float frac : SPLITS[col]) {
                float h = frac * size;
                int scheme, pattern;
                do scheme = rnd.nextInt(SCHEME.length); while (scheme == lastScheme);     // 上下相鄰的兩張不重複
                do pattern = rnd.nextInt(PATTERNS); while (pattern == lastPattern);
                lastScheme = scheme;
                lastPattern = pattern;
                int[] st = {pal[SCHEME[scheme][0]], pal[SCHEME[scheme][1]], pal[SCHEME[scheme][2]], pattern};
                long seed = rnd.nextLong();
                // 畫兩次（本身與往下一整張的位移）讓上下邊界接得起來
                drawCard(c, col * cw, y, cw, h, st, seed, size);
                drawCard(c, col * cw, y + size, cw, h, st, seed, size);
                y += h;
            }
        }
        return bmp;
    }

    private static void drawCard(Canvas c, float x, float y, float w, float h, int[] st, long seed, int size) {
        if (y > size || y + h < 0) return;
        float gap = size * 0.0045f;
        RectF r = new RectF(x + gap, y + gap, x + w - gap, y + h - gap);
        float rad = size * 0.013f;
        Random rnd = new Random(seed);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        c.save();
        Path clip = new Path();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(clip);
        c.drawColor(st[0]);

        float u = w / 100f;   // 卡片寬的 1%
        // 圖樣的中心在卡片裡隨機落點（可以偏到邊上被裁掉一部分），大小、角度也各抽一次
        float cx = r.left + r.width() * (0.12f + 0.76f * rnd.nextFloat());
        float cy = r.top + r.height() * (0.12f + 0.76f * rnd.nextFloat());
        float k = 0.8f + 0.55f * rnd.nextFloat(), ang = rnd.nextFloat() * 360f;
        float reach = (float) Math.hypot(r.width(), r.height());
        switch (st[3]) {
            case 0: { // 橫條
                p.setColor(st[1]);
                float period = (6f + 4f * rnd.nextFloat()) * u, duty = 0.35f + 0.3f * rnd.nextFloat();
                for (float yy = r.top + rnd.nextFloat() * period; yy < r.bottom; yy += period) c.drawRect(r.left, yy, r.right, yy + period * duty, p);
                break;
            }
            case 1: { // 圓點
                float step = (10f + 5f * rnd.nextFloat()) * u, dot = step * (0.18f + 0.1f * rnd.nextFloat());
                int row = 0;
                for (float yy = r.top + rnd.nextFloat() * step; yy < r.bottom + dot; yy += step * 0.86f, row++) {
                    for (float xx = r.left + (row % 2 == 0 ? 0.2f : 0.7f) * step; xx < r.right + dot; xx += step) {
                        p.setColor(rnd.nextInt(5) == 0 ? st[2] : st[1]);
                        c.drawCircle(xx + (rnd.nextFloat() - 0.5f) * 2f * u, yy, dot, p);
                    }
                }
                break;
            }
            case 2: { // 三角 + 同心圓
                c.save();
                c.rotate(ang, cx, cy);
                p.setColor(st[2]);
                Path tri = new Path();
                tri.moveTo(cx - 30f * u * k, cy + 26f * u * k);
                tri.lineTo(cx + 34f * u * k, cy + 18f * u * k);
                tri.lineTo(cx - 6f * u * k, cy - 34f * u * k);
                tri.close();
                c.drawPath(tri, p);
                c.restore();
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.1f * u);
                p.setColor(st[1]);
                int rings = 5 + rnd.nextInt(5);
                for (int i = 1; i <= rings; i++) c.drawCircle(cx, cy, i * 5.2f * u * k, p);
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case 3: { // 半透明色塊
                for (int i = 0; i < 5; i++) {
                    p.setColor(i % 2 == 0 ? st[1] : st[2]);
                    p.setAlpha(150);
                    c.drawCircle(cx + (rnd.nextFloat() - 0.5f) * 44f * u, cy + (rnd.nextFloat() - 0.5f) * 34f * u, (12f + rnd.nextFloat() * 16f) * u * k, p);
                }
                p.setAlpha(255);
                break;
            }
            case 4: { // 大圓 + 小圓
                p.setColor(st[1]);
                c.drawCircle(cx, cy, 30f * u * k, p);
                double a = Math.toRadians(ang);
                p.setColor(st[2]);
                c.drawCircle(cx + (float) Math.cos(a) * 27f * u * k, cy + (float) Math.sin(a) * 27f * u * k, 9f * u * k, p);
                break;
            }
            case 5: { // 斜條
                c.save();
                c.rotate(25f + rnd.nextFloat() * 40f * (rnd.nextBoolean() ? 1f : -1.6f), r.centerX(), r.centerY());
                float period = (8f + 6f * rnd.nextFloat()) * u;
                int n = 0;
                for (float yy = r.centerY() - reach; yy < r.centerY() + reach; yy += period, n++) {
                    p.setColor(n % 4 == 3 ? st[2] : st[1]);
                    c.drawRect(r.centerX() - reach, yy, r.centerX() + reach, yy + period * 0.5f, p);
                }
                c.restore();
                break;
            }
            case 6: { // 棋盤
                float cell = (9f + 6f * rnd.nextFloat()) * u, ox = r.left - rnd.nextFloat() * cell, oy = r.top - rnd.nextFloat() * cell;
                int row = 0;
                for (float yy = oy; yy < r.bottom; yy += cell, row++) {
                    int colN = row;
                    for (float xx = ox; xx < r.right; xx += cell, colN++) {
                        if ((colN & 1) != 0) continue;
                        p.setColor(rnd.nextInt(9) == 0 ? st[2] : st[1]);
                        c.drawRect(xx, yy, xx + cell, yy + cell, p);
                    }
                }
                break;
            }
            case 7: { // 從一個角長出來的圓弧
                float ax = rnd.nextBoolean() ? r.left : r.right, ay = rnd.nextBoolean() ? r.top : r.bottom;
                float band = (7f + 5f * rnd.nextFloat()) * u;
                int n = (int) (reach / band) + 1;
                for (int i = n; i >= 1; i--) {
                    if ((i & 1) == 0) continue;
                    p.setColor(i % 5 == 0 ? st[2] : st[1]);
                    c.drawCircle(ax, ay, i * band, p);
                    p.setColor(st[0]);
                    c.drawCircle(ax, ay, (i - 1) * band, p);
                }
                break;
            }
            case 8: { // 波浪
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth((2.2f + 2.2f * rnd.nextFloat()) * u);
                p.setStrokeCap(Paint.Cap.ROUND);
                float gapY = (9f + 5f * rnd.nextFloat()) * u, amp = (2.5f + 3f * rnd.nextFloat()) * u, wl = (16f + 14f * rnd.nextFloat()) * u, ph = rnd.nextFloat() * 6.28f;
                int n = 0;
                for (float yy = r.top + rnd.nextFloat() * gapY; yy < r.bottom + amp; yy += gapY, n++) {
                    Path wave = new Path();
                    wave.moveTo(r.left - u, yy + amp * (float) Math.sin(ph));
                    for (float xx = r.left; xx <= r.right + 2f * u; xx += 2f * u)
                        wave.lineTo(xx, yy + amp * (float) Math.sin((xx - r.left) / wl * 6.2832f + ph + n * 0.6f));
                    p.setColor(n % 3 == 2 ? st[2] : st[1]);
                    c.drawPath(wave, p);
                }
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case 9: { // 十字
                float step = (13f + 6f * rnd.nextFloat()) * u, arm = step * 0.26f, th = step * 0.09f;
                c.save();
                c.rotate(rnd.nextBoolean() ? 0f : 45f, r.centerX(), r.centerY());
                for (float yy = r.centerY() - reach; yy < r.centerY() + reach; yy += step) {
                    for (float xx = r.centerX() - reach; xx < r.centerX() + reach; xx += step) {
                        p.setColor(rnd.nextInt(6) == 0 ? st[2] : st[1]);
                        c.drawRect(xx - arm, yy - th, xx + arm, yy + th, p);
                        c.drawRect(xx - th, yy - arm, xx + th, yy + arm, p);
                    }
                }
                c.restore();
                break;
            }
            default: { // 放射線 + 圓心
                int rays = 10 + 2 * rnd.nextInt(5);
                float sweep = 360f / rays;
                RectF big = new RectF(cx - reach, cy - reach, cx + reach, cy + reach);
                p.setColor(st[1]);
                for (int i = 0; i < rays; i += 2) c.drawArc(big, ang + i * sweep, sweep, true, p);
                p.setColor(st[2]);
                c.drawCircle(cx, cy, 11f * u * k, p);
                break;
            }
        }
        // 卡片不放標題與副標：這面牆只是背景
        c.restore();
    }
}
