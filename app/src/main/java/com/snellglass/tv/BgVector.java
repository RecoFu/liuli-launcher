package com.snellglass.tv;

import java.util.Random;

/**
 * 向量類背景：每一格在 CPU 把形狀排成三角形（含反鋸齒邊條），顏色算進頂點。
 * 外觀參照琉璃 Launcher 的同名背景重新寫成；尺寸用 480×270 的邏輯單位，乘上 k 換成像素。
 */
final class BgVector {
    private static final float LW = Backdrop.LW, LH = Backdrop.LH;
    private static final float TAU = (float) Backdrop.TAU;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3];

    BgVector(Backdrop b) {
        this.b = b;
        seedBokeh();
        seedMesh(12);
        seedContour();
    }

    void build(int style) {
        switch (style) {
            case Backdrop.BOKEH: bokeh(); break;
            case Backdrop.WAVES: waves(); break;
            case Backdrop.TRIANGLES: triangles(); break;
            case Backdrop.DOTS: dots(); break;
            case Backdrop.TRAILS: trails(); break;
            case Backdrop.CONTOUR: contour(); break;
            case Backdrop.BEAMS: beams(); break;
            case Backdrop.SOLID: solid(); break;
            default: black(); break;
        }
    }

    private float[] c(float[] out, float dh, float s, float l) {
        float[] r = b.hslV(dh, s, l);
        out[0] = r[0];
        out[1] = r[1];
        out[2] = r[2];
        return out;
    }

    static float hash01(int a, int bb) {
        int x = a * 374761393 + bb * 668265263;
        x = (x ^ (x >>> 13)) * 1274126177;
        return ((x ^ (x >>> 16)) & 0xFFFFFF) / 16777216f;
    }

    private static float exp(float x) {
        return (float) Math.exp(x);
    }

    private static float sin(double x) {
        return (float) Math.sin(x);
    }

    private static float cos(double x) {
        return (float) Math.cos(x);
    }

    // ---------------------------------------------------------------- 折線帶

    private final float[] xs = new float[64], ys = new float[64], ms = new float[64], ts = new float[64];

    /**
     * 一條連續的折線帶（接點共用頂點，沒有重疊也沒有縫）：中心往兩側 [hi] 像素內是全亮，到 [ho] 像素淡出到 0。
     * 每個點的亮度是 ms[i] × [gain]，顏色在 A、B 之間用 ts[i] 內插。
     */
    private void strip(int n, float hi, float ho, float gain) {
        if (!b.room(n * 4, (n - 1) * 18)) return;
        int first = b.vn;
        for (int i = 0; i < n; i++) {
            int p = Math.max(i - 1, 0), q = Math.min(i + 1, n - 1);
            float dx = xs[q] - xs[p], dy = ys[q] - ys[p], len = (float) Math.sqrt(dx * dx + dy * dy);
            float nx = len > 1e-4f ? -dy / len : 0f, ny = len > 1e-4f ? dx / len : 1f;
            float m = ms[i] * gain, t = ts[i], x = xs[i], y = ys[i];
            b.vab(x + nx * ho, y + ny * ho, t, 0f);
            b.vab(x + nx * hi, y + ny * hi, t, m);
            b.vab(x - nx * hi, y - ny * hi, t, m);
            b.vab(x - nx * ho, y - ny * ho, t, 0f);
        }
        for (int i = 0; i < n - 1; i++) {
            int a = first + i * 4;
            for (int e = 0; e < 3; e++) b.quad(a + e, a + e + 1, a + e + 5, a + e + 4);
        }
    }

    // ---------------------------------------------------------------- 光斑

    // 原本的 83 個之外多備 50 個小光斑，「光斑數量」調到 1 以上才畫
    private static final int NB0 = 83, NBX = 50, NB = NB0 + NBX, HSZ = 14;   // 一個大光暈：x, y, 半徑, 兩個色標位置, 三組顏色
    private final float[] bX = new float[NB], bY = new float[NB], bN = new float[NB], bR = new float[NB],
            bH = new float[NB], bA = new float[NB], bPar = new float[NB], bRank = new float[NB];
    private final float[] halo = new float[8 * HSZ];

    /**
     * 照相機散景的景深關係：近度 n 越大，散景圓越大、越柔、單位面積越暗，視差也越大。
     * 近度偏向遠方抽樣：遠處的小光點很多，近處的大光斑很少，再加幾個極大、極淡的光暈。
     */
    private void seedBokeh() {
        Random rnd = new Random(7);
        final float[][] s = new float[NB][];
        for (int i = 0; i < 78; i++) {
            float n = (float) Math.pow(rnd.nextFloat(), 2.1);
            float r = (1.3f + 46f * n * n + 6f * n) * (0.75f + 0.5f * rnd.nextFloat());
            s[i] = new float[]{rnd.nextFloat() * LW * 1.5f - LW * 0.25f, rnd.nextFloat() * LH * 1.1f - LH * 0.05f, n, r,
                    (rnd.nextFloat() - 0.5f) * 70f, 0.5f + 0.5f * rnd.nextFloat(), hash01(i, 77) * 0.999f};
        }
        for (int i = 78; i < NB0; i++) {
            float n = 0.9f + 0.1f * rnd.nextFloat();
            s[i] = new float[]{rnd.nextFloat() * LW * 1.6f - LW * 0.3f, rnd.nextFloat() * LH, n, 85f + 75f * rnd.nextFloat(),
                    (rnd.nextFloat() - 0.5f) * 50f, 0.7f + 0.3f * rnd.nextFloat(), 0f};
        }
        // 多備的小光斑用另一組亂數：原本那些的位置不變。最後一欄是「數量調到多少才出現」
        Random rx = new Random(71);
        for (int i = NB0; i < NB; i++) {
            float n = (float) Math.pow(rx.nextFloat(), 2.1);
            float r = (1.3f + 46f * n * n + 6f * n) * (0.75f + 0.5f * rx.nextFloat());
            s[i] = new float[]{rx.nextFloat() * LW * 1.5f - LW * 0.25f, rx.nextFloat() * LH * 1.1f - LH * 0.05f, n, r,
                    (rx.nextFloat() - 0.5f) * 70f, 0.5f + 0.5f * rx.nextFloat(), 1f + 0.6f * (i - NB0) / NBX};
        }
        java.util.Arrays.sort(s, (p, q) -> Float.compare(p[2], q[2]));   // 由遠到近畫
        for (int i = 0; i < NB; i++) {
            bX[i] = s[i][0]; bY[i] = s[i][1]; bN[i] = s[i][2]; bR[i] = s[i][3]; bH[i] = s[i][4]; bA[i] = s[i][5]; bRank[i] = s[i][6];
            bPar[i] = 0.03f + 0.5f * (float) Math.pow(bN[i], 1.4);
        }
    }

    private final float[] driftX = new float[NB], driftY = new float[NB];

    private void bokeh() {
        final float W = b.W, H = b.H, k = b.k, fx = b.fx, fy = b.fy, pulse = b.pulse;
        final float count = b.par(0), size = b.par(1), bright = b.par(2), spread = b.par(3);
        // 微微的飄動：焦點停下來後光斑也不是完全靜止。每個光斑各自的相位與週期（二十到四十秒繞一圈），
        // 近的（視差大的）飄得多一點；最快每秒幾個像素，背景降頻時也看不出一格一格
        for (int i = 0; i < NB; i++) {
            float amp = 4f + 14f * bPar[i], w = 0.16f + 0.14f * hash01(i, 31), ph = i * 2.399f;
            driftX[i] = amp * sin((b.at * w + ph) % Backdrop.TAU);
            driftY[i] = amp * 0.7f * cos((b.at * w * 0.83 + ph * 1.7) % Backdrop.TAU);
        }
        // 極大、極淡的光暈（半徑三百像素以上、沒有光圈邊）直接算進底色那一層：疊上去畫的話每個都是大半個螢幕的混色
        int nh = 0;
        for (int i = 0; i < NB; i++) {
            if (bR[i] < 84f) continue;
            float n = bN[i], par = bPar[i], r = bR[i] * (1f + pulse * (0.03f + 0.07f * n));
            float a = bA[i] * (0.62f / (1f + r * 0.055f)) * bright, soft = 0.55f + 0.4f * n, hh = bH[i] * spread;
            int o = nh * HSZ;
            halo[o] = (bX[i] + driftX[i] - (fx - 0.5f) * LW * par) * k;
            halo[o + 1] = (bY[i] + driftY[i] - (fy - 0.5f) * LH * par * 0.45f) * k;
            halo[o + 2] = r * k;
            halo[o + 3] = 1f - soft * 0.45f;
            halo[o + 4] = 1f - soft * 0.18f;
            float[] c = b.hslV(hh, 0.9f, 0.62f);
            halo[o + 5] = c[0] * a * 0.8f; halo[o + 6] = c[1] * a * 0.8f; halo[o + 7] = c[2] * a * 0.8f;
            c = b.hslV(hh, 0.9f, 0.60f);
            halo[o + 8] = c[0] * a * 0.75f; halo[o + 9] = c[1] * a * 0.75f; halo[o + 10] = c[2] * a * 0.75f;
            c = b.hslV(hh, 0.9f, 0.66f);
            halo[o + 11] = c[0] * a * 0.8f; halo[o + 12] = c[1] * a * 0.8f; halo[o + 13] = c[2] * a * 0.8f;
            nh++;
        }
        // 底層：漸層 ＋ 焦點光暈 ＋ 暗角，再把大光暈加進同一層的頂點顏色
        final int nxg = 64, nyg = 36;
        int first = b.base(c(c0, -8f, 0.7f, 0.04f), c(c1, 14f, 0.8f, 0.10f), LW * 0.25f, LH, LW * 0.55f, 0.09f, 0.42f, nxg, nyg);
        final float[] va = b.va;
        for (int j = 0; j <= nyg; j++) {
            for (int i = 0; i <= nxg; i++) {
                int vo = (first + j * (nxg + 1) + i) * Backdrop.VSZ;
                float x = va[vo], y = va[vo + 1], r = 0f, g = 0f, bl = 0f;
                for (int h = 0; h < nh; h++) {
                    int o = h * HSZ;
                    float hr = halo[o + 2], dx = x - halo[o], dy = y - halo[o + 1], d2 = dx * dx + dy * dy;
                    if (d2 >= hr * hr) continue;
                    float d = (float) Math.sqrt(d2) / hr, f1 = halo[o + 3], f2 = halo[o + 4];
                    if (d < f1) {
                        float u = d / f1;
                        r += halo[o + 5] + (halo[o + 8] - halo[o + 5]) * u;
                        g += halo[o + 6] + (halo[o + 9] - halo[o + 6]) * u;
                        bl += halo[o + 7] + (halo[o + 10] - halo[o + 7]) * u;
                    } else if (d < f2) {
                        float u = (d - f1) / (f2 - f1);
                        r += halo[o + 8] + (halo[o + 11] - halo[o + 8]) * u;
                        g += halo[o + 9] + (halo[o + 12] - halo[o + 9]) * u;
                        bl += halo[o + 10] + (halo[o + 13] - halo[o + 10]) * u;
                    } else {
                        float u = 1f - (d - f2) / (1f - f2);
                        r += halo[o + 11] * u; g += halo[o + 12] * u; bl += halo[o + 13] * u;
                    }
                }
                float m = b.keep(x, y);
                va[vo + 2] += r * m; va[vo + 3] += g * m; va[vo + 4] += bl * m;
            }
        }

        b.mode(Backdrop.BLEND);
        for (int i = 0; i < NB; i++) {
            if (bR[i] >= 84f || bRank[i] >= count) continue;
            float n = bN[i], par = bPar[i], hh = bH[i] * spread;
            float cx = (bX[i] + driftX[i] - (fx - 0.5f) * LW * par) * k, cy = (bY[i] + driftY[i] - (fy - 0.5f) * LH * par * 0.45f) * k;
            float r = bR[i] * size * (1f + pulse * (0.03f + 0.07f * n));
            float a = bA[i] * (0.62f / (1f + r * 0.055f)) * bright;   // 單位面積亮度隨大小下降
            float rp = r * k;
            int seg = Math.max(10, Math.min(64, Math.round((float) Math.sqrt(bR[i] * size * 1.3f * k) * 4f) & ~1));
            if (r < 2.2f) {
                // 最遠的小光點：實心，外緣留一個像素反鋸齒
                float[] c = b.hslV(hh, 0.85f, 0.72f);
                b.ringColor(0, c, a, true);
                b.ringColor(1, c, a, true);
                b.ringColor(2, c, a, true);
                b.ringColor(3, c, 0f, true);
                float ro = rp + 0.75f, fin = Math.max(0.1f, (rp - 0.75f) / ro);
                b.disc(cx, cy, ro, seg, fin * 0.5f, fin);
            } else {
                // 邊緣柔和度：遠的幾乎是實心、近的很軟；光圈邊（散景特有的一圈稍亮）只在中近景
                float soft = 0.55f + 0.4f * n;
                float rim = n > 0.15f ? 0.35f * (1f - n * 0.6f) : 0f;
                b.ringColor(0, b.hslV(hh, 0.9f, 0.62f), a * 0.8f, true);
                b.ringColor(1, b.hslV(hh, 0.9f, 0.60f), a * (0.75f + rim * 0.4f), true);
                b.ringColor(2, b.hslV(hh, 0.9f, 0.66f), a * (0.8f + rim), true);
                b.ringColor(3, b.rgb, 0f, true);
                b.disc(cx, cy, rp, seg, 1f - soft * 0.45f, 1f - soft * 0.18f);
            }
        }
    }

    // ---------------------------------------------------------------- 流線浪潮

    /** 三層半透明的浪，浪頂在焦點的位置被壓下去一個缺口；各層以不同速度慢慢橫移。 */
    private void waves() {
        final float W = b.W, H = b.H;
        b.base(c(c0, -8f, 0.7f, 0.06f), c(c1, 14f, 0.8f, 0.15f), LW * 0.25f, LH, 0f, 0f, 0.35f, 32, 18);
        b.mode(Backdrop.BLEND_DITHER);
        final int n = 160;
        final float high = b.par(0), dens = b.par(1), dip = b.par(2), spread = b.par(3);
        float cx = (b.fx + (b.sfx - b.fx) * 0.6f) * W, sig = W * 0.16f;   // 凹陷的位置慢半拍跟上
        for (int i = 0; i < 3; i++) {
            float y0 = H * (0.56f + i * 0.13f), a = H * (0.07f - i * 0.012f) * (1f + b.pulse * 0.18f) * high
                    * (1f + 0.3f * sin((b.at * 0.07 * (i + 1) + i * 2.3) % Backdrop.TAU));   // 浪高各層自己慢慢起伏
            float fq = TAU * (0.7f + i * 0.25f) * dens;
            float ph = b.sfx * 1.4f * (i + 1) + (float) ((b.at * 0.22 * (1 + i * 0.45)) % Backdrop.TAU);
            // 第二組較短、反方向走的浪疊上去：浪形不再是整齊的正弦，會有大有小、時聚時散
            float a2 = a * 0.4f, f2 = fq * 2.3f, p2 = i * 1.3f - b.sfx * 2f + (float) ((b.at * 0.31 * (1 + i * 0.3)) % Backdrop.TAU);
            b.colA((-14f + i * 10f) * spread, 0.9f, 0.3f + i * 0.06f, 0.62f, false);
            b.colB((18f + i * 8f) * spread, 0.85f, 0.4f + i * 0.04f, 0.5f, false);
            int first = b.vn;
            for (int j = 0; j <= n; j++) {
                float t = j / (float) n, x = t * W;
                float e = exp(-(x - cx) * (x - cx) / (2f * sig * sig));
                float y = y0 + a * sin(t * fq + ph) + a2 * sin(t * f2 - p2) - a * dip * e;
                float slope = a * cos(t * fq + ph) * fq / W + a2 * cos(t * f2 - p2) * f2 / W + a * dip * e * (x - cx) / (sig * sig);
                float f = 0.5f * (float) Math.sqrt(1f + slope * slope);   // 垂直方向量的半個像素邊條
                b.vab(x, y - f, t, 0f);
                b.vab(x, y + f, t, 1f);
                b.vab(x, H, t, 1f);
            }
            for (int j = 0; j < n; j++) {
                int v = first + j * 3;
                b.quad(v, v + 3, v + 4, v + 1);
                b.quad(v + 1, v + 4, v + 5, v + 2);
            }
        }
    }

    // ---------------------------------------------------------------- 幾何三角

    private static final int MCM = 19, MRM = 14;   // 陣列照最密的 16×11 格配（四周各多鋪一格）；預設 12×8 格
    private final float[] mx = new float[MCM * MRM], my = new float[MCM * MRM], mz = new float[MCM * MRM],
            sx = new float[MCM * MRM], sy = new float[MCM * MRM], zz = new float[MCM * MRM];
    private int MC, MR, meshCols;
    private float triCon = 1f;

    /** 橫向 [cols] 格、直向是它的三分之二。「三角密度」改了才重排（幾百個點，很快）。 */
    private void seedMesh(int cols) {
        int rows = Math.round(cols * 2f / 3f);
        meshCols = cols;
        MC = cols + 3;
        MR = rows + 3;
        float cw = LW / cols, ch = LH / rows;
        Random rnd = new Random(11);
        for (int j = 0; j < MR; j++) {
            for (int i = 0; i < MC; i++) {
                int y = j - 1, x = i - 1, p = j * MC + i;
                mx[p] = (x + ((y & 1) == 1 ? 0.5f : 0f) + (rnd.nextFloat() - 0.5f) * 0.55f) * cw;
                my[p] = (y + (rnd.nextFloat() - 0.5f) * 0.55f) * ch;
                mz[p] = rnd.nextFloat() * 14f;
            }
        }
    }

    /** 低多邊形曲面：焦點把附近的頂點頂起來、往外推開，每個面依法線打光。 */
    private void triangles() {
        final float k = b.k, pulse = b.pulse;
        int cols = Math.max(8, Math.min(16, Math.round(b.par(0))));
        if (cols != meshCols) seedMesh(cols);
        final float lift = b.par(1), wob = b.par(2);
        triCon = b.par(3);
        float lx = b.fx * LW, ly = b.fy * LH, sig = LW * 0.22f;
        for (int p = 0; p < MC * MR; p++) {
            float dx = mx[p] - lx, dy = (my[p] - ly) * 1.2f;
            float e = exp(-(dx * dx + dy * dy) / (sig * sig));
            zz[p] = mz[p] + 4f * wob * sin(b.at * 0.45 + p * 2.4) + (lift + 22f * pulse) * e;
            float push = 0.42f * e * (1f + 0.6f * pulse);
            sx[p] = mx[p] + dx * push + sin(my[p] * 0.045f + b.fx * 9f) * 5f * pulse;
            sy[p] = my[p] + (my[p] - ly) * push * 0.8f - zz[p] * 0.5f + cos(mx[p] * 0.04f + b.fx * 7f) * 4f * pulse;
        }
        b.clear(b.hslV(0f, 0.75f, 0.07f));
        b.vignette(0.38f);
        for (int pass = 0; pass < 2; pass++) {
            // 先畫不透明的面，再沿每條邊疊一條半透明的細線：兩個面的顏色在接縫互相滲一點，邊緣就不是鋸齒
            b.mode(pass == 0 ? Backdrop.OPAQUE : Backdrop.BLEND);
            for (int j = 0; j < MR - 1; j++) {
                for (int i = 0; i < MC - 1; i++) {
                    int p0 = j * MC + i, p1 = p0 + 1, p2 = p0 + MC, p3 = p2 + 1;
                    if (((j - 1) & 1) == 1) {
                        face(p0, p1, p3, lx, ly, pass);
                        face(p0, p3, p2, lx, ly, pass);
                    } else {
                        face(p0, p1, p2, lx, ly, pass);
                        face(p1, p3, p2, lx, ly, pass);
                    }
                }
            }
        }
    }

    private void face(int a, int bb, int cc, float lx, float ly, int pass) {
        final float k = b.k;
        float ux = sx[bb] - sx[a], uy = sy[bb] - sy[a], uz = zz[bb] - zz[a];
        float vx = sx[cc] - sx[a], vy = sy[cc] - sy[a], vz = zz[cc] - zz[a];
        float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        if (nz < 0f) { nx = -nx; ny = -ny; nz = -nz; }
        float len = Math.max(1e-4f, (float) Math.sqrt(nx * nx + ny * ny + nz * nz));
        float shade = Math.max(0f, (nx * -0.36f + ny * -0.55f + nz * 0.75f) / len);
        float cx = (sx[a] + sx[bb] + sx[cc]) / 3f, cy = (sy[a] + sy[bb] + sy[cc]) / 3f;
        float d = (float) Math.hypot(cx - lx, (cy - ly) * 1.2f) / LW;
        float near = exp(-d * d * 8f);
        float l = 0.04f + 0.2f * triCon * shade * shade * shade * (0.4f + 0.6f * near) + 0.04f * near;
        float ax = sx[a] * k, ay = sy[a] * k, bx = sx[bb] * k, by = sy[bb] * k, qx = sx[cc] * k, qy = sy[cc] * k;
        if (pass == 0) {
            if (!b.room(3, 3)) return;
            b.colA((shade - 0.75f) * 24f + d * 10f, 0.75f, l, 1f, false);
            int v = b.va(ax, ay, 1f);
            b.va(bx, by, 1f);
            b.va(qx, qy, 1f);
            b.tri(v, v + 1, v + 2);
        } else {
            b.colA((shade - 0.75f) * 24f + d * 10f, 0.75f, l, 0.5f, false);
            System.arraycopy(b.ca, 0, b.cb, 0, 4);
            b.seg(ax, ay, bx, by, 1.2f, 1f, 1f);
            b.seg(bx, by, qx, qy, 1.2f, 1f, 1f);
            b.seg(qx, qy, ax, ay, 1.2f, 1f, 1f);
        }
    }

    // ---------------------------------------------------------------- 波點圓圈

    /** 蜂巢排列的圓點，大小是焦點附近的亮區乘上一道慢慢掃過的波；後面一層很淡的小點有一點視差。 */
    private void dots() {
        final float W = b.W, H = b.H, k = b.k;
        b.base(c(c0, -8f, 0.7f, 0.06f), c(c1, 14f, 0.8f, 0.15f), LW * 0.25f, LH, LW * 0.45f, 0.2f, 0.4f, 64, 36);
        b.mode(Backdrop.SPRITE);
        float lx = b.fx * LW, ly = b.fy * LH;
        float ph = b.fx * 6f + (float) ((b.at * 0.5) % Backdrop.TAU);
        b.colA(14f, 0.6f, 0.62f, 0.1f, false);
        for (float y = 6f; y < LH; y += 20f) {
            for (float x = 6f + ((int) (y / 20f) % 2) * 10f - (b.fx - 0.5f) * 10f; x < LW; x += 20f) b.dot(x * k, y * k, 1.1f * k);
        }
        // 圓點的大小跟著間距等比例縮放（再乘「圓點大小」）
        final float sp = Math.max(6f, b.par(0)), rs = b.par(1) * sp / 12f, wv = b.par(2), sf = 5f / (b.par(3) * b.par(3));
        for (float y = sp / 2f; y < LH + sp; y += sp * 0.866f) {
            for (float x = ((int) (y / (sp * 0.866f)) % 2) * sp / 2f; x < LW + sp; x += sp) {
                float d = (float) Math.hypot(x - lx, (y - ly) * 1.15f) / LW;
                float spot = exp(-d * d * sf);
                float wave = 0.5f + 0.5f * sin(x * 0.045f + y * 0.03f - ph);
                float r = Math.min(sp * 0.48f, (0.35f + 4.4f * (0.6f * spot + wv * wave * (0.35f + 0.65f * spot)) * (1f + b.pulse * 0.15f)) * rs);   // 再大也不碰到隔壁
                b.colA(d * 30f - 6f, 0.8f, 0.55f + 0.12f * spot, 0.14f + 0.5f * spot, false);
                b.dot(x * k, y * k, r * k);
            }
        }
    }

    // ---------------------------------------------------------------- 光軌

    private static final int TRAIL_SEG = 40;

    /** 十四條（可調）橫越畫面的光軌（三次貝茲曲線），被焦點吸過去；每條畫兩次：一條寬而淡的光暈、一條細而亮的芯。 */
    private void trails() {
        final float W = b.W, H = b.H, k = b.k;
        c(c0, 0f, 0.6f, 0.035f);
        b.base(c0, c0, 1f, 0f, LW * 0.5f, 0.12f, 0.4f, 64, 36);
        b.mode(Backdrop.BLEND);
        float lx = b.fx * W, ly = b.fy * H, ox = b.fx - 0.5f, oy = b.fy - 0.5f, ext = 40f * k;
        final int count = Math.max(1, Math.min(24, Math.round(b.par(0))));
        final float wide = b.par(1), halo = b.par(2), attract = b.par(3), spread = b.par(4);
        final float gap = count == 14 ? 0.066f : 0.924f / count;   // 左端照數量平均分佈在畫面高度裡
        for (int i = 0; i < count; i++) {
            float drift = H * 0.03f * sin(b.at * (0.17 + 0.03 * (i % 5)) + i * 1.3);
            // 停著的時候中段也各自慢慢起伏
            float sw1 = H * 0.045f * sin(b.at * (0.11 + 0.02 * (i % 4)) + i * 2.1), sw2 = H * 0.045f * cos(b.at * (0.09 + 0.025 * (i % 3)) + i * 0.7);
            float yl = H * (0.06f + i * gap) + ox * H * 0.38f * sin(i * 1.1f + 0.5f) + oy * H * 0.2f + drift;
            float yr = H * (0.02f + ((i * 7) % 14) * 0.068f) - ox * H * 0.38f * cos(i * 0.9f) + oy * H * 0.12f - drift;
            float wob = b.pulse * 3f * k * sin(i * 2.7f);
            float pull = (0.28f + 0.18f * sin(i * 1.7f)) * attract;
            float c1x = W * 0.3f + (lx - W * 0.3f) * pull * 0.6f, c1y = yl + (ly - yl) * pull + wob + sw1;
            float c2x = W * 0.7f + (lx - W * 0.7f) * pull * 0.6f, c2y = yr + (ly - yr) * pull - wob + sw2;
            float hOff = sin(i * 1.9f) * 26f * spread, thick = (0.7f + ((i * 5) % 7) * 0.28f) * k * wide;
            float peak = 0.55f + 0.2f * b.pulse;
            b.colA(hOff, 0.95f, 0.7f, 1f, true);
            b.colB(hOff + 15f, 0.9f, 0.6f, 1f, true);
            for (int j = 0; j <= TRAIL_SEG; j++) {
                float t = j / (float) TRAIL_SEG, u = 1f - t;
                xs[j] = u * u * u * -ext + 3f * u * u * t * c1x + 3f * u * t * t * c2x + t * t * t * (W + ext);
                ys[j] = u * u * u * yl + 3f * u * u * t * c1y + 3f * u * t * t * c2y + t * t * t * yr;
                float g = (xs[j] + ext) / (W + 2f * ext);
                ms[j] = peak * Math.max(0f, 1f - Math.abs(2f * g - 1f));   // 兩端淡出
                ts[j] = Math.max(0f, 2f * g - 1f);
            }
            if (halo > 0f) strip(TRAIL_SEG + 1, thick * 0.6f, thick * 2.4f, halo);
            strip(TRAIL_SEG + 1, Math.max(0f, thick * 0.5f - 0.5f), thick * 0.5f + 0.5f, 1f);
        }
    }

    // ---------------------------------------------------------------- 等高線

    private static final int CNX = 80, CNY = 45, NLEV = 24;   // 最多幾條等高線（預設間距 0.12 時是 16 條）
    private static final float[][] BUMPS = {{0.12f, 0.2f, 0.7f, 0.22f}, {0.85f, 0.25f, 0.55f, 0.2f}, {0.7f, 0.85f, 0.6f, 0.25f},
            {0.25f, 0.9f, 0.45f, 0.2f}, {0.5f, 0.45f, -0.35f, 0.3f}};
    private final float[] bump = new float[CNX * CNY], field = new float[CNX * CNY], levCol = new float[NLEV * 4];
    private final float[] cp = new float[8];

    private void seedContour() {
        for (int j = 0; j < CNY; j++) {
            for (int i = 0; i < CNX; i++) {
                float x = i * LW / (CNX - 1), y = j * LH / (CNY - 1), v = 0f;
                for (float[] m : BUMPS) {
                    float dx = x - m[0] * LW, dy = y - m[1] * LH, s = m[3] * LW;
                    v += m[2] * exp(-(dx * dx + dy * dy) / (s * s));
                }
                bump[j * CNX + i] = v;
            }
        }
    }

    /** 地形圖：幾座固定的小丘加上焦點那一座會移動的山，每 0.12 一條等高線，每四條一條粗的。 */
    private void contour() {
        final float W = b.W, H = b.H, k = b.k;
        b.base(c(c0, -8f, 0.7f, 0.06f), c(c1, 14f, 0.8f, 0.15f), LW * 0.25f, LH, LW * 0.5f, 0.16f, 0.4f, 64, 36);
        b.mode(Backdrop.BLEND);
        float cw = W / (CNX - 1), ch = H / (CNY - 1);
        final float gap = Math.max(0.05f, b.par(0)), wide = b.par(1), peak = b.par(2);
        final int nlev = Math.max(1, Math.min(NLEV, (int) (1.95f / gap)));
        float lx = b.fx * W, ly = b.fy * H, sf = W * (b.par(3) + 0.02f * b.pulse);
        for (int j = 0; j < CNY; j++) {
            for (int i = 0; i < CNX; i++) {
                float dx = i * cw - lx, dy = (j * ch - ly) * 1.15f;
                field[j * CNX + i] = peak * exp(-(dx * dx + dy * dy) / (sf * sf)) + bump[j * CNX + i];
            }
        }
        for (int li = 0; li < nlev; li++) {
            float lev = 0.08f + gap * li;
            c(c0, lev * 26f, 0.85f, 0.38f + lev * 0.16f);
            float a = 0.22f + Math.min(0.5f, lev * 0.25f);
            levCol[li * 4] = c0[0] * a; levCol[li * 4 + 1] = c0[1] * a; levCol[li * 4 + 2] = c0[2] * a; levCol[li * 4 + 3] = a;
        }
        final float[] px = cp;
        for (int j = 0; j < CNY - 1; j++) {
            for (int i = 0; i < CNX - 1; i++) {
                float fa = field[j * CNX + i], fb = field[j * CNX + i + 1];
                float fc = field[(j + 1) * CNX + i + 1], fd = field[(j + 1) * CNX + i];
                float lo = Math.min(Math.min(fa, fb), Math.min(fc, fd)), hi = Math.max(Math.max(fa, fb), Math.max(fc, fd));
                int l0 = Math.max(0, (int) Math.ceil((lo - 0.08f) / gap)), l1 = Math.min(nlev - 1, (int) Math.floor((hi - 0.08f) / gap));
                float x0 = i * cw, y0 = j * ch;
                for (int li = l0; li <= l1; li++) {
                    float lev = 0.08f + gap * li;
                    int n = 0;
                    if ((fa - lev) * (fb - lev) < 0f) { px[n++] = x0 + cw * (lev - fa) / (fb - fa); px[n++] = y0; }
                    if ((fb - lev) * (fc - lev) < 0f) { px[n++] = x0 + cw; px[n++] = y0 + ch * (lev - fb) / (fc - fb); }
                    if ((fd - lev) * (fc - lev) < 0f) { px[n++] = x0 + cw * (lev - fd) / (fc - fd); px[n++] = y0 + ch; }
                    if ((fa - lev) * (fd - lev) < 0f) { px[n++] = x0; px[n++] = y0 + ch * (lev - fa) / (fd - fa); }
                    if (n < 4) continue;
                    System.arraycopy(levCol, li * 4, b.ca, 0, 4);
                    System.arraycopy(levCol, li * 4, b.cb, 0, 4);
                    float w = (li % 4 == 0 ? 1.3f : 0.7f) * k * wide;
                    b.seg(px[0], px[1], px[2], px[3], w, 1f, 1f);
                    if (n == 8) b.seg(px[4], px[5], px[6], px[7], w, 1f, 1f);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 光束

    /** 粗細不一的垂直光束：各自呼吸、左右飄移，往焦點聚攏；寬的光帶中間有一條更亮的細芯。 */
    private void beams() {
        final float W = b.W, H = b.H, k = b.k;
        final double t = b.at;
        b.base(c(c0, -10f, 0.6f, 0.025f), c(c1, 10f, 0.7f, 0.06f), 0f, LH, LW * 0.45f, 0.08f, 0.3f, 64, 36);
        b.mode(Backdrop.BLEND_DITHER);
        float lx = b.fx * W;
        final int count = Math.max(1, Math.min(90, Math.round(b.par(0))));
        final float wide = b.par(1), bright = b.par(2), spread = b.par(3), sway = b.par(4);
        for (int i = 0; i < count; i++) {
            float h1 = hash01(i, 1), h2 = hash01(i, 2), h3 = hash01(i, 3), h4 = hash01(i, 4);
            float base = h1 * W * 1.3f - W * 0.15f;
            float w = (0.75f + 10f * (float) Math.pow(h2, 3.2)) * k * wide;   // 大多數是細線，少數是寬的光帶
            float q = (base - lx) / (W * 0.3f), pull = 0.22f * exp(-q * q);
            float x = base + (lx - base) * pull + 7f * k * sway * sin(t * (0.12 + 0.22 * h3) + i * 1.9) - (b.fx - 0.5f) * W * 0.08f * (1f - h2);
            float breathe = 0.5f + 0.5f * sin(t * (0.25 + 0.55 * h4) + i * 2.1);
            q = (x - lx) / (W * 0.28f);
            float a = (0.22f + 0.5f * breathe * breathe) * (0.62f + 0.55f * exp(-q * q)) * (0.6f + 0.4f * (1f - h2)) * bright;
            float yc = H * (0.5f + 0.22f * sin(t * (0.1 + 0.15 * h3) + i));
            float span = H * (0.55f + 0.45f * h4), hOff = (h3 - 0.5f) * 80f * spread;
            b.colA(hOff, 0.93f, 0.59f, 1f, true);
            beam(x, yc, w, span, a);
            if (w > 4f * k) {
                b.colA(hOff, 0.6f, 0.8f, 1f, true);
                beam(x, yc, w * 0.24f, span * 0.8f, a * 0.42f);
            }
        }
    }

    private static final float[] BEAM_Y = {-1f, -0.4f, 0f, 0.4f, 1f}, BEAM_A = {0f, 0.55f, 1f, 0.55f, 0f};

    /** 一條光束：橫向中間亮、兩側淡出；直向中間最亮、兩端淡出。 */
    private void beam(float x, float yc, float w, float span, float a) {
        if (x + w < 0f || x - w > b.W || !b.room(20, 72)) return;
        if (w < 2f) { a *= w / 2f; w = 2f; }
        float ho = w * 0.5f, hi = Math.min(w * 0.2f, ho - 1f);
        int first = b.vn;
        for (int r = 0; r < 5; r++) {
            float y = yc + BEAM_Y[r] * span, m = BEAM_A[r] * a;
            b.va(x - ho, y, 0f);
            b.va(x - hi, y, m);
            b.va(x + hi, y, m);
            b.va(x + ho, y, 0f);
        }
        for (int r = 0; r < 4; r++) {
            int v = first + r * 4;
            for (int e = 0; e < 3; e++) b.quad(v + e, v + e + 1, v + e + 5, v + e + 4);
        }
    }

    // ---------------------------------------------------------------- 純色、純黑

    private void solid() {
        final float bright = b.par(0), spread = b.par(3);
        b.base(c(c0, -6f * spread, 0.55f, 0.09f * bright), c(c1, 10f * spread, 0.6f, 0.16f * bright), LW * 0.4f, LH, LW * 0.6f, b.par(1), b.par(2), 64, 36);
    }

    /** 幾乎全黑，只有畫面下緣外面一團跟著焦點左右移動的光。 */
    private void black() {
        final float W = b.W, H = b.H;
        b.mode(Backdrop.OPAQUE);
        float[] g = b.hslV(0f, 0.9f, 0.45f);
        float gr = g[0], gg = g[1], gb = g[2], gx = b.fx * W, gy = H * 1.1f, rr = W * 0.45f;
        final int nx = 64, ny = 36;
        int first = b.vn;
        for (int j = 0; j <= ny; j++) {
            for (int i = 0; i <= nx; i++) {
                float x = W * i / (float) nx, y = H * j / (float) ny;
                float r = 2f / 255f, gn = 2f / 255f, bl = 4f / 255f;
                float d = (float) Math.hypot(x - gx, y - gy);
                if (d < rr) {
                    float a = 0.35f * (1f - d / rr);
                    r += (gr - r) * a; gn += (gg - gn) * a; bl += (gb - bl) * a;
                }
                b.vert(x, y, r, gn, bl, 1f);
            }
        }
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int a = first + j * (nx + 1) + i;
                b.quad(a, a + 1, a + nx + 2, a + nx + 1);
            }
        }
    }
}
