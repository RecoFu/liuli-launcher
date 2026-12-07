package com.snellglass.tv;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.view.KeyEvent;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * 遙控器按鍵改綁的設定：每一條是「哪顆鍵、按一下還是按住、做什麼」。按鍵服務與設定畫面共用（同一個程序，直接讀設定檔）。
 * 動作存成一個字串（跟 1.x 同一種寫法、同一個設定檔，更新上來綁定都還在）：
 * home drawer inputs calendar weather clock｜vol_up vol_down mute｜media:鍵碼｜back recents notifications quick_settings
 * assistant settings network power screenshot｜block｜app:套件|名稱｜source:編號|名稱
 */
final class Keys {
    static final String PREFS = "keymap";

    static final class Rule {
        final int code;
        final boolean hold;
        final String action;

        Rule(int code, boolean hold, String action) {
            this.code = code;
            this.hold = hold;
            this.action = action;
        }
    }

    static final String[] LIULI = {"home", "drawer", "inputs", "calendar", "weather", "clock"};
    static final String[] VOLUME = {"vol_up", "vol_down", "mute"};
    static final String[] SYSTEM = {"back", "recents", "notifications", "quick_settings", "assistant", "settings", "network", "power", "screenshot"};
    static final int[] MEDIA = {KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_STOP};

    /** 受保護的基本鍵：改綁任何一顆都會讓遙控器失去基本操作，所以不開放。 */
    static boolean isProtected(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
            case KeyEvent.KEYCODE_WAKEUP:
                return true;
        }
        return false;
    }

    /** 動作給人看的名稱。 */
    static String label(String a) {
        if (a == null) return "原本的功能";
        if (a.startsWith("app:")) return "開啟 " + tail(a);
        if (a.startsWith("source:")) return "切換到 " + tail(a);
        if (a.startsWith("media:")) {
            int c = 0;
            try {
                c = Integer.parseInt(a.substring(6));
            } catch (Exception ignored) {
            }
            return c == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ? "播放／暫停" : c == KeyEvent.KEYCODE_MEDIA_NEXT ? "下一個" : c == KeyEvent.KEYCODE_MEDIA_PREVIOUS ? "上一個"
                    : c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? "快轉" : c == KeyEvent.KEYCODE_MEDIA_REWIND ? "倒轉" : c == KeyEvent.KEYCODE_MEDIA_STOP ? "停止播放" : "媒體鍵 " + c;
        }
        switch (a) {
            case "home": return "回到琉璃主畫面";
            case "drawer": return "開啟所有 App";
            case "inputs": return "開啟訊號源選單";
            case "calendar": return "開啟月曆";
            case "weather": return "開啟天氣";
            case "clock": return "螢幕小時鐘 開／關";
            case "vol_up": return "音量加大";
            case "vol_down": return "音量減小";
            case "mute": return "靜音／取消靜音";
            case "back": return "返回";
            case "recents": return "最近使用的 App";
            case "notifications": return "通知";
            case "quick_settings": return "快速設定面板";
            case "assistant": return "語音助理";
            case "settings": return "開啟系統設定";
            case "network": return "開啟網路設定";
            case "power": return "電源選單";
            case "screenshot": return "截圖";
            case "block": return "停用這顆鍵";
        }
        return a;
    }

    /** app:套件|名稱、source:編號|名稱 的後半（名稱）；[head] 取前半。 */
    static String tail(String a) {
        int c = a.indexOf(':'), bar = a.indexOf('|');
        return bar < 0 ? a.substring(c + 1) : a.substring(bar + 1);
    }

    static String head(String a) {
        int c = a.indexOf(':'), bar = a.indexOf('|');
        return bar < 0 ? a.substring(c + 1) : a.substring(c + 1, bar);
    }

    static String keyName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_HOME: return "Home 主畫面鍵";
            case KeyEvent.KEYCODE_BACK: return "返回鍵";
            case KeyEvent.KEYCODE_DPAD_CENTER: return "確定鍵";
            case KeyEvent.KEYCODE_MENU: return "選單鍵";
            case KeyEvent.KEYCODE_SETTINGS: return "設定鍵";
            case KeyEvent.KEYCODE_TV_INPUT: return "訊號源鍵";
            case KeyEvent.KEYCODE_GUIDE: return "節目表鍵";
            case KeyEvent.KEYCODE_ASSIST:
            case KeyEvent.KEYCODE_VOICE_ASSIST:
            case KeyEvent.KEYCODE_SEARCH: return "語音／搜尋鍵";
            case KeyEvent.KEYCODE_BOOKMARK: return "書籤鍵";
            case KeyEvent.KEYCODE_PROG_RED: return "紅色鍵";
            case KeyEvent.KEYCODE_PROG_GREEN: return "綠色鍵";
            case KeyEvent.KEYCODE_PROG_YELLOW: return "黃色鍵";
            case KeyEvent.KEYCODE_PROG_BLUE: return "藍色鍵";
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return "播放／暫停鍵";
        }
        String s = KeyEvent.keyCodeToString(code);
        return (s.startsWith("KEYCODE_") ? s.substring(8) : s) + "（" + code + "）";
    }

    static String pressName(boolean hold) {
        return hold ? "按住半秒" : "按一下";
    }

    // ---------------------------------------------------------------- 存取

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject json(Context c) {
        try {
            return new JSONObject(sp(c).getString("rules", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static List<Rule> load(Context c) {
        ArrayList<Rule> out = new ArrayList<>();
        JSONObject j = json(c);
        for (Iterator<String> it = j.keys(); it.hasNext(); ) {
            String k = it.next();
            String[] p = k.split(":");
            try {
                String a = j.optString(k);
                if (!a.isEmpty()) out.add(new Rule(Integer.parseInt(p[0]), p.length > 1 && "long".equals(p[1]), a));
            } catch (Exception ignored) {
            }
        }
        Collections.sort(out, (x, y) -> x.code != y.code ? Integer.compare(x.code, y.code) : Boolean.compare(x.hold, y.hold));
        return out;
    }

    static String find(Context c, int code, boolean hold) {
        String a = json(c).optString(code + ":" + (hold ? "long" : "short"));
        return a.isEmpty() ? null : a;
    }

    /** 存一條；[action]＝null 刪除（恢復原本的功能）。 */
    static void put(Context c, int code, boolean hold, String action) {
        JSONObject j = json(c);
        String k = code + ":" + (hold ? "long" : "short");
        try {
            if (action == null) j.remove(k);
            else j.put(k, action);
        } catch (Exception ignored) {
        }
        sp(c).edit().putString("rules", j.toString()).apply();
        KeyService s = KeyService.instance;
        if (s != null) s.reload();
    }

    static void clear(Context c) {
        sp(c).edit().putString("rules", "{}").apply();
        KeyService s = KeyService.instance;
        if (s != null) s.reload();
    }

    /** 攔截精靈：已經攔到、還沒設定功能的鍵（0＝沒有）。存起來，離開再回來還在。 */
    static int pending(Context c) {
        return sp(c).getInt("pending_key", 0);
    }

    static void setPending(Context c, int code) {
        sp(c).edit().putInt("pending_key", code).apply();
    }

    /** 防止回到原廠主畫面：攔 Home 鍵、原廠主畫面跳出來就切回琉璃。預設開。 */
    static boolean guardHome(Context c) {
        return sp(c).getBoolean("guard_home", true);
    }

    static void setGuardHome(Context c, boolean on) {
        sp(c).edit().putBoolean("guard_home", on).apply();
    }

    static ComponentName service(Context c) {
        return new ComponentName(c, "tw.liuli.launcher.keys.KeyRemapService");
    }

    /** 按鍵服務（無障礙服務）在系統裡啟用了嗎。 */
    static boolean enabled(Context c) {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null) return false;
            ComponentName me = service(c);
            for (String p : s.split(":")) if (me.equals(ComponentName.unflattenFromString(p))) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 用電腦啟用的指令（有些電視的無障礙選單不列第三方服務）。 */
    static String adbCommand(Context c) {
        return "adb shell settings put secure enabled_accessibility_services " + service(c).flattenToShortString();
    }

    private Keys() {
    }
}
