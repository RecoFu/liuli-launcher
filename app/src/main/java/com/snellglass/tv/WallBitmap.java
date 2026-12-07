package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.Random;

/** 產生可上下左右無縫重複的「海報牆」貼圖，仿 snell-glass 示範頁的背景。 */
final class WallBitmap {
    private WallBitmap() {}

    // 底色, 圖樣色, 點綴色, 文字色, 圖樣 (0 橫條 1 圓點 2 同心圓+三角 3 色塊 4 大圓)
    private static final int[][] STYLES = {
            {0xFFFFB5A3, 0xFFFFF1EA, 0xFFFF7A59, 0xFF161616, 3},
            {0xFF2A2A2E, 0xFFE9573F, 0xFFE9573F, 0xFFFFFFFF, 0},
            {0xFFC9A7FF, 0xFFFF8A1F, 0xFFFFB05A, 0xFF161616, 3},
            {0xFFFFE9A6, 0xFF3D5BF0, 0xFF9AA3C8, 0xFF161616, 1},
            {0xFF7FE3C4, 0xFF3A3A3A, 0xFFFFC2E0, 0xFF161616, 2},
            {0xFFA9F0DA, 0xFF3A3A3A, 0xFF2BBF9A, 0xFF161616, 2},
            {0xFFF3E7B0, 0xFFFFFFFF, 0xFFE9573F, 0xFF161616, 4},
            {0xFFFF9FD6, 0xFF3D5BF0, 0xFF8A7CFF, 0xFF161616, 1},
            {0xFF3D5BF0, 0xFFFFD95A, 0xFFFFD95A, 0xFFFFFFFF, 0},
            {0xFFE9FFB8, 0xFF555555, 0xFFFF4FA0, 0xFF161616, 2},
            {0xFF2BBF9A, 0xFFE8FFF6, 0xFFFFE9A6, 0xFFFFFFFF, 2},
            {0xFFFF7A59, 0xFFFFD9CC, 0xFFFFF1EA, 0xFF161616, 3},
            {0xFFFFD95A, 0xFF8A7CFF, 0xFF3D5BF0, 0xFF161616, 1},
            {0xFFF4D9FF, 0xFF6B4FA0, 0xFFFF8A1F, 0xFF161616, 2},
            {0xFFFF8A1F, 0xFF2A2A2E, 0xFF2A2A2E, 0xFFFFFFFF, 0},
            {0xFFB8E0FF, 0xFFFFFFFF, 0xFF3D5BF0, 0xFF161616, 4},
    };
    private static final String[] NAMES = {
            "Ember", "Prism", "Lumen", "Drift", "Bloom", "Halo", "Vela", "Nova",
            "Tide", "Aura", "Opal", "Echo", "Flux", "Mira", "Sol", "Zephyr",
    };
    // 每一欄的卡片高度比例（總和為 1，才能上下接起來）
    private static final float[][] SPLITS = {
            {0.27f, 0.22f, 0.29f, 0.22f},
            {0.21f, 0.31f, 0.20f, 0.28f},
            {0.30f, 0.24f, 0.24f, 0.22f},
            {0.23f, 0.20f, 0.33f, 0.24f},
            {0.26f, 0.28f, 0.19f, 0.27f},
    };

    static Bitmap make(int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFF17171C);
        Random rnd = new Random(11);
        int cols = SPLITS.length;
        float cw = size / (float) cols;
        int card = 0;
        for (int col = 0; col < cols; col++) {
            float y = -rnd.nextFloat() * size * 0.25f;
            for (float frac : SPLITS[col]) {
                float h = frac * size;
                int idx = (card * 7 + col * 3) % STYLES.length;
                long seed = rnd.nextLong();
                // 畫兩次（本身與往下一整張的位移）讓上下邊界接得起來
                drawCard(c, col * cw, y, cw, h, idx, card, seed, size);
                drawCard(c, col * cw, y + size, cw, h, idx, card, seed, size);
                y += h;
                card++;
            }
        }
        // 海報牆是唯一整片都亮的背景，白字讀不清楚：整張圖先壓到約六成半的亮度
        // （烘進貼圖裡，模糊、霧面貼片、玻璃取樣到的都一致，執行時不多花任何東西）
        c.drawColor(0xFFA8A8A8, android.graphics.PorterDuff.Mode.MULTIPLY);
        return bmp;
    }

    private static void drawCard(Canvas c, float x, float y, float w, float h, int idx, int serial, long seed, int size) {
        if (y > size || y + h < 0) return;
        float gap = size * 0.0045f;
        RectF r = new RectF(x + gap, y + gap, x + w - gap, y + h - gap);
        float rad = size * 0.013f;
        int[] st = STYLES[idx];
        Random rnd = new Random(seed);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        c.save();
        Path clip = new Path();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(clip);
        c.drawColor(st[0]);

        float u = w / 100f;   // 卡片寬的 1%
        float cx = r.left + r.width() * (0.35f + 0.4f * rnd.nextFloat());
        float cy = r.top + r.height() * (0.3f + 0.3f * rnd.nextFloat());
        switch (st[4]) {
            case 0: { // 橫條
                p.setColor(st[1]);
                float period = 7.5f * u;
                for (float yy = r.top + 2.5f * u; yy < r.bottom; yy += period) {
                    c.drawRect(r.left, yy, r.right, yy + period * 0.55f, p);
                }
                break;
            }
            case 1: { // 圓點
                float step = 12f * u;
                int row = 0;
                for (float yy = r.top + 6f * u; yy < r.bottom; yy += step * 0.86f, row++) {
                    for (float xx = r.left + (row % 2 == 0 ? 4f : 10f) * u; xx < r.right; xx += step) {
                        p.setColor(rnd.nextInt(5) == 0 ? st[2] : st[1]);
                        c.drawCircle(xx + (rnd.nextFloat() - 0.5f) * 2f * u, yy, 2.6f * u, p);
                    }
                }
                break;
            }
            case 2: { // 三角 + 同心圓
                p.setColor(st[2]);
                Path tri = new Path();
                tri.moveTo(cx - 30f * u, cy + 26f * u);
                tri.lineTo(cx + 34f * u, cy + 18f * u);
                tri.lineTo(cx - 6f * u, cy - 34f * u);
                tri.close();
                c.drawPath(tri, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.1f * u);
                p.setColor(st[1]);
                for (int i = 1; i <= 7; i++) c.drawCircle(cx, cy, i * 5.2f * u, p);
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case 3: { // 半透明色塊
                for (int i = 0; i < 5; i++) {
                    p.setColor(i % 2 == 0 ? st[1] : st[2]);
                    p.setAlpha(150);
                    c.drawCircle(cx + (rnd.nextFloat() - 0.5f) * 40f * u, cy + (rnd.nextFloat() - 0.5f) * 30f * u,
                            (14f + rnd.nextFloat() * 14f) * u, p);
                }
                p.setAlpha(255);
                break;
            }
            default: { // 大圓
                p.setColor(st[1]);
                p.setAlpha(200);
                c.drawCircle(cx, cy, 30f * u, p);
                p.setAlpha(255);
                p.setColor(st[2]);
                c.drawCircle(cx + 22f * u, cy + 16f * u, 9f * u, p);
                break;
            }
        }

        // 卡片不放標題與副標：這面牆只是背景
        c.restore();
    }
}
