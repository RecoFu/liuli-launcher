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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        conf = new Conf();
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
        root.addView(glView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) root.post(() -> applyQualityNow(true));
        });

        weather = new Weather(now -> glView.queueEvent(() -> ui.setWeather(now)));
        weather.setCity(conf.city);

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
        final String what = in.getStringExtra("do");
        final int bg = in.getIntExtra("bg", -1);
        final String keys = in.getStringExtra("keys");
        if (what == null && bg < 0 && keys == null) return;
        glView.queueEvent(() -> {
            if (bg >= 0 && bg < Backdrop.COUNT) conf.bg = bg;
            if ("home".equals(what)) {
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
            } else if ("settings".equals(what)) {
                ui.closePanel();
                ui.open(ui.pages.root());
            } else if ("minimal".equals(what)) {
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_BACK, false, 0);
                ui.enterMinimal();
            } else if ("drawer".equals(what)) {
                ui.closePanel();
                ui.key(KeyEvent.KEYCODE_BACK, true, 0);
                ui.key(KeyEvent.KEYCODE_DPAD_DOWN, true, 0);
                ui.key(KeyEvent.KEYCODE_DPAD_DOWN, true, 0);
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

    void reloadApps() {
        runOnUiThread(() -> {
            if (loading) return;
            int w = root.getWidth() > 0 ? root.getWidth() : getResources().getDisplayMetrics().widthPixels;
            final float u = w / Launcher.DW;
            loading = true;
            new Thread(() -> {
                List<Apps.App> list;
                try {
                    list = Apps.load(this, Math.round(150f * u), Math.round(84f * u), 18f * u);
                } finally {
                    loading = false;
                }
                glView.queueEvent(() -> ui.setApps(list));
            }, "apps").start();
        });
    }

    void launch(final String pkg, final String cls) {
        runOnUiThread(() -> {
            try {
                Intent in = new Intent(Intent.ACTION_MAIN);
                in.setComponent(new ComponentName(pkg, cls));
                in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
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

    void setCity(String key) {
        weather.setCity(key);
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

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
        weather.start();
    }

    @Override
    protected void onPause() {
        glView.queueEvent(() -> conf.save());
        weather.stop();
        glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(pkgReceiver);
        super.onDestroy();
    }
}
