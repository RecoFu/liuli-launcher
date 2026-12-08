package com.snellglass.tv;

import java.util.Arrays;

/**
 * 四個參照 Paper Shaders（shaders.paper.design）外觀的背景：神經網紋、點陣軌道、細胞鑲嵌、融球。
 * 原作是逐像素的片段著色器；這裡全部改成這個引擎的做法：形狀由 CPU 用全精度算成頂點，GPU 只內插和貼圖。
 * 取色（主色、飽和度、色彩跨度）與焦點、撞邊脈動的互動也都照這裡其他背景的方式。
 */
final class BgPaper {
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3];

    BgPaper(Backdrop b) {
        this.b = b;
    }

    void build(int style) {
        if (style == Backdrop.NEURO) neuro();
        else if (style == Backdrop.ORBIT) orbit();
        else if (style == Backdrop.VORONOI) voronoi();
        else metaballs();
    }

    private float[] gl(float[] out, float dh, float s, float l) {
        float[] r = b.hslGl(dh, s, l);
        Backdrop.toned(r, out);
        return out;
    }

    private float[] cv(float[] out, float dh, float s, float l) {
        float[] r = b.hslV(dh, s, l);
        out[0] = r[0]; out[1] = r[1]; out[2] = r[2];
        return out;
    }

    /** 每格固定的亂數，0～1。 */
    private static float hash(int i, int j, int s) {
        int n = i * 374761393 + j * 668265263 + s * 1442695041;
        n = (n ^ (n >>> 13)) * 1274126177;
        n ^= n >>> 16;
        return (n & 0xFFFFFF) / 16777216f;
    }

    private static float sstep(float a, float e, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (e - a)));
        return t * t * (3f - 2f * t);
    }

    // ---------------------------------------------------------------- 神經網紋

    private static final int IT = 8, WORKERS = 2;
    // 動態解析度：背景執行緒算一張要多久就決定用哪一級（算得快就往上、跟不上或畫面掉格就往下）
    private static final int[] LVW = {256, 384, 512, 640, 800}, LVH = {144, 216, 288, 360, 450};
    private static final int FMAX = 800 * 450 * 2;
    private static final float[] SN = new float[4096], INV = new float[IT];
    private static final float SK = (float) (4096.0 / Backdrop.TAU), ROT_C = (float) Math.cos(1.0), ROT_S = (float) Math.sin(1.0);
    private static final float NORM;

    static {
        for (int i = 0; i < 4096; i++) SN[i] = (float) Math.sin(i * Backdrop.TAU / 4096.0);
        float sc = 8f, sum = 0f;
        for (int j = 0; j < IT; j++) {
            INV[j] = 1f / sc;
            sum += INV[j];
            sc *= 1.2f;
        }
        NORM = 0.5f / sum;      // 兩個分量加起來最大是 2·sum → 0～1
    }

    private final byte[] nLut = new byte[256 * 3];
    // 純量場在兩條背景執行緒上算（一格 256×144 個點、每點八層），GL 執行緒只負責上傳與畫一個四邊形
    private byte[] fBack = new byte[FMAX], fFront = new byte[FMAX];
    private final Object fLock = new Object();
    private int fJob, fLeft, jW = LVW[1], jH = LVH[1], lvl = 1, upN, slowN, hold;
    private long fNs;
    private float fSince, fPeriod = 0.05f;
    private boolean fBusy, fStarted;
    private float jT, jAsp, jFx, jFy, jZoom, jLens, jBoost;

    private void fieldWorker(int id) {
        int seen = 0;
        while (true) {
            synchronized (fLock) {
                while (fJob == seen) {
                    try { fLock.wait(); } catch (InterruptedException e) { return; }
                }
                seen = fJob;
            }
            long t0 = System.nanoTime();
            fieldRows(jH * id / WORKERS, jH * (id + 1) / WORKERS);
            long ns = System.nanoTime() - t0;
            synchronized (fLock) {
                if (ns > fNs) fNs = ns;
                fLeft--;
            }
        }
    }

    private void fieldRows(int y0, int y1) {
        final float t = jT, asp = jAsp, fxp = jFx, fyp = jFy, zoom = jZoom, lens = jLens, boost = jBoost;
        final byte[] out = fBack;
        final int FW = jW, FH = jH;
        for (int y = y0; y < y1; y++) {
            float py = (y + 0.5f) / FH - 0.5f;
            int o = y * FW * 2;
            for (int x = 0; x < FW; x++, o += 2) {
                float px = ((x + 0.5f) / FW - 0.5f) * asp;
                float dx = px - fxp, dy = py - fyp, spot = Backdrop.expn((dx * dx + dy * dy) * 7f) * lens;
                float ux = (px - dx * 0.35f * spot) * zoom, uy = (py - dy * 0.35f * spot) * zoom;
                float ax = 0f, ay = 0f, rx = 0f, sc = 8f;
                for (int j = 0; j < IT; j++) {
                    float tx = ux * ROT_C - uy * ROT_S;
                    uy = ux * ROT_S + uy * ROT_C;
                    ux = tx;
                    tx = ax * ROT_C - ay * ROT_S;
                    ay = ax * ROT_S + ay * ROT_C;
                    ax = tx;
                    int ix = (int) ((ux * sc + j + ax - t) * SK), iy = (int) ((uy * sc + j + ay - t) * SK);
                    ax += SN[ix & 4095];
                    ay += SN[iy & 4095];
                    rx += (1f + 0.5f * (SN[(ix + 1024) & 4095] + SN[(iy + 1024) & 4095])) * INV[j];
                    sc *= 1.2f;
                }
                int v = (int) (65535f * Math.max(0f, Math.min(1f, rx * NORM * (boost + 0.16f * spot))));
                out[o] = (byte) (v >> 8);
                out[o + 1] = (byte) v;
            }
        }
    }

    /**
     * 發亮的網狀細線：座標反覆旋轉、疊上自己累積的正弦位移，八層餘弦加起來，亮的地方連成一張流動的網。
     * 這個量由 CPU 算成一張 256×144 的貼圖（兩條背景執行緒，不佔畫面的那條），GPU 只取樣；
     * 對比與上色放在色表裡逐像素查，所以細線的邊緣是平滑的。
     * 焦點像一面透鏡把附近的紋路撐開、照亮；撞邊時整張網亮一下。
     */
    private void neuro() {
        final float W = b.W, H = b.H;
        final float br = b.par(0), ct = b.par(1), spread = b.par(3);
        gl(c0, 0f, 0.7f, 0.04f);
        gl(c1, -18f * spread, 0.9f, 0.40f);
        gl(c2, 22f * spread, 0.75f, 0.80f);
        final float[] o = c3;
        for (int i = 0; i < 256; i++) {
            float n = i / 255f * 1.4f, v = (0.75f + br) * n * n;
            v = Math.min(1.4f, (float) Math.pow(v, 1.3 + 6.0 * ct));
            float bl = sstep(0.7f, 1.4f, v), a = Math.min(1f, v);
            for (int c = 0; c < 3; c++) o[c] = Math.min(1f, (c1[c] + (c2[c] - c1[c]) * bl) * v) + c0[c] * (1f - a);
            Backdrop.toned(o, o);
            for (int c = 0; c < 3; c++) nLut[i * 3 + c] = (byte) Math.round(255f * Math.max(0f, Math.min(1f, o[c])));
        }
        b.setLut(nLut, 256, 1);
        byte[] ready = null;
        int rw = 0, rh = 0;
        fSince += b.dt;
        synchronized (fLock) {
            if (!fStarted) {
                fStarted = true;
                for (int i = 0; i < WORKERS; i++) {
                    final int id = i;
                    Thread th = new Thread(() -> fieldWorker(id), "neuro" + i);
                    th.setDaemon(true);
                    th.setPriority(Thread.NORM_PRIORITY - 1);
                    th.start();
                }
            }
            if (fBusy && fLeft == 0) {
                fBusy = false;
                byte[] s = fFront; fFront = fBack; fBack = s;
                ready = fFront;
                rw = jW;
                rh = jH;
                // 換級：這一張花的時間超過 95 ms（每秒不到 11 張；兩張之間有內插，網紋動得慢，看不出來）或畫面本身掉到 52 格以下就降一級；
                // 推算下一級仍在 70 ms 以內、連續八張都如此才升一級。因畫面掉格而降級後先停一陣子再試
                float ms = fNs / 1e6f;
                slowN = b.hostFps > 0f && b.hostFps < 52f ? slowN + 1 : 0;
                if (hold > 0) hold--;
                if (lvl > 0 && (ms > 95f || slowN >= 20)) {
                    if (slowN >= 20) hold = 300;
                    lvl--;
                    upN = slowN = 0;
                } else if (lvl + 1 < LVW.length && hold == 0 && slowN == 0
                        && ms * (LVW[lvl + 1] * LVH[lvl + 1]) / (float) (LVW[lvl] * LVH[lvl]) < 70f) {
                    if (++upN >= 8) { lvl++; upN = 0; }
                } else upN = 0;
            }
            if (!fBusy) {
                jT = (float) ((b.at * 0.35) % Backdrop.TAU);
                jAsp = W / H;
                jFx = (b.fx - 0.5f) * jAsp;
                jFy = b.fy - 0.5f;
                jZoom = 2.7f / Math.max(0.3f, b.par(2));
                jLens = b.par(4);
                jBoost = 1f + 0.06f * b.pulse;
                jW = LVW[lvl];
                jH = LVH[lvl];
                fNs = 0L;
                fBusy = true;
                fLeft = WORKERS;
                fJob++;
                fLock.notifyAll();
            }
        }
        b.setField(ready, rw, rh);
        if (ready != null) {
            // 兩張之間用時間內插：場本身每秒只更新二十幾張，畫面還是每格都在動
            fPeriod = Math.max(0.016f, Math.min(0.2f, fPeriod * 0.7f + fSince * 0.3f));
            fSince = 0f;
        }
        b.fieldMix = fSince / (fPeriod * 0.9f);
        b.mode(Backdrop.FIELD);
        final float[] va = b.va;
        int a = b.vert(0f, 0f, 1f, 1f, 1f, 1f);
        b.vert(W, 0f, 1f, 1f, 1f, 1f);
        b.vert(W, H, 1f, 1f, 1f, 1f);
        b.vert(0f, H, 1f, 1f, 1f, 1f);
        int q = a * Backdrop.VSZ;
        va[q + 6] = 0f; va[q + 7] = 0f;
        va[q + Backdrop.VSZ + 6] = 1f; va[q + Backdrop.VSZ + 7] = 0f;
        va[q + 2 * Backdrop.VSZ + 6] = 1f; va[q + 2 * Backdrop.VSZ + 7] = 1f;
        va[q + 3 * Backdrop.VSZ + 6] = 0f; va[q + 3 * Backdrop.VSZ + 7] = 1f;
        b.quad(a, a + 1, a + 2, a + 3);
    }

    // ---------------------------------------------------------------- 點陣軌道

    private static final float[] C24 = new float[24], S24 = new float[24];

    static {
        for (int i = 0; i < 24; i++) {
            C24[i] = (float) Math.cos(i * Backdrop.TAU / 24.0);
            S24[i] = (float) Math.sin(i * Backdrop.TAU / 24.0);
        }
    }

    /** 一個實心圓（預乘顏色），外緣一個像素反鋸齒。 */
    private void ball(float cx, float cy, float r, float cr, float cg, float cb, float a) {
        if (cx + r + 1f < 0f || cx - r - 1f > b.W || cy + r + 1f < 0f || cy - r - 1f > b.H) return;
        int seg = r > 18f ? 24 : 12, st = 24 / seg;
        if (!b.room(1 + seg * 2, seg * 9)) return;
        cr *= a; cg *= a; cb *= a;
        int c = b.vert(cx, cy, cr, cg, cb, a);
        float ri = Math.max(0f, r - 0.5f), ro = r + 0.5f;
        for (int i = 0; i < seg; i++) {
            float ux = C24[i * st], uy = S24[i * st];
            b.vert(cx + ux * ri, cy + uy * ri, cr, cg, cb, a);
            b.vert(cx + ux * ro, cy + uy * ro, 0f, 0f, 0f, 0f);
        }
        for (int i = 0; i < seg; i++) {
            int p = c + 1 + i * 2, q = c + 1 + ((i + 1) % seg) * 2;
            b.tri(c, p, q);
            b.quad(p, p + 1, q + 1, q);
        }
    }

    /**
     * 一格一顆彩色圓點，各自繞著格子中心慢慢轉（兩個方向不同步的擺動，再整個轉一個角度），大小、顏色每格固定。
     * 焦點附近的圓點變大變亮，整片跟著焦點有一點視差；撞邊時軌道一起撐開。
     */
    private void orbit() {
        final float W = b.W, H = b.H;
        final float rows = Math.max(4f, Math.min(12f, b.par(0))), size = b.par(1), range = b.par(2), orb = b.par(3), spread = b.par(4);
        cv(c0, -8f, 0.7f, 0.05f);
        cv(c1, 12f, 0.8f, 0.12f);
        b.base(c0, c1, Backdrop.LW * 0.25f, Backdrop.LH, Backdrop.LW * 0.5f, 0.16f, 0.35f, 48, 27);
        b.mode(Backdrop.BLEND);
        final float cell = H / rows, lx = b.fx * W, ly = b.fy * H;
        final float ox = W * 0.5f - (b.fx - 0.5f) * cell * 0.5f, oy = H * 0.5f - (b.fy - 0.5f) * cell * 0.3f;
        final double t = b.at * 0.6;
        final float R = 0.25f * orb * cell * (1f + 0.2f * b.pulse);
        int i0 = (int) Math.floor(-ox / cell) - 1, i1 = (int) Math.ceil((W - ox) / cell), j0 = (int) Math.floor(-oy / cell) - 1, j1 = (int) Math.ceil((H - oy) / cell);
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                float r1 = hash(i, j, 1), r2 = hash(i, j, 2), r3 = hash(i, j, 3);
                float ex = R * (float) Math.cos(t + Backdrop.TAU * r1), ey = R * (float) Math.cos(t * 0.83 + Backdrop.TAU * r2);
                double an = Backdrop.TAU * r3 + t * 0.17;
                float ca = (float) Math.cos(an), sa = (float) Math.sin(an);
                float x = ox + (i + 0.5f) * cell + ex * ca - ey * sa, y = oy + (j + 0.5f) * cell + ex * sa + ey * ca;
                float d = (float) Math.hypot(x - lx, y - ly) / H, spot = Backdrop.expn(d * d * 9f);
                float rad = cell * 0.4f * size * (1f - 0.75f * range * r2) * (1f + 0.3f * spot);
                // 四階的色相，圍著主色展開
                float step = (float) Math.floor(r1 * 4f) / 3f - 0.5f;
                float[] c = b.hslV(step * 80f * spread, 0.8f, 0.5f + 0.1f * (r3 - 0.5f) + 0.12f * spot);
                ball(x, y, Math.max(1f, rad), c[0], c[1], c[2], 0.62f + 0.38f * spot);
            }
        }
    }

    // ---------------------------------------------------------------- 細胞鑲嵌

    private float[] px = new float[48], py = new float[48], qx = new float[48], qy = new float[48];
    private float[] vsx = new float[0], vsy = new float[0];

    /** 多邊形留下「(p − m)·n ≤ −g」的那一半；回傳新的頂點數。 */
    private int clip(int n, float mx, float my, float nx, float ny, float g) {
        int out = 0;
        float pxa = px[n - 1], pya = py[n - 1], da = (pxa - mx) * nx + (pya - my) * ny + g;
        for (int i = 0; i < n && out < 46; i++) {
            float pxb = px[i], pyb = py[i], db = (pxb - mx) * nx + (pyb - my) * ny + g;
            if ((da <= 0f) != (db <= 0f)) {
                float t = da / (da - db);
                qx[out] = pxa + (pxb - pxa) * t;
                qy[out++] = pya + (pyb - pya) * t;
            }
            if (db <= 0f) {
                qx[out] = pxb;
                qy[out++] = pyb;
            }
            pxa = pxb; pya = pyb; da = db;
        }
        float[] s = px; px = qx; qx = s;
        s = py; py = qy; qy = s;
        return out;
    }

    /**
     * 沃羅諾伊細胞：每格一個會晃動的種子，離哪個種子最近就屬於哪個細胞。每個細胞是一個凸多邊形——
     * 從一個大方塊開始，被周圍 24 個鄰居的中垂線一刀一刀切出來（往內再退半個間隙），所以邊是真正銳利的向量邊。
     * 細胞從種子往邊緣漸漸變亮（內光）。焦點把附近的種子推開（細胞被撐大）並照亮；撞邊時間隙張開一下。
     */
    private void voronoi() {
        final float W = b.W, H = b.H;
        final float rows = Math.max(3f, Math.min(9f, b.par(0))), dist = Math.max(0f, Math.min(0.5f, b.par(1))), glow = b.par(3), spread = b.par(4);
        final float cell = H / rows, gap = (b.par(2) * 0.5f * (1f + 0.25f * b.pulse)) * cell + 0.5f;
        final float lx = b.fx * W, ly = b.fy * H;
        final double t = b.at * 0.45;
        b.clear(gl(c0, -6f * spread, 0.6f, 0.05f));
        b.mode(Backdrop.BLEND);
        final float ox = W * 0.5f, oy = H * 0.5f;
        final int i0 = (int) Math.floor(-ox / cell) - 3, i1 = (int) Math.ceil((W - ox) / cell) + 2, j0 = (int) Math.floor(-oy / cell) - 3, j1 = (int) Math.ceil((H - oy) / cell) + 2;
        final int gw = i1 - i0 + 1, gh = j1 - j0 + 1;
        if (vsx.length < gw * gh) { vsx = new float[gw * gh]; vsy = new float[gw * gh]; }
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) {
                int ci = i + i0, cj = j + j0;
                float x = ox + (ci + 0.5f + dist * (float) Math.sin(t + Backdrop.TAU * hash(ci, cj, 1))) * cell;
                float y = oy + (cj + 0.5f + dist * (float) Math.sin(t * 0.9 + Backdrop.TAU * hash(ci, cj, 2))) * cell;
                // 焦點把種子往外推（最多 0.3 格：鄰居關係還在 5×5 的範圍裡）
                float dx = x - lx, dy = y - ly, d = (float) Math.sqrt(dx * dx + dy * dy) + 1e-3f, u = d / (cell * 1.6f);
                float push = 0.3f * cell * u * Backdrop.expn(u * u) * 1.65f;
                vsx[j * gw + i] = x + dx / d * push;
                vsy[j * gw + i] = y + dy / d * push;
            }
        }
        for (int j = 2; j < gh - 2; j++) {
            for (int i = 2; i < gw - 2; i++) {
                float sx = vsx[j * gw + i], sy = vsy[j * gw + i], big = cell * 2.5f;
                px[0] = sx - big; py[0] = sy - big;
                px[1] = sx + big; py[1] = sy - big;
                px[2] = sx + big; py[2] = sy + big;
                px[3] = sx - big; py[3] = sy + big;
                int n = 4;
                for (int dj = -2; dj <= 2 && n >= 3; dj++) {
                    for (int di = -2; di <= 2 && n >= 3; di++) {
                        if (di == 0 && dj == 0) continue;
                        float nx = vsx[(j + dj) * gw + i + di] - sx, ny = vsy[(j + dj) * gw + i + di] - sy;
                        float len = (float) Math.sqrt(nx * nx + ny * ny);
                        if (len < 1e-3f || len * 0.5f > big * 1.5f) continue;
                        nx /= len; ny /= len;
                        n = clip(n, sx + nx * len * 0.5f, sy + ny * len * 0.5f, nx, ny, gap);
                    }
                }
                if (n < 3) continue;
                // 去掉幾乎重疊的點
                int m = 0;
                for (int q = 0; q < n; q++) {
                    int pv = m > 0 ? m - 1 : -1;
                    if (pv >= 0 && Math.abs(px[q] - px[pv]) + Math.abs(py[q] - py[pv]) < 0.05f) continue;
                    px[m] = px[q]; py[m++] = py[q];
                }
                if (m > 1 && Math.abs(px[0] - px[m - 1]) + Math.abs(py[0] - py[m - 1]) < 0.05f) m--;
                if (m < 3) continue;
                float minX = px[0], maxX = px[0], minY = py[0], maxY = py[0];
                for (int q = 1; q < m; q++) {
                    minX = Math.min(minX, px[q]); maxX = Math.max(maxX, px[q]);
                    minY = Math.min(minY, py[q]); maxY = Math.max(maxY, py[q]);
                }
                if (maxX < 0f || minX > W || maxY < 0f || minY > H || !b.room(1 + m * 2, m * 9)) continue;
                int ci = i + i0, cj = j + j0;
                float h3 = hash(ci, cj, 3), h4 = hash(ci, cj, 4);
                float dd = (float) Math.hypot(sx - lx, sy - ly) / H, spot = Backdrop.expn(dd * dd * 8f);
                float step = (float) Math.floor(h3 * 4f) / 3f - 0.5f, lum = 0.26f + 0.2f * h4 + 0.1f * spot;
                gl(c1, step * 90f * spread, 0.75f, lum);
                gl(c2, step * 90f * spread + 18f, 0.85f, Math.min(0.8f, lum + 0.3f));
                float ga = Math.min(1f, glow * (0.7f + 0.3f * spot + 0.5f * b.pulse));
                // 每一塊是純色（不做中心到邊的漸層）：「邊緣發光」改成整塊往亮色靠一點
                c1[0] += (c2[0] - c1[0]) * ga * 0.3f; c1[1] += (c2[1] - c1[1]) * ga * 0.3f; c1[2] += (c2[2] - c1[2]) * ga * 0.3f;
                float er = c1[0], eg = c1[1], eb = c1[2];
                // 種子在多邊形外（間隙很大時）就改用重心當扇形的中心
                float cx = 0f, cy = 0f;
                for (int q = 0; q < m; q++) { cx += px[q]; cy += py[q]; }
                cx /= m; cy /= m;
                boolean in = true;
                float area = 0f;
                for (int q = 0; q < m; q++) {
                    int r = (q + 1) % m;
                    area += px[q] * py[r] - px[r] * py[q];
                }
                float or = area >= 0f ? 1f : -1f;
                for (int q = 0; q < m && in; q++) {
                    int r = (q + 1) % m;
                    if (((px[r] - px[q]) * (sy - py[q]) - (py[r] - py[q]) * (sx - px[q])) * or < 0f) in = false;
                }
                int c = b.vert(in ? sx : cx, in ? sy : cy, c1[0], c1[1], c1[2], 1f);
                for (int q = 0; q < m; q++) {
                    int p = (q + m - 1) % m, r = (q + 1) % m;
                    float ax = px[q] - px[p], ay = py[q] - py[p], al = (float) Math.sqrt(ax * ax + ay * ay);
                    float bx = px[r] - px[q], by = py[r] - py[q], bl = (float) Math.sqrt(bx * bx + by * by);
                    // 兩條邊的外法線，合成斜接方向（一個像素寬的反鋸齒邊）
                    float n1x = ay / al * or, n1y = -ax / al * or, n2x = by / bl * or, n2y = -bx / bl * or;
                    float k = 1f / Math.max(0.35f, 1f + n1x * n2x + n1y * n2y);
                    b.vert(px[q], py[q], er, eg, eb, 1f);
                    b.vert(px[q] + (n1x + n2x) * k, py[q] + (n1y + n2y) * k, 0f, 0f, 0f, 0f);
                }
                for (int q = 0; q < m; q++) {
                    int p = c + 1 + q * 2, r = c + 1 + ((q + 1) % m) * 2;
                    b.tri(c, p, r);
                    b.quad(p, p + 1, r + 1, r);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 融球

    private static final int MB = 14;
    private final float[] bx = new float[MB], by = new float[MB], bR2 = new float[MB], bc = new float[MB * 3];
    private int bn;
    private float fF, fR, fG, fB, fGx, fGy;
    private float[] mf = new float[0];
    private int[] nodeV = new int[0], hE = new int[0], vE = new int[0];
    private final int[] poly = new int[8], cr = new int[4], ed = new int[4];
    private static final float TH = 0.4f;

    /** 一維的平滑亂數，0～1。 */
    private static float vnoise(double x) {
        int i = (int) Math.floor(x);
        float f = (float) (x - i), u = f * f * (3f - 2f * f), a = hash(i, 7, 5), c = hash(i + 1, 7, 5);
        return a + (c - a) * u;
    }

    /** 這一點的場強（每顆球 (1−d²／R²)²，超出 R 是 0）、依場強加權的顏色、場的梯度。 */
    private void field(float x, float y) {
        float f = 0f, r = 0f, g = 0f, bl = 0f, gx = 0f, gy = 0f;
        for (int i = 0; i < bn; i++) {
            float dx = x - bx[i], dy = y - by[i], q = 1f - (dx * dx + dy * dy) / bR2[i];
            if (q <= 0f) continue;
            float w = q * q, dw = -4f * q / bR2[i];
            f += w;
            r += bc[i * 3] * w; g += bc[i * 3 + 1] * w; bl += bc[i * 3 + 2] * w;
            gx += dw * dx; gy += dw * dy;
        }
        fF = f; fGx = gx; fGy = gy;
        if (f > 1e-6f) { fR = r / f; fG = g / f; fB = bl / f; }
    }

    /** 兩個格點之間的輪廓點（場強＝門檻）：先線性估，再用實際的場修兩次；放一對頂點（輪廓內外各半個像素）。 */
    private int edgePoint(float x0, float y0, float f0, float x1, float y1, float f1) {
        float ta = 0f, tb = 1f, fa = f0 - TH, fb = f1 - TH, t = fa / (fa - fb);
        for (int it = 0; it < 2; it++) {
            field(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t);
            float ft = fF - TH;
            if (Math.abs(ft) < 1e-4f) break;
            if ((ft < 0f) == (fa < 0f)) { ta = t; fa = ft; } else { tb = t; fb = ft; }
            t = ta + (tb - ta) * fa / (fa - fb);
        }
        float x = x0 + (x1 - x0) * t, y = y0 + (y1 - y0) * t;
        field(x, y);
        float gl = (float) Math.sqrt(fGx * fGx + fGy * fGy);
        float nx = gl > 1e-9f ? -fGx / gl : 0f, ny = gl > 1e-9f ? -fGy / gl : 0f;   // 往外
        int v = b.vert(x - nx * 0.5f, y - ny * 0.5f, fR, fG, fB, 1f);
        b.vert(x + nx * 0.5f, y + ny * 0.5f, 0f, 0f, 0f, 0f);
        return v;
    }

    private void fringe(int a, int c) {
        b.quad(a, c, c + 1, a + 1);
    }

    /**
     * 幾顆緩緩漂移的軟球，靠近時融在一起。每顆球貢獻一個往外遞減的場，場強超過門檻的地方就是球：
     * 在一張格子上算場強，沿門檻切出輪廓（marching squares，輪廓點再用實際的場修正），內部鋪網格，
     * 顏色是各球依場強加權的混色，輪廓外側一個像素反鋸齒。
     * 多一顆球跟著焦點走，和其他球融合；撞邊時所有球脹一下。
     */
    private void metaballs() {
        final float W = b.W, H = b.H;
        final int count = Math.max(1, Math.min(MB - 2, Math.round(b.par(0))));
        final float size = b.par(1), follow = b.par(2), spread = b.par(3);
        final double t = b.at * 0.12 + 500.0;
        final float grow = 1f + 0.06f * b.pulse;
        b.clear(gl(c0, -8f * spread, 0.7f, 0.07f));
        bn = 0;
        for (int i = 0; i < count; i++) {
            double sp = 1.0 - 0.5 * i / MB;
            bx[bn] = W * (0.5f + 1.05f * (vnoise(i * 7.31 + t * sp) - 0.5f));
            by[bn] = H * (0.5f + 1.05f * (vnoise(i * 13.7 + 50.0 - t * sp) - 0.5f));
            float rad = H * 0.15f * size * (0.7f + 0.6f * hash(i, 3, 9)) * grow / 0.606f;
            bR2[bn] = rad * rad;
            float u = count > 1 ? i / (count - 1f) - 0.5f : 0f;
            gl(c1, u * 110f * spread, 0.85f, 0.46f + 0.14f * hash(i, 5, 9));
            System.arraycopy(c1, 0, bc, bn * 3, 3);
            bn++;
        }
        if (follow > 0.01f) {
            // 焦點的球：自己會呼吸、在焦點附近慢慢晃、顏色隨位置與時間偏移；旁邊帶一顆小球繞著它，時而融進去時而分開
            final double ft = b.at;
            float breathe = 1f + 0.10f * (float) Math.sin(ft * 0.55) + 0.05f * (float) Math.sin(ft * 0.93 + 1.7);
            float fxp = b.fx * W + H * 0.022f * (float) Math.sin(ft * 0.41 + 0.6);
            float fyp = b.fy * H + H * 0.022f * (float) Math.sin(ft * 0.33 + 2.1);
            float rad = H * 0.13f * follow * grow * breathe / 0.606f;
            float fh = (b.fx - 0.5f) * 70f * spread + 18f * (float) Math.sin(ft * 0.21);
            bx[bn] = fxp;
            by[bn] = fyp;
            bR2[bn] = rad * rad;
            gl(c1, fh, 0.6f, 0.72f);
            System.arraycopy(c1, 0, bc, bn * 3, 3);
            bn++;
            if (bn < MB) {
                double oa = ft * 0.36;
                float od = rad * 0.606f * (1.15f + 0.55f * (float) Math.sin(ft * 0.27 + 0.9));
                float orad = rad * (0.42f + 0.08f * (float) Math.sin(ft * 0.7));
                bx[bn] = fxp + od * (float) Math.cos(oa);
                by[bn] = fyp + od * 0.8f * (float) Math.sin(oa);
                bR2[bn] = orad * orad;
                gl(c1, fh + 34f * spread, 0.7f, 0.66f);
                System.arraycopy(c1, 0, bc, bn * 3, 3);
                bn++;
            }
        }
        b.mode(Backdrop.BLEND);
        final float g = H / 45f;
        final int gw = (int) Math.ceil(W / g) + 1, gh = (int) Math.ceil(H / g) + 1, gn = gw * gh;
        if (mf.length < gn) { mf = new float[gn]; nodeV = new int[gn]; hE = new int[gn]; vE = new int[gn]; }
        Arrays.fill(hE, 0, gn, -1);
        Arrays.fill(vE, 0, gn, -1);
        if (!b.room(gn * 3, gn * 30)) return;
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) {
                int n = j * gw + i;
                field(i * g, j * g);
                mf[n] = fF;
                nodeV[n] = fF >= TH ? b.vert(i * g, j * g, fR, fG, fB, 1f) : -1;
            }
        }
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) {
                int n = j * gw + i;
                if (i + 1 < gw && (mf[n] >= TH) != (mf[n + 1] >= TH)) hE[n] = edgePoint(i * g, j * g, mf[n], (i + 1) * g, j * g, mf[n + 1]);
                if (j + 1 < gh && (mf[n] >= TH) != (mf[n + gw] >= TH)) vE[n] = edgePoint(i * g, j * g, mf[n], i * g, (j + 1) * g, mf[n + gw]);
            }
        }
        for (int j = 0; j < gh - 1; j++) {
            for (int i = 0; i < gw - 1; i++) {
                int n = j * gw + i;
                cr[0] = n; cr[1] = n + 1; cr[2] = n + gw + 1; cr[3] = n + gw;
                int c = 0;
                for (int q = 0; q < 4; q++) if (nodeV[cr[q]] >= 0) c |= 1 << q;
                if (c == 0) continue;
                if (c == 15) {
                    b.quad(nodeV[cr[0]], nodeV[cr[1]], nodeV[cr[2]], nodeV[cr[3]]);
                    continue;
                }
                ed[0] = hE[n]; ed[1] = vE[n + 1]; ed[2] = hE[n + gw]; ed[3] = vE[n];
                if (c == 5 || c == 10) {
                    field((i + 0.5f) * g, (j + 0.5f) * g);
                    if (fF < TH) {
                        // 對角兩塊不相連：各切一個角
                        for (int q = 0; q < 4; q++) {
                            if ((c & (1 << q)) == 0) continue;
                            int ea = ed[q], eb = ed[(q + 3) & 3];
                            b.tri(nodeV[cr[q]], ea, eb);
                            fringe(ea, eb);
                        }
                        continue;
                    }
                    for (int q = 0; q < 4; q++) if ((c & (1 << q)) == 0) fringe(ed[q], ed[(q + 3) & 3]);
                } else {
                    int ea = -1;
                    for (int q = 0; q < 4; q++) {
                        boolean a = (c & (1 << q)) != 0, nx = (c & (1 << ((q + 1) & 3))) != 0;
                        if (a == nx) continue;
                        if (ea < 0) ea = ed[q];
                        else fringe(ea, ed[q]);
                    }
                }
                int pn = 0;
                for (int q = 0; q < 4; q++) {
                    boolean a = (c & (1 << q)) != 0, nx = (c & (1 << ((q + 1) & 3))) != 0;
                    if (a) poly[pn++] = nodeV[cr[q]];
                    if (a != nx) poly[pn++] = ed[q];
                }
                for (int q = 1; q + 1 < pn; q++) b.tri(poly[0], poly[q], poly[q + 1]);
            }
        }
    }
}
