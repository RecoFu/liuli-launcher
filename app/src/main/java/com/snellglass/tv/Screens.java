package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 全版面的頁：天氣（左邊選中的那一天那個時段、右邊 8 日預報）與月曆（左邊月曆、右邊選中那一天的農民曆）。
 * 蓋在一整片霧玻璃上，內容用 Canvas 畫成一張貼圖，按了鍵才重畫。座標單位 dp（畫的時候乘 l.u）。
 */
final class Screens {
    private static final int WHITE = 0xFFFFFFFF, SOFT = 0xD9FFFFFF, FAINT = 0x99FFFFFF, DIM = 0x66FFFFFF, GOLD = 0xFFFFD99A, BLUE = 0xFF9CCBFF;
    private static final String[] WEEK = {"日", "一", "二", "三", "四", "五", "六"}, WEEK_FULL = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};

    /** 背景執行緒畫圖用的東西（不碰繪圖執行緒的 Paint）。 */
    static final class Ctx {
        final float u;
        final Typeface[] faces;

        Ctx(float u, Typeface[] faces) {
            this.u = u;
            this.faces = faces;
        }
    }

    /**
     * 一頁分兩層貼圖：0＝不常變的底、1＝跟著選取變的那一塊。兩層都在背景執行緒用 CPU 畫，繪圖執行緒只上傳、貼圖；
     * 選取框不在貼圖裡，由 GL 直接畫、用彈簧移動，所以按鍵那一格不做任何點陣化。
     */
    abstract static class Full {
        boolean dirtyBase = true, dirtyDetail = true;
        /** 背景算好了新資料（農民曆），兩層都要重畫。 */
        volatile boolean stale;

        void all() {
            dirtyBase = dirtyDetail = true;
        }

        /** 按鍵換頁也要有滑動感：設成 ±1，Host 會讓 [slideLayer] 那一層往反方向滑出去、新的從另一邊滑進來（kickH＝左右）。 */
        int kickDir;
        boolean kickH;

        void open(Launcher l) {
        }

        /** 繪圖執行緒：把目前狀態拍成一份不會再變的快照，交給背景執行緒畫。 */
        abstract Object snap(Launcher l);

        /** 第 0 層的位置（dp）；null＝整個畫面。小一點，上傳貼圖就快一點。 */
        float[] baseRect() {
            return null;
        }

        /** 第 1 層的位置（dp：x, y, w, h）。 */
        abstract float[] detailRect();

        abstract void paint(Canvas c, Ctx l, Object snap, int layer);

        /** 選取框（dp：x, y, w, h, 圓角）；回傳有幾個。 */
        abstract int sels(Launcher l, float[][] out);

        /** 方向鍵；回傳 false＝撞牆。 */
        abstract boolean move(int dx, int dy);

        void ok() {
        }

        /** 返回鍵：true＝這一頁自己處理了（例如從內文退回列表），不要關掉整頁。 */
        boolean back() {
            return false;
        }

        /** 滾輪：dir −1 往上、+1 往下。 */
        void wheel(int dir) {
            move(0, dir);
        }

        /** 指標點在 (x, y)（dp）。 */
        void tap(Launcher l, float x, float y) {
        }

        /** 手指滑過一段：往左滑 dx=+1（看後面的）、往上滑 dy=+1。 */
        void swipe(int dx, int dy) {
            move(dx, dy);
        }

        /** true＝按住上下拖的時候整頁跟著手走，放開才用 [wheel] 換頁（農民曆換月）；false＝每滑一段叫一次 [swipe]。 */
        boolean slides() {
            return false;
        }

        /** 跟手滑動時動的是哪一層：0＝底（農民曆的月曆）、1＝跟著選取變的那一塊（天氣左邊那一天）。 */
        int slideLayer() {
            return 0;
        }

        /** 第 i 個選取框要不要跟著那一層一起滑。 */
        boolean selSlides(int i, boolean horiz) {
            return true;
        }

        /** 左右滑的時候，這條線（dp）以下的部分留在原地不動；0＝整層一起動。 */
        float slideSplit() {
            return 0f;
        }

        /** 往 dir 還有沒有下一頁；沒有的話拖起來變重、放開彈回去。 */
        boolean canSlide(int dir) {
            return true;
        }

        /** 從 (x, y) 開始的左右拖曳是不是「手指到哪選到哪」的一排（天氣的八個時段）。 */
        boolean scrubs(float x, float y) {
            return false;
        }

        void scrub(float x) {
        }

        /** 從 (x, y) 開始的左右拖曳是不是「每滑一段換一格」（天氣上半那一塊：換前後時段）。 */
        boolean hsteps(float x, float y) {
            return false;
        }

        /** 左右往 dir 還有沒有下一格。 */
        boolean canStep(int dir) {
            return true;
        }
    }

    static void set(float[] o, float x, float y, float w, float h, float rad) {
        o[0] = x;
        o[1] = y;
        o[2] = w;
        o[3] = h;
        o[4] = rad;
    }

    // P、R 給 icon 用（它自己上鎖，主畫面的小圖示也會叫）；其他只在背景執行緒用
    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG), PB = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF R = new RectF(), RB = new RectF();
    private static final TextPaint TP = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);

    private static float ct(Canvas c, Ctx g, String s, float x, float top, float size, int face, int color, Paint.Align align, float maxW) {
        if (s == null || s.isEmpty()) return 0f;
        float u = g.u;
        TP.setTypeface(g.faces[face]);
        TP.setTextSize(size * u);
        TP.setColor(color);
        TP.setTextAlign(align);
        if (maxW > 0f) s = TextUtils.ellipsize(s, TP, maxW * u, TextUtils.TruncateAt.END).toString();
        c.drawText(s, x * u, top * u - TP.getFontMetrics().ascent, TP);
        return TP.measureText(s) / u;
    }

    private static void box(Canvas c, Ctx l, float x, float y, float w, float h, float rad, int color, boolean stroke) {
        float u = l.u;
        PB.setShader(null);
        PB.setColor(color);
        PB.setStyle(stroke ? Paint.Style.STROKE : Paint.Style.FILL);
        PB.setStrokeWidth(1.6f * u);
        RB.set(x * u, y * u, (x + w) * u, (y + h) * u);
        c.drawRoundRect(RB, rad * u, rad * u, PB);
        PB.setStyle(Paint.Style.FILL);
    }

    // ------------------------------------------------------------------ 背景畫圖＋GL 貼圖

    static final class Host {
        private final Object lock = new Object();
        private final Object[] token = {new Object(), new Object()};
        private final Bitmap[] work = new Bitmap[2], ready = new Bitmap[2];
        private final Full[] readyFor = new Full[2], shownFor = new Full[2];
        private final int[] readySeq = new int[2], shownSeq = new int[2];
        private final float[][] readyRect = new float[2][], shownRect = new float[2][];
        private final GlassRenderer.Tex[] tex = new GlassRenderer.Tex[2], selTex = new GlassRenderer.Tex[2];
        private final Launcher.Spring[] sx = new Launcher.Spring[2], sy = new Launcher.Spring[2];
        private final float[][] sel = new float[2][5];
        private final float[] selW = new float[2], selH = new float[2];
        private final boolean[] selLive = new boolean[2];
        private int selN, seq;
        private float readyA;
        private Full last;
        // 跟手滑動：第 0 層和選取框一起上下位移（dp），離原位越遠越淡。放開後舊的一頁繼續滑出去，新的一頁畫好了才從另一邊滑進來
        private final Launcher.Spring slide = new Launcher.Spring(240f, 0.92f);
        private boolean slideHeld, slideWait, slideH;
        private int slideSeq;
        private float slideIn, slideT;

        /** 按住拖曳中：位移直接跟著手指（dp）。 */
        void slideDrag(float dy, boolean horiz) {
            slideH = horiz;
            slideHeld = true;
            slideWait = false;
            slide.snap(dy);
        }

        /** 放開：拖得夠遠或甩得夠快就換頁，不然彈回原位。[vel] dp／秒。 */
        void slideEnd(Full full, float dy, float vel) {
            if (!slideHeld) return;
            slideHeld = false;
            int dir = dy < -48f || (dy < -10f && vel < -500f) ? 1 : dy > 48f || (dy > 10f && vel > 500f) ? -1 : 0;
            if (dir != 0 && !(slideH ? full.canStep(dir) : full.canSlide(dir))) dir = 0;
            slide.v = vel;
            if (dir == 0) {
                slide.to = 0f;
                return;
            }
            if (slideH) full.swipe(dir, 0);
            else full.wheel(dir);
            slideWait = true;
            slideSeq = seq;
            slideT = 0f;
            slideIn = dir * 110f;
            slide.to = -dir * 190f;
        }
        private Handler h;

        Host() {
            for (int i = 0; i < 2; i++) {
                sx[i] = new Launcher.Spring(520f, 0.74f);
                sy[i] = new Launcher.Spring(520f, 0.74f);
            }
        }

        private void request(final int layer, final Full full, Launcher l, final int W, final int H, final float u) {
            if (h == null) {
                HandlerThread t = new HandlerThread("raster");
                t.start();
                h = new Handler(t.getLooper());
            }
            final Object s = full.snap(l);
            final int q = ++seq;
            final Ctx g = new Ctx(u, l.faces);
            final float[] rc = layer == 1 ? full.detailRect() : full.baseRect() != null ? full.baseRect() : new float[]{0f, 0f, W / u, H / u};
            h.removeCallbacksAndMessages(token[layer]);       // 還沒畫的舊要求不用畫了
            h.postAtTime(() -> {
                int bw = (int) Math.ceil(rc[2] * u), bh = (int) Math.ceil(rc[3] * u);
                Bitmap b = work[layer];
                if (b == null || b.getWidth() != bw || b.getHeight() != bh) b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                else b.eraseColor(0);
                Canvas c = new Canvas(b);
                c.translate(-rc[0] * u, -rc[1] * u);
                try {
                    full.paint(c, g, s, layer);
                } catch (Throwable e) {
                    android.util.Log.w("SnellGlass", "full paint", e);
                }
                synchronized (lock) {
                    work[layer] = ready[layer];
                    ready[layer] = b;
                    readyFor[layer] = full;
                    readySeq[layer] = q;
                    readyRect[layer] = rc;
                }
            }, token[layer], SystemClock.uptimeMillis());
        }

        /** 離開前景：放掉全版面頁的大圖（每張一個畫面大）與貼圖；下次開頁時重畫。 */
        void trim(GlassRenderer r) {
            if (h != null) h.removeCallbacksAndMessages(null);
            synchronized (lock) {
                for (int i = 0; i < 2; i++) {
                    work[i] = null;
                    ready[i] = null;
                    readyFor[i] = null;
                    shownFor[i] = null;
                    r.free(tex[i]);
                    tex[i] = null;
                }
            }
            if (last != null) last.stale = true;
            last = null;
        }

        /** 繪圖執行緒，每格。 */
        void update(float dt, Full full, Launcher l, GlassRenderer r, int W, int H, float u) {
            if (full == null) return;
            if (full != last) {
                last = full;
                readyA = 0f;
                slide.snap(0f);
                slideHeld = slideWait = false;
                selLive[0] = selLive[1] = false;
            }
            if (full.stale) {
                full.stale = false;
                full.all();
            }
            for (int i = 0; i < 2; i++) {
                if (tex[i] != null && tex[i].epoch != r.epoch) {      // 換了 GL 環境：貼圖沒了，重來
                    tex[i] = null;
                    shownFor[i] = null;
                    full.all();
                }
            }
            if (full.kickDir != 0) {                 // 要在 request 之前：slideSeq 記的是「舊的那一張」
                if (!slideHeld) {
                    slideH = full.kickH;
                    slideWait = true;
                    slideSeq = seq;
                    slideT = 0f;
                    slideIn = full.kickDir * 46f;
                    slide.to = -full.kickDir * 70f;
                }
                full.kickDir = 0;
            }
            if (full.dirtyBase) request(0, full, l, W, H, u);
            if (full.dirtyDetail) request(1, full, l, W, H, u);
            full.dirtyBase = full.dirtyDetail = false;
            synchronized (lock) {
                for (int i = 0; i < 2; i++) {
                    if (readyFor[i] != full || ready[i] == null || (shownFor[i] == full && shownSeq[i] == readySeq[i])) continue;
                    if (tex[i] == null) tex[i] = r.tex(ready[i]);
                    else r.upload(tex[i], ready[i]);
                    shownFor[i] = full;
                    shownSeq[i] = readySeq[i];
                    shownRect[i] = readyRect[i];
                    break;                                              // 一格只上傳一張
                }
            }
            if (!slideHeld) slide.step(dt);
            if (slideWait) {
                slideT += dt;
                int k = full.slideLayer();
                if ((shownFor[k] == full && shownSeq[k] > slideSeq) || slideT > 0.8f) {      // 新的一頁上傳好了：從另一邊滑進來
                    slideWait = false;
                    slide.snap(slideIn);
                    slide.to = 0f;
                }
            }
            boolean have = shownFor[0] == full && shownFor[1] == full;
            readyA = Math.max(0f, Math.min(1f, readyA + (have ? dt * 7f : -dt * 7f)));
            // 選取框
            selN = full.sels(l, sel);
            for (int i = 0; i < 2; i++) {
                if (i >= selN) {
                    selLive[i] = false;
                    continue;
                }
                float[] s = sel[i];
                sx[i].to = s[0];
                sy[i].to = s[1];
                if (!selLive[i]) {
                    sx[i].snap(s[0]);
                    sy[i].snap(s[1]);
                    selLive[i] = true;
                }
                sx[i].step(dt);
                sy[i].step(dt);
                if (selTex[i] == null || selTex[i].epoch != r.epoch || selW[i] != s[2] * u || selH[i] != s[3] * u) {
                    r.free(selTex[i]);
                    selW[i] = s[2] * u;
                    selH[i] = s[3] * u;
                    Bitmap b = Bitmap.createBitmap(Math.max(2, Math.round(selW[i])), Math.max(2, Math.round(selH[i])), Bitmap.Config.ARGB_8888);
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setColor(0x34FFFFFF);
                    new Canvas(b).drawRoundRect(new RectF(0f, 0f, b.getWidth(), b.getHeight()), s[4] * u, s[4] * u, p);
                    selTex[i] = r.tex(b);
                    b.recycle();
                }
            }
        }

        /** 繪圖執行緒：fo＝進場進度，kick＝撞牆的位移（px）。 */
        void draw(Full full, GlassRenderer r, float fo, float kick, float u) {
            float e = fo * fo * (3f - 2f * fo), a = e * readyA, oy = (1f - e) * 20f * u;
            float sl = slide.x * u, sa = a * Math.max(0f, 1f - Math.abs(slide.x) / 150f);
            int sk = full.slideLayer();
            float slx = slideH ? sl : 0f, sly = slideH ? 0f : sl;
            for (int i = 0; i < selN; i++) {
                if (selTex[i] == null) continue;
                // 布丁：順著移動的方向拉長、另一個方向變瘦
                float kx = Math.min(0.22f, Math.abs(sx[i].v) * 0.00045f), ky = Math.min(0.22f, Math.abs(sy[i].v) * 0.00045f);
                float w = selW[i] * (1f + kx - ky * 0.5f), hh = selH[i] * (1f + ky - kx * 0.5f);
                boolean ss = full.selSlides(i, slideH);
                r.sprite(selTex[i], sx[i].x * u + kick + (ss ? slx : 0f) + (selW[i] - w) * 0.5f, sy[i].x * u + oy + (ss ? sly : 0f) + (selH[i] - hh) * 0.5f, w, hh, ss ? sa : a);
            }
            for (int i = 0; i < 2; i++) {
                if (tex[i] == null || shownFor[i] != full || shownRect[i] == null) continue;
                float cut = i == sk && slideH ? full.slideSplit() * u + oy : 0f;
                if (cut > 0f && sl != 0f) {             // 上半跟著手走、下半留在原地：同一張貼圖用裁切畫兩次
                    r.clip(-r.OX, -r.OY, r.W, r.OY + cut);
                    r.sprite(tex[i], shownRect[i][0] * u + kick + slx, shownRect[i][1] * u + oy, tex[i].w, tex[i].h, sa);
                    r.clip(-r.OX, cut, r.W, r.H);
                    r.sprite(tex[i], shownRect[i][0] * u + kick, shownRect[i][1] * u + oy, tex[i].w, tex[i].h, a);
                    r.clip(0f, 0f, 0f, 0f);
                    continue;
                }
                r.sprite(tex[i], shownRect[i][0] * u + kick + (i == sk ? slx : 0f), shownRect[i][1] * u + oy + (i == sk ? sly : 0f), tex[i].w, tex[i].h, i == sk ? sa : a);
            }
        }
    }

    // ------------------------------------------------------------------ 天氣圖示

    /** 畫一個天氣圖示，中心 (cx, cy)、大小 s（都是像素）。 */
    static synchronized void icon(Canvas c, int kind, boolean day, float cx, float cy, float s, int alpha) {
        Paint p = P;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        float r = s * 0.5f;
        boolean cloud = kind != Weather.CLEAR && kind != Weather.FOG;
        boolean sunBehind = kind == Weather.PARTLY;
        if (kind == Weather.CLEAR || sunBehind) {
            float sx = sunBehind ? cx + r * 0.28f : cx, sy = sunBehind ? cy - r * 0.3f : cy, sr = sunBehind ? r * 0.36f : r * 0.42f;
            if (day) {
                p.setColor(0xFFFFD25A);
                p.setAlpha(alpha);
                c.drawCircle(sx, sy, sr, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.06f);
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                    c.drawLine(sx + cs * sr * 1.4f, sy + sn * sr * 1.4f, sx + cs * sr * 1.8f, sy + sn * sr * 1.8f, p);
                }
                p.setStyle(Paint.Style.FILL);
            } else {
                // 月亮：圓減掉偏一邊的圓
                Path m = new Path(), cut = new Path();
                m.addCircle(sx, sy, sr * 1.15f, Path.Direction.CW);
                cut.addCircle(sx + sr * 0.55f, sy - sr * 0.3f, sr * 1.0f, Path.Direction.CW);
                m.op(cut, Path.Op.DIFFERENCE);
                p.setColor(0xFFE8E4C8);
                p.setAlpha(alpha);
                c.drawPath(m, p);
            }
        }
        if (cloud) {
            float by = cy + (kind == Weather.PARTLY || kind == Weather.CLOUDY ? r * 0.3f : r * 0.02f), cw = r * 1.5f;
            p.setColor(kind == Weather.THUNDER || kind == Weather.RAIN ? 0xFFC9D2E0 : 0xFFF2F5FA);
            p.setAlpha(alpha);
            c.drawCircle(cx - cw * 0.28f, by - r * 0.1f, r * 0.3f, p);
            c.drawCircle(cx + cw * 0.05f, by - r * 0.3f, r * 0.4f, p);
            c.drawCircle(cx + cw * 0.36f, by - r * 0.06f, r * 0.27f, p);
            R.set(cx - cw * 0.5f, by - r * 0.12f, cx + cw * 0.56f, by + r * 0.24f);
            c.drawRoundRect(R, r * 0.18f, r * 0.18f, p);
            float dy = by + r * 0.42f;
            p.setStrokeCap(Paint.Cap.ROUND);
            if (kind == Weather.RAIN || kind == Weather.DRIZZLE || kind == Weather.THUNDER) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.055f);
                p.setColor(0xFF8EC5FF);
                p.setAlpha(alpha);
                int n = kind == Weather.DRIZZLE ? 2 : 3;
                for (int i = 0; i < n; i++) {
                    float x = cx + (i - (n - 1) * 0.5f) * r * 0.5f;
                    if (kind == Weather.THUNDER && i == 1) continue;
                    c.drawLine(x + r * 0.08f, dy, x - r * 0.08f, dy + r * (kind == Weather.DRIZZLE ? 0.2f : 0.36f), p);
                }
                p.setStyle(Paint.Style.FILL);
                if (kind == Weather.THUNDER) {
                    Path b = new Path();
                    b.moveTo(cx + r * 0.1f, dy - r * 0.12f);
                    b.lineTo(cx - r * 0.16f, dy + r * 0.22f);
                    b.lineTo(cx + r * 0.02f, dy + r * 0.22f);
                    b.lineTo(cx - r * 0.1f, dy + r * 0.56f);
                    b.lineTo(cx + r * 0.22f, dy + r * 0.1f);
                    b.lineTo(cx + r * 0.04f, dy + r * 0.1f);
                    b.close();
                    p.setColor(0xFFFFD25A);
                    p.setAlpha(alpha);
                    c.drawPath(b, p);
                }
            } else if (kind == Weather.SNOW) {
                p.setColor(0xFFFFFFFF);
                p.setAlpha(alpha);
                for (int i = 0; i < 3; i++) c.drawCircle(cx + (i - 1) * r * 0.5f, dy + r * (i == 1 ? 0.3f : 0.12f), s * 0.045f, p);
            }
        }
        if (kind == Weather.FOG) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(s * 0.07f);
            p.setColor(0xFFE4E9F0);
            p.setAlpha(alpha);
            for (int i = 0; i < 4; i++) {
                float y = cy + (i - 1.5f) * r * 0.36f, w = r * (i % 2 == 0 ? 0.7f : 0.9f);
                c.drawLine(cx - w, y, cx + w, y, p);
            }
            p.setStyle(Paint.Style.FILL);
        }
        p.setAlpha(255);
    }

    // ------------------------------------------------------------------ 天氣

    static final class WeatherScreen extends Full {
        int day, slot;
        private int days;
        private static final float X = 70f, LW = 500f, RX = 620f, RW = 280f;

        private static final class Snap {
            Weather.Now n;
            int day, slot;
            boolean online;
        }

        private static int nowSlot() {
            return Calendar.getInstance().get(Calendar.HOUR_OF_DAY) / 3;
        }

        @Override
        void open(Launcher l) {
            day = 0;
            slot = nowSlot();
            all();
        }

        @Override
        Object snap(Launcher l) {
            Snap s = new Snap();
            s.n = l.now;
            days = s.n == null ? 0 : s.n.days;
            if (days > 0 && day >= days) day = days - 1;
            s.day = day;
            s.slot = slot;
            s.online = l.online;
            return s;
        }

        @Override
        float[] detailRect() {
            return new float[]{X - 10f, 30f, LW + 30f, 456f};
        }

        private static float rowH(Weather.Now n) {
            return Math.min(54f, 430f / n.days);
        }

        @Override
        int sels(Launcher l, float[][] o) {
            Weather.Now n = l.now;
            if (n == null || n.days == 0) return 0;
            float rh = rowH(n), cw = LW / 8f;
            set(o[0], RX - 14f, 78f + Math.min(day, n.days - 1) * rh, RW + 28f, rh - 4f, 14f);
            set(o[1], X + slot * cw + 2f, 356f, cw - 4f, 118f, 14f);
            return 2;
        }

        @Override
        void tap(Launcher l, float x, float y) {
            Weather.Now n = l.now;
            if (n == null || n.days == 0) return;
            float rh = rowH(n), cw = LW / 8f;
            if (x >= RX - 14f && x <= RX + RW + 14f && y >= 78f && y < 78f + n.days * rh) day = (int) ((y - 78f) / rh);
            else if (x >= X && x < X + LW && y >= 356f && y <= 474f) slot = Math.max(0, Math.min(7, (int) ((x - X) / cw)));
            else return;
            dirtyDetail = true;
        }

        @Override
        boolean move(int dx, int dy) {
            int nd = day + dy, ns = slot + dx;
            if (ns < 0 || ns > 7 || nd < 0 || nd > 15) return false;
            day = nd;
            slot = ns;
            dirtyDetail = true;
            return true;
        }

        // 按住上下拖：左邊那一天的內容跟著手走，放開才換日（往上＝後一天，跟滾輪同方向）；右邊的日期列表不動，選取框自己移過去
        @Override
        boolean slides() {
            return true;
        }

        @Override
        int slideLayer() {
            return 1;
        }

        @Override
        boolean selSlides(int i, boolean horiz) {
            return i == 1 && !horiz;
        }

        // 左右滑換時段：只有上半（大溫度、各項數值）跟著走；下面那排時段是控制項，留在原地，選取框自己移過去
        @Override
        float slideSplit() {
            return 340f;
        }

        @Override
        boolean canSlide(int dir) {
            return day + dir >= 0 && day + dir < days;
        }

        // 左右拖只在八個時段那一排有用：手指到哪一格就選哪一格
        @Override
        boolean scrubs(float x, float y) {
            return days > 0 && x >= X && x < X + LW && y >= 344f && y <= 480f;
        }

        @Override
        boolean canStep(int dir) {
            return slot + dir >= 0 && slot + dir <= 7;
        }

        // 上半那一塊（大溫度、各項數值）左右拖：內容跟著手走、漸淡，放開才換前／後一個時段，往左＝後面的時段
        @Override
        boolean hsteps(float x, float y) {
            return days > 0 && x >= X - 10f && x <= X + LW + 20f && y >= 30f && y < 344f;
        }

        @Override
        void scrub(float x) {
            int s = Math.max(0, Math.min(7, (int) Math.floor((x - X) / (LW / 8f))));
            if (s == slot) return;
            slot = s;
            dirtyDetail = true;
        }

        private static String dayName(int i, String iso, boolean full) {
            if (i == 0) return "今天";
            if (i == 1) return "明天";
            if (i == 2) return "後天";
            Calendar c = cal(iso);
            return (full ? WEEK_FULL : new String[]{"週日", "週一", "週二", "週三", "週四", "週五", "週六"})[c.get(Calendar.DAY_OF_WEEK) - 1];
        }

        private static Calendar cal(String iso) {
            Calendar c = Calendar.getInstance();
            try {
                String[] p = iso.split("-");
                c.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
            } catch (Exception ignored) {
            }
            return c;
        }

        @Override
        void paint(Canvas c, Ctx l, Object snap, int layer) {
            Snap sn = (Snap) snap;
            Weather.Now n = sn.n;
            float u = l.u;
            int day = sn.day, slot = sn.slot;
            if (n == null || n.days == 0) {
                if (layer == 0) ct(c, l, sn.online ? "天氣載入中…" : "目前離線，無法取得天氣", 480f, 250f, 20f, 0, SOFT, Paint.Align.CENTER, 0f);
                return;
            }
            if (day >= n.days) day = n.days - 1;
            if (layer == 1) {
            Calendar dc = cal(n.dDate[day]);
            // 1. 標題
            ct(c, l, n.city + "・" + dayName(day, n.dDate[day], true) + "　" + (dc.get(Calendar.MONTH) + 1) + "月" + dc.get(Calendar.DAY_OF_MONTH) + "日（"
                    + WEEK[dc.get(Calendar.DAY_OF_WEEK) - 1] + "）", X, 46f, 18f, 0, SOFT, Paint.Align.LEFT, LW);
            // 選中的那一格：今天＋現在的時段用即時觀測，其他用逐時預報
            boolean live = day == 0 && slot == nowSlot(), has = n.has(day, slot);
            int hi = day * 24 + slot * 3;
            if (live || has) {
                int code = live ? n.code : n.hCode[hi];
                boolean isDay = live ? n.isDay : n.hDay[hi];
                int temp = live ? n.temp : Math.round(n.hTemp[hi]), feels = live ? n.feels : Math.round(n.hFeel[hi]);
                int hum = live ? n.hum : n.hHum[hi], wind = live ? n.wind : Math.round(n.hWind[hi]);
                // 2. 大圖示、溫度、說明
                icon(c, Weather.kind(code), isDay, (X + 46f) * u, 134f * u, 92f * u, 255);
                float tw = ct(c, l, temp + "°", X + 108f, 82f, 84f, 3, WHITE, Paint.Align.LEFT, 0f);
                float tx = X + 108f + tw + 26f;
                ct(c, l, Weather.text(code), tx, 100f, 22f, 0, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, live ? "現在" : slot * 3 + ":00 – " + Math.min(24, slot * 3 + 3) + ":00", tx, 132f, 15f, 0, SOFT, Paint.Align.LEFT, 0f);
                ct(c, l, "全天 " + n.dHi[day] + "° / " + n.dLo[day] + "°", tx, 156f, 15f, 0, FAINT, Paint.Align.LEFT, 0f);
                // 3. 這個時段
                float prec = has ? n.slotPrec(day, slot) : 0f, uv = has ? n.hUv[Math.min(n.hours - 1, hi + 1)] : 0f;
                String[] lab = {"體感", "濕度", has ? Weather.windDir(n.hDir[hi]) : "風", "降雨機率", "雨量", "紫外線"};
                String[] val = {feels + "°", hum + "%", wind + " km/h", (has ? n.slotProb(day, slot) : n.rain) + "%",
                        prec < 0.05f ? "0 mm" : String.format(java.util.Locale.US, "%.1f mm", prec), Math.round(uv) + "・" + Weather.uvLevel(uv)};
                for (int i = 0; i < 6; i++) stat(c, l, X + i * LW / 6f, 212f, lab[i], val[i]);
            } else {
                ct(c, l, "這個時段沒有預報資料", X, 120f, 18f, 0, FAINT, Paint.Align.LEFT, 0f);
            }
            // 4. 這一天
            String[] lab2 = {"日出", "日落", "全天雨量", "紫外線最高"};
            String[] val2 = {n.dRise[day], n.dSet[day], n.dSum[day] < 0.05f ? "0 mm" : String.format(java.util.Locale.US, "%.1f mm", n.dSum[day]),
                    Math.round(n.dUv[day]) + "・" + Weather.uvLevel(n.dUv[day])};
            for (int i = 0; i < 4; i++) stat(c, l, X + i * LW / 4f, 278f, lab2[i], val2[i]);
            // 5. 分隔線＋八個時段
            box(c, l, X, 344f, LW, 1f, 0f, 0x33FFFFFF, false);
            float cw = LW / 8f;
            int ns = nowSlot();
            for (int k = 0; k < 8; k++) {
                float x = X + k * cw, cx = x + cw * 0.5f;
                boolean past = day == 0 && k < ns, cur = day == 0 && k == ns;
                int a = past ? 0x66 : 0xFF, col = (a << 24) | 0xFFFFFF;
                ct(c, l, cur ? "現在" : k * 3 + "時", cx, 364f, 12.5f, 0, cur ? GOLD : (a * 0x99 / 0xFF << 24) | 0xFFFFFF, Paint.Align.CENTER, 0f);
                if (!n.has(day, k)) {
                    ct(c, l, "—", cx, 400f, 16f, 0, DIM, Paint.Align.CENTER, 0f);
                    continue;
                }
                int idx = day * 24 + k * 3;
                boolean lv = cur;
                icon(c, Weather.kind(lv ? n.code : n.hCode[idx]), lv ? n.isDay : n.hDay[idx], cx * u, 400f * u, 30f * u, a);
                ct(c, l, (lv ? n.temp : Math.round(n.hTemp[idx])) + "°", cx, 420f, 17f, 0, col, Paint.Align.CENTER, 0f);
                int pr = n.slotProb(day, k);
                if (pr >= 20) ct(c, l, pr + "%", cx, 446f, 12f, 0, (a << 24) | (BLUE & 0xFFFFFF), Paint.Align.CENTER, 0f);
            }
            return;
            }
            ct(c, l, "↑↓ 切換日期　←→ 選擇時段　返回鍵回主畫面", X, 500f, 12.5f, 0, DIM, Paint.Align.LEFT, 0f);

            // 右欄：8 日預報
            ct(c, l, n.days + " 日預報", RX, 46f, 15f, 0, FAINT, Paint.Align.LEFT, 0f);
            int wkLo = 99, wkHi = -99;
            for (int i = 0; i < n.days; i++) {
                wkLo = Math.min(wkLo, n.dLo[i]);
                wkHi = Math.max(wkHi, n.dHi[i]);
            }
            float rh = rowH(n);
            for (int i = 0; i < n.days; i++) {
                float y = 78f + i * rh;
                Calendar d = cal(n.dDate[i]);
                ct(c, l, dayName(i, n.dDate[i], false), RX, y + 6f, 16f, 0, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, (d.get(Calendar.MONTH) + 1) + "/" + d.get(Calendar.DAY_OF_MONTH), RX, y + 28f, 11f, 0, FAINT, Paint.Align.LEFT, 0f);
                icon(c, Weather.kind(n.dCode[i]), true, (RX + 76f) * u, (y + rh * 0.5f - 2f) * u, 28f * u, 255);
                if (n.dRain[i] >= 20) ct(c, l, n.dRain[i] + "%", RX + 98f, y + 16f, 12f, 0, BLUE, Paint.Align.LEFT, 0f);
                ct(c, l, n.dLo[i] + "°", RX + 168f, y + 12f, 16f, 0, SOFT, Paint.Align.RIGHT, 0f);
                // 溫度區間條：全長是這幾天的最低到最高
                float bx = RX + 178f, bw = 62f, by = y + rh * 0.5f - 4f, span = Math.max(1, wkHi - wkLo);
                box(c, l, bx, by, bw, 4f, 2f, 0x33FFFFFF, false);
                float x0 = bx + bw * (n.dLo[i] - wkLo) / span, x1 = bx + bw * (n.dHi[i] - wkLo) / span;
                PB.setShader(new LinearGradient(bx * u, 0, (bx + bw) * u, 0, 0xFF7FB6FF, 0xFFFFC76A, Shader.TileMode.CLAMP));
                RB.set(x0 * u, by * u, Math.max(x1, x0 + 4f) * u, (by + 4f) * u);
                c.drawRoundRect(RB, 2f * u, 2f * u, PB);
                PB.setShader(null);
                ct(c, l, n.dHi[i] + "°", RX + 250f, y + 12f, 16f, 0, WHITE, Paint.Align.LEFT, 0f);
            }
        }

        private static void stat(Canvas c, Ctx l, float x, float y, String label, String value) {
            ct(c, l, label, x, y, 12f, 0, FAINT, Paint.Align.LEFT, 0f);
            ct(c, l, value, x, y + 19f, 17f, 0, WHITE, Paint.Align.LEFT, 0f);
        }
    }

    // ------------------------------------------------------------------ 新聞

    /**
     * 各國公共媒體的標題。最上面一排是來源（左右換）；左邊是那一家的標題列表（上下選，選取框會跟著滑過去），
     * 右邊是選到那一則的預覽：配圖、大標題、時間作者、RSS 附的摘要和原文 QR code。按確定進內文（只顯示 RSS 給的文字）。
     * 每家先載 6 則，往下按到底再載 6 則。內容照原樣顯示，只標來源，不改寫、不摘要。
     */
    static final class NewsScreen extends Full {
        int src, item;
        private int n;                       // 目前訂閱幾家（snap 時更新）
        private int[] gids = new int[0];     // 第幾個 → News.SRC 的索引
        private final int[] cnt = new int[News.SRC.length], pos = new int[News.SRC.length];      // 每家有幾則、上次看到第幾則（都用 News.SRC 的索引）
        private News news;
        private boolean loading;             // 剛要了「再多 6 則」，還沒回來
        private int loadFrom, top;           // top＝列表最上面那一列是第幾則
        private boolean reading;             // 正在看內文
        private int page;
        private volatile int pages = 1;      // 內文有幾頁（背景畫的時候算出來）
        private static final float AX = 200f;
        private static final float LX = 56f, LW = 468f, LY = 114f, RH = 54f;      // 左邊列表
        private static final int VIS = 7;
        private static final float PX = 552f, PW = 352f, PY = 114f, PH = 388f;    // 右邊預覽

        private static final class Snap {
            int[] ids;                       // 訂閱中的來源（News.SRC 的索引）
            News.Item[][] lists;
            int src, item, top, page;
            boolean online, meta, picSlot, loading, ended, reading;         // picSlot＝這一則有配圖（好了或還在抓），版面要留位置
            android.graphics.Bitmap pic;
        }

        @Override
        void open(Launcher l) {
            src = item = top = 0;
            java.util.Arrays.fill(pos, 0);
            loading = reading = false;
            all();
        }

        /** 從主畫面的輪播列進來：停在那一家的那一則。 */
        void jump(Launcher l, News.Item t) {
            long mask = l.news.mask;
            if ((mask >> t.src & 1) == 0) return;
            src = Long.bitCount(mask & ((1L << t.src) - 1));
            News.Item[] a = l.news.lists[t.src];
            item = 0;
            for (int i = 0; a != null && i < a.length; i++) if (a[i].link.equals(t.link)) item = i;
            all();
        }

        @Override
        Object snap(Launcher l) {
            news = l.news;
            Snap s = new Snap();
            News.Item[][] ls = l.news.lists;
            long mask = l.news.mask;
            int k = 0;
            s.ids = new int[Long.bitCount(mask & News.ALL)];
            s.lists = new News.Item[s.ids.length][];
            for (int i = 0; i < News.SRC.length; i++) {
                cnt[i] = ls[i] == null ? 0 : ls[i].length;
                if ((mask >> i & 1) == 0) continue;
                s.ids[k] = i;
                s.lists[k] = ls[i];
                k++;
            }
            gids = s.ids;
            n = k;
            src = Math.max(0, Math.min(n - 1, src));
            int g = n > 0 ? gids[src] : -1, c = g < 0 ? 0 : cnt[g];
            item = Math.max(0, Math.min(Math.max(0, c - 1), item));
            if (loading && (c > loadFrom || (g >= 0 && l.news.ended(g)))) loading = false;
            follow();
            s.src = src;
            s.item = item;
            s.top = top;
            s.page = page;
            s.reading = reading;
            s.online = l.online;
            s.loading = loading;
            s.ended = g >= 0 && l.news.ended(g);
            News.Item[] cur = n > 0 ? s.lists[src] : null;
            if (cur != null && item < cur.length && l.conf.newsPic) {
                s.pic = l.news.pic(cur[item].img);
                s.picSlot = !l.news.picFailed(cur[item].img);
                if (item + 1 < cur.length) l.news.pic(cur[item + 1].img);     // 下一則的先抓
            }
            s.meta = l.conf.newsMeta;
            return s;
        }

        @Override
        float[] detailRect() {
            return new float[]{PX - 8f, PY - 6f, PW + 16f, PH + 12f};
        }

        private int count() {
            return n > 0 && src < gids.length ? cnt[gids[src]] : 0;
        }

        /** 列表跟著選取捲：選到的那一則上下各留一列看得到（到頭尾除外）。有捲動才重畫底層。 */
        private void follow() {
            int c = count(), t = top;
            if (item - 1 < t) t = item - 1;
            if (item + 1 > t + VIS - 1) t = item + 2 - VIS;
            t = Math.max(0, Math.min(Math.max(0, c - VIS), t));
            if (t != top) {
                top = t;
                dirtyBase = true;
            }
        }

        @Override
        int sels(Launcher l, float[][] o) {
            if (reading || count() == 0) return 0;
            set(o[0], LX - 12f, LY + (item - top) * RH, LW + 24f, RH - 4f, 14f);
            return 1;
        }

        private void pick(int i, int dir) {
            item = i;
            page = 0;
            follow();
            kickDir = dir;
            kickH = false;
            dirtyDetail = true;
            if (reading) dirtyBase = true;
        }

        @Override
        boolean move(int dx, int dy) {
            if (n == 0) return false;
            if (reading) {
                if (dy != 0) {                   // 內文：上下翻頁
                    int p = page + dy;
                    if (p < 0 || p >= pages) return false;
                    page = p;
                    dirtyBase = true;
                    return true;
                }
                int ni = item + dx;              // 左右：前後則，留在內文
                if (ni < 0 || ni >= count()) return false;
                item = ni;
                page = 0;
                follow();
                all();
                return true;
            }
            if (dx != 0) {
                int ns = src + dx;
                if (ns < 0 || ns >= n) return false;
                pos[gids[src]] = item;
                src = ns;
                item = pos[gids[src]];           // 回到這一家上次看的那一則
                top = 0;
                loading = false;
                follow();
                kickDir = dx;
                kickH = true;
                all();
                return true;
            }
            int ni = item + dy, c = count();
            if (ni < 0) return false;
            if (ni >= c) {                       // 到底了：再跟這一家要 6 則
                if (c == 0 || loading || news == null || !news.more(gids[src])) return false;
                loading = true;
                loadFrom = c;
                dirtyBase = true;
                return true;
            }
            pick(ni, dy);
            return true;
        }

        @Override
        void tap(Launcher l, float x, float y) {
            if (n == 0) return;
            if (reading) {                       // 內文：點上半往前翻、下半往後翻
                move(0, y < 270f ? -1 : 1);
                return;
            }
            if (y < 104f) {                      // 上排：點選中的那一家左邊＝上一家、右邊＝下一家
                if (x < AX - 16f) move(-1, 0);
                else if (x > AX + 150f) move(1, 0);
            } else if (x >= LX - 12f && x <= LX + LW + 12f && y >= LY) {
                int i = top + (int) ((y - LY) / RH), c = count();
                if (i < c) {
                    if (i != item) pick(i, i > item ? 1 : -1);
                } else if (i == c) move(0, c - item);       // 「載入更多」那一列
            }
        }

        // 觸控：上下拖換前後則、左右拖換來源，右邊預覽跟著手走（跟天氣頁、農民曆同一套）
        @Override
        boolean slides() {
            return !reading;
        }

        @Override
        int slideLayer() {
            return 1;
        }

        @Override
        boolean selSlides(int i, boolean horiz) {
            return false;
        }

        @Override
        boolean canSlide(int dir) {
            int c = count();
            return item + dir >= 0 && (item + dir < c || (c > 0 && news != null && !news.ended(gids[src])));
        }

        @Override
        boolean canStep(int dir) {
            return src + dir >= 0 && src + dir < n;
        }

        @Override
        boolean hsteps(float x, float y) {
            return n > 0 && !reading;
        }

        private static boolean word(char ch) {
            return ch < 0x2E80 && (Character.isLetterOrDigit(ch) || ch == '\'' || ch == '’' || ch == '-');
        }

        /** 依寬度折成一行一行（英文不從單字中間斷；「\n」是段落）。TP 的字型、字級要先設好。 */
        private static java.util.ArrayList<String> split(String s, float maxPx) {
            java.util.ArrayList<String> out = new java.util.ArrayList<>();
            for (String para : s.split("\n")) {
                String t = para.trim();
                while (!t.isEmpty() && out.size() < 400) {
                    int nb = Math.max(1, TP.breakText(t, true, maxPx, null));
                    if (nb < t.length() && word(t.charAt(nb)) && word(t.charAt(nb - 1))) {
                        int sp = t.lastIndexOf(' ', nb);
                        if (sp > nb / 3) nb = sp + 1;
                    }
                    out.add(t.substring(0, nb).trim());
                    t = t.substring(nb).trim();
                }
            }
            return out;
        }

        /** 畫幾行字（最多 maxLines，最後一行放不下加「…」）；回傳畫了幾行。 */
        private static int wrap(Canvas c, Ctx g, String s, float x, float top, float size, int face, int color, float maxW, int maxLines, float lineH) {
            float u = g.u;
            TP.setTypeface(g.faces[face]);
            TP.setTextSize(size * u);
            TP.setColor(color);
            TP.setTextAlign(Paint.Align.LEFT);
            float asc = -TP.getFontMetrics().ascent;
            java.util.ArrayList<String> ls = split(s, maxW * u);
            int k = 0;
            for (; k < ls.size() && k < maxLines; k++) {
                String ln = ls.get(k);
                if (k == maxLines - 1 && k < ls.size() - 1) ln = TextUtils.ellipsize(ln + ls.get(k + 1), TP, maxW * u, TextUtils.TruncateAt.END).toString();
                c.drawText(ln, x * u, (top + k * lineH) * u + asc, TP);
            }
            return k;
        }

        /** 發布時間：今天的只寫「17:08」，其他「12月9日 17:08」；不是今年的加年份。 */
        private static String stamp(long t, boolean brief) {
            Calendar d = Calendar.getInstance(), now = Calendar.getInstance();
            d.setTimeInMillis(t);
            String m = d.get(Calendar.MINUTE) < 10 ? "0" + d.get(Calendar.MINUTE) : String.valueOf(d.get(Calendar.MINUTE));
            String hm = d.get(Calendar.HOUR_OF_DAY) + ":" + m;
            boolean today = d.get(Calendar.YEAR) == now.get(Calendar.YEAR) && d.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR);
            if (brief) return today ? hm : (d.get(Calendar.MONTH) + 1) + "/" + d.get(Calendar.DAY_OF_MONTH);
            return (d.get(Calendar.YEAR) != now.get(Calendar.YEAR) ? d.get(Calendar.YEAR) + "年" : "") + (d.get(Calendar.MONTH) + 1) + "月" + d.get(Calendar.DAY_OF_MONTH) + "日 " + hm;
        }

        static int tagColor(String t) {
            if (t.contains("錯誤") && !t.contains("部分") || t.contains("詐騙") || t.contains("假")) return 0xFFFF8A80;
            if (t.contains("誤解") || t.contains("部分") || t.contains("不足")) return 0xFFFFD27A;
            if (t.contains("正確") || t.contains("屬實")) return 0xFF9BE3A2;
            return 0xCCFFFFFF;
        }

        private static int fade(int color, float a) {
            return (Math.round((color >>> 24) * a) << 24) | (color & 0xFFFFFF);
        }

        private static final Paint PIC = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private static final android.graphics.Path PIC_CLIP = new android.graphics.Path();
        private String qrFor;
        private boolean[][] qr;

        /** 配圖：裁成這個框的比例、圓角；還沒抓到先畫一塊淡底。 */
        private static void picture(Canvas c, Ctx l, android.graphics.Bitmap bm, float x, float y, float w, float h) {
            float u = l.u;
            RB.set(x * u, y * u, (x + w) * u, (y + h) * u);
            c.save();
            PIC_CLIP.reset();
            PIC_CLIP.addRoundRect(RB, 12f * u, 12f * u, android.graphics.Path.Direction.CW);
            c.clipPath(PIC_CLIP);
            c.drawColor(0x1FFFFFFF);
            if (bm != null && !bm.isRecycled()) {
                float k = Math.max(RB.width() / bm.getWidth(), RB.height() / bm.getHeight());
                float dw = bm.getWidth() * k, dh = bm.getHeight() * k;
                R.set(RB.centerX() - dw * 0.5f, RB.centerY() - dh * 0.5f, RB.centerX() + dw * 0.5f, RB.centerY() + dh * 0.5f);
                c.drawBitmap(bm, null, R, PIC);
            }
            c.restore();
        }

        /** 原文連結的 QR code（電視沒有瀏覽器，用手機掃）。 */
        private void code(Canvas c, Ctx l, String link, float x, float y, float size) {
            if (!link.equals(qrFor)) {
                qrFor = link;
                qr = link.isEmpty() ? null : Qr.encode(link);
            }
            if (qr == null) return;
            float u = l.u, pad = size * 0.075f;
            box(c, l, x, y, size, size, size * 0.11f, 0xF7FFFFFF, false);
            int nq = qr.length;
            // 每一格用整數個像素、起點也對在像素上：邊緣才是銳利的（非整數的格子會有一排半透明的邊，手機比較難掃）
            int cell = Math.max(1, (int) Math.floor((size - pad * 2f) * u / nq));
            float ox = Math.round((x + size * 0.5f) * u - cell * nq * 0.5f), oy = Math.round((y + size * 0.5f) * u - cell * nq * 0.5f);
            PB.setShader(null);
            PB.setStyle(Paint.Style.FILL);
            PB.setAntiAlias(false);
            PB.setColor(0xFF15161A);
            for (int j = 0; j < nq; j++)
                for (int i = 0; i < nq; i++)
                    if (qr[j][i]) c.drawRect(ox + i * cell, oy + j * cell, ox + (i + 1) * cell, oy + (j + 1) * cell, PB);
            PB.setAntiAlias(true);
        }

        private static float chip(Canvas c, Ctx l, String tag, float x, float y) {
            TP.setTypeface(l.faces[1]);
            TP.setTextSize(13.5f * l.u);
            float w = TP.measureText(tag) / l.u + 18f;
            box(c, l, x, y, w, 23f, 11.5f, tagColor(tag), false);
            ct(c, l, tag, x + w * 0.5f, y + 3.5f, 13.5f, 1, 0xFF15161A, Paint.Align.CENTER, 0f);
            return w;
        }

        @Override
        void paint(Canvas c, Ctx l, Object snap, int layer) {
            Snap sn = (Snap) snap;
            int ns = sn.ids.length;
            if (ns == 0) {
                if (layer == 0) ct(c, l, "還沒有訂閱任何新聞來源（設定 → 新聞）", 480f, 250f, 20f, 0, SOFT, Paint.Align.CENTER, 0f);
                return;
            }
            News.Src s = News.SRC[sn.ids[sn.src]];
            News.Item[] a = sn.lists[sn.src];
            int na = a == null ? 0 : a.length, cur = Math.min(sn.item, Math.max(0, na - 1));
            if (layer == 0) {
                // 上排：來源。選中的固定在 AX，前面的往左排、後面的往右排，離越遠越淡
                float w = ct(c, l, s.country + "・" + s.name, AX, 34f, 24f, 1, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, (s.lang == News.ZH ? "" : s.lang + "・") + s.kind + "　" + (sn.src + 1) + "／" + ns, AX, 68f, 12.5f, 0, FAINT, Paint.Align.LEFT, 0f);
                box(c, l, AX, 92f, w, 2.5f, 1.25f, GOLD, false);
                float x = AX + w + 34f;
                for (int i = sn.src + 1, d = 1; i < ns && x < 800f; i++, d++) {
                    News.Src o = News.SRC[sn.ids[i]];
                    x += ct(c, l, o.name, x, 41f, 16f, 0, fade(WHITE, Math.max(0.22f, 0.62f - 0.12f * (d - 1))), Paint.Align.LEFT, 0f) + 26f;
                }
                x = AX - 34f;
                for (int i = sn.src - 1, d = 1; i >= 0 && x > 20f; i--, d++) {
                    News.Src o = News.SRC[sn.ids[i]];
                    x -= ct(c, l, o.name, x, 41f, 16f, 0, fade(WHITE, Math.max(0.22f, 0.62f - 0.2f * (d - 1))), Paint.Align.RIGHT, 0f) + 26f;
                }
                if (na == 0) {
                    ct(c, l, sn.online ? "這一家的標題還在讀取…" : "目前離線，無法取得新聞", LX, LY + 16f, 18f, 0, FAINT, Paint.Align.LEFT, 0f);
                    return;
                }
                // 左邊：這一家的標題，每列最多兩行；右邊小字是時間
                int end = Math.min(na, sn.top + VIS);
                for (int i = sn.top; i < end; i++) {
                    News.Item it = a[i];
                    float y = LY + (i - sn.top) * RH, x0 = LX, tw = LW - 54f;
                    TP.setTypeface(l.faces[0]);
                    TP.setTextSize(16.5f * l.u);
                    String title = it.title;
                    if (!it.tag.isEmpty()) {             // 判定標記寫在標題前面，同一行
                        float cw = ct(c, l, it.tag, x0, y + 5f, 15f, 1, tagColor(it.tag), Paint.Align.LEFT, 0f) + 8f;
                        TP.setTypeface(l.faces[0]);
                        TP.setTextSize(16.5f * l.u);
                        java.util.ArrayList<String> first = split(title, (tw - cw) * l.u);
                        String l1 = first.isEmpty() ? "" : first.get(0);
                        ct(c, l, l1, x0 + cw, y + 4f, 16.5f, 0, WHITE, Paint.Align.LEFT, 0f);
                        String rest = title.substring(Math.min(title.length(), title.indexOf(l1) + l1.length())).trim();
                        if (!rest.isEmpty()) ct(c, l, rest, x0, y + 26f, 16.5f, 0, WHITE, Paint.Align.LEFT, tw);
                    } else {
                        java.util.ArrayList<String> ls = split(title, tw * l.u);
                        boolean one = ls.size() <= 1;
                        wrap(c, l, title, x0, y + (one ? 14f : 4f), 16.5f, 0, WHITE, tw, 2, 22f);
                    }
                    if (it.time > 0) ct(c, l, stamp(it.time, true), LX + LW, y + 16f, 12f, 0, FAINT, Paint.Align.RIGHT, 0f);
                }
                String foot = sn.loading ? "正在載入更多…" : end < na ? "▼ 還有 " + (na - end) + " 則" : sn.ended ? "" : "▼ 到最後一則再按下：載入更多";
                ct(c, l, foot, LX, 506f, 12f, 0, sn.loading ? GOLD : FAINT, Paint.Align.LEFT, 0f);
                ct(c, l, "←→ 來源　↑↓ 新聞　返回鍵回主畫面", LX + LW, 506f, 12f, 0, DIM, Paint.Align.RIGHT, 0f);
                return;
            }
            if (na == 0) return;
            // 右邊：選到那一則的預覽
            News.Item it = a[cur];
            float y = PY, bottom = PY + PH;
            if (!it.tag.isEmpty()) {
                chip(c, l, it.tag, PX, y);
                y += 30f;
            }
            int tl = wrap(c, l, it.title, PX, y, 23f, 1, WHITE, PW, sn.picSlot ? 3 : 4, 31f);
            y += tl * 31f + 6f;
            String meta = sn.meta ? (it.time > 0 ? stamp(it.time, false) : "") + (it.by.isEmpty() ? "" : (it.time > 0 ? "　" : "") + it.by) : "";
            if (!meta.isEmpty()) {
                ct(c, l, meta, PX, y, 12.5f, 0, GOLD, Paint.Align.LEFT, PW);
                y += 22f;
            }
            String text = it.text.replace('\n', ' ');
            if (sn.picSlot) {
                // 有圖：圖放最下面，摘要只排到圖上面為止（所以比較短）；QR code 壓在圖的右下角
                float ih = PW * 9f / 16f, iy = bottom - ih, qs = 82f;
                if (!text.isEmpty() && iy - 8f - y >= 19.5f) wrap(c, l, text, PX, y, 13.5f, 0, SOFT, PW, (int) ((iy - 8f - y) / 19.5f), 19.5f);
                picture(c, l, sn.pic, PX, iy, PW, ih);
                code(c, l, it.link, PX + PW - qs - 8f, bottom - qs - 8f, qs);
            } else {
                // 沒圖：摘要用整個寬度往下排，最後幾行讓出右下角給 QR code
                float qs = 112f, qy = bottom - qs;
                if (!text.isEmpty()) {
                    TP.setTypeface(l.faces[0]);
                    TP.setTextSize(14f * l.u);
                    java.util.ArrayList<String> ls = split(text, PW * l.u);
                    int full = Math.max(0, (int) ((qy - 8f - y) / 20.5f)), k = Math.min(full, ls.size());
                    StringBuilder head = new StringBuilder(), rest = new StringBuilder();
                    for (int i = 0; i < ls.size(); i++) {
                        if (i < k) head.append(ls.get(i)).append(i < k - 1 ? "\n" : "");
                        else rest.append(ls.get(i));
                    }
                    if (k > 0) wrap(c, l, head.toString(), PX, y, 14f, 0, SOFT, PW, k, 20.5f);
                    float y2 = y + k * 20.5f;
                    if (rest.length() > 0) wrap(c, l, rest.toString(), PX, y2, 14f, 0, SOFT, PW - qs - 14f, Math.max(1, (int) ((bottom - y2) / 20.5f)), 20.5f);
                } else ct(c, l, "手機掃描看原文", PX + PW - qs - 10f, bottom - 16f, 11.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
                code(c, l, it.link, PX + PW - qs, qy, qs);
            }
        }
    }

    // ------------------------------------------------------------------ 藝文與活動

    /**
     * 展覽、演出、節慶活動、院線票房。版面和新聞頁同一套：最上面一排是類別（左右換），左邊是清單（上下選），
     * 右邊是選到那一筆的細節：名稱、時間、地點、票價、簡介、圖片（有的話）和官網或售票頁的 QR code。
     * 清單照離設定的縣市遠近排。內容照來源原樣顯示。
     */
    static final class ArtsScreen extends Full {
        int cat, item;
        private int top;
        private final int[] cnt = new int[4], pos = new int[4];
        private static final float AX = 200f;
        private static final float LX = 56f, LW = 468f, LY = 114f, RH = 54f;
        private static final int VIS = 7;
        private static final float PX = 552f, PW = 352f, PY = 114f, PH = 388f;

        private static final class Snap {
            Arts.Item[][] lists = new Arts.Item[4][];
            boolean[] tried = new boolean[4];
            int cat, item, top;
            boolean online, picSlot;
            String home;
            android.graphics.Bitmap pic;
        }

        @Override
        void open(Launcher l) {
            item = top = 0;
            java.util.Arrays.fill(pos, 0);
            all();
        }

        @Override
        Object snap(Launcher l) {
            Snap s = new Snap();
            for (int i = 0; i < 4; i++) {
                s.lists[i] = l.arts.lists[i];
                s.tried[i] = l.arts.tried[i];
                cnt[i] = s.lists[i] == null ? 0 : s.lists[i].length;
            }
            item = Math.max(0, Math.min(Math.max(0, cnt[cat] - 1), item));
            follow();
            s.cat = cat;
            s.item = item;
            s.top = top;
            s.online = l.online;
            s.home = Weather.NAMES[Weather.index(l.conf.city)];
            Arts.Item[] cur = s.lists[cat];
            if (cur != null && item < cur.length && !cur[item].img.isEmpty() && l.news != null) {
                s.pic = l.news.pic(cur[item].img);
                s.picSlot = !l.news.picFailed(cur[item].img);
            }
            return s;
        }

        @Override
        float[] detailRect() {
            return new float[]{PX - 8f, PY - 6f, PW + 16f, PH + 12f};
        }

        private void follow() {
            int c = cnt[cat], t = top;
            if (item - 1 < t) t = item - 1;
            if (item + 1 > t + VIS - 1) t = item + 2 - VIS;
            t = Math.max(0, Math.min(Math.max(0, c - VIS), t));
            if (t != top) {
                top = t;
                dirtyBase = true;
            }
        }

        @Override
        int sels(Launcher l, float[][] o) {
            if (cnt[cat] == 0) return 0;
            set(o[0], LX - 12f, LY + (item - top) * RH, LW + 24f, RH - 4f, 14f);
            return 1;
        }

        private void pick(int i, int dir) {
            item = i;
            follow();
            kickDir = dir;
            kickH = false;
            dirtyDetail = true;
        }

        @Override
        boolean move(int dx, int dy) {
            if (dx != 0) {
                int nc = cat + dx;
                if (nc < 0 || nc >= 4) return false;
                pos[cat] = item;
                cat = nc;
                item = pos[cat];
                top = 0;
                follow();
                kickDir = dx;
                kickH = true;
                all();
                return true;
            }
            int ni = item + dy;
            if (ni < 0 || ni >= cnt[cat]) return false;
            pick(ni, dy);
            return true;
        }

        @Override
        void tap(Launcher l, float x, float y) {
            if (y < 104f) {
                if (x < AX - 16f) move(-1, 0);
                else if (x > AX + 110f) move(1, 0);
            } else if (x >= LX - 12f && x <= LX + LW + 12f && y >= LY) {
                int i = top + (int) ((y - LY) / RH);
                if (i < cnt[cat] && i != item) pick(i, i > item ? 1 : -1);
            }
        }

        @Override
        boolean slides() {
            return true;
        }

        @Override
        int slideLayer() {
            return 1;
        }

        @Override
        boolean selSlides(int i, boolean horiz) {
            return false;
        }

        @Override
        boolean canSlide(int dir) {
            return item + dir >= 0 && item + dir < cnt[cat];
        }

        @Override
        boolean canStep(int dir) {
            return cat + dir >= 0 && cat + dir < 4;
        }

        @Override
        boolean hsteps(float x, float y) {
            return true;
        }

        private String qrFor;
        private boolean[][] qr;

        private void code(Canvas c, Ctx l, String link, float x, float y, float size) {
            if (!link.equals(qrFor)) {
                qrFor = link;
                qr = link.isEmpty() ? null : Qr.encode(link);
            }
            if (qr == null) return;
            float u = l.u, pad = size * 0.075f;
            box(c, l, x, y, size, size, size * 0.11f, 0xF7FFFFFF, false);
            int nq = qr.length;
            // 每一格用整數個像素、起點也對在像素上：邊緣才是銳利的（非整數的格子會有一排半透明的邊，手機比較難掃）
            int cell = Math.max(1, (int) Math.floor((size - pad * 2f) * u / nq));
            float ox = Math.round((x + size * 0.5f) * u - cell * nq * 0.5f), oy = Math.round((y + size * 0.5f) * u - cell * nq * 0.5f);
            PB.setShader(null);
            PB.setStyle(Paint.Style.FILL);
            PB.setAntiAlias(false);
            PB.setColor(0xFF15161A);
            for (int j = 0; j < nq; j++)
                for (int i = 0; i < nq; i++)
                    if (qr[j][i]) c.drawRect(ox + i * cell, oy + j * cell, ox + (i + 1) * cell, oy + (j + 1) * cell, PB);
            PB.setAntiAlias(true);
        }

        private static String where(Arts.Item it, String home) {
            if (it.km >= 0f) return it.km < 1f ? "就在附近" : "距離約 " + Math.round(it.km) + " 公里";
            return it.city.equals(home) ? "同縣市" : "";
        }

        /** 一列「標籤　內容」；回傳用掉的高度。 */
        private static float field(Canvas c, Ctx l, String label, String value, float y, int lines) {
            if (value == null || value.isEmpty()) return 0f;
            ct(c, l, label, PX, y + 1f, 12.5f, 0, FAINT, Paint.Align.LEFT, 0f);
            int k = NewsScreen.wrap(c, l, value, PX + 44f, y, 14f, 0, SOFT, PW - 44f, lines, 20f);
            return k * 20f + 5f;
        }

        @Override
        void paint(Canvas c, Ctx l, Object snap, int layer) {
            Snap sn = (Snap) snap;
            Arts.Item[] a = sn.lists[sn.cat];
            int na = a == null ? 0 : a.length, cur = Math.min(sn.item, Math.max(0, na - 1));
            if (layer == 0) {
                float w = ct(c, l, Arts.CATS[sn.cat], AX, 34f, 24f, 1, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, Arts.FROM[sn.cat] + (sn.cat == Arts.FILM ? "・近兩個月上映的片，照累計票房排" : "・離" + sn.home + "近的排前面") + (na > 0 ? "　" + (cur + 1) + "／" + na : ""), AX, 68f, 12.5f, 0, FAINT,
                        Paint.Align.LEFT, 0f);
                box(c, l, AX, 92f, w, 2.5f, 1.25f, GOLD, false);
                float x = AX + w + 34f;
                for (int i = sn.cat + 1, d = 1; i < 4; i++, d++) x += ct(c, l, Arts.CATS[i], x, 41f, 16f, 0, NewsScreen.fade(WHITE, Math.max(0.22f, 0.62f - 0.12f * (d - 1))), Paint.Align.LEFT, 0f) + 26f;
                x = AX - 34f;
                for (int i = sn.cat - 1, d = 1; i >= 0; i--, d++) x -= ct(c, l, Arts.CATS[i], x, 41f, 16f, 0, NewsScreen.fade(WHITE, Math.max(0.22f, 0.62f - 0.2f * (d - 1))), Paint.Align.RIGHT, 0f) + 26f;
                if (na == 0) {
                    ct(c, l, !sn.online ? "目前離線，無法取得資料" : a != null ? "近期沒有資料" : sn.tried[sn.cat] ? "暫時抓不到，稍後會再試" : "資料讀取中…", LX, LY + 16f, 18f, 0, FAINT, Paint.Align.LEFT, 0f);
                    return;
                }
                int end = Math.min(na, sn.top + VIS);
                for (int i = sn.top; i < end; i++) {
                    Arts.Item it = a[i];
                    float y = LY + (i - sn.top) * RH;
                    boolean film = it.cat == Arts.FILM;
                    String right = film ? Arts.money(it.gross) : Arts.when(it);
                    TP.setTypeface(l.faces[0]);
                    TP.setTextSize(12f * l.u);
                    float rw = Math.max(54f, TP.measureText(right) / l.u), x0 = LX + (film ? 30f : 0f), tw = LW - rw - 14f - (film ? 30f : 0f);
                    if (film) ct(c, l, String.valueOf(i + 1), LX + 2f, y + 12f, 17f, 2, i < 3 ? GOLD : FAINT, Paint.Align.LEFT, 0f);
                    TP.setTypeface(l.faces[0]);
                    TP.setTextSize(16.5f * l.u);
                    boolean one = NewsScreen.split(it.title, tw * l.u).size() <= 1;
                    if (one) {
                        ct(c, l, it.title, x0, y + 4f, 16.5f, 0, WHITE, Paint.Align.LEFT, tw);
                        ct(c, l, film ? it.kind + "・" + Arts.when(it) : (it.cat == Arts.SHOW ? it.kind + "・" : "") + it.place, x0, y + 28f, 12f, 0, FAINT, Paint.Align.LEFT, tw);
                    } else NewsScreen.wrap(c, l, it.title, x0, y + 4f, 16.5f, 0, WHITE, tw, 2, 22f);
                    ct(c, l, right, LX + LW, y + 16f, 12f, 0, right.startsWith("今天") || right.startsWith("明天") ? GOLD : FAINT, Paint.Align.RIGHT, 0f);
                }
                ct(c, l, end < na ? "▼ 還有 " + (na - end) + " 筆" : "", LX, 506f, 12f, 0, FAINT, Paint.Align.LEFT, 0f);
                ct(c, l, "←→ 類別　↑↓ 選擇　返回鍵回主畫面", LX + LW, 506f, 12f, 0, DIM, Paint.Align.RIGHT, 0f);
                return;
            }
            if (na == 0) return;
            Arts.Item it = a[cur];
            float y = PY, bottom = PY + PH;
            y += NewsScreen.wrap(c, l, it.title, PX, y, 23f, 1, WHITE, PW, 3, 31f) * 31f + 6f;
            if (it.cat == Arts.FILM) {
                ct(c, l, "累計票房 " + Arts.money(it.gross), PX, y, 14f, 1, GOLD, Paint.Align.LEFT, PW);
                y += 26f;
                y += field(c, l, "人次", String.format(java.util.Locale.US, "%,d 人", it.tickets), y, 1);
                y += field(c, l, "上映", Arts.when(it).replace(" 上映", "") + "・" + it.theaters + " 家戲院", y, 1);
                y += field(c, l, "國別", it.kind, y, 1);
                y += field(c, l, "發行", it.place, y, 2);
                ct(c, l, "統計到上週日；上映未滿 7 天的片還不會列入。", PX, y + 6f, 12f, 0, FAINT, Paint.Align.LEFT, PW);
                return;
            }
            String near = where(it, sn.home);
            ct(c, l, Arts.span(it) + (it.cat == Arts.SHOW ? "" : "　" + Arts.when(it)) + (it.cat == Arts.SHOW ? "　" + it.kind : ""), PX, y, 14f, 1, GOLD, Paint.Align.LEFT, PW);
            y += 26f;
            y += field(c, l, "地點", it.place + (it.city.isEmpty() || it.place.contains(it.city) ? "" : "（" + it.city + "）") + (near.isEmpty() ? "" : "・" + near), y, 2);
            y += field(c, l, "票價", it.price, y, 2);
            String text = it.text.replace('\n', ' ');
            if (sn.picSlot) {
                float ih = PW * 9f / 16f, iy = bottom - ih, qs = 82f;
                if (!text.isEmpty() && iy - 8f - y >= 19.5f) NewsScreen.wrap(c, l, text, PX, y + 2f, 13.5f, 0, SOFT, PW, (int) ((iy - 10f - y) / 19.5f), 19.5f);
                NewsScreen.picture(c, l, sn.pic, PX, iy, PW, ih);
                code(c, l, it.link, PX + PW - qs - 8f, bottom - qs - 8f, qs);
            } else {
                float qs = it.link.isEmpty() ? 0f : 112f, qy = bottom - qs;
                if (!text.isEmpty()) {
                    TP.setTypeface(l.faces[0]);
                    TP.setTextSize(14f * l.u);
                    java.util.ArrayList<String> ls = NewsScreen.split(text, PW * l.u);
                    int full = Math.max(0, (int) ((qy - 8f - y) / 20.5f)), k = Math.min(full, ls.size());
                    StringBuilder head = new StringBuilder(), rest = new StringBuilder();
                    for (int i = 0; i < ls.size(); i++) {
                        if (i < k) head.append(ls.get(i)).append(i < k - 1 ? "\n" : "");
                        else rest.append(ls.get(i));
                    }
                    if (k > 0) NewsScreen.wrap(c, l, head.toString(), PX, y + 2f, 14f, 0, SOFT, PW, k, 20.5f);
                    float y2 = y + 2f + k * 20.5f;
                    if (rest.length() > 0 && qs > 0f && bottom - y2 >= 20.5f) NewsScreen.wrap(c, l, rest.toString(), PX, y2, 14f, 0, SOFT, PW - qs - 14f, (int) ((bottom - y2) / 20.5f), 20.5f);
                } else if (qs > 0f) ct(c, l, "手機掃描看官網或售票頁", PX + PW - qs - 10f, bottom - 16f, 11.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
                code(c, l, it.link, PX + PW - qs, qy, qs);
            }
        }
    }

    // ------------------------------------------------------------------ 月曆

    static final class CalendarScreen extends Full {
        private final Calendar sel = Calendar.getInstance();
        private volatile int want;
        private static final float X = 56f, GW = 520f, top = 112f, RX = 622f, RW = 290f;

        @Override
        void open(Launcher l) {
            sel.setTimeInMillis(System.currentTimeMillis());
            all();
            warm();
        }

        /** 這個月的農民曆在另一條執行緒算（第一次每天要幾十毫秒）；算好了叫兩層重畫。再順手把前後兩個月也算好。 */
        void warm() {
            final int y = sel.get(Calendar.YEAR), m = sel.get(Calendar.MONTH);
            final int key = y * 12 + m;
            want = key;
            Thread t = new Thread(() -> {
                for (int pass = 0; pass < 5 && want == key; pass++) {
                    Calendar c = Calendar.getInstance();
                    c.clear();
                    c.set(y, m, 1);
                    c.add(Calendar.MONTH, pass == 0 ? 0 : pass == 1 ? 1 : pass == 2 ? -1 : pass == 3 ? 2 : -2);
                    int n = c.getActualMaximum(Calendar.DAY_OF_MONTH);
                    boolean fresh = false;
                    for (int d = 1; d <= n && want == key; d++) {
                        if (Almanac.peek(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, d) == null) fresh = true;
                        Almanac.light(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, d);      // 格子只要農曆日、節氣、節日
                    }
                    if (pass == 0 && fresh && want == key) stale = true;
                }
            }, "almanac");
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.start();
        }

        @Override
        Object snap(Launcher l) {
            return sel.clone();
        }

        @Override
        float[] detailRect() {
            return new float[]{RX - 10f, 14f, RW + 36f, 480f};
        }

        @Override
        float[] baseRect() {
            return new float[]{X - 8f, 24f, GW + 16f, 504f};      // 月份標題、星期、格子、底下那行說明
        }

        @Override
        int sels(Launcher l, float[][] o) {
            Calendar first = (Calendar) sel.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int lead = first.get(Calendar.DAY_OF_WEEK) - 1, rows = (lead + first.getActualMaximum(Calendar.DAY_OF_MONTH) + 6) / 7;
            int cell = lead + sel.get(Calendar.DAY_OF_MONTH) - 1;
            float cw = GW / 7f, ch = (490f - top) / rows;
            set(o[0], X + (cell % 7) * cw + 3f, top + (cell / 7) * ch + 2f, cw - 6f, ch - 4f, 14f);
            return 1;
        }

        private void moved(int m0) {
            dirtyDetail = true;
            if (sel.get(Calendar.MONTH) != m0) {
                dirtyBase = true;
                warm();
            }
        }

        @Override
        boolean move(int dx, int dy) {
            int m = sel.get(Calendar.MONTH);
            sel.add(Calendar.DAY_OF_MONTH, dx + dy * 7);
            moved(m);
            return true;
        }

        @Override
        void wheel(int dir) {
            sel.add(Calendar.MONTH, dir);
            moved(-1);
        }

        @Override
        boolean slides() {                       // 按住上下拖：月曆跟著手走，放開才換月（往上＝下個月，跟滾輪同方向）；左右不換
            return true;
        }

        @Override
        void tap(Launcher l, float x, float y) {
            Calendar first = (Calendar) sel.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int lead = first.get(Calendar.DAY_OF_WEEK) - 1, days = first.getActualMaximum(Calendar.DAY_OF_MONTH), rows = (lead + days + 6) / 7;
            float cw = GW / 7f, ch = (490f - top) / rows;
            if (x < X || x >= X + GW || y < top || y >= 490f) return;
            int d = (int) ((y - top) / ch) * 7 + (int) ((x - X) / cw) - lead + 1;
            if (d < 1 || d > days) return;
            sel.set(Calendar.DAY_OF_MONTH, d);
            dirtyDetail = true;
        }

        @Override
        void ok() {
            sel.setTimeInMillis(System.currentTimeMillis());
            moved(-1);
        }

        @Override
        void paint(Canvas c, Ctx l, Object snap, int layer) {
            Calendar sel = (Calendar) snap;
            float u = l.u;
            Calendar today = Calendar.getInstance();
            int y = sel.get(Calendar.YEAR), m = sel.get(Calendar.MONTH) + 1, d = sel.get(Calendar.DAY_OF_MONTH);
            Calendar first = (Calendar) sel.clone();
            first.set(Calendar.DAY_OF_MONTH, 1);
            int lead = first.get(Calendar.DAY_OF_WEEK) - 1, days = first.getActualMaximum(Calendar.DAY_OF_MONTH), rows = (lead + days + 6) / 7;
            final float cw = GW / 7f, ch = (490f - top) / rows;
            boolean thisMonth = today.get(Calendar.YEAR) == y && today.get(Calendar.MONTH) + 1 == m;
            if (layer == 0) {
            // 這一層不等農民曆：還沒算好的先只畫國曆，算好了會再畫一次
            Almanac a0 = Almanac.peek(y, m, 1), a1 = Almanac.peek(y, m, days);
            float tw = ct(c, l, y + "年" + m + "月", X + 8f, 36f, 28f, 1, WHITE, Paint.Align.LEFT, 0f);
            if (a0 != null && a1 != null) ct(c, l, "農曆" + a0.month + (a0.month.equals(a1.month) ? "" : "－" + a1.month) + "・" + a1.year.replace("年", "") + a1.zodiac + "年",
                    X + 8f + tw + 16f, 50f, 13f, 0, FAINT, Paint.Align.LEFT, 0f);
            for (int i = 0; i < 7; i++) ct(c, l, WEEK[i], X + cw * (i + 0.5f), 86f, 13f, 0, i == 0 || i == 6 ? DIM : FAINT, Paint.Align.CENTER, 0f);
            for (int k = 1; k <= days; k++) {
                int cell = lead + k - 1, col = cell % 7, row = cell / 7;
                float x = X + col * cw, yy = top + row * ch, cx = x + cw * 0.5f;
                if (thisMonth && k == today.get(Calendar.DAY_OF_MONTH)) box(c, l, x + 3f, yy + 2f, cw - 6f, ch - 4f, 14f, GOLD, true);
                ct(c, l, String.valueOf(k), cx, yy + ch * 0.5f - 24f, 21f, 0, col == 0 || col == 6 ? SOFT : WHITE, Paint.Align.CENTER, 0f);
                Almanac ad = Almanac.peek(y, m, k);
                if (ad == null) continue;
                String s = ad.cell();
                float sw = ct(c, l, s, cx, yy + ch * 0.5f + 5f, 11.5f, 0, ad.cellGold() ? GOLD : FAINT, Paint.Align.CENTER, cw - 12f);
                if (ad.baiBai()) {
                    PB.setColor(GOLD);
                    c.drawCircle((cx - sw * 0.5f - 6f) * u, (yy + ch * 0.5f + 13f) * u, 2.2f * u, PB);
                }
            }
            ct(c, l, "↑↓←→ 選日期，越過邊界自動翻月　確定鍵回到今天　返回鍵回主畫面", X + 8f, 504f, 12.5f, 0, DIM, Paint.Align.LEFT, 0f);

            return;
            }
            // 右欄：選中的那一天（這一層在背景執行緒，可以等農民曆算完）
            Almanac a = Almanac.day(y, m, d);
            boolean isToday = thisMonth && d == today.get(Calendar.DAY_OF_MONTH);
            ct(c, l, String.valueOf(d), RX, 26f, 76f, 3, WHITE, Paint.Align.LEFT, 0f);
            ct(c, l, y + "年" + m + "月" + d + "日 " + WEEK_FULL[sel.get(Calendar.DAY_OF_WEEK) - 1], RX + 2f, 122f, 15f, 0, SOFT, Paint.Align.LEFT, 0f);
            ct(c, l, "農曆" + a.date, RX + 2f, 148f, 21f, 0, WHITE, Paint.Align.LEFT, 0f);
            ct(c, l, a.year + "・生肖" + a.zodiac, RX + 2f, 180f, 13.5f, 0, FAINT, Paint.Align.LEFT, 0f);
            // 金色標籤（最多四個）
            List<String> tags = new ArrayList<>();
            int hour = today.get(Calendar.HOUR_OF_DAY);
            if (isToday) {
                tags.add("今天");
                tags.add("現在" + Almanac.shiChen(hour));
                if (hour >= 23) {
                    Calendar t = (Calendar) today.clone();
                    t.add(Calendar.DAY_OF_MONTH, 1);
                    tags.add("子時起農曆" + Almanac.day(t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, t.get(Calendar.DAY_OF_MONTH)).dayText);
                }
            }
            tags.addAll(a.fests);
            if (a.term != null && !a.fests.contains(a.term)) tags.add(a.term);
            if (a.baiBai()) tags.add(a.dayText + "拜拜");
            if (a.zuoYa()) tags.add("做牙");
            float tx = RX, ty = 208f;
            for (int i = 0; i < tags.size() && i < 4; i++) {
                TP.setTypeface(l.faces[0]);
                TP.setTextSize(12.5f * u);
                float w = TP.measureText(tags.get(i)) / u + 18f;
                if (tx + w > RX + RW) {
                    tx = RX;
                    ty += 28f;
                }
                box(c, l, tx, ty, w, 23f, 11.5f, 0x38FFD99A, false);
                ct(c, l, tags.get(i), tx + 9f, ty + 4f, 12.5f, 0, GOLD, Paint.Align.LEFT, 0f);
                tx += w + 6f;
            }
            float yy = tags.isEmpty() ? 212f : ty + 36f;
            int total = 0;
            for (String s : a.yiList) total += s.length() + 1;
            for (String s : a.jiList) total += s.length() + 1;
            float size = total <= 50 ? 15f : total <= 78 ? 14f : total <= 100 ? 13f : 12f;
            yy = flow(c, l, "宜", a.yiList, RX, yy, RW, size, 0xFFB9E6C0);
            yy = flow(c, l, "忌", a.jiList, RX, yy + 6f, RW, size, 0xFFFFB9B0);
            yy += 8f;
            String[][] rows2 = {{"吉時", a.hours}, {"沖煞", a.chong}, {"下個節氣", a.nextTerm}};
            for (String[] r : rows2) {
                ct(c, l, r[0], RX, yy + 1f, 12.5f, 0, FAINT, Paint.Align.LEFT, 0f);
                ct(c, l, r[1], RX + 68f, yy, 14f, 0, SOFT, Paint.Align.LEFT, RW - 68f);
                yy += 25f;
            }
        }

        /** 一個標題字＋後面一串詞，詞不拆行；回傳畫完之後的 y。 */
        private static float flow(Canvas c, Ctx l, String label, List<String> items, float x, float y, float w, float size, int labelColor) {
            float u = l.u, lh = size * 1.5f, ix = x + 30f, cx = ix;
            box(c, l, x, y - 1f, 22f, 22f, 11f, (labelColor & 0xFFFFFF) | 0x33000000, false);
            ct(c, l, label, x + 11f, y + 2f, 13f, 1, labelColor, Paint.Align.CENTER, 0f);
            if (items.isEmpty()) {
                ct(c, l, "—", ix, y, size, 0, SOFT, Paint.Align.LEFT, 0f);
                return y + lh;
            }
            TP.setTypeface(l.faces[0]);
            TP.setTextSize(size * u);
            float gap = size * 0.7f;
            for (String s : items) {
                float sw = TP.measureText(s) / u;
                if (cx > ix && cx + sw > x + w) {
                    cx = ix;
                    y += lh;
                    if (y > 470f) return y;
                }
                ct(c, l, s, cx, y, size, 0, SOFT, Paint.Align.LEFT, 0f);
                TP.setTextSize(size * u);
                cx += sw + gap;
            }
            return y + lh;
        }
    }
    // ------------------------------------------------------------------ 資訊列的詳細頁（技術宅、金融圈、生活通共用一套）

    /**
     * 版面跟藝文頁、新聞頁同一套：最上面一排分頁（跟資訊列的小工具同名、同順序），左邊一列項目，右邊是選到那一項的詳細內容（大字、圖表、數據）。
     * 左右＝換分頁；上下＝換這一頁裡的項目；確定＝那一項有事可做才有作用（右下角會寫明）。
     * 每個類型只負責「列出分頁和項目」（finance／geek／life），畫法全部共用。
     */
    static final class PanelScreen extends Full {
        int type, tab, row;
        private int top;
        private final int[] pos = new int[16];
        private volatile String note = "";
        private Tab[] tabs = new Tab[0];
        private static final float AX = 200f, LX = 56f, LW = 344f, LY = 114f, RH = 46f, PX = 440f, PW = 464f, PY = 114f, PH = 388f;
        private static final int VIS = 8;
        static final int UP = 0xFFFF7A7A, DOWN = 0xFF6FD79A;

        static final class Det {
            String title = "", big = "", unit = "", line = "", cap = "", text = "", hint = "";
            int lineCol = SOFT, ccol = WHITE;
            /** graph＝這一項有圖表（資料還沒來也留位置）。 */
            boolean graph;
            float[] chart;
            /** 堆疊圖：[類別][天] 的佔比（%），每天加起來 100；hl＝要凸顯哪一類。 */
            float[][] stack;
            int hl = -1;
            double base;
            float lo = Float.NaN, hi, gauge = -1f;
            final java.util.ArrayList<String[]> stats = new java.util.ArrayList<>();

            Det st(String k, String v) {
                if (v != null && !v.isEmpty()) stats.add(new String[]{k, v});
                return this;
            }

            /** 座標軸：yu＝縱軸單位（空的就用大字旁邊那個單位），xu＝橫軸是什麼，xl＝橫軸的刻度（每一點一個，或由左到右平均分布的幾個）。 */
            String yu = "", xu = "";
            String[] xl;
            /** ≥0：橫軸是一小時一點，第一點是「今天 0 點起算的第幾個小時」。刻度落在整點的倍數上，跨日畫一條直的虛線。 */
            int hr0 = -1;

            Det ax(String yu, String xu, String... xl) {
                this.yu = yu;
                this.xu = xu;
                this.xl = xl;
                return this;
            }

            Det plot(float[] h, float lo, float hi, String cap) {
                if (cap.contains("最近一分鐘")) ax("", "時間", "60 秒前", "50 秒前", "40 秒前", "30 秒前", "20 秒前", "10 秒前", "現在");
                else if (cap.contains("0 點到 24 點")) {
                    xu = "時";
                    hr0 = 0;
                }
                graph = true;
                chart = h;
                this.lo = lo;
                this.hi = hi;
                this.cap = cap;
                return this;
            }
        }

        static final class Row {
            String label = "", sub = "", value = "";
            int vcol = SOFT;
            final Det d = new Det();
            Runnable ok;
        }

        static final class Tab {
            final String name, from;
            final java.util.ArrayList<Row> rows = new java.util.ArrayList<>();

            Tab(String name, String from) {
                this.name = name;
                this.from = from;
            }

            Row add(String label, String sub, String value, int vcol) {
                Row r = new Row();
                r.label = label;
                r.sub = sub == null ? "" : sub;
                r.value = value == null ? "" : value;
                r.vcol = vcol;
                r.d.title = label;
                rows.add(r);
                return r;
            }
        }

        private static final class Snap {
            Tab[] tabs;
            int tab, row, top, type;
        }

        @Override
        void open(Launcher l) {
            row = top = 0;
            java.util.Arrays.fill(pos, 0);
            note = "";
            rebuild = true;
            fresh = null;
            all();
        }

        // 每一類的全部分頁要重算幾十樣東西的走勢與字串：只在打開時算一次；之後定時更新的在背景執行緒算好再換上，
        // 上下選項目、左右換分頁都用現成的，繪圖執行緒不會被卡住。
        private volatile Tab[] fresh;
        private volatile int freshType = -1;
        private volatile boolean building;
        private volatile boolean rebuild = true;
        private int builtType = -1;

        private Tab[] build(Launcher l, int ty) {
            long t0 = SystemClock.uptimeMillis();
            Tab[] t = ty == Geek.FINANCE ? finance(l) : ty == Geek.LIFE ? life(l) : ty == Geek.WEATHER ? weather(l) : geek(l);
            long dt = SystemClock.uptimeMillis() - t0;
            if (dt > 30) android.util.Log.w("SnellGlass", "panel build type " + ty + " " + dt + " ms");
            return t;
        }

        /** 定時更新：在背景算新的一份，好了再請繪圖執行緒重畫。 */
        void refresh(final Launcher l) {
            if (building) return;
            building = true;
            final int ty = type;
            new Thread(() -> {
                try {
                    Tab[] t = build(l, ty);
                    freshType = ty;
                    fresh = t;
                    stale = true;
                } catch (Throwable e) {
                    android.util.Log.w("SnellGlass", "panel build", e);
                } finally {
                    building = false;
                }
            }, "panel-build").start();
        }

        private int count() {
            return tab < tabs.length ? tabs[tab].rows.size() : 0;
        }

        @Override
        Object snap(Launcher l) {
            Tab[] nt = fresh;
            if (nt != null && freshType == type) {
                fresh = null;
                tabs = nt;
                builtType = type;
            } else if (builtType != type || rebuild) {
                tabs = build(l, type);
                builtType = type;
            }
            rebuild = false;
            tab = Math.max(0, Math.min(tabs.length - 1, tab));
            row = Math.max(0, Math.min(Math.max(0, count() - 1), row));
            follow();
            Snap s = new Snap();
            s.tabs = tabs;
            s.tab = tab;
            s.row = row;
            s.top = top;
            s.type = type;
            return s;
        }

        @Override
        float[] detailRect() {
            return new float[]{PX - 8f, PY - 6f, PW + 16f, PH + 12f};
        }

        private void follow() {
            int c = count(), t = top;
            if (row - 1 < t) t = row - 1;
            if (row + 1 > t + VIS - 1) t = row + 2 - VIS;
            t = Math.max(0, Math.min(Math.max(0, c - VIS), t));
            if (t != top) {
                top = t;
                dirtyBase = true;
            }
        }

        @Override
        int sels(Launcher l, float[][] o) {
            if (count() == 0) return 0;
            set(o[0], LX - 12f, LY + (row - top) * RH, LW + 24f, RH - 4f, 14f);
            return 1;
        }

        private void pick(int i, int dir) {
            row = i;
            follow();
            kickDir = dir;
            kickH = false;
            dirtyDetail = true;
        }

        @Override
        boolean move(int dx, int dy) {
            if (dx != 0) {
                int nt = tab + dx;
                if (nt < 0 || nt >= tabs.length) return false;
                pos[tab] = row;
                tab = nt;
                row = pos[tab];
                top = 0;
                if (!note.isEmpty()) rebuild = true;
                note = "";
                follow();
                kickDir = dx;
                kickH = true;
                all();
                return true;
            }
            int ni = row + dy;
            if (ni < 0 || ni >= count()) return false;
            pick(ni, dy);
            return true;
        }

        @Override
        void ok() {
            if (tab >= tabs.length || row >= tabs[tab].rows.size()) return;
            Row r = tabs[tab].rows.get(row);
            if (r.ok != null) r.ok.run();
        }

        @Override
        void tap(Launcher l, float x, float y) {
            if (y < 104f) {
                if (x < AX - 16f) move(-1, 0);
                else if (x > AX + 110f) move(1, 0);
            } else if (x >= LX - 12f && x <= LX + LW + 12f && y >= LY) {
                int i = top + (int) ((y - LY) / RH);
                if (i >= count()) return;
                if (i != row) pick(i, i > row ? 1 : -1);
                else ok();
            }
        }

        @Override
        boolean slides() {
            return true;
        }

        @Override
        int slideLayer() {
            return 1;
        }

        @Override
        boolean selSlides(int i, boolean horiz) {
            return false;
        }

        @Override
        boolean canSlide(int dir) {
            return row + dir >= 0 && row + dir < count();
        }

        @Override
        boolean canStep(int dir) {
            return tab + dir >= 0 && tab + dir < tabs.length;
        }

        @Override
        boolean hsteps(float x, float y) {
            return true;
        }

        // ---------------------------------------------------------- 共用的小工具

        private static String n0(double v) {
            return String.format(java.util.Locale.US, "%,.0f", v);
        }

        private static String nd(double v, int dec) {
            return String.format(java.util.Locale.US, "%,." + dec + "f", v);
        }

        private static String sg(double v, int dec) {
            return (v > 0 ? "+" : v < 0 ? "−" : "") + nd(Math.abs(v), dec);
        }

        private static int tone(double v) {
            return v > 0 ? UP : v < 0 ? DOWN : SOFT;
        }

        /** 一檔報價的詳細：大字是現價，下面一行漲跌。 */
        private static void quote(Det d, Finance.Q q, int dec) {
            d.graph = true;
            if (q == null) {
                d.big = "—";
                d.line = "資料讀取中";
                d.lineCol = FAINT;
                return;
            }
            d.big = nd(q.last, dec);
            d.line = sg(q.diff(), dec) + "（" + sg(q.pct(), 2) + "%）";
            d.lineCol = d.ccol = tone(q.diff());
        }

        /** 一段走勢的最高、最低；回傳頭尾的漲跌幅（%），沒有資料是 NaN。 */
        private static double span(Det d, float[] h, int dec, String word) {
            if (h == null || h.length < 2) return Double.NaN;
            float lo = h[0], hi = h[0];
            for (float v : h) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
            d.st(word + "最高", nd(hi, dec)).st(word + "最低", nd(lo, dec));
            return h[0] > 0 ? (h[h.length - 1] - h[0]) / h[0] * 100.0 : 0;
        }

        private static boolean money(String s, int sp) {
            return sp > 0 && sp < s.length() - 1 && s.substring(sp + 1).matches("[0-9.]+");
        }

        // ---------------------------------------------------------- 金融圈

        /** 跟 Finance.COIN_IDS 同順序。 */
        private static final String[] COIN_ZH = {"比特幣", "以太幣", "泰達幣", "USD Coin", "Dai", "幣安幣", "Solana", "瑞波幣", "艾達幣", "狗狗幣", "波場", "萊特幣", "比特幣現金", "Chainlink", "恆星幣", "門羅幣"};
        private static final String[] COIN_NOTE = {
                "2009 年上線，第一個也是市值最大的加密貨幣，總量上限 2,100 萬枚。",
                "2015 年上線，最大的智慧合約平台，多數去中心化金融和穩定幣都在它上面運作。",
                "流通量最大的美元穩定幣，由 Tether 公司發行，宣稱以美元資產 1:1 支撐；是加密貨幣交易最常用的計價單位。價格偏離 1 美元表示市場對它的兌付有疑慮。",
                "由 Circle 發行的美元穩定幣，儲備以現金和短期美國公債為主，定期公布查核報告。",
                "去中心化的美元穩定幣，由 MakerDAO（Sky）的智慧合約以超額抵押的加密資產發行，沒有單一發行公司。",
                "幣安交易所和 BNB Chain 的平台幣，用於手續費折抵和鏈上交易。",
                "2020 年上線的高速公鏈，交易費低，穩定幣和迷因幣的交易量大。",
                "Ripple 公司推動的跨境支付網路 XRP Ledger 的原生貨幣，2012 年上線。",
                "Cardano 公鏈的原生貨幣，2017 年上線，強調學術審查的開發方式。",
                "2013 年以玩笑起家的迷因幣，沒有總量上限，價格容易受社群話題影響。",
                "TRON 公鏈的原生貨幣；泰達幣有很大一部分在這條鏈上流通。",
                "2011 年上線，從比特幣分支出來，出塊較快，是最老牌的加密貨幣之一。",
                "2017 年從比特幣分叉出來，主打較大的區塊和較低的轉帳費用。",
                "把鏈外資料（例如價格）提供給智慧合約的預言機網路的代幣。",
                "Stellar 網路的原生貨幣，2014 年上線，定位在跨境匯款。",
                "2014 年上線，預設隱藏交易金額與對象的隱私幣；部分交易所已下架。"};

        private static String big(double usd) {
            return usd >= 1e12 ? nd(usd / 1e12, 2) + " 兆美元" : usd >= 1e8 ? nd(usd / 1e8, 1) + " 億美元" : nd(usd / 1e4, 0) + " 萬美元";
        }

        private static final String[] RG = {"今日", "近 5 日", "近 1 個月", "近 6 個月", "近 1 年"}, RK = {null, "5d", "1mo", "6mo", "1y"};

        private Tab[] finance(Launcher l) {
            Geek g = l.geek();
            if (g == null) return new Tab[]{new Tab("金融圈", "資料讀取中")};
            final Finance fin = g.fin;
            fin.touch();
            fin.extra();
            // 1. 加權指數：上下換區間
            Tab t1 = new Tab("加權指數", "臺灣證券交易所；走勢來自 Yahoo Finance");
            Finance.Q q = fin.taiex;
            for (int i = 0; i < RG.length; i++) {
                float[] h = i == 0 ? fin.taiexH : fin.range("%5ETWII", RK[i]);
                Row r = t1.add(RG[i], i == 0 ? "盤中每 5 分鐘一點" : i == 1 ? "每 30 分鐘一點" : "每個交易日一點", "", SOFT);
                Det d = r.d;
                d.title = "加權指數";
                quote(d, q, 2);
                d.chart = h;
                if (i == 0) d.ax("點", "時間", "09:00", "10:30", "12:00", "13:30");
                else d.ax("點", "日期", back(new int[]{0, 6, 30, 182, 365}[i], 7));
                d.cap = RG[i] + "走勢" + (i == 0 ? "・虛線是昨收" : "");
                if (i == 0) {
                    d.base = q == null ? 0 : q.prev;
                    if (q != null) {
                        r.value = sg(q.pct(), 2) + "%";
                        r.vcol = tone(q.diff());
                        d.st("昨收", nd(q.prev, 2));
                    }
                    if (fin.turnover >= 0) d.st("成交金額", n0(fin.turnover) + " 億");
                    if (fin.taiexHi > 0 && fin.taiexLo > 0) {
                        d.st("最高", nd(fin.taiexHi, 2)).st("最低", nd(fin.taiexLo, 2));
                        if (q != null && q.prev > 0) d.st("振幅", nd((fin.taiexHi - fin.taiexLo) / q.prev * 100.0, 2) + "%");
                    }
                } else {
                    double p = span(d, h, 0, "區間");
                    if (!Double.isNaN(p)) {
                        r.value = sg(p, 2) + "%";
                        r.vcol = d.ccol = tone(p);
                        d.st("區間漲跌", sg(p, 2) + "%");
                    } else {
                        r.value = "讀取中";
                        r.vcol = FAINT;
                    }
                }
            }
            double[] inst = fin.inst;
            if (inst != null) {
                String[] in = {"外資", "投信", "自營商"};
                for (int i = 0; i < 3; i++) {
                    Row r = t1.add(in[i] + "買賣超", "三大法人・" + fin.instDate, sg(inst[i], 1) + " 億", tone(inst[i]));
                    r.d.title = in[i] + (inst[i] >= 0 ? "買超" : "賣超");
                    r.d.big = nd(Math.abs(inst[i]), 1);
                    r.d.unit = "億元";
                    r.d.line = fin.instDate + " 收盤後公布";
                    for (int j = 0; j < 3; j++) r.d.st(in[j], sg(inst[j], 1) + " 億");
                    r.d.st("三大法人合計", sg(inst[3], 1) + " 億");
                    if (fin.turnover > 0) r.d.st("佔成交金額", nd(Math.abs(inst[3]) / fin.turnover * 100.0, 1) + "%");
                    r.d.text = i == 0 ? "外資是台股最大的單一買賣力道，買賣超金額常和當天指數方向、台幣匯率一起看。"
                            : i == 1 ? "投信是國內基金公司，季底和月底常有作帳行情，買賣集中在中小型股。"
                            : "自營商是券商自己的部位，含避險交易，短線進出多，金額通常比外資小。";
                }
            }
            String[][] sec = fin.sectors;
            if (sec != null && sec.length >= 6) {
                for (int side = 0; side < 2; side++) {
                    String[] top = side == 0 ? sec[0] : sec[sec.length - 1];
                    double tp = Double.parseDouble(top[1]);
                    Row r = t1.add(side == 0 ? "最強類股" : "最弱類股", top[0], sg(tp, 2) + "%", tone(tp));
                    r.d.title = side == 0 ? "漲最多的類股" : "跌最多的類股";
                    r.d.big = top[0];
                    r.d.line = sg(tp, 2) + "%";
                    r.d.lineCol = tone(tp);
                    for (int k = 0; k < 8 && k < sec.length; k++) {
                        String[] s = side == 0 ? sec[k] : sec[sec.length - 1 - k];
                        r.d.st(s[0], sg(Double.parseDouble(s[1]), 2) + "%");
                    }
                    int upN = 0;
                    for (String[] s : sec) if (Double.parseDouble(s[1]) > 0) upN++;
                    r.d.text = sec.length + " 個類股指數裡 " + upN + " 個上漲、" + (sec.length - upN) + " 個沒漲。這是前一個交易日收盤的資料，盤中不會變。";
                }
            }
            String[][] act = fin.active;
            if (act != null) {
                Row r = t1.add("成交量排行", "前一個交易日・前 " + act.length + " 名", act[0][0], SOFT);
                r.d.title = "成交量最大的股票";
                for (String[] s : act) r.d.st(s[0], s[1] + "（" + s[2] + "）");
                r.d.text = "照成交股數排，所以股價低的 ETF 容易排在前面。括號裡是當天漲跌。";
            }
            // 2. 台指期
            Tab t2 = new Tab("台指期", "臺灣期貨交易所・近月合約");
            q = fin.txf;
            Row r2 = t2.add(fin.txNight ? "夜盤" : "日盤", fin.txName, q == null ? "" : sg(q.pct(), 2) + "%", q == null ? SOFT : tone(q.diff()));
            r2.d.title = "台指期";
            quote(r2.d, q, 0);
            r2.d.chart = fin.txfH;
            r2.d.ax("點", "時間", "開始記錄", "現在");
            r2.d.base = q == null ? 0 : q.prev;
            r2.d.cap = "這一盤的走勢・琉璃開著時每分鐘記一點，剛開機還沒有線";
            if (q != null) {
                r2.d.st("參考價", n0(q.prev)).st("狀態", fin.txClosed ? "已收盤" : "交易中");
                Finance.Q ix = fin.taiex;
                if (ix != null && !fin.txNight) r2.d.st(q.last >= ix.last ? "正價差" : "逆價差", n0(Math.abs(q.last - ix.last)) + " 點");
            }
            // 3. 匯率與美股：上下換標的
            Tab t3 = new Tab("匯率與美股", "Yahoo Finance・今日走勢每 5 分鐘一點");
            String[] nm = {"美元／台幣", "道瓊工業", "標普 500", "那斯達克", "費城半導體", "台積電 ADR", "VIX 恐慌指數", "美國 10 年期公債殖利率", "美元指數", "黃金", "原油（西德州）", "日圓／台幣", "歐元／台幣", "人民幣／台幣"};
            Finance.Q[] qs = {fin.twd, fin.dji, fin.spx, fin.ndq, fin.sox, fin.tsm, fin.vix, fin.tnx, fin.dxy, fin.gold, fin.oil, fin.jpy, fin.eur, fin.cny};
            int[] dc = {2, 0, 0, 0, 0, 2, 2, 3, 2, 1, 2, 4, 2, 3};
            String[] why = {"台幣升值（數字變小）通常伴隨外資匯入，貶值時進口物價和出國花費會變貴。",
                    "美國 30 家大型企業，偏傳統產業。", "美國 500 家大型企業，最常用來代表美股整體。", "科技股比重高，和台股電子股的連動比較明顯。",
                    "30 家半導體公司的指數，台積電、聯發科等台灣半導體股常跟著它走。", "",
                    "用選擇權價格算出來的市場波動預期：20 以下算平靜，30 以上表示市場很緊張。",
                    "全球資金的定價基準：殖利率走高通常對成長股和債券價格不利。",
                    "美元對六種主要貨幣的強弱。美元走強時，新興市場（包含台股）的資金常會流出。",
                    "紐約期貨・美元／盎司。避險情緒高或實質利率下降時通常走強。",
                    "紐約期貨・美元／桶。會影響國內油價（中油每週依國際油價調整）和通膨。",
                    "1 日圓換多少台幣。", "1 歐元換多少台幣。", "1 人民幣換多少台幣。"};
            for (int i = 0; i < nm.length; i++) {
                Finance.Q x = qs[i];
                Row r = t3.add(nm[i], x == null ? "讀取中" : nd(x.last, dc[i]), x == null ? "" : sg(x.pct(), 2) + "%", x == null ? SOFT : tone(x.diff()));
                quote(r.d, x, dc[i]);
                if (x != null) {
                    r.d.chart = x.h;
                    r.d.ax("", "時間", "開盤", "現在");
                    r.d.base = x.prev;
                    r.d.cap = "今日走勢・虛線是昨收";
                    r.d.st("昨收", nd(x.prev, dc[i]));
                    span(r.d, x.h, dc[i], "今日");
                    r.d.text = why[i];
                    if (i == 5 && fin.twd != null && fin.tsmc > 0) {          // 1 單位 ADR＝5 股台積電
                        double fair = x.last * fin.twd.last / 5.0, prem = (fair / fin.tsmc - 1.0) * 100.0;
                        r.d.st("換算台股", nd(fair, 0) + " 元").st("台積電現股", nd(fin.tsmc, 0) + " 元").st(prem >= 0 ? "ADR 溢價" : "ADR 折價", nd(Math.abs(prem), 1) + "%");
                        r.d.text = "1 單位 ADR 等於 5 股台積電。用美元匯率換算回台股價格後，比現股貴就是溢價、便宜就是折價；美股收盤的 ADR 漲跌常被拿來看隔天台積電的開盤方向。";
                    }
                }
            }
            // 4. 開收盤、除息、公開申購
            Tab t4 = new Tab("開收盤與除息", "臺灣證券交易所的公告");
            long[] tw = g.session(java.util.TimeZone.getTimeZone("Asia/Taipei"), 9 * 60, 13 * 60 + 30, true);
            long[] us = g.session(java.util.TimeZone.getTimeZone("America/New_York"), 9 * 60 + 30, 16 * 60, false);
            for (int i = 0; i < 2; i++) {
                long[] m = i == 0 ? tw : us;
                Row r = t4.add(i == 0 ? "台股" : "美股", Geek.words(m[1]) + (m[0] == 1 ? "後收盤" : "後開盤"), m[0] == 1 ? "開盤中" : "休市", m[0] == 1 ? GOLD : FAINT);
                r.d.big = Geek.words(m[1]);
                r.d.line = m[0] == 1 ? "後收盤" : "後開盤";
                r.d.text = i == 0 ? "台股交易時間：週一到週五 09:00–13:30（臺北時間），國定假日與颱風停班日休市。"
                        : "美股交易時間：美東 09:30–16:00，換算臺北時間是晚上 9 點半或 10 點半開盤（依夏令時間）。";
            }
            String[] dv = fin.exDiv, sb = fin.subs;
            if (dv != null) for (String s : dv) {
                int sp = s.lastIndexOf(' ');
                boolean amt = money(s, sp);
                Row r = t4.add(amt ? s.substring(0, sp) : s, "除息", amt ? s.substring(sp + 1) + " 元" : "未公布", SOFT);
                r.d.big = amt ? s.substring(sp + 1) : "未公布";
                r.d.unit = amt ? "元" : "";
                r.d.line = "每股現金股利";
                r.d.text = "除息日當天才買進就領不到這次股利。資料是證交所公告的除權除息預告，只列近期的。";
            }
            if (sb != null) for (String s : sb) {
                int sp = s.lastIndexOf(' ');
                boolean amt = money(s, sp);
                Row r = t4.add(amt ? s.substring(0, sp) : s, "公開申購", amt ? s.substring(sp + 1) + " 元" : "", SOFT);
                r.d.big = amt ? s.substring(sp + 1) : "—";
                r.d.unit = amt ? "元" : "";
                r.d.line = "承銷價";
                r.d.text = "日期是申購期間。資料是證交所的公開申購公告，實際辦法以承銷商公告為準。";
            }
            // 5. 加密貨幣
            Tab t5 = new Tab("加密貨幣", "CoinGecko 報價；走勢來自 Yahoo Finance");
            Finance.Coin[] co = fin.coins;
            if (co == null) {
                Finance.Q[] cs = {fin.btc, fin.eth};
                String[] cn = {"比特幣", "以太幣"};
                for (int i = 0; i < 2; i++) {
                    Finance.Q x = cs[i];
                    Row r = t5.add(cn[i], x == null ? "讀取中" : n0(x.last) + " 美元", x == null ? "" : sg(x.pct(), 2) + "%", x == null ? SOFT : tone(x.diff()));
                    quote(r.d, x, 0);
                    r.d.unit = "美元";
                    if (x != null) {
                        r.d.line = "24 小時 " + sg(x.pct(), 2) + "%";
                        r.d.chart = x.h;
                        r.d.ax("美元", "時間", "24 小時前", "18", "12", "6", "現在");
                        r.d.cap = "今日走勢";
                        span(r.d, x.h, 0, "今日");
                    }
                }
            } else for (Finance.Coin k : co) {
                int ci = java.util.Arrays.asList(Finance.COIN_IDS).indexOf(k.id);
                boolean stable = ci >= 2 && ci <= 4;
                int dec = k.price >= 1000 ? 0 : k.price >= 1 ? 2 : 4;
                if (stable) dec = 4;
                Row r = t5.add(COIN_ZH[ci], k.sym + (stable ? "・美元穩定幣" : "") + "・市值第 " + k.rank, stable ? nd(k.price, 4) : sg(k.p24, 2) + "%", stable ? (Math.abs(k.price - 1.0) > 0.005 ? GOLD : SOFT) : tone(k.p24));
                r.d.title = COIN_ZH[ci] + "　" + k.sym;
                r.d.graph = true;
                r.d.big = nd(k.price, dec);
                r.d.unit = "美元";
                r.d.chart = k.spark;
                r.d.ax("美元", "日期", back(7, 8));
                r.d.cap = "近 7 天走勢・每小時一點";
                if (stable) {
                    double off = (k.price - 1.0) * 100.0;
                    r.d.line = Math.abs(off) < 0.05 ? "緊貼 1 美元" : "偏離 1 美元 " + sg(off, 2) + "%";
                    r.d.lineCol = Math.abs(off) > 0.5 ? GOLD : SOFT;
                    r.d.base = 1.0;
                } else {
                    r.d.line = "24 小時 " + sg(k.p24, 2) + "%";
                    r.d.lineCol = r.d.ccol = tone(k.p24);
                    if (!Double.isNaN(k.p7)) r.d.ccol = tone(k.p7);
                }
                if (!Double.isNaN(k.p7)) r.d.st("7 天", sg(k.p7, 2) + "%");
                if (!Double.isNaN(k.p30)) r.d.st("30 天", sg(k.p30, 2) + "%");
                r.d.st("市值", big(k.cap)).st("24 小時成交", big(k.vol));
                if (!stable) {
                    r.d.st("24 小時最高", nd(k.hi, dec)).st("24 小時最低", nd(k.lo, dec));
                    r.d.st("歷史最高", nd(k.ath, dec)).st("距離最高", sg(k.athPct, 1) + "%");
                } else if (k.cap > 0) r.d.st("成交／市值", nd(k.vol / k.cap * 100.0, 1) + "%");
                r.d.text = COIN_NOTE[ci];
            }
            if (fin.fng >= 0) {
                int v = fin.fng;
                String w = v < 25 ? "極度恐懼" : v < 45 ? "恐懼" : v < 55 ? "中性" : v < 75 ? "貪婪" : "極度貪婪";
                Row r = t5.add("恐懼與貪婪指數", "alternative.me・每天更新", v + "・" + w, v < 25 || v >= 75 ? GOLD : SOFT);
                r.d.big = String.valueOf(v);
                r.d.unit = "／100";
                r.d.line = w;
                r.d.gauge = v / 100f;
                r.d.text = "用波動、成交量、社群熱度等算出來的市場情緒：0 是極度恐懼，100 是極度貪婪。只是情緒的溫度計，不代表接下來的漲跌。";
            }
            if (fin.btcDom >= 0) {
                Row r = t5.add("比特幣市佔", "CoinGecko", nd(fin.btcDom, 1) + "%", SOFT);
                r.d.big = nd(fin.btcDom, 1);
                r.d.unit = "%";
                r.d.gauge = (float) (fin.btcDom / 100.0);
                if (fin.capUsd > 0) r.d.st("加密貨幣總市值", nd(fin.capUsd, 2) + " 兆美元");
                r.d.text = "比特幣佔全部加密貨幣市值的比例。市佔上升通常表示資金從其他幣回到比特幣。";
            }
            return new Tab[]{t1, t2, t4, t3, t5};        // 跟資訊列卡片同順序：加權、台指期、開收盤與除息、匯率與美股、加密貨幣
        }

        // ---------------------------------------------------------- 技術宅

        private Tab[] geek(final Launcher l) {
            Geek g = l.geek();
            if (g == null) return new Tab[]{new Tab("技術宅", "資料讀取中")};
            // 1. CPU
            Tab t1 = new Tab("CPU", "每秒取樣一次");
            float[] hc = g.hist(g.hCpu);
            String freq = g.ghz > 0f ? nd(g.ghz, 2) + " GHz" : "";
            String temp = Pages.temp();
            Row r = t1.add("整體", android.os.Build.HARDWARE + "・" + g.cores + " 核", Math.round(g.cpu) + "%", g.cpu > 85f ? GOLD : SOFT);
            r.d.title = "CPU 使用率";
            r.d.big = String.valueOf(Math.round(g.cpu));
            r.d.unit = "%";
            r.d.plot(hc, 0f, 100f, "最近一分鐘");
            r.d.st("晶片", android.os.Build.HARDWARE).st("核心", g.cores + " 個").st("頻率", freq).st("溫度", temp);
            if (g.cpuByFreq) {
                r.label = "頻率負載";
                r.d.title = "CPU 頻率負載（估計）";
                r.d.text = "這台電視不讓 App 讀真正的 CPU 使用率。這裡是各核心目前頻率佔最高頻率的比例；晶片只有幾段頻率，所以數字只會在幾個值之間跳。真正量得到的是下一列「琉璃本身」。";
            }
            float[] hs = g.hist(g.hSelf);
            Row rs0 = t1.add("琉璃本身", "琉璃這個 App 用掉的 CPU", nd(g.self, 1) + "%", g.self > 50f ? GOLD : SOFT);
            rs0.d.title = "琉璃本身的 CPU 使用率";
            rs0.d.big = nd(g.self, 1);
            rs0.d.unit = "%";
            rs0.d.plot(hs, Float.NaN, 0f, "佔全部核心的比例・最近一分鐘");
            rs0.d.text = "這個數字是實際量到的，越低越好；畫面靜止時應該接近 0。";
            for (int k = 0; k < g.cores && k < g.core.length; k++) {
                Row rk = t1.add("核心 " + (k + 1), "", Math.round(g.core[k]) + "%", g.core[k] > 85f ? GOLD : SOFT);
                rk.d.big = String.valueOf(Math.round(g.core[k]));
                rk.d.unit = "%";
                rk.d.gauge = g.core[k] / 100f;
                rk.d.plot(hc, 0f, 100f, "整體使用率・最近一分鐘");
            }
            // 2. GPU
            Tab t2 = new Tab("GPU", "琉璃自己畫面的更新率");
            float[] hf = g.hist(g.hFps);
            Row a = t2.add("畫面更新率", g.gpuName, g.fps + " fps", SOFT);
            a.d.big = String.valueOf(g.fps);
            a.d.unit = "fps";
            a.d.plot(hf, 0f, 62f, "最近一分鐘");
            a.d.st("繪圖晶片", g.gpuName).st("渲染解析度", l.r.W + " × " + l.r.H).st("面板解析度", panelRes(l.act)).st("背景", Backdrop.NAMES[l.conf.bg]);
            Row b = t2.add("每格時間", "超過 25 毫秒就會覺得卡", nd(g.frameMs, 1) + " ms", g.frameMs > 25f ? GOLD : SOFT);
            b.d.big = nd(g.frameMs, 1);
            b.d.unit = "毫秒";
            float[] hm = new float[hf.length];
            for (int i = 0; i < hm.length; i++) hm[i] = hf[i] > 0.5f ? Math.min(100f, 1000f / hf[i]) : 0f;
            b.d.plot(hm, 0f, 50f, "每格時間・最近一分鐘・越低越順・虛線是 25 毫秒");
            b.d.base = 25.0;
            if (g.bgDiv > 1) {
                Row c2 = t2.add("背景動畫", "背景每 " + g.bgDiv + " 格才重算一次", g.fps / g.bgDiv + " fps", SOFT);
                c2.d.big = String.valueOf(g.fps / g.bgDiv);
                c2.d.unit = "fps";
                c2.d.text = "背景比較吃效能時會自動降低更新率，前景的文字和焦點動畫不受影響。可以在「設定 → 背景」調整。";
            }
            if (g.gpu >= 0f) {
                Row c3 = t2.add("GPU 使用率", "", Math.round(g.gpu) + "%", g.gpu > 90f ? GOLD : SOFT);
                c3.d.big = String.valueOf(Math.round(g.gpu));
                c3.d.unit = "%";
                c3.d.gauge = g.gpu / 100f;
            }
            // 3. 記憶體
            Tab t3 = new Tab("記憶體", "記憶體與儲存空間");
            long[] m = l.act.memory();
            float tot = m[1] / 1024f, av = m[0] / 1024f;
            Row m1 = t3.add("記憶體", "可用 " + nd(av, 1) + " GB", nd(tot - av, 1) + " / " + nd(tot, 1) + " GB", tot > 0 && av / tot < 0.15f ? GOLD : SOFT);
            m1.d.big = nd(tot - av, 1);
            m1.d.unit = "GB 使用中";
            m1.d.gauge = tot > 0 ? (tot - av) / tot : 0f;
            m1.d.st("全部", nd(tot, 1) + " GB").st("可用", nd(av, 1) + " GB");
            final String nt = note;
            Row m2 = t3.add("清理記憶體", "結束背景程式", nt, GOLD);
            m2.d.big = nt;
            m2.d.text = "把不在前景的 App 結束掉，騰出記憶體。正在播放的音樂或下載可能會中斷；琉璃自己和系統的主畫面不會被結束。";
            m2.d.hint = "確定：清理";
            m2.ok = () -> {
                note = "清理中…";
                rebuild = true;
                stale = true;
                new Thread(() -> {
                    long f = l.act.clean();
                    note = "多出 " + f + " MB";
                    rebuild = true;
                    stale = true;
                }, "clean").start();
            };
            long[] st = Pages.storage();
            Row m3 = t3.add("儲存空間", "可用 " + nd(st[0] / 1024f, 1) + " GB", nd((st[1] - st[0]) / 1024f, 1) + " / " + nd(st[1] / 1024f, 1) + " GB", SOFT);
            m3.d.big = nd(st[0] / 1024f, 1);
            m3.d.unit = "GB 可用";
            m3.d.gauge = 1f - st[0] / (float) Math.max(1, st[1]);
            m3.d.st("全部", nd(st[1] / 1024f, 1) + " GB").st("已用", nd((st[1] - st[0]) / 1024f, 1) + " GB");
            // 4. 網路
            Tab t4 = new Tab("網路", "延遲是連到外部伺服器的來回時間");
            float[] hp = g.hist(g.hPing);
            String ip = l.act.ip();
            Row n1 = t4.add("延遲", "", g.ping >= 0f ? Math.round(g.ping) + " ms" : g.pinged ? "斷線" : "測量中…", g.pinged && (g.ping < 0f || g.ping > 80f) ? GOLD : SOFT);
            n1.d.big = g.ping >= 0f ? String.valueOf(Math.round(g.ping)) : "—";
            n1.d.unit = "毫秒";
            n1.d.plot(hp, 0f, 120f, "最近一分鐘");
            if (g.gate >= 0f) n1.d.st("到路由器", Math.round(g.gate) + " ms");
            n1.d.st("抖動", nd(g.jitter, 1) + " ms").st("位址", ip);
            Row n2 = t4.add("下載", "這台裝置目前的流量", nd(g.down, 1) + " Mbps", SOFT);
            n2.d.big = nd(g.down, 1);
            n2.d.unit = "Mbps";
            n2.d.plot(g.hist(g.hDown), Float.NaN, 0f, "下載流量・最近一分鐘");
            n2.d.text = "這是裝置現在實際在傳的量，不是測速；沒有在看影片或下載時接近 0 是正常的。";
            Row n3 = t4.add("上傳", "這台裝置目前的流量", nd(g.up, 1) + " Mbps", SOFT);
            n3.d.big = nd(g.up, 1);
            n3.d.unit = "Mbps";
            n3.d.plot(g.hist(g.hUp), Float.NaN, 0f, "上傳流量・最近一分鐘");
            n3.d.text = n2.d.text;
            Row n4 = t4.add("網路設定", ip, "", SOFT);
            n4.d.text = "打開系統的 Wi‑Fi 與網路設定。";
            n4.d.hint = "確定：打開";
            n4.ok = () -> l.act.openSettings(android.provider.Settings.ACTION_WIFI_SETTINGS);
            // 5. 系統
            Tab t5 = new Tab("系統", "這台裝置");
            long up = android.os.SystemClock.elapsedRealtime() / 60000L;
            String upS = (up >= 1440 ? up / 1440 + " 天 " : "") + (up % 1440) / 60 + " 小時 " + up % 60 + " 分";
            String ver = "";
            try {
                ver = l.act.getPackageManager().getPackageInfo(l.act.getPackageName(), 0).versionName;
            } catch (Throwable ignored) {
            }
            String[][] sys = {{"型號", android.os.Build.MODEL}, {"廠牌", android.os.Build.MANUFACTURER}, {"Android 版本", android.os.Build.VERSION.RELEASE}, {"開機時間", upS},
                    {"溫度", temp == null ? "" : temp}, {"渲染解析度", l.r.W + " × " + l.r.H}, {"系統輸出", outRes(l.act)}, {"面板解析度", panelRes(l.act)}, {"琉璃版本", ver}};
            for (String[] s : sys) {
                if (s[1] == null || s[1].isEmpty()) continue;
                Row rs = t5.add(s[0], "", s[1], SOFT);
                rs.d.big = s[1];
                rs.d.st("型號", android.os.Build.MODEL).st("Android", android.os.Build.VERSION.RELEASE + "（API " + android.os.Build.VERSION.SDK_INT + "）").st("晶片", android.os.Build.HARDWARE)
                        .st("開機", upS).st("琉璃", ver);
            }
            return new Tab[]{t1, t2, t3, t4, t5};
        }

        /** 第 k 種油最近 days 天（0＝全部）的走勢和統計；回傳這段期間的漲跌（給清單右邊用）。 */
        private static String oilSpan(Det d, Life lf, int k, String word, int days) {
            float[][] hh = lf.oilH;
            String[][] dd = lf.oilHDay;
            d.graph = true;
            d.cap = word + "的牌價・還沒有歷史資料";
            if (hh == null || dd == null || hh[k] == null) return "";
            float[] h = hh[k];
            String[] day = dd[k];
            int from = 0;
            if (days > 0) {
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.add(java.util.Calendar.DAY_OF_YEAR, -days);
                String cut = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(c.getTime());
                while (from < h.length - 2 && day[from].compareTo(cut) < 0) from++;
            }
            float[] v = java.util.Arrays.copyOfRange(h, from, h.length);
            int lo = 0, hi = 0;
            for (int i = 0; i < v.length; i++) {
                if (v[i] < v[lo]) lo = i;
                if (v[i] > v[hi]) hi = i;
            }
            d.chart = v;
            String[] xs = new String[v.length];
            for (int i = 0; i < xs.length; i++) xs[i] = day[from + i].length() >= 10 ? (days == 0 || days > 400 ? day[from + i].substring(0, 4) : day[from + i].substring(5).replace('-', '/')) : day[from + i];
            d.ax("元／公升", days == 0 || days > 400 ? "年" : "日期", xs);
            d.cap = day[from].replace('-', '/') + " 到 " + day[day.length - 1].replace('-', '/') + "・每次調價一點";
            float chg = v[v.length - 1] - v[0], last = v.length >= 2 ? v[v.length - 1] - v[v.length - 2] : 0f;
            d.line = last == 0f ? "這一週沒有調整" : "這一週" + (last > 0 ? "漲 " : "跌 ") + nd(Math.abs(last), 1) + " 元";
            d.lineCol = tone(last);
            d.st(word + "最高", nd(v[hi], 1) + "（" + day[from + hi].substring(2).replace('-', '/') + "）").st(word + "最低", nd(v[lo], 1) + "（" + day[from + lo].substring(2).replace('-', '/') + "）");
            d.st(word + "漲跌", sg(chg, 1) + " 元").st("調價次數", (v.length - 1) + " 次");
            return sg(chg, 1) + " 元";
        }

        // ---------------------------------------------------------- 氣象通

        private static final String[] WK = {"週日", "週一", "週二", "週三", "週四", "週五", "週六"};

        private static String dayName(Weather.Now w, int k) {
            if (k == 0) return "今天";
            if (k == 1) return "明天";
            try {
                String s = w.dDate[k];
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.set(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(5, 7)) - 1, Integer.parseInt(s.substring(8, 10)));
                return Integer.parseInt(s.substring(5, 7)) + "/" + Integer.parseInt(s.substring(8, 10)) + " " + WK[c.get(java.util.Calendar.DAY_OF_WEEK) - 1];
            } catch (Throwable e) {
                return "第 " + (k + 1) + " 天";
            }
        }

        /** 第 k 天 0–24 點的一條逐時數列；資料不夠回 null。 */
        private static float[] dayOf(float[] h, int hours, int k) {
            int a = k * 24, b = Math.min(hours, a + 24);
            return h == null || b - a < 2 ? null : java.util.Arrays.copyOfRange(h, a, b);
        }

        private Tab[] weather(Launcher l) {
            Weather.Now w = l.now;
            Geek g = l.geek();
            Weather.touchAll();
            int ci = Weather.index(l.conf.city);
            String place = Weather.NAMES[ci] + l.conf.town;
            if (w == null || w.days < 1 || w.hours < 24) {
                Tab t = new Tab("氣象通", place);
                t.add("等待天氣資料", "", "", FAINT);
                return new Tab[]{t};
            }
            int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            float[] prob = new float[w.hours];
            for (int i = 0; i < w.hours; i++) prob[i] = w.hProb[i];
            // 1. 降雨：一天一列
            Tab t1 = new Tab("降雨", place + "・Open-Meteo 的預報");
            for (int k = 0; k < w.days; k++) {
                Row r = t1.add(dayName(w, k), Weather.text(w.dCode[k]), w.dRain[k] + "%", w.dRain[k] >= 60 ? GOLD : SOFT);
                r.d.title = dayName(w, k) + "的降雨機率";
                r.d.big = String.valueOf(w.dRain[k]);
                r.d.unit = "%";
                r.d.line = Weather.text(w.dCode[k]) + (w.dSum[k] > 0.05f ? "・預估雨量 " + nd(w.dSum[k], 1) + " 毫米" : "");
                r.d.plot(dayOf(prob, w.hours, k), 0f, 100f, "0 點到 24 點每小時的降雨機率・縱軸 0–100%");
                for (int s = 0; s < 8; s++) if (w.has(k, s)) r.d.st(String.format(java.util.Locale.US, "%02d–%02d 點", s * 3, s * 3 + 3), w.slotProb(k, s) + "%");
            }
            // 2. 紫外線與空氣
            Tab t2 = new Tab("紫外線", place + "・紫外線指數；空氣品質來自環境部");
            if (g != null && g.feeds.aqi >= 0) {
                int a = g.feeds.aqi;
                String lv = a <= 50 ? "良好" : a <= 100 ? "普通" : a <= 150 ? "對敏感族群不健康" : a <= 200 ? "不健康" : "非常不健康";
                Row r = t2.add("空氣品質", "AQI・最近的測站", a + "・" + lv, a > 100 ? GOLD : SOFT);
                r.d.big = String.valueOf(a);
                r.d.unit = "AQI";
                r.d.line = lv;
                r.d.lineCol = a > 100 ? GOLD : SOFT;
                r.d.gauge = Math.min(1f, a / 300f);
                if (g.feeds.pm25 >= 0f) r.d.st("PM2.5", nd(g.feeds.pm25, 0) + " 微克／立方公尺");
                r.d.text = "AQI 100 以下一般人可以正常活動；超過 100 敏感族群要減少戶外活動，超過 150 所有人都該減少。";
            }
            for (int k = 0; k < w.days; k++) {
                Row r = t2.add(dayName(w, k), "紫外線最高", nd(w.dUv[k], 0) + "・" + Weather.uvLevel(w.dUv[k]), w.dUv[k] >= 8f ? GOLD : SOFT);
                r.d.title = dayName(w, k) + "的紫外線";
                r.d.big = nd(w.dUv[k], 0);
                r.d.line = Weather.uvLevel(w.dUv[k]);
                r.d.plot(dayOf(w.hUv, w.hours, k), 0f, 12f, "0 點到 24 點的紫外線指數・縱軸 0–12");
                r.d.yu = "指數";
                r.d.text = "指數 6 以上要防曬，8 以上盡量避免在上午 10 點到下午 2 點待在戶外。";
            }
            // 3. 日出日落
            Tab t3 = new Tab("日出日落", place);
            for (int k = 0; k < w.days; k++) {
                Row r = t3.add(dayName(w, k), "", w.dRise[k] + " – " + w.dSet[k], SOFT);
                r.d.title = dayName(w, k);
                r.d.big = w.dRise[k] + " – " + w.dSet[k];
                r.d.st("日出", w.dRise[k]).st("日落", w.dSet[k]);
                try {
                    int a = Integer.parseInt(w.dRise[k].substring(0, 2)) * 60 + Integer.parseInt(w.dRise[k].substring(3, 5));
                    int b = Integer.parseInt(w.dSet[k].substring(0, 2)) * 60 + Integer.parseInt(w.dSet[k].substring(3, 5));
                    r.d.line = "白天 " + (b - a) / 60 + " 小時 " + (b - a) % 60 + " 分";
                    r.d.gauge = (b - a) / 1440f;
                } catch (Throwable ignored) {
                }
            }
            // 4. 體感：接下來每 3 小時一列
            Tab t4 = new Tab("體感", place + "・體感溫度把濕度和風算進去");
            for (int s = 0; s < 8; s++) {
                int i = Math.min(w.hours - 1, hr + s * 3);
                int a = Math.min(w.hours - 2, hr), b = Math.min(w.hours, a + 48);
                Row r = t4.add(s == 0 ? "現在" : (i >= 24 ? "明天 " : "") + String.format(java.util.Locale.US, "%02d:00", i % 24), Weather.text(w.hCode[i]), Math.round(w.hFeel[i]) + "°", SOFT);
                r.d.title = (s == 0 ? "現在" : (i >= 24 ? "明天 " : "今天 ") + i % 24 + " 點") + "的體感溫度";
                r.d.big = String.valueOf(Math.round(s == 0 ? w.feels : w.hFeel[i]));
                r.d.unit = "°C";
                r.d.line = "實際 " + Math.round(s == 0 ? w.temp : w.hTemp[i]) + "°C・" + Weather.text(w.hCode[i]);
                r.d.plot(java.util.Arrays.copyOfRange(w.hFeel, a, b), Float.NaN, 0f, "從現在起 " + (b - a) + " 小時的體感溫度・直的虛線是換日");
                r.d.yu = "°C";
                r.d.xu = "時";
                r.d.hr0 = a;
                r.d.st("濕度", w.hHum[i] + "%").st("風", Weather.windDir(w.hDir[i]) + " " + Math.round(w.hWind[i]) + " 公里／時");
                r.d.st("降雨機率", w.hProb[i] + "%").st("紫外線", nd(w.hUv[i], 0));
            }
            // 5. 特報
            Tab t5 = new Tab("特報", "中央氣象署・" + Weather.NAMES[ci]);
            String[] al = g == null ? null : g.feeds.alerts;
            if (al == null) t5.add("讀取中…", "", "", FAINT);
            else if (al.length == 0) {
                Row r = t5.add("目前沒有特報", Weather.NAMES[ci], "", SOFT);
                r.d.big = "沒有特報";
                r.d.text = "氣象署發布大雨、豪雨、強風、低溫、高溫、濃霧或颱風等特報時會列在這裡。";
            } else for (String s : al) {
                int k = s.indexOf('・');
                Row r = t5.add(k > 0 ? s.substring(0, k) : s, k > 0 ? s.substring(k + 1) : "", "", GOLD);
                r.d.text = k > 0 ? s.substring(k + 1) : s;
            }
            // 6. 一週
            Tab t6 = new Tab("一週", place + "・" + w.days + " 天預報");
            for (int k = 0; k < w.days; k++) {
                Row r = t6.add(dayName(w, k), Weather.text(w.dCode[k]) + "・降雨 " + w.dRain[k] + "%", w.dLo[k] + "° – " + w.dHi[k] + "°", SOFT);
                r.d.title = dayName(w, k) + "・" + Weather.text(w.dCode[k]);
                r.d.big = w.dLo[k] + "° – " + w.dHi[k] + "°";
                r.d.plot(dayOf(w.hTemp, w.hours, k), Float.NaN, 0f, "0 點到 24 點的氣溫");
                r.d.yu = "°C";
                r.d.st("降雨機率", w.dRain[k] + "%").st("預估雨量", nd(w.dSum[k], 1) + " 毫米").st("紫外線", nd(w.dUv[k], 0) + "・" + Weather.uvLevel(w.dUv[k])).st("日出日落", w.dRise[k] + " – " + w.dSet[k]);
            }
            // 7. 全臺：你的縣市排第一
            Tab t7 = new Tab("全臺", "各縣市現在的天氣・Open-Meteo");
            int[][] all = Weather.all;
            if (all == null) t7.add("讀取中…", "", "", FAINT);
            else for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < all.length; i++) {
                    if ((i == ci) != (pass == 0)) continue;
                    int[] v = all[i];
                    Row r = t7.add(Weather.NAMES[i] + (pass == 0 ? "（你的地點）" : ""), Weather.text(v[1]) + "・降雨 " + v[4] + "%", v[0] + "°", v[4] >= 60 ? GOLD : SOFT);
                    r.d.title = Weather.NAMES[i];
                    r.d.big = String.valueOf(v[0]);
                    r.d.unit = "°C";
                    r.d.line = Weather.text(v[1]);
                    r.d.st("最高", v[2] + "°").st("最低", v[3] + "°").st("降雨機率", v[4] + "%");
                    r.d.st(Weather.NAMES[ci] + "現在", all[ci][0] + "°").st("相差", sg(v[0] - all[ci][0], 0) + "°");
                    r.d.text = "這裡是各縣市政府所在地附近的天氣。要長期看別的地方，到「設定 → 地點」換縣市。";
                }
            }
            return new Tab[]{t1, t4, t5, t2, t3, t6, t7};        // 跟資訊列卡片同順序：降雨、體感、特報、紫外線、日出日落，再來一週、全臺
        }

        // ---------------------------------------------------------- 生活通

        private Tab[] life(Launcher l) {
            Life lf = l.life;
            lf.touch();
            lf.extra();
            String home = Weather.NAMES[Weather.index(l.conf.city)];
            // 1. 災防假
            Tab t1 = new Tab("災防假", "行政院人事行政總處" + (lf.leaveAt.isEmpty() ? "" : "・" + lf.leaveAt + " 更新") + "；以各縣市政府宣布為準");
            Leave.Row[] lv = lf.leave;
            if (lv == null) t1.add(lf.leaveTried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            else if (lv.length == 0) {
                Row r = t1.add("無放假區域", "目前沒有任何縣市宣布停班停課", "", SOFT);
                r.d.big = "無放假區域";
                r.d.text = "颱風或豪雨時各縣市會陸續宣布，宣布之後到隔天早上都可能再更改。這一頁每 5 分鐘自動更新一次。";
            } else for (int pass = 0; pass < 2; pass++) {
                for (Leave.Row r0 : lv) {
                    if (r0.city.replace('台', '臺').equals(home) != (pass == 0)) continue;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < r0.text.size(); i++) sb.append(sb.length() > 0 ? "\n" : "").append(r0.area.get(i).isEmpty() ? "" : r0.area.get(i) + "：").append(r0.text.get(i));
                    String ln = Leave.line(r0);
                    int k = ln.indexOf('：');
                    Row r = t1.add(r0.city + (pass == 0 ? "（你的地點）" : ""), k >= 0 ? ln.substring(k + 1) : ln, "", SOFT);
                    if (r0.notable()) {
                        r.value = "有異動";
                        r.vcol = GOLD;
                    }
                    r.d.title = r0.city;
                    r.d.text = sb.toString();
                }
            }
            // 2. 油價
            Tab t2 = new Tab("油價", "台灣中油" + (lf.oilDate.isEmpty() ? "" : "・" + lf.oilDate + " 起"));
            float[] oil = lf.oil;
            String[] on = {"92 無鉛汽油", "95 無鉛汽油", "98 無鉛汽油", "超級柴油"};
            if (oil == null) t2.add(lf.oilTried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            else for (int i = 0; i < 4 && i < oil.length; i++) {
                Row r = t2.add(on[i], "", nd(oil[i], 1) + " 元", SOFT);
                r.d.big = nd(oil[i], 1);
                r.d.unit = "元／公升";
                r.d.text = "中油參考零售價，每週日公布、週一凌晨起生效。各加油站實際售價和會員折扣可能不同。";
                for (int j = 0; j < 4 && j < oil.length; j++) r.d.st(on[j], nd(oil[j], 1) + " 元");
                oilSpan(r.d, lf, i, "近一年", 365);
            }
            if (oil != null && lf.oilH != null) {
                String[] sn = {"近 3 個月", "近 5 年", "1999 年至今"};
                int[] sd = {92, 5 * 365, 0};
                for (int k = 0; k < 3; k++) {
                    Row r = t2.add("95 無鉛・" + sn[k], "每次調價一點", "", SOFT);
                    r.d.title = "95 無鉛汽油・" + sn[k];
                    r.d.big = nd(oil[1], 1);
                    r.d.unit = "元／公升";
                    r.value = oilSpan(r.d, lf, 1, sn[k], sd[k]);
                }
            }
            // 3. 用電
            Tab t3 = new Tab("用電", "台灣電力公司・今日電力資訊");
            if (lf.load < 0f) t3.add(lf.powerTried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            else {
                int li = java.util.Arrays.asList("G", "Y", "O", "R", "B").indexOf(lf.light);
                String lamp = li < 0 ? "" : new String[]{"供電充裕", "供電吃緊", "供電警戒", "限電警戒", "限電準備"}[li];
                String[][] rows = {{"目前用電", n0(lf.load) + " 萬瓩", "全臺現在的用電量"}, {"使用率", Math.round(lf.util) + " %", "目前用電佔供電能力的比例"},
                        {"今日尖峰預估", n0(lf.peak) + " 萬瓩", "預估今天最高會用到多少"}, {"供電能力", n0(lf.cap) + " 萬瓩", "今天最多能供應多少"},
                        {"備轉容量率", nd(lf.resvRate, 1) + " %", lamp}};
                for (String[] s : rows) {
                    Row r = t3.add(s[0], s[2], s[1], SOFT);
                    int sp = s[1].indexOf(' ');
                    r.d.big = sp > 0 ? s[1].substring(0, sp) : s[1];
                    r.d.unit = sp > 0 ? s[1].substring(sp + 1) : "";
                    r.d.line = lamp;
                    r.d.lineCol = li > 0 ? GOLD : SOFT;
                    r.d.gauge = lf.util / 100f;
                    r.d.cap = "使用率 " + Math.round(lf.util) + "%";
                    for (String[] x : rows) r.d.st(x[0], x[1]);
                    r.d.text = "備轉容量率 10% 以上是供電充裕（綠燈），6–10% 吃緊（黃燈），6% 以下警戒（橘燈），再低就是限電警戒與限電準備。";
                }
            }
            // 備轉容量率的趨勢
            float[] rh = lf.resvH;
            String[] rd = lf.resvDay;
            if (rh != null && rd != null && rh.length == rd.length) {
                for (int k = 0; k < 2; k++) {
                    int n = k == 0 ? Math.min(30, rh.length) : rh.length;
                    float[] h = java.util.Arrays.copyOfRange(rh, rh.length - n, rh.length);
                    int lo = 0, hi = 0, low = 0;
                    float sum = 0f;
                    for (int i = 0; i < n; i++) {
                        if (h[i] < h[lo]) lo = i;
                        if (h[i] > h[hi]) hi = i;
                        if (h[i] < 10f) low++;
                        sum += h[i];
                    }
                    Row r = t3.add(k == 0 ? "備轉趨勢・近 30 天" : "備轉趨勢・今年", rd[rd.length - n] + " – " + rd[rd.length - 1], "最低 " + nd(h[lo], 1) + "%", h[lo] < 6f ? GOLD : SOFT);
                    r.d.title = "每日尖峰的備轉容量率";
                    r.d.big = nd(h[n - 1], 1);
                    r.d.unit = "%・" + rd[rd.length - 1];
                    r.d.plot(h, 0f, 100f, "");
                    r.d.ax("%", "日期", java.util.Arrays.copyOfRange(rd, rd.length - n, rd.length));
                    r.d.base = 10.0;
                    r.d.cap = rd[rd.length - n] + " 到 " + rd[rd.length - 1] + "・縱軸 0–100%・虛線是 10%（綠燈的門檻）";
                    r.d.st("最低", nd(h[lo], 1) + "%（" + rd[rd.length - n + lo] + "）").st("最高", nd(h[hi], 1) + "%（" + rd[rd.length - n + hi] + "）");
                    r.d.st("平均", nd(sum / n, 1) + "%").st("低於 10% 的天數", low + " 天");
                }
            }
            String[][] fc = lf.fore;
            if (fc != null) {
                int lo = 0;
                for (int i = 1; i < fc.length; i++) if (Float.parseFloat(fc[i][1]) < Float.parseFloat(fc[lo][1])) lo = i;
                Row r = t3.add("未來一週預估", "台電預估的每日尖峰備轉", "最低 " + fc[lo][1] + "%", SOFT);
                r.d.title = "未來一週的備轉容量率";
                float[] h = new float[fc.length];
                for (int i = 0; i < fc.length; i++) {
                    h[i] = Float.parseFloat(fc[i][1]);
                    r.d.st(fc[i][0], fc[i][1] + "%・" + fc[i][2] + " 萬瓩");
                }
                r.d.plot(h, 0f, 100f, fc[0][0] + " 到 " + fc[fc.length - 1][0] + "・縱軸 0–100%・虛線是 10%");
                String[] fx = new String[fc.length];
                for (int i = 0; i < fx.length; i++) fx[i] = fc[i][0];
                r.d.ax("%", "日期", fx);
                r.d.base = 10.0;
            }
            // 發電結構：現在各類發電佔多少，和近一年的變化
            float[] mx = lf.mix;
            float[][] mh = lf.mixH;
            if (mx != null) {
                float tot = 0f;
                for (float v : mx) tot += Math.max(0f, v);
                Integer[] ord = new Integer[mx.length];
                for (int i = 0; i < ord.length; i++) ord[i] = i;
                java.util.Arrays.sort(ord, (x, y) -> Float.compare(mx[y], mx[x]));
                float green = tot > 0f ? (mx[3] + mx[4] + mx[5]) / tot * 100f : 0f;
                for (int k : ord) {
                    if (tot <= 0f || (mx[k] <= 0f && (mh == null || k >= 8))) continue;
                    float pc = Math.max(0f, mx[k]) / tot * 100f;
                    Row r = t3.add(Life.MIX[k] + "發電", "發電結構・" + lf.mixAt, nd(pc, 1) + "%", SOFT);
                    r.d.title = Life.MIX[k] + "佔目前發電";
                    r.d.big = nd(pc, 1);
                    r.d.unit = "%";
                    r.d.line = nd(mx[k] / 10f, 1) + " 萬瓩・" + lf.mixAt + " 的資料";
                    if (mh != null) {
                        r.d.graph = true;
                        r.d.stack = mh;
                        r.d.ax("%", "日期", back(365, 7));
                        r.d.hl = k < 8 ? k : -1;
                        r.d.cap = "近一年尖峰時段的發電結構（7 天平均）・最穩定的在最下面";
                    }
                    for (int j : ord) if (mx[j] > 0f) r.d.st(Life.MIX[j], nd(mx[j] / tot * 100f, 1) + "%");
                    r.d.st("風＋光＋水", nd(green, 1) + "%");
                }
            }
            String[][] rg = lf.region;
            if (rg != null) {
                Row r = t3.add("各區供需", "北、中、南、東部的發電與用電", "", SOFT);
                r.d.title = "各區的發電與用電";
                for (String[] s : rg) {
                    r.d.st(s[0] + "發電", s[1] + " 萬瓩").st(s[0] + "用電", s[2] + " 萬瓩");
                }
                r.d.text = "發電比用電少的區域要靠其他區送電過來（例如中送北、南送北）。";
            }
            // 4. 統一發票
            Tab t4 = new Tab("統一發票", "財政部・中獎號碼");
            Life.Invoice[] inv = lf.invoices;
            if (inv == null) t4.add(lf.invTried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            else for (Life.Invoice iv : inv) {
                String cl = Geek.claim(iv.term);
                StringBuilder f = new StringBuilder(), tl = new StringBuilder();
                for (String x : iv.first) {
                    f.append(f.length() > 0 ? "　" : "").append(x);
                    tl.append(tl.length() > 0 ? "　" : "").append(x.substring(Math.max(0, x.length() - 3)));
                }
                String[][] pz = {{"特別獎", iv.special, "1,000 萬元・8 碼全中"}, {"特獎", iv.grand, "200 萬元・8 碼全中"}, {"頭獎", "@", "20 萬元・8 碼全中"},
                        {"二獎", "頭獎末 7 碼", "4 萬元"}, {"三獎", "頭獎末 6 碼", "1 萬元"}, {"四獎", "頭獎末 5 碼", "4 千元"}, {"五獎", "頭獎末 4 碼", "1 千元"}, {"六獎", tl.toString(), "200 元・頭獎末 3 碼"}};
                java.util.ArrayList<String[]> pl = new java.util.ArrayList<>();
                for (String[] s : pz) {
                    if ("@".equals(s[1])) for (String x : iv.first) pl.add(new String[]{"頭獎", x, s[2]});
                    else pl.add(s);
                }
                for (String[] s : pl) {
                    boolean many = s[1].contains("　");
                    Row r = t4.add(iv.term + "　" + s[0], s[2], s[1].length() > 12 ? "" : s[1], s[0].equals("特別獎") ? GOLD : SOFT);
                    r.d.big = many ? "" : s[1];
                    r.d.line = s[2];
                    r.d.text = (many ? s[1].replace("　", "\n") + "\n\n" : "") + (cl.isEmpty() ? "" : "領獎期間：" + cl + "\n") + "中獎的發票要在領獎期間內兌領，逾期無效。";
                    r.d.st("特別獎", iv.special).st("特獎", iv.grand);
                    for (String x : iv.first) r.d.st("頭獎", x);
                }
            }
            // 5. 物價：蔬菜、水果、蛋肉水產、原物料
            final Prices pr = lf.prices;
            final String[] pn = {"蔬菜", "水果", "蛋肉水產"};
            final String[] ps = {"農產品批發市場交易行情站・台北一市場", "農產品批發市場交易行情站・台北一市場", "中央畜產會、漁業署（台北魚市）、農業部"};
            // 右邊放說明的地方只有三四行：提醒寫短一點，接在「為什麼看它」後面
            final String[] pnote = {"批發市場的均價，不是零售價。", "批發市場的均價，不是零售價。", "不是零售價。"};
            Tab[] pt = new Tab[4];
            for (int g = 0; g < 3; g++) {
                int newest = pr.lastDay(g);
                Tab t = pt[g] = new Tab(pn[g], ps[g] + (newest > 0 ? "・最新 " + Prices.md(newest) : "") + "・每天更新一次");
                int rows = 0;
                for (Prices.Item it : pr.items) {
                    if (it.group != g) continue;
                    float last = it.last(), prev = it.prev();
                    int ld = it.lastDay();
                    if (last <= 0f) {
                        if (g == Prices.MEAT) t.add(it.name, pr.tried ? "暫時抓不到" : "讀取中…", "", FAINT).d.text = it.why;
                        continue;
                    }
                    if (g != Prices.MEAT && ld < newest - 10) continue;          // 非產季：不列
                    double df = prev > 0f ? last - prev : 0;
                    String kind = it.variety.isEmpty() ? "" : it.variety + "・";
                    Row r = t.add(it.name, kind + Prices.md(ld) + (ld < newest - 1 && g != Prices.MEAT ? "（最近一次交易）" : ""),
                            nd(last, 1) + (prev > 0f && df != 0 ? "　" + (df > 0 ? "▲" : "▼") + nd(Math.abs(df), 1) : ""), prev > 0f ? tone(df) : SOFT);
                    rows++;
                    r.d.big = nd(last, 1);
                    r.d.unit = it.unit;
                    if (prev > 0f) {
                        r.d.line = df > 0 ? "比前一個交易日貴 " + nd(df, 1) + " 元（" + sg(df / prev * 100.0, 1) + "%）"
                                : df < 0 ? "比前一個交易日便宜 " + nd(-df, 1) + " 元（" + sg(df / prev * 100.0, 1) + "%）" : "跟前一個交易日一樣";
                        r.d.lineCol = tone(df);
                    }
                    float[] h = it.span(it.day.length > 45 ? 90 : 30);
                    if (h.length >= 2) {
                        float lo = h[0], hi = h[0], sum = 0f;
                        for (float x : h) {
                            lo = Math.min(lo, x);
                            hi = Math.max(hi, x);
                            sum += x;
                        }
                        float avg = sum / h.length;
                        r.d.graph = true;
                        r.d.chart = h;
                        r.d.ax(it.unit, "日期", it.spanDays(it.day.length > 45 ? 90 : 30));
                        r.d.base = avg;
                        r.d.cap = Prices.md(it.firstDay(it.day.length > 45 ? 90 : 30)) + " 到 " + Prices.md(ld) + "・一個交易日一點・虛線是這段期間的平均";
                        r.d.st("這段期間最高", nd(hi, 1) + " 元").st("最低", nd(lo, 1) + " 元").st("平均", nd(avg, 1) + " 元")
                                .st("和平均比", sg((last - avg) / avg * 100.0, 0) + "%");
                    } else {
                        r.d.graph = true;
                        r.d.cap = "走勢從今天開始累積，資料存在這台電視裡";
                    }
                    if (prev > 0f) r.d.st("前一個交易日", nd(prev, 1) + " 元");
                    r.d.text = it.why + pnote[g];
                }
                if (rows == 0 && g != Prices.MEAT) t.add(pr.tried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            }
            // 原物料：國際期貨價，領先國內的飼料、麵粉、油、糖價格
            {
                Tab t = pt[3] = new Tab("原物料", "國際期貨・Yahoo Finance・延遲報價");
                final Finance fin = l.geek().fin;
                final String[][] cm = {
                        {"ZS=F", "黃豆", "美分／英斗", "沙拉油、豆漿、豆腐的原料，也是飼料的主原料；它漲了幾個月後，雞蛋和豬肉會跟著漲。"},
                        {"ZC=F", "玉米", "美分／英斗", "飼料的主原料，臺灣幾乎全靠進口；是肉和蛋的上游成本。"},
                        {"ZW=F", "小麥", "美分／英斗", "麵粉、麵包、麵條的原料。"},
                        {"SB=F", "糖", "美分／磅", "飲料和烘焙的原料。"},
                        {"KC=F", "咖啡豆", "美分／磅", "阿拉比卡咖啡豆，咖啡價格的上游。"}};
                for (String[] c : cm) {
                    float[] h = fin.range(c[0], "3mo");
                    if (h == null || h.length < 2) {
                        t.add(c[1], "讀取中…", "", FAINT).d.text = c[3];
                        continue;
                    }
                    float last = h[h.length - 1], prev = h[h.length - 2], lo = h[0], hi = h[0];
                    for (float x : h) {
                        lo = Math.min(lo, x);
                        hi = Math.max(hi, x);
                    }
                    double df = last - prev, p3 = (last - h[0]) / h[0] * 100.0;
                    Row r = t.add(c[1], c[2] + "・近三個月 " + sg(p3, 1) + "%", nd(last, 1) + "　" + sg(df / prev * 100.0, 1) + "%", tone(df));
                    r.d.big = nd(last, 1);
                    r.d.unit = c[2];
                    r.d.line = "比前一個交易日 " + sg(df / prev * 100.0, 2) + "%・近三個月 " + sg(p3, 1) + "%";
                    r.d.lineCol = tone(df);
                    r.d.graph = true;
                    r.d.chart = h;
                    r.d.ax(c[2], "日期", back(91, 7));
                    r.d.base = h[0];
                    r.d.cap = "近三個月・一天一點・虛線是三個月前的價格";
                    r.d.st("三個月最高", nd(hi, 1)).st("三個月最低", nd(lo, 1)).st("三個月前", nd(h[0], 1));
                    r.d.text = c[3] + "美國期貨報價，可能延遲，僅供參考。";
                }
            }
            // 6. 水庫：你的縣市靠的那幾座排前面
            Tab t6 = new Tab("水庫", lf.resFrom.isEmpty() ? "水庫蓄水情形" : lf.resFrom + "・蓄水率＝有效蓄水量÷有效容量");
            Life.Res[] rs = lf.reservoirs;
            String[] mine = Life.supply(home, l.conf.town);
            if (rs == null) t6.add(lf.resTried ? "暫時抓不到" : "讀取中…", "", "", FAINT);
            else for (int pass = 0; pass < 2; pass++) {
                for (Life.Res x : rs) {
                    boolean own = false;
                    for (String m : mine) if (x.name.startsWith(m)) own = true;
                    if (own != (pass == 0)) continue;
                    Row r = t6.add(x.name, own ? "供應" + home + l.conf.town + "・" + x.at : x.at, nd(x.pct, 1) + "%", x.pct < 30f ? GOLD : SOFT);
                    r.d.big = nd(x.pct, 1);
                    r.d.unit = "%";
                    r.d.line = x.pct < 30f ? "水位偏低" : x.pct < 50f ? "不到一半" : x.pct >= 90f ? "接近滿庫" : "";
                    r.d.lineCol = x.pct < 30f ? GOLD : SOFT;
                    r.d.gauge = x.pct / 100f;
                    r.d.st("有效蓄水量", n0(x.vol) + " 萬立方公尺").st("資料時間", x.at);
                    if (x.pct > 0f) r.d.st("有效容量", n0(x.vol / x.pct * 100f) + " 萬立方公尺");
                    for (Life.Res y : rs) for (String m : mine) if (y != x && y.name.startsWith(m)) r.d.st(y.name, nd(y.pct, 1) + "%");
                    r.d.text = own ? home + l.conf.town + "的自來水主要來自這座水庫。這是依主要供水區整理的概略對應，實際上各區之間會互相調度支援。"
                            : mine.length == 0 && pass == 1 ? home + l.conf.town + "主要靠" + (TownWater.other(home, l.conf.town).isEmpty() ? "河川、地下水或小型水庫" : TownWater.other(home, l.conf.town)) + "供水，這裡列的是全臺主要水庫。" : "";
                }
            }
            return new Tab[]{t1, pt[0], pt[1], pt[2], pt[3], t2, t3, t6, t4};        // 災防假、物價四頁（蔬菜、水果、蛋肉水產、原物料）、油價、用電、水庫、統一發票
        }

        // ---------------------------------------------------------- 畫

        /** 發電類別的顏色，跟 Life.MIX 同順序：燃氣、燃煤、核能、風力、太陽能、水力、汽電共生、燃油。 */
        static final int[] MIXC = {0xFFF2A65A, 0xFF9C9C9C, 0xFFB58BE0, 0xFF6FD7C4, 0xFFFFD75E, 0xFF6FA8FF, 0xFFD98FA8, 0xFF8B6B4A};

        /** 系統輸出給電視的畫面大小（Android 的顯示模式）。很多 4K 電視的介面層只有 1920×1080，由電視自己放大到面板。 */
        static String outRes(android.app.Activity a) {
            try {
                android.graphics.Point p = new android.graphics.Point();
                a.getWindowManager().getDefaultDisplay().getRealSize(p);
                return Math.max(p.x, p.y) + " × " + Math.min(p.x, p.y);
            } catch (Throwable e) {
                return "";
            }
        }

        /**
         * 面板實際的解析度。Android 沒有標準的方法問得到（它只知道自己輸出多大），這裡依序試：
         * 顯示模式裡最大的那個、幾家電視廠商的系統屬性；都看不出來就照實說。
         */
        static String panelRes(android.app.Activity a) {
            int w = 0, h = 0;
            try {
                android.view.Display d = a.getWindowManager().getDefaultDisplay();
                if (android.os.Build.VERSION.SDK_INT >= 23) for (android.view.Display.Mode m : d.getSupportedModes()) {
                    if (m.getPhysicalWidth() > w) {
                        w = m.getPhysicalWidth();
                        h = m.getPhysicalHeight();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (w > 1920) return w + " × " + h;
            try {
                java.lang.reflect.Method get = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
                for (String k : new String[]{"ro.hisense.vcom_display_resolution", "ro.vendor.nrdp.modelgroup", "ro.nrdp.modelgroup", "sys.display-size", "vendor.display-size",
                        "ro.product.panel.resolution", "persist.sys.panel.resolution", "ro.vendor.platform.is.4k", "ro.platform.has.4k"}) {
                    String v = String.valueOf(get.invoke(null, k)).toUpperCase(java.util.Locale.US);
                    if (v.contains("8K") || v.contains("7680")) return "7680 × 4320（依廠商資訊）";
                    if (v.contains("4K") || v.contains("UHD") || v.contains("3840") || v.contains("2160")) return "3840 × 2160（依廠商資訊）";
                }
            } catch (Throwable ignored) {
            }
            return w > 0 ? w + " × " + h + "（系統回報，面板可能更高）" : "系統沒有提供";
        }

        /** 從今天往回 days 天，平均取 k 個日期（「12/9」）。 */
        static String[] back(int days, int k) {
            String[] o = new String[k];
            int t = Prices.today();
            for (int i = 0; i < k; i++) o[i] = Prices.md(t - Math.round(days * (k - 1 - i) / (float) (k - 1)));
            return o;
        }

        private static String tick(float v, float step) {
            return step >= 1f ? String.format(java.util.Locale.US, "%,.0f", v) : step >= 0.1f ? String.format(java.util.Locale.US, "%.1f", v) : String.format(java.util.Locale.US, "%.2f", v);
        }

        /**
         * 畫座標軸，回傳實際畫線的範圍 {x0, x1, y0, y1}。縱軸：刻度取整齊的數字，幾條看高度；橫軸：幾個刻度看寬度。
         * 左上角寫縱軸單位，左下角寫橫軸是什麼。n＝資料有幾點。
         */
        private static float[] axes(Canvas c, Ctx l, Det d, float x, float y, float w, float h, float lo, float hi, int n) {
            final float u = l.u;
            String yu = d.yu.isEmpty() ? d.unit : d.yu;
            boolean hasX = d.hr0 >= 0 || (d.xl != null && d.xl.length >= 2);
            // 縱軸刻度
            int want = Math.max(2, Math.min(5, (int) ((h - 30f) / 30f)));
            double raw = (hi - lo) / want, mag = Math.pow(10, Math.floor(Math.log10(raw))), nrm = raw / mag;
            float step = (float) ((nrm <= 1 ? 1 : nrm <= 2 ? 2 : nrm <= 2.5 ? 2.5 : nrm <= 5 ? 5 : 10) * mag);
            float first = (float) (Math.ceil(lo / step - 1e-4) * step), labW = 0f;
            for (float v = first; v <= hi + step * 1e-3f; v += step) labW = Math.max(labW, tick(v, step).length() * 5.6f);
            labW = Math.max(labW, yu.length() * (yu.matches("[ -~]*") ? 5.6f : 9.5f) - 4f);
            final float x0 = x + 12f + labW, x1 = x + w - 14f, y0 = y + (yu.isEmpty() ? 10f : 20f), y1 = y + h - (hasX ? 22f : 10f);
            PB.setShader(null);
            PB.setStyle(Paint.Style.STROKE);
            PB.setStrokeWidth(Math.max(1f, 0.6f * u));
            for (float v = first; v <= hi + step * 1e-3f; v += step) {
                float py = y1 - (y1 - y0) * (v - lo) / (hi - lo);
                PB.setColor(0x1FFFFFFF);
                c.drawLine(x0 * u, py * u, x1 * u, py * u, PB);
                ct(c, l, tick(v, step), x0 - 5f, py - 6.5f, 9.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
            }
            if (!yu.isEmpty()) ct(c, l, yu, x + 8f, y + 4f, 9.5f, 0, FAINT, Paint.Align.LEFT, 0f);
            if (hasX && d.hr0 >= 0) {
                // 一小時一點：刻度落在 1、2、3、6、12 小時的倍數上，排得下就用密的
                int max = Math.max(2, (int) ((x1 - x0) / 24f)), st = 24;
                for (int s : new int[]{1, 2, 3, 6, 12}) if ((n - 1) / s + 1 <= max) {
                    st = s;
                    break;
                }
                for (int i = 0; i < n; i++) {
                    int hh = d.hr0 + i;
                    float px = x0 + (x1 - x0) * i / (float) (n - 1);
                    if (hh % 24 == 0 && i > 0 && i < n - 1) {          // 換日
                        PB.setColor(0x66FFFFFF);
                        for (float py = y0; py < y1; py += 6f) c.drawLine(px * u, py * u, px * u, Math.min(y1, py + 3f) * u, PB);
                    }
                    if (hh % st != 0) continue;
                    PB.setColor(0x33FFFFFF);
                    c.drawLine(px * u, y1 * u, px * u, (y1 + 3f) * u, PB);
                    ct(c, l, String.valueOf(hh % 24), px, y1 + 5f, 9.5f, 0, hh % 24 == 0 && i > 0 ? SOFT : FAINT, Paint.Align.CENTER, 0f);
                }
                if (!d.xu.isEmpty()) ct(c, l, d.xu, x + 8f, y1 + 5f, 9.5f, 0, FAINT, Paint.Align.LEFT, x0 - x - 12f);
            } else if (hasX) {
                // 一串標籤（每一點一個，或由左到右平均分布）：排不下就每隔固定幾個取一個，從最右邊（最新）往回數，間距才會一樣
                String[] xl = d.xl;
                float lw = 0f;
                for (String s : xl) {
                    float w1 = 0f;
                    for (int i = 0; i < s.length(); i++) w1 += s.charAt(i) < 0x80 ? 5.6f : 9.5f;
                    lw = Math.max(lw, w1);
                }
                int len = xl.length, max = Math.max(2, (int) ((x1 - x0) / (lw + 14f)));
                int st = len <= max ? 1 : (int) Math.ceil((len - 1) / (float) (max - 1));
                for (int idx = len - 1; idx >= 0; idx -= st) {
                    float px = x0 + (x1 - x0) * idx / (float) (len - 1);
                    PB.setColor(0x33FFFFFF);
                    c.drawLine(px * u, y1 * u, px * u, (y1 + 3f) * u, PB);
                    ct(c, l, xl[idx], px, y1 + 5f, 9.5f, 0, FAINT, idx == 0 ? Paint.Align.LEFT : idx == len - 1 ? Paint.Align.RIGHT : Paint.Align.CENTER, 0f);
                }
                if (!d.xu.isEmpty()) ct(c, l, d.xu, x + 8f, y1 + 5f, 9.5f, 0, FAINT, Paint.Align.LEFT, x0 - x - 12f);
            }
            PB.setColor(0x40FFFFFF);
            c.drawLine(x0 * u, y0 * u, x0 * u, y1 * u, PB);
            c.drawLine(x0 * u, y1 * u, x1 * u, y1 * u, PB);
            return new float[]{x0, x1, y0, y1};
        }

        private static void chart(Canvas c, Ctx l, Det d, float x, float y, float w, float h) {
            float u = l.u;
            box(c, l, x, y, w, h, 10f, 0x14FFFFFF, false);
            if (d.stack != null && d.stack[0].length >= 2) {
                if (d.yu.isEmpty()) d.yu = "%";
                final float[] ar = axes(c, l, d, x, y, w, h, 0f, 100f, d.stack[0].length);
                final float x0 = ar[0], x1 = ar[1], y0 = ar[2], y1 = ar[3];
                int n = d.stack[0].length;
                float[] lowY = new float[n], cum = new float[n];
                java.util.Arrays.fill(lowY, y1);
                PB.setShader(null);
                PB.setStyle(Paint.Style.FILL);
                // 波動最小的放最下面：底下穩，上面幾層才不會被帶著一起抖
                final float[] dev = new float[d.stack.length];
                Integer[] ord = new Integer[d.stack.length];
                for (int k = 0; k < ord.length; k++) {
                    ord[k] = k;
                    float mean = 0f;
                    for (float f : d.stack[k]) mean += f / n;
                    for (float f : d.stack[k]) dev[k] += (f - mean) * (f - mean);
                }
                java.util.Arrays.sort(ord, (a, b) -> Float.compare(dev[a], dev[b]));
                for (int k : ord) {
                    android.graphics.Path p = new android.graphics.Path();
                    float[] topY = new float[n];
                    for (int i = 0; i < n; i++) {
                        cum[i] += d.stack[k][i];
                        topY[i] = y1 - (y1 - y0) * Math.min(1f, cum[i] / 100f);
                        float px = (x0 + (x1 - x0) * i / (n - 1)) * u;
                        if (i == 0) p.moveTo(px, topY[i] * u);
                        else p.lineTo(px, topY[i] * u);
                    }
                    for (int i = n - 1; i >= 0; i--) p.lineTo((x0 + (x1 - x0) * i / (n - 1)) * u, lowY[i] * u);
                    p.close();
                    PB.setColor(MIXC[k] & 0xFFFFFF | (d.hl < 0 || d.hl == k ? 0xF0000000 : 0x59000000));
                    c.drawPath(p, PB);
                    lowY = topY;
                }
                return;
            }
            float[] v = d.chart;
            if (v == null || v.length < 2) {
                ct(c, l, "還沒有走勢資料", x + w * 0.5f, y + h * 0.5f - 8f, 13f, 0, FAINT, Paint.Align.CENTER, 0f);
                return;
            }
            float lo, hi;
            if (!Float.isNaN(d.lo)) {
                lo = d.lo;
                hi = d.hi;
            } else {
                lo = hi = v[0];
                for (float f : v) {
                    lo = Math.min(lo, f);
                    hi = Math.max(hi, f);
                }
                if (d.base > 0) {
                    lo = Math.min(lo, (float) d.base);
                    hi = Math.max(hi, (float) d.base);
                }
                float pad = (hi - lo) * 0.08f;
                lo -= pad;
                hi += pad;
            }
            if (hi - lo < 1e-6f) hi = lo + 1f;
            final float[] ar = axes(c, l, d, x, y, w, h, lo, hi, v.length);
            final float x0 = ar[0], x1 = ar[1], y0 = ar[2], y1 = ar[3];
            android.graphics.Path p = new android.graphics.Path();
            for (int i = 0; i < v.length; i++) {
                float px = (x0 + (x1 - x0) * i / (v.length - 1)) * u, py = (y1 - (y1 - y0) * Math.max(0f, Math.min(1f, (v[i] - lo) / (hi - lo)))) * u;
                if (i == 0) p.moveTo(px, py);
                else p.lineTo(px, py);
            }
            PB.setShader(null);
            PB.setStyle(Paint.Style.STROKE);
            PB.setStrokeWidth(1.8f * u);
            PB.setStrokeJoin(Paint.Join.ROUND);
            PB.setColor(d.ccol & 0xFFFFFF | 0xE6000000);
            c.drawPath(p, PB);
            p.lineTo(x1 * u, y1 * u);
            p.lineTo(x0 * u, y1 * u);
            p.close();
            PB.setStyle(Paint.Style.FILL);
            PB.setColor(d.ccol & 0xFFFFFF | 0x1F000000);
            c.drawPath(p, PB);
            if (d.base > 0) {
                float py = (y1 - (y1 - y0) * (((float) d.base - lo) / (hi - lo))) * u;
                PB.setColor(0x55FFFFFF);
                for (float px = x0; px < x1; px += 7f) c.drawRect(px * u, py, (px + 3.5f) * u, py + 0.8f * u, PB);
            }
        }

        @Override
        void paint(Canvas c, Ctx l, Object snap, int layer) {
            Snap sn = (Snap) snap;
            if (sn.tabs.length == 0) return;
            Tab t = sn.tabs[sn.tab];
            int n = t.rows.size(), cur = Math.min(sn.row, Math.max(0, n - 1));
            if (layer == 0) {
                float w = ct(c, l, t.name, AX, 34f, 24f, 1, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, t.from, AX, 68f, 12.5f, 0, FAINT, Paint.Align.LEFT, 700f);
                box(c, l, AX, 92f, w, 2.5f, 1.25f, GOLD, false);
                float x = AX + w + 34f;
                for (int i = sn.tab + 1, d = 1; i < sn.tabs.length; i++, d++)
                    x += ct(c, l, sn.tabs[i].name, x, 41f, 16f, 0, NewsScreen.fade(WHITE, Math.max(0.22f, 0.62f - 0.12f * (d - 1))), Paint.Align.LEFT, 0f) + 26f;
                x = AX - 34f;
                for (int i = sn.tab - 1, d = 1; i >= 0; i--, d++)
                    x -= ct(c, l, sn.tabs[i].name, x, 41f, 16f, 0, NewsScreen.fade(WHITE, Math.max(0.22f, 0.62f - 0.2f * (d - 1))), Paint.Align.RIGHT, 0f) + 26f;
                int end = Math.min(n, sn.top + VIS);
                for (int i = sn.top; i < end; i++) {
                    Row r = t.rows.get(i);
                    float y = LY + (i - sn.top) * RH;
                    TP.setTypeface(l.faces[1]);
                    TP.setTextSize(14f * l.u);
                    float vw = r.value.isEmpty() ? 0f : TP.measureText(r.value) / l.u + 12f;
                    if (r.sub.isEmpty()) ct(c, l, r.label, LX, y + 10f, 16.5f, 0, WHITE, Paint.Align.LEFT, LW - vw);
                    else {
                        ct(c, l, r.label, LX, y + 2f, 16f, 0, WHITE, Paint.Align.LEFT, LW - vw);
                        ct(c, l, r.sub, LX, y + 24f, 11.5f, 0, FAINT, Paint.Align.LEFT, LW - vw);
                    }
                    ct(c, l, r.value, LX + LW, y + 11f, 14f, 1, r.vcol, Paint.Align.RIGHT, 0f);
                }
                ct(c, l, end < n ? "▼ 還有 " + (n - end) + " 項" : "", LX, 506f, 12f, 0, FAINT, Paint.Align.LEFT, 0f);
                ct(c, l, "←→ 分頁　↑↓ 選擇　返回鍵回主畫面", 904f, 506f, 12f, 0, DIM, Paint.Align.RIGHT, 0f);
                return;
            }
            if (n == 0) return;
            Det d = t.rows.get(cur).d;
            float y = PY, bottom = PY + PH;
            ct(c, l, d.title, PX, y, 15f, 1, SOFT, Paint.Align.LEFT, PW);
            y += 24f;
            if (!d.big.isEmpty()) {
                float size = 46f;
                TP.setTypeface(l.faces[2]);
                TP.setTextSize(size * l.u);
                float bw0 = TP.measureText(d.big) / l.u;
                if (bw0 > PW - 110f) size = Math.max(20f, size * (PW - 110f) / bw0);
                float bw = ct(c, l, d.big, PX, y, size, 2, WHITE, Paint.Align.LEFT, 0f);
                ct(c, l, d.unit, PX + bw + 6f, y + size * 0.52f, 15f, 0, FAINT, Paint.Align.LEFT, 0f);
                y += size * 1.2f + 2f;
            }
            if (!d.line.isEmpty()) {
                ct(c, l, d.line, PX, y, 15f, 1, d.lineCol, Paint.Align.LEFT, PW);
                y += 26f;
            }
            if (d.gauge >= 0f) {
                box(c, l, PX, y + 4f, PW, 8f, 4f, 0x33FFFFFF, false);
                box(c, l, PX, y + 4f, Math.max(8f, PW * Math.min(1f, d.gauge)), 8f, 4f, d.gauge > 0.85f ? GOLD : 0xE6FFFFFF, false);
                y += 24f;
            }
            float hintH = d.hint.isEmpty() ? 0f : 26f;
            int ns = d.stats.size(), srows = (ns + 1) / 2;
            float statH = srows * 22f + (srows > 0 ? 8f : 0f);
            TP.setTypeface(l.faces[0]);
            TP.setTextSize(13.5f * l.u);
            java.util.ArrayList<String> tl = new java.util.ArrayList<>();
            if (!d.text.isEmpty()) for (String para : d.text.split("\n")) {
                if (para.isEmpty()) tl.add("");
                else tl.addAll(NewsScreen.split(para, PW * l.u));
            }
            if (d.graph) {
                float textH = Math.min(tl.size(), 3) * 19.5f + (tl.isEmpty() ? 0f : 6f);
                boolean stk = d.stack != null;
                float ch = Math.max(90f, bottom - hintH - statH - textH - y - 22f - (stk ? 18f : 0f));
                chart(c, l, d, PX, y, PW, ch);
                y += ch + 4f;
                if (stk) {
                    for (int k = 0; k < 8; k++) {
                        float lx = PX + k * (PW / 8f);
                        box(c, l, lx, y + 4f, 8f, 8f, 2f, MIXC[k], false);
                        ct(c, l, Life.MIX[k], lx + 11f, y, 10.5f, d.hl == k ? 1 : 0, d.hl == k ? WHITE : FAINT, Paint.Align.LEFT, PW / 8f - 12f);
                    }
                    y += 18f;
                }
                ct(c, l, d.cap, PX, y, 11.5f, 0, FAINT, Paint.Align.LEFT, PW);
                y += 22f;
            } else if (!d.cap.isEmpty()) {
                ct(c, l, d.cap, PX, y - 4f, 11.5f, 0, FAINT, Paint.Align.LEFT, PW);
                y += 18f;
            }
            for (int i = 0; i < ns; i++) {
                String[] s = d.stats.get(i);
                float sx = PX + (i % 2) * (PW * 0.5f + 8f), sy = y + (i / 2) * 22f, sw = PW * 0.5f - 8f;
                float lw = ct(c, l, s[0], sx, sy + 1f, 12.5f, 0, FAINT, Paint.Align.LEFT, sw * 0.5f);
                ct(c, l, s[1], sx + sw, sy, 14f, 1, SOFT, Paint.Align.RIGHT, sw - lw - 8f);
            }
            y += statH;
            int room = Math.max(0, (int) ((bottom - hintH - y) / 19.5f));
            for (int i = 0; i < tl.size() && i < room; i++) ct(c, l, tl.get(i), PX, y + i * 19.5f, 13.5f, 0, SOFT, Paint.Align.LEFT, PW);
            if (!d.hint.isEmpty()) ct(c, l, d.hint, PX + PW, bottom - 18f, 13f, 1, GOLD, Paint.Align.RIGHT, 0f);
        }
    }
}
