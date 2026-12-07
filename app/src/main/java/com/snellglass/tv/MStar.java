package com.snellglass.tv;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * 老電視（MStar 晶片）的一個細節：冷開機後晶片的「訊號源」停在上次的類比電視，原廠桌面一出現會把它切到
 * 「多媒體（Storage）」，把硬體解碼層交給 App。開機直接進琉璃時沒有人做這一步，外部 App 播影片會和類比雪花打架。
 *
 * 所以開外部 App 之前先叫 {@link #ensureStorage()}：有 MStar 的系統介面、而且訊號源不是多媒體時才切過去。
 * 不是 MStar 的電視找不到這些類別，第一次就放棄、之後什麼都不做；系統不准呼叫（要系統簽章）時也一樣放棄。
 * 全部用反射，沒有 MStar 的函式庫也能編譯、安裝。
 */
final class MStar {
    private static volatile boolean gaveUp;

    static void ensureStorage() {
        if (gaveUp) return;
        try {
            Object m = Class.forName("com.mstar.android.tv.TvCommonManager").getMethod("getInstance").invoke(null);
            if (m == null || (!byInt(m) && !byEnum(m))) gaveUp = true;
        } catch (Throwable t) {
            gaveUp = true;       // 不是 MStar，或系統不准：之後不再試
        }
    }

    /** 較新的 MStar SDK：訊號源是 int 常數。 */
    private static boolean byInt(Object m) throws Exception {
        Class<?> c = m.getClass();
        int storage;
        try {
            storage = c.getField("INPUT_SOURCE_STORAGE").getInt(null);
        } catch (NoSuchFieldException e) {
            return false;
        }
        int cur = (Integer) c.getMethod("getCurrentTvInputSource").invoke(m);
        if (cur != storage) {
            c.getMethod("setInputSource", int.class).invoke(m, storage);
            Log.i("SnellGlass", "MStar 訊號源 " + cur + " → 多媒體(" + storage + ")");
        }
        return true;
    }

    /** 較舊的 MStar SDK：訊號源是 EnumInputSource。 */
    private static boolean byEnum(Object m) throws Exception {
        Class<?> e;
        try {
            e = Class.forName("com.mstar.android.tvapi.common.vo.TvOsType$EnumInputSource");
        } catch (ClassNotFoundException x) {
            return false;
        }
        Object storage = e.getField("E_INPUT_SOURCE_STORAGE").get(null), cur = null;
        Class<?> c = m.getClass();
        try {
            cur = c.getMethod("getCurrentInputSource").invoke(m);
        } catch (Throwable ignored) {
        }
        if (cur != storage) {
            Method set = c.getMethod("setInputSource", e);
            set.invoke(m, storage);
            Log.i("SnellGlass", "MStar 訊號源 " + cur + " → " + storage);
        }
        return true;
    }
}
