package com.snellglass.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import java.util.HashMap;
import java.util.List;

/**
 * 按鍵服務（無障礙服務）。只做三件事：
 * 1. 攔截遙控器按鍵，依使用者的設定改做別的事（按一下／按住半秒各一種）。
 * 2. 從視窗切換事件得知前景 App 的套件名稱，原廠主畫面跑出來時切回琉璃。
 * 3. 螢幕小時鐘：在其他 App 上面的角落顯示時間（ClockOverlay）。
 * 不讀取畫面內容（canRetrieveWindowContent=false），也不連網（小時鐘開著地震資訊時例外，見 ClockOverlay）。
 * 系統裡登記的名字是 tw.liuli.launcher.keys.KeyRemapService（沿用 1.x）。
 */
public class KeyService extends AccessibilityService {
    interface Listener {
        void key(int code);
    }

    static volatile KeyService instance;
    /** 設定畫面的「攔截一顆鍵」：下一顆（不受保護的）按鍵交給它，只給一次。在主執行緒呼叫。 */
    static volatile Listener learner;
    /** 按鍵測試：每顆收到的鍵都通知它，不影響按鍵本身。 */
    static volatile Listener monitor;

    private static final long HOLD_MS = 600L;
    /** 常見的原廠電視主畫面。 */
    private static final String[] STOCK = {"com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher", "com.google.android.leanbacklauncher",
            "com.amazon.tv.launcher", "com.mitv.tvhome.atv", "com.tcl.waterfall.overseas", "com.android.tv.launcher"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<String, String> rules = new HashMap<>();
    private Runnable holdTimer;
    private boolean holdFired;
    private int downCode;
    private long lastJump, homeAt;
    /** 正式版的套件名稱。測試版和它並存時兩邊都在搶 Home 鍵，見 onAccessibilityEvent。 */
    private static final String OFFICIAL = "tw.liuli.launcher";
    ClockOverlay clock;

    @Override
    protected void onServiceConnected() {
        instance = this;
        reload();
        clock = new ClockOverlay(this);
        clock.start();
    }

    @Override
    public void onDestroy() {
        if (clock != null) clock.stop();
        clock = null;
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    /** 重新讀一次規則（設定畫面改完會叫）。 */
    void reload() {
        HashMap<String, String> m = new HashMap<>();
        List<Keys.Rule> l = Keys.load(this);
        for (Keys.Rule r : l) m.put(r.code + (r.hold ? "L" : "S"), r.action);
        synchronized (rules) {
            rules.clear();
            rules.putAll(m);
        }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        final int code = e.getKeyCode();
        final boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        final Listener mon = monitor;
        if (first && mon != null) handler.post(() -> mon.key(code));       // 按鍵測試：只看不攔

        final Listener learn = learner;
        if (learn != null) {
            // 基本鍵一律放行：不能改綁，使用者也才能用它們取消
            if (Keys.isProtected(code)) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) {
                learner = null;
                handler.post(() -> learn.key(code));
            }
            return true;
        }

        final String tap, hold;
        synchronized (rules) {
            tap = rules.get(code + "S");
            hold = rules.get(code + "L");
        }
        final boolean guard = code == KeyEvent.KEYCODE_HOME && tap == null && Keys.guardHome(this);
        if (tap == null && hold == null && !guard) return false;

        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (first) {
                downCode = code;
                holdFired = false;
                if (hold != null) {
                    holdTimer = () -> {
                        holdFired = true;
                        perform(hold);
                    };
                    handler.postDelayed(holdTimer, HOLD_MS);
                }
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            if (holdTimer != null) handler.removeCallbacks(holdTimer);
            holdTimer = null;
            if (code == downCode && !holdFired) {
                if (tap != null) perform(tap);
                else if (guard) {
                    homeAt = SystemClock.elapsedRealtime();
                    perform("home");
                }
                // 只設了「按住」：按一下盡量還原原本的功能（無障礙服務沒辦法把原本的按鍵補送回去，只有這兩顆做得到）
                else if (code == KeyEvent.KEYCODE_BACK) performGlobalAction(GLOBAL_ACTION_BACK);
                else if (code == KeyEvent.KEYCODE_HOME) openLiuli(null);
            }
            holdFired = false;
        }
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent ev) {
        if (ev.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || ev.getPackageName() == null) return;
        String pkg = ev.getPackageName().toString();
        // 測試版和正式版並存：兩邊的按鍵服務都攔 Home 鍵、都把自己叫到前面，後叫的贏。
        // 剛按完 Home（或剛從原廠主畫面跳回來）的幾秒內正式版冒出來（系統在按 Home 後會把背景啟動延後五秒），就再把自己叫回前面；平常從抽屜開正式版不受影響。
        if (OFFICIAL.equals(pkg) && !OFFICIAL.equals(getPackageName()) && Keys.guardHome(this)
                && SystemClock.elapsedRealtime() - homeAt < 8000) {
            openLiuli(null);
            return;
        }
        boolean stock = false;
        for (String s : STOCK) if (s.equals(pkg)) stock = true;
        if (!stock || !Keys.guardHome(this)) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastJump > 2000) {          // 兩秒內只跳一次：使用者刻意打開原廠的設定頁時不要來回彈
            lastJump = homeAt = now;
            openLiuli(null);
        }
    }

    private void perform(String a) {
        try {
            if (a.startsWith("app:")) {
                String pkg = Keys.head(a);
                Intent in = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (in == null) in = getPackageManager().getLaunchIntentForPackage(pkg);
                if (in != null) {
                    MStar.ensureStorage();
                    startActivity(in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } else toast("找不到 " + Keys.tail(a));
                return;
            }
            if (a.startsWith("source:")) {
                openLiuli("source:" + Keys.head(a));          // 切訊號源交給琉璃（它有訊號源清單與開啟的方法）
                return;
            }
            if (a.startsWith("media:")) {
                int code = Integer.parseInt(a.substring(6));
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
                return;
            }
            switch (a) {
                case "home": openLiuli(null); break;
                case "drawer":
                case "inputs":
                case "calendar":
                case "weather": openLiuli(a); break;
                case "clock": {
                    SharedPreferences sp = getSharedPreferences("launcher", MODE_PRIVATE);
                    boolean on = !sp.getBoolean("clockOn", false);
                    sp.edit().putBoolean("clockOn", on).apply();
                    toast("螢幕小時鐘：" + (on ? "開" : "關"));
                    break;
                }
                case "vol_up": volume(AudioManager.ADJUST_RAISE); break;
                case "vol_down": volume(AudioManager.ADJUST_LOWER); break;
                case "mute": volume(AudioManager.ADJUST_TOGGLE_MUTE); break;
                case "back": performGlobalAction(GLOBAL_ACTION_BACK); break;
                case "recents": performGlobalAction(GLOBAL_ACTION_RECENTS); break;
                case "notifications": performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); break;
                case "quick_settings": performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); break;
                case "power": performGlobalAction(GLOBAL_ACTION_POWER_DIALOG); break;
                case "screenshot": if (android.os.Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT); break;
                case "assistant":
                    if (!start(new Intent(Intent.ACTION_VOICE_COMMAND))) start(new Intent(Intent.ACTION_ASSIST));
                    break;
                case "settings": start(new Intent(Settings.ACTION_SETTINGS)); break;
                case "network": if (!start(new Intent(Settings.ACTION_WIFI_SETTINGS))) start(new Intent(Settings.ACTION_SETTINGS)); break;
                default: break;         // block：什麼都不做
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean start(Intent in) {
        try {
            startActivity(in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 調系統音量（顯示系統的音量條；接音響時也有效）。 */
    private void volume(int dir) {
        ((AudioManager) getSystemService(AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
    }

    private void toast(String s) {
        handler.post(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    /** 把琉璃叫到前面；[act]＝要它接著做的事（drawer、inputs、calendar、weather、source:編號），null＝只回主畫面。 */
    private void openLiuli(String act) {
        Intent in = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        in.putExtra("act", act == null ? "home" : act);
        start(in);
    }
}
