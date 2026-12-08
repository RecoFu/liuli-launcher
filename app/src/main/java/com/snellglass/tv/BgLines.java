package com.snellglass.tv;

/**
 * 線條類背景：特魯謝緞帶、三色濃醬。外觀參照琉璃 Launcher 的同名背景重新寫成。
 * 形狀是真正的向量網格（每條邊各帶一個像素的反鋸齒邊條），原生解析度下是銳利的；以前要先畫成遮罩圖再貼。
 */
final class BgLines {
    private static final float ASP = 16f / 9f;
    private final Backdrop b;
    private final float[] c0 = new float[3], c1 = new float[3], c2 = new float[3], c3 = new float[3];

    BgLines(Backdrop b) {
        this.b = b;
        solveBounds(9, 1.5);
    }

    void build(int style) {
        if (style == Backdrop.TRUCHET) truchet();
        else sauce();
    }

    private float[] gl(float[] out, float dh, float s, float l) {
        float[] r = b.hslGl(dh, s, l);
        Backdrop.toned(r, out);
        return out;
    }

    // ---------------------------------------------------------------- 特魯謝緞帶

    private static final float T_WIDTH = 0.085f + 0.35f * 0.19f;   // 緞帶半寬（格子單位）
    private int tSeg = 8;                                          // 每段四分之一圓切幾段：格子大就多切、格子小就少切
    private final float[] tOff = new float[12], tCol = new float[12 * 4];

    /** 每格的翻轉（固定的雜湊，64 格一循環）。 */
    private static boolean flip(int i, int j) {
        int n = (i & 63) * 374761393 + (j & 63) * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n ^ (n >>> 16)) & 1) == 1;
    }

    /**
     * 特魯謝拼磚：每格兩個四分之一圓，隨機翻轉，接成一條條蜿蜒的緞帶，整片慢慢往旁邊捲。
     * 緞帶的外緣、亮面與兩條細線參照 Subframe 的 truchet-ribbon（MIT License）。
     * 每段圓弧是一條橫切面有十二個頂點的帶子：外緣 → 細線 → 亮面 → 細線 → 外緣，交界各一個像素漸層。
     */
    private void truchet() {
        final float rows = Math.max(4f, Math.min(9f, b.par(0))), spread = b.par(3);
        final float W = b.W, H = b.H, cell = H / rows;
        tSeg = rows > 7f ? 6 : rows < 6f ? 12 : 8;       // 格子越多每段越短：頂點總數守在批次的上限裡
        final double t = b.at * 0.055;
        b.clear(gl(c0, 0f, 0.75f, 0.13f));
        gl(c1, 40f * spread, 0.85f, b.par(2));           // 緞帶亮面
        gl(c2, 20f * spread, 0.8f, 0.38f);               // 外緣色
        gl(c3, 0f, 0.8f, 0.24f);                         // 細線色
        float tw = T_WIDTH * cell * b.par(1), fw = Math.max(0.012f * cell, 1.2f), o1 = tw, o2 = 0.68f * tw + fw, o3 = 0.68f * tw - fw;
        // 橫切面：位置（離中心線幾個像素）與顏色（0 外緣、1 細線、2 亮面）
        final float[] off = tOff;
        off[0] = -o1 - 0.5f; off[1] = -o1 + 0.5f; off[2] = -o2 - 0.5f; off[3] = -o2 + 0.5f; off[4] = -o3 - 0.5f; off[5] = -o3 + 0.5f;
        for (int q = 0; q < 6; q++) off[11 - q] = -off[q];
        for (int q = 0; q < 6; q++) {
            int kind = q < 3 ? 0 : q < 5 ? 1 : 2;
            float r, g, bl, a = q == 0 ? 0f : 1f;
            if (kind == 0) { r = c1[0] + (c2[0] - c1[0]) * 0.38f; g = c1[1] + (c2[1] - c1[1]) * 0.38f; bl = c1[2] + (c2[2] - c1[2]) * 0.38f; }
            else if (kind == 1) { r = c1[0] + (c3[0] - c1[0]) * 0.42f; g = c1[1] + (c3[1] - c1[1]) * 0.42f; bl = c1[2] + (c3[2] - c1[2]) * 0.42f; }
            else { r = c1[0]; g = c1[1]; bl = c1[2]; }
            for (int m = 0; m < 2; m++) {
                int o = (m == 0 ? q : 11 - q) * 4;
                tCol[o] = r * a; tCol[o + 1] = g * a; tCol[o + 2] = bl * a; tCol[o + 3] = a;
            }
        }
        b.mode(Backdrop.BLEND);
        int i0 = (int) Math.floor(t - W / 2f / cell) - 1, cols = (int) (W / cell) + 3;
        float reach = 0.5f * cell + o1 + 1f;
        final int j0 = (int) Math.floor(-rows / 2f) - 1, j1 = (int) Math.ceil(rows / 2f);
        for (int i = i0; i < i0 + cols; i++) {
            for (int j = j0; j <= j1; j++) {
                boolean fl = flip(i, j);
                float x0 = W / 2f + (float) ((i - t) * cell), y0 = H / 2f + j * cell;
                // 兩個四分之一圓：不翻＝圓心在左上、右下角；翻＝右上、左下角
                arc(fl ? x0 + cell : x0, y0, fl ? 64 : 0, cell * 0.5f, reach);
                arc(fl ? x0 : x0 + cell, y0 + cell, fl ? 192 : 128, cell * 0.5f, reach);
            }
        }
    }

    /** 一段四分之一圓的緞帶。[start]＝起始角度（256 等分的圓，順時針）。 */
    private void arc(float cx, float cy, int start, float r, float reach) {
        if (cx + reach < 0f || cx - reach > b.W || cy + reach < 0f || cy - reach > b.H) return;
        final int T_SEG = tSeg;
        if (!b.room((T_SEG + 1) * 12, T_SEG * 11 * 6)) return;
        int first = b.vn;
        for (int s = 0; s <= T_SEG; s++) {
            double ang = (start + 64.0 * s / T_SEG) * Backdrop.TAU / 256.0;
            float ux = (float) Math.cos(ang), uy = (float) Math.sin(ang);
            for (int q = 0; q < 12; q++) {
                float rr = r + tOff[q];
                b.vert(cx + ux * rr, cy + uy * rr, tCol[q * 4], tCol[q * 4 + 1], tCol[q * 4 + 2], tCol[q * 4 + 3]);
            }
        }
        for (int s = 0; s < T_SEG; s++) {
            for (int q = 0; q < 11; q++) {
                int a = first + s * 12 + q;
                b.quad(a, a + 1, a + 13, a + 12);
            }
        }
    }

    // ---------------------------------------------------------------- 三色濃醬

    // 陣列照最多 15 瓣、每條交界線捲紋裡最多 192 個點配；預設 9 瓣、96 個點
    private static final int WMAX = 15, SW_IN_MAX = 192, SW_OUT = 36;   // 捲紋外面也要夠密：自然扭曲的起伏才彎得順
    private int SW_IN = 96, SW_PTS = SW_IN + SW_OUT;
    private int WEDGES;
    private double WAVE;
    private final double[] boundTheta = new double[WMAX];
    private final int[] boundM = new int[WMAX];
    private final float[] curve = new float[WMAX * (SW_IN_MAX + SW_OUT) * 2];
    // 攪拌的狀態：中心是阻尼彈簧，外圈的中心慢慢跟上，移動中捲紋鬆開、停下來再捲緊
    private float sCx = Float.NaN, sCy, sVx, sVy, sOx, sOy, sWind;
    private double sBreath, sDrift;

    private static float nh(int i, int j) {
        int n = i * 374761393 + j * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n ^ (n >>> 16)) & 0xFFFF) / 32767.5f - 1f;
    }

    /** 平滑的二維雜訊（格點取值、五次曲線內插），約 −1～1。 */
    private static float noise(double x, double y) {
        int i = (int) Math.floor(x), j = (int) Math.floor(y);
        float fx = (float) (x - i), fy = (float) (y - j);
        float ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f), uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f);
        float a = nh(i, j), b = nh(i + 1, j), c = nh(i, j + 1), d = nh(i + 1, j + 1);
        float top = a + (b - a) * ux, bot = c + (d - c) * ux;
        return top + (bot - top) * uy;
    }

    /**
     * 交界線的原始角度（預設九條）：瓣座標 t＝(9θ＋1.5·sin(2θ＋0.7))／2π 是整數的地方，牛頓法各解一次。
     * 「瓣數」或「瓣的不均勻」改了才重解。
     */
    private void solveBounds(int wedges, double wave) {
        WEDGES = wedges;
        WAVE = wave;
        int m0 = (int) Math.ceil((WEDGES * -Math.PI + WAVE * Math.sin(-2 * Math.PI + 0.7)) / Backdrop.TAU);
        for (int i = 0; i < WEDGES; i++) {
            int m = m0 + i;
            double th = Backdrop.TAU * m / WEDGES;
            for (int it = 0; it < 30; it++) {
                double f = (WEDGES * th + WAVE * Math.sin(2 * th + 0.7)) / Backdrop.TAU - m;
                th -= f / ((WEDGES + 2 * WAVE * Math.cos(2 * th + 0.7)) / Backdrop.TAU);
            }
            boundTheta[i] = th;
            boundM[i] = m;
        }
    }

    /**
     * 一層濃稠的三色流體，以攪拌中心為圓心分成九瓣（深、中、淺依序交錯）；中心附近被捲進去（最多約半圈），外緣不受影響。
     * 攪拌中心（焦點）像阻尼彈簧一樣追著玻璃：移動中捲紋鬆開、中間被拉長，停下來再慢慢捲緊。
     * 每條交界線是「角度＝原始角度 − a(r)」的曲線，相鄰兩條之間鋪成網格、外側各一個像素反鋸齒。
     */
    private void sauce() {
        final float H = b.H, unit = H / 0.8f, spread = b.par(4);
        // 參數取到滑桿的刻度（雙精度的 0.45、0.3 才和原本的常數一個位元都不差）
        final double TURNS = Math.round(b.par(0) * 100f) / 100.0, sig0 = Math.max(0.05, Math.round(b.par(1) * 100f) / 100.0), SIGMA2 = sig0 * sig0;
        int wedges = Math.max(6, Math.min(WMAX, 3 * Math.round(b.par(2) / 3f)));   // 三種顏色輪流：一定是 3 的倍數
        double wave = Math.max(0.0, Math.min(2.5, Math.round(b.par(3) * 10f) / 10.0));
        if (wedges != WEDGES || wave != WAVE) solveBounds(wedges, wave);
        // 捲得比預設緊時交界線彎得更急：點數跟著加，曲線才不會看得出一段一段
        SW_IN = TURNS <= 0.45 ? 96 : Math.min(SW_IN_MAX, (int) Math.round(96 * TURNS / 0.45));
        SW_PTS = SW_IN + SW_OUT;
        float dt = Math.max(0f, Math.min(0.25f, b.dt));
        float tx = b.fx * ASP * 0.8f, ty = b.fy * 0.8f;
        if (Float.isNaN(sCx)) { sCx = tx; sCy = ty; sOx = tx; sOy = ty; }
        for (float left = dt; left > 0f; ) {
            float h = Math.min(left, 1f / 120f);
            left -= h;
            // ω＝2.6、ζ＝0.9：原本 ω＝5、ζ＝0.55，時鐘 ↔ 天氣這種大跨距會衝過頭，捲紋被擠到破
            sVx += (6.8f * (tx - sCx) - 4.7f * sVx) * h;
            sVy += (6.8f * (ty - sCy) - 4.7f * sVy) * h;
            sCx += sVx * h;
            sCy += sVy * h;
        }
        float kOut = 1f - (float) Math.exp(-dt / 2.5f);
        sOx += (sCx - sOx) * kOut;
        sOy += (sCy - sOy) * kOut;
        float lag = Math.min(1f, (float) Math.hypot(sCx - sOx, sCy - sOy) / 0.5f);
        float wT = 1f - 0.8f * lag;
        sWind += (wT - sWind) * (1f - (float) Math.exp(-dt / (wT < sWind ? 0.4f : 3f)));
        sBreath += dt * 0.7;
        double amp = Backdrop.TAU * TURNS * sWind * (1 + 0.06 * Math.sin(sBreath) + 0.15 * b.pulse);

        double sig = sig0, rMax = 3.0;
        // 自然扭曲：一片緩慢漂移的平滑雜訊加在「瓣座標」上（等於把每條交界線的角度推前或拉後），
        // 交界線就不再是整齊的曲線，像真的攪過的醬。相鄰兩條線取樣的位置相近、推的方向也相近，所以不會交叉。
        final double nAmp = Math.max(0.0, Math.min(1.0, b.par(5))) * 0.5 * Backdrop.TAU / WEDGES;
        final double nF = 2.2 * Math.max(0.3, Math.min(2.0, b.par(6)));
        sDrift += dt * 0.035;
        if (sDrift > 4096.0) sDrift -= 4096.0;
        final double rFar = Math.max(3 * sig + 0.05, 1.9);
        for (int w = 0; w < WEDGES; w++) {
            for (int k = 0; k < SW_PTS; k++) {
                // 捲紋裡密、畫面範圍內（到 rFar）均勻、最後兩點直接拉到畫面外
                int ko = k - SW_IN + 1;
                double r = k < SW_IN ? 3 * sig * k / (SW_IN - 1)
                        : ko <= SW_OUT - 2 ? 3 * sig + (rFar - 3 * sig) * ko / (double) (SW_OUT - 2)
                        : rFar + (rMax - rFar) * (ko - (SW_OUT - 2)) / 2.0;
                double th = boundTheta[w] - amp * Math.exp(-r * r / SIGMA2);
                if (nAmp > 0.0) {
                    // 取樣點固定在外圈的座標上（不跟著攪拌中心跑），兩層：大起伏＋細一點的皺褶
                    double px = (sOx + r * Math.cos(th)) * nF, py = (sOy + r * Math.sin(th)) * nF;
                    float n = noise(px + sDrift, py - sDrift * 0.6) + 0.45f * noise(px * 2.3 - sDrift * 1.4 + 31.7, py * 2.3 + sDrift + 9.2);
                    th += nAmp * n;
                }
                float wg = Math.max(0f, Math.min(1f, ((float) r - 0.05f) / 0.85f));
                wg = wg * wg * (3f - 2f * wg);
                int o = (w * SW_PTS + k) * 2;
                curve[o] = (sCx + (sOx - sCx) * wg + (float) (r * Math.cos(th))) * unit;
                curve[o + 1] = (sCy + (sOy - sCy) * wg + (float) (r * Math.sin(th))) * unit;
            }
        }
        b.clear(gl(c0, -10f * spread, 0.75f, 0.16f));   // 深（巧克力）鋪底
        gl(c1, 30f * spread, 0.8f, 0.40f);              // 中（焦糖）
        gl(c2, 8f * spread, 0.7f, 0.66f);               // 淺（奶油）
        b.mode(Backdrop.BLEND);
        // 中間色的瓣在和淺色相接的那一側多鋪一個像素、不留半透明邊，最後才鋪淺色：
        // 每條交界只有上面那一層是半透明邊，底下墊的是正確的顏色（各自貼齊的話，兩邊的半透明邊會把底色透出來變成一條深色線）
        for (int i = 0; i < WEDGES; i++) if (Math.floorMod(boundM[i], 3) == 1) wedge(i, (i + 1) % WEDGES, c1, true);
        for (int i = 0; i < WEDGES; i++) if (Math.floorMod(boundM[i], 3) == 2) wedge(i, (i + 1) % WEDGES, c2, false);
    }

    private void wedge(int from, int to, float[] col, boolean under) {
        if (!b.room(SW_PTS * 4, (SW_PTS - 1) * 18)) return;
        int first = b.vn;
        for (int k = 0; k < SW_PTS; k++) {
            int oa = (from * SW_PTS + k) * 2, ob = (to * SW_PTS + k) * 2;
            float ax = curve[oa], ay = curve[oa + 1], bx = curve[ob], by = curve[ob + 1];
            fringe(from, k, bx - ax, by - ay);
            b.vert(ax - nX * 0.5f, ay - nY * 0.5f, 0f, 0f, 0f, 0f);
            b.vert(ax + nX * 0.5f, ay + nY * 0.5f, col[0], col[1], col[2], 1f);
            fringe(to, k, ax - bx, ay - by);
            if (under) {
                b.vert(bx, by, col[0], col[1], col[2], 1f);
                b.vert(bx - nX, by - nY, col[0], col[1], col[2], 1f);
            } else {
                b.vert(bx + nX * 0.5f, by + nY * 0.5f, col[0], col[1], col[2], 1f);
                b.vert(bx - nX * 0.5f, by - nY * 0.5f, 0f, 0f, 0f, 0f);
            }
        }
        for (int k = 0; k < SW_PTS - 1; k++) {
            int a = first + k * 4;
            for (int e = 0; e < 3; e++) b.quad(a + e, a + e + 1, a + e + 5, a + e + 4);
        }
    }

    private float nX, nY;

    /** 交界線在第 [k] 個點的法線（單位向量），朝向瓣的裡面（[inX],[inY] 那一側）。 */
    private void fringe(int w, int k, float inX, float inY) {
        int p = (w * SW_PTS + Math.max(k - 1, 0)) * 2, q = (w * SW_PTS + Math.min(k + 1, SW_PTS - 1)) * 2;
        float dx = curve[q] - curve[p], dy = curve[q + 1] - curve[p + 1], len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-5f) { nX = 0f; nY = 0f; return; }
        nX = -dy / len;
        nY = dx / len;
        if (nX * inX + nY * inY < 0f) { nX = -nX; nY = -nY; }
    }
}
