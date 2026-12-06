package com.snellglass.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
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
import java.util.HashMap;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 折射、打光、背景透視全部在 CPU 算（見 GlassMesh），GPU 只負責貼圖：
 * 海報牆 →（霧面時）1/4 解析度模糊 → 玻璃網格 → 標籤。
 * 座標是「由上往下」的螢幕像素；長度參數以 720p 為基準再乘上 dpr。
 */
final class GlassRenderer implements GLSurfaceView.Renderer {
    private static final String TAG = "SnellGlass";
    private static final float PRESS_SCALE = 0.05f;
    private static final float TONE_TO_DARK = 0.42f, TONE_TO_LIGHT = 0.52f;
    private static final int DYN = 11;      // 每個頂點的動態資料：pos3 + 四組 uv
    private static final int LUMA_N = 64;

    interface FpsListener {
        void onFps(int fps);
    }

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

    private final Context ctx;
    private final FpsListener fpsListener;

    // 由 UI 執行緒透過 queueEvent 更新
    private float[] p = Settings.defaults();
    volatile boolean okHeld;
    volatile float rightInset;   // 右側被面板佔掉的比例 (0..1)

    private Prog texProg, meshProg, meshFrostProg, blurProg, labelProg, panelProg;

    // 設定面板：UI 執行緒畫成一張圖，這裡當貼圖畫在最上面
    volatile boolean panelShown = true;
    private volatile Bitmap panelBmp;
    private volatile Object panelLock;
    private volatile boolean panelDirty;
    private volatile float panelX, panelY, panelW, panelH;   // 佔畫面的比例
    private int panelTex, panelTexW, panelTexH;
    private float panelA = 1f;

    /** UI 執行緒呼叫：面板重畫了。 */
    void setPanel(Bitmap bitmap, Object lock) {
        panelLock = lock;
        panelBmp = bitmap;
        panelDirty = true;
    }

    void setPanelRect(float x, float y, float w, float h) {
        panelX = x;
        panelY = y;
        panelW = w;
        panelH = h;
    }
    private FloatBuffer quad, wallPos, wallUv, dynBuf, statBuf;
    private ShortBuffer idxBuf;
    private final float[] wallPosA = new float[12], wallUvA = new float[8];
    private final float[] dyn = new float[GlassMesh.MAXV * DYN];
    private final GlassMesh mesh = new GlassMesh();
    private final float[] luma = new float[LUMA_N * LUMA_N];
    private final float[] colorM = new float[9];
    private int wallTex, labelTex;
    private Target q0, q1, scene;
    private final Backdrop backdrop = new Backdrop();
    private int bgStyle;

    // 海報牆的投影：uv = (nx·(td,1), ny·(td,1)) / (wc·(td,1))
    private final float[] nx = new float[3], ny = new float[3], wc = new float[3];

    private int W, H;
    private float dpr = 1f;
    private boolean placed;
    private final float[] cx = new float[2], cy = new float[2], hw = new float[2], hh = new float[2];
    private final float[] dx = {0.78f, -0.56f}, dy = {0.62f, 0.83f};

    private long lastNs, fpsNs, lastProbeNs, cpuNs, drawNs, buildNs;
    private int frames;
    private float press, pulse;
    private float toneMix;
    private boolean toneDark, toneInit;
    private float scrollU, scrollV;

    GlassRenderer(Context ctx, FpsListener fpsListener) {
        this.ctx = ctx.getApplicationContext();
        this.fpsListener = fpsListener;
    }

    /** 在 GL 執行緒呼叫。 */
    void setValues(float[] values) {
        p = values;
    }

    // ---------------------------------------------------------------- setup

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        String quadVert = asset("quad.vert");
        String meshVert = asset("mesh.vert"), meshFrag = asset("mesh.frag");
        String[] meshAttrs = {"aPos", "aUvR", "aUvG", "aUvB", "aUvS", "aOv", "aFc"};
        texProg = program(asset("tex.vert"), asset("tex.frag"), "aPos", "aUv");
        meshProg = program(meshVert, meshFrag, meshAttrs);
        meshFrostProg = program(meshVert, "#define FROST\n" + meshFrag, meshAttrs);
        blurProg = program(quadVert, asset("blur.frag"), "aPos");
        labelProg = program(quadVert, asset("label.frag"), "aPos");
        panelProg = program(quadVert, asset("panel.frag"), "aPos");
        panelTex = 0;
        panelDirty = true;

        quad = floats(8);
        quad.put(new float[]{0, 0, 1, 0, 0, 1, 1, 1}).position(0);
        wallPos = floats(12);
        wallUv = floats(8);
        if (dynBuf == null) {
            dynBuf = floats(GlassMesh.MAXV * DYN);
            statBuf = floats(GlassMesh.MAXV * GlassMesh.STAT);
            idxBuf = ByteBuffer.allocateDirect(mesh.idx.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        }

        int[] max = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0);
        Bitmap wall = WallBitmap.make(max[0] >= 2048 ? 2048 : 1024);
        wallTex = texture(wall, true);
        // 給「自動」色調用的低解析度亮度圖（CPU 直接查，不必向 GPU 讀回畫面）
        Bitmap mid = Bitmap.createScaledBitmap(wall, 256, 256, true);
        Bitmap small = Bitmap.createScaledBitmap(mid, LUMA_N, LUMA_N, true);
        int[] px = new int[LUMA_N * LUMA_N];
        small.getPixels(px, 0, LUMA_N, 0, 0, LUMA_N, LUMA_N);
        for (int i = 0; i < px.length; i++) {
            luma[i] = (0.2126f * ((px[i] >> 16) & 255) + 0.7152f * ((px[i] >> 8) & 255) + 0.0722f * (px[i] & 255)) / 255f;
        }
        mid.recycle();
        small.recycle();
        wall.recycle();

        Bitmap label = Bitmap.createBitmap(384, 96, Bitmap.Config.ARGB_8888);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(0xFFFFFFFF);
        tp.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tp.setTextSize(60f);
        tp.setTextAlign(Paint.Align.CENTER);
        new Canvas(label).drawText("snell-glass", 192f, 66f, tp);
        labelTex = texture(label, false);
        label.recycle();

        q0 = q1 = scene = null;
        backdrop.init(this);
        lastNs = 0;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_DITHER);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        if (placed && H > 0) {
            float k = height / (float) H;
            for (int i = 0; i < 2; i++) {
                cx[i] *= k;
                cy[i] *= k;
            }
        }
        W = width;
        H = height;
        dpr = H / 720f;
        if (!placed) {
            cx[0] = W * 0.4f;
            cy[0] = H * 0.5f;
            cx[1] = W * 0.2f;
            cy[1] = H * 0.3f;
            placed = true;
        }
        q0 = target(q0, Math.max(1, W / 4), Math.max(1, H / 4));
        q1 = target(q1, q0.w, q0.h);
        scene = target(scene, W, H);
        backdrop.resize(W, H);
    }

    // ---------------------------------------------------------------- frame

    @Override
    public void onDrawFrame(GL10 unused) {
        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0.016f : Math.min((now - lastNs) / 1e9f, 0.1f);
        lastNs = now;
        frames++;
        if (now - fpsNs > 1_000_000_000L) {
            if (fpsNs != 0) {
                int fps = Math.round(frames * 1e9f / (now - fpsNs));
                fpsListener.onFps(fps);
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "fps=" + fps + " cpuMs=" + (cpuNs / Math.max(1, frames) / 1e6f) + " drawMs="
                            + (drawNs / Math.max(1, frames) / 1e6f) + " buildMs=" + (buildNs / Math.max(1, mesh.builds) / 1e6f)
                            + " builds=" + mesh.builds + " count=" + mesh.count + " verts=" + mesh.vcount + " tris=" + mesh.icount / 3);
                }
            }
            cpuNs = drawNs = buildNs = 0;
            mesh.builds = 0;
            fpsNs = now;
            frames = 0;
        }

        final float[] p = this.p;
        final int count = p[Settings.MODE] > 0.5f ? 2 : 1;

        // 背景流動與投影係數：旋轉 10°、輕微透視（右上遠、左下近），一個螢幕高對應 0.52 張貼圖
        float ws = p[Settings.WALL_SPEED];
        scrollU += 0.0055f * ws * dt;
        scrollV += 0.0095f * ws * dt;
        scrollU -= Math.floor(scrollU);
        scrollV -= Math.floor(scrollV);
        {
            final float c = 0.9848f, s = 0.1736f, sc = 0.52f;
            float su = scrollU - 0.5f, sv = scrollV - 0.5f;
            float gwx = -0.14f / H, gwy = 0.26f / H;
            float w0 = 1f - (gwx * W + gwy * H) * 0.5f;
            float ax = sc * c / H, bx = -sc * s / H, ay = sc * s / H, by = sc * c / H;
            nx[0] = ax + su * gwx; nx[1] = bx + su * gwy; nx[2] = -(ax * W + bx * H) * 0.5f + su * w0;
            ny[0] = ay + sv * gwx; ny[1] = by + sv * gwy; ny[2] = -(ay * W + by * H) * 0.5f + sv * w0;
            wc[0] = gwx; wc[1] = gwy; wc[2] = w0;
        }

        // 按壓回饋：按住 OK 或撞到邊界的短脈衝
        boolean interactive = p[Settings.PRESS] > 0.5f;
        pulse = Math.max(0f, pulse - dt);
        boolean down = interactive && (okHeld || pulse > 0f);
        press = down ? Math.min(1f, press + dt / 0.07f) : Math.max(0f, press - dt / 0.18f);
        float grow = 1f + PRESS_SCALE * press;

        // 形狀大小
        float bw = p[Settings.WIDTH] * dpr * 0.5f, bh = p[Settings.HEIGHT] * dpr * 0.5f;
        float small = Math.min(bw, bh) * 0.62f;
        hw[0] = bw;
        hh[0] = bh;
        hw[1] = small * 1.25f;
        hh[1] = small;

        // 位置：固定（滑順地移到指定位置）或 DVD 式彈跳
        boolean fixed = p[Settings.MOTION] > 0.5f;
        if (fixed) {
            float tx = hw[0] + p[Settings.POS_X] * 0.01f * Math.max(0f, W - 2f * hw[0]);
            float ty = hh[0] + p[Settings.POS_Y] * 0.01f * Math.max(0f, H - 2f * hh[0]);
            float k = 1f - (float) Math.exp(-dt / 0.12f);
            cx[0] += (tx - cx[0]) * k;
            cy[0] += (ty - cy[0]) * k;
            if (Math.abs(tx - cx[0]) < 0.05f) cx[0] = tx;
            if (Math.abs(ty - cy[0]) < 0.05f) cy[0] = ty;
        }
        float speed = p[Settings.SPEED] * dpr;
        float right = W * (1f - rightInset);
        boolean bounced = false;
        for (int i = fixed ? 1 : 0; i < count; i++) {
            float sp = speed * (i == 0 ? 1f : 1.4f);
            cx[i] += dx[i] * sp * dt;
            cy[i] += dy[i] * sp * dt;
            float xmin = hw[i], xmax = Math.max(xmin, right - hw[i]);
            float ymin = hh[i], ymax = Math.max(ymin, H - hh[i]);
            if (cx[i] < xmin && dx[i] < 0) { dx[i] = -dx[i]; bounced = true; }
            if (cx[i] > xmax && dx[i] > 0) { dx[i] = -dx[i]; bounced = true; }
            if (cy[i] < ymin && dy[i] < 0) { dy[i] = -dy[i]; bounced = true; }
            if (cy[i] > ymax && dy[i] > 0) { dy[i] = -dy[i]; bounced = true; }
        }
        if (bounced && interactive) pulse = 0.14f;

        // 海報牆以外的背景：先畫進一張和螢幕一樣大的貼圖（只畫玻璃附近），玻璃從那張取樣，座標就是螢幕座標
        bgStyle = Math.round(p[Settings.BG]);
        final boolean wallBg = bgStyle == Backdrop.WALL;
        if (!wallBg) {
            backdrop.update(bgStyle, dt, ws, p[Settings.HUE], cx[0] / W, cy[0] / H, bounced);
            nx[0] = 1f / W; nx[1] = 0f; nx[2] = 0f;
            ny[0] = 0f; ny[1] = 1f / H; ny[2] = 0f;
            wc[0] = 0f; wc[1] = 0f; wc[2] = 1f;
        }

        // 色調
        int toneMode = Math.round(p[Settings.TONE]);
        if (toneMode == 2) {
            if (!toneInit || now - lastProbeNs > 150_000_000L) {
                lastProbeNs = now;
                float l = probeLuma();
                if (!toneInit) toneDark = l < (TONE_TO_DARK + TONE_TO_LIGHT) * 0.5f;
                else if (!toneDark && l < TONE_TO_DARK) toneDark = true;
                else if (toneDark && l > TONE_TO_LIGHT) toneDark = false;
                if (!toneInit) toneMix = toneDark ? 1f : 0f;
                toneInit = true;
            }
            float goal = toneDark ? 1f : 0f;
            toneMix += (goal - toneMix) * (1f - (float) Math.exp(-dt / 0.073f));
            if (Math.abs(goal - toneMix) < 0.004f) toneMix = goal;
        } else {
            toneInit = false;
            toneMix = toneMode == 1 ? 1f : 0f;
        }

        // 網格的原點：單片用玻璃中心（形狀不變就不必重建），兩片用兩者的中點
        float gcx = count == 1 ? cx[0] : (cx[0] + cx[1]) * 0.5f, gcy = count == 1 ? cy[0] : (cy[0] + cy[1]) * 0.5f;
        boolean perCorner = p[Settings.CORNERS] > 0.5f;
        GlassMesh m = mesh;
        m.count = count;
        java.util.Arrays.fill(m.shape, 0f);
        java.util.Arrays.fill(m.corner, 0f);
        for (int i = 0; i < count; i++) {
            float w2 = hw[i] * grow, h2 = hh[i] * grow;
            m.shape[i * 4] = Math.round(cx[i] - gcx);       // 取整：兩片的相對位置沒變時不重建
            m.shape[i * 4 + 1] = Math.round(cy[i] - gcy);
            m.shape[i * 4 + 2] = w2;
            m.shape[i * 4 + 3] = h2;
            float lim = Math.min(w2, h2);
            for (int k = 0; k < 4; k++) {
                float r = (perCorner ? p[Settings.R_TL + k] : p[Settings.RADIUS]) * dpr;
                m.corner[i * 4 + k] = Math.min(r, lim);
            }
        }
        int tint = Settings.TINT_COLORS[clampI(Math.round(p[Settings.TINT]), 0, Settings.TINT_COLORS.length - 1)];
        float tr = ((tint >> 16) & 255) / 255f, tg = ((tint >> 8) & 255) / 255f, tb = (tint & 255) / 255f;
        float ta = (tint >>> 24) == 0 ? 0f : Math.max(0f, Math.min(1f, p[Settings.TINT_AMT]));
        float frost = p[Settings.FROST];
        double la = Math.toRadians(p[Settings.LIGHT]);
        m.merge = count > 1 ? p[Settings.MERGE] * dpr : 0f;
        m.bezel = p[Settings.BEZEL] * dpr;
        m.depth = p[Settings.DEPTH] * dpr;
        m.dpr = dpr;
        m.ior = p[Settings.IOR];
        m.profile = p[Settings.PROFILE];
        m.tone = toneMix;
        m.shine = p[Settings.SHINE];
        m.lightX = (float) Math.sin(la);
        m.lightY = (float) -Math.cos(la);
        m.wash = p[Settings.WASH];
        m.frost = frost;
        m.tintA = ta;
        m.tr = tr;
        m.tg = tg;
        m.tb = tb;
        m.press = press;
        m.pressR = Math.max(hw[0], hh[0]) * 2f * 0.6f;
        long buildStart = System.nanoTime();
        boolean rebuilt = m.update();
        buildNs += System.nanoTime() - buildStart;
        if (rebuilt) {
            statBuf.position(0);
            statBuf.put(m.stat, 0, m.vcount * GlassMesh.STAT);
            idxBuf.position(0);
            idxBuf.put(m.idx, 0, m.icount);
        }
        if (count > 1) {   // 原點取整造成的小數差補回來
            gcx = cx[0] - m.shape[0];
            gcy = cy[0] - m.shape[1];
        }

        // 每格：把網格放到螢幕上，並把折射位移換成三組貼圖座標（紅光偏折比藍光少）
        float disp = p[Settings.DISPERSION];
        float kr = 1f + disp, kb = 1f - disp, iW = 1f / W, iH = 1f / H;
        float bx0 = 1e9f, by0 = 1e9f, bx1 = -1e9f, by1 = -1e9f;
        final float[] d = dyn;
        for (int v = 0, o = 0; v < m.vcount; v++, o += DYN) {
            float x = gcx + m.lx[v], y = gcy + m.ly[v], sx = m.sx[v], sy = m.sy[v];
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
        dynBuf.position(0);
        dynBuf.put(d, 0, m.vcount * DYN);
        long cpuDone = System.nanoTime();
        cpuNs += cpuDone - now;

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        final int srcTex = wallBg ? wallTex : scene.tex;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
        for (int i = 2; i < 7; i++) GLES20.glDisableVertexAttribArray(i);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glEnableVertexAttribArray(1);

        // 霧面：整面牆畫到 1/4 解析度，再做兩次可分離模糊（只算玻璃附近）
        if (frost > 0.001f) {
            float sigma = Math.max(p[Settings.BLUR] * dpr, 0.5f);
            float reach = m.bezel * 2f + sigma * 4f + 8f;
            int sx = clampI((int) Math.floor((bx0 - reach) / 4f), 0, q0.w);
            int sy = clampI((int) Math.floor((by0 - reach) / 4f), 0, q0.h);
            int ex = clampI((int) Math.ceil((bx1 + reach) / 4f), 0, q0.w);
            int ey = clampI((int) Math.ceil((by1 + reach) / 4f), 0, q0.h);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(sx, sy, Math.max(1, ex - sx), Math.max(1, ey - sy));

            bind(q0);
            if (wallBg) drawWall(-1f);
            else backdrop.draw(-1f);

            GLES20.glDisableVertexAttribArray(1);
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
            float stepTexels = (2f * sigma / 4f) / 6f;
            GLES20.glUseProgram(blurProg.id);
            GLES20.glUniform1i(blurProg.u("uTex"), 0);
            rect(blurProg, 0, 0, W, H, -1f);
            bind(q1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, q0.tex);
            GLES20.glUniform2f(blurProg.u("uStep"), stepTexels / q0.w, 0f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            bind(q0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, q1.tex);
            GLES20.glUniform2f(blurProg.u("uStep"), 0f, stepTexels / q0.h);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
            GLES20.glEnableVertexAttribArray(1);
        }

        // 給玻璃取樣的那一份背景：只畫玻璃加上折射最遠會取到的範圍
        if (!wallBg) {
            float reach = m.bezel * 2f * (1f + disp) + 8f;
            int sx = clampI((int) Math.floor(bx0 - reach), 0, W), sy = clampI((int) Math.floor(by0 - reach), 0, H);
            int ex = clampI((int) Math.ceil(bx1 + reach), 0, W), ey = clampI((int) Math.ceil(by1 + reach), 0, H);
            bind(scene);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(sx, sy, Math.max(1, ex - sx), Math.max(1, ey - sy));
            backdrop.draw(-1f);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }

        // 背景
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, W, H);
        if (wallBg) drawWall(1f);
        else backdrop.draw(1f);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);

        // 玻璃網格
        Prog g = frost > 0.001f ? meshFrostProg : meshProg;
        GLES20.glUseProgram(g.id);
        GLES20.glUniform1i(g.u("uWall"), 0);
        if (frost > 0.001f) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, q0.tex);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glUniform1i(g.u("uBlur"), 1);
        }
        // 飽和度與染色合成一個 3×3 矩陣加位移（兩者對顏色都是線性的）
        float sat = p[Settings.SATURATION];
        float keep = 1f - 0.88f * ta;
        float[] lumaW = {0.2126f, 0.7152f, 0.0722f}, tintC = {tr, tg, tb};
        for (int row = 0; row < 3; row++) {
            float rc = keep * (1f - sat) + ta * (0.4f * tintC[row] - 0.12f);
            for (int col = 0; col < 3; col++) {
                colorM[col * 3 + row] = rc * lumaW[col] + (row == col ? keep * sat : 0f);
            }
        }
        GLES20.glUniformMatrix3fv(g.u("uM"), 1, false, colorM, 0);
        GLES20.glUniform3f(g.u("uOff"), 0.72f * ta * tr, 0.72f * ta * tg, 0.72f * ta * tb);

        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        for (int i = 2; i < 7; i++) GLES20.glEnableVertexAttribArray(i);
        int stride = DYN * 4;
        dynBuf.position(0);
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, stride, dynBuf);
        for (int i = 0; i < 4; i++) {
            dynBuf.position(3 + i * 2);
            GLES20.glVertexAttribPointer(1 + i, 2, GLES20.GL_FLOAT, false, stride, dynBuf);
        }
        int sstride = GlassMesh.STAT * 4;
        statBuf.position(0);
        GLES20.glVertexAttribPointer(5, 4, GLES20.GL_FLOAT, false, sstride, statBuf);
        statBuf.position(4);
        GLES20.glVertexAttribPointer(6, 2, GLES20.GL_FLOAT, false, sstride, statBuf);
        idxBuf.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, m.icount, GLES20.GL_UNSIGNED_SHORT, idxBuf);
        for (int i = 1; i < 7; i++) GLES20.glDisableVertexAttribArray(i);

        // 玻璃上的字
        float lh = 34f * dpr, lw = lh * 4f;
        if (p[Settings.LABEL] < 0.5f && hh[0] * 2f > lh * 1.6f && hw[0] * 2f > lw * 1.15f) {
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glUseProgram(labelProg.id);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, labelTex);
            GLES20.glUniform1i(labelProg.u("uTex"), 0);
            float c = 0.07f + 0.93f * toneMix;
            GLES20.glUniform4f(labelProg.u("uColor"), c, c, c, 0.92f);
            rect(labelProg, cx[0] - lw * grow * 0.5f, cy[0] - lh * grow * 0.5f, lw * grow, lh * grow, 1f);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }
        drawPanel(dt);
        GLES20.glDisable(GLES20.GL_BLEND);
        drawNs += System.nanoTime() - cpuDone;
    }

    /** 設定面板：內容有變才重新上傳；顯示與隱藏是淡入淡出加一點橫移。混色已開啟、屬性 0 可用。 */
    private void drawPanel(float dt) {
        Bitmap bmp = panelBmp;
        if (bmp == null) return;
        float goal = panelShown ? 1f : 0f;
        panelA += (goal - panelA) * (1f - (float) Math.exp(-dt / 0.07f));
        if (Math.abs(goal - panelA) < 0.004f) panelA = goal;
        if (panelA <= 0f) return;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex);
        if (panelDirty) {
            panelDirty = false;
            synchronized (panelLock) {
                if (panelTex == 0 || bmp.getWidth() != panelTexW || bmp.getHeight() != panelTexH) {
                    if (panelTex == 0) {
                        int[] id = new int[1];
                        GLES20.glGenTextures(1, id, 0);
                        panelTex = id[0];
                    }
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, panelTex);
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                    panelTexW = bmp.getWidth();
                    panelTexH = bmp.getHeight();
                } else {
                    GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp);
                }
            }
        }
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glUseProgram(panelProg.id);
        GLES20.glUniform1i(panelProg.u("uTex"), 0);
        GLES20.glUniform1f(panelProg.u("uAlpha"), panelA);
        rect(panelProg, panelX * W + (1f - panelA) * panelW * W * 0.25f, panelY * H, panelW * W, panelH * H, 1f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /** 整個畫面的海報牆：四個角的位置與貼圖座標由 CPU 算，透視交給齊次座標內插。 */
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
        GLES20.glUseProgram(texProg.id);
        GLES20.glUniform1i(texProg.u("uWall"), 0);
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 0, wallPos);
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, wallUv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /** 玻璃後方的平均亮度：在 CPU 上對低解析度亮度圖取 8×8 個點。 */
    private float probeLuma() {
        if (bgStyle != Backdrop.WALL) return backdrop.luma();
        float sum = 0f;
        for (int j = 0; j < 8; j++) {
            for (int i = 0; i < 8; i++) {
                float x = cx[0] + hw[0] * ((i + 0.5f) / 4f - 1f), y = cy[0] + hh[0] * ((j + 0.5f) / 4f - 1f);
                float iw = 1f / (wc[0] * x + wc[1] * y + wc[2]);
                float u = (nx[0] * x + nx[1] * y + nx[2]) * iw, v = (ny[0] * x + ny[1] * y + ny[2]) * iw;
                u -= Math.floor(u);
                v -= Math.floor(v);
                sum += luma[Math.min(LUMA_N - 1, (int) (v * LUMA_N)) * LUMA_N + Math.min(LUMA_N - 1, (int) (u * LUMA_N))];
            }
        }
        return sum / 64f;
    }

    // ---------------------------------------------------------------- helpers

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
