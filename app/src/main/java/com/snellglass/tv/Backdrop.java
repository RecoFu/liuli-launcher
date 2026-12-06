package com.snellglass.tv;

import android.opengl.GLES20;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Random;

/**
 * 海報牆以外的背景樣式。和玻璃同一個原則：形狀與顏色在 CPU（或頂點著色器，全精度）算好，
 * 片段著色器只內插顏色——半精度的 GPU 也能在原生解析度畫，沒有放大的糊，也不吃填充率。
 *
 * 同一份幾何可以畫到任何目標（螢幕、給玻璃取樣的貼圖、給霧面的 1/4 小圖），所以不需要讀回或另外畫小圖。
 * 座標是「由上往下」的螢幕像素；樣式的設計尺寸是 480×270 的邏輯畫面，乘上 [k] 換成像素。
 *
 * 樣式的外觀參照琉璃 Launcher 的同名背景重新寫成（網格漸層的做法出自 Paper Shaders，見 mgrad.vert）。
 */
final class Backdrop {
    static final int WALL = 0, MESH = 1, BOKEH = 2, SPIRAL = 3;

    private static final float LW = 480f, LH = 270f;
    private static final double TAU = Math.PI * 2;
    private static final int VSZ = 6;                 // x, y, r, g, b, a（預乘）
    private static final int MAXV = 30000, MAXI = 120000;
    private static final int CIRC = 256;
    private static final float[] COS = new float[CIRC], SIN = new float[CIRC];

    static {
        for (int i = 0; i < CIRC; i++) {
            COS[i] = (float) Math.cos(i * TAU / CIRC);
            SIN[i] = (float) Math.sin(i * TAU / CIRC);
        }
    }

    // ---- 狀態：色相、飽和度、焦點位置（0～1）、脈動、持續動畫的時鐘
    private double at;
    private float hue = 228f, sat = 0.5f, fx = 0.5f, fy = 0.5f, pulse, ripple;
    private float hueShift, hueShiftGoal;
    private int style = WALL;

    private GlassRenderer.Prog colProg, ditherProg, gradProg;
    private int noiseTex;
    private int W, H;
    private float k = 1f;

    // 每格重建的批次（光斑）
    private final float[] va = new float[MAXV * VSZ];
    private final short[] ia = new short[MAXI];
    private FloatBuffer vb;
    private ShortBuffer ib;
    private int vn, in, ditherIn;

    // 螺旋（建一次，之後只旋轉、平移）
    private FloatBuffer spVb;
    private ShortBuffer spIb;
    private int spIn;
    private final float[] spBg = new float[3], spFg = new float[3];
    private float spCos = 1f, spSin;

    // 網格漸層的格子
    private static final int GX = 128, GY = 72;
    private FloatBuffer ggVb;
    private ShortBuffer ggIb;
    private int ggIn;
    private final float[] mgT = new float[4], mgP = new float[10], mgC = new float[15];

    // 光斑
    private static final int NB = 83;
    private final float[] bX = new float[NB], bY = new float[NB], bN = new float[NB], bR = new float[NB],
            bH = new float[NB], bA = new float[NB], bPar = new float[NB];
    private final float[] ring = new float[16], rgb = new float[3];
    private static final int HSZ = 14;      // 一個大光暈：x, y, 半徑, 兩個色標位置, 三組顏色
    private final float[] halo = new float[8 * HSZ];

    void init(GlassRenderer host) {
        String vs = host.asset("col.vert"), fs = host.asset("col.frag");
        colProg = host.program(vs, fs, "aPos", "aCol");
        ditherProg = host.program(vs, "#define DITHER\n" + fs, "aPos", "aCol");
        gradProg = host.program(host.asset("mgrad.vert"), "#define DITHER\n" + fs, "aPos");

        // 抖色用的雜訊：每個通道各自獨立，最近鄰取樣、一格一個像素
        Random rnd = new Random(3);
        byte[] px = new byte[64 * 64 * 4];
        rnd.nextBytes(px);
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        noiseTex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 64, 64, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(px));
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);

        if (vb == null) {
            vb = ByteBuffer.allocateDirect(MAXV * VSZ * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            ib = ByteBuffer.allocateDirect(MAXI * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            buildGrid();
            seedBokeh();
        }
    }

    void resize(int w, int h) {
        if (w == W && h == H) return;
        W = w;
        H = h;
        k = W / LW;
        buildSpiral();
    }

    /** 給「自動」色調用的粗略亮度。 */
    float luma() {
        return style == MESH ? 0.36f : style == SPIRAL ? 0.22f : 0.1f;
    }

    /**
     * 每格呼叫一次。[focusX]/[focusY]＝焦點位置（0～1，這裡用玻璃的中心）；[bounced]＝玻璃剛撞到邊界：
     * 背景脈動一下並換一個顏色，和琉璃簡潔模式的行為一樣。
     */
    void update(int style, float dt, float speed, float baseHue, float focusX, float focusY, boolean bounced) {
        this.style = style;
        at += dt * speed;
        if (bounced) {
            pulse = 1f;
            hueShiftGoal += 47f;
        }
        pulse = Math.max(0f, pulse - dt / 0.9f);
        ripple += pulse * dt * 2f;
        if (ripple > 7853.98f) ripple -= 7853.98f;   // 1000 turns of the spiral phase (ripple * 0.8)
        hueShift += (hueShiftGoal - hueShift) * (1f - (float) Math.exp(-dt / 1.1f));
        if (hueShiftGoal > 360f && hueShift > 360f) {
            hueShiftGoal -= 360f;
            hueShift -= 360f;
        }
        hue = baseHue + hueShift;
        fx = focusX;
        fy = focusY;

        if (style == BOKEH) buildBokeh();
        else if (style == SPIRAL) {
            double ph = (at * 0.2 + ripple * 0.8) % TAU;
            spCos = (float) Math.cos(ph);
            spSin = (float) Math.sin(ph);
            toned(hslGl(0f, 0.85f, 0.09f), spBg);
            toned(hslGl(15f, 0.75f, 0.50f), spFg);
        } else if (style == MESH) meshParams();
    }

    /** 畫到目前綁定的目標（呼叫端設好 viewport 與 scissor）。[ySign]＝-1 時上下顛倒（畫進貼圖）。結束時混色關閉、屬性 0 與 1 開啟。 */
    void draw(float ySign) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex);
        if (style == MESH) {
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisableVertexAttribArray(1);
            GLES20.glUseProgram(gradProg.id);
            GLES20.glUniform1i(gradProg.u("uNoise"), 0);
            GLES20.glUniform3f(gradProg.u("uView"), W / 64f, H / 64f, ySign);
            GLES20.glUniform4fv(gradProg.u("uT"), 1, mgT, 0);
            GLES20.glUniform2fv(gradProg.u("uP"), 5, mgP, 0);
            GLES20.glUniform3fv(gradProg.u("uC"), 5, mgC, 0);
            ggVb.position(0);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, ggVb);
            ggIb.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, ggIn, GLES20.GL_UNSIGNED_SHORT, ggIb);
            GLES20.glEnableVertexAttribArray(1);
            return;
        }
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        if (style == SPIRAL) {
            GLES20.glClearColor(spBg[0], spBg[1], spBg[2], 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glEnable(GLES20.GL_BLEND);
            use(colProg, ySign, spCos, -spSin, spSin, spCos, fx * W, fy * H, spFg[0], spFg[1], spFg[2], 1f);
            pointers(spVb);
            spIb.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, spIn, GLES20.GL_UNSIGNED_SHORT, spIb);
            GLES20.glDisable(GLES20.GL_BLEND);
            return;
        }
        // 光斑：底色、焦點光暈、幾個極大的光暈與暗角合成一層不透明的漸層（要抖色），其餘光斑是加色混合
        pointers(vb);
        GLES20.glDisable(GLES20.GL_BLEND);
        use(ditherProg, ySign, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f, 1f);
        GLES20.glUniform1i(ditherProg.u("uNoise"), 0);
        ib.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, ditherIn, GLES20.GL_UNSIGNED_SHORT, ib);
        GLES20.glEnable(GLES20.GL_BLEND);
        use(colProg, ySign, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f, 1f);
        ib.position(ditherIn);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, in - ditherIn, GLES20.GL_UNSIGNED_SHORT, ib);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private void use(GlassRenderer.Prog p, float ySign, float m00, float m01, float m10, float m11, float ox, float oy,
                     float r, float g, float b, float a) {
        GLES20.glUseProgram(p.id);
        GLES20.glUniform4f(p.u("uXf"), m00, m01, m10, m11);
        GLES20.glUniform2f(p.u("uOfs"), ox, oy);
        GLES20.glUniform3f(p.u("uView"), 2f / W, 2f / H, ySign);
        GLES20.glUniform4f(p.u("uTint"), r, g, b, a);
    }

    private static void pointers(FloatBuffer buf) {
        buf.position(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, VSZ * 4, buf);
        buf.position(2);
        GLES20.glVertexAttribPointer(1, 4, GLES20.GL_FLOAT, false, VSZ * 4, buf);
    }

    // ---------------------------------------------------------------- 顏色

    private static void hsl(float h, float s, float l, float[] out) {
        h = ((h % 360f) + 360f) % 360f;
        s = Math.max(0f, Math.min(1f, s));
        l = Math.max(0f, Math.min(1f, l));
        float c = (1f - Math.abs(2f * l - 1f)) * s, hp = h / 60f, x = c * (1f - Math.abs(hp % 2f - 1f)), m = l - c * 0.5f;
        float r, g, b;
        if (hp < 1f) { r = c; g = x; b = 0f; }
        else if (hp < 2f) { r = x; g = c; b = 0f; }
        else if (hp < 3f) { r = 0f; g = c; b = x; }
        else if (hp < 4f) { r = 0f; g = x; b = c; }
        else if (hp < 5f) { r = x; g = 0f; b = c; }
        else { r = c; g = 0f; b = x; }
        out[0] = r + m;
        out[1] = g + m;
        out[2] = b + m;
    }

    /** 向量樣式的取色：以主色為中心，飽和度跟著主色，背景永遠是暗、同色系。 */
    private float[] hslV(float dh, float s, float l) {
        hsl(hue + dh, s * sat * 1.6f, l, rgb);
        return rgb;
    }

    /** 漸層樣式的取色：飽和度只部分跟著主色（灰階的主色也還有顏色）。 */
    private float[] hslGl(float dh, float s, float l) {
        hsl(hue + dh, s * (0.45f + 0.9f * sat), l, rgb);
        return rgb;
    }

    /** 高光壓縮：亮度超過 0.55 的部分壓扁，背景不搶上面的東西。 */
    private static void toned(float[] c, float[] out) {
        float tl = 0.299f * c[0] + 0.587f * c[1] + 0.114f * c[2];
        float s = tl > 0.55f ? (0.55f + (tl - 0.55f) * 0.45f) / tl : 1f;
        out[0] = c[0] * s;
        out[1] = c[1] * s;
        out[2] = c[2] * s;
    }

    // ---------------------------------------------------------------- 批次

    private int vert(float x, float y, float r, float g, float b, float a) {
        int o = vn * VSZ;
        va[o] = x; va[o + 1] = y; va[o + 2] = r; va[o + 3] = g; va[o + 4] = b; va[o + 5] = a;
        return vn++;
    }

    private void tri(int a, int b, int c) {
        ia[in++] = (short) a; ia[in++] = (short) b; ia[in++] = (short) c;
    }

    /**
     * 一個圓：圓心加三圈，[ring] 放四組預乘的 rgba（圓心、第一圈、第二圈、外緣），[f1]/[f2]＝內兩圈的半徑比例。
     * 顏色在圈與圈之間線性內插，等於一個四個色標的放射漸層。
     */
    private void disc(float cx, float cy, float r, int seg, float f1, float f2) {
        if (cx + r < 0f || cx - r > W || cy + r < 0f || cy - r > H) return;
        if (vn + 1 + seg * 3 > MAXV || in + seg * 15 > MAXI) return;
        final float[] c = ring;
        boolean big = r > 48f;          // 小的整顆用圓心的暗角係數就夠
        float m = keep(cx, cy);
        int c0 = vert(cx, cy, c[0] * m, c[1] * m, c[2] * m, c[3]);
        float r1 = r * f1, r2 = r * f2;
        for (int i = 0; i < seg; i++) {
            int t = i * CIRC / seg;
            float ux = COS[t], uy = SIN[t];
            float x = cx + ux * r1, y = cy + uy * r1;
            if (big) m = keep(x, y);
            vert(x, y, c[4] * m, c[5] * m, c[6] * m, c[7]);
            x = cx + ux * r2; y = cy + uy * r2;
            if (big) m = keep(x, y);
            vert(x, y, c[8] * m, c[9] * m, c[10] * m, c[11]);
            vert(cx + ux * r, cy + uy * r, c[12], c[13], c[14], c[15]);
        }
        for (int i = 0; i < seg; i++) {
            int a = c0 + 1 + i * 3, b = c0 + 1 + ((i + 1) % seg) * 3;
            tri(c0, a, b);
            tri(a, a + 1, b + 1); tri(a, b + 1, b);
            tri(a + 1, a + 2, b + 2); tri(a + 1, b + 2, b + 1);
        }
    }

    /** 暗角留下的亮度：中心 1，往外降到 0.58。光斑是加色，把係數乘進頂點顏色就等於最後整面蓋一層暗角，少畫一層全螢幕。 */
    private float keep(float x, float y) {
        float dx = x - W * 0.5f, dy = y - H * 0.48f;
        float d = (float) Math.sqrt(dx * dx + dy * dy) / (LW * 0.75f * k);
        return 1f - 0.42f * Math.max(0f, Math.min(1f, (d - 0.22f) / 0.78f));
    }

    private void ringColor(int i, float[] c, float a, boolean additive) {
        ring[i * 4] = c[0] * a;
        ring[i * 4 + 1] = c[1] * a;
        ring[i * 4 + 2] = c[2] * a;
        ring[i * 4 + 3] = additive ? 0f : a;
    }

    // ---------------------------------------------------------------- 光斑

    /**
     * 照相機散景的景深關係：近度 n 越大，散景圓越大、越柔、單位面積越暗，視差也越大。
     * 近度偏向遠方抽樣：遠處的小光點很多，近處的大光斑很少，再加幾個極大、極淡的光暈。
     */
    private void seedBokeh() {
        Random rnd = new Random(7);
        final float[][] b = new float[NB][];
        for (int i = 0; i < 78; i++) {
            float n = (float) Math.pow(rnd.nextFloat(), 2.1);
            float r = (1.3f + 46f * n * n + 6f * n) * (0.75f + 0.5f * rnd.nextFloat());
            b[i] = new float[]{rnd.nextFloat() * LW * 1.5f - LW * 0.25f, rnd.nextFloat() * LH * 1.1f - LH * 0.05f, n, r,
                    (rnd.nextFloat() - 0.5f) * 70f, 0.5f + 0.5f * rnd.nextFloat()};
        }
        for (int i = 78; i < NB; i++) {
            float n = 0.9f + 0.1f * rnd.nextFloat();
            b[i] = new float[]{rnd.nextFloat() * LW * 1.6f - LW * 0.3f, rnd.nextFloat() * LH, n, 85f + 75f * rnd.nextFloat(),
                    (rnd.nextFloat() - 0.5f) * 50f, 0.7f + 0.3f * rnd.nextFloat()};
        }
        java.util.Arrays.sort(b, (p, q) -> Float.compare(p[2], q[2]));   // 由遠到近畫
        for (int i = 0; i < NB; i++) {
            bX[i] = b[i][0]; bY[i] = b[i][1]; bN[i] = b[i][2]; bR[i] = b[i][3]; bH[i] = b[i][4]; bA[i] = b[i][5];
            bPar[i] = 0.03f + 0.5f * (float) Math.pow(bN[i], 1.4);
        }
    }

    private void buildBokeh() {
        vn = 0;
        in = 0;
        // 極大、極淡的光暈（半徑三百像素以上、沒有光圈邊）直接算進底色那一層：疊上去畫的話每個都是大半個螢幕的混色
        int nh = 0;
        for (int i = 0; i < NB; i++) {
            if (bR[i] < 84f) continue;
            float n = bN[i], par = bPar[i], r = bR[i] * (1f + pulse * (0.08f + 0.2f * n));
            float a = bA[i] * (0.62f / (1f + r * 0.055f)), soft = 0.55f + 0.4f * n;
            int o = nh * HSZ;
            halo[o] = (bX[i] - (fx - 0.5f) * LW * par) * k;
            halo[o + 1] = (bY[i] - (fy - 0.5f) * LH * par * 0.45f) * k;
            halo[o + 2] = r * k;
            halo[o + 3] = 1f - soft * 0.45f;
            halo[o + 4] = 1f - soft * 0.18f;
            float[] c = hslV(bH[i], 0.9f, 0.62f);
            halo[o + 5] = c[0] * a * 0.8f; halo[o + 6] = c[1] * a * 0.8f; halo[o + 7] = c[2] * a * 0.8f;
            c = hslV(bH[i], 0.9f, 0.60f);
            halo[o + 8] = c[0] * a * 0.75f; halo[o + 9] = c[1] * a * 0.75f; halo[o + 10] = c[2] * a * 0.75f;
            c = hslV(bH[i], 0.9f, 0.66f);
            halo[o + 11] = c[0] * a * 0.8f; halo[o + 12] = c[1] * a * 0.8f; halo[o + 13] = c[2] * a * 0.8f;
            nh++;
        }
        // 底層：左上到右下偏直的線性漸層 ＋ 焦點光暈 ＋ 大光暈，再乘上暗角
        float[] c = hslV(-8f, 0.7f, 0.04f);
        float ar = c[0], ag = c[1], ab = c[2];
        c = hslV(14f, 0.8f, 0.10f);
        float br = c[0], bg = c[1], bb = c[2];
        c = hslV(0f, 0.9f, 0.5f);
        float gr = c[0], gg = c[1], gb = c[2];
        float gx = LW * 0.25f, gy = LH, gl = gx * gx + gy * gy;
        float glowX = fx * W, glowY = fy * H, glowR = LW * 0.55f * k;
        final int nxg = 64, nyg = 36;
        for (int j = 0; j <= nyg; j++) {
            for (int i = 0; i <= nxg; i++) {
                float x = W * i / (float) nxg, y = H * j / (float) nyg;
                float t = Math.max(0f, Math.min(1f, (x * gx + y * gy) / (gl * k)));
                float r = ar + (br - ar) * t, g = ag + (bg - ag) * t, b = ab + (bb - ab) * t;
                float dx = x - glowX, dy = y - glowY, d2 = dx * dx + dy * dy;
                if (d2 < glowR * glowR) {
                    float a = 0.09f * (1f - (float) Math.sqrt(d2) / glowR);
                    r += (gr - r) * a; g += (gg - g) * a; b += (gb - b) * a;
                }
                for (int h = 0; h < nh; h++) {
                    int o = h * HSZ;
                    float hr = halo[o + 2];
                    dx = x - halo[o]; dy = y - halo[o + 1]; d2 = dx * dx + dy * dy;
                    if (d2 >= hr * hr) continue;
                    float d = (float) Math.sqrt(d2) / hr, f1 = halo[o + 3], f2 = halo[o + 4];
                    if (d < f1) {
                        float u = d / f1;
                        r += halo[o + 5] + (halo[o + 8] - halo[o + 5]) * u;
                        g += halo[o + 6] + (halo[o + 9] - halo[o + 6]) * u;
                        b += halo[o + 7] + (halo[o + 10] - halo[o + 7]) * u;
                    } else if (d < f2) {
                        float u = (d - f1) / (f2 - f1);
                        r += halo[o + 8] + (halo[o + 11] - halo[o + 8]) * u;
                        g += halo[o + 9] + (halo[o + 12] - halo[o + 9]) * u;
                        b += halo[o + 10] + (halo[o + 13] - halo[o + 10]) * u;
                    } else {
                        float u = 1f - (d - f2) / (1f - f2);
                        r += halo[o + 11] * u; g += halo[o + 12] * u; b += halo[o + 13] * u;
                    }
                }
                float m = keep(x, y);
                vert(x, y, r * m, g * m, b * m, 1f);
            }
        }
        for (int j = 0; j < nyg; j++) {
            for (int i = 0; i < nxg; i++) {
                int a = j * (nxg + 1) + i;
                tri(a, a + 1, a + nxg + 2);
                tri(a, a + nxg + 2, a + nxg + 1);
            }
        }
        ditherIn = in;

        for (int i = 0; i < NB; i++) {
            if (bR[i] >= 84f) continue;
            float n = bN[i], par = bPar[i];
            float cx = (bX[i] - (fx - 0.5f) * LW * par) * k, cy = (bY[i] - (fy - 0.5f) * LH * par * 0.45f) * k;
            float r = bR[i] * (1f + pulse * (0.08f + 0.2f * n));
            float a = bA[i] * (0.62f / (1f + r * 0.055f));   // 單位面積亮度隨大小下降
            float rp = r * k;
            int seg = Math.max(10, Math.min(64, Math.round((float) Math.sqrt(bR[i] * 1.3f * k) * 4f) & ~1));
            if (r < 2.2f) {
                // 最遠的小光點：實心，外緣留一個像素反鋸齒
                c = hslV(bH[i], 0.85f, 0.72f);
                ringColor(0, c, a, true);
                ringColor(1, c, a, true);
                ringColor(2, c, a, true);
                ringColor(3, c, 0f, true);
                float ro = rp + 0.75f, fin = Math.max(0.1f, (rp - 0.75f) / ro);
                disc(cx, cy, ro, seg, fin * 0.5f, fin);
            } else {
                // 邊緣柔和度：遠的幾乎是實心、近的很軟；光圈邊（散景特有的一圈稍亮）只在中近景
                float soft = 0.55f + 0.4f * n;
                float rim = n > 0.15f ? 0.35f * (1f - n * 0.6f) : 0f;
                ringColor(0, hslV(bH[i], 0.9f, 0.62f), a * 0.8f, true);
                ringColor(1, hslV(bH[i], 0.9f, 0.60f), a * (0.75f + rim * 0.4f), true);
                ringColor(2, hslV(bH[i], 0.9f, 0.66f), a * (0.8f + rim), true);
                ringColor(3, rgb, 0f, true);
                disc(cx, cy, rp, seg, 1f - soft * 0.45f, 1f - soft * 0.18f);
            }
        }
        vb.position(0);
        vb.put(va, 0, vn * VSZ);
        ib.position(0);
        ib.put(ia, 0, in);
    }

    // ---------------------------------------------------------------- 螺旋

    /**
     * 螺旋條紋：中心線 r＝u·t／2π，條紋是中心線內外各 ¼ 圈圍成的帶。外緣從 t＝-π／2 的中心開始、
     * 內緣在 t＝π／2 回到中心，兩條邊在中心接成一條平滑的 S 形。兩條邊各加一個像素寬的反鋸齒邊條。
     * 半徑涵蓋螢幕對角線（焦點在哪裡都夠），每一段的弦高誤差不到 0.1 像素。
     */
    private void buildSpiral() {
        float u = H / 5.6f, q = u / (float) TAU;
        double rMax = Math.hypot(W, H), sEnd = TAU * (rMax / u + 0.25);
        int n = 0;
        for (double t = -Math.PI / 2; ; ) {
            n++;
            if (t >= sEnd) break;
            t = Math.min(sEnd, t + step(u * 0.25 + q * t));
        }
        float[] v = new float[n * 4 * VSZ];
        short[] idx = new short[(n - 1) * 18];
        int o = 0, ic = 0, i = 0;
        for (double t = -Math.PI / 2; ; i++) {
            float cx = (float) Math.cos(-t), cy = (float) Math.sin(-t);
            float ro = u * 0.25f + q * (float) t, ri = q * (float) t - u * 0.25f;
            boolean cap = ri <= 0.5f;   // 最裡面半圈：內側就是中心點
            o = sv(v, o, cx * (ro + 0.5f), cy * (ro + 0.5f), 0f);
            o = sv(v, o, cx * Math.max(0f, ro - 0.5f), cy * Math.max(0f, ro - 0.5f), 1f);
            float ia2 = cap ? 0f : ri + 0.5f, ib2 = cap ? 0f : ri - 0.5f;
            o = sv(v, o, cx * ia2, cy * ia2, 1f);
            o = sv(v, o, cx * ib2, cy * ib2, cap ? 1f : 0f);
            if (i > 0) {
                int a = (i - 1) * 4, b = i * 4;
                for (int e = 0; e < 3; e++) {
                    idx[ic++] = (short) (a + e); idx[ic++] = (short) (b + e); idx[ic++] = (short) (b + e + 1);
                    idx[ic++] = (short) (a + e); idx[ic++] = (short) (b + e + 1); idx[ic++] = (short) (a + e + 1);
                }
            }
            if (t >= sEnd) break;
            t = Math.min(sEnd, t + step(u * 0.25 + q * t));
        }
        spVb = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        spVb.put(v).position(0);
        spIb = ByteBuffer.allocateDirect(ic * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        spIb.put(idx, 0, ic).position(0);
        spIn = ic;
    }

    private static double step(double r) {
        return Math.max(0.012, Math.min(0.12, Math.sqrt(0.8 / Math.max(r, 1.0))));
    }

    private static int sv(float[] v, int o, float x, float y, float a) {
        v[o] = x; v[o + 1] = y; v[o + 2] = a; v[o + 3] = a; v[o + 4] = a; v[o + 5] = a;
        return o + VSZ;
    }

    // ---------------------------------------------------------------- 網格漸層

    private void buildGrid() {
        float[] v = new float[(GX + 1) * (GY + 1) * 2];
        int o = 0;
        for (int j = 0; j <= GY; j++) {
            for (int i = 0; i <= GX; i++) {
                v[o++] = i / (float) GX;
                v[o++] = j / (float) GY;
            }
        }
        short[] idx = new short[GX * GY * 6];
        int ic = 0;
        for (int j = 0; j < GY; j++) {
            for (int i = 0; i < GX; i++) {
                int a = j * (GX + 1) + i;
                idx[ic++] = (short) a; idx[ic++] = (short) (a + 1); idx[ic++] = (short) (a + GX + 2);
                idx[ic++] = (short) a; idx[ic++] = (short) (a + GX + 2); idx[ic++] = (short) (a + GX + 1);
            }
        }
        ggVb = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        ggVb.put(v).position(0);
        ggIb = ByteBuffer.allocateDirect(ic * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        ggIb.put(idx).position(0);
        ggIn = ic;
    }

    /** 相位全部在這裡用雙精度算好、各自取模後才交給著色器：開再久也不會因為精度一頓一頓，也不會跳。 */
    private double phase(double kk) {
        return (0.5 * 41.5 * kk + at * 0.15 * kk) % TAU;
    }

    private void meshParams() {
        mgT[0] = (float) phase(1.0);
        mgT[1] = (float) phase(0.2);
        mgT[2] = 0.12f + 0.25f * pulse;
        mgT[3] = 0.8f;
        for (int i = 0; i < 5; i++) {
            double a = i * 0.37, b = 0.6 + ((i / 3.0) % 1.0) * 0.9, c = 0.8 + (((i + 1) / 4.0) % 1.0);
            mgP[i * 2] = (float) (0.5 + 0.5 * Math.sin(phase(b) + a));
            mgP[i * 2 + 1] = (float) (0.5 + 0.5 * Math.cos(phase(c) + a * 1.5));
        }
        // 主色那一團被焦點輕輕吸過去
        mgP[0] += (fx - mgP[0]) * 0.35f;
        mgP[1] += (fy - mgP[1]) * 0.35f;
        // 調色盤：主色、深色、鄰近色、淡色、深的互補色
        System.arraycopy(hslGl(0f, 0.85f, 0.52f + 0.06f * pulse), 0, mgC, 0, 3);
        System.arraycopy(hslGl(25f, 0.7f, 0.13f), 0, mgC, 3, 3);
        System.arraycopy(hslGl(-45f, 0.8f, 0.46f), 0, mgC, 6, 3);
        System.arraycopy(hslGl(15f, 0.55f, 0.74f), 0, mgC, 9, 3);
        System.arraycopy(hslGl(200f, 0.45f, 0.16f), 0, mgC, 12, 3);
    }
}
