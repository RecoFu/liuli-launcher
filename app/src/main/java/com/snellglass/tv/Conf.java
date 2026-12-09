package com.snellglass.tv;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 所有設定的目前數值與存檔。只在 GL 執行緒讀寫（介面邏輯都在那裡）。
 * 玻璃樣式分三組，各自一份參數：下方抽屜、按鈕、側邊設定。長度單位是「720p 參考像素」。
 */
final class Conf {
    static final int DRAWER = 0, BUTTON = 1, SIDE = 2, GROUPS = 3;
    static final String[] GROUP_NAMES = {"下方抽屜", "按鈕", "側邊設定"};

    static final int G_TONE = 0, G_TINT = 1, G_TINT_AMT = 2, G_PROFILE = 3, G_IOR = 4, G_DEPTH = 5, G_BEZEL = 6,
            G_DISP = 7, G_FROST = 8, G_BLUR = 9, G_WASH = 10, G_WASH_FLAT = 11, G_SAT = 12, G_SHINE = 13,
            G_RIM = 14, G_SEAM = 15, G_LIGHT = 16, G_RADIUS = 17, G_TINT_HUE = 18, G_TINT_SAT = 19, G_COUNT = 20;

    static final int[] TINT_COLORS = {0x00000000, 0xFF0A84FF, 0xFFFF3B30, 0xFF34C759, 0xFFAF52DE};
    static final int TINT_CUSTOM = 5, TINT_THEME = 6;
    /** 目前的主題色（背景正在用的色相與鮮豔度，自動色彩時會跟著焦點變）：繪圖執行緒每格更新。 */
    static volatile float themeHue = 228f, themeSat = 0.5f;

    /** 這一組玻璃的染色（ARGB；透明＝不染）。「自訂」用色盤選的色相與鮮豔度。 */
    static int tint(float[] p) {
        int i = Math.max(0, Math.min(TINT_THEME, Math.round(p[G_TINT])));
        if (i < TINT_CUSTOM) return TINT_COLORS[i];
        // 跟隨主題：色相取 6° 一階（網格的打光顏色要跟著重算，漸變途中不必每格都算）
        if (i == TINT_THEME) return android.graphics.Color.HSVToColor(new float[]{(Math.round(themeHue / 6f) * 6f) % 360f, Math.max(0.25f, Math.min(1f, themeSat * 1.5f)), 1f});
        return android.graphics.Color.HSVToColor(new float[]{p[G_TINT_HUE], Math.max(0f, Math.min(1f, p[G_TINT_SAT])), 1f});
    }

    /** 一個可調項目：有 [options] 的是選項，其餘是滑桿。 */
    static final class Def {
        final String label, hint;
        final String[] options;
        final float min, max, step;
        final int decimals;

        Def(String label, String hint, String... options) {
            this.label = label;
            this.hint = hint;
            this.options = options;
            min = 0f;
            max = options.length - 1;
            step = 1f;
            decimals = 0;
        }

        Def(String label, String hint, float min, float max, float step, int decimals) {
            this.label = label;
            this.hint = hint;
            this.options = null;
            this.min = min;
            this.max = max;
            this.step = step;
            this.decimals = decimals;
        }

        String text(float v) {
            if (options != null) return options[Math.max(0, Math.min(options.length - 1, Math.round(v)))];
            if (decimals == 0) return String.valueOf(Math.round(v));
            return String.format(java.util.Locale.US, "%." + decimals + "f", v);
        }

        /** 左右鍵調一格；選項會繞圈（長按不繞）。 */
        float step(float v, int dir, int repeat) {
            if (options != null) {
                int n = options.length, i = Math.round(v) + dir;
                return repeat > 0 ? Math.max(0, Math.min(n - 1, i)) : (i % n + n) % n;
            }
            int mult = repeat > 20 ? 4 : repeat > 6 ? 2 : 1;
            float nv = Math.round((v + dir * step * mult) / step) * step;
            return Math.max(min, Math.min(max, nv));
        }
    }

    static final Def[] GLASS = new Def[G_COUNT];

    static {
        GLASS[G_TONE] = new Def("色調", null, "亮", "暗", "自動");
        GLASS[G_TINT] = new Def("染色", null, "無", "藍", "紅", "綠", "紫", "自訂", "跟隨主題");
        GLASS[G_TINT_HUE] = new Def("染色色相", null, 0f, 360f, 1f, 0);
        GLASS[G_TINT_SAT] = new Def("染色鮮豔度", null, 0f, 1f, 0.01f, 2);
        GLASS[G_TINT_AMT] = new Def("染色強度", null, 0.1f, 1f, 0.05f, 2);
        GLASS[G_PROFILE] = new Def("邊緣輪廓", null, "Squircle", "Circle", "Chamfer");
        GLASS[G_IOR] = new Def("折射率", "1 是空氣，玻璃約 1.5", 1f, 2.5f, 0.05f, 2);
        GLASS[G_DEPTH] = new Def("厚度", "邊緣能折射到多遠的內容", 0f, 160f, 2f, 0);
        GLASS[G_BEZEL] = new Def("邊緣寬度", "發生折射的圓弧邊寬", 4f, 140f, 2f, 0);
        GLASS[G_DISP] = new Def("色散", "邊緣紅藍分離的程度", 0f, 0.6f, 0.02f, 2);
        GLASS[G_FROST] = new Def("霧面", "0 透明 → 1 全霧", 0f, 1f, 0.05f, 2);
        GLASS[G_BLUR] = new Def("霧面模糊", "霧面的模糊半徑", 0f, 30f, 1f, 0);
        GLASS[G_WASH] = new Def("染白／染暗", "一層薄霧，讓上面的字好讀", 0f, 1.5f, 0.05f, 2);
        GLASS[G_WASH_FLAT] = new Def("薄霧分布", "0 由上往下漸變 → 1 整片平面", 0f, 1f, 0.1f, 1);
        GLASS[G_SAT] = new Def("飽和度", null, 0f, 2f, 0.05f, 2);
        GLASS[G_SHINE] = new Def("亮邊強度", "邊緣高光與反光", 0f, 2f, 0.05f, 2);
        GLASS[G_RIM] = new Def("亮邊擴散", "越大越寬、越柔", 0.4f, 12f, 0.2f, 1);
        GLASS[G_SEAM] = new Def("內圈暗線", "0 消失 → 3 突顯", 0f, 3f, 0.1f, 1);
        GLASS[G_LIGHT] = new Def("光源角度", "由正上方順時針的角度", -180f, 180f, 3f, 0);
        GLASS[G_RADIUS] = new Def("圓角半徑", null, 0f, 120f, 2f, 0);
    }

    /** 2026-12-06 在電視上調好的那一組（全霧的膠囊）當三組共同的起點。 */
    static float[] glassDefaults(int group) {
        float[] d = new float[G_COUNT];
        d[G_TINT_AMT] = 0.5f;
        d[G_TINT_HUE] = 210f;
        d[G_TINT_SAT] = 0.8f;
        d[G_PROFILE] = 1f;
        d[G_IOR] = 1.55f;
        d[G_DEPTH] = 48f;
        d[G_BEZEL] = 140f;
        d[G_DISP] = 0.16f;
        d[G_FROST] = 1f;
        d[G_BLUR] = group == BUTTON ? 3f : 9f;
        d[G_WASH] = 0.35f;
        d[G_SAT] = 1.8f;
        d[G_SHINE] = 0.1f;
        d[G_RIM] = 0.6f;
        d[G_SEAM] = 1f;
        d[G_LIGHT] = -51f;
        d[G_RADIUS] = group == DRAWER ? 46f : 40f;
        return d;
    }

    static boolean glassVisible(int group, float[] v, int id) {
        if (id == G_TINT_AMT) return v[G_TINT] > 0.5f;
        if (id == G_TINT_HUE || id == G_TINT_SAT) return false;      // 用色盤選，不是滑桿
        if (id == G_BLUR) return v[G_FROST] > 0.001f;
        if (id == G_RADIUS) return group != BUTTON;   // 按鈕的圓角跟著按鈕的形狀
        return true;
    }

    // ---------------------------------------------------------------- 數值

    final float[][] glass = new float[GROUPS][];
    float[][] bgPar = BgParams.defaults();
    int bg = Backdrop.BOKEH;
    float hue = 228f, sat = 0.5f, flow = 1f;
    boolean newsBar = true;        // 新聞：主畫面時鐘下面的一行輪播＋新聞頁；預設開（設定 → 新聞 可以關）
    int newsSec = 3;               // 輪播幾秒換一則
    /** 輪播秒數照標題長度動態調整（預設）：最短的標題停 newsMin 秒，排滿一整行的停 newsMax 秒。關掉＝固定每 newsSec 秒換一則。 */
    boolean newsDyn = true;
    int newsMin = 2, newsMax = 5;
    boolean follow = true;         // 背景顏色跟著焦點上的 App
    int quality;                   // 0＝100%、1＝75%、2＝50%
    String city = "taipei";
    /** 鄉鎮市區的名字；空字串＝全區（用縣市的座標）。換縣市時清空。 */
    String town = "";

    /** 目前地點的 {緯度, 經度}：選了鄉鎮用鄉鎮的中心點，否則用縣市的。 */
    float[] at() {
        int i = Weather.index(city);
        float[] t = Towns.find(i, town);
        return t != null ? t : new float[]{Weather.LAT[i], Weather.LON[i]};
    }
    final List<String> dock = new ArrayList<>();
    final Set<String> hidden = new HashSet<>();
    /** 不顯示在主畫面的訊號源（訊號源的 id）。 */
    final Set<String> srcHidden = new HashSet<>();
    /** 系統設定裡隱藏、但使用者要它顯示在主畫面的訊號源。 */
    final Set<String> srcShown = new HashSet<>();
    boolean dockSet;
    // 簡潔模式：閒置幾秒後自動進入（0＝只能手動）、微光（0 關 1 輕 2 中 3 深）、微飄移
    int idle = 60, dim = 1;
    boolean drift = true;
    boolean minClean = true;       // 進入簡潔模式時自動清理背景程式
    // 背景質感：細緻噪點（0 關、1 極細、2 細、3 中）、背景模糊（0 關、1～6）；黑框往內漸變的範圍（dp）
    int grain, bgBlur, frameF;
    static final String[] GRAINS = {"關", "極細", "細", "中"};
    static final float[] BLUR_SIGMA = {0f, 8f, 12f, 18f, 24f, 36f, 48f};      // 1080p 的像素
    // 螢幕小時鐘（看其他 App 時角落的時間）：開關、角落（0 左上 1 右上 2 左下 3 右下）、字級、往內位移（dp）、背景（0 陰影 1 半透明底）
    boolean clockOn;
    int clockCorner = 2, clockSize = 22, clockX = 40, clockY = 28, clockBg;
    static final String[] CORNERS = {"左上", "右上", "左下", "右下"};
    // 技術宅模式：主畫面多一列系統儀表和火箭（清理背景程式）
    /** 資訊列現在顯示哪個類型：1 技術宅、2 金融圈、3 氣象通、5 生活通、6 藝文咖（編號是存檔用的，不能動）。 */
    int mode = 3;
    /** 主畫面下方要不要資訊列；要不要每隔幾秒自動換下一個類型。 */
    boolean bar = true, barAuto = true;
    /** 地震資訊：0 關、1 設定的縣市有感才顯示、2 全臺有感就顯示。 */
    int quake = 2;
    static final String[] QUAKES = {"關", "本地有感", "全臺有感"};
    static final String[] MODES = {"", "技術宅", "金融圈", "氣象通", "", "生活通", "藝文咖"};
    /** 資訊列的類型，照預設順序。 */
    static final int[] THEMES = {3, 5, 2, 6, 1};
    /** 說明文字用的固定順序（照編號）。 */
    static final int[] THEMES_HINT = {1, 2, 3, 5, 6};
    /** 全部類型的順序（關掉的也留在原位）；barOff 的第 m 個位元＝類型 m 關掉了。 */
    int[] barOrder = THEMES.clone();
    int barOff;
    /** 有開的類型，照順序。 */
    int[] carList = THEMES.clone();

    void barSync() {
        int n = 0;
        int[] t = new int[barOrder.length];
        for (int m : barOrder) if ((barOff >> m & 1) == 0) t[n++] = m;
        carList = java.util.Arrays.copyOf(t, n);
    }

    /** 往左（-1）／往右（+1）的下一個有開的類型；now 不在清單裡就給第一個。沒有任何類型開著：0。 */
    int barNext(int now, int dir) {
        int n = carList.length;
        if (n == 0) return 0;
        for (int i = 0; i < n; i++) if (carList[i] == now) return carList[((i + dir) % n + n) % n];
        return carList[0];
    }

    private static int[] parseList(String v) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        for (String t : v.split(",")) {
            try {
                int m = Integer.parseInt(t.trim());
                boolean ok = false;
                for (int x : THEMES) ok |= x == m;
                if (ok && !out.contains(m)) out.add(m);
            } catch (Throwable ignored) {
            }
        }
        for (int x : THEMES) if (!out.contains(x)) out.add(x);
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    private String listText() {
        StringBuilder sb = new StringBuilder();
        for (int m : barOrder) sb.append(sb.length() > 0 ? "," : "").append(m);
        return sb.toString();
    }
    int carousel = 5;
    /** 訂閱哪幾家新聞（News.SRC 的第 i 個位元）。存檔記的是「跟預設不一樣的那幾家的名字」，來源增減或換順序都不會錯位。 */
    long newsMask = News.DEFAULT;
    boolean newsPic = true, newsMeta = true, newsS2t = true;       // 新聞頁：顯示配圖、顯示時間與作者、簡體轉繁體

    /** which＝true：預設關但使用者打開的；false：預設開但使用者關掉的。 */
    private String newsNames(boolean on) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < News.SRC.length; i++) {
            boolean def = (News.DEFAULT >> i & 1) != 0, now = (newsMask >> i & 1) != 0;
            if (def != now && now == on) sb.append(sb.length() > 0 ? "|" : "").append(News.SRC[i].name);
        }
        return sb.toString();
    }
    // 背景隨機：每次冷啟動從 pool 裡換一個
    boolean bgRandom;
    final Set<Integer> pool = new HashSet<>();
    // 畫面黑框：粗細、內側圓角（dp）
    int frameT, frameR;
    // 時光：-1＝實時；0～1439＝固定在這個時刻（分鐘）。timeSim 記住上次選的時刻
    int timeFixed = -1, timeSim = 17 * 60;
    // 上次停在常用列的哪一個 App：開啟時直接對焦它，不先對焦別處再跳過去（背景會跟著連動而抖）
    String lastDock = "";

    private SharedPreferences sp;

    Conf() {
        for (int g = 0; g < GROUPS; g++) glass[g] = glassDefaults(g);
    }

    void load(SharedPreferences sp) {
        this.sp = sp;
        for (int g = 0; g < GROUPS; g++) {
            for (int i = 0; i < G_COUNT; i++) {
                Def d = GLASS[i];
                glass[g][i] = Math.max(d.min, Math.min(d.max, sp.getFloat("g" + g + "_" + i, glass[g][i])));
            }
            // 以前染色是固定的藍紅綠紫：換成色盤上同一個顏色（之後只有「關」和「色盤選的顏色」）
            int old = Math.round(glass[g][G_TINT]);
            if (old > 0 && old < TINT_CUSTOM) {
                float[] hsv = new float[3];
                android.graphics.Color.colorToHSV(TINT_COLORS[old], hsv);
                glass[g][G_TINT_HUE] = hsv[0];
                glass[g][G_TINT_SAT] = hsv[1];
                glass[g][G_TINT] = TINT_CUSTOM;
            }
        }
        for (int s = 0; s < bgPar.length; s++) {
            for (int i = 0; i < bgPar[s].length; i++) {
                BgParams.Par p = BgParams.PARS[s][i];
                bgPar[s][i] = Math.max(p.min, Math.min(p.max, sp.getFloat("bg" + s + "_" + i, p.def)));
            }
        }
        bg = Math.max(0, Math.min(Backdrop.COUNT - 1, sp.getInt("bg", bg)));
        hue = sp.getFloat("hue", hue);
        sat = sp.getFloat("sat", sat);
        flow = sp.getFloat("flow", flow);
        follow = sp.getBoolean("follow", follow);
        newsBar = sp.getBoolean("newsBar", newsBar);
        newsSec = Math.max(2, Math.min(60, sp.getInt("newsSec", newsSec)));
        newsDyn = sp.getBoolean("newsDyn", true);
        newsMin = Math.max(1, Math.min(30, sp.getInt("newsMin", newsMin)));
        newsMax = Math.max(newsMin, Math.min(60, sp.getInt("newsMax", newsMax)));
        quality = sp.getInt("quality", 0);
        city = sp.getString("city", city);
        town = sp.getString("town", town);
        dockSet = sp.contains("dock");
        dock.clear();
        for (String s : sp.getString("dock", "").split(",")) if (!s.isEmpty()) dock.add(s);
        hidden.clear();
        for (String s : sp.getString("hidden", "").split(",")) if (!s.isEmpty()) hidden.add(s);
        srcHidden.clear();
        for (String s : sp.getString("srcHidden", "").split(",")) if (!s.isEmpty()) srcHidden.add(s);
        srcShown.clear();
        for (String s : sp.getString("srcShown", "").split(",")) if (!s.isEmpty()) srcShown.add(s);
        idle = sp.getInt("idle", idle);
        carousel = Math.max(2, Math.min(600, sp.getInt("carousel", carousel)));
        // 以前的「主畫面模式」和輪播清單不搬過來：新的鍵名，舊的留著不讀
        bar = sp.getBoolean("barOn", true);
        barAuto = sp.getBoolean("barAuto", barAuto);
        String cl = sp.getString("barOrder", null);
        if (cl != null) barOrder = parseList(cl);
        barOff = sp.getInt("barOff", 0);
        barSync();
        mode = barNext(sp.getInt("barCur", 3), 0);
        newsMask = News.DEFAULT;
        String off = "|" + sp.getString("newsOff", "") + "|", on = "|" + sp.getString("newsOn", "") + "|";
        for (int i = 0; i < News.SRC.length; i++) {
            if (off.contains("|" + News.SRC[i].name + "|")) newsMask &= ~(1L << i);
            if (on.contains("|" + News.SRC[i].name + "|")) newsMask |= 1L << i;
        }
        newsPic = sp.getBoolean("newsPic", newsPic);
        newsMeta = sp.getBoolean("newsMeta", newsMeta);
        newsS2t = sp.getBoolean("newsS2t", newsS2t);
        dim = Math.max(0, Math.min(3, sp.getInt("dim", dim)));
        drift = sp.getBoolean("drift", drift);
        minClean = sp.getBoolean("minClean", minClean);
        grain = Math.max(0, Math.min(3, sp.getInt("grain", 0)));
        bgBlur = Math.max(0, Math.min(BLUR_SIGMA.length - 1, sp.getInt("bgBlur", 0)));
        frameF = sp.getInt("frameF", 0);
        clockOn = sp.getBoolean("clockOn", false);
        clockCorner = Math.max(0, Math.min(3, sp.getInt("clockCorner", 2)));
        clockSize = sp.getInt("clockSize", 22);
        clockX = sp.getInt("clockX", 40);
        clockY = sp.getInt("clockY", 28);
        clockBg = sp.getInt("clockBg", 0);
        quake = Math.max(0, Math.min(2, sp.getInt("quake", 2)));
        frameT = sp.getInt("frameT", 0);
        frameR = sp.getInt("frameR", 0);
        timeFixed = sp.getInt("timeFixed", -1);
        timeSim = sp.getInt("timeSim", timeSim);
        lastDock = sp.getString("lastDock", "");
        bgRandom = sp.getBoolean("bgRandom", false);
        pool.clear();
        String ps = sp.getString("pool", null);
        if (ps == null) {
            for (int i = 0; i < Backdrop.COUNT; i++) if (i != Backdrop.WALL && i != Backdrop.BLACK) pool.add(i);
        } else {
            for (String s : ps.split(",")) {
                try {
                    int i = Integer.parseInt(s);
                    if (i >= 0 && i < Backdrop.COUNT) pool.add(i);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (bgRandom) rollBg();
    }

    /** 隨機：從勾選的樣式裡抽一個，不和上次的重複。 */
    void rollBg() {
        List<Integer> c = new ArrayList<>();
        for (int i : pool) if (i != bg) c.add(i);
        if (c.isEmpty()) c.addAll(pool);
        if (!c.isEmpty()) bg = c.get((int) (Math.random() * c.size()));
    }

    void save() {
        if (sp == null) return;
        SharedPreferences.Editor e = sp.edit();
        for (int g = 0; g < GROUPS; g++) for (int i = 0; i < G_COUNT; i++) e.putFloat("g" + g + "_" + i, glass[g][i]);
        for (int s = 0; s < bgPar.length; s++) for (int i = 0; i < bgPar[s].length; i++) e.putFloat("bg" + s + "_" + i, bgPar[s][i]);
        e.putInt("bg", bg).putFloat("hue", hue).putFloat("sat", sat).putFloat("flow", flow).putBoolean("follow", follow)
                .putInt("quality", quality).putString("city", city).putString("town", town);
        e.putString("dock", join(dock)).putString("hidden", join(hidden)).putString("srcHidden", join(srcHidden)).putString("srcShown", join(srcShown));
        e.putBoolean("minClean", minClean).putInt("grain", grain).putInt("bgBlur", bgBlur).putInt("frameF", frameF);
        e.putBoolean("clockOn", clockOn).putInt("clockCorner", clockCorner).putInt("clockSize", clockSize)
                .putInt("clockX", clockX).putInt("clockY", clockY).putInt("clockBg", clockBg);
        e.putInt("idle", idle).putInt("dim", dim).putBoolean("drift", drift).putInt("barCur", mode).putBoolean("barOn", bar).putBoolean("barAuto", barAuto).putInt("barOff", barOff).putInt("carousel", carousel).putString("barOrder", listText()).putString("newsOff", newsNames(false)).putString("newsOn", newsNames(true)).putBoolean("newsPic", newsPic).putBoolean("newsMeta", newsMeta).putBoolean("newsS2t", newsS2t).putBoolean("newsBar", newsBar).putInt("newsSec", newsSec).putBoolean("newsDyn", newsDyn).putInt("newsMin", newsMin).putInt("newsMax", newsMax).putInt("quake", quake).putBoolean("geek", mode == 1).putInt("frameT", frameT).putInt("frameR", frameR)
                .putInt("timeFixed", timeFixed).putInt("timeSim", timeSim).putString("lastDock", lastDock).putBoolean("bgRandom", bgRandom);
        StringBuilder pb = new StringBuilder();
        for (int i : pool) pb.append(pb.length() > 0 ? "," : "").append(i);
        e.putString("pool", pb.toString());
        e.apply();
        dockSet = true;
    }

    private static String join(Iterable<String> it) {
        StringBuilder sb = new StringBuilder();
        for (String s : it) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }
}
