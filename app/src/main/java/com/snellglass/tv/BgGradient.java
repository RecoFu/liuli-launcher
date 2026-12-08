package com.snellglass.tv;

/**
 * 漸層類背景：柔極光、極光簾、漸層百葉、色塊雜訊。（網格漸層與扭曲色帶整個在頂點著色器算，見 Backdrop。）
 * 外觀參照琉璃 Launcher 的同名背景重新寫成。以前這些是片段著色器畫在低解析度小圖上再放大；
 * 這裡把「形狀」變成跟著形狀走的網格（極光的下緣、葉片的邊、色塊的分界都是網格的邊），在原生解析度上是銳利的。
 */
final class BgGradient {
    private static final float ASP = 16f / 9f;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3], c4 = new float[3];

    BgGradient(Backdrop b) {
        this.b = b;
    }

    void build(int style) {
        switch (style) {
            case Backdrop.AURORA: aurora(); break;
            case Backdrop.CURTAIN: curtain(); break;
            case Backdrop.BLINDS: blinds(); break;
            default: simplex(); break;
        }
    }

    private float[] gl(float[] out, float dh, float s, float l) {
        float[] r = b.hslGl(dh, s, l);
        out[0] = r[0];
        out[1] = r[1];
        out[2] = r[2];
        return out;
    }

    private static float sin(double x) {
        return (float) Math.sin(x);
    }

    private static float smooth(float a, float bb, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (bb - a)));
        return t * t * (3f - 2f * t);
    }

    /** 平滑的 value noise（0～1），座標可以很大（雙精度取整數）。 */
    private static float vn(double x, double y) {
        double ix = Math.floor(x), iy = Math.floor(y);
        return BgParticles.noise((float) (x - ix) + (int) (ix % 4096), (float) (y - iy) + (int) (iy % 4096), 5);
    }

    /** 不透明的底：上下兩色的直向漸層。 */
    private void sky(float[] top, float[] bottom) {
        b.mode(Backdrop.OPAQUE);
        int a = b.vert(0f, 0f, top[0], top[1], top[2], 1f);
        b.vert(b.W, 0f, top[0], top[1], top[2], 1f);
        b.vert(b.W, b.H, bottom[0], bottom[1], bottom[2], 1f);
        b.vert(0f, b.H, bottom[0], bottom[1], bottom[2], 1f);
        b.quad(a, a + 1, a + 2, a + 3);
    }

    // ---------------------------------------------------------------- 柔極光

    private static final float[] AU_Y0 = {0.36f, 0.50f, 0.27f}, AU_AMP = {1f, 0.7f, 0.45f};
    // 每一欄由上到下的取樣位置：前四個是離帶子中線的絕對距離（光幕），其餘是厚度的倍數（光帶本身）
    private static final float[] AU_ABS = {-0.9f, -0.6f, -0.4f, -0.25f};
    private static final float[] AU_TH = {-2.3f, -1.8f, -1.4f, -1.05f, -0.7f, -0.35f, 0f, 0f, 0.35f, 0.7f, 1.05f, 1.4f, 1.8f, 2.3f};

    /**
     * 暗色天空上三條柔和發光的極光帶，高低起伏、厚薄不一，往上拖出帶細紋的光幕。
     * 每條帶子是一片跟著中線起伏的網格（中線正好是網格的一條邊，光幕的下緣在原生解析度上是銳利的），三片用濾色疊在天空上。
     */
    private void aurora() {
        final float W = b.W, H = b.H;
        final double t = b.at;
        final float bright = b.par(0), wavy = b.par(1), thick = b.par(2), veilK = 5f / Math.max(0.1f, b.par(3));
        gl(c0, 30f, 0.5f, 0.09f);
        gl(c1, 20f, 0.6f, 0.025f);
        sky(c0, c1);
        Backdrop.toned(gl(c2, 0f, 0.95f, 0.42f), c2);
        Backdrop.toned(gl(c3, b.par(4), 0.9f, 0.42f), c3);
        b.mode(Backdrop.SCREEN);
        final int cols = 128, rows = AU_ABS.length + AU_TH.length;
        float edge = 0.75f / H;
        double ph0 = t * 0.21, ph1 = t * 0.169, ph2 = t * 0.035, ph3 = t * 0.09, ph4 = t * 0.049, nt = t * 0.05;
        for (int kb = 0; kb < 3; kb++) {
            if (!b.room((cols + 1) * rows, cols * (rows - 1) * 6)) return;
            int first = b.vn;
            for (int i = 0; i <= cols; i++) {
                float u = i / (float) cols, x = u * ASP;
                float wv = (0.06f * sin(x * 2.1f + ph0 + kb * 1.7f) + 0.035f * sin(x * 4.3f - ph1 + kb * 2.9f)
                        + 0.1f * (vn(x * 1.1f + kb * 7f, nt) - 0.5f)) * wavy;
                float th = (0.03f + 0.03f * (0.5f + 0.3f * sin(x * 1.9f + kb * 5f + ph2) + 0.2f * sin(x * 3.7f - kb * 2.3f - ph4))) * thick;
                th = Math.min(0.105f, th);   // 光帶的最上一列不能超過光幕最下面那一列（-0.25），網格才不會摺起來
                float m = 0.5f + 0.5f * sin(x * 1.3f + kb * 2f + ph3);
                float rays = 0.8f + 0.2f * sin(x * 70f + kb * 3f);
                float cr = c2[0] + (c3[0] - c2[0]) * m, cg = c2[1] + (c3[1] - c2[1]) * m, cb = c2[2] + (c3[2] - c2[2]) * m;
                float yc = AU_Y0[kb] + wv;
                for (int r = 0; r < rows; r++) {
                    float d;
                    boolean above;
                    if (r < AU_ABS.length) {
                        d = AU_ABS[r];
                        above = true;
                    } else {
                        int q = r - AU_ABS.length;
                        d = AU_TH[q] * th;
                        above = q <= 6;
                        if (q == 6) d = -edge;
                        else if (q == 7) d = edge;
                    }
                    float s = 0.6f * Backdrop.expn(d * d / (th * th));
                    if (above) s += 0.35f * rays * Backdrop.expn(-d * veilK);
                    s *= AU_AMP[kb] * 1.1f * bright;
                    if (r == 0 || r == rows - 1) s = 0f;
                    b.vert(u * W, (yc + d) * H, 1f - Backdrop.expn(cr * s), 1f - Backdrop.expn(cg * s), 1f - Backdrop.expn(cb * s), 1f);
                }
            }
            for (int i = 0; i < cols; i++) {
                for (int r = 0; r < rows - 1; r++) {
                    int a = first + i * rows + r;
                    b.quad(a, a + rows, a + rows + 1, a + 1);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 極光簾

    private static final float[] CU_RISE = {-0.3f, -0.16f, -0.09f, -0.05f, -0.028f, -0.014f, -0.006f, 0f, 0.006f, 0.013f, 0.022f,
            0.04f, 0.07f, 0.11f, 0.17f, 0.25f, 0.38f, 0.55f, 0.8f, 1.15f};
    private static final float[] CU_AMT = {1f, 0.32f, 0.1024f};
    private double cuPhase, cuLast = Double.NaN;

    /**
     * 三層極光的下緣（簾腳）彎曲起伏，往上透出帶細絲的光幕，最下緣一道亮邊。
     * 效果參照 Subframe 的 aurora-curtain（MIT License）。每層是一片跟著簾腳走的網格，細絲是網格的欄，用濾色疊起來。
     */
    private void curtain() {
        final float W = b.W, H = b.H;
        final float bright = b.par(0), wavy = b.par(1), tall = Math.max(0.1f, b.par(2)), fibre = b.par(3) - 1f;
        final double fine = b.par(4);
        // 互動不再是「波形放大再縮回去」（像被電到）：簾子的動態固定，焦點底下那一段簾腳慢慢抬高一點、亮一點，
        // 焦點移走了那塊亮再慢慢跟過去
        final float act = 0.45f, fpx = (b.sfx - 0.5f) * ASP;
        // 流動的相位逐格累加：速度跟著脈動變，不能用「累計時間 × 速度」（速度一變相位就跳）
        double dt = Double.isNaN(cuLast) ? 0.0 : Math.max(0.0, Math.min(0.25, b.at - cuLast));
        cuLast = b.at;
        cuPhase += dt * (0.09 + act * 0.07);
        final double t = cuPhase;
        double ph1 = t * 0.25, ph2 = t * 0.6, tx = t * 0.35, ty = t * 0.2, tz = t * 0.4, tw = t * 0.13;
        gl(c0, 0f, 0.9f, 0.45f);      // 光幕亮色
        gl(c1, 20f, 0.85f, 0.16f);    // 光幕高處
        gl(c2, -5f, 0.8f, 0.85f);     // 亮邊
        gl(c3, 20f, 0.7f, 0.012f);    // 天空下
        gl(c4, 25f, 0.7f, 0.04f);     // 天空上

        b.mode(Backdrop.OPAQUE);
        final int sx = 16, sy = 9;
        int first = b.vn;
        for (int j = 0; j <= sy; j++) {
            for (int i = 0; i <= sx; i++) {
                float u = i / (float) sx, v = j / (float) sy, g = vig((u - 0.5f) * ASP, 0.5f - v) * 1.4f, m = 1f - v;
                b.vert(u * W, v * H, 1f - Backdrop.expn((c3[0] + (c4[0] - c3[0]) * m) * g), 1f - Backdrop.expn((c3[1] + (c4[1] - c3[1]) * m) * g),
                        1f - Backdrop.expn((c3[2] + (c4[2] - c3[2]) * m) * g), 1f);
            }
        }
        for (int j = 0; j < sy; j++) {
            for (int i = 0; i < sx; i++) {
                int a = first + j * (sx + 1) + i;
                b.quad(a, a + 1, a + sx + 2, a + sx + 1);
            }
        }

        b.mode(Backdrop.SCREEN);
        final int rows = CU_RISE.length;
        for (int li = 2; li >= 0; li--) {
            int cols = li == 0 ? 224 : 112;
            if (!b.room((cols + 1) * rows, cols * (rows - 1) * 6)) return;
            first = b.vn;
            float veilK = 0.5f + act * 0.52f, lipK = 0.55f + act * 0.4f;
            for (int i = 0; i <= cols; i++) {
                float u = i / (float) cols, px = (u - 0.5f) * ASP, x = px + li * 0.42f;
                float bend = (0.15f * sin(x * 2.2f + ph1) + (0.03f + act * 0.08f) * sin(x * 4.8f - ph2 + li)) * wavy;
                float hem = -0.10f - li * 0.13f + bend + (0.012f + act * 0.028f) * (vn(x * 15.0, tx + li) - 0.5f);
                float near = Backdrop.expn((px - fpx) * (px - fpx) * 5f);
                hem += 0.035f * near * (1f - li * 0.3f);
                float pa = (0.48f + 0.8f * vn(x * 8.0 + li, tw)) * CU_AMT[li] * 1.4f * bright * (1f + 0.3f * near);
                float re = (5.5f + 5f * vn(x * 11.0, li + 4.0) - 1.5f * act) / tall;
                float grain = vn((x + (0.017f + act * 0.015f) * vn(x * 8.0, ty + li)) * fine, tz + li * 4);
                float threads = 0.445f + 0.64f * (float) Math.sqrt(grain);
                threads = Math.max(0f, threads + (threads - 0.9f) * fibre);   // 「細絲對比」：以平均亮度為中心拉開或壓平
                float lipW = 1f / (0.012f + grain * 0.013f);
                for (int r = 0; r < rows; r++) {
                    float rise = CU_RISE[r], py = hem + rise, ar = Math.abs(rise);
                    float veil = smooth(-0.012f, 0.022f, rise) * Backdrop.expn(Math.max(rise, 0f) * re) * threads * veilK
                            + 0.12f * Backdrop.expn(ar * 16f);
                    float lip = Backdrop.expn(ar * lipW) * threads * lipK;
                    float tm = smooth(0.02f, 0.38f, Math.max(0f, rise)), g = pa * vig(px, py);
                    if (r == 0 || r == rows - 1) g = 0f;
                    b.vert(u * W, (0.5f - py) * H,
                            1f - Backdrop.expn(g * ((c0[0] + (c1[0] - c0[0]) * tm) * veil + c2[0] * lip)),
                            1f - Backdrop.expn(g * ((c0[1] + (c1[1] - c0[1]) * tm) * veil + c2[1] * lip)),
                            1f - Backdrop.expn(g * ((c0[2] + (c1[2] - c0[2]) * tm) * veil + c2[2] * lip)), 1f);
                }
            }
            for (int i = 0; i < cols; i++) {
                for (int r = 0; r < rows - 1; r++) {
                    int a = first + i * rows + r;
                    b.quad(a, a + 1, a + rows + 1, a + rows);
                }
            }
        }
    }

    private static float vig(float px, float py) {
        float d = 1f - (float) Math.sqrt(px * px + py * py) * 0.6f;
        return d <= 0f ? 0.88f : 0.88f + 0.12f * (float) Math.sqrt(d);   // 原本是 0.6 次方；開根號差不多，便宜很多
    }

    // ---------------------------------------------------------------- 漸層百葉

    private static final float[] BL_F = {0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.86f, 0.9f, 0.95f, 1f};
    private static final float[] BL_P = new float[BL_F.length];

    static {
        for (int i = 0; i < BL_F.length; i++) BL_P[i] = smooth(0f, 0.8f, BL_F[i]) * (1f - smooth(0.86f, 1f, BL_F[i]));
    }

    /**
     * 黑底上一排斜向的百葉片，被焦點處的光源照亮：靠近光源的葉片亮，每片從一側邊緣亮起往另一側暗下去，帶一點顆粒。
     * 每片葉片是一條斜的網格帶（葉片的邊就是網格的邊）。
     */
    private void blinds() {
        final float W = b.W, H = b.H;
        final float per = Math.max(2f, Math.min(12f, b.par(0))), slide = (b.ripple % 8f) * 0.07f;
        final double tilt = -Math.round(b.par(1) * 100f) / 100.0;   // 取到小數兩位（滑桿的刻度）
        final float ca = (float) Math.cos(tilt), sa = (float) Math.sin(tilt);
        final float reach = Math.max(0.1f, b.par(2)), bright = b.par(3), alongK = 1.4f / (reach * reach);
        gl(c0, 0f, 0.6f, 0.025f);
        gl(c1, -12f, 0.95f, 0.38f);
        gl(c2, 14f, 0.6f, 0.86f);
        // 畫面四個角在葉片座標裡的範圍
        float rx0 = 1e9f, rx1 = -1e9f, ry0 = 1e9f, ry1 = -1e9f;
        for (int q = 0; q < 4; q++) {
            float px = ((q & 1) - b.sfx) * ASP, py = (q >> 1) - b.sfy;
            float rx = ca * px - sa * py, ry = sa * px + ca * py;
            rx0 = Math.min(rx0, rx); rx1 = Math.max(rx1, rx); ry0 = Math.min(ry0, ry); ry1 = Math.max(ry1, ry);
        }
        b.mode(Backdrop.GRAIN);
        final int na = 20, nf = BL_F.length;
        float fall = (2.2f - 0.3f * b.pulse) / (reach * reach);
        int k0 = (int) Math.floor(rx0 * per + slide), k1 = (int) Math.floor(rx1 * per + slide);
        for (int kk = k0; kk <= k1; kk++) {
            if (!b.room((na + 1) * nf, na * (nf - 1) * 6)) return;
            float cx = (kk + 0.5f - slide) / per, across = Backdrop.expn(cx * cx * fall);
            int first = b.vn;
            for (int j = 0; j <= na; j++) {
                float ry = ry0 + (ry1 - ry0) * j / na, along = Backdrop.expn(ry * ry * alongK) * across;
                for (int f = 0; f < nf; f++) {
                    float rx = (kk + BL_F[f] - slide) / per, lum = BL_P[f] * along * bright;
                    float m1 = Math.min(1f, lum * 1.6f), m2 = Math.min(1f, lum * lum * 1.3f);
                    float r = c0[0] + (c1[0] - c0[0]) * m1, g = c0[1] + (c1[1] - c0[1]) * m1, bl = c0[2] + (c1[2] - c0[2]) * m1;
                    c3[0] = r + (c2[0] - r) * m2; c3[1] = g + (c2[1] - g) * m2; c3[2] = bl + (c2[2] - bl) * m2;
                    Backdrop.toned(c3, c3);
                    float px = ca * rx + sa * ry, py = -sa * rx + ca * ry;
                    b.vert((b.sfx + px / ASP) * W, (b.sfy + py) * H, c3[0], c3[1], c3[2], 1f);
                }
            }
            for (int j = 0; j < na; j++) {
                for (int f = 0; f < nf - 1; f++) {
                    int a = first + j * nf + f;
                    b.quad(a, a + 1, a + nf + 1, a + nf);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 色塊雜訊

    private static final int SNX = 64, SNY = 36;
    private final float[] sq = new float[(SNX + 1) * (SNY + 1)], pal = new float[10 * 3];
    private float bandE;
    private final float[][] poly = new float[3][36];   // 三個工作多邊形，每個頂點 x, y, q

    private static float grad(int ix, int iy, float fx, float fy) {
        int h = ix * 374761393 + iy * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        h = (h ^ (h >>> 16)) & 255;
        return Backdrop.COS[h] * fx + Backdrop.SIN[h] * fy;
    }

    /** 梯度雜訊（約 -1～1）。 */
    private static float gn(double x, double y) {
        double fx0 = Math.floor(x), fy0 = Math.floor(y);
        int ix = (int) fx0, iy = (int) fy0;
        float fx = (float) (x - fx0), fy = (float) (y - fy0);
        float ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f), uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f);
        float a = grad(ix, iy, fx, fy), bb = grad(ix + 1, iy, fx - 1f, fy), c = grad(ix, iy + 1, fx, fy - 1f), d = grad(ix + 1, iy + 1, fx - 1f, fy - 1f);
        float top = a + (bb - a) * ux;
        return 1.45f * (top + (c + (d - c) * ux - top) * uy);
    }

    /**
     * 兩層雜訊疊成的地形，依高低分成十階顏色（五種顏色、兩兩之間再插一階），像地圖色塊一樣慢慢流動。
     * 效果參照 Paper Shaders 的 simplex-noise（Apache License 2.0）。
     * 做法：雜訊只在 80×45 的格點上算；每個三角形裡地形是線性的，沿著色階的分界把三角形切開，
     * 分界兩側各留約 0.75 個像素漸層當反鋸齒——色塊的邊緣是真正的向量邊，不是放大的小圖。
     */
    private void simplex() {
        final float W = b.W, H = b.H;
        final double t1 = b.at * 0.03, t2 = b.at * 0.032, zoom = b.par(0);
        final float amp = b.par(1), detail = b.par(2), spread = b.par(3);
        gl(c0, -150f * spread, 0.6f, 0.45f);
        gl(c1, 10f * spread, 0.9f, 0.78f);
        gl(c2, 0f, 0.95f, 0.58f);
        gl(c3, 40f * spread, 1f, 0.66f);
        gl(c4, 0f, 0.25f, 0.8f);
        final float[][] cs = {c0, c1, c2, c3, c4};
        for (int i = 0; i < 5; i++) {
            Backdrop.toned(cs[i], cs[i]);
        }
        for (int i = 0; i < 5; i++) {
            float[] p = cs[i], q = cs[(i + 1) % 5];
            for (int c = 0; c < 3; c++) {
                pal[i * 6 + c] = p[c];
                pal[i * 6 + 3 + c] = (p[c] + q[c]) * 0.5f;
            }
        }
        for (int j = 0; j <= SNY; j++) {
            for (int i = 0; i <= SNX; i++) {
                double sx = (i / (double) SNX - 0.5) * ASP * zoom, sy = (j / (double) SNY - 0.5) * zoom;
                sq[j * (SNX + 1) + i] = 4.5f + amp * ((1f - detail) * gn(sx, sy - t1) + detail * gn(2.0 * sx, 2.0 * sy + t2));
            }
        }
        b.mode(Backdrop.OPAQUE);
        bandE = Math.min(0.45f, Math.max(0.004f, Math.min(0.03f, 7f / H)) * Math.max(1f, b.par(4)));   // 一般的坡度下約 0.8 個像素（×「邊緣柔和」）
        float cw = W / SNX, ch = H / SNY;
        for (int j = 0; j < SNY; j++) {
            for (int i = 0; i < SNX; i++) {
                int p = j * (SNX + 1) + i;
                float x0 = i * cw, y0 = j * ch, x1 = (i + 1) * cw, y1 = (j + 1) * ch;
                float qa = sq[p], qb = sq[p + 1], qc = sq[p + SNX + 2], qd = sq[p + SNX + 1];
                band(x0, y0, qa, x1, y0, qb, x1, y1, qc);
                band(x0, y0, qa, x1, y1, qc, x0, y1, qd);
            }
        }
    }

    /** 一個三角形（地形值 q 在裡面是線性的）：沿著整數的色階分界切成幾片，每片的頂點顏色照 q 給。 */
    private void band(float ax, float ay, float aq, float bx, float by, float bq, float cx, float cy, float cq) {
        float lo = Math.min(aq, Math.min(bq, cq)), hi = Math.max(aq, Math.max(bq, cq));
        // 分界兩側的漸層半寬 e 整個畫面用同一個值：相鄰三角形在共用的邊上切在完全相同的點，不會有縫
        final float e = bandE;
        if (Math.ceil(lo - e) > Math.floor(hi + e)) {
            // 整個三角形在同一階裡（絕大多數）：不用切，三個頂點同一個顏色
            if (!b.room(3, 3)) return;
            int ci = (Math.max(-2, Math.min(10, (int) Math.floor(lo))) + 10) % 10 * 3;
            int v = b.vert(ax, ay, pal[ci], pal[ci + 1], pal[ci + 2], 1f);
            b.vert(bx, by, pal[ci], pal[ci + 1], pal[ci + 2], 1f);
            b.vert(cx, cy, pal[ci], pal[ci + 1], pal[ci + 2], 1f);
            b.tri(v, v + 1, v + 2);
            return;
        }
        float[] cur = poly[0];
        cur[0] = ax; cur[1] = ay; cur[2] = aq; cur[3] = bx; cur[4] = by; cur[5] = bq; cur[6] = cx; cur[7] = cy; cur[8] = cq;
        int n = 3, which = 0;
        int n0 = (int) Math.ceil(lo - e), n1 = (int) Math.floor(hi + e);
        for (int k = n0; k <= n1 && e > 1e-5f; k++) {
            for (int side = 0; side < 2; side++) {
                float th = side == 0 ? k - e : k + e;
                if (th <= lo || th >= hi) continue;
                float[] below = poly[2], above = poly[1 - which];
                int nb = clip(cur, n, th, true, below);
                if (nb >= 3) emit(below, nb, e);
                n = clip(cur, n, th, false, above);
                cur = above;
                which = 1 - which;
                if (n < 3) return;
            }
        }
        emit(cur, n, e);
    }

    /** 留下多邊形 q < th（below）或 q > th 的那一半。 */
    private static int clip(float[] src, int n, float th, boolean below, float[] dst) {
        int m = 0;
        for (int i = 0; i < n; i++) {
            int a = i * 3, bb = ((i + 1) % n) * 3;
            float qa = src[a + 2], qb = src[bb + 2];
            boolean ia = below ? qa <= th : qa >= th, ibn = below ? qb <= th : qb >= th;
            if (ia) {
                dst[m] = src[a]; dst[m + 1] = src[a + 1]; dst[m + 2] = qa;
                m += 3;
            }
            if (ia != ibn) {
                // 一律從 q 較小的那一端內插：同一條邊不管從哪個三角形切，算出來的點一個位元都不差
                int lo = qa < qb ? a : bb, hi = qa < qb ? bb : a;
                float s = (th - src[lo + 2]) / (src[hi + 2] - src[lo + 2]);
                dst[m] = src[lo] + (src[hi] - src[lo]) * s; dst[m + 1] = src[lo + 1] + (src[hi + 1] - src[lo + 1]) * s; dst[m + 2] = th;
                m += 3;
            }
        }
        return m / 3;
    }

    private void emit(float[] p, int n, float e) {
        if (!b.room(n, (n - 2) * 3)) return;
        int first = b.vn;
        for (int i = 0; i < n; i++) {
            float q = p[i * 3 + 2];
            int k = Math.round(q);
            float d = q - k;
            int i0, i1;
            float m;
            if (d <= -e) { i0 = i1 = k - 1; m = 0f; }
            else if (d >= e) { i0 = i1 = k; m = 0f; }
            else { i0 = k - 1; i1 = k; m = (d + e) / (2f * e); }
            i0 = (Math.max(-2, Math.min(10, i0)) + 10) % 10 * 3;
            i1 = (Math.max(-2, Math.min(10, i1)) + 10) % 10 * 3;
            b.vert(p[i * 3], p[i * 3 + 1], pal[i0] + (pal[i1] - pal[i0]) * m, pal[i0 + 1] + (pal[i1 + 1] - pal[i0 + 1]) * m,
                    pal[i0 + 2] + (pal[i1 + 2] - pal[i0 + 2]) * m, 1f);
        }
        for (int i = 1; i < n - 1; i++) b.tri(first, first + i, first + i + 1);
    }
}
