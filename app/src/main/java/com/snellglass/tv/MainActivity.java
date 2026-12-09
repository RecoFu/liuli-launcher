package com.snellglass.tv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.util.List;

/**
 * 只負責和系統打交道：建立 GL 圖層、把按鍵轉給介面（Launcher，在 GL 執行緒）、開 App、載入 App 清單與天氣。
 * 測試用：adb shell am start -n com.snellglass.tv/.MainActivity --es do settings|drawer|home [--ei bg 樣式編號]
 */
public class MainActivity extends Activity {
    private FrameLayout root;
    private GLSurfaceView glView;
    private GlassRenderer renderer;
    private Launcher ui;
    private Conf conf;
    private Weather weather;
    private int appliedQuality = -1;
    private boolean loading;

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reloadApps();
        }
    };

    private static String readText(java.io.File f) throws java.io.IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        conf = new Conf();
        migrate();
        conf.load(getSharedPreferences("launcher", MODE_PRIVATE));

        root = new FrameLayout(this);
        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        glView.setPreserveEGLContextOnPause(true);
        renderer = new GlassRenderer(this, conf);
        ui = new Launcher(this, renderer, conf);
        renderer.ui = ui;
        // GL 圖層放在視窗上面並整個蓋住：系統合成器就只剩一個圖層要合成（這台電視的圖層全部由 GPU 合成）
        glView.setZOrderOnTop(true);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        renderer.bootText = "琉璃 Launcher " + version() + " 載入中…";
        root.addView(glView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) root.post(() -> applyQualityNow(true));
        });

        weather = new Weather(now -> glView.queueEvent(() -> ui.setWeather(now)));
        Life.dir = getFilesDir();
        weather.setCity(conf.city, Towns.find(Weather.index(conf.city), conf.town), conf.town);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(pkgReceiver, f);
        reloadApps();
        debug(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        debug(intent);
    }

    /** adb 測試用的入口：不用靠模擬按鍵就能切到想看的畫面。 */
    private void debug(Intent in) {
        if (in == null) return;
        // 按鍵服務叫琉璃到前面，順便要它做一件事（回主畫面、開抽屜、訊號源、月曆、天氣、切到某個訊號源）
        final String act = in.getStringExtra("act");
        if (act != null) glView.queueEvent(() -> ui.remote(act));
        final String what = in.getStringExtra("do");
        final int bg = in.getIntExtra("bg", -1);
        final String keys = in.getStringExtra("keys");
        // 除錯：兩秒半後才換背景樣式並開始逐格截圖（用 adb 送 intent 會讓畫面暫停重建，當下看不到換樣式的過場）
        final int bgNext = in.getIntExtra("bgnext", -1);
        if (bgNext >= 0 && bgNext < Backdrop.COUNT) {
            glView.postDelayed(() -> glView.queueEvent(() -> {
                conf.bg = bgNext;
                renderer.traceI = 0;
                renderer.traceN = 24;
            }), 2500);
        }
        if (what == null && bg < 0 && keys == null && !in.hasExtra("mode") && !in.hasExtra("quake") && !in.hasExtra("oq") && !in.hasExtra("bind") && !in.hasExtra("updcheck") && !in.hasExtra("guard") && !in.hasExtra("clockon") && !in.hasExtra("blur") && !in.hasExtra("grain") && !in.hasExtra("frame") && !in.hasExtra("cold") && !in.hasExtra("emptydock") && !in.hasExtra("hue") && !in.hasExtra("wall") && !in.hasExtra("sat")) return;
        glView.queueEvent(() -> {
            if (in.hasExtra("cold")) ui.coldAgain();                 // 除錯：重播冷啟動的擴散
            if (in.hasExtra("emptydock")) {                          // 除錯：當成常用列是空的（不動設定）
                ui.dbgEmptyDock = in.getIntExtra("emptydock", 0) != 0;
                ui.rebuildLists();
            }
            if (in.hasExtra("blur")) conf.bgBlur = Math.max(0, Math.min(Conf.BLUR_SIGMA.length - 1, in.getIntExtra("blur", 0)));      // 除錯：背景模糊等級
            if (in.hasExtra("grain")) conf.grain = Math.max(0, Math.min(3, in.getIntExtra("grain", 0)));                              // 除錯：噪點
            if (in.hasExtra("frame")) {           // 除錯：黑框「粗細,圓角,漸變」
                String[] fr = String.valueOf(in.getStringExtra("frame")).split(",");
                try {
                    conf.frameT = Integer.parseInt(fr[0]);
                    conf.frameR = Integer.parseInt(fr[1]);
                    conf.frameF = Integer.parseInt(fr[2]);
                } catch (Exception ignored) {
                }
            }
            if (bg >= 0 && bg < Backdrop.COUNT) conf.bg = bg;
            if (in.hasExtra("hue")) conf.hue = in.getFloatExtra("hue", conf.hue);      // 除錯：背景色相、鮮豔度（--ef）
            if (in.hasExtra("sat")) conf.sat = in.getFloatExtra("sat", conf.sat);
            if (in.hasExtra("newslog")) News.dump(this);      // 除錯：抓一輪新聞標題寫進 logcat
            if (in.hasExtra("newsall")) conf.newsMask = in.getIntExtra("newsall", 0) != 0 ? News.ALL : News.DEFAULT;      // 除錯：訂閱全部來源／回到預設
            if (in.hasExtra("newsbar")) conf.newsBar = in.getIntExtra("newsbar", 0) != 0;      // 除錯：這一次先開／關主畫面新聞輪播（不存檔）
            if (in.hasExtra("fakeopen")) Geek.fakeOpen = in.getIntExtra("fakeopen", 0);      // 除錯：假裝台股（1）或美股（2）開盤中
            if (in.hasExtra("fakesrc")) {         // 除錯：塞幾個假的訊號源（模擬器沒有電視輸入）
                java.util.ArrayList<String[]> fs = new java.util.ArrayList<>();
                for (int i = 1; i <= in.getIntExtra("fakesrc", 6); i++) {
                    fs.add(new String[]{"fake" + i, "HDMI " + i + " 測試用訊號源", "HDMI", "1", "x", "1", "hdmi", "0"});
                }
                ui.setSources(fs);
            }
            if (in.hasExtra("vw")) {              // 除錯：把畫面縮成指定的寬高（置中），試 21:9、4:3 這類比例
                runOnUiThread(() -> glView.setLayoutParams(new FrameLayout.LayoutParams(in.getIntExtra("vw", -1), in.getIntExtra("vh", -1), android.view.Gravity.CENTER)));
            }
            if (in.hasExtra("nodiv")) renderer.dbgNoDiv = in.getIntExtra("nodiv", 0) != 0;
            if (in.hasExtra("fakeleave")) {        // 除錯：災防假改讀 App 自己外部資料夾裡的 leave.html（以前颱風天的公告頁）
                try {
                    java.io.File f = new java.io.File(getExternalFilesDir(null), "leave.html");
                    Life.fakeLeave = in.getIntExtra("fakeleave", 0) == 0 ? null : readText(f);
                } catch (Throwable e) {
                    android.util.Log.w("SnellGlass", "fakeleave " + e);
                }
            }
            if (in.hasExtra("mode")) {     // 除錯：資訊列的類型（0＝關掉、4＝自動輪播）
                int dm = in.getIntExtra("mode", 0);
                conf.bar = dm != 0;
                conf.barAuto = dm == 4;
                if (dm != 0 && dm != 4) conf.mode = conf.barNext(dm, 0);
            }
            if (in.hasExtra("updcheck")) Updater.debugCheck(this);   // 除錯：軟體更新只檢查與下載
            if (in.hasExtra("bind")) {     // 除錯：直接寫一條按鍵規則「鍵碼:short|long:動作」（動作留空＝刪除）
                String[] b = in.getStringExtra("bind").split(":", 3);
                if (b.length == 3) Keys.put(this, Integer.parseInt(b[0]), "long".equals(b[1]), b[2].isEmpty() ? null : b[2]);
            }
            if (in.hasExtra("guard")) Keys.setGuardHome(this, in.getBooleanExtra("guard", true));   // 除錯：主畫面保護開關
            if (in.hasExtra("clockon")) {   // 除錯：小時鐘開關（會存檔）
                conf.clockOn = in.getBooleanExtra("clockon", false);
                conf.save();
            }
            if (in.hasExtra("oq")) {      // 除錯：小時鐘上的假地震（0＝把地震資訊關回去；會存檔）
                int n = in.getIntExtra("oq", 1);
                conf.quake = n == 0 ? 0 : 2;
                conf.save();
                KeyService ks = KeyService.instance;
                if (n > 0 && ks != null && ks.clock != null) ks.clock.test(n);
            }
            if (in.hasExtra("quake")) {   // 除錯：塞一筆假地震（1 震度速報、2 地震報告）
                if (conf.quake == 0) conf.quake = 2;
                ui.quake.test(in.getIntExtra("quake", 1));
            }
            if ("home".equals(what)) {
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
            } else if ("settings".equals(what)) {
                ui.closePanel();
                ui.open(ui.pages.root());
            } else if ("weather".equals(what)) {
                ui.openFull(ui.wxScreen);
            } else if ("calendar".equals(what)) {
                ui.openFull(ui.calScreen);
            } else if ("news".equals(what)) {
                ui.openFull(ui.newsScreen);
            } else if ("panel".equals(what)) {      // 除錯：直接開資訊列的詳細頁（type 1 技術宅、2 金融圈、5 生活通；tab、row）
                final int ty = in.getIntExtra("type", 2), tb = in.getIntExtra("tab", 0), rw = in.getIntExtra("row", 0);
                glView.queueEvent(() -> ui.dbgPanel(ty, tb, rw));
            } else if ("arts".equals(what)) {
                ui.openFull(ui.artsScreen);
                ui.artsScreen.cat = Math.max(0, Math.min(3, in.getIntExtra("cat", 0)));
            } else if ("about".equals(what) || "advanced".equals(what) || "licenses".equals(what) || "appearance".equals(what) || "minimalpage".equals(what)
                    || "texture".equals(what) || "frame".equals(what) || "glass".equals(what) || "clock".equals(what) || "keys".equals(what)
                    || "info".equals(what) || "newspage".equals(what) || "newsen".equals(what) || "carousel".equals(what) || "leave".equals(what) || "sourcepick".equals(what) || "grant".equals(what) || "perf".equals(what) || "bindings".equals(what) || "choose".equals(what)) {
                ui.closePanel();
                ui.open(ui.pages.byName(what));
            } else if ("minimal".equals(what)) {
                ui.noClean = true;                 // 除錯入口不真的清背景程式
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_BACK, false, 0);
                ui.enterMinimal();
            } else if ("appmenu".equals(what) || "move".equals(what)) {
                ui.dbgAppMenu("move".equals(what));
            } else if ("rocket".equals(what)) {         // 除錯：清理結果卡（不真的清）
                ui.dbgResult();
            } else if ("sysapps".equals(what)) {        // 除錯：打開抽屜並展開系統應用，焦點停在最後一格（不經按鍵，免得誤開 App）
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_DPAD_DOWN, true, 0);
                ui.dbgSystem();
            } else if ("drawer".equals(what)) {
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_DPAD_DOWN, true, 0);
                ui.key(KeyEvent.KEYCODE_DPAD_DOWN, true, 0);
            }
            if (in.hasExtra("oldblur")) renderer.dbgOldBlur = in.getBooleanExtra("oldblur", false);
            if (in.hasExtra("wall")) renderer.dbgWall = in.getBooleanExtra("wall", false);      // 除錯：海報牆換色的紀錄
            int tr = in.getIntExtra("trace", 0);
            if (tr > 0) {             // 接下來 tr 格逐格截圖（存成 trace.png）
                renderer.traceI = 0;
                renderer.traceN = Math.min(24, tr);
            }
            if (keys != null) {   // u d l r o（確定）b（返回）
                for (char ch : keys.toCharArray()) {
                    int code = ch == 'u' ? KeyEvent.KEYCODE_DPAD_UP : ch == 'd' ? KeyEvent.KEYCODE_DPAD_DOWN : ch == 'l' ? KeyEvent.KEYCODE_DPAD_LEFT
                            : ch == 'r' ? KeyEvent.KEYCODE_DPAD_RIGHT : ch == 'o' ? KeyEvent.KEYCODE_DPAD_CENTER : ch == 'b' ? KeyEvent.KEYCODE_BACK : 0;
                    if (code == 0) continue;
                    ui.key(code, true, 0);
                    ui.key(code, false, 0);
                }
            }
        });
    }

    // ---------------------------------------------------------------- 給介面呼叫（從 GL 執行緒）

    /** 介面的縮放（每 dp 幾個像素）：介面固定 16:9 置中，比 16:9 寬的畫面看高度。 */
    private float uiScale() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = root.getWidth() > 0 ? root.getWidth() : dm.widthPixels, h = root.getHeight() > 0 ? root.getHeight() : dm.heightPixels;
        return Math.min(w / Launcher.DW, h / Launcher.DH);
    }

    void reloadApps() {
        runOnUiThread(() -> {
            if (loading) return;
            final float u = uiScale();
            loading = true;
            new Thread(() -> {
                List<Apps.App> list;
                try {
                    list = Apps.load(this, Math.round(150f * u), Math.round(84f * u), 18f * u);
                } finally {
                    loading = false;
                }
                final List<String[]> src = sources();
                glView.queueEvent(() -> {
                    ui.setApps(list);
                    ui.setSources(src);
                });
            }, "apps").start();
        });
    }

    /** 載入系統 App（背景執行緒），好了交給介面。 */
    void loadSystem(final java.util.Set<String> have) {
        runOnUiThread(() -> {
            final float u = uiScale();
            new Thread(() -> {
                List<Apps.App> list;
                try {
                    list = Apps.loadSystem(this, have, Math.round(150f * u), Math.round(84f * u), 18f * u);
                } catch (Throwable e) {
                    list = new java.util.ArrayList<>();
                }
                final List<Apps.App> got = list;
                glView.queueEvent(() -> ui.setSystem(got));
            }, "sysapps").start();
        });
    }

    /** 在繪圖執行緒跑（背景執行緒、按鍵服務的回呼要動介面時用）。 */
    void gl(Runnable r) {
        glView.queueEvent(r);
    }

    /** 過 [ms] 毫秒後在主執行緒跑。 */
    void later(long ms, Runnable r) {
        glView.postDelayed(r, ms);
    }

    /** 重新啟動琉璃（讓剛編譯好的機器碼生效）：設一個 1.5 秒後的鬧鐘把自己叫回來，然後結束。 */
    void restartSelf() {
        try {
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 7, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_CANCEL_CURRENT | (android.os.Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0));
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            am.set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 1500, pi);
        } catch (Throwable ignored) {
        }
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    void toast(final String text) {
        runOnUiThread(() -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show());
    }

    void launch(final String pkg, final String cls) {
        runOnUiThread(() -> {
            try {
                Intent in = new Intent(Intent.ACTION_MAIN);
                in.setComponent(new ComponentName(pkg, cls));
                in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                MStar.ensureStorage();       // 老電視：先把訊號源切到多媒體，App 的影片才不會跟類比雪花打架
                startActivity(in);
            } catch (Exception ignored) {
            }
        });
    }

    void openSettings(final String action) {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
    }

    /** 預設主畫面的選擇頁；很多電視沒有這一頁，改開系統設定。 */
    void homeSettings() {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                openSettings(android.provider.Settings.ACTION_SETTINGS);
            }
        });
    }

    /** 這個視窗的螢幕亮度：0～1；-1＝交還給系統。 */
    void brightness(final float v) {
        runOnUiThread(() -> {
            try {
                android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = v;
                getWindow().setAttributes(lp);
            } catch (Throwable ignored) {
            }
        });
    }

    /** 讀 assets 裡的一個文字檔（授權全文）。 */
    String assetText(String name) {
        try (java.io.InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    void appInfo(final String pkg) {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
    }

    void uninstall(final String pkg) {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        });
    }

    /** 電視的訊號源（HDMI、AV、電視…）：每個是 {id, 名稱, 種類}。只取最上層的埠，不含掛在埠下的 CEC 裝置。 */
    List<String[]> sources() {
        java.util.ArrayList<String[]> out = new java.util.ArrayList<>();
        try {
            android.media.tv.TvInputManager m = (android.media.tv.TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
            if (m == null) return out;
            for (android.media.tv.TvInputInfo in : m.getTvInputList()) {
                if (in.getParentId() != null) continue;
                // 在系統設定裡被隱藏的也列進來（預設不顯示在主畫面，使用者可以在「顯示哪些訊號源」打開）
                boolean sysHidden = android.os.Build.VERSION.SDK_INT >= 24 && in.isHidden(this);
                CharSequence label = android.os.Build.VERSION.SDK_INT >= 24 ? in.loadCustomLabel(this) : null;
                if (label == null) label = in.loadLabel(this);
                int t = in.getType();
                String kind = sourceKind(t, in.getId(), String.valueOf(label));
                String tag = "hdmi".equals(kind) ? "HDMI" : "av".equals(kind) ? "AV" : "comp".equals(kind) ? "色差" : "vga".equals(kind) ? "VGA"
                        : "dvi".equals(kind) ? "DVI" : "dp".equals(kind) ? "DP" : "tv".equals(kind) ? "電視" : "svideo".equals(kind) ? "S 端子"
                        : "scart".equals(kind) ? "SCART" : "usb".equals(kind) ? "多媒體" : "輸入";
                out.add(new String[]{in.getId(), String.valueOf(label), tag, in.isPassthroughInput() ? "1" : "0", in.getServiceInfo().packageName,
                        "tv".equals(kind) ? "0" : "hdmi".equals(kind) ? "1" : "2", kind, sysHidden ? "1" : "0"});
            }
            java.util.Collections.sort(out, (a, b) -> a[5].equals(b[5]) ? a[1].compareTo(b[1]) : a[5].compareTo(b[5]));
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 訊號源的種類（決定圖示與標籤）。先看系統回報的類型；回報「其他」或根本亂填的（早期電視廠自己寫的輸入服務常這樣）
     * 再從 id 和名稱裡找關鍵字。
     */
    static String sourceKind(int type, String id, String label) {
        switch (type) {
            case android.media.tv.TvInputInfo.TYPE_HDMI: return "hdmi";
            case android.media.tv.TvInputInfo.TYPE_COMPOSITE: return "av";
            case android.media.tv.TvInputInfo.TYPE_SVIDEO: return "svideo";
            case android.media.tv.TvInputInfo.TYPE_SCART: return "scart";
            case android.media.tv.TvInputInfo.TYPE_COMPONENT: return "comp";
            case android.media.tv.TvInputInfo.TYPE_VGA: return "vga";
            case android.media.tv.TvInputInfo.TYPE_DVI: return "dvi";
            case android.media.tv.TvInputInfo.TYPE_DISPLAY_PORT: return "dp";
            case android.media.tv.TvInputInfo.TYPE_TUNER: return "tv";
            default: break;
        }
        // s：id＋名稱，找夠長、不會誤中的字；w：只有名稱，找 tv、av、pc 這種短字（套件名稱裡到處都是 .tv.、media）
        String w = label.toLowerCase(java.util.Locale.ROOT), s = id.toLowerCase(java.util.Locale.ROOT) + " " + w;
        if (s.contains("hdmi") || s.contains("mhl")) return "hdmi";
        if (s.contains("ypbpr") || s.contains("component") || s.contains("色差") || s.contains("分量")) return "comp";
        if (s.contains("composite") || s.contains("cvbs") || s.contains("avinput") || s.contains("視訊") || s.contains("视频")
                || w.matches(".*(^|[^a-z])av\\s*\\d*([^a-z].*|$)")) return "av";
        if (s.contains("svideo") || s.contains("s-video")) return "svideo";
        if (s.contains("scart")) return "scart";
        if (s.contains("vga") || s.contains("d-sub") || w.matches(".*(^|[^a-z])(pc|rgb)([^a-z].*|$)")) return "vga";
        if (s.contains("dvi")) return "dvi";
        if (s.contains("displayport") || w.matches(".*(^|[^a-z])dp\\s*\\d*([^a-z].*|$)")) return "dp";
        if (w.contains("usb") || w.contains("storage") || w.contains("media") || w.contains("多媒體") || w.contains("多媒体")) return "usb";
        if (s.contains("tuner") || s.contains("atv") || s.contains("dtv") || s.contains("dvb")
                || s.contains("atsc") || s.contains("isdb") || s.contains("dtmb") || s.contains("antenna") || s.contains("cable") || s.contains("電視")
                || s.contains("电视") || s.contains("天線") || s.contains("數位") || s.contains("類比") || w.matches(".*(^|[^a-z])tv([^a-z].*|$)")) return "tv";
        return "other";
    }

    void openSource(final String[] s) {
        runOnUiThread(() -> {
            Uri uri = "1".equals(s[3]) ? android.media.tv.TvContract.buildChannelUriForPassthroughInput(s[0])
                    : android.media.tv.TvContract.buildChannelsUriForInput(s[0]);
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ignored) {
            }
            // 沒有 App 處理這個網址：改開提供這個訊號源的 App
            try {
                Intent in = getPackageManager().getLeanbackLaunchIntentForPackage(s[4]);
                if (in == null) in = getPackageManager().getLaunchIntentForPackage(s[4]);
                if (in != null) {
                    startActivity(in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }
            } catch (Exception ignored) {
            }
            android.widget.Toast.makeText(this, "無法切換到 " + s[1], android.widget.Toast.LENGTH_SHORT).show();
        });
    }

    boolean online() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable e) {
            return true;
        }
    }

    /** 從 1.x 更新上來：把常用列和隱藏的 App 搬過來（只搬一次；其他設定格式不同，用預設值）。 */
    private void migrate() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences("launcher", MODE_PRIVATE);
            if (sp.contains("dock") || sp.getBoolean("migrated", false)) return;
            android.content.SharedPreferences.Editor e = sp.edit().putBoolean("migrated", true);
            String order = getSharedPreferences("dock", MODE_PRIVATE).getString("order", null);
            if (order != null) e.putString("dock", order);
            StringBuilder hid = new StringBuilder();
            for (Object v : getSharedPreferences("hidden_apps", MODE_PRIVATE).getAll().values()) {
                if (!(v instanceof java.util.Set)) continue;
                for (Object s : (java.util.Set<?>) v) hid.append(hid.length() > 0 ? "," : "").append(s);
            }
            if (hid.length() > 0) e.putString("hidden", hid.toString());
            // 螢幕小時鐘的設定（1.x 存在 settings 裡）
            android.content.SharedPreferences old = getSharedPreferences("settings", MODE_PRIVATE);
            if (old.contains("clock_on")) {
                e.putBoolean("clockOn", old.getBoolean("clock_on", false)).putInt("clockCorner", old.getInt("clock_corner", 1)).putInt("clockSize", old.getInt("clock_size", 22))
                        .putInt("clockX", old.getInt("clock_x", 40)).putInt("clockY", old.getInt("clock_y", 28)).putInt("clockBg", old.getInt("clock_bg", 0));
            }
            e.apply();
        } catch (Throwable ignored) {
        }
    }

    /** 可用／全部記憶體（MB）。 */
    long[] memory() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return new long[]{mi.availMem >> 20, mi.totalMem >> 20};
    }

    /** 火箭：結束背景程式，回傳多出來的記憶體（MB）。 */
    long clean() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        long before = memory()[0];
        try {
            // 不動自己，也不動系統目前的主畫面 App
            android.content.pm.ResolveInfo home = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
            String homePkg = home != null && home.activityInfo != null ? home.activityInfo.packageName : "";
            for (android.content.pm.ApplicationInfo ai : getPackageManager().getInstalledApplications(0)) {
                if (ai.packageName.equals(getPackageName()) || ai.packageName.equals(homePkg)) continue;
                am.killBackgroundProcesses(ai.packageName);
            }
            Thread.sleep(400);
        } catch (Throwable ignored) {
        }
        return Math.max(0, memory()[0] - before);
    }

    String ip() {
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (java.net.InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof java.net.Inet4Address) return a.getHostAddress() + "（" + (ni.getName().startsWith("eth") ? "有線" : "Wi-Fi") + "）";
                }
            }
        } catch (Throwable ignored) {
        }
        return "沒有連線";
    }

    void setCity(String key) {
        weather.setCity(key, Towns.find(Weather.index(key), conf.town), conf.town);
    }

    String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    void applyQuality(final int q) {
        runOnUiThread(() -> {
            pendingQuality = q;
            applyQualityNow(false);
        });
    }

    private int pendingQuality = -1;

    private void applyQualityNow(boolean force) {
        int q = pendingQuality >= 0 ? pendingQuality : conf.quality;
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0 || (!force && q == appliedQuality)) return;
        appliedQuality = q;
        if (q == 0) {
            glView.getHolder().setSizeFromLayout();
        } else {
            float s = q == 1 ? 0.75f : 0.5f;
            glView.getHolder().setFixedSize(Math.round(w * s), Math.round(h * s));
        }
    }

    // ---------------------------------------------------------------- 按鍵與生命週期

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        final int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BACK: {
                final boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
                final int repeat = e.getRepeatCount();
                glView.queueEvent(() -> ui.key(code, down, repeat));
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    // 滑鼠／空中飛鼠／觸控：移到哪裡焦點就到哪裡，點一下＝確定，按住＝長按，拖曳＝捲動，滾輪＝上下，右鍵＝返回
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        final int a = e.getActionMasked();
        final float x = e.getX() - glView.getLeft(), y = e.getY() - glView.getTop(), sx = glView.getWidth() > 0 ? x / glView.getWidth() : 0f, sy = glView.getHeight() > 0 ? y / glView.getHeight() : 0f;
        if (a == android.view.MotionEvent.ACTION_HOVER_MOVE) {
            glView.queueEvent(() -> ui.pointer(sx, sy, 0));
            return true;
        }
        if (a == android.view.MotionEvent.ACTION_SCROLL) {
            final float v = e.getAxisValue(android.view.MotionEvent.AXIS_VSCROLL);
            if (v != 0f) glView.queueEvent(() -> ui.pointer(sx, sy, v > 0f ? 2 : 3));
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        final int a = e.getActionMasked();
        final float sx = glView.getWidth() > 0 ? (e.getX() - glView.getLeft()) / glView.getWidth() : 0f, sy = glView.getHeight() > 0 ? (e.getY() - glView.getTop()) / glView.getHeight() : 0f;
        final boolean right = (e.getButtonState() & android.view.MotionEvent.BUTTON_SECONDARY) != 0;
        if (a == android.view.MotionEvent.ACTION_DOWN) {
            if (right) glView.queueEvent(() -> {
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_BACK, false, 0);
            });
            else glView.queueEvent(() -> ui.pointer(sx, sy, 1));
        } else if (a == android.view.MotionEvent.ACTION_MOVE) {
            glView.queueEvent(() -> ui.pointer(sx, sy, 4));
        } else if (a == android.view.MotionEvent.ACTION_UP) {
            glView.queueEvent(() -> ui.pointer(sx, sy, 5));
        } else if (a == android.view.MotionEvent.ACTION_CANCEL) {
            glView.queueEvent(() -> ui.pointer(sx, sy, 6));
        }
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
        glView.queueEvent(() -> ui.resumed());
        weather.start();
        ClockOverlay.liuliResumed = true;        // 螢幕小時鐘：琉璃在前景時隱藏（主畫面本來就有大時鐘）
        ClockOverlay.refresh();
    }

    @Override
    protected void onPause() {
        glView.queueEvent(() -> {
            conf.save();
            ui.trim();           // GL 環境還在的最後時機：放掉回來第一眼用不到的圖
        });
        weather.stop();
        ClockOverlay.liuliResumed = false;
        ClockOverlay.refresh();
        glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(pkgReceiver);
        super.onDestroy();
    }
}
