package com.snellglass.tv;

import java.util.Arrays;

/**
 * 在 CPU 上把玻璃做成網格：沿著距離場的等高線一圈一圈往內鋪頂點，
 * 每個頂點用完整精度算好 Snell 折射位移與打光（snell-glass 0.2.0 著色器的數學），
 * GPU 只負責照頂點給的座標貼圖。座標是相對於原點的像素（由上往下）。
 *
 * 打光被整理成 final = 顏色 * K + A（每個頂點一組 K、A），所以片段著色器不需要任何幾何運算。
 */
final class GlassMesh {
    static final int MAXB = 3000, MAXSEG = 4000, MAXR = 96, STAT = 6;
    /** 這一片最多幾個頂點（大面板給多一點，小按鈕幾千個就夠）。 */
    final int MAXV;

    // ---- 輸入 ----
    int count = 1;
    final float[] shape = new float[8];    // 每片：中心 xy、半寬高
    final float[] corner = new float[8];   // 每片：tl, tr, br, bl
    float merge, bezel, depth, dpr = 1f, ior = 1.5f, profile, tone, shine, lightX, lightY = -1f, wash, frost;
    float tintA, tr, tg, tb, press, pressR = 1f;
    /** 染白／染暗：0＝由上往下漸變，1＝整片一樣濃。 */
    float washFlat;
    /** 亮邊往內擴散的寬度（720p 像素）；0.6 是原本的髮絲細線。 */
    float rimSoft = 0.6f;
    /** 邊緣內側那一圈暗線的濃度倍率：0＝沒有，1＝原本。 */
    float seam = 1f;

    // ---- 輸出 ----
    int vcount, icount, builds;
    /** idx 前面 [iEdge] 個是邊緣（有折射）的三角形，後面到 icount 是平坦的內部：內部可以用便宜的畫法。 */
    int iEdge;
    /** 兩段裡各自「襯底在前、等高線圈在後」：邊緣段的襯底是 [0, iEdgeU)，內部段的襯底是 [iEdge, iInnerU)。 */
    int iEdgeU, iInnerU;
    private short[] inner = new short[0];
    final float[] lx, ly, sx, sy;
    final float[] stat;   // A.rgb, K, 霧面混合, 覆蓋率
    final short[] idx;

    GlassMesh(int maxV) {
        MAXV = maxV;
        lx = new float[maxV];
        ly = new float[maxV];
        sx = new float[maxV];
        sy = new float[maxV];
        stat = new float[maxV * STAT];
        idx = new short[Math.min(MAXSEG * MAXR * 6 / 4, maxV * 6)];
    }

    private final float[] sig = new float[40];
    private boolean built;

    private float[] grid = new float[0];
    private int[] hEdge = new int[0], vEdge = new int[0];
    private final float[] bX = new float[MAXB], bY = new float[MAXB], bNx = new float[MAXB], bNy = new float[MAXB];
    private final int[] segA = new int[MAXSEG], segB = new int[MAXSEG];
    private int bcount, scount;
    private final float[] lev = new float[MAXR];
    private float gd, gnx, gny, gmag;   // grad() 的輸出：距離、單位法線、斜率大小
    private int[] nodeV = new int[0];
    private final int[] reach = new int[MAXB];   // last ring each contour point really reached

    /** 輸入有變才重建。回傳是否重建。 */
    boolean update() {
        float[] s = sig;
        int n = 0;
        float[] cur = {count, merge, bezel, depth, dpr, ior, profile, tone, shine, lightX, lightY, wash, frost,
                tintA, tr, tg, tb, press, pressR, washFlat, rimSoft, seam};
        boolean same = built;
        for (float v : cur) { if (s[n] != v) same = false; s[n++] = v; }
        for (int i = 0; i < 8; i++) { if (s[n] != shape[i]) same = false; s[n++] = shape[i]; }
        for (int i = 0; i < 8; i++) { if (s[n] != corner[i]) same = false; s[n++] = corner[i]; }
        if (same) return false;
        builds++;
        float g = (count < 2 ? 8f : 11f) * dpr;
        // 大片玻璃（抽屜、面板）內部是平的，格子可以粗很多
        if (count < 2) g = Math.max(g, Math.min(22f * dpr, Math.min(shape[2], shape[3]) / 18f));
        while (!build(g)) g *= 1.4f;
        built = true;
        return true;
    }

    // ---------------------------------------------------------------- 距離場

    private float box(float px, float py, int i) {
        int o = i * 4;
        float x = px - shape[o], y = py - shape[o + 1];
        float rr = x > 0 ? (y > 0 ? corner[o + 2] : corner[o + 1]) : (y > 0 ? corner[o + 3] : corner[o]);
        float qx = Math.abs(x) - shape[o + 2] + rr, qy = Math.abs(y) - shape[o + 3] + rr;
        float mx = Math.max(qx, 0f), my = Math.max(qy, 0f);
        return (float) Math.sqrt(mx * mx + my * my) + Math.min(Math.max(qx, qy), 0f) - rr;
    }

    private float sd(float x, float y) {
        float a = box(x, y, 0);
        if (count < 2) return a;
        float b = box(x, y, 1);
        if (merge <= 0f) return Math.min(a, b);
        float h = Math.max(merge - Math.abs(a - b), 0f) / merge;
        return Math.min(a, b) - h * h * merge * 0.25f;
    }

    /** 距離與向外的單位法線，寫到 gd / gnx / gny。單片用解析式。 */
    private void grad(float px, float py) {
        if (count < 2) {
            float x = px - shape[0], y = py - shape[1];
            float rr = x > 0 ? (y > 0 ? corner[2] : corner[1]) : (y > 0 ? corner[3] : corner[0]);
            float qx = Math.abs(x) - shape[2] + rr, qy = Math.abs(y) - shape[3] + rr;
            float mx = Math.max(qx, 0f), my = Math.max(qy, 0f);
            float l = (float) Math.sqrt(mx * mx + my * my);
            gd = l + Math.min(Math.max(qx, qy), 0f) - rr;
            float ax, ay;
            if (l > 1e-4f) { ax = mx / l; ay = my / l; }
            else if (qx > qy) { ax = 1f; ay = 0f; }
            else { ax = 0f; ay = 1f; }
            gnx = x >= 0 ? ax : -ax;
            gny = y >= 0 ? ay : -ay;
            gmag = 1f;
            return;
        }
        // 兩片：smin(a, b) 的梯度是兩片各自梯度的加權和，解析式算，不必做數值差分
        float a = boxGrad(px, py, 0), ax = bgx, ay = bgy;
        float b = boxGrad(px, py, 1), bx = bgx, by = bgy;
        cacheX = px; cacheY = py; cacheA = a; cacheB = b;
        float h = merge > 0f ? Math.max(merge - Math.abs(a - b), 0f) / merge : 0f;
        float wb = a <= b ? h * 0.5f : 1f - h * 0.5f, wa = 1f - wb;
        gd = Math.min(a, b) - h * h * merge * 0.25f;
        float dx = ax * wa + bx * wb, dy = ay * wa + by * wb;
        float l = (float) Math.sqrt(dx * dx + dy * dy);
        gmag = l;
        if (l > 1e-5f) { gnx = dx / l; gny = dy / l; }
        else { gnx = 0f; gny = -1f; }
    }

    private float bgx, bgy, cacheX = Float.NaN, cacheY, cacheA, cacheB;

    /** 單一圓角矩形的距離，並把向外的單位法線寫到 bgx / bgy。 */
    private float boxGrad(float px, float py, int i) {
        int o = i * 4;
        float x = px - shape[o], y = py - shape[o + 1];
        float rr = x > 0 ? (y > 0 ? corner[o + 2] : corner[o + 1]) : (y > 0 ? corner[o + 3] : corner[o]);
        float qx = Math.abs(x) - shape[o + 2] + rr, qy = Math.abs(y) - shape[o + 3] + rr;
        float mx = Math.max(qx, 0f), my = Math.max(qy, 0f);
        float l = (float) Math.sqrt(mx * mx + my * my);
        float ax, ay;
        if (l > 1e-4f) { ax = mx / l; ay = my / l; }
        else if (qx > qy) { ax = 1f; ay = 0f; }
        else { ax = 0f; ay = 1f; }
        bgx = x >= 0 ? ax : -ax;
        bgy = y >= 0 ? ay : -ay;
        return l + Math.min(Math.max(qx, qy), 0f) - rr;
    }

    // 查表取代 Math.pow / Math.exp（在電視的 CPU 上每次要將近一微秒）
    private static final int LN = 1024;
    private static final float[] EXPN = new float[LN + 2], P085 = new float[LN + 2], P13 = new float[LN + 2], P18 = new float[LN + 2];
    private final float[] slopeLut = new float[LN + 2];
    private float slopeProfile = -1f;

    static {
        for (int i = 0; i <= LN + 1; i++) {
            float x = Math.min(1f, i / (float) LN);
            EXPN[i] = (float) Math.exp(-12.0 * i / LN);
            P085[i] = (float) Math.pow(x, 0.85);
            P13[i] = (float) Math.pow(x, 1.3);
            P18[i] = (float) Math.pow(x, 18.0);
        }
    }

    private static float lut(float[] t, float x) {
        float f = Math.max(0f, Math.min(1f, x)) * LN;
        int i = (int) f;
        return t[i] + (t[i + 1] - t[i]) * (f - i);
    }

    /** exp(-x)，x >= 0；超過 12 視為 0。 */
    private static float expNeg(float x) {
        if (x >= 12f) return 0f;
        float f = Math.max(0f, x) * (LN / 12f);
        int i = (int) f;
        return EXPN[i] + (EXPN[i + 1] - EXPN[i]) * (f - i);
    }

    private float slope(float s) {
        if (slopeProfile != profile) {
            slopeProfile = profile;
            for (int i = 0; i <= LN + 1; i++) slopeLut[i] = bezelSlope(Math.min(1f, i / (float) LN));
        }
        return profile > 1.5f ? (s > 0f ? 0.9f : 0f) : lut(slopeLut, s);
    }

    private static float smooth(float v) {
        float t = Math.max(0f, Math.min(1f, (v + 1f) * 0.5f));
        return t * t * (3f - 2f * t);
    }

    private float bezelSlope(float s) {
        if (profile > 1.5f) return s > 0f ? 0.9f : 0f;
        if (profile > 0.5f) return Math.min(s / (float) Math.sqrt(Math.max(1f - s * s, 1e-4f)), 10f);
        float s3 = s * s * s;
        return Math.min(s3 * (float) Math.pow(Math.max(1f - s3 * s, 1e-4f), -0.75), 10f);
    }

    // ---------------------------------------------------------------- 每個頂點

    private void put(int v, float x, float y, float d, float ox, float oy) {
        lx[v] = x;
        ly[v] = y;

        // 當地圓角半徑與由上到下的位置
        float rad, yN;
        if (count < 2) {
            float fx = smooth((x - shape[0]) / Math.max(shape[2], 1f)), fy = smooth((y - shape[1]) / Math.max(shape[3], 1f));
            float top = corner[0] + (corner[1] - corner[0]) * fx, bot = corner[3] + (corner[2] - corner[3]) * fx;
            rad = top + (bot - top) * fy;
            yN = clamp01((y - (shape[1] - shape[3])) / (2f * Math.max(shape[3], 1f)));
        } else {
            float soft = Math.max(merge * 0.5f, 1f), wsum = 0f;
            rad = 0f;
            yN = 0f;
            for (int i = 0; i < 2; i++) {
                int o = i * 4;
                float hx = Math.max(shape[o + 2], 1f), hy = Math.max(shape[o + 3], 1f);
                float di = (x == cacheX && y == cacheY) ? (i == 0 ? cacheA : cacheB) : box(x, y, i);
                float w = (di <= 0f ? 1f : expNeg(di / soft)) + 1e-6f;
                float fx = smooth((x - shape[o]) / hx), fy = smooth((y - shape[o + 1]) / hy);
                float top = corner[o] + (corner[o + 1] - corner[o]) * fx, bot = corner[o + 3] + (corner[o + 2] - corner[o + 3]) * fx;
                rad += (top + (bot - top) * fy) * w;
                yN += clamp01((y - (shape[o + 1] - hy)) / (2f * hy)) * w;
                wsum += w;
            }
            rad /= wsum;
            yN /= wsum;
        }

        // Snell 折射：垂直往下看的光線在曲面頂端偏折，落在下方 depth 處
        float bez = Math.max(Math.min(bezel, rad), 1f);
        float t = clamp01(-d / bez);
        float k = t >= 1f ? 0f : slope(1f - t) * (depth / bez) * 0.65f;
        float nz = 1f / (float) Math.sqrt(k * k + 1f);
        float n3x = ox * k * nz, n3y = oy * k * nz;
        float eta = 1f / Math.max(ior, 1f);
        float kk = 1f - eta * eta * (1f - nz * nz);
        float m = -eta * nz + (float) Math.sqrt(Math.max(kk, 0f));
        float rx = -m * n3x, ry = -m * n3y, rz = -eta - m * nz;
        float f = depth / Math.max(-rz, 0.25f);
        float shx = rx * f, shy = ry * f;
        float reach = bez * 2f, sl = (float) Math.sqrt(shx * shx + shy * shy);
        if (sl > reach) { shx *= reach / sl; shy *= reach / sl; }
        sx[v] = shx;
        sy[v] = shy;

        // 垂直染色
        float wlr = 1f + (tr - 1f) * 0.55f * tintA, wlg = 1f + (tg - 1f) * 0.55f * tintA, wlb = 1f + (tb - 1f) * 0.55f * tintA;
        float wdr = 0.02f + (tr * 0.18f - 0.02f) * tintA, wdg = 0.02f + (tg * 0.18f - 0.02f) * tintA, wdb = 0.02f + (tb * 0.18f - 0.02f) * tintA;
        // 漸變：上濃下淡。平面：整片取漸變的平均濃度
        float gl = 0.78f * lut(P085, 1f - yN), gdk = 0.5f * lut(P13, 1f - yN);
        gl += (0.42f - gl) * washFlat;
        gdk += (0.22f - gdk) * washFlat;
        float lw = tone >= 1f ? 0f : clamp01((0.2f + 0.06f * frost + gl) * wash * (1f - 0.45f * tintA));
        float dw = tone <= 0f ? 0f : clamp01((0.25f + gdk) * wash);
        float K = (1f - lw) * (1f - tone) + (1f - dw) * tone;
        float ar = wlr * lw * (1f - tone) + wdr * dw * tone;
        float ag = wlg * lw * (1f - tone) + wdg * dw * tone;
        float ab = wlb * lw * (1f - tone) + wdb * dw * tone;

        // 打光
        float sh = shine * (1f + 0.6f * press);
        float ll = (float) Math.sqrt(lightX * lightX + lightY * lightY);
        float facing = ll > 1e-5f ? (ox * lightX + oy * lightY) / ll : 0f;
        float fp = Math.max(facing, 0f), fn = Math.max(-facing, 0f);
        float fres = (1f - nz) * (1f - nz);
        float light = (1f - 0.45f * tone) * sh;
        float add = fres * (fp * fp + fn * fn * 0.12f) * 0.3f * light + (fres > 0f ? fres * lut(P18, fp) * 0.35f * light : 0f);
        ar += add; ag += add; ab += add;
        // 髮絲亮邊
        float line = expNeg(Math.max(-d, 0f) / (Math.max(rimSoft, 0.3f) * dpr));
        float lit = 0.5f + 0.5f * facing, l2 = lit * lit;
        float rimL = 0.25f + 0.55f * l2, rimD = 0.08f + 0.37f * l2;
        float a = clamp01(line * (rimL + (rimD - rimL) * tone) * sh);
        K *= 1f - a; ar = ar * (1f - a) + a; ag = ag * (1f - a) + a; ab = ab * (1f - a) + a;
        // 邊緣內側的第二道反光與暗縫
        float inset = -d / dpr;
        float b1 = (inset - 6f) / 3f, s1 = (inset - 2.6f) / 1.2f;
        float band = expNeg(b1 * b1), seam = this.seam <= 0f ? 0f : expNeg(s1 * s1);
        a = band > 0f ? clamp01(band * fp * (float) Math.sqrt(fp) * (0.2f - 0.1f * tone) * sh) : 0f;
        K *= 1f - a; ar = ar * (1f - a) + a; ag = ag * (1f - a) + a; ab = ab * (1f - a) + a;
        float sm = Math.max(0f, 1f - seam * this.seam * (0.10f + 0.08f * tone) * (1f - 0.5f * lit));
        K *= sm; ar *= sm; ag *= sm; ab *= sm;
        // 按壓柔光
        if (press > 0.001f) {
            float px = (x - shape[0]) / Math.max(pressR, 1f), py = (y - shape[1]) / Math.max(pressR, 1f);
            a = clamp01(expNeg((px * px + py * py) * 1.6f) * press * (0.22f - 0.08f * tone));
            K *= 1f - a; ar = ar * (1f - a) + a; ag = ag * (1f - a) + a; ab = ab * (1f - a) + a;
        }

        float tt = t * t * (3f - 2f * t);
        int o = v * STAT;
        stat[o] = ar;
        stat[o + 1] = ag;
        stat[o + 2] = ab;
        stat[o + 3] = K;
        stat[o + 4] = 1f + (0.15f * (1f - tt) - 1f) * frost;   // 霧面與清晰的混合；邊緣保留一點細節
        stat[o + 5] = clamp01(0.5f - d);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    // ---------------------------------------------------------------- 建網格

    private int edgeVertex(int[] map, int key, float ax, float ay, float da, float bx, float by, float db) {
        if (map[key] >= 0) return map[key];
        if (bcount >= MAXB) return -1;
        float t = da / (da - db);
        float x = ax + (bx - ax) * t, y = ay + (by - ay) * t;
        project(bcount, x, y);
        map[key] = bcount;
        return bcount++;
    }

    /** 用牛頓法把點拉到輪廓 (d = 0) 上，並記下法線。 */
    private void project(int b, float x, float y) {
        for (int i = 0; i < 2; i++) {
            grad(x, y);
            // 兩片剛接觸的鞍點附近斜率趨近 0，牛頓法會把點甩飛：斜率太小就不動，位移也設上限
            if (gmag < 0.3f) break;
            float mv = Math.max(-3f, Math.min(3f, gd / gmag));
            x -= gnx * mv;
            y -= gny * mv;
        }
        grad(x, y);
        bX[b] = x;
        bY[b] = y;
        bNx[b] = gnx;
        bNy[b] = gny;
    }

    private boolean seg(int a, int b) {
        if (a < 0 || b < 0 || scount >= MAXSEG) return false;
        if (a != b) { segA[scount] = a; segB[scount] = b; scount++; }
        return true;
    }

    private boolean build(float g) {
        // 1. 外框與格點上的距離
        float x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f, maxDepth = 0f;
        for (int i = 0; i < count; i++) {
            int o = i * 4;
            x0 = Math.min(x0, shape[o] - shape[o + 2]);
            y0 = Math.min(y0, shape[o + 1] - shape[o + 3]);
            x1 = Math.max(x1, shape[o] + shape[o + 2]);
            y1 = Math.max(y1, shape[o + 1] + shape[o + 3]);
            maxDepth = Math.max(maxDepth, Math.min(shape[o + 2], shape[o + 3]));
        }
        float pad = 3f + merge * 0.25f;
        x0 -= pad; y0 -= pad; x1 += pad; y1 += pad;
        int gw = (int) Math.ceil((x1 - x0) / g) + 1, gh = (int) Math.ceil((y1 - y0) / g) + 1;
        int gn = gw * gh;
        if (grid.length < gn) {
            grid = new float[gn];
            hEdge = new int[gn];
            vEdge = new int[gn];
            nodeV = new int[gn];
        }
        for (int j = 0; j < gh; j++) {
            for (int i = 0; i < gw; i++) grid[j * gw + i] = sd(x0 + i * g, y0 + j * g);
        }
        Arrays.fill(hEdge, 0, gn, -1);
        Arrays.fill(vEdge, 0, gn, -1);

        // 2. marching squares 取出 d = 0 的輪廓線段
        bcount = 0;
        scount = 0;
        final int[] e = new int[4];
        for (int j = 0; j < gh - 1; j++) {
            for (int i = 0; i < gw - 1; i++) {
                int n00 = j * gw + i, n10 = n00 + 1, n01 = n00 + gw, n11 = n01 + 1;
                float d0 = grid[n00], d1 = grid[n10], d2 = grid[n11], d3 = grid[n01];
                int c = (d0 < 0 ? 1 : 0) | (d1 < 0 ? 2 : 0) | (d2 < 0 ? 4 : 0) | (d3 < 0 ? 8 : 0);
                if (c == 0 || c == 15) continue;
                float ax = x0 + i * g, ay = y0 + j * g, bx = ax + g, by = ay + g;
                e[0] = (d0 < 0) != (d1 < 0) ? edgeVertex(hEdge, n00, ax, ay, d0, bx, ay, d1) : -2;
                e[1] = (d1 < 0) != (d2 < 0) ? edgeVertex(vEdge, n10, bx, ay, d1, bx, by, d2) : -2;
                e[2] = (d3 < 0) != (d2 < 0) ? edgeVertex(hEdge, n01, ax, by, d3, bx, by, d2) : -2;
                e[3] = (d0 < 0) != (d3 < 0) ? edgeVertex(vEdge, n00, ax, ay, d0, ax, by, d3) : -2;
                boolean ok;
                // 對角兩點在內的模稜兩可格：看格子中心在內或在外，決定兩塊是相連還是分開
                if (c == 5 || c == 10) {
                    boolean in = sd(ax + g * 0.5f, ay + g * 0.5f) < 0f;
                    if ((c == 5) == in) ok = seg(e[3], e[2]) && seg(e[0], e[1]);
                    else ok = seg(e[0], e[3]) && seg(e[1], e[2]);
                }
                else {
                    int a = -2, b = -2;
                    for (int q = 0; q < 4; q++) {
                        if (e[q] == -2) continue;
                        if (a == -2) a = e[q]; else b = e[q];
                    }
                    ok = seg(a, b);
                }
                if (!ok) return false;
            }
        }

        // 3. 轉彎的地方加密，圓角才不會變成多邊形
        for (int pass = 0; pass < 3; pass++) {
            int n = scount;
            for (int s = 0; s < n; s++) {
                int a = segA[s], b = segB[s];
                if (bNx[a] * bNx[b] + bNy[a] * bNy[b] > (count < 2 ? 0.99f : 0.975f)) continue;
                if (bcount >= MAXB || scount >= MAXSEG) return false;
                int mid = bcount;
                float mx = (bX[a] + bX[b]) * 0.5f, my = (bY[a] + bY[b]) * 0.5f;
                float len2 = (bX[a] - bX[b]) * (bX[a] - bX[b]) + (bY[a] - bY[b]) * (bY[a] - bY[b]);
                project(mid, mx, my);
                // 投影後跑太遠（跳到另一段輪廓）就放棄加密這一段
                if ((bX[mid] - mx) * (bX[mid] - mx) + (bY[mid] - my) * (bY[mid] - my) > 0.2f * len2) continue;
                bcount++;
                segB[s] = mid;
                segA[scount] = mid;
                segB[scount] = b;
                scount++;
            }
        }

        // 4. 等高線的深度：邊緣附近很密（亮邊、暗縫），bezel 內均勻，平坦區稀疏
        int r = 0;
        final float[] fine = {1f, 1.6f, 2.2f, 2.8f, 3.6f, 4.5f, 6f, 7.5f, 9f, 11f, 14f};
        final float[] cand = new float[64];
        int cn = 0;
        for (float v : fine) cand[cn++] = v * dpr;
        for (float v = 14f + rimSoft; v < rimSoft * 4f && cn < 40; v += Math.max(2f, rimSoft * 0.5f)) cand[cn++] = v * dpr;
        int nb = count < 2 ? 16 : 8;
        // 等高線圈只鋪到實際有折射的深度（邊寬不會超過最大的圓角）；更裡面交給襯底的格子，內部才不會畫兩遍
        float maxCorner = 0f;
        for (int i = 0; i < count * 4; i++) maxCorner = Math.max(maxCorner, corner[i]);
        float effB = Math.min(bezel, Math.max(maxCorner, 1f));
        for (int i = 1; i <= nb; i++) cand[cn++] = effB * i / nb;
        float bandMax = Math.min(maxDepth, Math.max(effB, Math.max(16f, rimSoft * 4f) * dpr) + 2f * dpr);
        cand[cn++] = bandMax;
        Arrays.sort(cand, 0, cn);
        lev[r++] = -0.5f;
        lev[r++] = 0.5f;
        float gap = count < 2 ? 0.7f : 1.6f * dpr;
        // two shapes: rings only hug the edge; the interior (incl. the neck, where rings from both sides would collide) is the continuous grid
        float ringMax = count < 2 ? bandMax : Math.min(maxDepth, bezel);
        for (int i = 0; i < cn && r < MAXR; i++) {
            if (cand[i] > ringMax || cand[i] - lev[r - 1] < gap) continue;
            lev[r++] = cand[i];
        }
        int need = scount * (r - 1) * 6;
        if (bcount * r + 8 > MAXV || need + 6 > idx.length) return false;

        // 5. 襯底：用同一份格子把玻璃內部整個鋪滿（邊界格沿輪廓切開），每個格點同樣算好折射與打光，
        //    只是比較粗。等高線在中軸或兩片剛接觸的鞍點走不下去時，露出來的是這一層，不會破洞。
        int v = bcount * r, ic = 0;
        Arrays.fill(nodeV, 0, gn, -1);
        final int[] cq = new int[4], poly = new int[8];
        for (int j = 0; j < gh - 1; j++) {
            for (int i = 0; i < gw - 1; i++) {
                int n00 = j * gw + i;
                cq[0] = n00; cq[1] = n00 + 1; cq[2] = n00 + gw + 1; cq[3] = n00 + gw;
                int c = 0;
                for (int q = 0; q < 4; q++) if (grid[cq[q]] < 0f) c |= 1 << q;
                if (c == 0) continue;
                if (v + 4 > MAXV || ic + 18 + need > idx.length) return false;
                for (int q = 0; q < 4; q++) {
                    if ((c & (1 << q)) == 0 || nodeV[cq[q]] >= 0) continue;
                    float px = x0 + (i + (q == 1 || q == 2 ? 1 : 0)) * g, py = y0 + (j + (q >= 2 ? 1 : 0)) * g;
                    grad(px, py);
                    put(v, px, py, gd, gnx, gny);
                    nodeV[cq[q]] = v++;
                }
                e[0] = hEdge[n00]; e[1] = vEdge[n00 + 1]; e[2] = hEdge[n00 + gw]; e[3] = vEdge[n00];
                if ((c == 5 || c == 10) && sd(x0 + (i + 0.5f) * g, y0 + (j + 0.5f) * g) >= 0f) {
                    // 對角兩塊不相連：各切一個角
                    for (int q = 0; q < 4; q++) {
                        int ea = e[q], eb = e[(q + 3) & 3];
                        if ((c & (1 << q)) == 0 || ea < 0 || eb < 0) continue;
                        idx[ic++] = (short) nodeV[cq[q]]; idx[ic++] = (short) (ea * r + 1); idx[ic++] = (short) (eb * r + 1);
                    }
                    continue;
                }
                // 沿格子周邊走一圈：在內的角點與邊上的輪廓點依序組成多邊形，再切成扇形
                int pn = 0;
                for (int q = 0; q < 4; q++) {
                    boolean in = (c & (1 << q)) != 0, inNext = (c & (1 << ((q + 1) & 3))) != 0;
                    if (in) poly[pn++] = nodeV[cq[q]];
                    if (in != inNext && e[q] >= 0) poly[pn++] = e[q] * r + 1;
                }
                for (int q = 1; q + 1 < pn; q++) {
                    idx[ic++] = (short) poly[0]; idx[ic++] = (short) poly[q]; idx[ic++] = (short) poly[q + 1];
                }
            }
        }
        vcount = v;
        final int icUnder = ic;

        // 6. 每個輪廓點沿法線往內走，一圈一圈放頂點
        for (int b = 0; b < bcount; b++) {
            int base = b * r;
            float nxp = bNx[b], nyp = bNy[b];
            put(base, bX[b] + nxp * 0.5f, bY[b] + nyp * 0.5f, 0.5f, nxp, nyp);
            float x = bX[b] - nxp * 0.5f, y = bY[b] - nyp * 0.5f, dcur = -0.5f;
            put(base + 1, x, y, dcur, nxp, nyp);
            reach[b] = r - 1;
            for (int k = 2; k < r; k++) {
                {
                    float step = lev[k] - lev[k - 1];
                    float qx = x - nxp * step, qy = y - nyp * step;
                    boolean ok = false;
                    // 牛頓法修正到這一圈的深度；融合處距離場的斜率不是 1，要除以實際斜率
                    for (int it = 0; it < 4; it++) {
                        grad(qx, qy);
                        float err = gd + lev[k];
                        if (Math.abs(err) < 0.5f) { ok = true; break; }
                        if (gmag < 0.2f || it == 3) break;
                        float mv = Math.max(-step, Math.min(step, err / gmag));
                        qx -= gnx * mv;
                        qy -= gny * mv;
                    }
                    // 細頸處的點會被梯度帶著沿中軸跑很遠或急轉彎：那不是往內一圈，視為到底
                    if (ok) {
                        float mvx = qx - x, mvy = qy - y;
                        float lim = 1.6f * step / Math.max(gmag, 0.2f) + 2f;   // 斜率小的地方本來就要走比較遠
                        if (mvx * mvx + mvy * mvy > lim * lim || gnx * nxp + gny * nyp < 0.3f) ok = false;
                    }
                    if (ok) {
                        x = qx;
                        y = qy;
                        dcur = gd;
                        nxp = gnx;
                        nyp = gny;
                    } else {
                        // reached the medial axis (or the neck between two shapes): this point stops here.
                        // Deeper rings are simply not drawn for it; the grid underneath shows instead.
                        reach[b] = k - 1;
                        break;
                    }
                }
                put(base + k, x, y, dcur, nxp, nyp);
            }
        }

        // 7. 相鄰輪廓點之間、相鄰等高線之間連成四邊形
        for (int s = 0; s < scount; s++) {
            int a = segA[s] * r, b = segB[s] * r;
            int kmax = Math.min(reach[segA[s]], reach[segB[s]]);
            for (int k = 0; k < kmax; k++) {
                idx[ic++] = (short) (a + k); idx[ic++] = (short) (b + k); idx[ic++] = (short) (b + k + 1);
                idx[ic++] = (short) (a + k); idx[ic++] = (short) (b + k + 1); idx[ic++] = (short) (a + k + 1);
            }
        }
        // 8. 平坦的內部（沒有折射、霧面比例固定）排到後面
        if (inner.length < ic) inner = new short[idx.length];
        float flat = 1f - frost;
        int ne = 0, n = 0;
        int neU = 0, nU = 0;
        for (int i = 0; i < ic; i += 3) {
            if (i == icUnder) { neU = ne; nU = n; }
            int a = idx[i] & 0xFFFF, b = idx[i + 1] & 0xFFFF, c = idx[i + 2] & 0xFFFF;
            boolean in = sx[a] == 0f && sy[a] == 0f && sx[b] == 0f && sy[b] == 0f && sx[c] == 0f && sy[c] == 0f
                    && Math.abs(stat[a * STAT + 4] - flat) < 1e-4f && Math.abs(stat[b * STAT + 4] - flat) < 1e-4f && Math.abs(stat[c * STAT + 4] - flat) < 1e-4f;
            if (in) {
                inner[n++] = idx[i]; inner[n++] = idx[i + 1]; inner[n++] = idx[i + 2];
            } else {
                idx[ne++] = idx[i]; idx[ne++] = idx[i + 1]; idx[ne++] = idx[i + 2];
            }
        }
        System.arraycopy(inner, 0, idx, ne, n);
        if (icUnder >= ic) { neU = ne; nU = n; }
        iEdge = ne;
        iEdgeU = neU;
        iInnerU = ne + nU;
        icount = ic;
        return true;
    }
}
