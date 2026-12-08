package com.snellglass.tv;

import java.util.Random;

/**
 * 流體類背景：水彩暈染、液態以太。外觀參照琉璃 Launcher 的同名背景重新寫成。
 * 水彩的每一滴是一片跟著邊界走的放射狀網格（邊界就是網格的邊，原生解析度下是清楚的水痕），用乘法疊在紙上；
 * 液態以太是一小格真的流體模擬，結果直接變成頂點顏色（不經過 8 位元的小圖）。
 */
final class BgFluid {
    private static final float ASP = 16f / 9f;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3];

    BgFluid(Backdrop b) {
        this.b = b;
    }

    void build(int style) {
        if (style == Backdrop.WATERCOLOR) watercolor();
        else ether();
    }

    private static float smooth(float a, float bb, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (bb - a)));
        return t * t * (3f - 2f * t);
    }

    // ---------------------------------------------------------------- 水彩暈染

    private static final int ND = 6, ACTIVE = 4, WC_ANG = 80;
    private static final float RETIRE = 1.5f, LIFE = 38f, GROW_TAU = 2.6f, MIN_GAP = 0.7f;
    private static final float[] WC_FR = {0f, 0.25f, 0.5f, 0.75f}, WC_E = {-0.2f, -0.14f, -0.1f, -0.07f, -0.039f};
    private static final int PNX = 84, PNY = 48;
    private final float[] dX = new float[ND], dY = new float[ND], dHue = new float[ND], dRmax = new float[ND], dSeed = new float[ND],
            dBirth = new float[ND], dRetire = new float[ND];
    private final float[] paper = new float[(PNX + 1) * (PNY + 1)];
    private final Random rnd = new Random(0x5EED);
    private double wcClk, wcLast = Double.NaN;
    private float lastSpawn = -1e6f, nextAmbient;
    private boolean wcStarted;

    {
        for (int i = 0; i < ND; i++) {
            dBirth[i] = -1e6f;
            dRetire[i] = 1e9f;
        }
        // 紙的紋理：很淡的低頻明暗，加上四角稍暗
        for (int j = 0; j <= PNY; j++) {
            for (int i = 0; i <= PNX; i++) {
                float u = i / (float) PNX, v = j / (float) PNY;
                paper[j * (PNX + 1) + i] = (0.95f + 0.07f * BgParticles.noise(u * 12f, v * 7f, 3))
                        * (1f - 0.35f * ((u - 0.5f) * (u - 0.5f) + (v - 0.5f) * (v - 0.5f)));
            }
        }
    }

    /** 這一滴目前的濃度（0＝看不到）：淡入 × 稀釋 × 壽命尾聲的淡出 × 被擠掉時的快速淡出。 */
    private float density(int i, float at) {
        float age = at - dBirth[i];
        if (age < 0f || age > LIFE) return 0f;
        return Math.min(1f, age / 0.3f) * (1f - 0.55f * smooth(0f, 30f, age)) * (1f - smooth(LIFE * 0.68f, LIFE, age))
                * (1f - Math.max(0f, Math.min(1f, (at - dRetire[i]) / RETIRE)));
    }

    private boolean active(int i, float at) {
        float age = at - dBirth[i];
        return age >= 0f && age < LIFE * 0.68f && dRetire[i] > at;
    }

    private void spawn(float at, float px, float py, float hue, boolean big) {
        int n = 0, oldest = -1;
        for (int i = 0; i < ND; i++) {
            if (active(i, at)) {
                n++;
                if (oldest < 0 || dBirth[i] < dBirth[oldest]) oldest = i;
            }
        }
        if (n >= ACTIVE && oldest >= 0) dRetire[oldest] = at;   // 活躍的滿了：最老的那一滴開始快速淡出
        int k = 0;
        float best = Float.MAX_VALUE;
        for (int i = 0; i < ND; i++) {                           // 放進目前最淡的位置
            float d = active(i, at) ? 2f + density(i, at) : density(i, at);
            if (d < best) { best = d; k = i; }
        }
        dX[k] = px; dY[k] = py; dHue[k] = hue;
        dRmax[k] = (big ? 0.26f : 0.16f) + rnd.nextFloat() * 0.1f;
        dSeed[k] = rnd.nextInt(64);
        dBirth[k] = at;
        dRetire[k] = 1e9f;
        lastSpawn = at;
    }

    /**
     * 玻璃撞到邊界時，在那裡滴下一滴目前主色的顏料，在水裡慢慢暈開；平常每隔幾秒在附近自己滴一滴鄰近色。
     * 顏料是濾光片（紙色 × 顏料的透光色），兩滴重疊的地方自然變深；邊緣有一圈乾掉後較深的水痕。
     */
    private float wcPx, wcPy, wcDropX, wcDropY;

    private void watercolor() {
        final float W = b.W, H = b.H;
        double d = Double.isNaN(wcLast) ? 0.0 : b.at - wcLast;
        wcLast = b.at;
        wcClk += Math.max(0.0, Math.min(0.25, d));
        if (wcClk > 4096.0) {                                    // 單精度才夠用：整批往回挪
            wcClk -= 4096.0; lastSpawn -= 4096f; nextAmbient -= 4096f;
            for (int i = 0; i < ND; i++) {
                dBirth[i] -= 4096f;
                if (dRetire[i] < 1e8f) dRetire[i] -= 4096f;
            }
        }
        float at = (float) wcClk;
        final float size = b.par(0), AMBIENT_EVERY = Math.max(1f, b.par(1)), thick = b.par(2), rim = b.par(3), hueRange = b.par(4);
        // 位置也決定顏色：畫面左右、上下各偏一點色相，滴在不同地方的顏料顏色不一樣
        final float posHue = ((b.fx - 0.5f) * 1.2f + (b.fy - 0.5f) * 0.6f) * hueRange;
        // 焦點移到新的地方、停下來了：在那裡滴一滴（等停下來才滴，連續經過好幾格不會一路滴）
        boolean still = Math.abs(b.fx - wcPx) + Math.abs(b.fy - wcPy) < 0.0015f;
        wcPx = b.fx;
        wcPy = b.fy;
        boolean arrived = still && Math.abs(b.fx - wcDropX) + Math.abs(b.fy - wcDropY) > 0.07f && at - lastSpawn >= 1.2f;
        if (!wcStarted) {
            wcStarted = true;
            spawn(at, b.fx, b.fy, b.hue + posHue, true);
            wcDropX = b.fx;
            wcDropY = b.fy;
            nextAmbient = at + AMBIENT_EVERY;
        } else if ((b.bounced && at - lastSpawn >= MIN_GAP) || arrived) {
            spawn(at, b.fx, b.fy, b.hue + posHue, true);
            wcDropX = b.fx;
            wcDropY = b.fy;
            nextAmbient = at + AMBIENT_EVERY + rnd.nextFloat() * 4f;
        } else if (at >= nextAmbient) {
            float ang = rnd.nextFloat() * 6.2832f, dist = 0.12f + rnd.nextFloat() * 0.22f;
            spawn(at, Math.max(0.05f, Math.min(0.95f, b.fx + (float) Math.cos(ang) * dist * 0.7f)),
                    Math.max(0.05f, Math.min(0.95f, b.fy + (float) Math.sin(ang) * dist)), b.hue + posHue + (rnd.nextFloat() - 0.5f) * hueRange, false);
            nextAmbient = at + AMBIENT_EVERY + rnd.nextFloat() * 4f;
        }

        // 紙：固定的暖灰色（不跟主色變），顏色只來自滴上去的顏料
        Backdrop.hsl(36f, 0.16f, 0.56f, c0);
        b.mode(Backdrop.OPAQUE);
        int first = b.vn;
        for (int j = 0; j <= PNY; j++) {
            for (int i = 0; i <= PNX; i++) {
                float m = paper[j * (PNX + 1) + i];
                b.vert(W * i / (float) PNX, H * j / (float) PNY, c0[0] * m, c0[1] * m, c0[2] * m, 1f);
            }
        }
        for (int j = 0; j < PNY; j++) {
            for (int i = 0; i < PNX; i++) {
                int a = first + j * (PNX + 1) + i;
                b.quad(a, a + 1, a + PNX + 2, a + PNX + 1);
            }
        }

        b.mode(Backdrop.MULTIPLY);
        float t1 = (float) ((b.at * 0.05) % 64.0), t2 = (float) ((b.at * 0.043) % 64.0), t3 = (float) ((b.at * 0.03) % 64.0),
                t4 = (float) ((b.at * 0.02) % 64.0);
        final int rows = WC_FR.length + WC_E.length + 3;
        for (int i = 0; i < ND; i++) {
            float dens = density(i, at);
            if (dens <= 0f || !b.room(WC_ANG * rows, WC_ANG * (rows - 1) * 6)) continue;
            float age = at - dBirth[i];
            // 半徑：先快後慢長大，之後每秒再蔓延一點點（不跟脈動鼓起：鼓完縮回去像突然縮小）
            float az = Math.max(0.001f, dRmax[i] * size * (1f - (float) Math.exp(-age / GROW_TAU)) + 0.0025f * age);
            Backdrop.hsl(dHue[i], Math.min(0.95f, 0.55f + 0.8f * b.sat), 0.5f, c1);
            int seed = (int) dSeed[i];
            // 邊緣：水彩的邊是乾掉時顏料聚在邊上形成的，本來就清楚（柔邊至少 1.5 個像素）；往裡一圈寬而柔的水痕
            float soft = Math.min(0.035f, Math.max(0.02f, 1.5f / (H * az)));
            first = b.vn;
            for (int a = 0; a < WC_ANG; a++) {
                int ti = a * Backdrop.CIRC / WC_ANG;
                float ux = Backdrop.COS[ti], uy = Backdrop.SIN[ti];
                // 邊界被低頻雜訊推擠成不規則的花瓣形，隨時間慢慢起伏
                float rb = 0.8f + 0.38f * BgParticles.noise(ux * 1.25f + 8f + t4, uy * 1.25f + 8f, seed);
                for (int r = 0; r < rows; r++) {
                    float e;       // 離邊界多遠（半徑的倍數，裡面是負的）
                    if (r < WC_FR.length) e = -rb + WC_FR[r] * (rb - 0.2f);
                    else if (r < WC_FR.length + WC_E.length) e = WC_E[r - WC_FR.length];
                    else e = r == rows - 3 ? -soft : r == rows - 2 ? 0f : soft * 0.8f;
                    float q = rb + e, qx = ux * q, qy = uy * q;
                    float inside = 1f - smooth(-soft, soft * 0.8f, e), re = (e + 0.039f) / 0.06f;
                    float body = 0.34f + 0.26f * BgParticles.noise(qx * 1.9f + 40f, qy * 1.9f + 40f + t3, seed + 31);
                    float kk = Math.min(1f, dens * thick * inside * Math.min(1f, body + rim * Backdrop.expn(re * re)));
                    // 水的擾動：緩慢流動的位移場把邊界和裡面的顏料帶著漂
                    float u = dX[i] + qx * az / ASP, v = dY[i] + qy * az, sx = u * ASP * 2.2f, sy = v * 2.2f;
                    u -= (BgParticles.noise(sx + t1 + 20f, sy + 23f, 7) - 0.5f) * 0.045f;
                    v -= (BgParticles.noise(sx + 31f, sy + t2 + 20f, 7) - 0.5f) * 0.045f;
                    b.vert(u * W, v * H, 1f + (c1[0] - 1f) * kk, 1f + (c1[1] - 1f) * kk, 1f + (c1[2] - 1f) * kk, 1f);
                }
            }
            for (int a = 0; a < WC_ANG; a++) {
                int p = first + a * rows, q = first + ((a + 1) % WC_ANG) * rows;
                for (int r = 0; r < rows - 1; r++) b.quad(p + r, q + r, q + r + 1, p + r + 1);
            }
        }
    }

    // ---------------------------------------------------------------- 液態以太

    private static final int FW = 80, FH = 45, FN = FW * FH;
    private float[] fu = new float[FN], fv = new float[FN], fu0 = new float[FN], fv0 = new float[FN], fd = new float[FN], fd0 = new float[FN];
    private final float[] fp = new float[FN], fdiv = new float[FN];
    private double feLast = Double.NaN;
    private float feFx = Float.NaN, feFy, feFade = 0.12f;

    /** 在 (cx, cy)（格子座標）附近把流速往 (tx, ty) 拉過去、注入顏料，半徑 [r] 格的高斯範圍。 */
    private void splat(float cx, float cy, float tx, float ty, float dye, float r, float blend) {
        int x0 = Math.max(1, Math.min(FW - 2, (int) (cx - r * 2))), x1 = Math.max(1, Math.min(FW - 2, (int) (cx + r * 2)));
        int y0 = Math.max(1, Math.min(FH - 2, (int) (cy - r * 2))), y1 = Math.max(1, Math.min(FH - 2, (int) (cy + r * 2)));
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                float dx = x - cx, dy = y - cy, w = Backdrop.expn((dx * dx + dy * dy) / (r * r));
                int i = y * FW + x;
                fu[i] += (tx - fu[i]) * w * blend;
                fv[i] += (ty - fv[i]) * w * blend;
                fd[i] = Math.min(1.5f, fd[i] + dye * w);
            }
        }
    }

    private void advect(float[] dst, float[] src, float dt) {
        for (int y = 1; y < FH - 1; y++) {
            for (int x = 1; x < FW - 1; x++) {
                int i = y * FW + x;
                float px = Math.max(0.5f, Math.min(FW - 1.5f, x - dt * fu[i])), py = Math.max(0.5f, Math.min(FH - 1.5f, y - dt * fv[i]));
                int ix = (int) px, iy = (int) py, a = iy * FW + ix;
                float sx = px - ix, sy = py - iy;
                dst[i] = (1f - sy) * ((1f - sx) * src[a] + sx * src[a + 1]) + sy * ((1f - sx) * src[a + FW] + sx * src[a + FW + 1]);
            }
        }
    }

    /** 穩定流體的一步：半拉格朗日平流 ＋ Jacobi 壓力投影，再讓流速與顏料慢慢衰減。 */
    private void step(float dt) {
        advect(fu0, fu, dt);
        advect(fv0, fv, dt);
        float[] t = fu; fu = fu0; fu0 = t;
        t = fv; fv = fv0; fv0 = t;
        for (int y = 1; y < FH - 1; y++) {
            for (int x = 1; x < FW - 1; x++) {
                int i = y * FW + x;
                fdiv[i] = -0.5f * (fu[i + 1] - fu[i - 1] + fv[i + FW] - fv[i - FW]);
                fp[i] = 0f;
            }
        }
        for (int it = 0; it < 10; it++) {
            for (int y = 1; y < FH - 1; y++) {
                for (int i = y * FW + 1, e = y * FW + FW - 1; i < e; i++) fp[i] = (fdiv[i] + fp[i - 1] + fp[i + 1] + fp[i - FW] + fp[i + FW]) * 0.25f;
            }
        }
        for (int y = 1; y < FH - 1; y++) {
            for (int x = 1; x < FW - 1; x++) {
                int i = y * FW + x;
                fu[i] -= 0.5f * (fp[i + 1] - fp[i - 1]);
                fv[i] -= 0.5f * (fp[i + FW] - fp[i - FW]);
            }
        }
        advect(fd0, fd, dt);
        t = fd; fd = fd0; fd0 = t;
        float kv = (float) Math.exp(-dt * 0.3f), kd = (float) Math.exp(-dt * feFade);
        for (int i = 0; i < FN; i++) {
            fu[i] *= kv;
            fv[i] *= kv;
            fd[i] *= kd;
        }
    }

    /**
     * 玻璃移動時沿著移動方向推流體一把、注入顏料；另外有一個看不見的指標繞著玻璃慢慢畫 8 字，讓流體一直輕輕流動。
     * 依流速在三個顏色之間取色，顏料越濃越亮。
     */
    private void ether() {
        final float W = b.W, H = b.H;
        final float stir = b.par(1), brush = Math.max(0.25f, b.par(2)), gain = b.par(3), spread = b.par(4);
        feFade = b.par(0);
        float dt = Double.isNaN(feLast) ? 1f / 30f : (float) Math.max(0.0, Math.min(0.1, b.at - feLast));
        feLast = b.at;
        if (dt > 0f) {
            float gx = b.fx * (FW - 1), gy = b.fy * (FH - 1);
            if (!Float.isNaN(feFx)) {
                float vx = (b.fx - feFx) / dt, vy = (b.fy - feFy) / dt, sp = (float) Math.sqrt(vx * vx + vy * vy);
                if (sp > 0.02f) splat(gx, gy, vx * FW * 0.9f, vy * FH * 0.9f, Math.min(1f, sp * 1.6f) * dt * 9f, 3.2f * brush, 0.6f);
            }
            feFx = b.fx;
            feFy = b.fy;
            double a = (b.at * 0.45) % Backdrop.TAU;
            float ax = Math.max(0.05f, Math.min(0.95f, b.fx + 0.22f * (float) Math.sin(a))) * (FW - 1);
            float ay = Math.max(0.05f, Math.min(0.95f, b.fy + 0.16f * (float) Math.sin(a * 2))) * (FH - 1);
            splat(ax, ay, (float) Math.cos(a) * 12f * stir, (float) Math.cos(a * 2) * 8f * stir, dt * 1.4f, 3.4f * brush, 0.18f);
            step(dt);
        }
        System.arraycopy(b.hslGl(20f, 0.6f, 0.03f), 0, c0, 0, 3);
        System.arraycopy(b.hslGl(-40f * spread, 0.9f, 0.42f), 0, c1, 0, 3);
        System.arraycopy(b.hslGl(0f, 0.95f, 0.58f), 0, c2, 0, 3);
        System.arraycopy(b.hslGl(50f * spread, 0.9f, 0.78f), 0, c3, 0, 3);
        // 色表：橫軸流速、縱軸顏料濃度。頂點只帶這兩個平滑的量，分段取色交給每個像素查表
        final float[] o = b.rgb;
        if (b.hue != lutHue || b.sat != lutSat || spread != lutSpread) {
            lutHue = b.hue;
            lutSat = b.sat;
            lutSpread = spread;
            for (int j = 0; j < LN; j++) {
                float dye = j / (LN - 1f);
                for (int i = 0; i < LN; i++) {
                    float sp = i / (LN - 1f), m1 = smooth(0f, 0.45f, sp), m2 = smooth(0.45f, 1f, sp);
                    for (int c = 0; c < 3; c++) {
                        float f = c1[c] + (c2[c] - c1[c]) * m1;
                        f += (c3[c] - f) * m2;
                        o[c] = c0[c] + (f - c0[c]) * dye;
                    }
                    Backdrop.toned(o, o);
                    for (int c = 0; c < 3; c++) lut[(j * LN + i) * 3 + c] = (byte) Math.round(255f * Math.max(0f, Math.min(1f, o[c])));
                }
            }
        }
        b.setLut(lut, LN, LN);
        // 流速與顏料先細分一次（三次 B-spline）：格子從 80×45 變成 159×89，內插出來的面是平滑的，不會看到一格一格
        for (int i = 0; i < FN; i++) {
            es[i] = Math.min(1f, (float) Math.sqrt(fu[i] * fu[i] + fv[i] * fv[i]) * 0.12f);
            ed[i] = Math.min(1f, Math.abs(fd[i]) * gain);
        }
        subdiv(es, fs);
        subdiv(ed, fdd);
        b.mode(Backdrop.RAMP);
        if (!b.room(FW2 * FH2, (FW2 - 1) * (FH2 - 1) * 6)) return;
        int first = b.vn;
        final float[] va = b.va;
        final float us = (LN - 1f) / LN, u0 = 0.5f / LN;
        for (int y = 0; y < FH2; y++) {
            for (int x = 0; x < FW2; x++) {
                int i = y * FW2 + x, q = b.vn * Backdrop.VSZ;
                va[q] = W * x / (FW2 - 1f);
                va[q + 1] = H * y / (FH2 - 1f);
                va[q + 2] = va[q + 3] = va[q + 4] = va[q + 5] = 1f;
                va[q + 6] = u0 + us * Math.max(0f, Math.min(1f, fs[i]));
                va[q + 7] = u0 + us * Math.max(0f, Math.min(1f, fdd[i]));
                b.vn++;
            }
        }
        for (int y = 0; y < FH2 - 1; y++) {
            for (int x = 0; x < FW2 - 1; x++) {
                int a = first + y * FW2 + x;
                b.quad(a, a + 1, a + FW2 + 1, a + FW2);
            }
        }
    }

    private static final int LN = 64, FW2 = FW * 2 - 1, FH2 = FH * 2 - 1;
    private final byte[] lut = new byte[LN * LN * 3];
    private float lutHue = Float.NaN, lutSat, lutSpread;
    private final float[] es = new float[FN], ed = new float[FN], fs = new float[FW2 * FH2], fdd = new float[FW2 * FH2], sub = new float[FW2 * FH];

    /** 三次 B-spline 細分一次：原格點取 (1,6,1)/8，中間點取兩邊平均。先橫向再縱向。 */
    private void subdiv(float[] src, float[] dst) {
        final float[] t = sub;
        for (int y = 0; y < FH; y++) {
            int r = y * FW, q = y * FW2;
            for (int x = 0; x < FW; x++) {
                float c = src[r + x], l = src[r + Math.max(0, x - 1)], rr = src[r + Math.min(FW - 1, x + 1)];
                t[q + x * 2] = (l + 6f * c + rr) * 0.125f;
                if (x < FW - 1) t[q + x * 2 + 1] = (c + rr) * 0.5f;
            }
        }
        for (int y = 0; y < FH; y++) {
            int up = Math.max(0, y - 1) * FW2, cur = y * FW2, dn = Math.min(FH - 1, y + 1) * FW2, q = y * 2 * FW2;
            for (int x = 0; x < FW2; x++) {
                dst[q + x] = (t[up + x] + 6f * t[cur + x] + t[dn + x]) * 0.125f;
                if (y < FH - 1) dst[q + FW2 + x] = (t[cur + x] + t[dn + x]) * 0.5f;
            }
        }
    }
}
