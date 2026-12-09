package com.snellglass.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashMap;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 整個畫面只有這一個 GL 圖層。每格的順序：
 * 背景畫進一張全解析度貼圖 →（有霧面玻璃時）各組玻璃附近縮成 1/4 做模糊 → 背景貼到螢幕 → 介面（Launcher）由下往上畫玻璃與貼圖。
 * 折射與打光在 CPU 算（GlassMesh），片段著色器只貼圖。座標是「由上往下」的螢幕像素；玻璃的長度參數以 720p 為基準再乘上 dpr。
 */
final class GlassRenderer implements GLSurfaceView.Renderer {
    private static final String TAG = "SnellGlass";
    private static final float TONE_TO_DARK = 0.42f, TONE_TO_LIGHT = 0.52f;
    private static final int DYN = 11;      // 每個頂點的動態資料：pos3 + 四組 uv

    static final class Prog {
        int id;
        final HashMap<String, Integer> locs = new HashMap<>();

        int u(String name) {
            Integer l = locs.get(name);
            if (l == null) {
                l = GLES20.glGetUniformLocation(id, name);
                locs.put(name, l);
            }
            return l;
        }
    }

    private static final class Target {
        int fbo, tex, w, h;
    }

    /** 一張貼圖。GL 環境重建後舊的編號全部失效，用 [epoch] 分辨。 */
    static final class Tex {
        int id, w, h, epoch;
    }

    /** 一片玻璃：形狀與樣式組決定網格（有變才重建），位置與縮放每格可以動。 */
    static final class Glass {
        final GlassMesh mesh;
        final int group, maxV;
        float w, h;                         // 像素
        final float[] r = new float[4];     // 四個圓角（像素）：左上、右上、右下、左下
        float cx, cy, scale = 1f, alpha = 1f, haze;
        boolean visible;

        private float[] dyn;
        private FloatBuffer dynBuf, statBuf;
        private ShortBuffer idxBuf;
        private float lcx = Float.NaN, lcy, lscale, ldisp;
        private int epoch = -1;
        private float bx0, by0, bx1, by1, blurCx = Float.NaN, blurCy, blurSigma, blurX0, blurX1, blurY0, blurY1;
        private int blurSeen = -9;
        private int blurEpoch = -1;
        private final int[] vbo = new int[3];   // 動態（位置與貼圖座標）、靜態（打光）、索引
        private int vboEpoch = -1;

        Glass(int group, int maxV) {
            this.group = group;
            this.maxV = maxV;
            mesh = new GlassMesh(maxV);
        }

        void radius(float all) {
            r[0] = r[1] = r[2] = r[3] = all;
        }
    }

    private final Context ctx;
    final Conf conf;
    Launcher ui;

    private Prog texGrainProg, texBoxProg, shadeProg;
    /** drawWall 這一次是縮成 1/4：用四點取樣，把 4×4 個來源像素都平均進去（單點會漏掉細線、斜線變階梯） */
    private boolean wallBox;
    // 背景模糊：背景那張圖縮成 1/4、1/8 或 1/16 再做兩趟高斯，之後整個畫面（含玻璃）都從這張小圖取樣
    private Target d4, d8, d16, bbTmp, bb;
    private int bbLevel = -1, bbEpoch = -1;
    // 細緻噪點：一張 256×256 的雜訊貼圖平鋪，在背景貼到螢幕的同一趟加上去
    private int grainTex, grainLevel = -1, grainEpoch = -1;
    private boolean wallGrain;
    private Prog texMixProg, texProg, meshProg, meshFrostProg, innerProg, innerFrostProg, innerMixProg, innerFastProg, blurProg, sprProg, frostProg;
    private static final float[] IDENT = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
    private final float[] colorOff = new float[3];
    /** 介面每格填：一塊完全不透明的矩形（像素，x y w h；w ≤ 0 表示沒有），背景不必貼到那裡。 */
    final float[] opaque = new float[4];
    private final float[] blurW = new float[4], blurO = new float[3];
    private int frameNo;
    private FloatBuffer quad, wallPos, wallUv;
    private final float[] wallPosA = new float[12], wallUvA = new float[8];
    private final float[] colorM = new float[9];
    private int wallTex;
    private Tex white;
    private Target q1, scene;
    // 換背景樣式時的交叉淡化：舊樣式的最後一格留在 sceneOld（凍結），淡出在新樣式上面
    private Target sceneOld, sceneBack;
    private int backBands;
    private int lastBg = -1;
    private float xf;
    private boolean captureWall;
    private float bgDt;
    private boolean skipBg;
    /** 背景貼到螢幕時的亮度（面板後面的壓暗、簡潔模式的微光都併在這一趟，不另外蓋一層半透明的黑）。 */
    float bgGain = 1f;
    /** 每組玻璃的亮度倍率（1 不變）：併進調色矩陣。 */
    final float[] groupGain = {1f, 1f, 1f, 1f, 1f, 1f};
    private float wallGain = 1f;
    int bgDiv = 1;
    /** 除錯：背景不降頻（模擬器的顯示層在降頻那條路上會整片變黑）。 */
    volatile boolean dbgNoDiv;
    private int late;
    private int bgPhase, bigFrames;
    private boolean slowBig, slowFx, bigNow;
    private int extraDiv, extraStyle = -1, goodSecs;
    private int lowSecs;
    private int sceneStyle = -1, sceneEpoch = -1;
    private final Target[] qb = new Target[Conf.GROUPS];
    final Backdrop backdrop = new Backdrop();
    private int bgStyle;
    int epoch;

    // 海報牆的投影：uv = (nx·(td,1), ny·(td,1)) / (wc·(td,1))
    private final float[] nx = new float[3], ny = new float[3], wc = new float[3];

    int W, H;
    /** 介面用的 16:9 區域（置中）：寬高與左上角的位移。背景鋪滿整個畫面，介面傳進來的座標一律以這塊區域的左上角為原點。 */
    int UW, UH, OX, OY;
    float dpr = 1f;
    int fps;
    float frameMs;

    private long lastNs, fpsNs, cpuNs, drawNs, clockMs;
    private int frames;
    private final float[] toneMix = new float[Conf.GROUPS];
    private final boolean[] toneDark = new boolean[Conf.GROUPS], toneInit = new boolean[Conf.GROUPS];
    private float scrollU, scrollV;
    private int bound;      // 目前頂點屬性設成哪一種：0 未定、1 貼圖、2 玻璃

    GlassRenderer(Context ctx, Conf conf) {
        this.ctx = ctx.getApplicationContext();
        this.conf = conf;
    }

    // ---------------------------------------------------------------- setup

    // 冷啟動：編譯著色器、建貼圖要一兩秒，這段時間畫面全黑，看起來像電視關了。
    // 所以圖層一建好只做最少的事，先畫一格「載入中」送出去，下一格才做真正的初始化。
    /** 右下角那行字（MainActivity 設好）。 */
    volatile String bootText = "";
    private boolean booting;
    private int bootFrames, bootProg, bootTex, bootW, bootH;

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        booting = true;
        bootFrames = 0;
        try {
            int vs = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER), fs = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER);
            GLES20.glShaderSource(vs, "attribute vec2 aPos;attribute vec2 aUv;varying vec2 vUv;void main(){vUv=aUv;gl_Position=vec4(aPos,0.0,1.0);}");
            GLES20.glShaderSource(fs, "precision mediump float;varying vec2 vUv;uniform sampler2D uTex;void main(){gl_FragColor=texture2D(uTex,vUv);}");
            GLES20.glCompileShader(vs);
            GLES20.glCompileShader(fs);
            bootProg = GLES20.glCreateProgram();
            GLES20.glAttachShader(bootProg, vs);
            GLES20.glAttachShader(bootProg, fs);
            GLES20.glBindAttribLocation(bootProg, 0, "aPos");
            GLES20.glBindAttribLocation(bootProg, 1, "aUv");
            GLES20.glLinkProgram(bootProg);
            GLES20.glDeleteShader(vs);
            GLES20.glDeleteShader(fs);
            bootTex = 0;
        } catch (Throwable e) {
            bootProg = 0;
        }
    }

    /** 黑底＋右下角一行小字。 */
    private void bootFrame() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, W, H);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (bootProg == 0 || W <= 0 || H <= 0 || bootText.isEmpty()) return;
        try {
            if (bootTex == 0) {
                android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                pt.setTextSize(H / 54f);
                pt.setColor(0xB3FFFFFF);
                android.graphics.Paint.FontMetrics fm = pt.getFontMetrics();
                bootW = (int) Math.ceil(pt.measureText(bootText)) + 2;
                bootH = (int) Math.ceil(fm.descent - fm.ascent) + 2;
                android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(bootW, bootH, android.graphics.Bitmap.Config.ARGB_8888);
                new android.graphics.Canvas(bm).drawText(bootText, 1f, 1f - fm.ascent, pt);
                int[] id = new int[1];
                GLES20.glGenTextures(1, id, 0);
                bootTex = id[0];
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bootTex);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bm, 0);
                bm.recycle();
            }
            float x1 = 1f - 2f * (W / 40f) / W, x0 = x1 - 2f * bootW / W, y0 = -1f + 2f * (H / 30f) / H, y1 = y0 + 2f * bootH / H;
            float[] v = {x0, y0, 0f, 1f, x1, y0, 1f, 1f, x0, y1, 0f, 0f, x1, y1, 1f, 0f};
            java.nio.FloatBuffer fb = java.nio.ByteBuffer.allocateDirect(64).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(v);
            GLES20.glUseProgram(bootProg);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bootTex);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(bootProg, "uTex"), 0);
            fb.position(0);
            GLES20.glEnableVertexAttribArray(0);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 16, fb);
            fb.position(2);
            GLES20.glEnableVertexAttribArray(1);
            GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 16, fb);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(0);
            GLES20.glDisableVertexAttribArray(1);
        } catch (Throwable ignored) {
        }
    }

    private void bootDone() {
        booting = false;
        if (bootTex != 0) GLES20.glDeleteTextures(1, new int[]{bootTex}, 0);
        if (bootProg != 0) GLES20.glDeleteProgram(bootProg);
        bootTex = bootProg = 0;
        GLES20.glDisable(GLES20.GL_BLEND);
        setup();
        resize(W, H);
    }

    private void setup() {
        epoch++;
        gpu = GLES20.glGetString(GLES20.GL_RENDERER);
        String quadVert = asset("quad.vert");
        String meshVert = asset("mesh.vert"), meshFrag = asset("mesh.frag");
        String[] meshAttrs = {"aPos", "aUvR", "aUvG", "aUvB", "aUvS", "aOv", "aFc"};
        texProg = program(asset("tex.vert"), asset("tex.frag"), "aPos", "aUv");
        texMixProg = program(asset("tex.vert"), "#define MIX\n" + asset("tex.frag"), "aPos", "aUv");
        texGrainProg = program("#define GRAIN\n" + asset("tex.vert"), "#define GRAIN\n" + asset("tex.frag"), "aPos", "aUv");
        texBoxProg = program("#define BOX\n" + asset("tex.vert"), "#define BOX\n" + asset("tex.frag"), "aPos", "aUv");
        shadeProg = program(asset("shade.vert"), asset("shade.frag"), "aPos", "aA");
        meshProg = program(meshVert, meshFrag, meshAttrs);
        meshFrostProg = program(meshVert, "#define FROST\n" + meshFrag, meshAttrs);
        innerProg = program(meshVert, "#define INNER\n" + meshFrag, meshAttrs);
        innerFrostProg = program(meshVert, "#define INNER\n#define FROST\n" + meshFrag, meshAttrs);
        innerMixProg = program(meshVert, "#define INNER\n#define FROST\n#define MIX\n" + meshFrag, meshAttrs);
        innerFastProg = program(meshVert, "#define INNER\n#define FROST\n#define FAST\n" + meshFrag, meshAttrs);
        blurProg = program(asset("blur.vert"), asset("blur.frag"), "aPos");
        // 高斯權重 exp(-x²/18)，x＝-6…6；相鄰兩點合成一次線性取樣
        {
            float[] w = new float[7];
            float sum = 0f;
            for (int i = 0; i <= 6; i++) {
                w[i] = (float) Math.exp(-i * i * 0.0555556);
                sum += i == 0 ? w[i] : 2f * w[i];
            }
            blurW[0] = w[0] / sum;
            for (int k = 0; k < 3; k++) {
                float a = w[1 + k * 2], b = w[2 + k * 2];
                blurW[1 + k] = (a + b) / sum;
                blurO[k] = ((1 + k * 2) * a + (2 + k * 2) * b) / (a + b);
            }
        }
        sprProg = program(quadVert, asset("spr.frag"), "aPos");
        frostProg = program(asset("frostp.vert"), asset("frostp.frag"), "aPos");

        quad = floats(8);
        quad.put(new float[]{0, 0, 1, 0, 0, 1, 1, 1}).position(0);
        wallPos = floats(12);
        wallUv = floats(8);

        int[] max = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0);
        wallSize = max[0] >= 2048 ? 2048 : 1024;
        wallHue = ui.tHue;
        wallSat = ui.tSat;
        wallShownHue = wallHue;
        wallShownSat = wallSat;
        wallJob = null;
        wallOldTex = 0;
        wallFade = 0f;
        Bitmap wall = WallBitmap.make(wallSize, wallHue, wallSat);
        wallTex = texture(wall, true);
        wall.recycle();
        Bitmap one = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        one.eraseColor(0xFFFFFFFF);
        white = tex(one);
        one.recycle();

        q1 = scene = null;
        d4 = d8 = d16 = bbTmp = bb = null;
        sceneOld = null;
        sceneBack = null;
        xf = 0f;
        for (int i = 0; i < qb.length; i++) qb[i] = null;
        backdrop.init(this);
        lastNs = 0;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_DITHER);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        W = width;
        H = height;
        if (!booting) resize(width, height);
    }

    private void resize(int width, int height) {
        W = width;
        H = height;
        if (W * 9 >= H * 16) { UH = H; UW = Math.round(H * 16f / 9f); } else { UW = W; UH = Math.round(W * 9f / 16f); }
        OX = (W - UW) / 2;
        OY = (H - UH) / 2;
        dpr = UH / 720f;
        int qw = Math.max(1, W / 4), qh = Math.max(1, H / 4);
        q1 = target(q1, qw, qh);
        for (int i = 0; i < qb.length; i++) qb[i] = target(qb[i], qw, qh);
        scene = target(scene, W, H);
        sceneStyle = -1;
        backdrop.resize(W, H);
        ui.resize(UW, UH);
    }

    // ---------------------------------------------------------------- frame

    @Override
    public void onDrawFrame(GL10 unused) {
        if (booting) {
            if (bootFrames++ < 2) {          // 畫兩格（前後兩個緩衝區都有字）再開始初始化
                bootFrame();
                return;
            }
            bootDone();
        }
        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0.016f : Math.min((now - lastNs) / 1e9f, 0.1f);
        if (traceI < traceN) dt = 1f / 60f;          // 逐格截圖時每格固定走 1/60 秒（截圖本身很慢）
        if (lastNs != 0 && now - lastNs > 25_000_000L) late++;       // 掉格（超過一格半）：每秒的紀錄裡印出來
        lastNs = now;
        frames++;
        if (now - fpsNs > 1_000_000_000L) {
            if (fpsNs != 0) {
                fps = Math.round(frames * 1e9f / (now - fpsNs));
                // 噪點在貼背景那一趟多一次取樣；背景本身就重的樣式會因此跟不上 60 格。連續兩秒跟不上就把背景降到隔格重畫
                // （介面照樣每格畫，跟抽屜開著時同一條規則），關掉噪點或換樣式再恢復
                // 同一條規則不只管噪點：任何原因（資訊列、背景本身太重）讓主畫面連續兩秒跟不上，背景就再降一級（最多多降兩級）；
                // 連續二十秒都是滿格再升回一級。介面與玻璃永遠每格畫
                if (extraStyle != bgStyle) {
                    extraStyle = bgStyle;
                    extraDiv = 0;
                    lowSecs = goodSecs = 0;
                }
                // 抽屜、面板、全頁開著的那幾秒不算（那種情況另有 slowBig 管）：不然開過一次面板，回到主畫面後背景還要慢兩分鐘，
                // 焦點一動光斑就一格一格的
                if (bigNow) {
                    lowSecs = 0;
                } else if (frameNo > 300 && bgStyle != Backdrop.WALL && fps < 58) {
                    goodSecs = 0;
                    if (++lowSecs >= 2 && extraDiv < 2) {
                        extraDiv++;
                        lowSecs = 0;
                    }
                } else {
                    lowSecs = 0;
                    if (fps >= 60 && extraDiv > 0 && ++goodSecs >= 20) {
                        extraDiv--;
                        goodSecs = 0;
                    }
                }
                frameMs = (cpuNs + drawNs) / Math.max(1, frames) / 1e6f;
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "fps=" + fps + " cpuMs=" + (cpuNs / Math.max(1, frames) / 1e6f) + " drawMs="
                            + (drawNs / Math.max(1, frames) / 1e6f) + " bg=" + bgStyle + " div=" + bgDiv + " late=" + late);
                    late = 0;
                }
            }
            cpuNs = drawNs = 0;
            fpsNs = now;
            frames = 0;
        }
        long ms = System.currentTimeMillis();
        if (ms - clockMs > 1000) {
            clockMs = ms;
            java.util.Calendar c = java.util.Calendar.getInstance();
            backdrop.clockMin = c.get(java.util.Calendar.HOUR_OF_DAY) * 60f + c.get(java.util.Calendar.MINUTE) + c.get(java.util.Calendar.SECOND) / 60f;
            if (conf.timeFixed >= 0) backdrop.clockMin = conf.timeFixed;
        }

        ui.update(dt);
        frameNo++;
        fadeN = 0;

        // 海報牆的流動與投影係數：旋轉 10°、輕微透視（右上遠、左下近），一個螢幕高對應 0.52 張貼圖
        float ws = conf.flow;
        scrollU += 0.0055f * ws * dt;
        scrollV += 0.0095f * ws * dt;
        scrollU -= Math.floor(scrollU);
        scrollV -= Math.floor(scrollV);
        bgStyle = conf.bg;
        final boolean wallStyle = bgStyle == Backdrop.WALL;
        final int blurLv = conf.bgBlur;
        // 海報牆平常直接從那張大貼圖取樣；開了背景模糊就跟其他樣式一樣先畫進 scene
        if (wallStyle) wallColor(dt);
        else if (!wallBusy) wallBufs = null;
        // 換色淡化途中也走 scene：新舊兩張先在 scene 裡混好，玻璃取樣到的才會跟背景一起漸變
        final boolean wallBg = wallStyle && blurLv == 0 && wallFade <= 0f;
        if (bgStyle != lastBg) {
            xf = 0f;
            captureWall = false;
            if (lastBg >= 0 && scene != null && sceneStyle == lastBg && sceneEpoch == epoch) {
                // 舊樣式的畫面還在 scene 裡 → 任何樣式：兩張貼圖對調，舊的那張原封不動留著
                sceneOld = target(sceneOld, W, H);
                Target t = scene; scene = sceneOld; sceneOld = t;
                sceneStyle = -1;
                xf = 1f;
            } else if (lastBg == Backdrop.WALL && !wallStyle && scene != null) {
                // 海報牆 → 其他：這一格先把海報牆畫進 sceneOld
                sceneOld = target(sceneOld, W, H);
                captureWall = true;
                xf = 1f;
            }
            lastBg = bgStyle;
            slowFx = false;
            lowSecs = 0;
        } else if (xf > 0f) {
            xf = Math.max(0f, xf - dt / 0.7f);
        }
        if (wallBg) {
            wallMatrix();
        } else {
            // 其他背景先畫進一張和螢幕一樣大的貼圖，玻璃從那張取樣，貼圖座標就是螢幕座標
            // 頂點很多的背景（玉山約三萬四千個頂點，這台電視一格算不完）隔一格才重畫一次：背景那張圖留著沿用，
            // 介面與玻璃照樣每格畫。星軌與山嵐動得慢，30fps 看不出差別
            bgDt += dt;
            // 抽屜或面板開著時玻璃本身就吃掉不少，背景再放慢成每三格一次
            boolean big = false;
            for (int i = 0; i < ui.glasses.size(); i++) {
                Glass g = ui.glasses.get(i);
                if (g.visible && g.alpha > 0.002f && (float) g.w * g.h > 0.08f * W * H) big = true;
            }
            // 其他背景：抽屜或面板開著、而且實測跟不上 60 格時，背景降到隔格重畫（每秒 30 格），關掉後恢復
            bigNow = big;
            if (!big) {
                bigFrames = 0;
                slowBig = false;
            } else if (++bigFrames > 90 && fps > 0 && fps < 55) slowBig = true;
            bgDiv = wallStyle ? 1 : Math.min(5, (bgStyle == Backdrop.YUSHAN ? (big ? 3 : 2) : slowBig ? 2 : 1) + extraDiv);
            if (dbgNoDiv) bgDiv = 1;
            bgPhase = frameNo % bgDiv;
            skipBg = bgDiv > 1 && bgPhase != 0 && sceneStyle == bgStyle && sceneEpoch == epoch;
            if (wallStyle) {
                bgDt = 0f;
            } else if (!skipBg) {
                backdrop.pv = conf.bgPar;
                backdrop.sat = ui.bgSat;
                if (ui.takePulse()) backdrop.pulseRaw = 1f;
                backdrop.palette(ui.tHue, ui.tSat, bgDt);
                backdrop.hostFps = fps;
                backdrop.forceFull = xf > 0f;
                backdrop.update(bgStyle, bgDt, ws, ui.bgHue, ui.bgX, ui.bgY, ui.takeBounce());
                bgDt = 0f;
            }
            identMatrix();
        }

        // 色調（每組各自）：「自動」看背景的亮度，帶一點遲滯
        float luma = wallStyle ? 0.35f : backdrop.luma();
        for (int g = 0; g < Conf.GROUPS; g++) {
            int mode = Math.round(conf.glass[g][Conf.G_TONE]);
            if (mode == 2) {
                if (!toneInit[g]) toneDark[g] = luma < (TONE_TO_DARK + TONE_TO_LIGHT) * 0.5f;
                else if (!toneDark[g] && luma < TONE_TO_DARK) toneDark[g] = true;
                else if (toneDark[g] && luma > TONE_TO_LIGHT) toneDark[g] = false;
                float goal = toneDark[g] ? 1f : 0f;
                if (!toneInit[g]) toneMix[g] = goal;
                toneInit[g] = true;
                toneMix[g] += (goal - toneMix[g]) * (1f - (float) Math.exp(-dt / (xf > 0f ? 0.3f : 0.073f)));
                if (Math.abs(goal - toneMix[g]) < 0.004f) toneMix[g] = goal;
            } else {
                toneInit[g] = false;
                toneMix[g] = mode == 1 ? 1f : 0f;
            }
        }

        final ArrayList<Glass> glasses = ui.glasses;
        boolean[] frosted = new boolean[Conf.GROUPS];
        for (int i = 0; i < glasses.size(); i++) {
            Glass g = glasses.get(i);
            if (!g.visible || g.alpha <= 0.002f) continue;
            sync(g, wallBg);
            if (conf.glass[g.group][Conf.G_FROST] > 0.001f) frosted[g.group] = true;
        }
        for (int i = 0; i < faN; i++) if (conf.glass[faGrp[i]][Conf.G_FROST] > 0.001f) frosted[faGrp[i]] = true;
        long cpuDone = System.nanoTime();
        cpuNs += cpuDone - now;

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        for (int i = 2; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glEnableVertexAttribArray(1);
        bound = 0;

        if (captureWall) {
            captureWall = false;
            wallMatrix();
            bind(sceneOld);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wallTex);
            drawWall(-1f);
            identMatrix();
        }
        final boolean banded = !wallBg && !skipBg && !wallStyle && backdrop.warpBanded() && sceneStyle == bgStyle && sceneEpoch == epoch;
        if (!banded) {
            backBands = 0;
            backdrop.warpBand = 0;
        }
        if (banded) {
            // 扭曲色帶的細網格一格只算得完一條橫帶：畫在背後那一張，五條都齊了才跟 scene 對調。
            // 畫面上永遠是完整的一張（每秒更新十二次；色帶本身動得很慢），顏色在變也不會出現接縫
            sceneBack = target(sceneBack, W, H);
            bind(sceneBack);
            backdrop.draw(-1f);
            backBands++;
            if (backdrop.warpCycleDone()) {
                if (backBands >= 5) {
                    Target t = scene; scene = sceneBack; sceneBack = t;
                }
                backBands = 5;
            }
        } else if (!wallBg && !skipBg) {
            bind(scene);
            if (wallStyle) {
                wallMatrix();
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wallTex);
                wallMix = wallFade > 0f && wallOldTex != 0;      // 換色途中：新舊兩張在同一趟裡混（兩次取樣、一次填色）
                drawWall(-1f);
                wallMix = false;
                identMatrix();
            } else {
                backdrop.draw(-1f);
            }
            if (xf > 0f && sceneOld != null) fadeOld(-1f);
            sceneStyle = bgStyle;
            sceneEpoch = epoch;
        }
        int src = wallBg ? wallTex : scene.tex;
        if (!wallBg && blurLv > 0) {
            // 背景沒重畫的那一格，模糊好的小圖也沿用
            if (!skipBg || bb == null || bbLevel != blurLv || bbEpoch != epoch) {
                blurBackground(Conf.BLUR_SIGMA[blurLv] * UH / 1080f, blurLv <= 2 ? 4 : blurLv <= 4 ? 8 : 16);
                bbLevel = blurLv;
                bbEpoch = epoch;
            }
            src = bb.tex;
        }
        final int srcTex = src;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);

        // 霧面：每組各自一張 1/4 解析度的模糊圖（模糊半徑不同），只處理那一組玻璃蓋到的地方
        for (int grp = 0; grp < Conf.GROUPS; grp++) {
            if (!frosted[grp]) continue;
            float sigma = Math.max(conf.glass[grp][Conf.G_BLUR] * dpr, 0.5f);
            float stepTexels = (2f * sigma / 4f) / 6f;
            Target q0 = qb[grp];
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            for (int i = 0; i < glasses.size(); i++) {
                Glass g = glasses.get(i);
                if (g.group != grp || !g.visible || g.alpha <= 0.002f) continue;
                // 大片玻璃（抽屜、面板）停著不動時，模糊圖隔一格才更新一次：背景動得慢，看不出來，省下一半
                // 「停著」還要是：範圍沒變（放大縮小時中心不動但邊界會動）、而且上一輪有更新過。
                // 剛出現的玻璃（焦點移過來才浮出的那一片）那塊模糊圖是很久以前的，一定要當格重算，否則會破圖
                boolean still = g.blurCx == g.cx && g.blurCy == g.cy && g.blurSigma == sigma && g.blurEpoch == epoch
                        && (dbgOldBlur || (g.blurX0 == g.bx0 && g.blurX1 == g.bx1 && g.blurY0 == g.by0 && g.blurY1 == g.by1 && frameNo - g.blurSeen <= 1));
                g.blurSeen = frameNo;
                boolean halfBg = bgDiv > 1 && !wallBg;
                if (halfBg) {
                    // 背景隔格重畫時：停著的玻璃只在背景沒重畫的那一格更新模糊（把兩件重的事錯開）
                    if (still && bgPhase != 1) continue;
                } else if (still && g.w * g.h > 0.08f * W * H && ((frameNo + i) & 1) == 0) continue;
                g.blurCx = g.cx;
                g.blurCy = g.cy;
                g.blurX0 = g.bx0;
                g.blurX1 = g.bx1;
                g.blurY0 = g.by0;
                g.blurY1 = g.by1;
                g.blurSigma = sigma;
                g.blurEpoch = epoch;
                // 折射最遠偏移兩個邊寬，而邊寬不會超過圓角半徑；模糊核再往外 2σ
                float maxR = Math.max(Math.max(g.r[0], g.r[1]), Math.max(g.r[2], g.r[3]));
                float reach = Math.min(g.mesh.bezel, Math.max(maxR, 1f)) * 2f + sigma * 2.5f + 8f;
                blurRegion(grp, q0, srcTex, sigma, stepTexels, g.bx0, g.by0, g.bx1, g.by1, reach);
            }
            // 霧面貼片（沒選中的膠囊、圓鈕、技術宅卡片）蓋到的地方
            // 貼片都停著不動、背景又動得慢：每塊隔一格才更新一次（輪流），省下一半
            for (int i = 0; i < faN; i++) {
                if (((frameNo + i) & 1) != 0) continue;
                if (faGrp[i] == grp) blurRegion(grp, q0, srcTex, sigma, stepTexels, fa[i * 4], fa[i * 4 + 1], fa[i * 4 + 2], fa[i * 4 + 3], sigma * 2.5f + 8f);
            }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }

        faN = 0;

        // 背景
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, W, H);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
        GLES20.glEnableVertexAttribArray(1);
        wallGain = bgGain;
        wallGrain = conf.grain > 0;
        srcTexNow = srcTex;
        if (wallGrain) grain(conf.grain);
        if (opaque[2] > 0f) {
            // 被不透明玻璃整個蓋住的那一塊不貼：分成上、下、左、右四條
            int ox = clampI(Math.round(opaque[0]) + OX, 0, W), oy = clampI(Math.round(opaque[1]) + OY, 0, H);
            int ox1 = clampI(Math.round(opaque[0] + opaque[2]) + OX, 0, W), oy1 = clampI(Math.round(opaque[1] + opaque[3]) + OY, 0, H);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            if (oy > 0) { GLES20.glScissor(0, H - oy, W, oy); drawWall(1f); }
            if (oy1 < H) { GLES20.glScissor(0, 0, W, H - oy1); drawWall(1f); }
            if (ox > 0 && oy1 > oy) { GLES20.glScissor(0, H - oy1, ox, oy1 - oy); drawWall(1f); }
            if (ox1 < W && oy1 > oy) { GLES20.glScissor(ox1, H - oy1, W - ox1, oy1 - oy); drawWall(1f); }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        } else {
            drawWall(1f);
        }
        if (wallBg && xf > 0f && sceneOld != null) {
            // 其他 → 海報牆：海報牆不經過 scene，舊樣式直接淡出在畫面上（玻璃裡面會先換成海報牆）
            identMatrix();
            fadeOld(1f);
            wallMatrix();
        }
        wallGain = 1f;
        wallGrain = false;
        GLES20.glDisableVertexAttribArray(1);

        // 介面
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        this.srcTex = srcTex;
        ui.draw();
        if (traceI < traceN) trace();
        for (int i = 1; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glDisable(GLES20.GL_BLEND);
        drawNs += System.nanoTime() - cpuDone;
    }

    private int srcTex;

    // 海報牆跟著主題色（設定的色相；自動色彩時是焦點上那個 App 的顏色）：
    // 顏色變了 → 另一條執行緒重畫整張圖和每一層縮圖 → 這裡每格只上傳約 1MB 到一張備用貼圖（不碰正在用的那張，所以不卡）
    // → 傳完把舊畫面拍一張留在上面淡出、底下換成新貼圖。平常每格零成本
    private int wallSize;
    private float wallHue, wallSat, wallWantHue, wallWantSat;
    private int wallWantSince;
    private boolean wallBusy;
    private volatile WallJob wallReady;
    private WallJob wallJob;
    private int wallOldTex;
    private float wallFade;
    private static final float WALL_FADE_S = 1.8f;

    private boolean wallMix;
    private float wallShownHue, wallShownSat;     // 畫面上那張貼圖的顏色
    boolean dbgWall;
    private java.nio.ByteBuffer[] wallBufs;       // 留著重複用（一次約 21MB）；離開海報牆時放掉

    private static final class WallJob {
        java.nio.ByteBuffer[] lv;
        int[] sz;
        int epoch, tex, level, row;
        float hue, sat;
    }

    private void wallColor(float dt) {
        if (wallFade > 0f) {
            wallFade -= dt / WALL_FADE_S;
            if (wallFade <= 0f && wallOldTex != 0) {
                GLES20.glDeleteTextures(1, new int[]{wallOldTex}, 0);
                wallOldTex = 0;
            }
        }
        WallJob j = wallReady;
        if (j != null) {
            wallReady = null;
            if (j.epoch == epoch) {
                int[] id = new int[1];
                GLES20.glGenTextures(1, id, 0);
                j.tex = id[0];
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, j.tex);
                for (int l = 0; l < j.sz.length; l++)
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, l, GLES20.GL_RGBA, j.sz[l], j.sz[l], 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_NEAREST);
                wallJob = j;
            } else {
                wallBusy = false;      // 換過 GL 環境：新環境建立時已經照當時的顏色畫過一張
            }
        }
        if (wallJob != null) {
            j = wallJob;
            boolean stale = frameNo - wallWantSince >= 12 && (Math.abs(wallWantHue - j.hue) >= 0.25f || Math.abs(wallWantSat - j.sat) >= 0.004f);
            if (j.epoch != epoch) {
                wallJob = null;
                wallBusy = false;
            } else if (stale) {
                // 還沒換上去，目標又變了（焦點連續移動）：這張不要了，下面照最新的目標重畫。畫面上那張和正在進行的淡化都不動
                GLES20.glDeleteTextures(1, new int[]{j.tex}, 0);
                wallJob = null;
                wallBusy = false;
                wallHue = wallShownHue;
                wallSat = wallShownSat;
                if (dbgWall) Log.d(TAG, "WALL drop hue=" + j.hue);
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, j.tex);
                int budget = 1 << 20;
                while (budget > 0 && j.level < j.sz.length) {
                    int sz = j.sz[j.level], rows = Math.max(1, Math.min(sz - j.row, budget / (sz * 4)));
                    java.nio.ByteBuffer b = j.lv[j.level];
                    b.position(j.row * sz * 4);
                    GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, j.level, 0, j.row, sz, rows, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b);
                    budget -= rows * sz * 4;
                    j.row += rows;
                    if (j.row >= sz) {
                        j.row = 0;
                        j.level++;
                    }
                }
                // 上一次的淡化還沒結束就先等著：中途換會從「混到一半的顏色」跳成純色
                if (j.level >= j.sz.length && wallFade <= 0f) {
                    // 傳完了：換上新貼圖，舊的那張留著，用同一個位置疊在上面慢慢淡出（兩張圖案一樣、只差顏色，對齊了就不會有疊影）
                    if (wallOldTex != 0) GLES20.glDeleteTextures(1, new int[]{wallOldTex}, 0);
                    wallOldTex = wallTex;
                    wallTex = j.tex;
                    wallFade = 1f;
                    wallShownHue = j.hue;
                    wallShownSat = j.sat;
                    if (dbgWall) Log.d(TAG, "WALL swap hue=" + j.hue);
                    wallJob = null;
                    wallBusy = false;
                }
            }
        }
        // 看目標色，不看漸變途中的值；目標停住 0.2 秒才動工（焦點一路滑過去時不必每一格都重畫）
        if (ui.tHue != wallWantHue || ui.tSat != wallWantSat) {
            wallWantHue = ui.tHue;
            wallWantSat = ui.tSat;
            wallWantSince = frameNo;
        }
        if (wallBusy || frameNo - wallWantSince < 12 || (Math.abs(wallWantHue - wallHue) < 0.25f && Math.abs(wallWantSat - wallSat) < 0.004f)) return;
        wallBusy = true;
        final float h = wallHue = wallWantHue, sv = wallSat = wallWantSat;
        final int ep = epoch, size = wallSize;
        int n = 1;
        while ((size >> (n - 1)) > 1) n++;
        if (wallBufs == null || wallBufs.length != n || wallBufs[0].capacity() != size * size * 4) {
            wallBufs = new java.nio.ByteBuffer[n];
            for (int l = 0; l < n; l++) wallBufs[l] = java.nio.ByteBuffer.allocateDirect((size >> l) * (size >> l) * 4);
        }
        final java.nio.ByteBuffer[] bufs = wallBufs;
        Thread t = new Thread(() -> {
            WallJob job = new WallJob();
            job.lv = bufs;
            job.sz = new int[bufs.length];
            job.epoch = ep;
            job.hue = h;
            job.sat = sv;
            Bitmap bm = WallBitmap.make(size, h, sv);
            for (int l = 0; l < bufs.length; l++) {
                job.sz[l] = bm.getWidth();
                bufs[l].clear();
                bm.copyPixelsToBuffer(bufs[l]);       // ARGB_8888 在記憶體裡就是 RGBA 的順序；整張不透明，不必管預乘
                bufs[l].position(0);
                if (l + 1 < bufs.length) {
                    Bitmap half = Bitmap.createScaledBitmap(bm, Math.max(1, bm.getWidth() / 2), Math.max(1, bm.getHeight() / 2), true);
                    bm.recycle();
                    bm = half;
                }
            }
            bm.recycle();
            wallReady = job;
        }, "wall");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    // 除錯：把接下來 traceN 格畫面的上半部各縮一半，排成一張圖存檔（用來逐格看一瞬間的過場）
    int traceN, traceI;
    /** 除錯：關掉「剛出現的玻璃當格重算模糊」，用來重現修正前的破圖。 */
    boolean dbgOldBlur;
    private Bitmap sheet;

    private void trace() {
        // 三格以內：原尺寸、只截左半（看細節）；多格：縮一半排兩欄
        boolean big = traceN <= 3;
        int rw = big ? Math.round(W * 0.52f) : W;
        float sc = big ? 1f : 0.5f;
        int rh = Math.round(H * 0.42f), cols = big ? 1 : 2, rows = (traceN + cols - 1) / cols, tw = Math.round(rw * sc), th = Math.round(rh * sc);
        if (traceI == 0 || sheet == null) sheet = Bitmap.createBitmap(tw * cols, th * rows, Bitmap.Config.ARGB_8888);
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(rw * rh * 4);
        GLES20.glReadPixels(0, H - rh, rw, rh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf);
        Bitmap b = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
        b.copyPixelsFromBuffer(buf);
        android.graphics.Canvas c = new android.graphics.Canvas(sheet);
        int x = (traceI % cols) * tw, y = (traceI / cols) * th;
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(sc, -sc);                      // GL 的原點在左下：上下翻回來
        m.postTranslate(x, y + th);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(b, m, p);
        p.setColor(0xFFFFFF00);
        p.setTextSize(28f);
        c.drawText("#" + traceI + " phase " + bgPhase + "/" + bgDiv, x + 8f, y + th - 10f, p);
        b.recycle();
        if (++traceI >= traceN) {
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(ctx.getExternalFilesDir(null), "trace.png"))) {
                sheet.compress(Bitmap.CompressFormat.PNG, 100, o);
            } catch (Exception e) {
                Log.w(TAG, "trace", e);
            }
            sheet = null;
        }
    }

    /** 把樣式參數交給網格（有變才重建），再把網格放到螢幕上的位置：折射位移換成三組貼圖座標（紅光偏折比藍光少）。 */
    private void sync(Glass g, boolean wallBg) {
        final float[] p = conf.glass[g.group];
        GlassMesh m = g.mesh;
        m.count = 1;
        m.shape[0] = 0f;
        m.shape[1] = 0f;
        m.shape[2] = g.w * 0.5f;
        m.shape[3] = g.h * 0.5f;
        float lim = Math.min(g.w, g.h) * 0.5f;
        for (int k = 0; k < 4; k++) m.corner[k] = Math.min(g.r[k], lim);
        int tint = Conf.tint(p);
        double la = Math.toRadians(p[Conf.G_LIGHT]);
        m.merge = 0f;
        m.bezel = p[Conf.G_BEZEL] * dpr;
        m.depth = p[Conf.G_DEPTH] * dpr;
        m.dpr = dpr;
        m.ior = p[Conf.G_IOR];
        m.profile = p[Conf.G_PROFILE];
        m.tone = toneMix[g.group];
        m.shine = p[Conf.G_SHINE];
        m.lightX = (float) Math.sin(la);
        m.lightY = (float) -Math.cos(la);
        m.wash = p[Conf.G_WASH];
        m.washFlat = p[Conf.G_WASH_FLAT];
        m.rimSoft = p[Conf.G_RIM];
        m.seam = p[Conf.G_SEAM];
        m.frost = p[Conf.G_FROST];
        m.tintA = (tint >>> 24) == 0 ? 0f : Math.max(0f, Math.min(1f, p[Conf.G_TINT_AMT]));
        m.tr = ((tint >> 16) & 255) / 255f;
        m.tg = ((tint >> 8) & 255) / 255f;
        m.tb = (tint & 255) / 255f;
        m.press = 0f;
        boolean rebuilt = m.update();
        if (g.dyn == null) {
            g.dyn = new float[g.maxV * DYN];
            g.dynBuf = floats(g.maxV * DYN);
            g.statBuf = floats(g.maxV * GlassMesh.STAT);
            g.idxBuf = ByteBuffer.allocateDirect(m.idx.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
            rebuilt = true;
        }
        // 頂點資料放在 GPU 的緩衝區：有變才上傳，不必每格整份交給驅動
        if (g.vboEpoch != epoch) {
            GLES20.glGenBuffers(3, g.vbo, 0);
            g.vboEpoch = epoch;
            rebuilt = true;
        }
        if (rebuilt) {
            g.statBuf.position(0);
            g.statBuf.put(m.stat, 0, m.vcount * GlassMesh.STAT).position(0);
            g.idxBuf.position(0);
            g.idxBuf.put(m.idx, 0, m.icount).position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo[1]);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, m.vcount * GlassMesh.STAT * 4, g.statBuf, GLES20.GL_STATIC_DRAW);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.vbo[2]);
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, m.icount * 2, g.idxBuf, GLES20.GL_STATIC_DRAW);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        }
        float disp = p[Conf.G_DISP];
        if (!rebuilt && !wallBg && g.lcx == g.cx + OX && g.lcy == g.cy + OY && g.lscale == g.scale && g.ldisp == disp) return;
        g.lcx = g.cx + OX;
        g.lcy = g.cy + OY;
        g.lscale = g.scale;
        g.ldisp = disp;
        float kr = 1f + disp, kb = 1f - disp, iW = 1f / W, iH = 1f / H, sc = g.scale;
        float bx0 = 1e9f, by0 = 1e9f, bx1 = -1e9f, by1 = -1e9f;
        final float[] d = g.dyn;
        for (int v = 0, o = 0; v < m.vcount; v++, o += DYN) {
            float x = g.lcx + m.lx[v] * sc, y = g.lcy + m.ly[v] * sc, sx = m.sx[v], sy = m.sy[v];
            float iw = 1f / (wc[0] * x + wc[1] * y + wc[2]);
            d[o] = (x * iW * 2f - 1f) * iw;
            d[o + 1] = (1f - y * iH * 2f) * iw;
            d[o + 2] = iw;
            float qx = x + sx * kr, qy = y + sy * kr;
            float q = 1f / (wc[0] * qx + wc[1] * qy + wc[2]);
            d[o + 3] = (nx[0] * qx + nx[1] * qy + nx[2]) * q;
            d[o + 4] = (ny[0] * qx + ny[1] * qy + ny[2]) * q;
            qx = x + sx; qy = y + sy;
            q = 1f / (wc[0] * qx + wc[1] * qy + wc[2]);
            d[o + 5] = (nx[0] * qx + nx[1] * qy + nx[2]) * q;
            d[o + 6] = (ny[0] * qx + ny[1] * qy + ny[2]) * q;
            d[o + 9] = qx * iW;
            d[o + 10] = qy * iH;
            qx = x + sx * kb; qy = y + sy * kb;
            q = 1f / (wc[0] * qx + wc[1] * qy + wc[2]);
            d[o + 7] = (nx[0] * qx + nx[1] * qy + nx[2]) * q;
            d[o + 8] = (ny[0] * qx + ny[1] * qy + ny[2]) * q;
            if (x < bx0) bx0 = x;
            if (x > bx1) bx1 = x;
            if (y < by0) by0 = y;
            if (y > by1) by1 = y;
        }
        g.bx0 = bx0; g.by0 = by0; g.bx1 = bx1; g.by1 = by1;
        g.dynBuf.position(0);
        g.dynBuf.put(d, 0, m.vcount * DYN).position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, m.vcount * DYN * 4, g.dynBuf, GLES20.GL_DYNAMIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    // ---------------------------------------------------------------- 給介面用的畫法（只能在 ui.draw() 裡呼叫）

    /** 畫一片玻璃（先前已在 ui.glasses 裡且 visible）。 */
    private int fadeN;      // 這一格已經畫了幾片淡入淡出中的玻璃

    void glass(Glass g) {
        if (g.dyn == null || g.alpha <= 0.002f) return;
        final float[] p = conf.glass[g.group];
        boolean frost = p[Conf.G_FROST] > 0.001f;
        if (bound != 2) {
            for (int i = 1; i < 7; i++) GLES20.glEnableVertexAttribArray(i);
            bound = 2;
        }
        int stride = DYN * 4;
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo[0]);
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, stride, 0);
        for (int i = 0; i < 4; i++) GLES20.glVertexAttribPointer(1 + i, 2, GLES20.GL_FLOAT, false, stride, (3 + i * 2) * 4);
        int sstride = GlassMesh.STAT * 4;
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo[1]);
        GLES20.glVertexAttribPointer(5, 4, GLES20.GL_FLOAT, false, sstride, 0);
        GLES20.glVertexAttribPointer(6, 2, GLES20.GL_FLOAT, false, sstride, 16);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.vbo[2]);
        // 邊緣：三色各取一次＋霧面；平坦的內部：只要一次取樣（全霧）或兩次
        GlassMesh mm = g.mesh;
        if (g.alpha <= 0.999f) {
            // 淡入淡出：邊緣那一圈底下還墊著襯底格子（等高線走不到的地方靠它補洞），直接半透明畫會疊兩次，
            // 邊緣與內部的濃度不同就浮出一圈線。這裡借深度緩衝讓每個像素只畫一次：先畫等高線圈、再畫襯底，
            // 同一片玻璃的深度都一樣（GL_LESS 之下先畫的贏），下一片玻璃深度更近所以照樣能疊在上面。
            if (fadeN++ == 0) {
                GLES20.glClearDepthf(1f);
                GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
            }
            float z = Math.max(0.05f, 0.9f - fadeN / 2048f);
            GLES20.glDepthRangef(z, z);
            GLES20.glDepthFunc(GLES20.GL_LESS);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            Prog ep = frost ? meshFrostProg : meshProg;
            Prog ip = !frost ? innerProg : p[Conf.G_FROST] > 0.999f ? innerFrostProg : innerMixProg;
            if (mm.iEdge > mm.iEdgeU) {
                useGlass(ep, g, frost);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.iEdge - mm.iEdgeU, GLES20.GL_UNSIGNED_SHORT, mm.iEdgeU * 2);
            }
            if (mm.icount > mm.iEdge) {
                useGlass(ip, g, frost);
                if (mm.icount > mm.iInnerU)
                    GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.icount - mm.iInnerU, GLES20.GL_UNSIGNED_SHORT, mm.iInnerU * 2);
                if (mm.iInnerU > mm.iEdge)
                    GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.iInnerU - mm.iEdge, GLES20.GL_UNSIGNED_SHORT, mm.iEdge * 2);
            }
            if (mm.iEdgeU > 0) {
                useGlass(ep, g, frost);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.iEdgeU, GLES20.GL_UNSIGNED_SHORT, 0);
            }
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDepthRangef(0f, 1f);
        } else {
            if (mm.iEdge > 0) {
                useGlass(frost ? meshFrostProg : meshProg, g, frost);
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.iEdge, GLES20.GL_UNSIGNED_SHORT, 0);
            }
            if (mm.icount > mm.iEdge) {
                boolean fast = p[Conf.G_FROST] > 0.999f && g.haze < 0.001f;
                useGlass(!frost ? innerProg : fast ? innerFastProg : p[Conf.G_FROST] > 0.999f ? innerFrostProg : innerMixProg, g, frost);
                GLES20.glDisable(GLES20.GL_BLEND);     // 內部整片不透明：不必混色
                GLES20.glDrawElements(GLES20.GL_TRIANGLES, mm.icount - mm.iEdge, GLES20.GL_UNSIGNED_SHORT, mm.iEdge * 2);
                GLES20.glEnable(GLES20.GL_BLEND);
            }
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    private void useGlass(Prog pr, Glass g, boolean frost) {
        final float[] p = conf.glass[g.group];
        GLES20.glUseProgram(pr.id);
        GLES20.glUniform1i(pr.u("uWall"), 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
        if (frost) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, qb[g.group].tex);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(pr.u("uBlur"), 1);
        }
        grade(g.group);
        GLES20.glUniformMatrix3fv(pr.u("uM"), 1, false, colorM, 0);
        GLES20.glUniform3fv(pr.u("uOff"), 1, colorOff, 0);
        GLES20.glUniform2f(pr.u("uFx"), g.haze, g.alpha);
    }

    /** 這一組的飽和度與染色合成一個 3×3 矩陣加位移（兩者對顏色都是線性的），寫進 colorM / colorOff。 */
    private void grade(int group) {
        final float[] p = conf.glass[group];
        int tint = Conf.tint(p);
        float ta = (tint >>> 24) == 0 ? 0f : Math.max(0f, Math.min(1f, p[Conf.G_TINT_AMT]));
        float[] tintC = {((tint >> 16) & 255) / 255f, ((tint >> 8) & 255) / 255f, (tint & 255) / 255f};
        float sat = p[Conf.G_SAT], keep = 1f - 0.88f * ta;
        float[] lumaW = {0.2126f, 0.7152f, 0.0722f};
        for (int row = 0; row < 3; row++) {
            float rc = keep * (1f - sat) + ta * (0.4f * tintC[row] - 0.12f);
            for (int col = 0; col < 3; col++) colorM[col * 3 + row] = rc * lumaW[col] + (row == col ? keep * sat : 0f);
            colorOff[row] = 0.72f * ta * tintC[row];
        }
        float gk = groupGain[group];
        if (gk != 1f) {
            for (int i = 0; i < 9; i++) colorM[i] *= gk;
            for (int i = 0; i < 3; i++) colorOff[i] *= gk;
        }
    }

    /** 這一組玻璃目前偏暗色調的程度（0 亮、1 暗）：上面的字可以跟著選顏色。 */
    float tone(int group) {
        return toneMix[group];
    }

    /** 貼圖畫在 (x, y, w, h)（像素），乘上顏色（非預乘的 r g b 與透明度）。 */
    // 霧面貼片要用到的模糊範圍：畫的時候登記，下一格的模糊那一步處理（貼片都是停著不動的東西，晚一格看不出來）
    private final float[] fa = new float[24 * 4];
    private final int[] faGrp = new int[24];
    private int faN;

    private void frostArea(int group, float x0, float y0, float x1, float y1) {
        final float near = 48f;
        for (int i = 0; i < faN; i++) {
            int o = i * 4;
            if (faGrp[i] != group || x0 > fa[o + 2] + near || x1 < fa[o] - near || y0 > fa[o + 3] + near || y1 < fa[o + 1] - near) continue;
            fa[o] = Math.min(fa[o], x0); fa[o + 1] = Math.min(fa[o + 1], y0);
            fa[o + 2] = Math.max(fa[o + 2], x1); fa[o + 3] = Math.max(fa[o + 3], y1);
            return;
        }
        if (faN >= faGrp.length) return;
        int o = faN * 4;
        fa[o] = x0; fa[o + 1] = y0; fa[o + 2] = x1; fa[o + 3] = y1;
        faGrp[faN++] = group;
    }

    /**
     * 霧面貼片：一個四邊形，透過遮罩看這一組玻璃的模糊背景（霧面程度、模糊半徑、飽和度與染色都跟那一組的設定）。
     * 沒有折射網格，只有四個頂點；給沒選中的小東西用，看起來和真玻璃的霧面是同一種材質。
     * 遮罩：alpha＝形狀的覆蓋率，紅色＝白霧的量（已乘覆蓋率）。座標是像素、由上往下。
     */
    void frost(Tex mask, int group, float x, float y, float w, float h, float gain, float a) {
        if (mask == null || mask.epoch != epoch || a <= 0.003f || qb[group] == null) return;
        x += OX;
        y += OY;
        frostArea(group, x, y, x + w, y + h);
        if (bound != 3) {
            for (int i = 1; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glUseProgram(frostProg.id);
            GLES20.glUniform1i(frostProg.u("uTex"), 0);
            GLES20.glUniform1i(frostProg.u("uBlur"), 1);
            GLES20.glUniform4f(frostProg.u("uView"), 0, 0, W, H);
            bound = 3;
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, qb[group].tex);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mask.id);
        GLES20.glUniform4f(frostProg.u("uQuad"), x, y, w, h);
        GLES20.glUniform3f(frostProg.u("uFx"), conf.glass[group][Conf.G_FROST], a, gain);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /** 把畫面上這個矩形（像素，外加 [reach]）的背景模糊進這一組的 1/4 模糊圖。呼叫前要開著 scissor。 */
    private void blurRegion(int grp, Target q0, int srcTex, float sigma, float stepTexels, float x0, float y0, float x1, float y1, float reach) {
        int sx = clampI((int) Math.floor((x0 - reach) / 4f), 0, q0.w);
        int sy = clampI((int) Math.floor((y0 - reach) / 4f), 0, q0.h);
        int ex = clampI((int) Math.ceil((x1 + reach) / 4f), 0, q0.w);
        int ey = clampI((int) Math.ceil((y1 + reach) / 4f), 0, q0.h);
        if (ex <= sx || ey <= sy) return;
        GLES20.glScissor(sx, sy, ex - sx, ey - sy);
        bind(q0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
        GLES20.glEnableVertexAttribArray(1);
        wallBox = true;
        drawWall(-1f);
        wallBox = false;
        GLES20.glDisableVertexAttribArray(1);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glUseProgram(blurProg.id);
        GLES20.glUniform1i(blurProg.u("uTex"), 0);
        GLES20.glUniform1f(blurProg.u("uYSign"), -1f);
        GLES20.glUniform3fv(blurProg.u("uOffs"), 1, blurO, 0);
        GLES20.glUniform4fv(blurProg.u("uW"), 1, blurW, 0);
        bind(q1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, q0.tex);
        GLES20.glUniform2f(blurProg.u("uStep"), stepTexels / q0.w, 0f);
        GLES20.glUniformMatrix3fv(blurProg.u("uM"), 1, false, IDENT, 0);
        GLES20.glUniform3f(blurProg.u("uOff"), 0f, 0f, 0f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        // 第二趟順便做飽和度與染色（1/4 解析度做，比在玻璃的每個像素做便宜 16 倍）
        grade(grp);
        GLES20.glUniformMatrix3fv(blurProg.u("uM"), 1, false, colorM, 0);
        GLES20.glUniform3fv(blurProg.u("uOff"), 1, colorOff, 0);
        bind(q0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, q1.tex);
        GLES20.glUniform2f(blurProg.u("uStep"), 0f, stepTexels / q0.h);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /**
     * 背景模糊：scene 縮成 1/[div]（一次縮一半到四分之一，逐級往下），再做橫、直兩趟高斯。
     * 全部在小圖上做（最大的一趟是畫面的 1/16），之後背景與玻璃都從這張小圖放大取樣；模糊越強圖越小。
     */
    private void blurBackground(float sigma, int div) {
        d4 = target(d4, Math.max(1, W / 4), Math.max(1, H / 4));
        if (div >= 8) d8 = target(d8, Math.max(1, W / 8), Math.max(1, H / 8));
        if (div >= 16) d16 = target(d16, Math.max(1, W / 16), Math.max(1, H / 16));
        Target cur = div >= 16 ? d16 : div >= 8 ? d8 : d4;
        bbTmp = target(bbTmp, cur.w, cur.h);
        GLES20.glEnableVertexAttribArray(1);
        bind(d4);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, scene.tex);
        drawWall(-1f);
        if (div >= 8) {
            bind(d8);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, d4.tex);
            drawWall(-1f);
        }
        if (div >= 16) {
            bind(d16);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, d8.tex);
            drawWall(-1f);
        }
        GLES20.glDisableVertexAttribArray(1);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glUseProgram(blurProg.id);
        GLES20.glUniform1i(blurProg.u("uTex"), 0);
        GLES20.glUniform1f(blurProg.u("uYSign"), -1f);
        GLES20.glUniform3fv(blurProg.u("uOffs"), 1, blurO, 0);
        GLES20.glUniform4fv(blurProg.u("uW"), 1, blurW, 0);
        GLES20.glUniformMatrix3fv(blurProg.u("uM"), 1, false, IDENT, 0);
        GLES20.glUniform3f(blurProg.u("uOff"), 0f, 0f, 0f);
        float step = sigma / div / 3f;          // 核的 σ 是 3 個取樣點
        bind(bbTmp);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cur.tex);
        GLES20.glUniform2f(blurProg.u("uStep"), step / cur.w, 0f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        bind(cur);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bbTmp.tex);
        GLES20.glUniform2f(blurProg.u("uStep"), 0f, step / cur.h);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        bb = cur;
    }

    /** 離開前景：放掉換背景用的舊畫面與背景模糊的小圖（用到時會再建）。 */
    void trim() {
        if (xf <= 0f) sceneOld = drop(sceneOld);
        d4 = drop(d4);
        d8 = drop(d8);
        d16 = drop(d16);
        bbTmp = drop(bbTmp);
        bb = null;
    }

    private Target drop(Target t) {
        if (t == null) return null;
        GLES20.glDeleteTextures(1, new int[]{t.tex}, 0);
        GLES20.glDeleteFramebuffers(1, new int[]{t.fbo}, 0);
        return null;
    }

    /** 噪點貼圖：0～2×[level] 的三角分佈（兩個均勻亂數相加，平均 [level]／255），平鋪。強度換了才重做。 */
    private void grain(int level) {
        if (grainLevel == level && grainEpoch == epoch) return;
        final int n = 256, span = level + 1;
        // 單一通道（亮度）：一個像素一個位元組，整張 64KB，取樣比四通道的便宜（這台電視加上噪點那一次取樣就從 60 掉到 58）
        ByteBuffer px = ByteBuffer.allocateDirect(n * n);
        int z = 0x6D2B79F5;
        for (int i = 0; i < n * n; i++) {
            z ^= z << 13;
            z ^= z >>> 17;
            z ^= z << 5;
            px.put((byte) ((((z & 0xFFFF) * span) >>> 16) + ((((z >>> 16) & 0xFFFF) * span) >>> 16)));
        }
        px.position(0);
        if (grainEpoch != epoch || grainTex == 0) {
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            grainTex = id[0];
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, grainTex);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, n, n, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, px);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);
        grainLevel = level;
        grainEpoch = epoch;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTexNow);
    }

    private int srcTexNow;

    /**
     * 一批自己帶透明度的黑色三角形（頂點：x、y 像素由上往下，a 覆蓋率）：畫面黑框與它往內的漸變。
     * 形狀與漸變都在 CPU 算成頂點，這裡只內插。
     */
    void shade(FloatBuffer v, ShortBuffer idx, int count) {
        if (count <= 0) return;
        if (bound != 4) {
            for (int i = 2; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
            GLES20.glEnableVertexAttribArray(1);
            GLES20.glUseProgram(shadeProg.id);
            GLES20.glUniform4f(shadeProg.u("uView"), -OX, -OY, W, H);
            bound = 4;
        }
        v.position(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 12, v);
        v.position(2);
        GLES20.glVertexAttribPointer(1, 1, GLES20.GL_FLOAT, false, 12, v);
        idx.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, idx);
        v.position(0);
    }

    void sprite(Tex t, float x, float y, float w, float h, float r, float g, float b, float a) {
        if (t == null || t.epoch != epoch || a <= 0.003f) return;
        if (bound != 1) {
            for (int i = 1; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glUseProgram(sprProg.id);
            GLES20.glUniform1i(sprProg.u("uTex"), 0);
            GLES20.glUniform4f(sprProg.u("uView"), 0, 0, W, H);
            GLES20.glUniform1f(sprProg.u("uYSign"), 1f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            bound = 1;
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.id);
        GLES20.glUniform4f(sprProg.u("uQuad"), x + OX, y + OY, w, h);
        GLES20.glUniform4f(sprProg.u("uColor"), r * a, g * a, b * a, a);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    void sprite(Tex t, float x, float y, float w, float h, float a) {
        sprite(t, x, y, w, h, 1f, 1f, 1f, a);
    }

    private String gpu;

    String gpuName() {
        return gpu == null ? "—" : gpu;
    }

    /** 純色矩形。 */
    void fill(float x, float y, float w, float h, float r, float g, float b, float a) {
        sprite(white, x, y, w, h, r, g, b, a);
    }

    /** 之後只畫在這個矩形裡（像素，由上往下）；[w] ≤ 0 取消。 */
    void clip(float x, float y, float w, float h) {
        if (w <= 0f) {
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            return;
        }
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glScissor(Math.round(x) + OX, Math.round(H - OY - y - h), Math.max(0, Math.round(w)), Math.max(0, Math.round(h)));
    }

    // ---------------------------------------------------------------- 貼圖

    /** 由一張圖建貼圖（線性取樣、不重複）。圖本身呼叫端自己留或回收。 */
    Tex tex(Bitmap bmp) {
        Tex t = new Tex();
        upload(t, bmp);
        return t;
    }

    /** 換掉貼圖的內容（大小不同、或 GL 環境重建過，就整張重建）。 */
    void upload(Tex t, Bitmap bmp) {
        if (t.epoch == epoch && t.id != 0 && t.w == bmp.getWidth() && t.h == bmp.getHeight()) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.id);
            // 整張重新配置，不用 texSubImage2D：後者要等還在用舊內容的那幾格畫完，Mali-470 上一張全畫面的圖卡 175 ms，這樣 25 ms
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
            return;
        }
        if (t.epoch != epoch || t.id == 0) {
            int[] id = new int[1];
            GLES20.glGenTextures(1, id, 0);
            t.id = id[0];
            t.epoch = epoch;
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.id);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        t.w = bmp.getWidth();
        t.h = bmp.getHeight();
    }

    void free(Tex t) {
        if (t == null || t.epoch != epoch || t.id == 0) return;
        GLES20.glDeleteTextures(1, new int[]{t.id}, 0);
        t.id = 0;
    }

    // ---------------------------------------------------------------- helpers

    /** 整個畫面的背景：四個角的位置與貼圖座標由 CPU 算，透視交給齊次座標內插。 */
    /** 海報牆的流動與投影係數。 */
    private void wallMatrix() {
        final float c = 0.9848f, s = 0.1736f, sc = 0.52f;
        float su = scrollU - 0.5f, sv = scrollV - 0.5f;
        float gwx = -0.14f / H, gwy = 0.26f / H;
        float w0 = 1f - (gwx * W + gwy * H) * 0.5f;
        float ax = sc * c / H, bx = -sc * s / H, ay = sc * s / H, by = sc * c / H;
        nx[0] = ax + su * gwx; nx[1] = bx + su * gwy; nx[2] = -(ax * W + bx * H) * 0.5f + su * w0;
        ny[0] = ay + sv * gwx; ny[1] = by + sv * gwy; ny[2] = -(ay * W + by * H) * 0.5f + sv * w0;
        wc[0] = gwx; wc[1] = gwy; wc[2] = w0;
    }

    /** 貼圖座標＝螢幕座標（其他背景）。 */
    private void identMatrix() {
        nx[0] = 1f / W; nx[1] = 0f; nx[2] = 0f;
        ny[0] = 0f; ny[1] = 1f / H; ny[2] = 0f;
        wc[0] = 0f; wc[1] = 0f; wc[2] = 1f;
    }

    /** 把凍結的舊樣式依目前的淡出比例蓋在目前綁定的目標上。 */
    private void fadeOld(float ySign) {
        float a = xf * xf * (3f - 2f * xf);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendColor(0f, 0f, 0f, a);
        GLES20.glBlendFunc(GLES20.GL_CONSTANT_ALPHA, GLES20.GL_ONE_MINUS_CONSTANT_ALPHA);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneOld.tex);
        GLES20.glEnableVertexAttribArray(1);
        drawWall(ySign);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
    }

    private void drawWall(float ySign) {
        for (int i = 0; i < 4; i++) {
            float x = (i & 1) == 0 ? 0f : W, y = i < 2 ? 0f : H;
            float iw = 1f / (wc[0] * x + wc[1] * y + wc[2]);
            wallPosA[i * 3] = (x / W * 2f - 1f) * iw;
            wallPosA[i * 3 + 1] = (1f - y / H * 2f) * ySign * iw;
            wallPosA[i * 3 + 2] = iw;
            wallUvA[i * 2] = (nx[0] * x + nx[1] * y + nx[2]) * iw;
            wallUvA[i * 2 + 1] = (ny[0] * x + ny[1] * y + ny[2]) * iw;
        }
        wallPos.position(0);
        wallPos.put(wallPosA).position(0);
        wallUv.position(0);
        wallUv.put(wallUvA).position(0);
        boolean box = wallBox && !wallMix && !wallGrain;
        Prog tp = wallMix ? texMixProg : wallGrain ? texGrainProg : box ? texBoxProg : texProg;
        GLES20.glUseProgram(tp.id);
        if (box) GLES20.glUniform2f(tp.u("uTexel"), Math.abs(nx[0]), Math.abs(ny[1]));
        if (wallMix) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, wallOldTex);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(tp.u("uOld"), 2);
            GLES20.glUniform1f(tp.u("uMix"), wallFade * wallFade * (3f - 2f * wallFade));
        }
        GLES20.glUniform1i(tp.u("uWall"), 0);
        GLES20.glUniform1f(tp.u("uGain"), wallGain);
        if (wallGrain) {
            // 噪點一格 2 個像素（1080p），跟著焦點做一點點視差
            float cell = 256f * Math.max(1f, Math.round(UH / 540f));
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, grainTex);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(tp.u("uGrainTex"), 2);
            GLES20.glUniform4f(tp.u("uGrain"), W * 0.5f / cell, H * 0.5f / cell, W * 0.5f / cell + (ui.bgX - 0.5f) * 0.06f, H * 0.5f / cell + (ui.bgY - 0.5f) * 0.06f);
        }
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 0, wallPos);
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, wallUv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static FloatBuffer floats(int n) {
        return ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private void rect(Prog pr, float qx, float qy, float qw, float qh, float ySign) {
        GLES20.glUniform4f(pr.u("uQuad"), qx, qy, qw, qh);
        GLES20.glUniform4f(pr.u("uView"), 0, 0, W, H);
        GLES20.glUniform1f(pr.u("uYSign"), ySign);
    }

    private void bind(Target t) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo);
        GLES20.glViewport(0, 0, t.w, t.h);
    }

    private static int clampI(int x, int lo, int hi) {
        return Math.max(lo, Math.min(hi, x));
    }

    private Target target(Target old, int w, int h) {
        if (old != null && old.w == w && old.h == h) return old;
        int[] id = new int[1];
        if (old != null) {
            id[0] = old.tex;
            GLES20.glDeleteTextures(1, id, 0);
            id[0] = old.fbo;
            GLES20.glDeleteFramebuffers(1, id, 0);
        }
        Target t = new Target();
        t.w = w;
        t.h = h;
        GLES20.glGenTextures(1, id, 0);
        t.tex = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.tex);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glGenFramebuffers(1, id, 0);
        t.fbo = id[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t.tex, 0);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        return t;
    }

    private int texture(Bitmap bmp, boolean repeatMip) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0]);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        int wrap = repeatMip ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        if (repeatMip) {
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_NEAREST);
        } else {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        }
        return id[0];
    }

    Prog program(String vs, String fs, String... attribs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        Prog pr = new Prog();
        pr.id = GLES20.glCreateProgram();
        GLES20.glAttachShader(pr.id, v);
        GLES20.glAttachShader(pr.id, f);
        for (int i = 0; i < attribs.length; i++) GLES20.glBindAttribLocation(pr.id, i, attribs[i]);
        GLES20.glLinkProgram(pr.id);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(pr.id, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) Log.e(TAG, "link: " + GLES20.glGetProgramInfoLog(pr.id));
        return pr;
    }

    private int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) Log.e(TAG, "compile: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    String asset(String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            // 去掉註解：部分舊電視的 GLSL 編譯器遇到非 ASCII 字元會失敗
            return out.toString("UTF-8").replaceAll("//[^\\n]*", "").replaceAll("[^\\x00-\\x7F]", "");
        } catch (Exception e) {
            throw new RuntimeException("asset " + name, e);
        }
    }
}
