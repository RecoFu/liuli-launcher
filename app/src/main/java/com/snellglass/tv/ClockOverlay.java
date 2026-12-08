package com.snellglass.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 螢幕小時鐘：看其他 App 時，角落仍然看得到時間。
 *
 * - 由按鍵服務放一個「無障礙疊加視窗」：不需要另外的「顯示在其他應用程式上層」權限（很多電視沒有那個設定頁）；
 *   不可聚焦、點不到、不攔按鍵。內容用一般的 Canvas 畫（一個小小的 View），每分鐘整點重畫一次。
 * - 琉璃主畫面在前景時自動隱藏（主畫面本來就有大時鐘）；小時鐘的設定頁開著時例外，方便預覽。
 * - 防烙印：每分鐘在幾個像素內換一個位置。
 * - 地震資訊（設定裡有開才有）：搖晃中展開成兩行——依震度上色的色塊「震度 N」＋「縣市實測」，第二行小字是資料來源與非官方聲明全文；
 *   氣象署報告的階段每 3.5 秒在「規模・震央」「本地震度・最大震度」「時間」之間淡入淡出，三分鐘後縮回時鐘。
 *   小時鐘顯示著的時候由這裡維持地震的連線，螢幕關掉或小時鐘隱藏就斷。
 *   只顯示觀測與報告：不推算預計震度、不做抵達倒數；不帶 token、不經轉發伺服器。
 * 設定跟琉璃同一份（launcher 設定檔），改了立刻套用。
 */
final class ClockOverlay implements SharedPreferences.OnSharedPreferenceChangeListener {
    /** 琉璃主畫面在前景嗎（MainActivity 的 onResume／onPause 設）。 */
    static volatile boolean liuliResumed;
    /** 小時鐘的設定頁開著：主畫面上也顯示。 */
    static volatile boolean preview;

    /** 防烙印微移：每分鐘換一個（像素），繞一圈八分鐘。 */
    private static final int[][] JITTER = {{0, 0}, {2, 0}, {3, 2}, {2, 3}, {0, 3}, {-1, 2}, {0, 1}, {1, 1}};
    /** 震度 0～9 的底色（照氣象署震度分級常用的色階，由淺到深）。 */
    private static final int[] LEVEL_COLOR = {0xFF8E8E93, 0xFF7A8FA6, 0xFF3D8BD9, 0xFF2FA35B, 0xFFE0B400, 0xFFF08A1C, 0xFFE8601C, 0xFFD9342B, 0xFFB0202E, 0xFF8E2DA8};

    private final AccessibilityService service;
    private final WindowManager wm;
    private final SharedPreferences sp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Quake quake = new Quake();
    private Face view;
    private WindowManager.LayoutParams lp;
    private int tick;
    private boolean shown;

    private final Runnable minute = new Runnable() {
        @Override
        public void run() {
            tick++;
            place();
            if (view != null) view.changed();
            scheduleMinute();
        }
    };
    /** 每秒：維持地震連線、有新的地震資料就重畫；地震顯示中每 80 毫秒一格（淡入淡出）。 */
    private final Runnable pulse = new Runnable() {
        @Override
        public void run() {
            if (!shown) return;
            int mode = sp.getInt("quake", 2);
            PowerManager pm = (PowerManager) service.getSystemService(Context.POWER_SERVICE);
            boolean screen = pm == null || pm.isInteractive();
            quake.on = mode > 0 && screen;
            if (quake.on) {
                quake.city = Weather.index(sp.getString("city", "taipei"));
                quake.touch();
            }
            boolean busy = view != null && view.poll(mode);
            handler.postDelayed(this, busy ? 80L : 1000L);
        }
    };

    ClockOverlay(AccessibilityService service) {
        this.service = service;
        wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        sp = service.getSharedPreferences("launcher", Context.MODE_PRIVATE);
    }

    /** 除錯：塞一筆假地震（1 震度速報、2 地震報告）。 */
    void test(int what) {
        quake.city = Weather.index(sp.getString("city", "taipei"));
        quake.test(what);
    }

    void start() {
        sp.registerOnSharedPreferenceChangeListener(this);
        update();
    }

    void stop() {
        sp.unregisterOnSharedPreferenceChangeListener(this);
        handler.removeCallbacksAndMessages(null);
        quake.on = false;
        hide();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (key == null || key.startsWith("clock") || key.equals("quake") || key.equals("city")) handler.post(this::update);
    }

    /** 在主執行緒呼叫：琉璃進出前景、設定頁開關之後重新決定要不要顯示。 */
    static void refresh() {
        final KeyService s = KeyService.instance;
        if (s == null || s.clock == null) return;
        final ClockOverlay c = s.clock;
        c.handler.post(c::update);
    }

    /** 依設定與「琉璃是否在前景」決定顯示或隱藏，並套用位置、大小、背景。 */
    void update() {
        boolean want = sp.getBoolean("clockOn", false) && (preview || !liuliResumed);
        if (!want) {
            hide();
            return;
        }
        if (view == null) view = new Face(service);
        float den = service.getResources().getDisplayMetrics().density;
        view.setup(sp.getInt("clockSize", 22) * service.getResources().getDisplayMetrics().scaledDensity, sp.getInt("clockBg", 0) == 1, den);
        if (lp == null) {
            lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
        }
        int corner = sp.getInt("clockCorner", 2);
        lp.gravity = (corner < 2 ? Gravity.TOP : Gravity.BOTTOM) | (corner % 2 == 0 ? Gravity.LEFT : Gravity.RIGHT);
        view.right = corner % 2 == 1;
        // 位移＝從角落往內推多少；加上防烙印微移
        lp.x = Math.round(sp.getInt("clockX", 40) * den) + JITTER[tick % JITTER.length][0];
        lp.y = Math.round(sp.getInt("clockY", 28) * den) + JITTER[tick % JITTER.length][1];
        try {
            if (!shown) {
                wm.addView(view, lp);
                shown = true;
                scheduleMinute();
                handler.removeCallbacks(pulse);
                handler.post(pulse);
            } else wm.updateViewLayout(view, lp);
        } catch (Throwable ignored) {
        }
        view.changed();
    }

    private void place() {
        if (!shown || lp == null || view == null) return;
        float den = service.getResources().getDisplayMetrics().density;
        lp.x = Math.round(sp.getInt("clockX", 40) * den) + JITTER[tick % JITTER.length][0];
        lp.y = Math.round(sp.getInt("clockY", 28) * den) + JITTER[tick % JITTER.length][1];
        try {
            wm.updateViewLayout(view, lp);
        } catch (Throwable ignored) {
        }
    }

    /** 下一次在整分鐘（多 50 毫秒）更新。 */
    private void scheduleMinute() {
        handler.removeCallbacks(minute);
        long now = System.currentTimeMillis();
        handler.postDelayed(minute, 60_000L - now % 60_000L + 50L);
    }

    private void hide() {
        handler.removeCallbacks(minute);
        handler.removeCallbacks(pulse);
        quake.on = false;                // 不再碰它，幾秒後連線自己斷
        if (shown && view != null) {
            try {
                wm.removeView(view);
            } catch (Throwable ignored) {
            }
        }
        shown = false;
    }

    // ---------------------------------------------------------------- 畫面

    /** 小時鐘的那一小塊：自己量大小、自己畫。 */
    private final class Face extends View {
        private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG), small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rc = new RectF();
        private float size, den = 1f;
        private boolean plate;
        boolean right;
        // 目前要畫的內容
        private Quake.Ev ev;
        private int evSeq = -1, mode, slide = -1;
        private String line1 = "", chip, note;
        private StaticLayout noteLayout;
        private float fade = 1f;
        private long slideAt;

        Face(Context c) {
            super(c);
            big.setColor(0xFFFFFFFF);
            big.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            small.setColor(0xD9FFFFFF);
            small.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        }

        void setup(float px, boolean plate, float den) {
            size = px;
            this.plate = plate;
            this.den = den;
            big.setTextSize(px);
            small.setTextSize(Math.max(9f * den, px * 0.42f));
            if (plate) {
                big.clearShadowLayer();
                small.clearShadowLayer();
            } else {
                big.setShadowLayer(6f * den, 0f, den, 0xCC000000);
                small.setShadowLayer(4f * den, 0f, den, 0xCC000000);
            }
        }

        /** 每秒（地震顯示中每 80 毫秒）看一次要不要換內容；回傳 true＝還在動畫中。 */
        boolean poll(int mode) {
            this.mode = mode;
            Quake.Ev e = mode > 0 ? quake.ev : null;
            long now = SystemClock.elapsedRealtime();
            boolean live = e != null && now < e.until && (mode == 2 ? e.max >= 1 : e.local >= 1);
            if (!live) e = null;
            if (e != ev || (e != null && quake.seq != evSeq)) {
                ev = e;
                evSeq = quake.seq;
                slide = -1;
                changed();
            }
            if (ev == null) return false;
            if (ev.kind == Quake.REPORT) {
                // 三張輪流：每張 3.5 秒，頭尾各 0.3 秒淡入淡出
                long t = now - slideAt;
                int n = (int) ((now / 3500L) % 3);
                if (n != slide) {
                    slide = n;
                    slideAt = now;
                    t = 0;
                    compose();
                    requestLayout();
                }
                float f = Math.min(1f, Math.min(t / 300f, (3500f - t) / 300f));
                f = Math.max(0f, f);
                if (f != fade) {
                    fade = f;
                    invalidate();
                }
            } else if (fade != 1f) {
                fade = 1f;
                invalidate();
            }
            return true;
        }

        void changed() {
            compose();
            requestLayout();
            invalidate();
        }

        /** 決定現在要畫哪些字。 */
        private void compose() {
            chip = null;
            note = null;
            noteLayout = null;
            if (ev == null) {
                fade = 1f;
                boolean h24 = android.text.format.DateFormat.is24HourFormat(getContext());
                line1 = new SimpleDateFormat(h24 ? "HH:mm" : "h:mm", Locale.TAIWAN).format(new Date());
                if (!h24) note = Calendar.getInstance().get(Calendar.AM_PM) == Calendar.AM ? "上午" : "下午";
                return;
            }
            String city = Weather.NAMES[Math.max(0, Math.min(Weather.NAMES.length - 1, quake.city))];
            if (ev.kind == Quake.SHAKE) {
                chip = "震度 " + Quake.LEVEL[clamp(ev.local)];
                line1 = city + "實測" + (ev.max > ev.local ? "・全臺最大 " + Quake.LEVEL[clamp(ev.max)] : "");
                note = Quake.SRC_TREM;
            } else {
                if (slide <= 0) line1 = "規模 " + String.format(Locale.US, "%.1f", ev.mag) + "・" + ev.loc;
                else if (slide == 1) line1 = city + " " + Quake.LEVEL[clamp(ev.local)] + "・最大 " + Quake.LEVEL[clamp(ev.max)];
                else line1 = "發生時間 " + new SimpleDateFormat("H:mm", Locale.TAIWAN).format(new Date(ev.time)) + "・深度 " + Math.round(ev.depth) + " 公里";
                chip = "地震報告";
                note = Quake.SRC_CWA;
            }
        }

        private int clamp(int level) {
            return Math.max(0, Math.min(9, level));
        }

        private float padX() {
            return (plate || ev != null ? 12f : 4f) * den;
        }

        private float padY() {
            return (plate || ev != null ? 6f : 2f) * den;
        }

        private float chipW() {
            return chip == null ? 0f : small.measureText(chip) * 1.25f + 14f * den;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            Paint.FontMetrics fm = big.getFontMetrics(), sm = small.getFontMetrics();
            float bigSize = ev == null ? size : Math.max(13f * den, size * 0.62f);
            big.setTextSize(bigSize);
            fm = big.getFontMetrics();
            float w = big.measureText(line1), h = fm.descent - fm.ascent;
            if (ev == null) {
                if (note != null) w += small.measureText(note) + 5f * den;
            } else {
                w += chipW() + 8f * den;
                // 第二行：來源與聲明全文，太長就折行（寬度至少 260dp，才不會折成很多行）
                int nw = Math.round(Math.max(w, 260f * den));
                noteLayout = new StaticLayout(note, small, nw, Layout.Alignment.ALIGN_NORMAL, 1.1f, 0f, false);
                w = Math.max(w, nw);
                h += 4f * den + noteLayout.getHeight();
            }
            setMeasuredDimension((int) Math.ceil(w + 2f * padX()), (int) Math.ceil(h + 2f * padY()));
        }

        @Override
        protected void onDraw(Canvas c) {
            float px = padX(), py = padY();
            if (plate || ev != null) {          // 半透明底：亮的畫面上也讀得到（地震資訊一律有底）
                fill.setColor(ev != null ? 0xB8000000 : 0x8C000000);
                rc.set(0f, 0f, getWidth(), getHeight());
                c.drawRoundRect(rc, 14f * den, 14f * den, fill);
            }
            Paint.FontMetrics fm = big.getFontMetrics();
            float base = py - fm.ascent, x = px;
            int a = Math.round(255f * fade);
            if (ev == null) {
                big.setAlpha(255);
                c.drawText(line1, x, base, big);
                if (note != null) {
                    small.setAlpha(217);
                    c.drawText(note, x + big.measureText(line1) + 5f * den, base, small);
                }
                return;
            }
            // 色塊：搖晃中依本地震度上色；報告階段用中性的深灰
            float cw = chipW(), ch = fm.descent - fm.ascent;
            fill.setColor(ev.kind == Quake.SHAKE ? LEVEL_COLOR[clamp(ev.local)] : 0xFF4A4A50);
            rc.set(x, py + ch * 0.1f, x + cw, py + ch * 0.9f);
            c.drawRoundRect(rc, 6f * den, 6f * den, fill);
            small.setAlpha(255);
            small.setFakeBoldText(true);
            small.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics sm = small.getFontMetrics();
            c.drawText(chip, x + cw * 0.5f, py + ch * 0.5f - (sm.ascent + sm.descent) * 0.5f, small);
            small.setTextAlign(Paint.Align.LEFT);
            small.setFakeBoldText(false);
            big.setAlpha(a);
            c.drawText(line1, x + cw + 8f * den, base, big);
            big.setAlpha(255);
            if (noteLayout != null) {
                small.setAlpha(184);
                c.save();
                c.translate(x, py + ch + 4f * den);
                noteLayout.draw(c);
                c.restore();
            }
        }
    }
}
