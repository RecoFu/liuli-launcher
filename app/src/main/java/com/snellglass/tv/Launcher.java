package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Launcher 的介面：主畫面（時鐘、天氣、圓形按鈕、常用列）、所有 App 抽屜、右側設定面板。
 * 全部在 GL 執行緒：按鍵由 Activity 轉過來，每格先 update（動畫與排版）再 draw（由下往上畫玻璃與貼圖）。
 * 排版單位是 dp，畫面固定當成 960×540dp（1080p 時 1dp＝2 像素）。文字與圖示用 Canvas 畫成貼圖，內容有變才重畫。
 */
final class Launcher {
    static final float DW = 960f, DH = 540f;
    private static final int TOP = 0, DOCK = 1, DRAWER = 2, SRC = 3, BAR = 4;
    private static final int MAX_SRC = 6;
    // 主畫面
    private static final float TILE_W = 150f, TILE_H = 84f, DOCK_X = 48f, DOCK_Y = 304f, DOCK_PITCH = 172f,
            SRC_Y = 241f;          // 日期（到 170）、新聞輪播（191–221）、訊號源（241–281）、常用列（304）之間各留 20dp 左右
    // 抽屜
    private static final float DR_TOP = 100f, DR_X = 20f, DR_W = 920f, DR_H = 440f, CELL_W = 124f, CELL_H = 70f,
            GRID_X = 53f, GRID_Y = DR_TOP + 64f, PITCH_X = 146f, PITCH_Y = 114f;
    private static final int COLS = 6, VIS_ROWS = 3;
    // 設定面板
    static final float PW = 340f, PH = 500f, PX = DW - 20f - PW, PY = 20f, ROW_H = 52f, LIST_TOP = 86f;
    static final int VIS = 7;

    // ---------------------------------------------------------------- 小工具

    /** 彈簧（阻尼比 [zeta]）：位置 x 追著 to 跑。 */
    static final class Spring {
        float x, v, to, k, c;

        Spring(float k, float zeta) {
            set(k, zeta);
        }

        void set(float k, float zeta) {
            this.k = k;
            c = 2f * zeta * (float) Math.sqrt(k);
        }

        void snap(float p) {
            x = to = p;
            v = 0f;
        }

        void step(float dt) {
            int n = dt > 0.012f ? 3 : 1;
            float h = dt / n;
            for (int i = 0; i < n; i++) {
                v += (k * (to - x) - c * v) * h;
                x += v * h;
            }
        }
    }

    /** 一段文字的貼圖。[face]：0 一般、1 粗、2 細、3 極細。 */
    static final class Txt {
        String s = "";
        final float size;
        final int face;
        float maxW;            // dp；大於 0 時太長就截斷加「…」
        boolean shadow = true;
        GlassRenderer.Tex tex;
        float w, h, pad;
        boolean dirty = true;

        Txt(float size, int face) {
            this.size = size;
            this.face = face;
        }

        Txt(float size, int face, String s) {
            this(size, face);
            this.s = s;
        }

        void set(String t) {
            if (t == null) t = "";
            if (!t.equals(s)) {
                s = t;
                dirty = true;
            }
        }
    }

    /** 可以取得焦點的東西：位置（dp）、焦點縮放的彈簧、移動方向上的彈跳。 */
    static final class Item {
        float x, y, w, h, fs = 1.07f, fa;
        final Spring s = new Spring(420f, 0.52f), kx = new Spring(300f, 0.5f), ky = new Spring(300f, 0.5f);

        Item() {
            s.snap(1f);
        }

        void step(float dt, boolean focused) {
            s.to = focused ? fs : 1f;
            if (focused) s.set(420f, 0.52f);
            else s.set(650f, 1f);
            s.step(dt);
            kx.step(dt);
            ky.step(dt);
            fa += ((focused ? 1f : 0f) - fa) * (1f - (float) Math.exp(-dt / 0.09f));
        }

        float cx() {
            return x + w * 0.5f + kx.x;
        }

        float cy() {
            return y + h * 0.5f + ky.x;
        }

        void kick(int dx, int dy, float amount) {
            kx.set(300f, 0.5f);
            kx.v += dx * amount;
            ky.v += dy * amount;
        }
    }

    interface Val {
        String get();
    }

    interface Adj {
        void adjust(int dir, int repeat);
    }

    interface Frac {
        float get();
    }

    interface Bool {
        boolean get();
    }

    interface Fill {
        void fill(Page p);
    }

    /** 自己畫內容的頁（月曆）：座標 dp × u。 */
    interface Painter {
        void paint(Canvas c, Launcher ui);
    }

    static final class Row {
        String label, sub;
        Val val;
        Adj adj;
        Runnable ok;
        Frac frac;
        Bool on;
        boolean nav;
    }

    /** 設定面板的一頁。[fill] 重新產生每一列（數值變了、可見的項目可能跟著變）。 */
    interface Pick {
        boolean at(float x, float y);
    }

    static final class Page {
        String title, sub;
        final ArrayList<Row> rows = new ArrayList<>();
        int sel, top;
        Fill fill;
        Runnable onBack, onMove;
        Adj grab;                         // 有一列正在移動：上下左右都交給它（dx, dy），確定或返回結束
        Painter painter;
        Adj dir;                          // 沒有列的頁：方向鍵交給它
        Pick pick;                        // 沒有列的頁：指標直接點／拖的位置（面板內 dp）；回傳 true＝吃掉了
        float head;                       // 標題下面留給 painter 的高度（dp）：清單往下移、能顯示的列數跟著變少
        boolean previewDrawer, live, bright;   // bright：這一頁在挑背景，後面不壓暗（預覽要跟平常一樣）      // live：每秒重新整理一次（系統資訊）

        Page(String title, String sub, Fill fill) {
            this.title = title;
            this.sub = sub;
            this.fill = fill;
        }

        Row add(String label, String sub) {
            Row r = new Row();
            r.label = label;
            r.sub = sub;
            rows.add(r);
            return r;
        }

        Row nav(String label, String sub, Runnable go) {
            Row r = add(label, sub);
            r.nav = true;
            r.ok = go;
            return r;
        }
    }

    // ---------------------------------------------------------------- 狀態

    final MainActivity act;
    final GlassRenderer r;
    final Conf conf;
    final Pages pages;
    int W, H;
    /** 介面區域外面多出來的邊（像素）：畫面比 16:9 寬時左右各 [mx]，比 16:9 高時上下各 [my]。整個畫面＝(-mx, -my)～(W+mx, H+my)。 */
    int mx, my;
    float u = 2f;
    final ArrayList<GlassRenderer.Glass> glasses = new ArrayList<>();

    // 給背景的連動：焦點位置（0～1）、顏色、脈動
    float bgHue = 228f, bgSat = 0.5f, bgX = 0.5f, bgY = 0.5f;
    float tHue = 228f, tSat = 0.5f;
    private float tX = 0.5f, tY = 0.5f, bgVx, bgVy;
    private boolean pulse;

    final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    final Typeface[] faces = {Typeface.create("sans-serif", Typeface.NORMAL), Typeface.create("sans-serif", Typeface.BOLD),
            Typeface.create("sans-serif-light", Typeface.NORMAL), Typeface.create("sans-serif-thin", Typeface.NORMAL)};

    // App
    List<Apps.App> apps = new ArrayList<>();
    final ArrayList<Apps.App> dock = new ArrayList<>(), grid = new ArrayList<>();
    private final HashMap<String, Apps.App> byPkg = new HashMap<>();
    private final ArrayList<Item> dockItems = new ArrayList<>(), gridItems = new ArrayList<>();

    // 焦點
    private int zone = DOCK, topSel, dockSel, gridSel, gridRow;
    private final Item clockI = new Item(), weatherI = new Item(), netI = new Item(), gearI = new Item(), rocketI = new Item(), tickI = new Item();
    private final Item[] topItems = {clockI, weatherI, netI, gearI, rocketI, tickI};

    /** 上排可以對焦的有幾個：時鐘、天氣、網路、設定、火箭（每個模式都有）。 */
    private int nTop() {
        return 6;
    }

    // 資訊列（技術宅／金融圈／氣象通）：換模式時舊的往下淡出，新的那一張畫好了才淡入
    private int barTexMode, carIdx, barN = 5;
    private final float[] barX = new float[Geek.MAXC], barW = new float[Geek.MAXC];
    private boolean barMaskDirty;
    final Arts arts = new Arts();
    final Life life = new Life();
    private float barA, carT;

    /** 資訊列現在該顯示哪個類型（0＝不顯示）。 */
    private int barMode() {
        return conf.bar && conf.carList.length > 0 ? conf.barNext(conf.mode, 0) : 0;
    }

    // 焦點在資訊列上時兩側外面的箭頭（圓形玻璃）；卡片本身不動
    private static final float ARROW = 26f;
    private final Item barL = new Item(), barR = new Item();
    private final GlassRenderer.Glass barLG = new GlassRenderer.Glass(Conf.BUTTON, 5000), barRG = new GlassRenderer.Glass(Conf.BUTTON, 5000);
    private GlassRenderer.Tex chevL, chevR;
    /** 這次換類型是手動往哪邊按的（-1 左、1 右）；0＝自動輪播。 */
    private int barDir;

    /** 整行換成上一個／下一個類型。 */
    private void barTurn(int dir) {
        int to = conf.barNext(barMode(), dir);
        (dir < 0 ? barL : barR).kick(dir, 0, 220f);
        if (to == 0 || to == conf.mode) return;
        conf.mode = to;
        barDir = dir;
        carT = 0f;
        conf.save();
    }

    // 技術宅模式
    private Geek geek;
    private GlassRenderer.Tex geekTex, rocketTex, resTex, newsTex;
    News news;
    // 主畫面的新聞輪播（時鐘和訊號源之間的一行）：各家輪流出一則，淡出、換字、淡入
    private final GlassRenderer.Glass tickG = new GlassRenderer.Glass(Conf.BUTTON, 5000);
    private final Txt tickSrc = new Txt(12f, 0), tickTitle = new Txt(15f, 0);
    private News.Item tickCur;
    private int tickN;
    private float tickT, tickA;
    /** 這一則正在進場：從上面落下來淡入（有「更新了」的感覺）；淡出時留在原位。 */
    private boolean tickIn;
    private static final float TICK_FADE = 0.22f, TICK_BTN = 30f;       // 淡出淡入各多久；左邊那顆新聞圖示鈕的直徑
    private int newsSeq = -1, artsSeq = -1;
    private final GlassRenderer.Glass rocketG = new GlassRenderer.Glass(Conf.BUTTON, 5000);
    /** 清理結果卡底下的毛玻璃：跟側邊面板同一組（同樣的霧度和壓暗）。 */
    private final GlassRenderer.Glass resG = new GlassRenderer.Glass(Conf.SIDE, 12000);
    private int geekSeq = -1;
    private float geekHold, resT;
    private boolean geekWas, cleaning;
    private volatile Bitmap resBmp;

    /** 火箭：結束背景程式，中央顯示 3 秒結果（記憶體環形圖）。 */
    private void rocket() {
        if (cleaning) return;
        cleaning = true;
        new Thread(() -> {
            long[] m0 = act.memory();
            act.clean();
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
            }
            long[] m1 = act.memory();
            resBmp = Geek.result(faces, u, m0[0], Math.max(m0[0], m1[0]), m1[1]);
            cleaning = false;
        }, "rocket").start();
    }

    /** 除錯：只顯示結果卡（假數字），不真的清背景程式。 */
    void dbgResult() {
        resBmp = Geek.result(faces, u, 620, 1180, 2048);
    }

    private boolean okDown, longFired;

    // 兩張不是 App 的磚：常用列空的時候的「加入常用」、抽屜最後一格的「顯示系統應用」
    private final Apps.App addApp = synth("+dock", "打開所有 App，長按 App 可加入常用"), sysToggle = synth("+sys", "顯示系統應用");
    /** 按了「顯示系統應用」才載入的系統 App（null＝沒展開）；只在抽屜開著的這一次有效。 */
    private ArrayList<Apps.App> sysApps;
    private boolean sysLoading;
    private GlassRenderer.Tex tileMask, plusTex, minusTex, dotsTex, addTex;

    private static Apps.App synth(String pkg, String label) {
        Apps.App a = new Apps.App();
        a.pkg = pkg;
        a.label = label;
        a.tv = true;
        a.name = new Txt(13f, 0, label);
        return a;
    }

    private void toggleSystem() {
        if (sysLoading) return;
        if (sysApps != null) {
            collapseSystem();
            return;
        }
        sysLoading = true;
        sysToggle.name.set("載入中…");
        java.util.HashSet<String> have = new java.util.HashSet<>();
        for (Apps.App a : apps) have.add(a.pkg);
        act.loadSystem(have);
    }

    /** 系統 App 載好了（背景執行緒載的，這裡回到繪圖執行緒）。 */
    void setSystem(List<Apps.App> list) {
        sysLoading = false;
        if (!drawerOpen) {
            sysToggle.name.set("顯示系統應用");
            return;
        }
        if (list.isEmpty()) act.toast("沒有其他系統應用");
        sysApps = new ArrayList<>(list);
        for (Apps.App a : sysApps) {
            a.extra = true;
            a.name = new Txt(13f, 0, a.label);
            a.name.maxW = CELL_W + 14f;
        }
        sysToggle.name.set("隱藏系統應用");
        rebuildLists();
    }

    private void collapseSystem() {
        if (sysApps != null) {
            for (Apps.App a : sysApps) {
                r.free(a.tex);
                if (a.name != null) r.free(a.name.tex);
            }
        }
        sysApps = null;
        sysToggle.name.set("顯示系統應用");
        rebuildLists();
    }

    // 主畫面
    private final Txt time = new Txt(84f, 3), date = new Txt(17f, 0), temp = new Txt(48f, 2, "—°"), cond = new Txt(16f, 0),
            city = new Txt(13f, 0), appName = new Txt(16f, 0), hint = new Txt(13f, 0, "︾　所有 App");
    /** 12 小時制的「上午／下午」：接在大時間的右邊（不放到日期那一行）。 */
    private final Txt ampm = new Txt(22f, 0);
    private final Txt sTime = new Txt(40f, 2), sDate = new Txt(15f, 0), sWeather = new Txt(15f, 0);
    private final Txt drTitle = new Txt(20f, 1, "所有 App"), drCount = new Txt(13f, 0), drHint = new Txt(12f, 0, "長按確定鍵：更多選項　　返回：收合");
    private final Txt fpsTxt = new Txt(10f, 0), lunarTxt = new Txt(13f, 0);
    Almanac alm = new Almanac();
    // 簡潔模式：介面收起來只剩時間與天氣；一個看不見的點像待機標誌慢慢彈來彈去，背景跟著它流動、撞到邊緣換色
    private static final float FULL_DIM = 0.55f, SIDE_DIM = 0.50f;      // 全頁（農民曆、天氣）與設定面板的玻璃壓暗：字優先
    private static final float[] SCRIM ={0f, 0.25f, 0.45f, 0.65f};
    private boolean minimal, bounced;
    private float minT, idleT, driftT, bpx, bpy, bvx, bvy, revealT = -1f;
    private int swallow;
    private float liveT, introT, dimK = 1f, panelDim = 1f, brightK;
    private GlassRenderer.Tex discTex;
    private long minute = -1;
    final Quake quake = new Quake();
    private boolean quakeUp;
    private String clockStr = "";
    private final Txt qClock = new Txt(26f, 2);
    private final Spring dockScroll = new Spring(260f, 1f), gridScroll = new Spring(260f, 1f);
    private final GlassRenderer.Glass clockG = new GlassRenderer.Glass(Conf.BUTTON, 9000), weatherG = new GlassRenderer.Glass(Conf.BUTTON, 9000),
            netG = new GlassRenderer.Glass(Conf.BUTTON, 5000), gearG = new GlassRenderer.Glass(Conf.BUTTON, 5000),
            drawerG = new GlassRenderer.Glass(Conf.DRAWER, 40000), panelG = new GlassRenderer.Glass(Conf.SIDE, 24000);
    private GlassRenderer.Tex ringTex, hlTex, gearTex, wifiTex;
    private int bakedEpoch = -1;

    // 抽屜、面板
    private boolean drawerOpen;
    private final Spring drawerS = new Spring(200f, 0.66f), panelS = new Spring(200f, 0.66f), hlY = new Spring(380f, 0.62f);
    final ArrayList<Page> stack = new ArrayList<>();
    private Page shown;
    private boolean panelDirty = true;
    private float contentA = 1f;
    private Bitmap panelBmp;
    private Canvas panelCanvas;
    private GlassRenderer.Tex panelTex;
    private final RectF rf = new RectF();

    Launcher(MainActivity act, GlassRenderer r, Conf conf) {
        this.act = act;
        this.r = r;
        this.conf = conf;
        pages = new Pages(this);
        glasses.add(clockG);
        glasses.add(weatherG);
        glasses.add(netG);
        glasses.add(gearG);
        glasses.add(rocketG);
        glasses.add(tickG);
        glasses.add(barLG);
        glasses.add(barRG);
        news = new News(act);
        glasses.add(drawerG);
        glasses.add(panelG);
        glasses.add(fullG);
        glasses.add(resG);
        for (int i = 0; i < MAX_SRC; i++) {
            srcG[i] = new GlassRenderer.Glass(Conf.BUTTON, 5000);
            glasses.add(srcG[i]);
            srcItems.add(new Item());
            srcName.add(new Txt(14f, 0));
            srcTag.add(new Txt(11.5f, 0));
        }
        clockI.fs = weatherI.fs = 1.02f;
        tickI.fs = 1.12f;
        netI.fs = gearI.fs = 1.12f;
        hint.shadow = true;
        appName.maxW = 300f;
        bgHue = tHue = conf.hue;
        bgSat = tSat = conf.sat;
    }

    void resize(int w, int h) {
        W = w;
        H = h;
        mx = r.OX;
        my = r.OY;
        frameKey = -1;
        float nu = W / DW;
        if (nu != u) {
            u = nu;
            bakedEpoch = -1;
            panelDirty = true;
            for (Txt t : new Txt[]{time, ampm, backTxt, date, temp, cond, city, appName, hint, sTime, sDate, sWeather, drTitle, drCount, drHint, fpsTxt, lunarTxt, tagTxt, qClock, hintTxt, srcLabel}) t.dirty = true;
            for (Apps.App a : apps) if (a.name != null) a.name.dirty = true;
            for (Txt t : srcName) t.dirty = true;
            for (Txt t : srcTag) t.dirty = true;
            wxDirty = true;
            if (full != null) full.all();
        }
    }

    boolean takePulse() {
        boolean p = pulse;
        pulse = false;
        return p;
    }

    boolean takeBounce() {
        boolean b = bounced;
        bounced = false;
        return b;
    }

    void enterMinimal() {
        if (minimal || !stack.isEmpty() || drawerOpen) return;
        minimal = true;
        bpx = bgX;
        bpy = bgY;
        bvx = Math.random() < 0.5 ? -0.045f : 0.045f;
        bvy = Math.random() < 0.5 ? -0.034f : 0.034f;
        if (conf.minClean && !noClean) rocket();      // 自動清理記憶體：跟火箭一樣，中央顯示 3 秒結果
        noClean = false;
    }

    /** 除錯入口用：這次進簡潔模式不要真的清背景程式。 */
    boolean noClean;
    // 微光同時請系統調低這個視窗的螢幕亮度（電視不支援就只剩畫面壓暗）
    private static final float[] DIM_BRIGHT = {-1f, 0.7f, 0.45f, 0.25f};
    private float brightSet = -1f;

    // ---------------------------------------------------------------- 資料

    /** App 清單載好了（或有 App 安裝、移除）。 */
    void setApps(List<Apps.App> list) {
        for (Apps.App a : apps) {
            r.free(a.tex);
            if (a.name != null) r.free(a.name.tex);
        }
        apps = list;
        sysApps = null;
        sysToggle.name.set("顯示系統應用");
        byPkg.clear();
        for (Apps.App a : apps) {
            byPkg.put(a.pkg, a);
            a.name = new Txt(13f, 0, a.label);
            a.name.maxW = CELL_W + 14f;
        }
        if (!conf.dockSet) {
            conf.dock.clear();
            Apps.defaultDock(apps, conf.dock);
            conf.save();
        }
        rebuildLists();
    }

    /** 依設定（常用列的順序、隱藏的 App）重排兩個清單。 */
    void rebuildLists() {
        Apps.App cur = focusedApp();
        dock.clear();
        for (String p : conf.dock) {
            Apps.App a = byPkg.get(p);
            if (a != null && !conf.hidden.contains(p)) dock.add(a);
        }
        // 常用列一個都沒有：放一張「加入常用」的磚（這一列一定要有東西能對焦，否則下鍵打不開所有 App）
        if (dbgEmptyDock) dock.clear();
        if (dock.isEmpty() && !apps.isEmpty()) dock.add(addApp);
        grid.clear();
        for (Apps.App a : apps) if (!conf.hidden.contains(a.pkg)) grid.add(a);
        final int normal = grid.size();
        if (sysApps != null) grid.addAll(sysApps);
        if (!apps.isEmpty()) grid.add(sysToggle);
        while (dockItems.size() < dock.size()) dockItems.add(new Item());
        while (gridItems.size() < grid.size()) {
            Item it = new Item();
            gridItems.add(it);
        }
        if (revealT < 0f && !apps.isEmpty()) revealT = 0f;
        if (!restored && !dock.isEmpty()) {      // 第一次拿到清單：回到上次停留的常用 App（重開機也記得）
            restored = true;
            for (int i = 0; i < dock.size(); i++) if (dock.get(i).pkg.equals(conf.lastDock)) dockSel = i;
        }
        dockSel = Math.max(0, Math.min(dock.size() - 1, zone == DOCK && cur != null && dock.contains(cur) ? dock.indexOf(cur) : dockSel));
        gridSel = Math.max(0, Math.min(grid.size() - 1, zone == DRAWER && cur != null && grid.contains(cur) ? grid.indexOf(cur) : gridSel));
        if (zone == DOCK && dock.isEmpty()) zone = TOP;
        drCount.set(normal + " 個" + (sysApps != null && !sysApps.isEmpty() ? "＋系統 " + sysApps.size() + " 個" : ""));
        focusChanged(0, 0);
    }

    Weather.Now now;
    boolean online = true;

    // 全版面的頁（天氣、月曆）：蓋一整片霧玻璃，內容畫成一張貼圖
    Screens.Full full;
    final Screens.WeatherScreen wxScreen = new Screens.WeatherScreen();
    final Screens.CalendarScreen calScreen = new Screens.CalendarScreen();
    final Screens.NewsScreen newsScreen = new Screens.NewsScreen();
    final Screens.ArtsScreen artsScreen = new Screens.ArtsScreen();
    final Screens.PanelScreen panelScreen = new Screens.PanelScreen();
    private float panelT;

    Geek geek() {
        return geek;
    }
    private final Spring fullS = new Spring(300f, 1f);
    private final GlassRenderer.Glass fullG = new GlassRenderer.Glass(Conf.DRAWER, 40000);
    private final Screens.Host host = new Screens.Host();
    private GlassRenderer.Tex wxTex;
    private boolean wxDirty;
    private final Txt tagTxt = new Txt(13f, 0), hintTxt = new Txt(12.5f, 0), srcLabel = new Txt(12.5f, 0, "訊號源");
    private boolean hintStrong;

    // 訊號源：主畫面常用列上面的一排玻璃膠囊
    List<String[]> sources = new ArrayList<>();
    /** 這台電視全部的訊號源（含使用者選擇不顯示的）。 */
    List<String[]> allSources = new ArrayList<>();
    private final GlassRenderer.Tex[] srcIcon = new GlassRenderer.Tex[MAX_SRC];
    private final String[] srcIconKind = new String[MAX_SRC];
    private final ArrayList<Item> srcItems = new ArrayList<>();
    private final ArrayList<Txt> srcName = new ArrayList<>(), srcTag = new ArrayList<>();
    private final GlassRenderer.Glass[] srcG = new GlassRenderer.Glass[MAX_SRC];
    private int srcSel;
    private boolean warmed, restored;
    private final GlassRenderer.Tex[] pillTex = new GlassRenderer.Tex[MAX_SRC];
    private final float[] pillW = new float[MAX_SRC];
    private float ptrX = -1f, ptrY, ptrHold;

    /**
     * 離開前景（繪圖執行緒、GL 環境還在）：放掉回來第一眼用不到的東西——全版面頁的大圖、設定面板的圖、
     * 換背景用的舊畫面與背景模糊的小圖。主畫面本身、App 圖卡、背景的狀態都留著，回來要快。
     */
    void trim() {
        host.trim(r);
        if (stack.isEmpty() && panelBmp != null) {
            panelBmp.recycle();
            panelBmp = null;
            panelCanvas = null;
            r.free(panelTex);
            panelTex = null;
        }
        r.trim();
    }

    /** 回到前景：閒置從頭計時（否則看完影片回來馬上進簡潔模式）。 */
    void resumed() {
        idleT = 0f;
        ptrX = -1f;
    }

    void setSources(List<String[]> list) {
        if (!warmed) {                 // 開機後順手把這個月的農民曆在背景算好，第一次開月曆就不用等
            warmed = true;
            calScreen.warm();
        }
        allSources = list;
        ArrayList<String[]> shown = new ArrayList<>();
        for (String[] s : list) if (sourceVisible(s) && shown.size() < MAX_SRC) shown.add(s);
        sources = shown;
        for (int i = 0; i < sources.size(); i++) {
            String[] s = sources.get(i);
            srcName.get(i).set(s[1]);
            // 名稱裡已經有種類（HDMI 1）就不再補一次
            boolean has = s[1].replace(" ", "").toLowerCase(Locale.ROOT).contains(s[2].toLowerCase(Locale.ROOT));
            srcTag.get(i).set(has ? "" : s[2]);
        }
        srcSel = Math.max(0, Math.min(sources.size() - 1, srcSel));
        if (zone == SRC && sources.isEmpty()) zone = dock.isEmpty() ? TOP : DOCK;
    }

    /** 這個訊號源要不要顯示在主畫面：系統設定裡隱藏的預設不顯示，其餘預設顯示；使用者選過的照使用者的。 */
    boolean sourceVisible(String[] s) {
        if (conf.srcHidden.contains(s[0])) return false;
        return !(s.length > 7 && "1".equals(s[7])) || conf.srcShown.contains(s[0]);
    }

    void flipSource(String[] s) {
        if (sourceVisible(s)) {
            conf.srcShown.remove(s[0]);
            conf.srcHidden.add(s[0]);
        } else {
            conf.srcHidden.remove(s[0]);
            conf.srcShown.add(s[0]);
        }
        conf.save();
        applySources();
    }

    /** 使用者改了要顯示哪些訊號源。 */
    void applySources() {
        setSources(allSources);
    }

    /** 訊號源種類的小圖示（18dp，白色線條）。 */
    private Bitmap sourceIcon(String kind) {
        int n = Math.round(18f * u);
        float k = n / 18f;
        Bitmap bm = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        c.scale(k, k);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
        f.setColor(0xFFFFFFFF);
        android.graphics.Path ph = new android.graphics.Path();
        if ("hdmi".equals(kind)) {                    // HDMI 接頭：上寬下窄、下面兩個角削掉
            ph.moveTo(2f, 5.5f); ph.lineTo(16f, 5.5f); ph.lineTo(16f, 9.5f); ph.lineTo(13f, 12.5f); ph.lineTo(5f, 12.5f); ph.lineTo(2f, 9.5f); ph.close();
            c.drawPath(ph, p);
            c.drawLine(5.5f, 8.5f, 12.5f, 8.5f, p);
        } else if ("tv".equals(kind)) {               // 電視機和天線
            c.drawRoundRect(new RectF(2f, 6.5f, 16f, 15.5f), 2f, 2f, p);
            c.drawLine(6f, 2.5f, 9f, 6.5f, p);
            c.drawLine(12f, 2.5f, 9f, 6.5f, p);
        } else if ("av".equals(kind) || "svideo".equals(kind)) {      // 梅花端子：一個圓孔
            c.drawCircle(9f, 9f, 6f, p);
            c.drawCircle(9f, 9f, 2f, f);
        } else if ("comp".equals(kind)) {             // 色差：三個端子
            c.drawCircle(3.8f, 9f, 2.3f, p);
            c.drawCircle(9f, 9f, 2.3f, p);
            c.drawCircle(14.2f, 9f, 2.3f, p);
        } else if ("vga".equals(kind) || "dvi".equals(kind) || "scart".equals(kind)) {      // D 型接頭和針腳
            ph.moveTo(1.5f, 5f); ph.lineTo(16.5f, 5f); ph.lineTo(14.5f, 13f); ph.lineTo(3.5f, 13f); ph.close();
            c.drawPath(ph, p);
            c.drawCircle(6f, 9f, 0.9f, f);
            c.drawCircle(9f, 9f, 0.9f, f);
            c.drawCircle(12f, 9f, 0.9f, f);
        } else if ("dp".equals(kind)) {               // DisplayPort：缺一個角
            ph.moveTo(2f, 5.5f); ph.lineTo(16f, 5.5f); ph.lineTo(16f, 12.5f); ph.lineTo(5f, 12.5f); ph.lineTo(2f, 9.5f); ph.close();
            c.drawPath(ph, p);
        } else if ("usb".equals(kind)) {              // 多媒體：播放
            c.drawRoundRect(new RectF(2f, 4f, 16f, 14f), 2.5f, 2.5f, p);
            ph.moveTo(7.5f, 6.5f); ph.lineTo(11.5f, 9f); ph.lineTo(7.5f, 11.5f); ph.close();
            c.drawPath(ph, f);
        } else {                                      // 其他：往螢幕裡送的箭頭
            c.drawRoundRect(new RectF(6f, 3.5f, 16f, 14.5f), 2f, 2f, p);
            c.drawLine(1.5f, 9f, 10.5f, 9f, p);
            c.drawLine(7.5f, 6f, 10.5f, 9f, p);
            c.drawLine(7.5f, 12f, 10.5f, 9f, p);
        }
        return bm;
    }

    void openFull(Screens.Full f) {
        closePanel();
        if (drawerOpen) closeDrawer();
        full = f;
        f.open(this);
        fullS.to = 1f;
    }

    void closeFull() {
        fullS.to = 0f;
    }

    void setWeather(Weather.Now n) {
        now = n;
        wxDirty = true;
        String[] h = n.tomorrow();
        hintTxt.set(h == null ? "" : h[0]);
        hintStrong = h != null && "1".equals(h[1]);
        if (full == wxScreen) full.all();
        temp.set(n.temp + "°");
        cond.set(Weather.text(n.code) + "　" + n.hi + "° / " + n.lo + "°");
        city.set(n.city + "　降雨 " + n.rain + "%");
        sWeather.set(n.city + "　" + Weather.text(n.code) + " " + n.temp + "°");
    }

    Apps.App focusedApp() {
        if (zone == DOCK && dockSel < dock.size()) return dock.get(dockSel);
        if (zone == DRAWER && gridSel < grid.size()) return grid.get(gridSel);
        return null;
    }

    // ---------------------------------------------------------------- 按鍵

    void key(int code, boolean down, int repeat) {
        if (down) {
            idleT = 0f;
            dockFree = srcFree = ptrSeen = false;
            ptrHold = 24f;        // 按過遙控器：游標要移動 24dp 才能再搶回焦點（飛鼠的游標會微抖）
        }
        if (minimal) {            // 簡潔模式中：任何鍵只把介面拉回來，不移動焦點、不觸發任何東西
            if (down && repeat == 0) {
                minimal = false;
                swallow = code;
            }
            return;
        }
        if (swallow != 0) {
            if (code == swallow) {
                if (!down) swallow = 0;
                return;
            }
            swallow = 0;
        }
        if (full != null && fullS.to > 0.5f) {
            if (!down) return;
            if (code == KeyEvent.KEYCODE_BACK) {
                if (repeat == 0 && !full.back()) closeFull();
            } else if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (repeat == 0) full.ok();
            } else {
                int fx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
                int fy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
                // 撞牆只在第一下彈，長按不連續彈
                if ((fx != 0 || fy != 0) && !full.move(fx, fy) && repeat == 0) fullKick.v += (fx != 0 ? fx : fy) * 90f;
            }
            return;
        }
        if (moving) {             // 移動常用 App：左右鍵直接搬，其他任何鍵＝放好
            if (!down) return;
            int mdx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
            if (mdx != 0) moveDock(mdx);
            else if (repeat == 0) {
                moving = false;
                swallow = code;
            }
            return;
        }
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (ok) {
            if (down && repeat == 0) {
                okDown = true;
                longFired = false;
                Item it = focusItem();
                if (it != null) it.s.v -= 1.6f;
            } else if (down && !longFired && okDown && repeat >= 1) {
                longFired = true;
                longPress();
            } else if (!down) {
                if (okDown && !longFired) click();
                okDown = false;
            }
            return;
        }
        if (!down) return;
        if (code == KeyEvent.KEYCODE_MENU) {
            if (repeat == 0) {
                if (stack.isEmpty()) open(pages.root());
                else closePanel();
            }
            return;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (repeat == 0) back();
            return;
        }
        int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        if (dx == 0 && dy == 0) return;
        if (!stack.isEmpty()) panelMove(dx, dy, repeat);
        else if (zone == DRAWER) drawerMove(dx, dy);
        else homeMove(dx, dy);
    }

    // 指標手勢：按下先不觸發——放開時沒移動才算點一下，按住不動＝長按，移動超過門檻＝拖曳
    private boolean ptrDown, ptrDrag, ptrLong, ptrHit, ptrSeen, dockFree, srcFree;
    private final Spring srcScroll = new Spring(260f, 1f);
    private float srcEnd;
    private float downX, downY, downT, lastX, lastY, velX, velY, dragBase, dragAcc;
    private long lastNs;
    private int dragKind, dragBaseI;
    private boolean dragScrub, dragStep;
    private static final int DG_NONE = 0, DG_DOCK = 1, DG_GRID = 2, DG_PANEL = 3, DG_FULL = 4, DG_MOVE = 5, DG_SRC = 6;
    private final Txt backTxt = new Txt(14f, 0, "‹  返回");
    private GlassRenderer.Tex backTex;
    /** 全頁右上角的「返回」膠囊（跟頁面裡選取的那一列同一種半透明白底）：位置與大小（dp）。 */
    private static final float BK_W = 76f, BK_H = 28f, BK_X = 912f - BK_W, BK_Y = 40f;

    private static float rubber(float v, float lo, float hi) {
        return v < lo ? lo + (v - lo) * 0.35f : v > hi ? hi + (v - hi) * 0.35f : v;
    }

    private float dockMax() {
        return Math.max(0f, DOCK_X + (dock.size() - 1) * DOCK_PITCH + TILE_W - (DW - DOCK_X));
    }

    private float srcMax() {
        return Math.max(0f, srcEnd - (DW - DOCK_X));
    }

    private int gridMaxRow() {
        return Math.max(0, (grid.size() + COLS - 1) / COLS - VIS_ROWS);
    }

    /**
     * 指標（滑鼠、空中飛鼠、觸控）。[sx]/[sy]＝畫面上的位置 0～1；
     * [what]：0 移動（沒按著）、1 按下、2 滾輪往上、3 滾輪往下、4 按著移動、5 放開、6 取消。
     */
    void pointer(float sx, float sy, int what) {
        float x = (sx * r.W - r.OX) / u, y = (sy * r.H - r.OY) / u;
        ptrSeen = true;
        if (what == 0 || what == 2 || what == 3) {
            if (!ptrDown) point(x, y, what);
            return;
        }
        idleT = 0f;
        if (what == 1) {
            ptrDown = false;
            if (minimal) {            // 簡潔模式：碰一下只把介面拉回來
                minimal = false;
                return;
            }
            ptrDown = true;
            ptrDrag = ptrLong = false;
            downX = lastX = x;
            downY = lastY = y;
            downT = velX = velY = 0f;
            lastNs = System.nanoTime();
            dragKind = DG_NONE;
            ptrHold = 0f;
            if (full == null && !moving) {
                point(x, y, 0);       // 焦點先到手指底下
                Item it = ptrHit ? focusItem() : null;
                if (it != null) it.s.v -= 1.6f;
            }
            return;
        }
        if (!ptrDown) return;
        if (what == 4) {
            long ns = System.nanoTime();
            float dt = Math.max(0.001f, (ns - lastNs) * 1e-9f);
            velX += ((x - lastX) / dt - velX) * 0.5f;
            velY += ((y - lastY) / dt - velY) * 0.5f;
            lastX = x;
            lastY = y;
            lastNs = ns;
            if (!ptrDrag) {
                if (ptrLong || Math.hypot(x - downX, y - downY) < 12f) return;
                ptrDrag = true;
                startDrag(x - downX, y - downY);
            }
            drag(x, y);
            return;
        }
        ptrDown = false;
        if (ptrDrag) endDrag();
        else if (!ptrLong && what == 5) point(x, y, 1);
    }

    private void startDrag(float dx, float dy) {
        boolean horiz = Math.abs(dx) > Math.abs(dy);
        dragAcc = 0f;
        if (moving) {
            dragKind = DG_MOVE;
        } else if (full != null) {
            dragKind = DG_FULL;
            dragScrub = horiz && full.scrubs(downX, downY);
            dragStep = horiz && !dragScrub && full.hsteps(downX, downY);
        } else if (!stack.isEmpty()) {
            Page p = stack.get(stack.size() - 1);
            if (downX >= PX && downX <= PX + PW && downY >= PY && downY <= PY + PH) {
                dragKind = DG_PANEL;
                dragBaseI = p.top;
            }
        } else if (zone == DRAWER || drawerOpen) {
            if (downY >= DR_TOP) {
                dragKind = DG_GRID;
                dragBase = gridScroll.x;
            }
        } else if (horiz && downY > DOCK_Y - 24f && downY < DOCK_Y + TILE_H + 44f) {
            dragKind = DG_DOCK;
            dragBase = dockScroll.x;
            dockFree = true;
        } else if (horiz && !sources.isEmpty() && downY > SRC_Y - 18f && downY < SRC_Y + 58f) {
            dragKind = DG_SRC;
            dragBase = srcScroll.x;
            srcFree = true;
        } else if (!horiz) {          // 主畫面：往上滑＝所有 App，往下滑＝簡潔模式
            if (dy < 0f) openDrawer();
            else {
                enterMinimal();
                ptrHold = 24f;
            }
        }
    }

    private void drag(float x, float y) {
        float dx = x - downX, dy = y - downY;
        if (dragKind == DG_DOCK) {
            dockScroll.snap(rubber(dragBase - dx, 0f, dockMax()));
        } else if (dragKind == DG_SRC) {
            srcScroll.snap(rubber(dragBase - dx, 0f, srcMax()));
        } else if (dragKind == DG_GRID) {
            gridScroll.snap(rubber(dragBase - dy, 0f, gridMaxRow() * PITCH_Y));
        } else if (dragKind == DG_PANEL) {
            if (stack.isEmpty()) return;
            Page p = stack.get(stack.size() - 1);
            if (p.rows.isEmpty()) {
                if (p.pick != null) {
                    if (p.pick.at(x - PX, y - PY)) refresh();
                } else if (p.dir != null) {            // 文字頁：內容跟著手指走，每 48dp 一段
                    int n = (int) ((downY - y - dragAcc) / 48f);
                    if (n != 0) {
                        dragAcc += n * 48f;
                        for (int i = 0; i < Math.abs(n); i++) p.dir.adjust(n > 0 ? 12 : -12, 1);
                        refresh();
                    }
                }
                return;
            }
            int vis = vis(p), top = Math.max(0, Math.min(Math.max(0, p.rows.size() - vis), dragBaseI - Math.round(dy / ROW_H)));
            if (top != p.top) {
                p.top = top;
                p.sel = Math.max(top, Math.min(top + vis - 1, p.sel));
                showTop(false);
                hlY.snap(hlY.to);
                if (p.onMove != null) p.onMove.run();
            }
        } else if (dragKind == DG_FULL) {
            if (full == null) return;
            if (dragScrub) {                     // 天氣的時段那一排：手指到哪選到哪
                full.scrub(x);
                return;
            }
            if (dragStep) {                      // 天氣上半那一塊：內容跟著手指左右走，放開才換時段
                float s = dx - Math.signum(dx) * 12f;
                if (!full.canStep(s < 0f ? 1 : -1)) s *= 0.3f;
                host.slideDrag(s, true);
                return;
            }
            if (full.slides()) {                 // 農民曆換月、天氣換日：內容跟著手指上下走，放開才換
                float s = dy - Math.signum(dy) * 12f;
                if (!full.canSlide(s < 0f ? 1 : -1)) s *= 0.3f;       // 已經到頭：拖起來變重
                host.slideDrag(s, false);
                return;
            }
            boolean horiz = Math.abs(dx) > Math.abs(dy);
            float d = horiz ? dx : dy;
            int n = (int) ((-d - dragAcc) / 90f);
            if (n != 0) {
                dragAcc += n * 90f;
                full.swipe(horiz ? Integer.signum(n) : 0, horiz ? 0 : Integer.signum(n));
            }
        } else if (dragKind == DG_MOVE) {
            int n = (int) ((dx - dragAcc) / (DOCK_PITCH * 0.6f));
            if (n != 0) {
                dragAcc += n * DOCK_PITCH * 0.6f;
                moveDock(Integer.signum(n));
            }
        }
    }

    private void endDrag() {
        if (dragKind == DG_DOCK) {             // 放開：照速度再滑一小段
            dockScroll.to = Math.max(0f, Math.min(dockMax(), dockScroll.x - velX * 0.22f));
        } else if (dragKind == DG_SRC) {
            srcScroll.to = Math.max(0f, Math.min(srcMax(), srcScroll.x - velX * 0.22f));
        } else if (dragKind == DG_GRID) {
            if (gridScroll.x < -60f) {          // 在最上面還往下拉：收起抽屜
                gridScroll.to = gridRow * PITCH_Y;
                closeDrawer();
                return;
            }
            int row = Math.max(0, Math.min(gridMaxRow(), Math.round((gridScroll.x - velY * 0.22f) / PITCH_Y)));
            gridRow = row;
            int col = gridSel % COLS, sr = Math.max(row, Math.min(row + VIS_ROWS - 1, gridSel / COLS));
            gridSel = Math.max(0, Math.min(grid.size() - 1, sr * COLS + col));
            focusChanged(0, 0);
            gridScroll.to = gridRow * PITCH_Y;
        } else if (dragKind == DG_FULL && full != null && dragStep) {
            host.slideEnd(full, lastX - downX, velX);
        } else if (dragKind == DG_FULL && full != null && full.slides()) {
            host.slideEnd(full, lastY - downY, velY);
        }
        dragKind = DG_NONE;
    }

    /** 游標移到 (x, y)（dp）：[what] 0 移動、1 點一下、2 滾輪往上、3 滾輪往下。移到哪個項目焦點就到那裡。 */
    private void point(float x, float y, int what) {
        if (what != 0) {
            ptrHold = what >= 2 ? 24f : 0f;
        } else if (ptrHold > 0f) {
            if (ptrX < 0f) {
                ptrX = x;
                ptrY = y;
            }
            if (Math.hypot(x - ptrX, y - ptrY) < ptrHold) return;
            ptrHold = 0f;
        }
        ptrX = x;
        ptrY = y;
        idleT = 0f;
        ptrHit = false;
        if (minimal) {            // 移動游標就離開簡潔模式
            minimal = false;
            return;
        }
        if (full != null) {
            if (what >= 2) full.wheel(what == 2 ? -1 : 1);
            else if (what == 1 && fullS.to > 0.5f) {
                if (x >= BK_X - 14f && x <= BK_X + BK_W + 14f && y >= BK_Y - 14f && y <= BK_Y + BK_H + 14f) { if (!full.back()) closeFull(); }     // 右上角的「返回」
                else full.tap(this, x, y);
            }
            return;
        }
        if (moving) {             // 移動常用 App 中：點一下＝放好
            if (what == 1) moving = false;
            return;
        }
        if (what >= 2) {
            int code = what == 2 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
            if (stack.isEmpty() && zone != DRAWER) {      // 主畫面：往下滾打開抽屜，往上不動
                if (what == 3) openDrawer();
                return;
            }
            key(code, true, 0);
            return;
        }
        if (!stack.isEmpty()) {
            Page p = stack.get(stack.size() - 1);
            if (x >= PX && x <= PX + PW && y >= PY && y <= PY + PH) {
                int row = (int) Math.floor((y - PY - listTop(p)) / ROW_H) + p.top;
                if (y >= PY + listTop(p) && row >= 0 && row < p.rows.size() && row < p.top + vis(p)) {
                    ptrHit = true;
                    if (row != p.sel) {
                        p.sel = row;
                        showTop(false);
                        if (p.onMove != null) p.onMove.run();
                    }
                    if (what == 1) {
                        Row r = p.rows.get(row);
                        // 可以左右調的列：按左半邊往回、右半邊往前
                        if (r.ok == null && r.adj != null) {
                            r.adj.adjust(x < PX + PW * 0.6f ? -1 : 1, 0);
                            refresh();
                        } else click();
                    }
                } else if (what == 1 && p.rows.isEmpty()) {
                    if (p.pick != null && p.pick.at(x - PX, y - PY)) refresh();
                    else click();
                }
            } else if (what == 1) popPage();
            return;
        }
        if (zone == DRAWER || drawerOpen) {
            for (int i = 0; i < grid.size(); i++) {
                Item it = gridItems.get(i);
                if (x >= it.x && x <= it.x + it.w && y >= it.y && y <= it.y + it.h + 24f && y > DR_TOP + 54f) {
                    ptrHit = true;
                    if (gridSel != i) {
                        gridSel = i;
                        focusChanged(0, 0);
                    }
                    break;
                }
            }
            if (what == 1) {
                if (ptrHit) click();
                else if (y < DR_TOP) closeDrawer();
            }
            return;
        }
        if (full != null) return;
        for (int i = 0; i < sources.size() && !ptrHit; i++) {
            Item it = srcItems.get(i);
            if (x >= it.x && x <= it.x + it.w && y >= it.y && y <= it.y + it.h) {
                ptrHit = true;
                if (zone != SRC || srcSel != i) {
                    zone = SRC;
                    srcSel = i;
                    focusChanged(0, 0);
                }
            }
        }
        for (int i = 0; i < nTop() && !ptrHit; i++) {
            Item it = topItems[i];
            float ex = tickExt(it);     // 輪播列：點文字也算
            if (x >= it.x && x <= it.x + it.w + ex && y >= it.y && y <= it.y + it.h) {
                ptrHit = true;
                if (zone != TOP || topSel != i) {
                    zone = TOP;
                    topSel = i;
                    focusChanged(0, 0);
                }
            }
        }
        if (what == 0 && barA > 0.5f && y >= Geek.Y && y <= Geek.Y + Geek.H) {          // 滑鼠移到資訊列上：箭頭出現
            if (zone != BAR) {
                zone = BAR;
                focusChanged(0, 0);
            }
        }
        for (int i = 0; i < dock.size() && !ptrHit; i++) {
            Item it = dockItems.get(i);
            if (x >= it.x && x <= it.x + it.w && y >= it.y && y <= it.y + it.h) {
                ptrHit = true;
                if (zone != DOCK || dockSel != i) {
                    zone = DOCK;
                    dockSel = i;
                    focusChanged(0, 0);
                }
            }
        }
        if (what == 1) {
            if (ptrHit) click();
            else if (barA > 0.5f && y >= Geek.Y && y <= Geek.Y + Geek.H) {       // 資訊列：點卡片進詳細頁，點兩側（箭頭的位置）換類型
                zone = BAR;
                if (x < Geek.X) barTurn(-1);
                else if (x > Geek.X + Geek.W) barTurn(1);
                else {
                    int card = 0;
                    for (int i = 0; i < barN; i++) if (x - Geek.X >= barX[i] - 4f) card = i;
                    openBar(card);
                }
            }
            else if (y > 470f) openDrawer();          // 底下的「所有 App」
        }
    }

    /** 這一頁清單的上緣（dp，面板內）與一次看得到幾列。 */
    static float listTop(Page p) {
        return LIST_TOP + p.head;
    }

    static int vis(Page p) {
        return p.head <= 0f ? VIS : Math.max(1, (int) ((PH - 50f - listTop(p)) / ROW_H));
    }

    private Item focusItem() {
        if (!stack.isEmpty()) return null;
        if (zone == TOP) return topItems[topSel];
        if (zone == SRC) return srcSel < sources.size() ? srcItems.get(srcSel) : null;
        if (zone == DOCK) return dockSel < dock.size() ? dockItems.get(dockSel) : null;
        return gridSel < grid.size() ? gridItems.get(gridSel) : null;
    }

    private void wall(int dx, int dy) {
        Item it = focusItem();
        if (it != null) it.kick(dx, dy, 170f);
    }

    /**
     * 主畫面的方向鍵：照畫面上的實際位置找「那個方向最近的一個」，不照清單順序。
     * （以前上排是一條左右串起來的清單，Wi‑Fi 在設定的正上方卻要按左右才到，下排也只能回到固定的一格。）
     * 左右只找同一排（上下範圍有重疊）的；上下則找最近的，正上／正下方有重疊的優先。
     */
    private void homeMove(int dx, int dy) {
        if (zone == BAR) {                 // 資訊列：左右整行換類型，上回常用列，下開抽屜
            if (dx != 0) barTurn(dx);
            else if (dy > 0) openDrawer();
            else {
                zone = dock.isEmpty() ? TOP : DOCK;
                focusChanged(0, -1);
            }
            return;
        }
        if (zone == DOCK && dy > 0) {
            if (barMode() != 0) {
                zone = BAR;
                focusChanged(0, 1);
            } else openDrawer();
            return;
        }
        Item cur = focusItem();
        // 最上面那一排（時間、天氣、網路）按上：進入簡潔模式。時間和天氣比網路鈕低一點點，照位置找會跳到網路鈕上
        if (dy < 0 && zone == TOP && (cur == clockI || cur == weatherI || cur == netI)) { enterMinimal(); return; }
        if (cur == null) {
            zone = TOP;
            topSel = 0;
            focusChanged(0, 0);
            return;
        }
        if (zone == DOCK && dx != 0) {               // 常用列自己左右走（會捲動）
            int n = dockSel + dx;
            if (n < 0 || n >= dock.size()) { wall(dx, 0); return; }
            dockSel = n;
            focusChanged(dx, dy);
            return;
        }
        // 新聞那一行按右：到天氣區塊（它右邊同一個高度沒有東西，照位置找會找不到）
        if (cur == tickI && dx > 0 && weatherI.w > 0f) {
            zone = TOP;
            topSel = 1;
            focusChanged(1, 0);
            return;
        }
        // 天氣按右：到設定（齒輪）。照位置找會先碰到比較近的網路鈕
        if (zone == TOP && cur == weatherI && dx > 0 && topItems[3].w > 0f) {
            topSel = 3;
            focusChanged(1, 0);
            return;
        }
        // 常用列按上：有訊號源就先到訊號源那一排最近的一顆（天氣正下方的那個除外，它往上回天氣）。
        // 照距離找的話，新聞整行字都算寬度，中間幾個 App 會直接跳過訊號源
        if (zone == DOCK && dy < 0 && dx == 0 && !sources.isEmpty() && cur.cx() < weatherI.x) {
            int pick = -1;
            float near = 1e9f;
            for (int i = 0; i < srcItems.size() && i < sources.size(); i++) {
                Item c = srcItems.get(i);
                if (c.w <= 0f) continue;
                float d = Math.abs(c.cx() - cur.cx());
                if (d < near) {
                    near = d;
                    pick = i;
                }
            }
            if (pick >= 0) {
                zone = SRC;
                srcSel = pick;
                focusChanged(0, -1);
                return;
            }
        }
        // 天氣區塊按下：到它正下方的那個常用 App。照距離找會先碰到旁邊的火箭鈕（它比天氣低一點、又剛好重疊到邊）
        if (cur == weatherI && dy > 0 && dx == 0 && !dock.isEmpty()) {
            int pick = -1;
            float near = 1e9f;
            for (int i = 0; i < dockItems.size() && i < dock.size(); i++) {
                Item c = dockItems.get(i);
                if (c.w <= 0f || c.x + c.w < 0f || c.x > DW) continue;
                float d = Math.abs(c.cx() - cur.cx());
                if (d < near) {
                    near = d;
                    pick = i;
                }
            }
            if (pick >= 0) {
                zone = DOCK;
                dockSel = pick;
                focusChanged(0, 1);
                return;
            }
        }
        int bz = -1, bi = 0;
        float best = 1e9f;
        int nTop = nTop(), nSrc = sources.size(), nDock = dock.size();
        for (int k = 0; k < nTop + nSrc + nDock; k++) {
            int z = k < nTop ? TOP : k < nTop + nSrc ? SRC : DOCK, idx = k < nTop ? k : k < nTop + nSrc ? k - nTop : k - nTop - nSrc;
            Item c = z == TOP ? topItems[idx] : z == SRC ? srcItems.get(idx) : dockItems.get(idx);
            if (c == cur || c.w <= 0f || c.x + c.w < 0f || c.x > DW) continue;
            float gap, ortho, tie;
            if (dx != 0) {
                if ((c.cx() - cur.cx()) * dx < 4f) continue;
                gap = dx > 0 ? c.x - (cur.x + cur.w) : cur.x - (c.x + c.w);
                ortho = Math.max(0f, Math.max(c.y - (cur.y + cur.h), cur.y - (c.y + c.h)));
                if (ortho > 0f) continue;
                tie = Math.abs(c.y - cur.y);
            } else {
                if ((c.cy() - cur.cy()) * dy < 4f) continue;
                gap = dy > 0 ? c.y - (cur.y + cur.h) : cur.y - (c.y + c.h);
                // 新聞輪播的焦點只是左邊一顆小圓鈕，但上下找的時候整行字都算它的寬度，不然從訊號源往上會跳過它
                ortho = Math.max(0f, Math.max(c.x - (cur.x + cur.w + tickExt(cur)), cur.x - (c.x + c.w + tickExt(c))));
                tie = Math.abs(c.x - cur.x);
            }
            float score = Math.max(0f, gap) + 3f * ortho + 0.05f * tie;
            if (score < best) {
                best = score;
                bz = z;
                bi = idx;
            }
        }
        if (bz < 0) {
            if (dy > 0) openDrawer();
            else if (dy < 0) enterMinimal();         // 最上方再按上：進入簡潔模式
            else wall(dx, 0);
            return;
        }
        zone = bz;
        if (bz == TOP) topSel = bi;
        else if (bz == SRC) srcSel = bi;
        else dockSel = bi;
        focusChanged(dx, dy);
    }

    /** 新聞輪播那顆鈕右邊的文字有多寬（其他東西是 0）。 */
    private float tickExt(Item it) {
        return it == tickI && it.w > 0f ? Geek.X - tickI.x - tickI.w + 12f + tickSrc.w + tickTitle.w : 0f;
    }

    private void drawerMove(int dx, int dy) {
        int n = grid.size();
        if (n == 0) { closeDrawer(); return; }
        int col = gridSel % COLS, row = gridSel / COLS, rows = (n + COLS - 1) / COLS;
        if (dx != 0) {
            int c2 = col + dx;
            if (c2 < 0 || c2 >= COLS || row * COLS + c2 >= n) { wall(dx, 0); return; }
            gridSel = row * COLS + c2;
        } else if (dy < 0) {
            if (row == 0) {                 // 抽屜第一排按上：回到資訊列（有的話）
                closeDrawer();
                if (barMode() != 0) zone = BAR;
                return;
            }
            gridSel -= COLS;
        } else {
            if (row + 1 >= rows) { wall(0, 1); return; }
            gridSel = Math.min(n - 1, gridSel + COLS);
        }
        focusChanged(dx, dy);
    }

    /** 資訊列的詳細頁：每個類型都是同一套全頁版面（上排分頁＝小工具，左右換分頁、上下選項目）。氣象通用天氣頁，藝文咖用藝文頁。 */
    private void openBar() {
        openBar(-1);
    }

    /** 從設定的「資訊頁」直接開某個類型的詳細頁。 */
    void openPanel(int type) {
        if (panelScreen.type != type) panelScreen.tab = 0;
        panelScreen.type = type;
        openFull(panelScreen);
    }

    /** card：點的是第幾張卡（-1＝遙控器按確定，停在上次看的分頁）。 */
    private void openBar(int card) {
        int m = barTexMode;
        if (m == Geek.ARTS) {
            if (card >= 0 && card < 4) artsScreen.cat = card;
            openFull(artsScreen);
        } else if (m == Geek.GEEK || m == Geek.FINANCE || m == Geek.LIFE || m == Geek.WEATHER) {
            if (panelScreen.type != m) panelScreen.tab = 0;
            panelScreen.type = m;
            // 生活通有縣市宣布災防假時，發票那張卡讓位：後面的卡往前遞補了一格
            if (card >= 0) {
                // 生活通：物價那張卡對到「蔬菜」，後面還有水果、蛋肉水產、原物料三個分頁；沒有災防假時那張卡不在
                final int[] lifeTab = {0, 1, 5, 6, 7, 8};
                panelScreen.tab = m != Geek.LIFE ? card : lifeTab[Math.min(5, barN == 6 || geek.lifeOff ? card : card + 1)];
            }
            openFull(panelScreen);
        }
    }

    private void openDrawer() {
        drawerOpen = true;
        zone = DRAWER;
        gridSel = Math.min(gridSel, Math.max(0, grid.size() - 1));
        focusChanged(0, 1);
    }

    private void closeDrawer() {
        drawerOpen = false;
        if (sysApps != null) collapseSystem();       // 系統應用只在抽屜開著的這一次展開
        zone = dock.isEmpty() ? TOP : DOCK;
        focusChanged(0, -1);
    }

    private void back() {
        if (!stack.isEmpty()) {
            Page bp = stack.get(stack.size() - 1);
            if (bp.grab != null) {            // 正在移動一列：返回＝放好
                bp.grab = null;
                refresh();
                return;
            }
            popPage();
        } else if (zone == DRAWER) {
            closeDrawer();
        } else if (!dock.isEmpty()) {
            zone = DOCK;                 // 回到常用列上次停留的那一個
            focusChanged(0, 0);
        }
    }

    private void click() {
        if (!stack.isEmpty()) {
            Page p = stack.get(stack.size() - 1);
            if (p.rows.isEmpty()) {
                if (p.dir != null) {
                    p.dir.adjust(0, 0);
                    refresh();
                }
                return;
            }
            Row row = p.rows.get(p.sel);
            if (row.ok != null) row.ok.run();
            else if (row.adj != null) {
                row.adj.adjust(1, 0);
                refresh();
            }
            return;
        }
        Apps.App a = focusedApp();
        if (a == addApp) {
            openDrawer();
            return;
        }
        if (a == sysToggle) {
            toggleSystem();
            return;
        }
        if (a != null) {
            act.launch(a.pkg, a.cls);
            return;
        }
        if (zone == SRC && srcSel < sources.size()) {
            act.openSource(sources.get(srcSel));
            return;
        }
        if (zone == BAR) {
            openBar();
            return;
        }
        if (zone == TOP) {
            if (topSel == 0) openFull(calScreen);
            else if (topSel == 1) openFull(wxScreen);
            else if (topSel == 2) act.openSettings(android.provider.Settings.ACTION_WIFI_SETTINGS);
            else if (topSel == 3) open(pages.root());
            else if (topSel == 4) rocket();
            else if (topSel == 5) {                  // 輪播列：進新聞頁，停在正在播的那一則
                News.Item t = tickCur;
                openFull(newsScreen);
                if (t != null) newsScreen.jump(this, t);
            }
        }
    }

    /** 正在主畫面上搬常用 App 的位置（選單關掉，看得到整排）。 */
    private boolean moving;

    /** 從長按選單的「移動位置」進來：關掉選單，焦點留在那張磚上，左右鍵搬、確定或返回放好。 */
    void startMove(Apps.App a) {
        closePanel();
        int i = dock.indexOf(a);
        if (i < 0) return;
        zone = DOCK;
        dockSel = i;
        moving = true;
    }

    /** 把焦點上的常用 App 往左（-1）或往右（+1）搬一格：兩張磚互換，各自從原來的位置滑過去。 */
    private void moveDock(int dir) {
        int di = dockSel, dj = di + dir;
        if (zone != DOCK || di < 0 || di >= dock.size()) {
            moving = false;
            return;
        }
        if (dj < 0 || dj >= dock.size()) {       // 已經在最邊上：彈一下
            dockItems.get(di).kick(dir, 0, 90f);
            return;
        }
        int ci = conf.dock.indexOf(dock.get(di).pkg), cj = conf.dock.indexOf(dock.get(dj).pkg);
        if (ci < 0 || cj < 0) return;
        java.util.Collections.swap(conf.dock, ci, cj);
        java.util.Collections.swap(dockItems, di, dj);      // 焦點的放大、亮度跟著那張磚走
        conf.save();
        rebuildLists();
        Item a = dockItems.get(dj), b = dockItems.get(di);
        a.kx.set(300f, 1f);
        b.kx.set(300f, 1f);
        a.kx.x += (di - dj) * DOCK_PITCH;
        b.kx.x += (dj - di) * DOCK_PITCH;
    }

    /** 除錯：直接開焦點那個常用 App 的長按選單／直接進入移動（不經按鍵，免得誤開 App）。 */
    void dbgAppMenu(boolean move) {
        closePanel();
        if (dock.isEmpty()) return;
        zone = DOCK;
        dockSel = Math.max(0, Math.min(dock.size() - 1, dockSel));
        if (move) startMove(dock.get(dockSel));
        else longPress();
    }

    private void longPress() {
        if (!stack.isEmpty()) return;
        if (zone == SRC) {               // 長按訊號源：選要顯示哪幾個
            open(pages.sourcePick());
            return;
        }
        Apps.App a = focusedApp();
        if (a == null || a == addApp || a == sysToggle) return;
        // 系統 App 不在一般清單裡（重開就不見）：不提供加入常用／隱藏，只有開啟與應用程式資訊
        open(a.extra ? pages.sysMenu(a) : pages.appMenu(a, zone == DOCK));
    }

    /** 焦點換了：新的那個往移動方向彈一下，背景的焦點與顏色跟過去。 */
    private void focusChanged(int dx, int dy) {
        Item it = focusItem();
        if (it != null && (dx != 0 || dy != 0)) it.kick(dx, dy, 270f);
        pulse = true;
        Apps.App a = focusedApp();
        appName.set(zone == DOCK && a != null ? a.label : "");
        if (zone == DOCK && a != null && a != addApp) conf.lastDock = a.pkg;
        if (zone == DRAWER) {
            int row = gridSel / COLS;
            if (row < gridRow) gridRow = row;
            if (row > gridRow + VIS_ROWS - 1) gridRow = row - VIS_ROWS + 1;
            gridScroll.to = gridRow * PITCH_Y;
        }
    }

    // ---------------------------------------------------------------- 設定面板

    void open(Page p) {
        if (stack.isEmpty()) {
            panelS.to = 1f;
        }
        stack.add(p);
        p.rows.clear();
        p.fill.fill(p);
        p.sel = Math.max(0, Math.min(p.rows.size() - 1, p.sel));
        showTop(true);
    }

    /** 目前這一頁的數值變了：重新產生每一列再重畫。 */
    void refresh() {
        if (stack.isEmpty()) return;
        Page p = stack.get(stack.size() - 1);
        p.rows.clear();
        p.fill.fill(p);
        p.sel = Math.max(0, Math.min(p.rows.size() - 1, p.sel));
        showTop(false);
    }

    void popPage() {
        if (stack.isEmpty()) return;
        Page p = stack.remove(stack.size() - 1);
        if (p.onBack != null) p.onBack.run();
        if (stack.isEmpty()) {
            panelS.to = 0f;
            conf.save();
        } else {
            Page q = stack.get(stack.size() - 1);
            q.rows.clear();
            q.fill.fill(q);
            q.sel = Math.max(0, Math.min(q.rows.size() - 1, q.sel));
            showTop(true);
        }
    }

    void closePanel() {
        while (!stack.isEmpty()) popPage();
    }

    private void showTop(boolean pageChanged) {
        Page p = stack.get(stack.size() - 1);
        if (p.sel < p.top) p.top = p.sel;
        int vis = vis(p);
        if (p.sel > p.top + vis - 1) p.top = p.sel - vis + 1;
        p.top = Math.max(0, Math.min(Math.max(0, p.rows.size() - vis), p.top));
        shown = p;
        panelDirty = true;
        hlY.to = listTop(p) + (p.sel - p.top) * ROW_H;
        if (pageChanged) {
            hlY.snap(hlY.to);
            contentA = 0f;
        }
    }

    private void panelMove(int dx, int dy, int repeat) {
        Page p = stack.get(stack.size() - 1);
        if (p.rows.isEmpty()) {
            if (p.dir != null) {
                p.dir.adjust(dx != 0 ? dx : dy * 12, repeat);
                refresh();
            }
            return;
        }
        if (p.grab != null) {
            p.grab.adjust(dx, dy);
            refresh();
            return;
        }
        if (dy != 0) {
            int n = p.sel + dy;
            if (n < 0 || n >= p.rows.size()) {
                hlY.v += dy * 160f;
                return;
            }
            p.sel = n;
            int oldTop = p.top;
            boolean was = panelDirty;
            showTop(false);
            if (p.top == oldTop) panelDirty = was;       // 只有亮條在動，內容不必重畫
            else hlY.snap(hlY.to);
            if (p.onMove != null) p.onMove.run();
        } else {
            Row row = p.rows.get(p.sel);
            if (row.adj != null) {
                row.adj.adjust(dx, repeat);
                refresh();
            }
        }
    }

    private void rasterPanel() {
        int pw = Math.round(PW * u), ph = Math.round(PH * u);
        if (panelBmp == null || panelBmp.getWidth() != pw || panelBmp.getHeight() != ph) {
            panelBmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
            panelCanvas = new Canvas(panelBmp);
        }
        panelBmp.eraseColor(0);
        Canvas c = panelCanvas;
        Page p = shown;
        if (p != null) {
            paint.clearShadowLayer();
            ct(c, p.title, 24f, 22f, 22f, 1, 0xFFFFFFFF, Paint.Align.LEFT, PW - 48f);
            if (p.sub != null) {
                // 說明太長就折成兩行（第二行再放不下才截斷）
                paint.setTypeface(faces[0]);
                paint.setTextSize(12.5f * u);
                int n = paint.breakText(p.sub, true, (PW - 48f) * u, null);
                if (n >= p.sub.length()) ct(c, p.sub, 24f, 54f, 12.5f, 0, 0x99FFFFFF, Paint.Align.LEFT, PW - 48f);
                else {
                    ct(c, p.sub.substring(0, n), 24f, 50f, 12.5f, 0, 0x99FFFFFF, Paint.Align.LEFT, 0f);
                    ct(c, p.sub.substring(n), 24f, 66f, 12.5f, 0, 0x99FFFFFF, Paint.Align.LEFT, PW - 48f);
                }
            }
            if (p.painter != null) p.painter.paint(c, this);
            final float lt = listTop(p);
            final int vis = vis(p);
            int end = Math.min(p.rows.size(), p.top + vis);
            for (int i = p.top; i < end; i++) {
                Row row = p.rows.get(i);
                float y = lt + (i - p.top) * ROW_H, right = PW - 24f, valW = 0f;
                if (row.on != null && row.on.get()) {
                    paint.setColor(0xFFFFD99A);
                    c.drawCircle((right - 4f) * u, (y + ROW_H * 0.5f) * u, 3.5f * u, paint);
                    valW = 16f;
                }
                String v = row.val != null ? row.val.get() : null;
                if (row.nav) v = v == null ? "›" : v + "　›";
                else if (row.adj != null && v != null) v = "‹ " + v + " ›";
                if (v != null) {
                    valW = ct(c, v, right, y + (row.sub != null ? 9f : 16f), 15f, 0, 0xD9FFFFFF, Paint.Align.RIGHT, 190f) + 10f;
                }
                ct(c, row.label, 24f, y + (row.sub != null ? 7f : 15f), 16f, 0, 0xFFFFFFFF, Paint.Align.LEFT, PW - 48f - valW);
                if (row.sub != null) ct(c, row.sub, 24f, y + 30f, 11.5f, 0, 0x8CFFFFFF, Paint.Align.LEFT, PW - 48f);
                if (row.frac != null) {
                    float f = Math.max(0f, Math.min(1f, row.frac.get()));
                    float bx = right - 96f, by = y + ROW_H - 12f;
                    if (row.sub == null) by = y + ROW_H - 10f;
                    paint.setColor(0x33FFFFFF);
                    rf.set(bx * u, by * u, right * u, (by + 2f) * u);
                    c.drawRoundRect(rf, u, u, paint);
                    paint.setColor(0xCCFFFFFF);
                    rf.set(bx * u, by * u, (bx + 96f * f) * u, (by + 2f) * u);
                    c.drawRoundRect(rf, u, u, paint);
                }
            }
            if (p.top > 0) ct(c, "▲", PW * 0.5f, lt - 13f, 8f, 0, 0x80FFFFFF, Paint.Align.CENTER, 0f);
            if (end < p.rows.size()) ct(c, "▼", PW * 0.5f, lt + vis * ROW_H + 2f, 8f, 0, 0x80FFFFFF, Paint.Align.CENTER, 0f);
        }
        if (panelTex == null) panelTex = r.tex(panelBmp);
        else r.upload(panelTex, panelBmp);
    }

    /** 在 Canvas 上畫一行字（座標 dp，[top] 是字的上緣），回傳寬度（dp）。 */
    float ct(Canvas c, String s, float x, float top, float size, int face, int color, Paint.Align align, float maxW) {
        if (s == null || s.isEmpty()) return 0f;
        paint.setTypeface(faces[face]);
        paint.setTextSize(size * u);
        paint.setColor(color);
        paint.setTextAlign(align);
        if (maxW > 0f) s = TextUtils.ellipsize(s, paint, maxW * u, TextUtils.TruncateAt.END).toString();
        c.drawText(s, x * u, top * u - paint.getFontMetrics().ascent, paint);
        return paint.measureText(s) / u;
    }

    // ---------------------------------------------------------------- 每格：動畫與排版

    void update(float dt) {
        long m = System.currentTimeMillis() / 60000L;
        if (m != minute) {
            minute = m;
            Date now = new Date();
            boolean h24 = android.text.format.DateFormat.is24HourFormat(act);
            String t = new SimpleDateFormat(h24 ? "H:mm" : "h:mm", Locale.TAIWAN).format(now);
            String d = new SimpleDateFormat("M月d日 EEEE", Locale.TAIWAN).format(now);
            final String ap = h24 ? "" : new SimpleDateFormat("a", Locale.TAIWAN).format(now);
            ampm.set(ap);
            alm = Almanac.now(java.util.Calendar.getInstance());
            if (!alm.date.isEmpty()) d += "・農曆" + alm.date + "・" + alm.shichen;
            tagTxt.set(alm.tag);
            lunarTxt.set(alm.date.isEmpty() ? "" : "宜 " + Almanac.head(alm.yiList, 3) + "　　忌 " + Almanac.head(alm.jiList, 3));
            online = act.online();
            if (full != null) full.all();
            clockStr = t;
            time.set(t);
            date.set(d);
            sTime.set(t);
            sDate.set(ap.isEmpty() ? d : ap + "　" + d);
        }
        // 地震：時鐘這一塊暫時換成實測震度／氣象署報告（只顯示觀測與報告，不推算、不倒數）
        quake.on = conf.quake > 0;
        if (quake.on) {
            for (int i = 0; i < Weather.KEYS.length; i++) if (Weather.KEYS[i].equals(conf.city)) quake.city = i;
            quake.touch();
        }
        Quake.Ev qe = quake.on ? quake.ev : null;
        boolean qShow = qe != null && android.os.SystemClock.elapsedRealtime() < qe.until && (conf.quake == 2 ? qe.max >= 1 : qe.local >= 1);
        if (qShow) {
            quakeUp = true;
            qClock.set(clockStr);       // 時間縮小留在旁邊
            String cn = Weather.NAMES[quake.city];
            if (qe.kind == Quake.SHAKE) {
                time.set("震度 " + Quake.LEVEL[qe.local]);
                date.set("震度速報・" + cn + "實測・全臺最大 " + Quake.LEVEL[qe.max]);
                tagTxt.set(qe.fin ? "最終報" : "搖晃中");
                lunarTxt.set(Quake.SRC_TREM);
            } else {
                time.set("規模 " + String.format(Locale.US, "%.1f", qe.mag));
                date.set(qe.loc + "・深度 " + Math.round(qe.depth) + " 公里・" + new SimpleDateFormat("H:mm", Locale.TAIWAN).format(new Date(qe.time)));
                tagTxt.set(cn + " " + Quake.LEVEL[qe.local] + "・最大 " + Quake.LEVEL[qe.max]);
                lunarTxt.set(Quake.SRC_CWA);
            }
        } else if (quakeUp) {
            quakeUp = false;
            qClock.set("");
            minute = -1;          // 下一格把時間、日期寫回來
        }
        boolean panel = !stack.isEmpty();
        if (moving && (zone != DOCK || panel || minimal || drawerOpen || full != null)) moving = false;
        // 簡潔模式：閒置夠久自動進入
        if (!minimal && conf.idle > 0 && !panel && !drawerOpen && full == null) {
            idleT += dt;
            if (idleT > conf.idle) enterMinimal();
        } else idleT = 0f;
        minT += ((minimal ? 1f : 0f) - minT) * (1f - (float) Math.exp(-dt / (minimal ? 0.18f : 0.1f)));
        if (minT < 0.001f) minT = 0f;
        float wantBright = minimal && minT > 0.5f ? DIM_BRIGHT[conf.dim] : minimal ? brightSet : -1f;     // 介面收起一半再暗下來
        if (wantBright != brightSet) {
            brightSet = wantBright;
            act.brightness(wantBright);
        }
        driftT += dt;
        if (introT < 1f) introT += Math.min(dt, 0.05f);
        if (panel && stack.get(stack.size() - 1).live) {
            liveT += dt;
            if (liveT > 1f) {
                liveT = 0f;
                refresh();
            }
        }
        if (revealT >= 0f && revealT < 5f) revealT += dt;
        boolean preview = panel && stack.get(stack.size() - 1).previewDrawer;
        drawerS.to = drawerOpen || preview ? 1f : 0f;
        if (drawerS.to > 0.5f) drawerS.set(200f, 0.66f);
        else drawerS.set(520f, 0.92f);
        if (panelS.to > 0.5f) panelS.set(200f, 0.66f);
        else panelS.set(520f, 0.92f);
        drawerS.step(dt);
        panelS.step(dt);
        hlY.step(dt);
        if (ptrDown && !ptrDrag && !ptrLong) {        // 按住不動半秒＝長按
            downT += dt;
            // 只有按在能長按的東西上才算長按；農民曆、天氣、面板這些地方按住再拖照樣是拖曳
            if (downT > 0.5f && ptrHit && full == null && !moving && stack.isEmpty()) {
                ptrLong = true;
                longPress();
            }
        }
        dockScroll.step(dt);
        srcScroll.step(dt);
        gridScroll.step(dt);
        contentA = Math.min(1f, contentA + dt / 0.17f);

        tickStep(dt);
        for (int i = 0; i < nTop(); i++) topItems[i].step(dt, !panel && zone == TOP && topSel == i);
        if (zone == BAR && barMode() == 0) zone = dock.isEmpty() ? TOP : DOCK;       // 資訊列被關掉了
        boolean onBar = !panel && zone == BAR && full == null;
        barL.step(dt, onBar);
        barR.step(dt, onBar);
        barL.w = barL.h = barR.w = barR.h = ARROW;
        barL.x = Geek.X - 8f - ARROW;
        barR.x = Geek.X + Geek.W + 8f;
        barL.y = barR.y = Geek.Y + (Geek.H - ARROW) * 0.5f;
        for (int i = 0; i < dock.size(); i++) dockItems.get(i).step(dt, !panel && zone == DOCK && dockSel == i);
        boolean drawerVisible = drawerS.x > 0.01f;
        if (drawerVisible) for (int i = 0; i < grid.size(); i++) gridItems.get(i).step(dt, !panel && zone == DRAWER && gridSel == i);

        // 排版：主畫面上方
        prep(time);
        prep(ampm);
        prep(date);
        prep(temp);
        prep(cond);
        prep(city);
        prep(lunarTxt);
        prep(tagTxt);
        prep(qClock);
        prep(hintTxt);
        clockI.w = Math.max(time.w + (qClock.w > 0f ? qClock.w + 22f : ampm.w > 0f ? ampm.w + 12f : 0f), Math.max(date.w + (tagTxt.w > 0f ? tagTxt.w + 16f : 0f), lunarTxt.w)) + 40f;
        clockI.h = lunarTxt.w > 0f ? 164f : 142f;
        clockI.x = 30f;
        clockI.y = 24f;
        weatherI.w = Math.max(temp.w + 62f, Math.max(cond.w, Math.max(city.w, hintTxt.w))) + 40f;
        weatherI.h = hintTxt.w > 0f ? 148f : 126f;
        weatherI.x = 864f - weatherI.w;
        weatherI.y = 30f;
        // 訊號源膠囊
        prep(srcLabel);
        float sx = DOCK_X + srcLabel.w + 14f;
        for (int i = 0; i < sources.size(); i++) {
            Item it = srcItems.get(i);
            Txt nm = srcName.get(i), tg = srcTag.get(i);
            prep(nm);
            prep(tg);
            it.fs = 1.08f;
            it.x = sx - srcScroll.x;
            it.y = SRC_Y;
            it.w = 24f + nm.w + (tg.w > 0f ? tg.w + 8f : 0f) + 32f;      // 圖示 18 ＋ 間距 6 ＋ 文字
            it.h = 40f;
            sx += it.w + 10f;
            it.step(dt, !panel && full == null && zone == SRC && srcSel == i);
        }
        srcEnd = sx - 10f;
        // 訊號源多到排不下：焦點那一顆要整顆在畫面裡（用滑鼠或手指拖過以後就不拉回來）
        if (zone == SRC && srcSel < sources.size() && !srcFree) {
            Item it = srcItems.get(srcSel);
            float fx = it.x + srcScroll.x, lead = DOCK_X + srcLabel.w + 14f;
            if (fx - srcScroll.to < lead) srcScroll.to = fx - lead;
            if (fx + it.w - srcScroll.to > DW - DOCK_X) srcScroll.to = fx + it.w - (DW - DOCK_X);
        }
        if (!srcFree) srcScroll.to = Math.max(0f, Math.min(srcMax(), srcScroll.to));
        netI.w = netI.h = gearI.w = gearI.h = 44f;
        netI.x = gearI.x = 888f;
        netI.y = 34f;
        gearI.y = 84f;
        rocketI.x = 888f;
        rocketI.y = 134f;
        rocketI.w = rocketI.h = 44f;
        if (conf.newsBar) {
            prep(tickSrc);
            prep(tickTitle);
            // 新聞的圓鈕跟資訊列的箭頭一樣：平常不顯示，焦點到這一行才出現，而且放在內容外側（左邊），文字本身對齊左邊界、不內縮
            tickI.x = Geek.X - 8f - ARROW * 0.5f - TICK_BTN * 0.5f;
            tickI.y = 191f;
            tickI.w = tickI.h = TICK_BTN;
        } else {
            tickI.w = 0f;
            if (zone == TOP && topSel == 5) topSel = 0;
        }
        // 常用列：焦點那一張要整張在畫面裡
        if (zone == DOCK && dockSel < dock.size() && !dockFree) {
            float fx = DOCK_X + dockSel * DOCK_PITCH;
            if (fx - dockScroll.to < DOCK_X) dockScroll.to = fx - DOCK_X;
            if (fx + TILE_W - dockScroll.to > DW - DOCK_X) dockScroll.to = fx + TILE_W - (DW - DOCK_X);
        }
        for (int i = 0; i < dock.size(); i++) {
            Item it = dockItems.get(i);
            it.x = DOCK_X + i * DOCK_PITCH - dockScroll.x;
            it.y = DOCK_Y + (1f - reveal(i)) * 14f;
            it.w = TILE_W;
            it.h = TILE_H;
        }
        float dy = (1f - drawerS.x) * (DR_H + 24f);
        if (drawerVisible) {
            for (int i = 0; i < grid.size(); i++) {
                Item it = gridItems.get(i);
                it.x = GRID_X + (i % COLS) * PITCH_X;
                it.y = GRID_Y + (i / COLS) * PITCH_Y - gridScroll.x + dy;
                it.w = CELL_W;
                it.h = CELL_H;
            }
        }

        if (!coldDone) {
            if (coldT >= 0f) coldT += Math.min(dt, 0.05f);
            else if (revealT >= 0f && W > 0) {          // 就緒：記下焦點的位置，開始擴散
                Item fi = focusItem();
                coldX = fi != null && fi.w > 0f ? fi.x + fi.w * 0.5f : DW * 0.5f;
                coldY = fi != null && fi.w > 0f ? fi.y + fi.h * 0.5f : DH * 0.5f;
                coldT = 0f;
            }
        }
        // 背景連動：焦點位置與顏色
        Item f = focusItem();
        if (minimal) {
            bpx += bvx * dt;
            bpy += bvy * dt;
            boolean hit = false;
            if (bpx < 0.06f) { bpx = 0.06f; bvx = -bvx; hit = true; }
            if (bpx > 0.94f) { bpx = 0.94f; bvx = -bvx; hit = true; }
            if (bpy < 0.08f) { bpy = 0.08f; bvy = -bvy; hit = true; }
            if (bpy > 0.92f) { bpy = 0.92f; bvy = -bvy; hit = true; }
            if (hit) {
                bounced = true;
                tHue = (tHue + 67f) % 360f;
                tSat = Math.max(tSat, 0.4f);
            }
            tX = bpx;
            tY = bpy;
        } else if (f != null) {
            tX = Math.max(0.05f, Math.min(0.95f, (f.x + f.w * 0.5f) / DW));
            tY = Math.max(0.05f, Math.min(0.95f, (f.y + f.h * 0.5f) / DH));
        }
        Apps.App a = focusedApp();
        if (minimal) { /* 顏色由彈跳決定 */ }
        else if (!conf.follow) { tHue = conf.hue; tSat = conf.sat; }
        else if (a != null) { tHue = a.hue; tSat = a.sat; }
        else if (stack.isEmpty() && zone == TOP) {
            if (topSel == 0) { tHue = 42f; tSat = 0.42f; }
            else if (topSel == 1) { tHue = 208f; tSat = 0.45f; }
            else { tHue = conf.hue; tSat = 0.18f; }
        }
        float kp = 1f - (float) Math.exp(-dt / 0.42f), kc = 1f - (float) Math.exp(-dt / 0.5f);
        // 位置用臨界阻尼的彈簧（緩起緩停）：一階的追法一開始就是最快的速度，焦點一動背景會猛然抽一下
        for (float left = Math.min(dt, 0.1f); left > 0f; ) {
            float h = Math.min(left, 1f / 120f);
            left -= h;
            bgVx += (30.25f * (tX - bgX) - 11f * bgVx) * h;
            bgVy += (30.25f * (tY - bgY) - 11f * bgVy) * h;
            bgX += bgVx * h;
            bgY += bgVy * h;
        }
        float dh = ((tHue - bgHue) % 360f + 540f) % 360f - 180f;
        bgHue = (bgHue + dh * kc + 360f) % 360f;
        bgSat += (tSat - bgSat) * kc;
        Conf.themeHue = bgHue;
        Conf.themeSat = bgSat;

        // 玻璃
        float home = (1f - smooth(drawerS.x)) * (1f - minT) * smooth(introT / 0.7f) * (1f - smooth(fullS.x));
        place(clockG, clockI, 28f, home * clockI.fa);
        place(tickG, tickI, TICK_BTN * 0.5f, tickI.w > 0f ? home * tickI.fa : 0f);
        if (tickI.fa < 0.02f) tickG.visible = false;
        tickG.haze = 0.14f * tickI.fa;
        place(weatherG, weatherI, 28f, home * weatherI.fa);
        place(barLG, barL, ARROW * 0.5f, home * barL.fa * barA);
        place(barRG, barR, ARROW * 0.5f, home * barR.fa * barA);
        if (barL.fa < 0.02f) barLG.visible = barRG.visible = false;
        barLG.haze = barRG.haze = 0.14f * barL.fa;
        place(netG, netI, 22f, home);
        place(gearG, gearI, 22f, home);
        place(rocketG, rocketI, 22f, home);
        // 技術宅儀表：取樣和畫圖在它自己的執行緒，這裡只在有新的一張時上傳
        boolean busy = drawerOpen || panel || full != null;
        if (busy != geekWas) {
            geekWas = busy;
            geekHold = 1f;                 // 開關抽屜、面板的那一秒不更新
        }
        geekHold = Math.max(0f, geekHold - dt);
        // 自動輪播：主畫面看得到資訊列、焦點不在它上面的時候才計時
        if (conf.barAuto && zone != BAR && !busy && !minimal && conf.carList.length > 1) {
            carT += dt;
            if (carT >= conf.carousel) {
                carT = 0f;
                conf.mode = conf.barNext(barMode(), 1);
                barDir = 0;
            }
        } else carT = 0f;
        final int want = barMode();
        if (geekTex != null && geekTex.epoch != r.epoch) {
            geekTex = null;
            geekSeq = -1;
            barTexMode = 0;
            barA = 0f;
        }
        boolean barOk = want != 0 && geekTex != null && barTexMode == want;
        barA = barOk ? Math.min(1f, barA + dt / 0.32f) : Math.max(0f, barA - dt / 0.26f);
        if (want != 0 && !minimal) {
            if (geek == null) geek = new Geek(act, faces);
            geek.u = u;
            int warm = 0;
            for (int cm : conf.carList) warm |= 1 << cm;       // 每個有開的類型都先畫好，左右一換就有
            geek.warm = warm;
            if (zone != BAR) geek.freezeAt = 0;
            else if (geek.freezeAt == 0) geek.freezeAt = System.currentTimeMillis();
            geek.arts = arts;
            geek.life = life;
            if (geek.mode != want) {
                geek.mode = want;
                geek.poke();
            }
            geek.wx = now;
            geek.city = conf.city;
            geek.at = conf.at();
            geek.town = conf.town;
            geek.fps = r.fps;
            geek.frameMs = r.frameMs;
            geek.bgDiv = r.bgDiv;
            geek.gpuName = r.gpuName() == null ? "" : r.gpuName();
            geek.hold = busy || geekHold > 0f;
            geek.probe = full == panelScreen && panelScreen.type == Geek.GEEK;
            geek.touch();
            if (geek.seq != geekSeq) {
                synchronized (geek.lock) {
                    // 同一個模式的新資料：平常就換（開關抽屜、面板時先不換）。
                    // 換了模式：等舊的淡出完、而且新模式那一張畫好了才換上去，框和內容一起出現
                    boolean same = geek.frontMode == barTexMode && geek.frontMode == want && !geek.hold;
                    boolean swap = geek.frontMode == want && barTexMode != want && barA <= 0f;
                    if (geek.front != null && (same || swap)) {
                        if (geekTex == null) geekTex = r.tex(geek.front);
                        else r.upload(geekTex, geek.front);
                        geekSeq = geek.seq;
                        barTexMode = geek.frontMode;
                        boolean diff = barN != geek.frontN;
                        for (int i = 0; i < geek.frontN; i++) diff |= Math.abs(barX[i] - geek.frontX[i]) > 0.01f || Math.abs(barW[i] - geek.frontW[i]) > 0.01f;
                        if (diff) {                   // 卡片的數量或寬度變了：霧面底要重畫
                            barN = geek.frontN;
                            System.arraycopy(geek.frontX, 0, barX, 0, barN);
                            System.arraycopy(geek.frontW, 0, barW, 0, barN);
                            barMaskDirty = true;
                        }
                    }
                }
            }
        }
        // 有開的主題（現在的模式＋輪播清單裡勾的）資料在背景先讀好，切過去或輪到時不用從「讀取中」開始
        {
            int use = 0;
            if (conf.bar) for (int cm : conf.carList) use |= 1 << cm;
            if ((use >> Geek.LIFE & 1) != 0) life.touch();
            if ((use >> Geek.ARTS & 1) != 0) {
                int ci = Weather.index(conf.city);
                arts.lat = conf.at()[0];
                arts.lon = conf.at()[1];
                arts.cityName = Weather.NAMES[ci];
                arts.touch();
            }
        }
        // 資訊列的詳細頁開著：數字會變，技術宅每秒重畫一次、其他每 5 秒
        if (full == panelScreen) {
            panelT += dt;
            if (panelT >= (panelScreen.type == Geek.GEEK ? 1f : 5f)) {
                panelT = 0f;
                panelScreen.refresh(this);
            }
        }
        // 藝文頁開著：資料照設定的縣市抓；有新的一批、或配圖抓好了就重畫
        if (full == artsScreen) {
            int ci = Weather.index(conf.city);
            arts.lat = conf.at()[0];
            arts.lon = conf.at()[1];
            arts.cityName = Weather.NAMES[ci];
            arts.touch();
            int key = arts.seq * 31 + (news == null ? 0 : news.seq);
            if (key != artsSeq) {
                artsSeq = key;
                artsScreen.stale = true;
            }
        }
        // 新聞頁開著才抓；有新的一批就重畫
        if (conf.newsBar && news != null) {              // 新聞開著就在背景先載好，點進去不用等
            news.mask = conf.newsMask;
            if (News.s2t != conf.newsS2t) {
                News.s2t = conf.newsS2t;
                news.refresh();
            }
            news.touch();
            if (news.seq != newsSeq) {
                newsSeq = news.seq;
                newsScreen.stale = true;
            }
        }
        if (newsTex == null || newsTex.epoch != r.epoch) {           // 新聞鈕的圖示：一張報紙（標題一條粗的、內文三條細的、左下一塊圖）
            int rn = Math.round(44f * u);
            Bitmap rb = Bitmap.createBitmap(rn, rn, Bitmap.Config.ARGB_8888);
            Canvas rc = new Canvas(rb);
            Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
            rp.setColor(0xFFFFFFFF);
            rp.setStyle(Paint.Style.STROKE);
            rp.setStrokeWidth(1.7f * u);
            float rm = rn * 0.5f, k = u;
            rc.drawRoundRect(new android.graphics.RectF(rm - 9.5f * k, rm - 8.5f * k, rm + 9.5f * k, rm + 8.5f * k), 2.4f * k, 2.4f * k, rp);
            rp.setStrokeCap(Paint.Cap.ROUND);
            rp.setStrokeWidth(2.2f * k);
            rc.drawLine(rm - 5.5f * k, rm - 4.2f * k, rm + 5.5f * k, rm - 4.2f * k, rp);
            rp.setStrokeWidth(1.4f * k);
            rc.drawLine(rm + 0.5f * k, rm - 0.2f * k, rm + 5.5f * k, rm - 0.2f * k, rp);
            rc.drawLine(rm + 0.5f * k, rm + 2.4f * k, rm + 5.5f * k, rm + 2.4f * k, rp);
            rc.drawLine(rm + 0.5f * k, rm + 5f * k, rm + 5.5f * k, rm + 5f * k, rp);
            rp.setStyle(Paint.Style.FILL);
            rc.drawRect(rm - 5.8f * k, rm - 0.8f * k, rm - 1.6f * k, rm + 5.4f * k, rp);
            newsTex = r.tex(rb);
            rb.recycle();
        }
        {
            if (rocketTex == null || rocketTex.epoch != r.epoch) {
                int rn = Math.round(44f * u);
                Bitmap rb = Bitmap.createBitmap(rn, rn, Bitmap.Config.ARGB_8888);
                Canvas rc = new Canvas(rb);
                Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
                rp.setColor(0xFFFFFFFF);
                rc.rotate(45f, rn * 0.5f, rn * 0.5f);
                float rm = rn * 0.5f, k = u;
                android.graphics.Path ph = new android.graphics.Path();       // 機身：上尖下平
                ph.moveTo(rm, rm - 11f * k);
                ph.cubicTo(rm + 6f * k, rm - 5f * k, rm + 5f * k, rm + 2f * k, rm + 4f * k, rm + 6f * k);
                ph.lineTo(rm - 4f * k, rm + 6f * k);
                ph.cubicTo(rm - 5f * k, rm + 2f * k, rm - 6f * k, rm - 5f * k, rm, rm - 11f * k);
                rc.drawPath(ph, rp);
                ph.reset();                                                     // 兩片尾翼
                ph.moveTo(rm - 4.5f * k, rm + 1f * k);
                ph.lineTo(rm - 8.5f * k, rm + 8f * k);
                ph.lineTo(rm - 4f * k, rm + 6f * k);
                ph.moveTo(rm + 4.5f * k, rm + 1f * k);
                ph.lineTo(rm + 8.5f * k, rm + 8f * k);
                ph.lineTo(rm + 4f * k, rm + 6f * k);
                rc.drawPath(ph, rp);
                rp.setStrokeWidth(2.2f * k);                                    // 尾焰
                rp.setStrokeCap(Paint.Cap.ROUND);
                rc.drawLine(rm, rm + 8.5f * k, rm, rm + 11.5f * k, rp);
                rp.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
                rc.drawCircle(rm, rm - 3f * k, 2.2f * k, rp);                     // 窗
                rocketTex = r.tex(rb);
                rb.recycle();
            }
        }
        Bitmap rbm = resBmp;
        if (rbm != null) {
            resBmp = null;
            r.free(resTex);
            resTex = r.tex(rbm);
            rbm.recycle();
            resT = 3f;
        }
        resT = Math.max(0f, resT - dt);
        resG.visible = resT > 0f && resTex != null && resTex.epoch == r.epoch;
        if (resG.visible) {
            float in = Math.min(1f, (3f - resT) / 0.24f);
            resG.w = resTex.w;
            resG.h = resTex.h;
            resG.radius(34f * u);
            resG.cx = Math.round(W * 0.5f);
            resG.cy = Math.round(H * 0.5f);
            resG.scale = 0.94f + 0.06f * smooth(in);
            resG.alpha = Math.min(in, resT / 0.26f);
        }
        // 跟訊號源膠囊同一個道理：沒選中的圓鈕不用真玻璃，畫一張烘好的霧面圓片
        if (netI.fa < 0.02f) netG.visible = false;
        if (gearI.fa < 0.02f) gearG.visible = false;
        if (rocketI.fa < 0.02f) rocketG.visible = false;
        netG.alpha = home * netI.fa;
        gearG.alpha = home * gearI.fa;
        rocketG.alpha = home * rocketI.fa;
        if (roundTex == null || roundTex.epoch != r.epoch) {
            int rn = Math.round(44f * u);
            Bitmap rb = Bitmap.createBitmap(rn, rn, Bitmap.Config.ARGB_8888);
            Canvas rc = new Canvas(rb);
            Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
            rp.setColor(MASK_FILL);
            rc.drawCircle(rn * 0.5f, rn * 0.5f, rn * 0.5f - u * 0.6f, rp);
            rp.setStyle(Paint.Style.STROKE);
            rp.setStrokeWidth(u * 0.8f);
            rp.setColor(MASK_RIM);
            rc.drawCircle(rn * 0.5f, rn * 0.5f, rn * 0.5f - u * 0.6f, rp);
            roundTex = r.tex(rb);
            rb.recycle();
        }
        netG.haze = 0.14f * netI.fa;
        gearG.haze = 0.14f * gearI.fa;
        rocketG.haze = 0.14f * rocketI.fa;
        clockG.haze = weatherG.haze = 0.04f;
        float rd = conf.glass[Conf.DRAWER][Conf.G_RADIUS] * r.dpr, rs = conf.glass[Conf.SIDE][Conf.G_RADIUS] * r.dpr;
        drawerG.visible = drawerVisible;
        drawerG.w = Math.round(DR_W * u);
        drawerG.h = Math.round((DR_H + 40f) * u) + my;  // 下緣伸到畫面外（畫面比 16:9 高時連下面多出來的邊一起）：看不到底邊
        drawerG.r[0] = drawerG.r[1] = rd;
        drawerG.r[2] = drawerG.r[3] = 0f;
        drawerG.cx = Math.round((DR_X + DR_W * 0.5f) * u);
        drawerG.cy = Math.round((DR_TOP + dy + (DR_H + 40f) * 0.5f) * u + my * 0.5f);
        drawerG.alpha = Math.min(1f, drawerS.x * 3f);
        float px = (1f - panelS.x) * (PW + 30f);
        panelG.visible = panelS.x > 0.01f;
        panelG.w = Math.round(PW * u);
        panelG.h = Math.round(PH * u);
        panelG.radius(rs);
        panelG.cx = Math.round((PX + px + PW * 0.5f) * u);
        panelG.cy = Math.round((PY + PH * 0.5f) * u);
        panelG.alpha = Math.min(1f, panelS.x * 3f);

        // 抽屜完全打開且不透明時，它蓋住的地方（圓角以下）背景不必貼
        boolean solid = drawerVisible && drawerS.x > 0.995f && drawerG.alpha > 0.999f && conf.glass[Conf.DRAWER][Conf.G_FROST] > 0.999f;
        r.opaque[0] = DR_X * u + 2f;
        r.opaque[1] = (DR_TOP + dy) * u + rd + 2f;
        r.opaque[2] = solid ? DR_W * u - 4f : 0f;
        r.opaque[3] = H + my;
        // 全版面
        fullS.step(dt);
        fullKick.step(dt);
        if (full != null && fullS.to < 0.5f && fullS.x < 0.01f) full = null;
        float fo = Math.max(0f, Math.min(1f, fullS.x));
        fullG.visible = full != null && fo > 0.01f;
        fullG.w = W + 2 * mx + Math.round(520f * u);          // 四邊都伸到畫面外：看不到玻璃的邊
        fullG.h = H + 2 * my + Math.round(520f * u);
        fullG.radius(40f * u);
        fullG.cx = W * 0.5f;
        fullG.cy = H * 0.5f;
        fullG.alpha = Math.min(1f, fo * 2.5f);
        // 壓暗乘進那一組模糊圖的調色矩陣：GPU 不多做事。抽屜和全頁同一組，全頁開著才壓
        r.groupGain[Conf.DRAWER] = 1f - FULL_DIM * (full != null ? fo : 0f);
        r.groupGain[Conf.SIDE] = 1f - SIDE_DIM;
        if (fullG.visible && fo > 0.995f && conf.glass[Conf.DRAWER][Conf.G_FROST] > 0.999f) {
            r.opaque[0] = -mx;
            r.opaque[1] = -my;
            r.opaque[2] = W + 2 * mx;
            r.opaque[3] = H + 2 * my;
        }
        for (int i = 0; i < MAX_SRC; i++) {
            if (i < sources.size()) {
                place(srcG[i], srcItems.get(i), 20f, home);      // 高 40、圓角 20：兩端是完整的半圓（膠囊）
                // 真玻璃只給選中的那一顆：149 上每多一小片玻璃每格多 3ms，兩顆就從 60 掉到 50
                Item si = srcItems.get(i);
                if (si.fa < 0.02f) srcG[i].visible = false;
                srcG[i].alpha = home * si.fa;
                float pw = si.w * u, ph = si.h * u;
                if (pillTex[i] == null || pillTex[i].epoch != r.epoch || pillW[i] != pw) {
                    r.free(pillTex[i]);
                    pillW[i] = pw;
                    Bitmap pb = Bitmap.createBitmap(Math.max(2, Math.round(pw)), Math.max(2, Math.round(ph)), Bitmap.Config.ARGB_8888);
                    Canvas pc = new Canvas(pb);
                    Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
                    android.graphics.RectF rr = new android.graphics.RectF(u * 0.6f, u * 0.6f, pb.getWidth() - u * 0.6f, pb.getHeight() - u * 0.6f);
                    pp.setColor(MASK_FILL);
                    pc.drawRoundRect(rr, ph * 0.5f, ph * 0.5f, pp);
                    pp.setStyle(Paint.Style.STROKE);
                    pp.setStrokeWidth(u * 0.8f);
                    pp.setColor(MASK_RIM);
                    pc.drawRoundRect(rr, ph * 0.5f, ph * 0.5f, pp);
                    pillTex[i] = r.tex(pb);
                    pb.recycle();
                }
                srcG[i].haze = 0.05f + 0.14f * srcItems.get(i).fa;
                String kind = sources.get(i).length > 6 ? sources.get(i)[6] : "other";
                if (srcIcon[i] == null || srcIcon[i].epoch != r.epoch || !kind.equals(srcIconKind[i])) {
                    r.free(srcIcon[i]);
                    Bitmap ib = sourceIcon(kind);
                    srcIcon[i] = r.tex(ib);
                    ib.recycle();
                    srcIconKind[i] = kind;
                }
            } else srcG[i].visible = false;
        }
        if (wxDirty || (wxTex != null && wxTex.epoch != r.epoch)) bakeWx();
        host.update(dt, full, this, r, W, H, u);
        // 壓暗：面板後面 35%、簡潔模式的微光。背景在貼到螢幕那一趟直接乘，介面的貼圖畫的時候乘
        boolean bright = !stack.isEmpty() && stack.get(stack.size() - 1).bright;
        brightK += ((bright ? 1f : 0f) - brightK) * Math.min(1f, dt * 8f);
        panelDim = 1f;      // 側邊面板只壓它自己的玻璃：整個畫面壓暗會看錯正在選的背景
        r.bgGain = panelDim * (1f - SCRIM[conf.dim] * minT);
        if (r.epoch != bakedEpoch) bake();
        if (panelDirty && shown != null) {
            panelDirty = false;
            rasterPanel();
        }
    }

    private static float smooth(float x) {
        x = Math.max(0f, Math.min(1f, x));
        return x * x * (3f - 2f * x);
    }

    private void place(GlassRenderer.Glass g, Item it, float radius, float alpha) {
        g.visible = alpha > 0.01f;
        g.w = Math.round(it.w * u);
        g.h = Math.round(it.h * u);
        g.radius(radius * u);
        g.cx = it.cx() * u;
        g.cy = it.cy() * u;
        g.scale = it.s.x;
        g.alpha = alpha;
    }

    // ---------------------------------------------------------------- 每格：畫

    private float reveal(int i) {
        if (revealT < 0f) return 0f;
        return smooth((revealT * 1000f - 150f - i * 55f) / 280f);
    }

    void draw() {
        float home = (1f - smooth(drawerS.x)) * (1f - minT) * smooth(introT / 0.7f) * (1f - smooth(fullS.x));
        dimK = panelDim;
        // 黑框蓋在背景與會捲動的常用列上面，時鐘、天氣這些固定的介面和抽屜、面板在它上面
        if (home > 0.01f) drawDock(home);
        drawFrame();
        if (home > 0.01f) drawHome(home);
        if (minT > 0f) drawMinimal();
        if (drawerS.x > 0.01f) drawDrawer();
        if (full != null && fullS.x > 0.01f) {
            float fo = Math.max(0f, Math.min(1f, fullS.x));
            r.glass(fullG);
            host.draw(full, r, fo, fullKick.x * u, u);
            if (ptrSeen) {                                        // 用滑鼠或觸控時才出現
                prep(backTxt);
                spr(backTex, BK_X, BK_Y, BK_W, BK_H, fo * 0.16f);
                text(backTxt, BK_X + (BK_W - backTxt.w) * 0.5f, BK_Y + 5f, fo * 0.85f);
            }
        }
        dimK = 1f;
        if (panelS.x > 0.01f) drawPanel();
        if (r.fps > 0 && panelS.x > 0.5f) {
            fpsTxt.set(r.fps + " fps");
            text(fpsTxt, PX + (1f - panelS.x) * (PW + 30f) + PW - 24f - fpsTxt.w, PY + 30f, 0.45f * contentA);
        }
        if (resT > 0f && resTex != null && resTex.epoch == r.epoch) {      // 清理結果：正中央、蓋在所有介面上面，3 秒
            float a = Math.min(1f, Math.min((3f - resT) / 0.24f, resT / 0.26f)), sc = 0.94f + 0.06f * smooth(Math.min(1f, (3f - resT) / 0.24f));
            float w = resTex.w * sc, h = resTex.h * sc;
            r.glass(resG);
            r.sprite(resTex, (W - w) * 0.5f, (H - h) * 0.5f, w, h, a);
        }
        drawCold();
    }

    /** 簡潔模式：左下時間與日期、右下天氣，各自用一兩分鐘的週期慢慢飄（防烙印）；整個畫面可以壓暗。 */
    private void drawMinimal() {
        float v = Math.max(0f, Math.min(1f, (minT - 0.35f) / 0.65f));
        if (v < 0.01f) return;
        float k = conf.drift ? 1f : 0f, w1 = driftT * 6.2831853f / 97f, w2 = driftT * 6.2831853f / 71f;
        float up = (1f - v) * 24f;
        float x = 80f + k * 24f * (float) Math.sin(w1), base = DH - 58f + up + k * 14f * (float) Math.sin(w2);
        text(time, x, base - 128f, v);
        if (!quakeUp) text(ampm, x + time.w + 12f, base - 71f, v * 0.86f);
        text(date, x + 3f, base - 26f, v * 0.86f);
        if (quakeUp) {      // 地震資訊：小時間、狀態與資料來源
            text(qClock, x + time.w + 22f, base - 70f, v * 0.8f);
            textC(tagTxt, x + 3f + date.w + 16f, base - 23f, v, 1f, 0.85f, 0.6f);
            text(lunarTxt, x + 3f, base - 1f, v * 0.6f);
        }
        float rx = DW - 80f + k * 24f * (float) Math.sin(w1 + 2.1f), rb = DH - 58f + up + k * 14f * (float) Math.sin(w2 + 3.57f);
        text(temp, rx - temp.w, rb - 112f, v);
        text(cond, rx - cond.w, rb - 48f, v * 0.9f);
        text(city, rx - city.w, rb - 24f, v * 0.62f);
    }

    // 冷啟動：先全黑，App 清單與第一個焦點就緒後，從焦點的位置挖一個往外長大的圓洞（邊緣 45% 是柔邊），1.4 秒露出整個畫面
    private float coldT = -1f, coldX, coldY;
    private java.nio.FloatBuffer coldV;
    private java.nio.ShortBuffer coldI;
    private static final int COLD_SEG = 48;
    private boolean coldDone;

    /** 除錯：直接開資訊列的詳細頁。 */
    void dbgPanel(int type, int tab, int row) {
        if (full != null) closeFull();
        panelScreen.type = type;
        panelScreen.tab = tab;
        openFull(panelScreen);
        panelScreen.row = row;
        panelScreen.all();
    }

    /** 除錯：重播一次冷啟動的擴散。 */
    void coldAgain() {
        coldDone = false;
        coldT = -1f;
    }

    /** 按鍵服務把琉璃叫到前面後要做的事。 */
    void remote(String what) {
        idleT = 0f;
        minimal = false;
        closePanel();
        if (full != null) closeFull();
        if ("drawer".equals(what)) {
            if (!drawerOpen) openDrawer();
            return;
        }
        if (drawerOpen) closeDrawer();
        if ("inputs".equals(what)) open(pages.byName("sources"));
        else if ("calendar".equals(what)) openFull(calScreen);
        else if ("weather".equals(what)) openFull(wxScreen);
        else if ("news".equals(what)) openFull(newsScreen);
        else if ("arts".equals(what)) openFull(artsScreen);
        else if (what.startsWith("source:")) {
            String id = what.substring(7);
            for (String[] src : allSources) if (src[0].equals(id)) act.openSource(src);
        } else back();
    }

    /** 除錯：焦點移到抽屜最後一格（顯示系統應用）並按下它。 */
    void dbgSystem() {
        if (!drawerOpen) openDrawer();
        gridSel = Math.max(0, grid.size() - 1);
        focusChanged(0, 1);
        if (sysApps == null) toggleSystem();
    }

    /** 除錯：當成常用列是空的（不動設定）。 */
    boolean dbgEmptyDock;

    private void drawCold() {
        if (coldDone) return;
        if (coldT < 0f) {                    // 還沒就緒：整片黑
            r.fill(-mx, -my, W + 2 * mx, H + 2 * my, 0f, 0f, 0f, 1f);
            return;
        }
        float t = Math.min(1f, coldT / 1.4f);
        if (t >= 1f) {
            coldDone = true;
            coldV = null;
            coldI = null;
            return;
        }
        // 緩起緩停（先快後慢）
        float e = t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) * 0.5f;
        float cx = coldX * u, cy = coldY * u;
        float far = (float) Math.max(Math.max(Math.hypot(cx + mx, cy + my), Math.hypot(W + mx - cx, cy + my)), Math.max(Math.hypot(cx + mx, H + my - cy), Math.hypot(W + mx - cx, H + my - cy)));
        final float feather = 0.45f;
        float rad = Math.max(1f, far / (1f - feather) * e), r0 = rad * (1f - feather), r2 = rad + far * 2f + 8f;
        int per = COLD_SEG;
        if (coldV == null) {
            coldV = java.nio.ByteBuffer.allocateDirect(per * 3 * 3 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            coldI = java.nio.ByteBuffer.allocateDirect(per * 2 * 6 * 2).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer();
            for (int ring = 0; ring < 2; ring++) {
                for (int i = 0; i < per; i++) {
                    int a0 = ring * per + i, a1 = ring * per + (i + 1) % per, b0 = a0 + per, b1 = a1 + per;
                    coldI.put((short) a0).put((short) a1).put((short) b0).put((short) a1).put((short) b1).put((short) b0);
                }
            }
        }
        coldV.position(0);
        for (int ring = 0; ring < 3; ring++) {
            float rr = ring == 0 ? r0 : ring == 1 ? rad : r2, a = ring == 0 ? 0f : 1f;
            for (int i = 0; i < per; i++) {
                double an = i * 2.0 * Math.PI / per;
                coldV.put(cx + rr * (float) Math.cos(an)).put(cy + rr * (float) Math.sin(an)).put(a);
            }
        }
        r.shade(coldV, coldI, per * 2 * 6);
    }

    // 畫面黑框的網格（設定或畫面大小變了才重算）
    private java.nio.FloatBuffer frameV;
    private java.nio.ShortBuffer frameI;
    private int frameN, frameKey = -1;
    private static final int FR_SEG = 10, FR_RINGS = 8;

    /**
     * 畫面黑框：內側是圓角矩形（往內縮 [frameT]、圓角 [frameR]），外面全黑；往內 [frameF] 的範圍從全黑漸變到透明。
     * 整個形狀在 CPU 算成一圈圈的頂點（每個頂點帶自己的覆蓋率），顯示晶片只內插：
     * 最外一圈釘在畫面四個角、接著是黑框的內緣、再往內幾圈把 smoothstep 的漸變切成幾段。沒有漸變時留 1 個像素的柔邊當抗鋸齒。
     */
    private void drawFrame() {
        if (conf.frameT <= 0 && conf.frameR <= 0 && conf.frameF <= 0) return;
        int key = ((conf.frameT * 331 + conf.frameR) * 331 + conf.frameF) * 31 + W + H * 7;
        if (key != frameKey || frameV == null) {
            frameKey = key;
            buildFrame();
        }
        r.shade(frameV, frameI, frameN);
    }

    private void buildFrame() {
        final float t = conf.frameT * u, f = conf.frameF * u, cx = W * 0.5f, cy = H * 0.5f;
        final float hw = Math.max(1f, cx + mx - t), hh = Math.max(1f, cy + my - t), rr = Math.min(conf.frameR * u, Math.min(hw, hh));
        final boolean soft = f >= 1.5f;
        final int rings = soft ? FR_RINGS : 1, per = 4 * (FR_SEG + 1), nv = (rings + 2) * per;
        if (frameV == null) {
            frameV = java.nio.ByteBuffer.allocateDirect((FR_RINGS + 2) * per * 3 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
            frameI = java.nio.ByteBuffer.allocateDirect((FR_RINGS + 1) * per * 6 * 2).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer();
        }
        float[] v = new float[nv * 3];
        int o = 0;
        for (int ring = -1; ring <= rings; ring++) {
            // 第 ring 圈：離黑框內緣往內 d 的等距線（圓角跟著縮小，縮到 0 之後就是直角）
            float k = Math.max(0, ring) / (float) rings;
            float d = soft ? f * k : k - 0.5f;
            d = Math.min(d, Math.min(hw, hh) - 0.5f);
            float a = 1f - k;
            if (soft) a = a * a * (3f - 2f * a);
            float rad = Math.max(0f, rr - d), ex = hw - d - rad, ey = hh - d - rad;
            for (int q = 0; q < 4; q++) {                 // 左上、右上、右下、左下，順時針
                float sx = q == 0 || q == 3 ? -1f : 1f, sy = q < 2 ? -1f : 1f;
                for (int i = 0; i <= FR_SEG; i++) {
                    if (ring < 0) {                       // 最外一圈：畫面的角
                        v[o++] = sx < 0f ? -mx : W + mx;
                        v[o++] = sy < 0f ? -my : H + my;
                        v[o++] = 1f;
                        continue;
                    }
                    double an = Math.PI + (q + i / (double) FR_SEG) * Math.PI * 0.5;
                    v[o++] = cx + sx * ex + rad * (float) Math.cos(an);
                    v[o++] = cy + sy * ey + rad * (float) Math.sin(an);
                    v[o++] = a;
                }
            }
        }
        short[] idx = new short[(rings + 1) * per * 6];
        int n = 0;
        for (int ring = 0; ring <= rings; ring++) {
            int a0 = ring * per, b0 = a0 + per;
            for (int i = 0; i < per; i++) {
                int i1 = (i + 1) % per;
                idx[n++] = (short) (a0 + i);
                idx[n++] = (short) (a0 + i1);
                idx[n++] = (short) (b0 + i);
                idx[n++] = (short) (a0 + i1);
                idx[n++] = (short) (b0 + i1);
                idx[n++] = (short) (b0 + i);
            }
        }
        frameV.position(0);
        frameV.put(v).position(0);
        frameI.position(0);
        frameI.put(idx, 0, n).position(0);
        frameN = n;
    }

    /** 常用列的圖卡（會左右捲動，畫在黑框底下）：焦點那一張最後畫，蓋在鄰居上面。 */
    private void drawDock(float al) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < dock.size(); i++) {
                boolean foc = zone == DOCK && i == dockSel;
                if (foc != (pass == 1)) continue;
                Item it = dockItems.get(i);
                if (it.x > DW + mx / u || it.x + it.w < -mx / u) continue;      // 比 16:9 寬的畫面：排到真正的畫面邊緣才不畫
                tile(dock.get(i), it, al * reveal(i));
            }
        }
    }

    /** 新聞輪播：每 TICK_SEC 秒換下一則；換的時候先淡出再換字。沒開或還沒抓到就整列不見。 */
    private void tickStep(float dt) {
        News.Item[] a = conf.newsBar && news != null ? news.items : null;
        if (a == null || a.length == 0) {
            tickCur = null;
            if (conf.newsBar) {                      // 還沒抓到：鈕照樣在（它現在是唯一的新聞入口），字先寫狀態
                tickSrc.set("");
                tickTitle.set(online ? "新聞讀取中…" : "離線，無法取得新聞");
                tickA = Math.min(1f, tickA + dt / TICK_FADE);
            } else tickA = 0f;
            return;
        }
        tickT += dt;
        // 停多久：固定秒數，或照這一則標題佔一整行（640dp）的比例，在最短和最長之間
        float sec = !conf.newsDyn ? conf.newsSec
                : conf.newsMin + (conf.newsMax - conf.newsMin) * Math.max(0f, Math.min(1f, tickTitle.w / 640f));
        boolean swap = tickCur == null || tickT >= sec;
        if (swap && (tickCur == null || tickA <= 0f)) {
            if (tickCur != null) tickN++;
            tickCur = a[tickN % a.length];
            News.Src s = News.SRC[tickCur.src];
            tickSrc.set(s.country + "・" + s.name);
            tickTitle.maxW = 640f;
            tickTitle.set(tickCur.tag.isEmpty() ? tickCur.title : "【" + tickCur.tag + "】" + tickCur.title);
            tickTitle.dirty = true;
            tickT = 0f;
            swap = false;
            tickIn = true;
        }
        boolean focused = zone == TOP && topSel == 5;         // 選在上面時不換，免得按下去是另一則
        if (focused) tickT = Math.min(tickT, sec - 1f);
        if (swap && !focused) tickIn = false;          // 開始淡出：留在原位淡掉
        tickA = Math.max(0f, Math.min(1f, tickA + (swap && !focused ? -dt : dt) / TICK_FADE));
    }

    private void drawHome(float al) {
        if (tickI.w > 0f) {
            if (tickI.fa >= 0.02f) {
                // 不用 round()：它在沒焦點時會補一片霧面圓底，淡出到一半反而變實、最後才突然不見；這顆跟資訊列箭頭一樣只有玻璃跟著焦點淡入淡出
                r.glass(tickG);
                shade(tickI, al * tickI.fa);
                icon(newsTex, tickI, al * tickI.fa);
            }
            float te = 1f - tickA, ty = tickI.y + tickI.h * 0.5f - (tickIn ? te * te * 9f : 0f), tx = Geek.X, ta = al * tickA;
            text(tickSrc, tx, ty - tickSrc.h * 0.5f + 1f, ta * 0.6f);
            text(tickTitle, tx + (tickSrc.w > 0f ? tickSrc.w + 12f : 0f), ty - tickTitle.h * 0.5f, ta * 0.92f);
        }
        // 時鐘
        r.glass(clockG);
        float ox = clockI.cx() - clockI.w * 0.5f, oy = clockI.cy() - clockI.h * 0.5f;
        text(time, ox + 18f, oy + 2f, al);
        if (!quakeUp) text(ampm, ox + 18f + time.w + 12f, oy + 59f, al * 0.86f);
        text(qClock, ox + 18f + time.w + 22f, oy + 60f, al * 0.8f);
        text(date, ox + 21f, oy + 104f, al * 0.86f);
        textC(tagTxt, ox + 21f + date.w + 16f, oy + 107f, al, 1f, 0.85f, 0.6f);
        text(lunarTxt, ox + 21f, oy + 130f, al * 0.6f);
        // 天氣
        r.glass(weatherG);
        ox = weatherI.cx() + weatherI.w * 0.5f - 20f;
        oy = weatherI.cy() - weatherI.h * 0.5f;
        text(temp, ox - temp.w, oy + 8f, al);
        if (wxTex != null) spr(wxTex, ox - temp.w - 60f, oy + 14f, 52f, 52f, al);
        text(cond, ox - cond.w, oy + 72f, al * 0.9f);
        text(city, ox - city.w, oy + 96f, al * 0.62f);
        if (hintStrong) textC(hintTxt, ox - hintTxt.w, oy + 120f, al, 1f, 0.85f, 0.6f);
        else text(hintTxt, ox - hintTxt.w, oy + 120f, al * 0.5f);
        // 訊號源
        if (!sources.isEmpty()) {
            text(srcLabel, DOCK_X - srcScroll.x, SRC_Y + 12f, al * 0.5f);
            for (int i = 0; i < sources.size(); i++) {
                Item it = srcItems.get(i);
                if (it.fa < 0.98f) frost(pillTex[i], it.x, it.y, it.w, it.h, al * (1f - it.fa));
                if (it.fa >= 0.02f) {
                    r.glass(srcG[i]);
                    shade(it, 0f);
                }
                Txt nm = srcName.get(i), tg = srcTag.get(i);
                float x0 = it.cx() - (24f + nm.w + (tg.w > 0f ? tg.w + 8f : 0f)) * 0.5f, cy = it.cy();
                if (srcIcon[i] != null && srcIcon[i].epoch == r.epoch) spr(srcIcon[i], x0, cy - 9f, 18f, 18f, al * (0.7f + 0.3f * it.fa));
                x0 += 24f;
                text(nm, x0, cy - nm.h * 0.5f, al * (0.82f + 0.18f * it.fa));
                text(tg, x0 + nm.w + 8f, cy - tg.h * 0.5f + 1f, al * 0.55f);
            }
        }
        // 圓形按鈕
        round(netG, netI, al);
        icon(wifiTex, netI, al);
        round(gearG, gearI, al);
        round(rocketG, rocketI, al);
        icon(rocketTex, rocketI, al);
        if (barA > 0.003f && geekTex != null) {
            if (geekMask == null || geekMask.epoch != r.epoch || geekMaskMode != barTexMode || barMaskDirty) {      // 每個模式、每批資料的卡片寬度不一樣
                barMaskDirty = false;
                r.free(geekMask);
                geekMaskMode = barTexMode;
                Bitmap gb = Bitmap.createBitmap(Math.round(Geek.W * u), Math.round(Geek.H * u), Bitmap.Config.ARGB_8888);
                Canvas gc = new Canvas(gb);
                Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
                android.graphics.RectF gr = new android.graphics.RectF();
                for (int i = 0; i < barN; i++) {
                    gr.set(barX[i] * u + u * 0.6f, u * 0.6f, (barX[i] + barW[i]) * u - u * 0.6f, Geek.H * u - u * 0.6f);
                    gp.setStyle(Paint.Style.FILL);
                    gp.setColor(MASK_FILL);
                    gc.drawRoundRect(gr, 16f * u, 16f * u, gp);
                    gp.setStyle(Paint.Style.STROKE);
                    gp.setStrokeWidth(u * 0.8f);
                    gp.setColor(MASK_RIM);
                    gc.drawRoundRect(gr, 16f * u, 16f * u, gp);
                }
                geekMask = r.tex(gb);
                gb.recycle();
            }
            // 換類型：自動輪播是舊的往下沉 14dp 淡出、新的在原位淡入；
            // 手動按左右是橫的——按右：舊的往左滑出去、新的從右邊滑進來（按左相反）
            boolean old = barTexMode != barMode();
            float ba = barA * barA * (3f - 2f * barA), by = old && barDir == 0 ? (1f - ba) * 14f : 0f;
            float bx = barDir * (1f - ba) * 26f * (old ? -1f : 1f);
            frost(geekMask, Geek.X + bx, Geek.Y + by, Geek.W, Geek.H, al * ba);
            spr(geekTex, Geek.X + bx, Geek.Y + by, Geek.W, Geek.H, al * ba);
            if (barL.fa >= 0.02f) {
                if (chevL == null || chevL.epoch != r.epoch) {
                    int cn = Math.round(ARROW * u);
                    chevL = chevron(cn, -1);
                    chevR = chevron(cn, 1);
                }
                r.glass(barLG);
                shade(barL, al);
                r.glass(barRG);
                shade(barR, al);
                icon(chevL, barL, al * ba * barL.fa);
                icon(chevR, barR, al * ba * barR.fa);
            }
        }
        icon(gearTex, gearI, al);
        if (zone == DOCK && dockSel < dock.size()) {
            prep(appName);
            Item it = dockItems.get(dockSel);
            float cx = Math.max(16f + appName.w * 0.5f, Math.min(DW - 16f - appName.w * 0.5f, it.x + it.w * 0.5f));
            text(appName, cx - appName.w * 0.5f, 398f, al * it.fa);
        }
        // 底下的提示：常用列是空的時候說明怎麼加
        hint.set(moving ? "◀ ▶　移動位置　　確定：放好" : dock.isEmpty() && revealT > 0.5f ? "︾　所有 App（長按 App 可加入常用）" : "︾　所有 App");
        if (zone == DOCK || zone == BAR || dock.isEmpty()) {
            prep(hint);
            text(hint, DW * 0.5f - hint.w * 0.5f, barMode() != 0 ? 516f : 498f, al * 0.6f);       // 技術宅模式：讓位給儀表列
        }
    }

    private GlassRenderer.Tex chevron(int n, int dir) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(n * 0.085f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(0xFFFFFFFF);
        android.graphics.Path q = new android.graphics.Path();
        float cx = n * 0.5f + dir * n * 0.03f, a = n * 0.11f, h = n * 0.2f;
        q.moveTo(cx - dir * a, n * 0.5f - h);
        q.lineTo(cx + dir * a, n * 0.5f);
        q.lineTo(cx - dir * a, n * 0.5f + h);
        c.drawPath(q, p);
        GlassRenderer.Tex t = r.tex(b);
        b.recycle();
        return t;
    }

    /** 面板開著時圓形按鈕的玻璃也要跟著暗下來（玻璃本身不吃壓暗）。 */
    private GlassRenderer.Tex roundTex;

    /** 圓鈕的底：沒選中是烘好的霧面圓片，選中才換成真玻璃（中間交叉淡入）。 */
    private void round(GlassRenderer.Glass g, Item it, float al) {
        float s = it.w * it.s.x;
        if (it.fa < 0.98f) frost(roundTex, it.cx() - s * 0.5f, it.cy() - s * 0.5f, s, s, al * (1f - it.fa));
        if (it.fa >= 0.02f) {
            r.glass(g);
            shade(it, al);
        }
    }

    private void shade(Item it, float al) {
        if (dimK > 0.995f) return;
        float s = it.w * it.s.x;
        r.sprite(discTex, (it.cx() - s * 0.5f) * u, (it.cy() - s * 0.5f) * u, s * u, s * u, 0f, 0f, 0f, (1f - dimK) * al);
    }

    private void icon(GlassRenderer.Tex t, Item it, float al) {
        float s = it.w * it.s.x;
        spr(t, it.cx() - s * 0.5f, it.cy() - s * 0.5f, s, s, al * (0.78f + 0.22f * it.fa));
    }

    private void tile(Apps.App a, Item it, float al) {
        if (a == addApp || a == sysToggle) {          // 不是 App 的磚：霧面貼片＋一個符號
            float w = it.w * it.s.x, h = it.h * it.s.x, x = it.cx() - w * 0.5f, y = it.cy() - h * 0.5f;
            frost(tileMask, x, y, w, h, al);
            spr(a == addApp ? addTex : sysLoading ? dotsTex : sysApps != null ? minusTex : plusTex, x, y, w, h, al * (0.8f + 0.2f * it.fa));
            if (it.fa > 0.01f) {
                float p = 4f * w / TILE_W;
                spr(ringTex, x - p, y - p, w + 2f * p, h + 2f * p, al * it.fa);
            }
            return;
        }
        if (a.tex == null || a.tex.epoch != r.epoch) {
            if (a.tile == null) return;
            a.tex = r.tex(a.tile);
        }
        float w = it.w * it.s.x, h = it.h * it.s.x, x = it.cx() - w * 0.5f, y = it.cy() - h * 0.5f;
        spr(a.tex, x, y, w, h, al);
        if (it.fa > 0.01f) {
            float p = 4f * w / TILE_W;
            spr(ringTex, x - p, y - p, w + 2f * p, h + 2f * p, al * it.fa);
        }
    }

    private void drawDrawer() {
        float open = drawerS.x, al = Math.min(1f, open * 1.6f), dy = (1f - open) * (DR_H + 24f);
        // 上方狀態列
        float st = smooth(open);
        prep(sTime);
        prep(sDate);
        prep(sWeather);
        text(sTime, GRID_X, 28f, st);
        text(sDate, GRID_X + sTime.w + 14f, 51f, st * 0.8f);
        text(sWeather, DW - GRID_X - sWeather.w, 51f, st * 0.8f);

        r.glass(drawerG);
        if (dimK < 0.995f) {      // 抽屜開著又開面板（App 的選單）：抽屜的玻璃補上壓暗，圓角的兩個小方塊不補
            float rd = drawerG.r[0], x0 = DR_X * u, y0 = (DR_TOP + dy) * u, w0 = DR_W * u;
            r.fill(x0 + rd, y0, w0 - 2f * rd, rd, 0f, 0f, 0f, (1f - dimK) * al);
            r.fill(x0, y0 + rd, w0, H + my - y0 - rd, 0f, 0f, 0f, (1f - dimK) * al);
        }
        prep(drTitle);
        prep(drCount);
        prep(drHint);
        text(drTitle, GRID_X, DR_TOP + 20f + dy, al);
        text(drCount, GRID_X + drTitle.w + 12f, DR_TOP + 28f + dy, al * 0.6f);
        text(drHint, DW - GRID_X - drHint.w, DR_TOP + 28f + dy, al * 0.5f);

        float clipTop = DR_TOP + 54f + dy;
        r.clip(DR_X * u, clipTop * u, DR_W * u, (DH - clipTop) * u + my);
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < grid.size(); i++) {
                boolean foc = zone == DRAWER && i == gridSel;
                if (foc != (pass == 1)) continue;
                Item it = gridItems.get(i);
                if (it.y + PITCH_Y < clipTop || it.y > DH + my / u) continue;
                // 捲到上緣的那一列淡出
                float fade = Math.max(0f, Math.min(1f, (it.y - (GRID_Y + dy - PITCH_Y * 0.45f)) / (PITCH_Y * 0.45f)));
                Apps.App a = grid.get(i);
                tile(a, it, al * fade);
                prep(a.name);
                text(a.name, it.cx() - a.name.w * 0.5f, it.y + CELL_H + 7f + (it.s.x - 1f) * CELL_H * 0.5f, al * fade * (0.72f + 0.28f * it.fa));
            }
        }
        r.clip(0, 0, 0, 0);
    }

    private void drawPanel() {
        float open = panelS.x, al = Math.min(1f, open * 1.6f), px = (1f - open) * (PW + 30f);
        r.glass(panelG);
        if (shown != null && !shown.rows.isEmpty()) {
            spr(hlTex, PX + px + 10f, PY + hlY.x, PW - 20f, ROW_H, al * 0.15f);
        }
        if (panelTex != null) spr(panelTex, PX + px, PY, PW, PH, al * (0.35f + 0.65f * contentA));
    }

    // 霧面貼片的遮罩顏色：不透明，紅色＝白霧的量（內部 18%、邊線 31%）
    private static final int MASK_FILL = 0xFF2E2E2E, MASK_RIM = 0xFF505050;
    private GlassRenderer.Tex geekMask;
    private int geekMaskMode;

    /** 霧面貼片（dp）：沒選中的膠囊、圓鈕、技術宅卡片共用的材質，跟「按鈕」那組玻璃的霧面設定。 */
    private void frost(GlassRenderer.Tex mask, float x, float y, float w, float h, float a) {
        r.frost(mask, Conf.BUTTON, x * u, y * u, w * u, h * u, 0.86f * dimK, a);
    }

    private void spr(GlassRenderer.Tex t, float x, float y, float w, float h, float a) {
        r.sprite(t, x * u, y * u, w * u, h * u, dimK, dimK, dimK, a);
    }

    // ---------------------------------------------------------------- 文字與圖示

    private void prep(Txt t) {
        if (!t.dirty && (t.tex == null || t.tex.epoch == r.epoch)) return;
        t.dirty = false;
        paint.setTypeface(faces[t.face]);
        paint.setTextSize(t.size * u);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setColor(0xFFFFFFFF);
        String s = t.s;
        if (t.maxW > 0f) s = TextUtils.ellipsize(s, paint, t.maxW * u, TextUtils.TruncateAt.END).toString();
        if (s.isEmpty()) {
            t.w = 0f;
            r.free(t.tex);
            t.tex = null;
            return;
        }
        Paint.FontMetrics fm = paint.getFontMetrics();
        float tw = paint.measureText(s), th = fm.descent - fm.ascent;
        int pad = (int) Math.ceil(4f * u);
        Bitmap b = Bitmap.createBitmap((int) Math.ceil(tw) + 2 * pad, (int) Math.ceil(th) + 2 * pad, Bitmap.Config.ARGB_8888);
        if (t.shadow) paint.setShadowLayer(2.2f * u, 0f, 0.8f * u, 0x66000000);
        new Canvas(b).drawText(s, pad, pad - fm.ascent, paint);
        paint.clearShadowLayer();
        if (t.tex == null) t.tex = r.tex(b);
        else r.upload(t.tex, b);
        b.recycle();
        t.w = tw / u;
        t.h = th / u;
        t.pad = pad;
    }

    /** 畫一段文字：(x, y) 是字的左上角（dp）。 */
    private final Spring fullKick = new Spring(300f, 0.5f);

    private void textC(Txt t, float x, float y, float a, float cr, float cg, float cb) {
        prep(t);
        if (t.tex == null) return;
        r.sprite(t.tex, x * u - t.pad, y * u - t.pad, t.tex.w, t.tex.h, cr * dimK, cg * dimK, cb * dimK, a);
    }

    /** 主畫面天氣塊的圖示。 */
    private void bakeWx() {
        wxDirty = false;
        r.free(wxTex);
        wxTex = null;
        if (now == null) return;
        int n = Math.round(52f * u);
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Screens.icon(new Canvas(b), Weather.kind(now.code), now.isDay, n * 0.5f, n * 0.5f, n * 0.92f, 255);
        wxTex = r.tex(b);
        b.recycle();
    }

    private void text(Txt t, float x, float y, float a) {
        prep(t);
        if (t.tex == null) return;
        r.sprite(t.tex, x * u - t.pad, y * u - t.pad, t.tex.w, t.tex.h, dimK, dimK, dimK, a);
    }

    /** 一張磚大小的貼圖：中間一個大符號，下面可以再一行小字。 */
    private GlassRenderer.Tex glyph(String big, String small, int tw, int th) {
        Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        paint.clearShadowLayer();
        ct(c, big, TILE_W * 0.5f, small == null ? TILE_H * 0.5f - 19f : 12f, small == null ? 28f : 26f, 2, 0xFFFFFFFF, Paint.Align.CENTER, 0f);
        if (small != null) ct(c, small, TILE_W * 0.5f, 52f, 13f, 0, 0xD9FFFFFF, Paint.Align.CENTER, 0f);
        GlassRenderer.Tex t = r.tex(b);
        b.recycle();
        return t;
    }

    /** 固定的小圖：焦點外框、面板的亮條、圖示。GL 環境重建或解析度變了就重畫。 */
    private void bake() {
        bakedEpoch = r.epoch;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 圖卡的焦點外框：對角漸層的細亮邊＋左上角的反光
        int pad = Math.round(4f * u), tw = Math.round(TILE_W * u), th = Math.round(TILE_H * u);
        Bitmap b = Bitmap.createBitmap(tw + 2 * pad, th + 2 * pad, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        RectF q = new RectF(pad, pad, pad + tw, pad + th);
        float rad = 18f * u;
        p.setShader(new LinearGradient(q.left, q.top, q.left + tw * 0.38f, q.top + th * 0.6f, 0x29FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(q, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f * u);
        p.setShader(new LinearGradient(q.left, q.top, q.right, q.bottom, new int[]{0xF2FFFFFF, 0x4DFFFFFF, 0x38FFFFFF, 0x9EFFFFFF},
                new float[]{0f, 0.38f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        q.inset(-0.8f * u, -0.8f * u);
        c.drawRoundRect(q, rad + 0.8f * u, rad + 0.8f * u, p);
        ringTex = r.tex(b);
        b.recycle();
        // 「加入常用」「顯示系統應用」兩張磚：霧面的遮罩與上面的符號
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        c = new Canvas(b);
        q.set(u * 0.6f, u * 0.6f, tw - u * 0.6f, th - u * 0.6f);
        p.setColor(MASK_FILL);
        c.drawRoundRect(q, rad, rad, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(u * 0.8f);
        p.setColor(MASK_RIM);
        c.drawRoundRect(q, rad, rad, p);
        tileMask = r.tex(b);
        b.recycle();
        plusTex = glyph("＋", null, tw, th);
        minusTex = glyph("－", null, tw, th);
        dotsTex = glyph("…", null, tw, th);
        addTex = glyph("＋", "加入常用", tw, th);
        // 面板的亮條
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        b = Bitmap.createBitmap(Math.round((PW - 20f) * u), Math.round(ROW_H * u), Bitmap.Config.ARGB_8888);
        new Canvas(b).drawRoundRect(new RectF(0, 2f * u, b.getWidth(), b.getHeight() - 2f * u), 14f * u, 14f * u, p);
        hlTex = r.tex(b);
        b.recycle();
        // 圓形按鈕的壓暗
        b = Bitmap.createBitmap(Math.round(44f * u), Math.round(44f * u), Bitmap.Config.ARGB_8888);
        new Canvas(b).drawCircle(b.getWidth() * 0.5f, b.getWidth() * 0.5f, b.getWidth() * 0.5f, p);
        discTex = r.tex(b);
        b.recycle();
        // 全頁的「返回」膠囊
        b = Bitmap.createBitmap(Math.round(BK_W * u), Math.round(BK_H * u), Bitmap.Config.ARGB_8888);
        new Canvas(b).drawRoundRect(new RectF(0, 0, b.getWidth(), b.getHeight()), b.getHeight() * 0.5f, b.getHeight() * 0.5f, p);
        backTex = r.tex(b);
        b.recycle();
        // 齒輪
        int n = Math.round(44f * u);
        float m = n * 0.5f;
        b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        c = new Canvas(b);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(3.4f * u);
        for (int i = 0; i < 8; i++) {
            double an = i * Math.PI / 4;
            float cs = (float) Math.cos(an), sn = (float) Math.sin(an);
            c.drawLine(m + cs * 7.2f * u, m + sn * 7.2f * u, m + cs * 9.6f * u, m + sn * 9.6f * u, p);
        }
        p.setStrokeWidth(2.6f * u);
        c.drawCircle(m, m, 6.4f * u, p);
        p.setStrokeWidth(1.8f * u);
        c.drawCircle(m, m, 2.4f * u, p);
        gearTex = r.tex(b);
        b.recycle();
        // 網路（Wi-Fi 的三道弧）
        b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        c = new Canvas(b);
        p.setStrokeWidth(2.2f * u);
        float by = m + 7f * u;
        for (int i = 1; i <= 3; i++) {
            float rr = i * 5.2f * u;
            c.drawArc(new RectF(m - rr, by - rr, m + rr, by + rr), -135f, 90f, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(m, by - 0.6f * u, 1.7f * u, p);
        wifiTex = r.tex(b);
        b.recycle();
    }
}
