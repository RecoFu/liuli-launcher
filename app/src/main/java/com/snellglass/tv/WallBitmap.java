package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.Random;

/**
 * 產生可上下左右無縫重複的「海報牆」貼圖。
 * 配色照原始設計的色彩關係，但不寫死顏色：原稿是一圈都有的多色配色（藍、紫、粉、紅橘、黃、萊姆、薄荷、天藍），
 * 每張卡片用「淺色的底＋隔很遠的鮮豔圖樣」（黃底藍點、薄荷底粉紅、紫底橘）。這裡把每個顏色記成相對主題色相的角度，
 * 換色相時整圈一起轉、關係不變；再加幾組主題色自己的搭配，並讓它們出現得多一點，整面牆才看得出主題色。
 */
final class WallBitmap {
    private WallBitmap() {}

    // 角色：{相對主題的色相差, 彩度, 明度}。角度是原稿各色相對藍色（228°）的位置
    private static final float[][] ROLE = {
            {0f, 0.80f, 0.59f},      // 0 主色
            {0f, 0.85f, 0.84f},      // 1 主色・淺
            {0f, 0.62f, 0.36f},      // 2 主色・深
            {22f, 0.90f, 0.72f},     // 3 紫（鄰近）
            {35f, 0.90f, 0.83f},     // 4 淺紫
            {100f, 0.90f, 0.85f},    // 5 淺粉
            {105f, 0.90f, 0.65f},    // 6 桃紅
            {140f, 0.78f, 0.58f},    // 7 紅
            {143f, 0.90f, 0.82f},    // 8 淺橘粉
            {161f, 0.90f, 0.56f},    // 9 橘
            {178f, 0.90f, 0.68f},    // 10 黃（對比）
            {177f, 0.85f, 0.83f},    // 11 淺黃
            {-149f, 0.85f, 0.84f},   // 12 萊姆
            {-63f, 0.63f, 0.46f},    // 13 藍綠
            {-67f, 0.62f, 0.74f},    // 14 薄荷
            {-22f, 0.90f, 0.86f},    // 15 天藍
            {24f, 0.26f, 0.92f},     // 16 米白（帶一點主題色）
            {0f, 0.10f, 0.17f},      // 17 炭黑
            {0f, 0f, 1f},            // 18 白
    };
    private static final int MAIN = 0, LIGHT = 1, DEEP = 2, VIOLET = 3, LAV = 4, PINK_L = 5, PINK = 6, RED = 7, PEACH = 8, ORANGE = 9,
            YELLOW = 10, YELLOW_L = 11, LIME = 12, TEAL = 13, MINT = 14, SKY = 15, CREAM = 16, COAL = 17, WHITE = 18;
    // 卡片配色：底、圖樣、點綴。前 6 組是主題色自己的搭配，後 16 組照原稿的 16 張卡片
    private static final int THEMED = 6;
    private static final int[][] SCHEME = {
            {CREAM, MAIN, YELLOW}, {LIGHT, DEEP, PINK}, {COAL, MAIN, PINK_L}, {DEEP, LIGHT, YELLOW}, {MAIN, COAL, CREAM}, {CREAM, COAL, MAIN},
            {PEACH, CREAM, RED}, {COAL, RED, YELLOW}, {LAV, ORANGE, YELLOW_L}, {YELLOW_L, MAIN, VIOLET},
            {MINT, COAL, PINK_L}, {MINT, COAL, TEAL}, {YELLOW_L, WHITE, RED}, {PINK_L, MAIN, VIOLET},
            {MAIN, YELLOW, WHITE}, {LIME, COAL, PINK}, {TEAL, CREAM, YELLOW_L}, {RED, PEACH, CREAM},
            {YELLOW, VIOLET, MAIN}, {LAV, DEEP, ORANGE}, {ORANGE, COAL, WHITE}, {SKY, WHITE, MAIN},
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
                // 三成半抽主題色的那幾組，其餘抽原稿的多色搭配；上下相鄰的兩張不重複
                do scheme = rnd.nextFloat() < 0.35f ? rnd.nextInt(THEMED) : THEMED + rnd.nextInt(SCHEME.length - THEMED); while (scheme == lastScheme);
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
