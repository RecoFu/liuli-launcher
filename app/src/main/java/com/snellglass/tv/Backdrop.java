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
 * 這個類別是共用的部分：狀態（色相、焦點、時鐘）、取色、一個每格重建的幾何批次與幾種基本形狀。
 * 各樣式在 Bg*.java，外觀參照琉璃 Launcher 的同名背景重新寫成。
 */
final class Backdrop {
    static final int WALL = 0, MESH = 1, BOKEH = 2, SPIRAL = 3, WAVES = 4, TRIANGLES = 5, DOTS = 6, TRAILS = 7,
            CONTOUR = 8, BEAMS = 9, SOLID = 10, BLACK = 11, GALAXY = 12, DEEPSEA = 13,
            AURORA = 14, CURTAIN = 15, BLINDS = 16, SIMPLEX = 17, WARP = 18, TRUCHET = 19, SAUCE = 20, WATERCOLOR = 21, ETHER = 22, YUSHAN = 23,
            NEURO = 24, ORBIT = 25, VORONOI = 26, METABALLS = 27, COUNT = 28;
    static final String[] NAMES = {"海報牆", "網格漸層", "光斑", "螺旋", "流線浪潮", "幾何三角", "波點圓圈", "光軌",
            "等高線", "光束", "純色", "純黑", "星空銀河", "深海",
            "柔極光", "極光簾", "漸層百葉", "色塊雜訊", "扭曲色帶", "特魯謝緞帶", "三色濃醬", "水彩暈染", "液態以太", "玉山星軌",
            "神經網紋", "點陣軌道", "細胞鑲嵌", "融球"};

    static final float LW = 480f, LH = 270f;
    static final double TAU = Math.PI * 2;
    static final int VSZ = 8;                 // x, y, r, g, b, a（預乘）, u, v
    static final int MAXV = 60000, MAXI = 200000;
    private static final int DRAW_MAX = 21000;      // 一個繪圖呼叫最多幾個索引（3 的倍數）
    static final int CIRC = 256;
    static final float[] COS = new float[CIRC], SIN = new float[CIRC];

    static {
        for (int i = 0; i < CIRC; i++) {
            COS[i] = (float) Math.cos(i * TAU / CIRC);
            SIN[i] = (float) Math.sin(i * TAU / CIRC);
        }
    }

    // ---- 狀態：色相、飽和度、焦點位置（0～1）、脈動、持續動畫的時鐘（秒，雙精度：開再久也不會一頓一頓）
    double at;
    float hue = 228f, sat = 0.5f, fx = 0.5f, fy = 0.5f, pulse, ripple;
    /** 脈動的原始值（一觸發就是 1，之後線性退掉）；[pulse] 是它緩起之後的樣子，樣式用那個。 */
    float pulseRaw;
    private float pulseMid, sfm = Float.NaN, sfn;
    /** 慢半拍的焦點位置（0～1）：兩級低通，約一秒多才到位。 */
    float sfx = Float.NaN, sfy;
    private float hueShift, hueShiftGoal;
    int style = WALL;

    private GlassRenderer.Prog colProg, ditherProg, sprProg, texProg, grainProg, gradProg, warpProg, rampProg, fieldProg;
    private int noiseTex, dotTex, auxTex, lutTex, bandTex;
    private final int[] fieldTex = new int[2], fieldW = new int[2], fieldH = new int[2];
    private int fieldNew;
    /** FIELD：前一張與最新一張純量場之間的混合比例（0＝前一張）。 */
    float fieldMix = 1f;
    /** 畫面實測的每秒格數（0＝還不知道），給會自己調整負擔的樣式看。 */
    float hostFps;
    /** 色表（RAMP 與扭曲色帶用）：每格可換，離線預覽也讀這份。 */
    byte[] lutData;
    int lutW, lutH;
    private final byte[] warpLut = new byte[256 * 3];
    /** 離線預覽用：留著貼圖資料給軟體繪圖讀。 */
    static boolean KEEP;
    byte[] auxData;
    int auxW, auxH;
    /** TEXADD 那一層疊上去的貼圖要乘的顏色。 */
    final float[] auxTint = new float[3];
    int W, H;
    float k = 1f;

    // ---- 每格重建的批次。分成幾段，每段一種畫法
    static final int OPAQUE = 0, BLEND = 1, BLEND_DITHER = 2, SPRITE = 3, TEXADD = 4, SCREEN = 5, GRAIN = 6, MULTIPLY = 7, RAMP = 8, FIELD = 9;   // RAMP：顏色從色表貼圖查（頂點給座標）   // TEXADD：不透明底色 ＋ 一張貼圖（加色）
    final float[] va = new float[MAXV * VSZ];
    final short[] ia = new short[MAXI];
    private FloatBuffer vb;
    private ShortBuffer ib;
    int vn, in;
    final int[] rStart = new int[16], rMode = new int[16];
    int rn;
    private float vigA;            // 暗角強度；大於 0 時每個頂點的顏色都乘上暗角係數
    final float[] rgb = new float[3], ring = new float[16];
    final float[] ca = new float[4], cb = new float[4];   // 兩個「目前顏色」（預乘），給漸層用
    float clearR, clearG, clearB;
    boolean clear;

    // 螺旋（建一次，之後只旋轉、平移）
    private FloatBuffer spVb;
    private ShortBuffer spIb;
    private int spIn;
    private final float[] spBg = new float[3], spFg = new float[3];
    private float spCos = 1f, spSin, spTurns, spWide;   // 幾何是照哪組參數建的（參數變了要重建）

    // 網格漸層的格子
    private static final int GX = 160, GY = 90;
    private FloatBuffer ggVb;
    private ShortBuffer ggIb;
    private int ggIn;
    private final float[] mgT = new float[4], mgP = new float[10], mgC = new float[15];

    private final BgVector vector = new BgVector(this);
    private final BgParticles particles = new BgParticles(this);
    private final BgGradient gradient = new BgGradient(this);
    private final BgLines lines = new BgLines(this);
    private final BgFluid fluid = new BgFluid(this);
    private final BgYushan yushan = new BgYushan(this);
    private final BgPaper paper = new BgPaper(this);
    /** 各樣式開放調整的參數目前的值（見 BgParams）。在 GL 執行緒換。 */
    float[][] pv = BgParams.defaults();
    /** 現在是一天裡的第幾分鐘（0～1440，可帶小數）：玉山的天色用。由呼叫端每格設定。 */
    float clockMin = 20f * 60f;

    /** 目前樣式的第 [i] 個參數。 */
    float par(int i) {
        return pv[style][i];
    }
    /** 這一格玻璃剛撞到邊界。 */
    boolean bounced;
    /** 這一格經過的實際秒數（不乘「背景流動」的速度）。 */
    float dt;
    private FloatBuffer wgVb;
    private ShortBuffer wgIb;
    private int wgIn;
    // 扭曲色帶的細網格：靜止時分成幾條橫帶輪流更新（這台電視的頂點處理慢，整張細網格每格重算會掉幀）
    private static final int FGX = 320, FGY = 180, BANDS = 5;
    private FloatBuffer fgVb;
    private ShortBuffer fgIb;
    private float warpP2 = Float.NaN, warpP3;
    private int warpStable;
    int warpBand;
    /** 這一格一定要整張重畫（樣式交叉淡化中：舊畫面每格疊在新畫面上，新畫面不能只更新一條）。 */
    boolean forceFull;

    /** 扭曲色帶這一格是不是只畫一條橫帶（要畫在背後那一張上）。 */
    boolean warpBanded() {
        return style == WARP && warpStable > 0 && !forceFull;
    }

    /** 剛畫完的是不是一輪的最後一條。 */
    boolean warpCycleDone() {
        return warpBand % BANDS == 0;
    }


    private static final float[] EXPN = new float[2049];

    static {
        for (int i = 0; i <= 2048; i++) EXPN[i] = (float) Math.exp(-i / 128.0);
    }

    /** e 的 -x 次方（x ≥ 0），查表內插：每格算上萬次也不花時間。 */
    static float expn(float x) {
        if (x <= 0f) return 1f;
        if (x >= 16f) return 0f;
        float f = x * 128f;
        int i = (int) f;
        return EXPN[i] + (EXPN[i + 1] - EXPN[i]) * (f - i);
    }

    void init(GlassRenderer host) {
        String vs = host.asset("col.vert"), fs = host.asset("col.frag");
        colProg = host.program(vs, fs, "aPos", "aCol", "aUv");
        ditherProg = host.program(vs, "#define DITHER\n" + fs, "aPos", "aCol", "aUv");
        sprProg = host.program("#define SPRITE\n" + vs, "#define SPRITE\n" + fs, "aPos", "aCol", "aUv");
        texProg = host.program("#define TEXADD\n" + vs, "#define TEXADD\n#define DITHER\n" + fs, "aPos", "aCol", "aUv");
        grainProg = host.program(vs, "#define GRAIN\n#define DITHER\n" + fs, "aPos", "aCol", "aUv");
        String rf = host.asset("ramp.frag");
        warpProg = host.program(host.asset("warp.vert"), host.asset("warp.frag"), "aPos");
        // 扭曲色帶的帶狀值：一個週期的 sin·cos，重複貼。頂點只內插平滑的扭曲座標，色帶的形狀逐像素查這張
        {
            final int bn = 512;
            byte[] band = new byte[bn * bn];
            for (int j = 0; j < bn; j++) {
                double cy = Math.cos((j + 0.5) * TAU / bn);
                for (int i = 0; i < bn; i++) {
                    double m = (0.3927 + 0.5 * Math.sin((i + 0.5) * TAU / bn) * cy) * 3.0;
                    band[j * bn + i] = (byte) Math.round(255.0 * Math.max(0.0, Math.min(1.0, (m + 0.5) / 3.5)));
                }
            }
            int[] bid = new int[1];
            GLES20.glGenTextures(1, bid, 0);
            bandTex = bid[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bandTex);
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, bn, bn, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(band));
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);
        }
        rampProg = host.program("#define SPRITE\n" + vs, rf, "aPos", "aCol", "aUv");
        fieldProg = host.program("#define SPRITE\n" + vs, host.asset("field.frag"), "aPos", "aCol", "aUv");
        auxTex = 0;
        lutTex = 0;
        fieldTex[0] = fieldTex[1] = 0;
        particles.reset();
        gradProg = host.program(host.asset("mgrad.vert"), "#define DITHER\n" + fs, "aPos");

        // 抖色用的雜訊：每個通道各自獨立，最近鄰取樣、一格一個像素
        Random rnd = new Random(3);
        byte[] px = new byte[64 * 64 * 4];
        rnd.nextBytes(px);
        int[] id = new int[2];
        GLES20.glGenTextures(2, id, 0);
        noiseTex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 64, 64, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(px));
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);

        // 圓點貼圖：半徑佔 7/8、邊緣一個多像素的柔邊；小圓點（波點、星星、微粒）用四個頂點就能畫，縮小時靠 mipmap
        final int n = 64;
        byte[] dot = new byte[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                float d = (float) Math.hypot(i + 0.5f - n / 2f, j + 0.5f - n / 2f);
                dot[j * n + i] = (byte) Math.round(255f * Math.max(0f, Math.min(1f, (28f - d) / 1.6f + 0.5f)));
            }
        }
        dotTex = id[1];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dotTex);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_ALPHA, n, n, 0, GLES20.GL_ALPHA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(dot));
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        if (vb == null) {
            vb = ByteBuffer.allocateDirect(MAXV * VSZ * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            ib = ByteBuffer.allocateDirect(MAXI * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            buildGrid(GX, GY, false);
            buildGrid(192, 108, true);
            FloatBuffer cv = wgVb;
            ShortBuffer ci = wgIb;
            int cn = wgIn;
            buildGrid(FGX, FGY, true);
            fgVb = wgVb;
            fgIb = wgIb;
            wgVb = cv;
            wgIb = ci;
            wgIn = cn;
        }
    }

    /** 上傳 TEXADD 用的貼圖（RGB，第一列是畫面上緣；線性取樣）。要在 GL 執行緒呼叫。 */
    void setAux(byte[] rgb, int w, int h) {
        if (auxTex == 0) {
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            auxTex = id[0];
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, auxTex);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, w, h, 0, GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgb));
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        if (KEEP) {
            auxData = rgb;
            auxW = w;
            auxH = h;
        }
    }

    /** 換色表（RGB，線性取樣）。要在 GL 執行緒呼叫。 */
    /**
     * 上傳 FIELD 用的純量場（每個點兩個位元組：高位、低位；第一列是畫面上緣）。留著最新的兩張，畫的時候依 [fieldMix] 混合。
     * [la]＝null 時只確保貼圖存在。解析度可以每次不同。要在 GL 執行緒呼叫。
     */
    void setField(byte[] la, int w, int h) {
        for (int k = 0; k < 2; k++) {
            if (fieldTex[k] != 0) continue;
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            fieldTex[k] = id[0];
            fieldW[k] = fieldH[k] = 0;
            fieldData(k, null, 8, 8);
        }
        if (la == null) return;
        fieldNew ^= 1;
        fieldData(fieldNew, la, w, h);
    }

    private void fieldData(int k, byte[] la, int w, int h) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fieldTex[k]);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        if (w != fieldW[k] || h != fieldH[k]) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, w, h, 0, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE,
                    ByteBuffer.wrap(la != null ? la : new byte[w * h * 2]));
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            fieldW[k] = w;
            fieldH[k] = h;
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(la));
        }
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
    }

    void setLut(byte[] rgb, int w, int h) {
        boolean fresh = lutTex == 0 || w != lutW || h != lutH;
        if (lutTex == 0) {
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            lutTex = id[0];
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        if (fresh) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, w, h, 0, GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgb));
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES20.GL_RGB, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgb));
        }
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        lutData = rgb;
        lutW = w;
        lutH = h;
    }

    private static float sstep(float a, float b, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
        return t * t * (3f - 2f * t);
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
        return style == MESH ? 0.36f : style == SPIRAL ? 0.22f : style == SIMPLEX || style == WATERCOLOR ? 0.5f : style == SAUCE || style == VORONOI ? 0.36f : style == METABALLS ? 0.28f : style == NEURO || style == ORBIT ? 0.14f : style == TRUCHET ? 0.26f : style == WARP ? 0.34f : style == WAVES ? 0.16f : 0.1f;
    }

    /**
     * 每格呼叫一次。[focusX]/[focusY]＝焦點位置（0～1，這裡用玻璃的中心）；[bounced]＝玻璃剛撞到邊界：
     * 背景脈動一下並換一個顏色，和琉璃簡潔模式的行為一樣。
     */
    void update(int style, float dt, float speed, float baseHue, float focusX, float focusY, boolean bounced) {
        this.style = style;
        this.dt = dt;
        this.bounced = bounced;
        at += dt * speed;
        if (bounced) {
            pulseRaw = 1f;
            hueShiftGoal += 47f;
        }
        // 脈動：緩起緩收（兩級低通，起點的斜率是 0）。原本 0.1 秒就衝到頂，樣式跟著「抽」一下
        pulseRaw = Math.max(0f, pulseRaw - dt / 1.3f);
        pulseMid += (pulseRaw - pulseMid) * (1f - (float) Math.exp(-dt / 0.22f));
        pulse += (pulseMid - pulse) * (1f - (float) Math.exp(-dt / 0.16f));
        // 慢半拍的焦點：大跨距移動（時鐘 ↔ 天氣）時，整片跟著焦點排的樣式用這個，才不會一下子甩過去
        if (Float.isNaN(sfx)) { sfx = sfm = focusX; sfy = sfn = focusY; }
        float ks = 1f - (float) Math.exp(-dt / 0.55f);
        sfm += (focusX - sfm) * ks; sfn += (focusY - sfn) * ks;
        sfx += (sfm - sfx) * ks; sfy += (sfn - sfy) * ks;
        ripple += pulse * dt * 2f;
        if (ripple > 7853.98f) ripple -= 7853.98f;   // 螺旋相位（ripple × 0.8）的一千圈
        hueShift += (hueShiftGoal - hueShift) * (1f - (float) Math.exp(-dt / 1.1f));
        if (hueShiftGoal > 360f && hueShift > 360f) {
            hueShiftGoal -= 360f;
            hueShift -= 360f;
        }
        hue = baseHue + hueShift;
        fx = focusX;
        fy = focusY;

        if (style == SPIRAL) {
            if (W > 0 && (par(0) != spTurns || par(1) != spWide)) buildSpiral();
            double ph = (at * 0.2 + ripple * 0.8) % TAU;
            spCos = (float) Math.cos(ph);
            spSin = (float) Math.sin(ph);
            toned(hslGl(0f, 0.85f, 0.09f), spBg);
            toned(hslGl(par(3), 0.75f, par(2)), spFg);
        } else if (style == MESH) {
            meshParams();
        } else if (style == WARP) {
            mgT[0] = (float) ((7.375 + at * 0.03125) % 64.0);
            mgT[1] = (float) ((7.375 + at * 0.03125) % TAU);
            mgT[2] = par(0);              // 不跟著脈動變：扭曲一變整張都在抽，而且那幾格只能用粗網格
            mgT[3] = par(1);
            final float half = Math.max(0.05f, par(2)) * 0.5f, spread = par(3);   // 色帶交界的半寬（m 的單位）
            System.arraycopy(hslGl(0f, 0.7f, 0.10f), 0, mgC, 0, 3);
            System.arraycopy(hslGl(0f, 0.95f, 0.70f), 0, mgC, 3, 3);
            System.arraycopy(hslGl(12f * spread, 0.85f, 0.32f), 0, mgC, 6, 3);
            System.arraycopy(hslGl(-10f * spread, 1f, 0.58f), 0, mgC, 9, 3);
            // 色表：四個顏色之間的分段與高光壓縮，逐像素查（頂點只內插平滑的 m，色帶邊緣才不會變成一格一格）
            final float[] o = rgb;
            for (int i = 0; i < 256; i++) {
                float m = i / 255f * 3.5f - 0.5f, a = sstep(0.5f - half, 0.5f + half, m), bb = sstep(1.5f - half, 1.5f + half, m), cc = sstep(2.5f - half, 2.5f + half, m);
                for (int c = 0; c < 3; c++) {
                    float f = mgC[c] + (mgC[3 + c] - mgC[c]) * a;
                    f += (mgC[6 + c] - f) * bb;
                    f += (mgC[9 + c] - f) * cc;
                    o[c] = f;
                }
                toned(o, o);
                for (int c = 0; c < 3; c++) warpLut[i * 3 + c] = (byte) Math.round(255f * Math.max(0f, Math.min(1f, o[c])));
            }
            // 顏色或扭曲的強度還在變：整張一起更新（粗網格）；都不變了才換成細網格分帶更新
            // 只有扭曲的強度在變（拉滑桿）才整張用粗網格重畫。顏色在變不算：細網格分帶畫在背後那一張，
            // 五條都畫完才換上來（見 GlassRenderer），色表一輪只換一次，所以畫面上不會有帶與帶顏色不同的接縫
            boolean same = mgT[2] == warpP2 && mgT[3] == warpP3;
            warpStable = same ? warpStable + 1 : 0;
            if (!warpBanded() || warpBand % BANDS == 0) setLut(warpLut, 256, 1);
            warpP2 = mgT[2];
            warpP3 = mgT[3];
        } else {
            vn = 0;
            in = 0;
            rn = 0;
            vigA = 0f;
            clear = false;
            if (style > YUSHAN) paper.build(style);
            else if (style == YUSHAN) yushan.build();
            else if (style >= WATERCOLOR) fluid.build(style);
            else if (style >= TRUCHET) lines.build(style);
            else if (style >= AURORA) gradient.build(style);
            else if (style >= GALAXY) particles.build(style);
            else vector.build(style);
            vb.position(0);
            vb.put(va, 0, vn * VSZ);
            ib.position(0);
            ib.put(ia, 0, in);
        }
    }

    /** 畫到目前綁定的目標（呼叫端設好 viewport 與 scissor）。[ySign]＝-1 時上下顛倒（畫進貼圖）。結束時混色關閉、屬性 0 與 1 開啟。 */
    void draw(float ySign) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex);
        if (style == MESH || style == WARP) {
            // 整個樣式在頂點著色器算（全精度），片段只內插、抖色
            boolean warp = style == WARP;
            GlassRenderer.Prog gp = warp ? warpProg : gradProg;
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDisableVertexAttribArray(1);
            GLES20.glUseProgram(gp.id);
            GLES20.glUniform1i(gp.u("uNoise"), 0);
            GLES20.glUniform3f(gp.u("uView"), W / 64f, H / 64f, ySign);
            GLES20.glUniform4fv(gp.u("uT"), 1, mgT, 0);
            if (warp) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bandTex);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glUniform1i(gp.u("uTex"), 1);
                GLES20.glUniform1i(gp.u("uM"), 2);
            } else {
                GLES20.glUniform2fv(gp.u("uP"), 5, mgP, 0);
                GLES20.glUniform3fv(gp.u("uC"), 5, mgC, 0);
            }
            if (warp && warpBanded()) {
                // 細網格：這一格只重畫一條橫帶，其餘沿用貼圖裡上一次畫的（色帶動得很慢，帶與帶之間差不到一個像素）
                int rows = FGY / BANDS, band = warpBand++ % BANDS;
                fgVb.position(0);
                GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, fgVb);
                fgIb.position(band * rows * FGX * 6);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, rows * FGX * 6, GLES20.GL_UNSIGNED_SHORT, fgIb);
                GLES20.glEnableVertexAttribArray(1);
                return;
            }
            FloatBuffer gv = warp ? wgVb : ggVb;
            ShortBuffer gi = warp ? wgIb : ggIb;
            gv.position(0);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, gv);
            gi.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, warp ? wgIn : ggIn, GLES20.GL_UNSIGNED_SHORT, gi);
            GLES20.glEnableVertexAttribArray(1);
            return;
        }
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        if (style == SPIRAL) {
            GLES20.glClearColor(spBg[0], spBg[1], spBg[2], 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glEnable(GLES20.GL_BLEND);
            use(colProg, ySign, spCos, -spSin, spSin, spCos, fx * W, fy * H, spFg[0], spFg[1], spFg[2], 1f);
            pointers(spVb, 6);
            spIb.position(0);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, spIn, GLES20.GL_UNSIGNED_SHORT, spIb);
            GLES20.glDisable(GLES20.GL_BLEND);
            return;
        }
        // 批次樣式
        if (clear) {
            GLES20.glClearColor(clearR, clearG, clearB, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        }
        pointers(vb, VSZ);
        vb.position(6);
        GLES20.glEnableVertexAttribArray(2);
        GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, VSZ * 4, vb);
        for (int i = 0; i < rn; i++) {
            int start = rStart[i], end = i + 1 < rn ? rStart[i + 1] : in, mode = rMode[i];
            if (end <= start) continue;
            GlassRenderer.Prog p = mode == BLEND || mode == MULTIPLY ? colProg : mode == SPRITE ? sprProg : mode == TEXADD ? texProg : mode == GRAIN ? grainProg : mode == RAMP ? rampProg : mode == FIELD ? fieldProg : ditherProg;
            if (mode == OPAQUE || mode == TEXADD || mode == GRAIN || mode == RAMP || mode == FIELD) GLES20.glDisable(GLES20.GL_BLEND);
            else GLES20.glEnable(GLES20.GL_BLEND);
            // 濾色：結果＝1 -（1 - 底）×（1 - 這一層），幾層光疊起來不會過曝
            if (mode == MULTIPLY) GLES20.glBlendFunc(GLES20.GL_DST_COLOR, GLES20.GL_ZERO);   // 相乘：顏料是濾光片
            else GLES20.glBlendFunc(GLES20.GL_ONE, mode == SCREEN ? GLES20.GL_ONE_MINUS_SRC_COLOR : GLES20.GL_ONE_MINUS_SRC_ALPHA);
            use(p, ySign, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f, 1f);
            if (mode == SPRITE) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dotTex);
                GLES20.glUniform1i(p.u("uTex"), 0);
            } else if (mode != BLEND && mode != MULTIPLY) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex);
                GLES20.glUniform1i(p.u("uNoise"), 0);
                if (mode == FIELD) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fieldTex[fieldNew ^ 1]);
                    GLES20.glUniform1i(p.u("uField"), 2);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fieldTex[fieldNew]);
                    GLES20.glUniform1i(p.u("uField2"), 3);
                    GLES20.glUniform1f(p.u("uMix"), Math.max(0f, Math.min(1f, fieldMix)));
                }
                if (mode == TEXADD || mode == RAMP || mode == FIELD) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mode == TEXADD ? auxTex : lutTex);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    GLES20.glUniform1i(p.u("uTex"), 1);
                }
                if (mode == TEXADD) {
                    GLES20.glUniform3f(p.u("uAdd"), auxTint[0], auxTint[1], auxTint[2]);
                }
            }
            // 一次不要送太多：PowerVR 的驅動（Realtek 的電視）一個呼叫超過幾萬個索引會在驅動裡當掉（特魯謝緞帶一批十萬個）
            for (int at = start; at < end; at += DRAW_MAX) {
                ib.position(at);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, Math.min(DRAW_MAX, end - at), GLES20.GL_UNSIGNED_SHORT, ib);
            }
        }
        GLES20.glDisableVertexAttribArray(2);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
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

    private static void pointers(FloatBuffer buf, int size) {
        buf.position(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, size * 4, buf);
        buf.position(2);
        GLES20.glVertexAttribPointer(1, 4, GLES20.GL_FLOAT, false, size * 4, buf);
    }

    // ---------------------------------------------------------------- 顏色

    static void hsl(float h, float s, float l, float[] out) {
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

    /** 向量樣式的取色：以主色為中心，飽和度跟著主色，背景永遠是暗、同色系。回傳共用的 [rgb]，要馬上用掉。 */
    float[] hslV(float dh, float s, float l) {
        if (pn == 0) {
            hsl(hue + dh, s * sat * 1.6f, l, rgb);
            return rgb;
        }
        hsl(pH[0] + hueShift + dh, s * pS[0] * 1.6f, l, rgb);
        for (int k = 1; k < pn; k++) {
            hsl(pH[k] + hueShift + dh, s * pS[k] * 1.6f, l, ptmp);
            float w = pM[k] * pM[k] * (3f - 2f * pM[k]);
            for (int c = 0; c < 3; c++) rgb[c] += (ptmp[c] - rgb[c]) * w;
        }
        return rgb;
    }

    // 主色的過場：焦點換到另一個 App 時，不是讓色相沿著色環轉過去（洋紅到綠會掃過紅橙黃，像閃一下彩虹），
    // 而是新舊兩組顏色直接混色。過場還沒完又換目標就再疊一層，最多四層。
    private final float[] pH = new float[4], pS = new float[4], pM = new float[4], ptmp = new float[3];
    private int pn;

    /** 每格呼叫：主色的目標（色相、飽和度）與這一格的秒數。 */
    void palette(float h, float s, float dt) {
        if (pn == 0) {
            pH[0] = h; pS[0] = s; pM[0] = 1f;
            pn = 1;
        } else {
            float dh = Math.abs(((h - pH[pn - 1]) % 360f + 540f) % 360f - 180f);
            if (dh > 0.5f || Math.abs(s - pS[pn - 1]) > 0.004f) {
                if (pn > 1 && pM[pn - 1] < 0.04f) {
                    // 上一個目標才剛開始：直接換掉（連按方向鍵快速經過好幾個 App 時不會疊一堆）
                    pH[pn - 1] = h; pS[pn - 1] = s;
                } else {
                    if (pn == 4) {
                        for (int k = 1; k < 4; k++) { pH[k - 1] = pH[k]; pS[k - 1] = pS[k]; pM[k - 1] = pM[k]; }
                        pn = 3;
                    }
                    pH[pn] = h; pS[pn] = s; pM[pn] = 0f;
                    pn++;
                }
            }
        }
        int done = 0;
        for (int k = 1; k < pn; k++) {
            pM[k] = Math.min(1f, pM[k] + dt / 0.9f);
            if (pM[k] >= 1f) done = k;
        }
        if (done > 0) {
            for (int k = done; k < pn; k++) { pH[k - done] = pH[k]; pS[k - done] = pS[k]; pM[k - done] = pM[k]; }
            pn -= done;
        }
    }

    /** 漸層樣式的取色：飽和度只部分跟著主色（灰階的主色也還有顏色）。 */
    float[] hslGl(float dh, float s, float l) {
        if (pn == 0) {
            hsl(hue + dh, s * (0.45f + 0.9f * sat), l, rgb);
            return rgb;
        }
        hsl(pH[0] + hueShift + dh, s * (0.45f + 0.9f * pS[0]), l, rgb);
        for (int k = 1; k < pn; k++) {
            hsl(pH[k] + hueShift + dh, s * (0.45f + 0.9f * pS[k]), l, ptmp);
            float w = pM[k] * pM[k] * (3f - 2f * pM[k]);
            for (int c = 0; c < 3; c++) rgb[c] += (ptmp[c] - rgb[c]) * w;
        }
        return rgb;
    }

    /** 高光壓縮：亮度超過 0.55 的部分壓扁，背景不搶上面的東西。 */
    static void toned(float[] c, float[] out) {
        float tl = 0.299f * c[0] + 0.587f * c[1] + 0.114f * c[2];
        float s = tl > 0.55f ? (0.55f + (tl - 0.55f) * 0.45f) / tl : 1f;
        out[0] = c[0] * s;
        out[1] = c[1] * s;
        out[2] = c[2] * s;
    }

    /** 設定目前顏色 A（預乘）。[add]＝加色混合（alpha 寫 0）。 */
    void colA(float dh, float s, float l, float a, boolean add) {
        set(ca, hslV(dh, s, l), a, add);
    }

    void colB(float dh, float s, float l, float a, boolean add) {
        set(cb, hslV(dh, s, l), a, add);
    }

    static void set(float[] out, float[] c, float a, boolean add) {
        out[0] = c[0] * a;
        out[1] = c[1] * a;
        out[2] = c[2] * a;
        out[3] = add ? 0f : a;
    }

    // ---------------------------------------------------------------- 批次

    /** 接下來的三角形用這種畫法。 */
    void mode(int m) {
        if (rn > 0 && rMode[rn - 1] == m) return;
        if (rn > 0 && rStart[rn - 1] == in) {
            rMode[rn - 1] = m;
            return;
        }
        rStart[rn] = in;
        rMode[rn++] = m;
    }

    /** 整個畫面先清成這個顏色（比畫一個全螢幕四邊形便宜）。 */
    void clear(float[] c) {
        clear = true;
        clearR = c[0];
        clearG = c[1];
        clearB = c[2];
    }

    void vignette(float a) {
        vigA = a;
    }

    boolean room(int verts, int indices) {
        return vn + verts <= MAXV && in + indices <= MAXI;
    }

    int vert(float x, float y, float r, float g, float b, float a) {
        int o = vn * VSZ;
        if (vigA > 0f) {
            float m = keep(x, y);
            r *= m; g *= m; b *= m;
        }
        va[o] = x; va[o + 1] = y; va[o + 2] = r; va[o + 3] = g; va[o + 4] = b; va[o + 5] = a;
        return vn++;
    }

    /** 用目前顏色 A，整個乘上 [m]（反鋸齒邊條用 0）。 */
    int va(float x, float y, float m) {
        return vert(x, y, ca[0] * m, ca[1] * m, ca[2] * m, ca[3] * m);
    }

    /** A 與 B 之間內插（t＝0 是 A），再乘上 [m]。 */
    int vab(float x, float y, float t, float m) {
        float u = (1f - t) * m;
        t *= m;
        return vert(x, y, ca[0] * u + cb[0] * t, ca[1] * u + cb[1] * t, ca[2] * u + cb[2] * t, ca[3] * u + cb[3] * t);
    }

    void tri(int a, int b, int c) {
        ia[in++] = (short) a; ia[in++] = (short) b; ia[in++] = (short) c;
    }

    void quad(int a, int b, int c, int d) {
        ia[in++] = (short) a; ia[in++] = (short) b; ia[in++] = (short) c;
        ia[in++] = (short) a; ia[in++] = (short) c; ia[in++] = (short) d;
    }

    /** 暗角留下的亮度：中心 1，往外降到 1 - vigA。把係數乘進頂點顏色就等於最後整面蓋一層暗角，少畫一層全螢幕。 */
    float keep(float x, float y) {
        float dx = x - W * 0.5f, dy = y - H * 0.48f;
        float d = (float) Math.sqrt(dx * dx + dy * dy) / (LW * 0.75f * k);
        return 1f - vigA * Math.max(0f, Math.min(1f, (d - 0.22f) / 0.78f));
    }

    /**
     * 底層（不透明、抖色）：線性漸層 ＋ 焦點光暈 ＋ 暗角，合成一層。漸層從左上角往 ([gx],[gy])（邏輯座標）由 [c0] 變到 [c1]；
     * 光暈半徑 [glowR]（邏輯單位）、中心透明度 [glowA]。之後畫的東西也都會乘上同一個暗角。
     * 回傳第一個頂點的編號（格子是 [nx]+1 欄），樣式可以再把自己的大面積光暈加進去。
     */
    int base(float[] c0, float[] c1, float gx, float gy, float glowR, float glowA, float vig, int nx, int ny) {
        mode(OPAQUE);
        vigA = vig;
        float gl = (gx * gx + gy * gy) * k;
        float[] g = hslV(0f, 0.9f, 0.5f);
        float gr = g[0], gg = g[1], gb = g[2];
        float glowX = fx * W, glowY = fy * H, rr = glowR * k;
        int first = vn;
        for (int j = 0; j <= ny; j++) {
            for (int i = 0; i <= nx; i++) {
                float x = W * i / (float) nx, y = H * j / (float) ny;
                float t = Math.max(0f, Math.min(1f, (x * gx + y * gy) / gl));
                float r = c0[0] + (c1[0] - c0[0]) * t, gn = c0[1] + (c1[1] - c0[1]) * t, b = c0[2] + (c1[2] - c0[2]) * t;
                if (glowA > 0f) {
                    float dx = x - glowX, dy = y - glowY, d2 = dx * dx + dy * dy;
                    if (d2 < rr * rr) {
                        float a = glowA * (1f - (float) Math.sqrt(d2) / rr);
                        r += (gr - r) * a; gn += (gg - gn) * a; b += (gb - b) * a;
                    }
                }
                vert(x, y, r, gn, b, 1f);
            }
        }
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int a = first + j * (nx + 1) + i;
                quad(a, a + 1, a + nx + 2, a + nx + 1);
            }
        }
        return first;
    }

    /**
     * 一個圓：圓心加三圈，[ring] 放四組預乘的 rgba（圓心、第一圈、第二圈、外緣），[f1]/[f2]＝內兩圈的半徑比例。
     * 顏色在圈與圈之間線性內插，等於一個四個色標的放射漸層。
     */
    void disc(float cx, float cy, float r, int seg, float f1, float f2) {
        if (cx + r < 0f || cx - r > W || cy + r < 0f || cy - r > H) return;
        if (!room(1 + seg * 3, seg * 15)) return;
        final float[] c = ring;
        int c0 = vert(cx, cy, c[0], c[1], c[2], c[3]);
        float r1 = r * f1, r2 = r * f2;
        for (int i = 0; i < seg; i++) {
            int t = i * CIRC / seg;
            float ux = COS[t], uy = SIN[t];
            vert(cx + ux * r1, cy + uy * r1, c[4], c[5], c[6], c[7]);
            vert(cx + ux * r2, cy + uy * r2, c[8], c[9], c[10], c[11]);
            vert(cx + ux * r, cy + uy * r, c[12], c[13], c[14], c[15]);
        }
        for (int i = 0; i < seg; i++) {
            int a = c0 + 1 + i * 3, b = c0 + 1 + ((i + 1) % seg) * 3;
            tri(c0, a, b);
            tri(a, a + 1, b + 1); tri(a, b + 1, b);
            tri(a + 1, a + 2, b + 2); tri(a + 1, b + 2, b + 1);
        }
    }

    void ringColor(int i, float[] c, float a, boolean additive) {
        ring[i * 4] = c[0] * a;
        ring[i * 4 + 1] = c[1] * a;
        ring[i * 4 + 2] = c[2] * a;
        ring[i * 4 + 3] = additive ? 0f : a;
    }

    /** 一個小圓點（SPRITE 模式）：四個頂點貼圓點貼圖，顏色用目前顏色 A。半徑 [r] 像素。 */
    void dot(float cx, float cy, float r) {
        if (!room(4, 6)) return;
        float h = Math.max(r, 0.6f) * (32f / 28f);
        float m = r < 0.6f ? r / 0.6f : 1f;      // 比一個像素還小的點：維持大小，改成變淡
        int a = va(cx - h, cy - h, m), o = a * VSZ;
        va[o + 6] = 0f; va[o + 7] = 0f;
        va(cx + h, cy - h, m);
        va[o + VSZ + 6] = 1f; va[o + VSZ + 7] = 0f;
        va(cx + h, cy + h, m);
        va[o + 2 * VSZ + 6] = 1f; va[o + 2 * VSZ + 7] = 1f;
        va(cx - h, cy + h, m);
        va[o + 3 * VSZ + 6] = 0f; va[o + 3 * VSZ + 7] = 1f;
        quad(a, a + 1, a + 2, a + 3);
    }

    /**
     * 一段直線（寬 [w] 像素，兩側各加半個像素的反鋸齒邊）：起點用顏色 A × [m0]、終點用顏色 B × [m1]。
     * 細於一個像素的線維持一個像素寬、改成變淡。
     */
    void seg(float x0, float y0, float x1, float y1, float w, float m0, float m1) {
        float dx = x1 - x0, dy = y1 - y0, len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-4f || !room(8, 18)) return;
        if (w < 1f) { m0 *= w; m1 *= w; w = 1f; }
        float nx = -dy / len, ny = dx / len, hi = (w - 1f) * 0.5f, ho = hi + 1f;
        int a = va(x0 + nx * ho, y0 + ny * ho, 0f);
        va(x0 + nx * hi, y0 + ny * hi, m0);
        va(x0 - nx * hi, y0 - ny * hi, m0);
        va(x0 - nx * ho, y0 - ny * ho, 0f);
        vab(x1 + nx * ho, y1 + ny * ho, 1f, 0f);
        vab(x1 + nx * hi, y1 + ny * hi, 1f, m1);
        vab(x1 - nx * hi, y1 - ny * hi, 1f, m1);
        vab(x1 - nx * ho, y1 - ny * ho, 1f, 0f);
        for (int e = 0; e < 3; e++) quad(a + e, a + e + 1, a + e + 5, a + e + 4);
    }

    // ---------------------------------------------------------------- 螺旋

    /**
     * 螺旋條紋：中心線 r＝u·t／2π，條紋是中心線內外各 ¼ 圈圍成的帶。外緣從 t＝-π／2 的中心開始、
     * 內緣在 t＝π／2 回到中心，兩條邊在中心接成一條平滑的 S 形。兩條邊各加一個像素寬的反鋸齒邊條。
     * 半徑涵蓋螢幕對角線（焦點在哪裡都夠），每一段的弦高誤差不到 0.1 像素。
     */
    private void buildSpiral() {
        // 「圈數」與「條紋粗細」（條紋在中心線內外各佔幾圈，預設 ¼）；螺旋不是目前的樣式時也可能被叫到，直接讀它的參數
        spTurns = pv[SPIRAL][0];
        spWide = pv[SPIRAL][1];
        final float turns = Math.max(2f, Math.min(12f, spTurns)), wide = Math.max(0.05f, Math.min(0.45f, spWide));
        final double t0 = -TAU * wide;
        float u = H / turns, q = u / (float) TAU;
        double rMax = Math.hypot(W, H), sEnd = TAU * (rMax / u + wide);
        int n = 0;
        for (double t = t0; ; ) {
            n++;
            if (t >= sEnd) break;
            t = Math.min(sEnd, t + step(u * (double) wide + q * t));
        }
        float[] v = new float[n * 4 * 6];
        short[] idx = new short[(n - 1) * 18];
        int o = 0, ic = 0, i = 0;
        for (double t = t0; ; i++) {
            float cx = (float) Math.cos(-t), cy = (float) Math.sin(-t);
            float ro = u * wide + q * (float) t, ri = q * (float) t - u * wide;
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
            t = Math.min(sEnd, t + step(u * (double) wide + q * t));
        }
        // 拉滑桿時會連續重建：緩衝區夠大就沿用
        if (spVb == null || spVb.capacity() < v.length) spVb = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        spVb.clear();
        spVb.put(v).position(0);
        if (spIb == null || spIb.capacity() < ic) spIb = ByteBuffer.allocateDirect(ic * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        spIb.clear();
        spIb.put(idx, 0, ic).position(0);
        spIn = ic;
    }

    private static double step(double r) {
        return Math.max(0.012, Math.min(0.12, Math.sqrt(0.8 / Math.max(r, 1.0))));
    }

    private static int sv(float[] v, int o, float x, float y, float a) {
        v[o] = x; v[o + 1] = y; v[o + 2] = a; v[o + 3] = a; v[o + 4] = a; v[o + 5] = a;
        return o + 6;
    }

    // ---------------------------------------------------------------- 網格漸層

    private void buildGrid(final int GX, final int GY, boolean forWarp) {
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
        FloatBuffer fb = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(v).position(0);
        ShortBuffer sb = ByteBuffer.allocateDirect(ic * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        sb.put(idx).position(0);
        if (forWarp) {
            wgVb = fb;
            wgIb = sb;
            wgIn = ic;
        } else {
            ggVb = fb;
            ggIb = sb;
            ggIn = ic;
        }
    }

    /** 相位全部在這裡用雙精度算好、各自取模後才交給著色器：不會因為精度一頓一頓，也不會跳。 */
    private double phase(double kk) {
        return (0.5 * 41.5 * kk + at * 0.15 * kk) % TAU;
    }

    private void meshParams() {
        mgT[0] = (float) phase(1.0);
        mgT[1] = (float) phase(0.2);
        final float spread = par(2), pull = par(3);
        mgT[2] = par(0);
        mgT[3] = par(1);
        for (int i = 0; i < 5; i++) {
            double a = i * 0.37, b = 0.6 + ((i / 3.0) % 1.0) * 0.9, c = 0.8 + (((i + 1) / 4.0) % 1.0);
            mgP[i * 2] = (float) (0.5 + 0.5 * Math.sin(phase(b) + a));
            mgP[i * 2 + 1] = (float) (0.5 + 0.5 * Math.cos(phase(c) + a * 1.5));
        }
        // 主色那一團被焦點輕輕吸過去
        mgP[0] += (sfx - mgP[0]) * pull;
        mgP[1] += (sfy - mgP[1]) * pull;
        // 調色盤：主色、深色、鄰近色、淡色、深的互補色
        System.arraycopy(hslGl(0f, 0.85f, 0.52f + 0.04f * pulse), 0, mgC, 0, 3);
        System.arraycopy(hslGl(25f * spread, 0.7f, 0.13f), 0, mgC, 3, 3);
        System.arraycopy(hslGl(-45f * spread, 0.8f, 0.46f), 0, mgC, 6, 3);
        System.arraycopy(hslGl(15f * spread, 0.55f, 0.74f), 0, mgC, 9, 3);
        System.arraycopy(hslGl(200f * spread, 0.45f, 0.16f), 0, mgC, 12, 3);
    }
}
