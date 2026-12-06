package com.snellglass.tv;

/**
 * 粒子類背景：星空銀河、深海。外觀參照琉璃 Launcher 的同名背景重新寫成。
 * 星點、微粒都是四個頂點的小圓點（原生解析度、次像素定位）；大片的柔光算進底色那一層的頂點顏色。
 */
final class BgParticles {
    private static final float LW = Backdrop.LW, LH = Backdrop.LH;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3];

    BgParticles(Backdrop b) {
        this.b = b;
        seedStars();
    }

    /** GL 環境重建：貼圖沒了，要重新生成、上傳。 */
    void reset() {
        nebulaReady = false;
        nebulaAsked = false;
        nebulaPending = null;
    }

    void build(int style) {
        if (style == Backdrop.GALAXY) galaxy();
        else deepsea();
    }

    private float[] c(float[] out, float dh, float s, float l) {
        float[] r = b.hslV(dh, s, l);
        out[0] = r[0];
        out[1] = r[1];
        out[2] = r[2];
        return out;
    }

    private static float h(int a, int bb) {
        return BgVector.hash01(a, bb);
    }

    private static float exp(float x) {
        return (float) Math.exp(x);
    }

    private static float sin(double x) {
        return (float) Math.sin(x);
    }

    private static float frac(double v) {
        return (float) (v - Math.floor(v));
    }

    // ---------------------------------------------------------------- 星空銀河

    private static final float ANG = (float) Math.toRadians(-24.0), CA = (float) Math.cos(ANG), SA = (float) Math.sin(ANG);
    // 星點照「星星數量」的上限（1.5 倍）備好；預設只畫前面原本那 1900／520 顆抽出來的
    private static final int NCLOUD = 1900, NFIELD = 520, NCLOUD_ALL = 2850, NFIELD_ALL = 780, NET = 36, BRIGHT = 14;
    private static final float[] CLOUD_ALPHA = {0f, 0.24f, 0.36f, 0.56f}, FIELD_ALPHA = {0.18f, 0.3f, 0.48f, 0.75f};
    private final float[] clX = new float[NCLOUD_ALL], clY = new float[NCLOUD_ALL], clA = new float[NCLOUD_ALL];
    private final float[] fdX = new float[NFIELD_ALL], fdY = new float[NFIELD_ALL], fdA = new float[NFIELD_ALL];
    private int nCloud, nCloudDef;
    private float starR = 1.05f;
    private final float[] netX = new float[NET], netY = new float[NET];

    /** 中線的彎曲：星點與星雲貼圖用同一條。 */
    private static float bend(float u) {
        return 7f * sin(u * 5.1f) + 4f * sin(u * 11.3f + 1f);
    }

    /**
     * 星點位置只算一次。銀河的星在「銀河自己的座標」裡抽樣（垂直方向近似常態分佈、越靠中線越密、中段較厚），
     * 再轉 -24° 到畫面上；最暗的一組不畫（太淡的點散在銀河裡像灰塵）。
     */
    private void seedStars() {
        nCloud = 0;
        for (int i = 0; i < NCLOUD_ALL; i++) {
            if (i == NCLOUD) nCloudDef = nCloud;
            float x = h(i, 101) * LW * 1.3f - LW * 0.15f;
            float g = h(i, 102) + h(i, 103) + h(i, 104) + h(i, 105) - 2f;
            float u = (x + LW * 0.15f) / (LW * 1.3f), q = (u - 0.55f) / 0.25f;
            float thick = 0.1f + 0.07f * exp(-q * q);
            float y = LH * 0.5f + bend((x - LW / 2f) / (LW * 1.15f) + 0.5f) + g * LH * thick;
            int bucket = Math.min(3, (int) (Math.pow(h(i, 106), 2.2) * 4));
            if (CLOUD_ALPHA[bucket] <= 0f) continue;
            float dx = x - LW / 2f, dy = y - LH / 2f;
            clX[nCloud] = LW / 2f + dx * CA - dy * SA;
            clY[nCloud] = LH / 2f + dx * SA + dy * CA;
            clA[nCloud++] = CLOUD_ALPHA[bucket];
        }
        for (int i = 0; i < NFIELD_ALL; i++) {
            fdA[i] = FIELD_ALPHA[Math.min(3, (int) (Math.pow(h(i, 111), 2.6) * 4))];
            fdX[i] = h(i, 112) * LW * 1.1f - LW * 0.05f;
            fdY[i] = h(i, 113) * LH;
        }
    }

    // ---- 星雲貼圖：碎形雜訊生成一次（背景執行緒），之後每格只是底色那一層多取一次貼圖
    private static final int TW = 400, TH = 225;
    private static final float MARGIN = 0.05f;
    private volatile byte[] nebulaPending;
    private boolean nebulaAsked, nebulaReady;

    private static float nhash(int x, int y, int seed) {
        int v = x * 374761393 + y * 668265263 + seed * 1442695041;
        v = (v ^ (v >>> 13)) * 1274126177;
        return ((v ^ (v >>> 16)) & 0xFFFFFF) / 16777216f;
    }

    static float noise(float x, float y, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float fx = x - xi, fy = y - yi, ux = fx * fx * (3f - 2f * fx), uy = fy * fy * (3f - 2f * fy);
        float a = nhash(xi, yi, seed), bb = nhash(xi + 1, yi, seed), cc = nhash(xi, yi + 1, seed), d = nhash(xi + 1, yi + 1, seed);
        float top = a + (bb - a) * ux;
        return top + (cc + (d - cc) * ux - top) * uy;
    }

    static float fbm(float x, float y, int octaves, int seed) {
        float sum = 0f, amp = 0.5f, f = 1f, norm = 0f;
        for (int o = 0; o < octaves; o++) {
            sum += amp * noise(x * f, y * f, seed + o * 17);
            norm += amp;
            amp *= 0.55f;
            f *= 2.03f;
        }
        return sum / norm;
    }

    /**
     * 銀河不是幾團光：沿著一條帶子、密度由中線往外遞減的雲團（碎形雜訊），被彎彎曲曲的暗塵帶切開；
     * 核心偏暖、外圍偏冷，飽和度很低。貼圖涵蓋畫面的 110%（視差移動時邊緣不露空）。
     */
    private static byte[] buildNebula() {
        float[] lum = new float[TW * TH], warm = new float[TW * TH];
        for (int j = 0; j < TH; j++) {
            for (int i = 0; i < TW; i++) {
                float lx = -LW * MARGIN + (i + 0.5f) / TW * LW * (1f + 2f * MARGIN);
                float ly = -LH * MARGIN + (j + 0.5f) / TH * LH * (1f + 2f * MARGIN);
                float dx = lx - LW / 2f, dy = ly - LH / 2f;
                float along = dx * CA + dy * SA, across = -dx * SA + dy * CA;
                float u = along / (LW * 1.15f) + 0.5f;
                float v = across - bend(u);
                float q = (u - 0.55f) / 0.24f, core = exp(-q * q);
                float thick = LH * (0.075f + 0.07f * core);
                float prof = exp(-(v / thick) * (v / thick));
                float cloud = fbm(along * 0.022f, across * 0.05f, 5, 11);
                float fine = fbm(along * 0.09f, across * 0.12f, 3, 29);
                float d = prof * (0.25f + 1.15f * cloud * cloud) * (0.75f + 0.5f * fine);
                float w2 = v / (thick * 2.6f);
                d += 0.18f * exp(-w2 * w2) * (0.6f + 0.8f * fbm(along * 0.015f, across * 0.03f, 3, 47));
                float laneV = (v - 5f * (fbm(along * 0.03f, 0f, 3, 61) - 0.5f) * 2f) / (thick * 0.35f);
                float dust = exp(-laneV * laneV) * Math.max(0f, fbm(along * 0.045f, across * 0.1f, 4, 73) - 0.35f) * 2.4f;
                lum[j * TW + i] = d * (1f - Math.min(0.9f, dust));
                warm[j * TW + i] = core * prof;
            }
        }
        float[] tmp = new float[TW * TH];
        for (int pass = 0; pass < 2; pass++) {   // 輕微暈開兩次
            System.arraycopy(lum, 0, tmp, 0, lum.length);
            for (int j = 1; j < TH - 1; j++) {
                for (int i = 1; i < TW - 1; i++) {
                    int p = j * TW + i;
                    lum[p] = (4f * tmp[p] + 2f * (tmp[p - 1] + tmp[p + 1] + tmp[p - TW] + tmp[p + TW])
                            + tmp[p - TW - 1] + tmp[p - TW + 1] + tmp[p + TW - 1] + tmp[p + TW + 1]) / 16f;
                }
            }
        }
        byte[] px = new byte[TW * TH * 3];
        for (int p = 0; p < TW * TH; p++) {
            float l = Math.min(1f, lum[p] * 0.55f), wm = warm[p];
            px[p * 3] = (byte) (Math.min(1f, l * (0.86f + 0.14f * wm)) * 255f + 0.5f);
            px[p * 3 + 1] = (byte) (Math.min(1f, l * (0.86f + 0.04f * wm)) * 255f + 0.5f);
            px[p * 3 + 2] = (byte) (Math.min(1f, l * (0.95f - 0.2f * wm)) * 255f + 0.5f);
        }
        return px;
    }

    private void star(float x, float y, float a, float[] col) {
        b.ca[0] = col[0] * a;
        b.ca[1] = col[1] * a;
        b.ca[2] = col[2] * a;
        b.ca[3] = a;
        b.dot(x, y, starR);
    }

    private void galaxy() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        float par = -(b.fx - 0.5f), parY = -(b.fy - 0.5f);
        final float many = Math.max(0f, Math.min(1.5f, b.par(0))), neb = b.par(2), netA = b.par(3), every = Math.max(1f, b.par(4));
        starR = 1.05f * b.par(1);
        // 數量 1 以下：原本的星抽掉一部分；1 以上：再加上多備的
        final int nc = many <= 1f ? Math.round(nCloudDef * many) : nCloudDef + Math.round((nCloud - nCloudDef) * (many - 1f) * 2f);
        final int nf = many <= 1f ? Math.round(NFIELD * many) : NFIELD + Math.round((NFIELD_ALL - NFIELD) * (many - 1f) * 2f);
        if (!nebulaAsked) {
            nebulaAsked = true;
            if (Backdrop.KEEP) {
                nebulaPending = buildNebula();
            } else {
                Thread th = new Thread(() -> nebulaPending = buildNebula(), "nebula");
                th.setPriority(Thread.MIN_PRIORITY);
                th.start();
            }
        }
        if (nebulaPending != null) {
            b.setAux(nebulaPending, TW, TH);
            nebulaPending = null;
            nebulaReady = true;
        }
        // 銀河在很遠的地方：視差很小
        float gx = par * W * 0.02f;

        // 深空（幾乎全黑、帶一點主色）＋ 星雲貼圖，一層畫完
        c(c0, -10f, 0.5f, 0.018f);
        c(c1, 14f, 0.55f, 0.045f);
        float[] tint = b.hslV(0f, 0.5f, 0.72f);
        for (int i = 0; i < 3; i++) b.auxTint[i] = nebulaReady ? (1f + (tint[i] - 1f) * 0.3f) * neb : 0f;
        b.mode(Backdrop.TEXADD);
        b.vignette(0.35f);
        final int nx = 32, ny = 18;
        float gvx = LW * 0.3f, gvy = LH, gl = (gvx * gvx + gvy * gvy) * k;
        int first = b.vn;
        for (int j = 0; j <= ny; j++) {
            for (int i = 0; i <= nx; i++) {
                float x = W * i / (float) nx, y = H * j / (float) ny;
                float m = Math.max(0f, Math.min(1f, (x * gvx + y * gvy) / gl));
                int o = b.vert(x, y, c0[0] + (c1[0] - c0[0]) * m, c0[1] + (c1[1] - c0[1]) * m, c0[2] + (c1[2] - c0[2]) * m, 1f) * Backdrop.VSZ;
                b.va[o + 5] = b.keep(x, y);
                b.va[o + 6] = ((x - gx) / W + MARGIN) / (1f + 2f * MARGIN);
                b.va[o + 7] = (y / H + MARGIN) / (1f + 2f * MARGIN);
            }
        }
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int a = first + j * (nx + 1) + i;
                b.quad(a, a + 1, a + nx + 2, a + nx + 1);
            }
        }

        // 星點：銀河裡的細星（偏暖的白）跟著星雲，滿天的星（偏冷的白）視差稍大
        b.mode(Backdrop.SPRITE);
        Backdrop.hsl(40f, 0.15f, 0.9f, c2);
        for (int i = 0; i < nc; i++) star(clX[i] * k + gx, clY[i] * k, clA[i], c2);
        Backdrop.hsl(220f, 0.1f, 0.92f, c2);
        float fpx = par * W * 0.04f, fpy = parY * H * 0.02f;
        for (int i = 0; i < nf; i++) star(fdX[i] * k + fpx, fdY[i] * k + fpy, fdA[i], c2);

        b.mode(Backdrop.BLEND);
        // 少數亮星的柔光
        for (int i = 0; i < BRIGHT; i++) {
            Backdrop.hsl(h(i, 124) > 0.6f ? 30f : 215f, 0.35f, 0.85f, c2);
            b.ringColor(0, c2, 0.17f, true);
            b.ringColor(1, c2, 0.17f * 0.61f, true);
            b.ringColor(2, c2, 0.17f * 0.14f, true);
            b.ringColor(3, c2, 0f, true);
            b.disc(h(i, 121) * W + fpx, h(i, 122) * H + fpy, 2.6f * k, 12, 0.33f, 0.66f);
        }
        // 星座網：緩慢漂移的星點，彼此靠近時連出極細的線、遠離時淡去
        for (int i = 0; i < NET; i++) {
            netX[i] = (h(i, 41) * 1.2f - 0.1f) * W + 22f * k * sin(t * (0.05 + 0.07 * h(i, 43)) + i * 1.7) + fpx * 1.5f;
            netY[i] = h(i, 42) * H + 16f * k * sin(t * (0.04 + 0.06 * h(i, 44)) + i * 2.3) + fpy * 1.5f;
        }
        b.colA(-6f, 0.35f, 0.8f, 1f, true);
        System.arraycopy(b.ca, 0, b.cb, 0, 4);
        float maxD = W * 0.17f;
        for (int i = 0; i < NET && netA > 0f; i++) {
            for (int j = i + 1; j < NET; j++) {
                float dx = netX[i] - netX[j], dy = netY[i] - netY[j];
                if (Math.abs(dx) > maxD || Math.abs(dy) > maxD) continue;
                float dist = (float) Math.sqrt(dx * dx + dy * dy);
                if (dist > maxD) continue;
                float wave = 0.5f + 0.5f * sin(t * 0.3 + (i * 7 + j * 13) * 0.37);
                float a = (float) Math.pow(1f - dist / maxD, 1.6) * netA * wave;
                if (a < 0.015f) continue;
                b.seg(netX[i], netY[i], netX[j], netY[j], 1f, a, a);
            }
        }
        // 流星：約每 12 秒（可調）有四分之三的機會劃過一道
        double ph = t / every;
        int cyc = (int) Math.floor(ph);
        float u = (float) (ph - cyc) * every;
        if (u < 0.9f && h(cyc, 51) > 0.25f) {
            float p = u / 0.9f, x0 = W * (0.2f + 0.6f * h(cyc, 52)), y0 = H * (0.05f + 0.3f * h(cyc, 53));
            float dxs = W * 0.28f, dys = H * 0.16f, hx = x0 + dxs * p, hy = y0 + dys * p;
            b.ca[0] = b.ca[1] = b.ca[2] = b.cb[0] = b.cb[1] = b.cb[2] = 1f;
            b.ca[3] = b.cb[3] = 0f;
            b.seg(hx - dxs * 0.22f, hy - dys * 0.22f, hx, hy, 0.7f * k, 0f, 0.7f * sin(p * Math.PI));
        }

        b.mode(Backdrop.SPRITE);
        b.colA(-6f, 0.25f, 0.9f, 1f, true);
        final float[] ca = b.ca;
        float nr = ca[0], ng = ca[1], nb = ca[2];
        for (int i = 0; i < NET; i++) {
            float tw = 0.6f * (0.6f + 0.4f * sin(t * (0.8 + h(i, 45)) + i));
            ca[0] = nr * tw; ca[1] = ng * tw; ca[2] = nb * tw;
            b.dot(netX[i], netY[i], 1.2f);
        }
        // 會閃爍的亮星核心
        for (int i = 0; i < BRIGHT; i++) {
            float tw = 0.9f * (0.6f + 0.4f * sin(t * (0.7 + 1.5 * h(i, 123)) + i * 2.3));
            Backdrop.hsl(h(i, 124) > 0.6f ? 30f : 215f, 0.2f, 0.95f, c2);
            ca[0] = c2[0] * tw; ca[1] = c2[1] * tw; ca[2] = c2[2] * tw; ca[3] = 0f;
            b.dot(h(i, 121) * W + fpx, h(i, 122) * H + fpy, 1.6f);
        }
    }

    // ---------------------------------------------------------------- 深海

    private static final float[] RAY_T = {0.42f, 0.46f, 0.5f, 0.5833f, 0.6667f, 0.75f, 0.875f, 1f},
            RAY_A = {0f, 0.5f, 1f, 0.8f, 0.6f, 0.4f, 0.2f, 0f};
    private final float[] glow = new float[7 * 4], shade = new float[4 * 3];

    /** 只有光影：水面透下的體積光、水面附近晃動的柔光、緩慢飄過的陰影、懸浮微粒。 */
    private void deepsea() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        float par = -(b.fx - 0.5f);
        final float rayA = b.par(0), rayW = b.par(1), glowA = b.par(3), shadeA = b.par(4);
        final int motes = Math.max(0, Math.min(100, Math.round(b.par(2))));
        // 水面附近晃動的光：幾團很大的柔光各自漂移、明暗起伏。直接算進底色那一層
        int ng = 0;
        for (int i = 0; i < 7; i++) {
            float a = glowA * (0.45f + 0.55f * sin(t * (0.35 + 0.4 * h(i, 26)) + i * 2.0));
            if (a < 0.01f) continue;
            glow[ng * 4] = (h(i, 21) * 1.3f - 0.15f) * W + 30f * k * sin(t * (0.11 + 0.08 * h(i, 22)) + i) + par * W * 0.06f;
            glow[ng * 4 + 1] = H * 0.14f * h(i, 23) + 5f * k * sin(t * (0.17 + 0.1 * h(i, 24)) + i * 1.3);
            glow[ng * 4 + 2] = (70f + 70f * h(i, 25)) * k;
            glow[ng++ * 4 + 3] = a;
        }
        // 水深：上方透光、往下越深越暗
        c(c0, -14f, 0.75f, 0.2f);
        c(c1, -6f, 0.8f, 0.11f);
        c(c2, 4f, 0.85f, 0.045f);
        c(c3, 10f, 0.85f, 0.018f);
        float[] gc = b.hslV(-12f, 0.35f, 0.82f);
        float gr = gc[0], gg = gc[1], gb = gc[2];
        b.mode(Backdrop.OPAQUE);
        b.vignette(0.34f);
        final int nx = 64, ny = 40;
        int first = b.vn;
        for (int j = 0; j <= ny; j++) {
            float f = j / (float) ny, m;
            float[] p, q;
            if (f < 0.3f) { p = c0; q = c1; m = f / 0.3f; }
            else if (f < 0.7f) { p = c1; q = c2; m = (f - 0.3f) / 0.4f; }
            else { p = c2; q = c3; m = (f - 0.7f) / 0.3f; }
            float r0 = p[0] + (q[0] - p[0]) * m, g0 = p[1] + (q[1] - p[1]) * m, b0 = p[2] + (q[2] - p[2]) * m, y = H * f;
            for (int i = 0; i <= nx; i++) {
                float x = W * i / (float) nx, a = 0f;
                for (int g = 0; g < ng; g++) {
                    float dx = (x - glow[g * 4]) / glow[g * 4 + 2], dy = (y - glow[g * 4 + 1]) / (glow[g * 4 + 2] * 0.45f), d2 = dx * dx + dy * dy;
                    if (d2 < 1f) a += glow[g * 4 + 3] * exp(-4.5f * d2);
                }
                b.vert(x, y, r0 + gr * a, g0 + gg * a, b0 + gb * a, 1f);
            }
        }
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int a = first + j * (nx + 1) + i;
                b.quad(a, a + 1, a + nx + 2, a + nx + 1);
            }
        }

        // 體積光：從水面上方很遠處斜斜灑下的寬光帶，橫向與縱向都柔和漸淡，沒有邊界
        b.mode(Backdrop.BLEND_DITHER);
        float sx = W * 0.5f + (b.fx - 0.5f) * W * 0.05f, sy = -H * 1.1f, len = (H - sy) * 1.25f;
        for (int i = 0; i < 16; i++) {
            float h1 = h(i, 11), h2 = h(i, 12), h3 = h(i, 13), h4 = h(i, 14);
            float deg = (-26f + 52f * (i + h1) / 16f) + 2.2f * sin(t * (0.07 + 0.06 * h2) + i * 1.3);
            double rad = Math.toRadians(deg);
            float dirX = -(float) Math.sin(rad), dirY = (float) Math.cos(rad);
            float w = (18f + 110f * h2 * h2) * k * 0.5f * rayW;
            float flicker = 0.55f + 0.45f * sin(t * (0.25 + 0.45 * h3) + i * 2.7) * sin(t * (0.11 + 0.2 * h4) + i);
            float q = (sx + (H * 0.5f - sy) * dirX / dirY - b.fx * W) / (W * 0.4f);
            float a = (0.07f + 0.17f * (1f - h2) * h3 + 0.07f * exp(-q * q)) * flicker * rayA;
            if (a < 0.012f || !b.room(24, 84)) continue;
            b.colA(-10f + 14f * (h4 - 0.5f), 0.42f, 0.78f, 1f, true);
            int v0 = b.vn;
            for (int r = 0; r < RAY_T.length; r++) {
                float px = sx + dirX * len * RAY_T[r], py = sy + dirY * len * RAY_T[r];
                b.va(px - dirY * w, py + dirX * w, 0f);
                b.va(px, py, RAY_A[r] * a);
                b.va(px + dirY * w, py - dirX * w, 0f);
            }
            for (int r = 0; r < RAY_T.length - 1; r++) {
                int v = v0 + r * 3;
                b.quad(v, v + 1, v + 4, v + 3);
                b.quad(v + 1, v + 2, v + 5, v + 4);
            }
        }

        // 緩慢飄過的陰影（水面的起伏遮住一部分光）：把前面所有頂點的顏色乘暗
        for (int i = 0; i < 4; i++) {
            shade[i * 3] = frac(h(i, 31) + t * 0.006 * (1.0 + h(i, 32))) * W * 1.6f - W * 0.3f;
            shade[i * 3 + 1] = H * (0.15f + 0.35f * h(i, 33));
            shade[i * 3 + 2] = W * (0.18f + 0.12f * h(i, 34));
        }
        final float[] va = b.va;
        for (int v = 0, o = 0; v < b.vn; v++, o += Backdrop.VSZ) {
            float m = 1f;
            for (int i = 0; i < 4; i++) {
                float dx = va[o] - shade[i * 3], dy = va[o + 1] - shade[i * 3 + 1], rr = shade[i * 3 + 2], d2 = (dx * dx + dy * dy) / (rr * rr);
                if (d2 < 1f) m *= 1f - shadeA * exp(-4.5f * d2);
            }
            va[o + 2] *= m; va[o + 3] *= m; va[o + 4] *= m;
        }

        // 懸浮微粒（海雪）：慢慢往下飄；近的大、亮、飄得快、視差大
        b.mode(Backdrop.SPRITE);
        for (int p = 0; p < motes; p++) {
            float d = 0.2f + 0.8f * h(p, 5);
            float x = frac(h(p, 1) + t * 0.004 * (h(p, 6) - 0.5)) * W * 1.2f - W * 0.1f + par * W * 0.12f * d;
            float y = frac(h(p, 2) + t * (0.006 + 0.014 * d)) * (H + 10f * k) - 5f * k;
            b.colA(-8f, 0.3f, 0.8f, 0.1f + 0.28f * d * (1f - y / H * 0.6f), false);
            b.dot(x, y, (0.4f + 1.1f * d) * k);
        }
    }
}
