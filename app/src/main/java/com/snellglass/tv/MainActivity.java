package com.snellglass.tv;

import android.app.Activity;
import android.content.SharedPreferences;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * 遙控器：上下切換項目、左右改變數值、OK 按壓玻璃（或觸發「全部重設」）、
 * 返回鍵隱藏面板（面板隱藏時再按一次離開）、選單鍵切換面板。
 */
public class MainActivity extends Activity {
    private static final float PANEL_FRAC = 0.29f, MARGIN_FRAC = 0.022f;

    private FrameLayout root;
    private GLSurfaceView glView;
    private GlassRenderer renderer;
    private SettingsPanelView panel;
    private Settings settings;
    private SharedPreferences prefs;
    private boolean panelShown = true;
    private boolean backConsumed;
    private int appliedQuality = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = getSharedPreferences("glass", MODE_PRIVATE);
        settings = new Settings();
        settings.load(prefs);

        root = new FrameLayout(this);
        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        glView.setPreserveEGLContextOnPause(true);
        renderer = new GlassRenderer(this, fps -> runOnUiThread(() -> panel.setFps(fps)));
        // GL 圖層放在視窗上面並整個蓋住：系統合成器就只剩一個圖層要合成。
        // 這台電視的圖層全部由 GPU 合成，視窗那一層多一次全螢幕混色，實測光斑背景 54 → 60fps。設定面板因此改畫在 GL 裡。
        glView.setZOrderOnTop(true);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        root.addView(glView, new FrameLayout.LayoutParams(-1, -1));

        panel = new SettingsPanelView(this, settings);
        panel.sink = renderer::setPanel;
        root.addView(panel);
        setContentView(root);

        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol && b - t == ob - ot) return;
            int w = r - l, h = b - t;
            int m = Math.round(w * MARGIN_FRAC);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(w * PANEL_FRAC), h - 2 * m, Gravity.END | Gravity.TOP);
            lp.setMargins(m, m, m, m);
            renderer.setPanelRect((w - m - lp.width) / (float) w, m / (float) h, lp.width / (float) w, lp.height / (float) h);
            root.post(() -> {
                panel.setLayoutParams(lp);
                applyQuality(true);
            });
        });

        push();
        renderer.rightInset = PANEL_FRAC + MARGIN_FRAC * 2f;
    }

    /** 把目前數值的快照交給 GL 執行緒。 */
    private void push() {
        final float[] snap = settings.v.clone();
        glView.queueEvent(() -> renderer.setValues(snap));
        applyQuality(false);
    }

    private void applyQuality(boolean force) {
        int q = Math.round(settings.v[Settings.QUALITY]);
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

    private void showPanel(boolean show) {
        if (panelShown == show) return;
        panelShown = show;
        renderer.rightInset = show ? PANEL_FRAC + MARGIN_FRAC * 2f : 0f;
        renderer.panelShown = show;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) {
                    if (!panelShown) showPanel(true);
                    else panel.move(code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) {
                    if (!panelShown) {
                        showPanel(true);
                    } else if (settings.adjust(panel.current(), code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, e.getRepeatCount())) {
                        panel.refresh();
                        push();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (down && e.getRepeatCount() == 0) {
                    if (panelShown && panel.current().action) {
                        settings.reset();
                        panel.refresh();
                        push();
                    } else {
                        renderer.okHeld = true;
                    }
                } else if (!down) {
                    renderer.okHeld = false;
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (down && e.getRepeatCount() == 0) showPanel(!panelShown);
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (down && panelShown) {
                    if (e.getRepeatCount() == 0) showPanel(false);
                    backConsumed = true;
                    return true;
                }
                if (backConsumed) {   // 同一次按壓的後續事件不可再觸發離開
                    if (!down) backConsumed = false;
                    return true;
                }
                break;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
    }

    @Override
    protected void onPause() {
        settings.save(prefs);
        renderer.okHeld = false;
        glView.onPause();
        super.onPause();
    }
}
