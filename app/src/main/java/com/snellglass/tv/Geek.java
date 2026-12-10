package com.snellglass.tv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.NetworkInfo;
import android.net.RouteInfo;
import android.net.TrafficStats;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.StatFs;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Locale;

/**
 * 技術宅模式的儀表列：CPU、GPU、記憶體、網路、系統五張卡，每秒更新一次。
 *
 * 取樣（讀檔、量延遲）和畫圖都在自己的執行緒，畫成一張長條貼圖；繪圖執行緒只在有新的一張時上傳、平常就是貼一張圖。
 * 卡片的底是烘在同一張圖裡的霧面，不是真玻璃——149 上每一片真玻璃每格要多 3ms，五張卡會把主畫面拖到 40 格以下。
 * 出狀況時只把數字變成暖金色，不加文字。
 */
final class Geek {
    static final float X = 48f, Y = 434f, W = 864f, H = 62f, GAP = 8f;
    /** 五張卡片的寬度比例，每個模式照自己的內容分（每列加起來都是 5.75）：[0] 技術宅、[1] 金融圈、[2] 氣象通。 */
    private static final float[][] WEIGHT = {
            {1.2f, 1f, 1f, 1.3f, 1.25f},          // CPU、GPU、記憶體、網路、系統
            {1.05f, 0.9f, 1f, 1.8f, 1f},          // 加權、台指期、匯率＋美股、開收盤＋除息（要列好幾檔，最寬）、加密貨幣
            {1.2f, 0.85f, 1f, 1f, 1.7f}};         // 降雨、紫外線、日出日落、體感、特報（整句文字，最寬）

    private static float[] weight(int mode) {
        return WEIGHT[mode == FINANCE ? 1 : mode == WEATHER ? 2 : 0];
    }

    private static final int WHITE = 0xFFFFFFFF, SOFT = 0xD9FFFFFF, FAINT = 0x99FFFFFF, GOLD = 0xFFFFD99A;
    private static final int N = 60;
    /** 資訊列的模式（和 Conf.mode 同號）。 */
    static final int GEEK = 1, FINANCE = 2, WEATHER = 3, LIFE = 5, ARTS = 6;
    /** 一列最多幾張卡片。 */
    static final int MAXC = 6;
    volatile int mode = GEEK;
    volatile Weather.Now wx;
    volatile String city = "taipei";
    final Feeds feeds = new Feeds();
    final Finance fin = new Finance();
    /** 生活資料（和設定裡的災防假頁共用同一份，Launcher 給的）。 */
    volatile Life life = new Life();
    /** 藝文資料（和藝文頁共用同一份，Launcher 給的）。 */
    volatile Arts arts;
    /** 輪播排了哪些模式（第 m 個位元）：這些的資料先抓著，輪到時不用從「讀取中」開始。 */
    volatile int warm;
    private long infoKey = -1;

    private final MainActivity act;
    private final Typeface[] faces;
    // 繪圖執行緒寫、取樣執行緒讀
    volatile long touched;
    volatile boolean hold;
    volatile int fps, bgDiv = 1;
    volatile float frameMs, u = 2f;
    volatile String gpuName = "";
    // 取樣執行緒寫、繪圖執行緒讀（換圖要拿 lock）
    final Object lock = new Object();
    Bitmap front;
    /** front 畫的是哪個模式（拿 lock 讀）：換模式時主畫面等到對的那一張才換上去。 */
    int frontMode;
    /** front 那一張的卡片數、每張的左緣與寬度（dp；拿 lock 讀）：卡片的霧面底照這個畫。 */
    int frontN = 5;
    final float[] frontX = new float[MAXC], frontW = new float[MAXC];
    volatile int seq;
    private final Object wake = new Object();
    private boolean poked;
    private int painted, painting;
    private Bitmap back;
    private Thread sampler, pinger;

    final float[] hCpu = new float[N], hFps = new float[N], hPing = new float[N], hDown = new float[N], hUp = new float[N], hSelf = new float[N];
    /** 琉璃自己這個程序用掉的 CPU（佔全部核心的百分比）：這個數字任何電視都讀得到。 */
    volatile float self;
    private long selfCpu = -1, selfAt;
    private volatile int hn;

    /** 一條歷史線照時間排好的副本（舊到新），給詳細頁畫大圖。 */
    float[] hist(float[] h) {
        int n0 = hn, n = Math.min(n0, N);
        float[] o = new float[n];
        for (int i = 0; i < n; i++) o[i] = h[(n0 - n + i) % N];
        return o;
    }
    private long pIdle = -1, pTotal;
    private final long[][] pCore = new long[8][2];
    final float[] core = new float[8];
    volatile int cores;
    volatile float cpu, ghz, gpu = -1f;
    volatile boolean cpuByFreq;
    private long rx = -1, tx, netAt;
    volatile float down, up;
    volatile float ping = -1f, gate = -1f, jitter;
    /** 量過至少一次了：還沒量之前 ping 是 −1，不能當成斷線。 */
    volatile boolean pinged;
    private volatile long offlineSince;
    private final float[] lastPing = new float[10];
    private int pingN;

    Geek(MainActivity act, Typeface[] faces) {
        this.act = act;
        this.faces = faces;
    }

    /** 繪圖執行緒每格叫：有人在看才取樣。 */
    void touch() {
        touched = SystemClock.uptimeMillis();
        if (sampler != null) return;
        sampler = new Thread(this::loop, "geek");
        sampler.setPriority(Thread.NORM_PRIORITY - 2);
        sampler.start();
        pinger = new Thread(this::pingLoop, "geek-ping");
        pinger.setPriority(Thread.MIN_PRIORITY);
        pinger.start();
    }

    private boolean watched() {
        return SystemClock.uptimeMillis() - touched < 1500;
    }

    /** 換模式時叫醒取樣執行緒：不等它睡完那一輪，新模式的第一張馬上畫。 */
    void poke() {
        synchronized (wake) {
            poked = true;
            wake.notifyAll();
        }
    }

    private void loop() {
        while (true) {
            try {
                int m = mode;
                synchronized (wake) {
                    if (!poked && m == painted) wake.wait(m == GEEK ? 1000 : 400);
                    poked = false;
                }
                m = mode;
                // 剛換模式：這一張一定要畫（即使面板開著、資料還沒變），否則主畫面只剩卡片的框
                boolean fresh = m != painted;
                // 沒人看（不在前景、不在主畫面）就不取樣；開關抽屜、面板的那一秒也不更新
                if (!watched()) {
                    Thread.sleep(300);
                    continue;
                }
                if (probe && m != GEEK) sample();          // 技術宅的詳細頁開著：資訊列雖然不是這一類，數字還是要更新
                else if (probe && hold && !fresh) sample();
                if (hold && !fresh) continue;
                int wm = warm | 1 << m;        // 輪播：排到的模式資料先抓著
                if ((wm >> FINANCE & 1) != 0) fin.touch();
                if ((wm >> LIFE & 1) != 0) life.touch();
                Arts ar = arts;
                int ci0 = Weather.index(city);
                if (ar != null && (wm >> ARTS & 1) != 0) {
                    float[] p0 = at;
                    ar.lat = p0 != null ? p0[0] : Weather.LAT[ci0];
                    ar.lon = p0 != null ? p0[1] : Weather.LON[ci0];
                    ar.cityName = Weather.NAMES[ci0];
                    ar.touch();
                }
                painting = m;
                if (m == GEEK) {
                    infoKey = -1;
                    sample();
                    paint();
                    painted = m;
                    continue;
                }
                // 其他模式：資料或分鐘變了才重畫
                int ci = Weather.index(city);
                float[] p1 = at;
                feeds.lat = p1 != null ? p1[0] : Weather.LAT[ci];
                feeds.lon = p1 != null ? p1[1] : Weather.LON[ci];
                feeds.cityName = Weather.NAMES[ci];
                feeds.mode = m;
                feeds.touch();
                Weather.Now w = wx;
                long key = System.currentTimeMillis() / 60000L * 31L + System.identityHashCode(w) * 7L + feeds.seq * 131L + fin.seq * 977L + m + Math.round(u * 100f) * 1009L
                        + life.seq * 499L + (ar == null ? 0 : ar.seq * 271L)
                        + (m == WEATHER && alertRoll ? ms() / ROLL_MS * 13L : m == FINANCE && divRoll ? ms() / DIV_MS * 13L
                        : m == LIFE || m == ARTS ? ms() / PAGE_MS * 13L : 0L);
                if (key == infoKey && !fresh) continue;
                infoKey = key;
                if (m == WEATHER) paintWeather(w);
                else if (m == LIFE) paintLife();
                else if (m == ARTS) paintArts();
                else paintFinance();
                painted = m;
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "geek", e);
            }
        }
    }

    private void pingLoop() {
        while (true) {
            try {
                Thread.sleep(2000);
                if (!watched() || (mode != GEEK && !probe)) continue;      // 技術宅的詳細頁開著時，資訊列不是這一類也要量
                float p = connectMs("1.1.1.1", 443, 1500);
                if (p >= 0f) {
                    lastPing[pingN++ % 10] = p;
                    int n = Math.min(pingN, 10);
                    float j = 0f;
                    for (int i = 1; i < n; i++) j += Math.abs(lastPing[i] - lastPing[i - 1]);
                    jitter = n > 1 ? j / (n - 1) : 0f;
                    offlineSince = 0;
                } else if (offlineSince == 0) offlineSince = SystemClock.elapsedRealtime();
                ping = p;
                pinged = true;
                String gw = gateway();
                gate = gw == null ? -1f : connectMs(gw, 53, 600);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    /** TCP 連線花的時間（毫秒）；對方拒絕連線也算有回應。連不上回 −1。 */
    private static float connectMs(String host, int port, int timeout) {
        long t0 = System.nanoTime();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeout);
            return (System.nanoTime() - t0) / 1e6f;
        } catch (java.net.ConnectException e) {
            return (System.nanoTime() - t0) / 1e6f;
        } catch (Throwable e) {
            return -1f;
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String gateway() {
        try {
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
            if (lp == null) return null;
            for (RouteInfo r : lp.getRoutes()) if (r.isDefaultRoute() && r.getGateway() instanceof java.net.Inet4Address) return r.getGateway().getHostAddress();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String line(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            return r.readLine();
        } catch (Throwable e) {
            return null;
        }
    }

    private static long num(String path) {
        try {
            String s = line(path);
            return s == null ? -1 : Long.parseLong(s.trim().split("[ %@]")[0]);
        } catch (Throwable e) {
            return -1;
        }
    }

    private long adbStatAt;

    /**
     * /proc/stat：先直接讀；讀不到（Android 8 以後一般 App 不給讀）而使用者之前允許過本機 ADB，就經 ADB 讀。
     * 只用已經允許的金鑰，不會跳出授權畫面；失敗就隔一分鐘再試。
     */
    private BufferedReader statReader() {
        try {
            return new BufferedReader(new FileReader("/proc/stat"));
        } catch (Throwable ignored) {
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < adbStatAt || !Adb.allowed(act)) return null;
        String out = Adb.procStat(act);
        if (out == null || !out.startsWith("cpu")) {
            adbStatAt = now + 60_000L;
            return null;
        }
        return new BufferedReader(new java.io.StringReader(out));
    }

    private void sample() {
        // CPU：/proc/stat 的差值；讀不到（Android 8 以後一般 App 不給讀）就用各核心目前頻率÷最高頻率
        cores = Math.min(8, Runtime.getRuntime().availableProcessors());
        boolean ok = false;
        try (BufferedReader r = statReader()) {
            String s;
            while (r != null && (s = r.readLine()) != null && s.startsWith("cpu")) {
                String[] p = s.trim().split("\\s+");
                long idle = Long.parseLong(p[4]) + Long.parseLong(p[5]), total = 0;
                for (int i = 1; i < p.length && i <= 8; i++) total += Long.parseLong(p[i]);
                if (p[0].equals("cpu")) {
                    if (pIdle >= 0 && total > pTotal) cpu = 100f * (1f - (float) (idle - pIdle) / (total - pTotal));
                    pIdle = idle;
                    pTotal = total;
                    ok = true;
                } else {
                    int k = Integer.parseInt(p[0].substring(3));
                    if (k < 8) {
                        if (pCore[k][1] > 0 && total > pCore[k][1]) core[k] = 100f * (1f - (float) (idle - pCore[k][0]) / (total - pCore[k][1]));
                        pCore[k][0] = idle;
                        pCore[k][1] = total;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        cpuByFreq = !ok;
        if (!ok) {
            float sum = 0f;
            int n = 0;
            for (int k = 0; k < cores; k++) {
                long cur = num("/sys/devices/system/cpu/cpu" + k + "/cpufreq/scaling_cur_freq"), max = num("/sys/devices/system/cpu/cpu" + k + "/cpufreq/cpuinfo_max_freq");
                core[k] = cur > 0 && max > 0 ? 100f * cur / max : 0f;
                if (cur > 0 && max > 0) {
                    sum += core[k];
                    n++;
                }
            }
            cpu = n > 0 ? sum / n : 0f;
        }
        long f0 = num("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq");
        ghz = f0 > 0 ? f0 / 1e6f : 0f;
        // GPU：有使用率的檔就讀，沒有就顯示格數
        gpu = -1f;
        for (String p : new String[]{"/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", "/sys/class/misc/mali0/device/utilization", "/sys/devices/platform/mali/utilization",
                "/sys/kernel/gpu/gpu_busy"}) {
            long v = num(p);
            if (v >= 0) {
                gpu = v > 100 ? v / 2.56f : v;
                break;
            }
        }
        // 網路流量
        long now = SystemClock.elapsedRealtime(), r = TrafficStats.getTotalRxBytes(), t = TrafficStats.getTotalTxBytes();
        if (rx >= 0 && now > netAt) {
            down = (r - rx) * 8f / 1e6f / ((now - netAt) / 1000f);
            up = (t - tx) * 8f / 1e6f / ((now - netAt) / 1000f);
        }
        rx = r;
        tx = t;
        netAt = now;
        long sc = android.os.Process.getElapsedCpuTime();
        if (selfCpu >= 0 && now > selfAt) self = Math.max(0f, Math.min(100f, 100f * (sc - selfCpu) / (float) (now - selfAt) / Math.max(1, cores)));
        selfCpu = sc;
        selfAt = now;
        hDown[hn % N] = down;
        hUp[hn % N] = up;
        hSelf[hn % N] = self;
        hCpu[hn % N] = cpu;
        hFps[hn % N] = fps;
        hPing[hn % N] = Math.max(0f, ping);
        hn++;
    }

    // ------------------------------------------------------------------ 畫

    private final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint TP = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF R = new RectF();
    private final Path path = new Path();
    private Canvas c;
    private float s;

    private float t(String str, float x, float top, float size, int face, int color, Paint.Align al, float maxW) {
        if (str == null || str.isEmpty()) return 0f;
        TP.setTypeface(faces[face]);
        TP.setTextSize(size * s);
        TP.setColor(color);
        TP.setTextAlign(al);
        if (maxW > 0f) str = TextUtils.ellipsize(str, TP, maxW * s, TextUtils.TruncateAt.END).toString();
        c.drawText(str, x * s, top * s - TP.getFontMetrics().ascent, TP);
        return TP.measureText(str) / s;
    }

    /** 卡片的抬頭、大數字＋單位；回傳大數字的右緣。 */
    private float head(float x, float w, String title, String sub, String big, String unit, boolean warn) {
        float tw = t(title, x + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
        t(sub, x + w - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, w - 30f - tw);
        float bw = t(big, x + 10f, 19f, 20f, 2, warn ? GOLD : WHITE, Paint.Align.LEFT, 0f);
        t(unit, x + 12f + bw, 31f, 10f, 0, FAINT, Paint.Align.LEFT, 0f);
        return x + 12f + bw;
    }

    /** 卡片背景的走勢線：跟 CPU／ping 那條一樣的細線，鋪滿整張卡的下半；漲跌用顏色淡淡分出來，昨收畫一條虛線當基準。 */
    private void trend(float x, float w, float[] h, double prev, int col) {
        if (h == null || h.length < 2) return;
        float lo = h[0], hi = h[0];
        for (float v : h) {
            lo = Math.min(lo, v);
            hi = Math.max(hi, v);
        }
        if (prev > 0) {
            lo = Math.min(lo, (float) prev);
            hi = Math.max(hi, (float) prev);
        }
        if (hi - lo < 1e-6f) return;
        final float top = 22f, bot = H - 5f, x0 = x + 6f, x1 = x + w - 6f;
        path.reset();
        for (int i = 0; i < h.length; i++) {
            float px = (x0 + (x1 - x0) * i / (h.length - 1)) * s, py = (bot - (bot - top) * (h[i] - lo) / (hi - lo)) * s;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(1.1f * s);
        P.setColor(col & 0xFFFFFF | 0x48000000);
        c.drawPath(path, P);
        path.lineTo(x1 * s, bot * s);
        path.lineTo(x0 * s, bot * s);
        path.close();
        P.setStyle(Paint.Style.FILL);
        P.setColor(col & 0xFFFFFF | 0x12000000);
        c.drawPath(path, P);
        if (prev > 0) {
            float py = (bot - (bot - top) * ((float) prev - lo) / (hi - lo)) * s;
            P.setColor(0x30FFFFFF);
            for (float px = x0; px < x1; px += 6f) c.drawRect(px * s, py, (px + 3f) * s, py + 0.6f * s, P);
        }
    }

    /** 焦點停在資訊列上的時候卡片裡不翻頁：翻頁用的時間停在那一刻。 */
    volatile long freezeAt;
    /** 技術宅的詳細頁開著。 */
    volatile boolean probe;
    /** 目前地點的 {緯度, 經度}（選了鄉鎮就是鄉鎮的）；null＝用縣市的。 */
    volatile float[] at;
    /** 設定的鄉鎮（空字串＝全區）。 */
    volatile String town = "";
    /** 生活通現在有沒有畫災防假那張卡。 */
    volatile boolean lifeOff;

    private long ms() {
        long f = freezeAt;
        return f != 0 ? f : System.currentTimeMillis();
    }

    private void spark(float x, float w, float[] h, float lo, float hi) {
        int n = Math.min(hn, N);
        if (n < 2) return;
        path.reset();
        for (int i = 0; i < n; i++) {
            float v = h[(hn - n + i) % N], k = Math.max(0f, Math.min(1f, (v - lo) / (hi - lo)));
            float px = (x + 6f + (w - 12f) * i / (N - 1)) * s, py = (H - 4f - 22f * k) * s;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(1.1f * s);
        P.setColor(0x55FFFFFF);
        c.drawPath(path, P);
        P.setStyle(Paint.Style.FILL);
    }

    private static String gb(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private final float[] cx = new float[MAXC], cw = new float[MAXC];
    private int cn = 5;

    /** 開一張空白的圖準備畫五張卡片的內容（卡片的底由主畫面用霧面貼片畫，和沒選中的訊號源膠囊同一種材質）。 */
    private Bitmap begin() {
        float[] w = weight(painting);
        return begin(w, 5);
    }

    /** 卡片照 [order] 的順序由左排到右（order[第幾格]＝原本第幾張）；畫的程式照舊用原本的編號，位置在這裡換好。 */
    private Bitmap begin(int[] order) {
        float[] w = weight(painting), want = new float[5];
        for (int k = 0; k < 5; k++) want[k] = w[order[k]];
        Bitmap b = begin(want, 5);
        float[] x = cx.clone(), ww = cw.clone();
        for (int k = 0; k < 5; k++) {
            cx[order[k]] = x[k];
            cw[order[k]] = ww[k];
        }
        return b;
    }

    /** [want]：每張卡片想要的寬度（任何單位，只看比例）；整列的寬度固定，照比例分給 [n] 張。 */
    private Bitmap begin(float[] want, int n) {
        s = u;
        int bw = Math.round(W * s), bh = Math.round(H * s);
        Bitmap b = back;
        if (b == null || b.getWidth() != bw || b.getHeight() != bh) b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        else b.eraseColor(0);
        c = new Canvas(b);
        float sum = 0f, x = 0f;
        for (int i = 0; i < n; i++) sum += want[i];
        cn = n;
        for (int i = 0; i < n; i++) {
            cx[i] = x;
            cw[i] = (W - GAP * (n - 1)) * want[i] / sum;
            x += cw[i] + GAP;
        }
        return b;
    }

    private void commit(Bitmap b) {
        synchronized (lock) {
            back = front;
            front = b;
            frontMode = painting;
            frontN = cn;
            System.arraycopy(cx, 0, frontX, 0, cn);
            System.arraycopy(cw, 0, frontW, 0, cn);
            // 交出去的位置一律由左到右排好（卡片順序可能換過）：點擊要靠它判斷是第幾張
            for (int i = 1; i < cn; i++) for (int j = i; j > 0 && frontX[j] < frontX[j - 1]; j--) {
                float tx = frontX[j], tw = frontW[j];
                frontX[j] = frontX[j - 1];
                frontW[j] = frontW[j - 1];
                frontX[j - 1] = tx;
                frontW[j - 1] = tw;
            }
            seq++;
        }
    }

    private void line(String str, int i, int color, float rightPad) {
        t(str, cx[i] + 10f, 46f, 9f, 0, color, Paint.Align.LEFT, cw[i] - 20f - rightPad);
    }

    // ------------------------------------------------------------------ 金融圈（只顯示指標，不做任何建議）

    /** 台灣習慣：漲紅、跌綠。 */
    private static final int UP = 0xFFFF7B72, DOWN = 0xFF6FD68F;

    private static int tone(double v) {
        return v > 0 ? UP : v < 0 ? DOWN : SOFT;
    }

    private static String sgn(double v, int dec) {
        return (v > 0 ? "+" : v < 0 ? "−" : "") + String.format(Locale.US, "%,." + dec + "f", Math.abs(v));
    }

    private static String chg(Finance.Q q, int dec) {
        return sgn(q.diff(), dec) + "（" + sgn(q.pct(), 2) + "%）";
    }

    /** 右側一小列：名稱＋漲跌幅。 */
    private void mini(int i, float top, String name, Finance.Q q) {
        float w = q == null ? t("—", cx[i] + cw[i] - 10f, top, 9.5f, 1, FAINT, Paint.Align.RIGHT, 0f)
                : t(sgn(q.pct(), 2) + "%", cx[i] + cw[i] - 10f, top, 9.5f, 1, tone(q.diff()), Paint.Align.RIGHT, 0f);
        t(name, cx[i] + cw[i] - 14f - w, top, 9.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
    }

    /** 「6 小時 46 分」這種寫法（不用 6:46，會被看成幾點幾分）。 */
    static String words(long min) {
        return min >= 48 * 60 ? min / 1440 + " 天" : min >= 60 ? min / 60 + " 小時 " + min % 60 + " 分" : min + " 分";
    }

    private static String left(long min) {
        return min >= 48 * 60 ? min / 1440 + " 天" : min / 60 + ":" + String.format(Locale.US, "%02d", min % 60);
    }

    /**
     * 這個市場現在開著嗎、離下一次開盤或收盤還有幾分鐘。回傳 {開著?1:0, 分鐘}。
     * [tw]：台股，休市看週末＋證交所的休市日表；否則只看週末（美股的休市日沒有資料來源，不扣）。
     */
    long[] session(java.util.TimeZone tz, int open, int close, boolean tw) {
        java.util.Calendar c = java.util.Calendar.getInstance(tz);
        int min = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        boolean off = shut(c, tw);
        if (!off && min >= open && min < close) return new long[]{1, close - min};
        if (!off && min < open) return new long[]{0, open - min};
        for (int days = 1; days <= 20; days++) {          // 往後找下一個交易日（連假最長也就十天上下）
            c.add(java.util.Calendar.DAY_OF_MONTH, 1);
            if (!shut(c, tw)) return new long[]{0, days * 1440L + open - min};
        }
        return new long[]{0, 20 * 1440L};
    }

    private boolean shut(java.util.Calendar c, boolean tw) {
        if (tw) return fin.twClosed(c);
        int dow = c.get(java.util.Calendar.DAY_OF_WEEK);
        return dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY;
    }

    /** 還沒有資料時的那一行：抓過一輪還是空的就說抓不到，不要一直「讀取中」。 */
    private static String wait(boolean tried) {
        return tried ? "暫時抓不到" : "讀取中";
    }

    /** 金融圈由左到右：加權、台指期、開收盤與除息（都是台股），再來匯率與美股、加密貨幣。 */
    private static final int[] FIN_ORDER = {0, 1, 3, 2, 4};

    private void paintFinance() {
        Bitmap b = begin(FIN_ORDER);
        // 走勢線先畫，字壓在上面
        Finance.Q q = fin.taiex;
        if (q != null) trend(cx[0], cw[0], fin.taiexH, q.prev, tone(q.diff()));
        if ((q = fin.txf) != null) trend(cx[1], cw[1], fin.txfH, q.prev, tone(q.diff()));
        if ((q = fin.twd) != null) trend(cx[2], cw[2], q.h, q.prev, tone(q.diff()));
        if ((q = fin.btc) != null) trend(cx[4], cw[4], q.h, 0, tone(q.diff()));
        // 1. 加權指數
        q = fin.taiex;
        if (q == null) {
            head(cx[0], cw[0], "加權指數", "", "—", "", false);
            line(wait(fin.fastTried), 0, FAINT, 0f);
        } else {
            head(cx[0], cw[0], "加權指數", fin.stale(fin.idxOk) ? "沒更新" : fin.turnover >= 0 ? "成交 " + String.format(Locale.US, "%,.0f", fin.turnover) + " 億" : "", String.format(Locale.US, "%,.0f", q.last), "", false);
            line(chg(q, 2), 0, tone(q.diff()), 0f);
        }
        // 2. 台指期（日盤／夜盤）
        q = fin.txf;
        if (q == null) {
            head(cx[1], cw[1], "台指期", "", "—", "", false);
            line(wait(fin.fastTried), 1, FAINT, 0f);
        } else {
            head(cx[1], cw[1], "台指期", (fin.txNight ? "夜盤" : "日盤") + (fin.stale(fin.txOk) ? "・沒更新" : fin.txClosed ? "・已收" : ""), String.format(Locale.US, "%,.0f", q.last), "", false);
            line(chg(q, 0), 1, tone(q.diff()), 0f);
        }
        // 3. 美元台幣與美股三大指數
        q = fin.twd;
        head(cx[2], cw[2], "美元／台幣", q != null && fin.stale(fin.slowOk) ? "沒更新" : "", q == null ? "—" : String.format(Locale.US, "%.2f", q.last), "", false);
        if (q == null) line(wait(fin.slowTried), 2, FAINT, 0f);
        else line(sgn(q.pct(), 2) + "%", 2, tone(q.diff()), 70f);
        mini(2, 19f, "道瓊", fin.dji);
        mini(2, 31f, "標普", fin.spx);
        mini(2, 43f, "那指", fin.ndq);
        // 4. 開收盤倒數，右半邊是盤中數據／除息／公開申購
        long[] tw = session(java.util.TimeZone.getTimeZone("Asia/Taipei"), 9 * 60, 13 * 60 + 30, true);
        long[] us = session(java.util.TimeZone.getTimeZone("America/New_York"), 9 * 60 + 30, 16 * 60, false);
        if (fakeOpen == 1) tw = new long[]{1, 135};
        if (fakeOpen == 2) us = new long[]{1, 200};
        // 大字給現在最該看的市場：開盤中的優先，都休市就給比較快開盤的；另一個市場縮成底下一行
        boolean usMain = tw[0] != 1 && (us[0] == 1 || us[1] < tw[1]);
        long[] mk = usMain ? us : tw, ot = usMain ? tw : us;
        // 盤中才有的三行（只列指標）：台股＝期現價差、今日高低、振幅；美股＝VIX、台積電 ADR、標普
        String[] lvL = new String[3], lvV = new String[3];
        int[] lvC = new int[3];
        int nl = 0;
        if (mk[0] == 1 && !usMain) {
            Finance.Q ix = fin.taiex, fx = fin.txf;
            if (ix != null && fx != null && !fin.txNight && !fin.txClosed) {
                double basis = fx.last - ix.last;
                lvL[nl] = basis >= 0 ? "期貨正價差" : "期貨逆價差";
                lvV[nl] = String.format(Locale.US, "%,.0f 點", Math.abs(basis));
                lvC[nl++] = SOFT;
            }
            double hi = fin.taiexHi, lo = fin.taiexLo;
            if (ix != null && hi > 0 && lo > 0) {
                lvL[nl] = "最高／最低";
                lvV[nl] = String.format(Locale.US, "%,.0f／%,.0f", hi, lo);
                lvC[nl++] = SOFT;
                lvL[nl] = "振幅";
                lvV[nl] = String.format(Locale.US, "%.2f%%", ix.prev > 0 ? (hi - lo) / ix.prev * 100.0 : 0.0);
                lvC[nl++] = SOFT;
            }
        } else if (mk[0] == 1) {
            Finance.Q v = fin.vix, ad = fin.tsm, sp = fin.spx;
            if (v != null) {
                lvL[nl] = "VIX 恐慌指數";
                lvV[nl] = String.format(Locale.US, "%.2f", v.last);
                lvC[nl++] = SOFT;
            }
            if (ad != null) {
                lvL[nl] = "台積電 ADR";
                lvV[nl] = sgn(ad.pct(), 2) + "%";
                lvC[nl++] = tone(ad.diff());
            }
            if (sp != null) {
                lvL[nl] = "標普 500";
                lvV[nl] = sgn(sp.pct(), 2) + "%";
                lvC[nl++] = tone(sp.diff());
            }
        }
        // 右半邊一頁三行、每 5 秒換一頁：盤中數據每隔一頁出現一次；除息和公開申購一頁一頁交替、各自翻自己的下一頁，
        // 所以不管申購有幾檔，除息都會回來
        String[] dv0 = fin.exDiv, sb0 = fin.subs;
        int nd = dv0 == null ? 0 : dv0.length, nsb = sb0 == null ? 0 : sb0.length;
        int pd = (nd + 2) / 3, ps = (nsb + 2) / 3;
        divRoll = pd + ps + (nl > 0 ? 1 : 0) > 1;
        long tick = ms() / DIV_MS;
        boolean livePage = nl > 0 && (pd + ps == 0 || tick % 2 == 0);
        if (nl > 0) tick /= 2;
        boolean both = pd > 0 && ps > 0, subPage = pd == 0 || (both && tick % 2 == 1);
        String[] dv = subPage ? sb0 : dv0;
        int page = (int) ((both ? tick / 2 : tick) % Math.max(1, subPage ? ps : pd));
        boolean hasDv = livePage || (dv != null && dv.length > 0);
        // 抬頭直接寫現在開著還是休市；大字是「還有多久」，數字大、單位小，後面接「後開盤／後收盤」
        float hx = cx[3] + 10f + t(usMain ? "美股" : "台股", cx[3] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
        t(mk[0] == 1 ? "開盤中" : "休市", hx + 6f, 6.5f, 9f, 0, mk[0] == 1 ? GOLD : FAINT, Paint.Align.LEFT, 0f);
        final float dvW = 122f;
        float rx = cx[3] + cw[3] - 10f;
        if (livePage) {
            t("盤中", rx, 6.5f, 9f, 0, GOLD, Paint.Align.RIGHT, 0f);
            for (int k = 0; k < nl; k++) {
                float y = 20.5f + k * 12.5f, aw = t(lvV[k], rx, y, 9.5f, 1, lvC[k], Paint.Align.RIGHT, 0f) + 5f;
                t(lvL[k], rx - aw, y, 9.5f, 0, FAINT, Paint.Align.RIGHT, dvW - aw);
            }
        } else if (hasDv) {
            t((subPage ? "公開申購" : "除息") + (dv.length > 3 ? "・" + (page + 1) + "/" + (subPage ? ps : pd) + " 頁" : dv.length > 1 ? "・共 " + dv.length + " 檔" : ""), rx, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, 0f);
            for (int k = 0; k < 3 && page * 3 + k < dv.length; k++) {
                // 「12/10 台積電 7.00」：金額靠右寫完整，日期和名稱排在它左邊，太長就截名稱；沒公布金額的寫「未公布」
                String d = dv[page * 3 + k];
                int sp = d.lastIndexOf(' ');
                boolean amt = sp > 0 && sp < d.length() - 1 && d.substring(sp + 1).matches("[0-9.]+");
                float y = 20.5f + k * 12.5f, aw = (amt ? t(d.substring(sp + 1) + " 元", rx, y, 9.5f, 1, SOFT, Paint.Align.RIGHT, 0f)
                        : t("未公布", rx, y, 9.5f, 0, FAINT, Paint.Align.RIGHT, 0f)) + 5f;
                t(amt ? d.substring(0, sp) : d, rx - aw, y, 9.5f, 0, k == 0 ? SOFT : FAINT, Paint.Align.RIGHT, dvW - aw);
            }
        }
        float px = cx[3] + 10f;
        long mins = mk[1];
        if (mins >= 48 * 60) {
            px += t(String.valueOf(mins / 1440), px, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f) + 2f;
            px += t("天", px, 30f, 10f, 0, SOFT, Paint.Align.LEFT, 0f) + 3f;
        } else {
            if (mins >= 60) {
                px += t(String.valueOf(mins / 60), px, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f) + 2f;
                px += t("小時", px, 30f, 10f, 0, SOFT, Paint.Align.LEFT, 0f) + 3f;
            }
            px += t(String.valueOf(mins % 60), px, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f) + 2f;
            px += t("分", px, 30f, 10f, 0, SOFT, Paint.Align.LEFT, 0f) + 3f;
        }
        t(mk[0] == 1 ? "後收盤" : "後開盤", px + 2f, 30f, 10f, 0, FAINT, Paint.Align.LEFT, 0f);
        line((usMain ? "台股 " : "美股 ") + words(ot[1]) + (ot[0] == 1 ? "後收盤" : "後開盤"), 3, ot[0] == 1 ? SOFT : FAINT, hasDv ? dvW + 6f : 0f);
        // 5. 加密貨幣
        q = fin.btc;
        float br = head(cx[4], cw[4], "比特幣", "USD・24 小時", q == null ? "—" : String.format(Locale.US, "%,.0f", q.last), "", false);
        if (q == null) line(wait(fin.slowTried), 4, FAINT, 0f);
        else line(sgn(q.pct(), 2) + "%", 4, tone(q.diff()), 0f);
        Finance.Q e = fin.eth;
        if (e != null) {
            t("以太幣 " + String.format(Locale.US, "%,.0f", e.last), cx[4] + cw[4] - 10f, 34f, 9.5f, 0, SOFT, Paint.Align.RIGHT, Math.max(24f, cx[4] + cw[4] - 14f - br));
            t(sgn(e.pct(), 2) + "%", cx[4] + cw[4] - 10f, 45f, 9.5f, 1, tone(e.diff()), Paint.Align.RIGHT, 0f);
        }
        commit(b);
    }

    // ------------------------------------------------------------------ 生活通、藝文咖（卡片寬度照內容量出來，不寫死）

    private static final long PAGE_MS = 5000L;

    private float mw(String str, float size, int face) {
        if (str == null || str.isEmpty()) return 0f;
        TP.setTypeface(faces[face]);
        TP.setTextSize(size * u);
        return TP.measureText(str) / u;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String f1(float v) {
        return String.format(Locale.US, "%.1f", v);
    }

    private static final String[] LIGHT_KEY = {"G", "Y", "O", "R", "B"}, LIGHT_NAME = {"供電充裕", "供電吃緊", "供電警戒", "限電警戒", "限電準備"};

    private void paintLife() {
        final Life lf = life;
        long tick = ms() / PAGE_MS;
        // 災防假：固定排最前面。沒有縣市宣布時是一張窄卡「無放假區域」；有宣布時變寬，設定的縣市固定在第一行
        Leave.Row[] lv = lf.leave;
        ArrayList<String> ol = lv == null ? null : Leave.lines(lv, Weather.NAMES[Weather.index(city)]);
        boolean off = ol != null && ol.size() > 1;
        String flag = off ? ol.remove(0) : "0";
        int mine = "0".equals(flag) ? -1 : 0;
        final int mineCol = "2".equals(flag) ? GOLD : WHITE;
        float[] oil = lf.oil;
        Life.Invoice[] inv = lf.invoices;
        // 發票：每一期兩頁（大獎號碼、其他獎項的對法），兩期輪流
        Life.Invoice iv = inv == null ? null : inv[(int) (tick / 3 % inv.length)];      // 每一期三頁，一頁停一拍
        final int invPg = (int) (tick % 3);
        // 物價：蔬果蛋肉裡，和前一個交易日比漲跌最大的排前面（太久沒有交易的不列，例如非產季的水果）
        Life.Crop[] cr = null;
        String crDay = "";
        {
            final Prices pr = lf.prices;
            java.util.ArrayList<Prices.Item> mv = new java.util.ArrayList<>();
            int newest = 0;
            for (Prices.Item it : pr.items) newest = Math.max(newest, it.lastDay());
            for (Prices.Item it : pr.items) if (it.last() > 0f && it.lastDay() >= newest - 6) mv.add(it);
            java.util.Collections.sort(mv, (a, b2) -> Float.compare(Math.abs(b2.pct()), Math.abs(a.pct())));
            if (!mv.isEmpty()) {
                cr = new Life.Crop[Math.min(24, mv.size())];
                for (int k = 0; k < cr.length; k++) cr[k] = new Life.Crop(mv.get(k).name, mv.get(k).last(), mv.get(k).prev());
                crDay = Prices.md(newest);
            }
        }
        final String crHead = crDay.isEmpty() ? "" : crDay + "・漲跌最大";
        // 三個總指標：這一類今天的價格，比各自近一個月的平均高或低多少（每樣先各自比，再平均）
        final float[] gi = {Float.NaN, Float.NaN, Float.NaN};
        for (int g = 0; g < 3; g++) {
            float sum = 0f;
            int cnt = 0;
            for (Prices.Item it : lf.prices.items) {
                if (it.group != g) continue;
                float[] h = it.span(30);
                if (h.length < 3) continue;
                float avg = 0f;
                for (float x : h) avg += x / h.length;
                if (avg > 0f) {
                    sum += (h[h.length - 1] - avg) / avg * 100f;
                    cnt++;
                }
            }
            if (cnt > 0) gi[g] = sum / cnt;
        }
        final String[] giName = {"菜價", "果價", "肉價"};
        final float giW = mw("菜價", 9.5f, 1) + 5f + mw("比月均", 8.5f, 0) + 5f + mw("▼88%", 9.5f, 1);
        int n = 0;
        // 有縣市宣布時讓出發票那一張（五張擠在一列放不下；颱風豪雨時菜價比較要緊）
        // 由左到右照關聯排：災防假和蔬果（颱風豪雨最先影響菜價）、油價（物價）、用電和水庫（水電供應）、最後發票；發票排最後，讓位時其他卡的位置不會變
        // 沒有縣市宣布災防假時，那張卡不佔位，寬度讓給物價
        lifeOff = off;
        final int cOff = off ? n++ : -1, cCrop = n++, cOil = n++, cPow = n++, cRes = n++, cInv = off ? -1 : n++;
        float[] want = new float[n];
        final String offAt = lv == null ? wait(lf.leaveTried) : lf.leaveAt.isEmpty() ? "人事行政總處" : lf.leaveAt + " 更新";
        if (off) want[cOff] = 170f;
        want[cOil] = oil == null ? 130f : 10f + mw(f1(oil[1]), 20f, 2) + 2f + mw("元", 10f, 0) + 16f + mw("柴油 " + f1(oil[3]), 9.5f, 0) + 10f;
        want[cOil] = Math.max(want[cOil], 10f + mw("油價", 11f, 1) + 10f + mw("中油・" + lf.oilDate + " 起", 9f, 0) + 10f);
        String powSub = "", powLine = "";
        if (lf.load >= 0f) {
            int li = java.util.Arrays.asList(LIGHT_KEY).indexOf(lf.light);
            powSub = (li >= 0 ? LIGHT_NAME[li] + "・" : "") + "備轉 " + f1(lf.resvRate) + "%";
            powLine = "使用率 " + Math.round(lf.util) + "%・今日尖峰預估 " + String.format(Locale.US, "%,.0f", lf.peak);
        }
        want[cPow] = lf.load < 0f ? 130f : Math.max(10f + mw("用電", 11f, 1) + 12f + mw(powSub, 9f, 0) + 10f, mw(powLine, 9f, 0) + 20f);
        float invLab = mw("特別獎", 9.5f, 0) + 8f;
        // 發票：一頁只放一組號碼那麼寬，分三頁輪流（特別獎與特獎、三組頭獎、六獎與其他獎的對法），不讓它佔掉半列
        if (cInv >= 0) want[cInv] = iv == null ? 130f : Math.max(20f + invLab + mw("00000000", 10.5f, 1) + 8f + mw("1,000 萬", 9f, 0),
                10f + mw("統一發票", 11f, 1) + 12f + mw(iv.term, 9f, 0) + 10f);
        // 水庫：你那個縣市主要靠的那一座；沒有對應的縣市顯示全臺蓄水率最低的
        Life.Res[] rsv = lf.reservoirs;
        Life.Res rMain = null, rNext = null;
        boolean rMine = false;
        if (rsv != null && rsv.length > 0) {
            for (String m0 : Life.supply(Weather.NAMES[Weather.index(city)], town)) for (Life.Res x : rsv) if (x.name.startsWith(m0)) {
                if (rMain == null) rMain = x;
                else if (rNext == null) rNext = x;
            }
            rMine = rMain != null;
            if (rMain == null) for (Life.Res x : rsv) if (rMain == null || x.pct < rMain.pct) rMain = x;
        }
        final String resSub = rMain == null ? "" : rMain.name.replace("水庫", ""), resLine = rMain == null ? wait(lf.resTried)
                : rNext != null ? rNext.name.replace("水庫", "") + " " + Math.round(rNext.pct) + "%" : rMine ? "有效蓄水率" : "全臺最低";
        want[cRes] = rMain == null ? 90f : Math.max(Math.max(10f + mw("水庫", 11f, 1) + 10f + mw(resSub, 9f, 0) + 10f, 10f + mw(f1(rMain.pct), 20f, 2) + 2f + mw("%", 10f, 0) + 10f), mw(resLine, 9f, 0) + 20f);
        // 蔬果：一欄三樣；整列還有空間就排兩欄
        float nameW = 0f, priceW = 0f, dMax = 0f;
        if (cr != null) for (Life.Crop c1 : cr) {
            nameW = Math.max(nameW, mw(c1.name, 9.5f, 0));
            priceW = Math.max(priceW, mw(f1(c1.price), 9.5f, 1));
            dMax = Math.max(dMax, mw(delta(c1), 8.5f, 0));
        }
        final float numW = priceW + 5f + dMax;
        float colW = nameW + 10f + numW;
        float used = GAP * (n - 1);
        for (int i = 0; i < n; i++) if (i != cCrop) used += want[i];
        int cols = cr == null ? 1 : (int) clamp((float) Math.floor((W - used - 20f - giW - 20f + 16f) / (colW + 16f)), 1f, 4f);
        want[cCrop] = cr == null ? 140f : Math.max(20f + giW + 20f + colW * cols + 16f * (cols - 1), 10f + mw("物價", 11f, 1) + 12f + mw(crHead + "・元/公斤・9/9", 9f, 0) + 10f);
        if (off) {                 // 災防假拿其他卡片排完剩下的寬度（其他卡片的數字不能被擠掉），最多 300
            float m = 170f, others = GAP * (n - 1);
            for (String s1 : ol) m = Math.max(m, mw(s1, 10f, 0) + 20f);
            for (int i = 0; i < n; i++) if (i != cOff) others += want[i];
            want[cOff] = clamp(Math.min(m, W - others), 170f, 300f);
        }
        Bitmap b = begin(want, n);

        if (off) {
            int i = cOff;
            t("災防假", cx[i] + 10f, 5f, 11f, 1, GOLD, Paint.Align.LEFT, 0f);
            t("人事行政總處" + (lf.leaveAt.isEmpty() ? "" : "・" + lf.leaveAt + " 更新"), cx[i] + cw[i] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[i] - 30f - mw("災防假", 11f, 1));
            // 一共三行：設定的縣市固定在最上面（太長就折成兩行），剩下的行每 5 秒換其他縣市
            TP.setTypeface(faces[0]);
            TP.setTextSize(10f * s);
            final float maxW = (cw[i] - 20f) * s;
            int row = 0;
            if (mine == 0) {
                String h = ol.get(0);
                int k = Math.max(1, TP.breakText(h, true, maxW, null));
                boolean two = k < h.length();
                t(two ? h.substring(0, k) : h, cx[i] + 10f, 20.5f, 10f, 0, mineCol, Paint.Align.LEFT, 0f);
                if (two) t(h.substring(k), cx[i] + 10f, 33f, 10f, 0, mineCol, Paint.Align.LEFT, cw[i] - 20f);
                row = two ? 2 : 1;
            }
            int fixed = mine == 0 ? 1 : 0, rest = ol.size() - fixed, rows = 3 - row;
            for (int k = 0; k < rows && k < rest; k++) {
                int q = fixed + (int) ((rest <= rows ? k : tick * rows + k) % rest);
                t(ol.get(q), cx[i] + 10f, 20.5f + (row + k) * 12.5f, 10f, 0, SOFT, Paint.Align.LEFT, cw[i] - 20f);
            }
        }
        // 油價：大字是 95，右邊三行是 92、98、柴油
        {
            int i = cOil;
            if (oil == null) {
                head(cx[i], cw[i], "油價", "", "—", "", false);
                line(wait(lf.oilTried), i, FAINT, 0f);
            } else {
                head(cx[i], cw[i], "油價", "中油・" + lf.oilDate + " 起", f1(oil[1]), "元", false);
                line("95 無鉛／公升", i, FAINT, mw("柴油 " + f1(oil[3]), 9.5f, 0) + 6f);
                String[] nm = {"92", "98", "柴油"};
                float[] v = {oil[0], oil[2], oil[3]};
                for (int k = 0; k < 3; k++) {
                    float w1 = t(f1(v[k]), cx[i] + cw[i] - 10f, 19f + k * 12f, 9.5f, 1, SOFT, Paint.Align.RIGHT, 0f);
                    t(nm[k], cx[i] + cw[i] - 14f - w1, 19f + k * 12f, 9.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
                }
            }
        }
        // 用電：目前負載、備轉燈號；底下一條是「目前用電÷今天最大供電能力」
        {
            int i = cPow;
            if (lf.load < 0f) {
                head(cx[i], cw[i], "用電", "", "—", "", false);
                line(wait(lf.powerTried), i, FAINT, 0f);
            } else {
                boolean tight = !"G".equals(lf.light) && !lf.light.isEmpty();
                float bx = head(cx[i], cw[i], "用電", powSub, String.format(Locale.US, "%,.0f", lf.load), "萬瓩", tight);
                line(powLine, i, FAINT, 0f);
                float x0 = bx + mw("萬瓩", 10f, 0) + 10f, x1 = cx[i] + cw[i] - 10f;
                if (x1 - x0 > 30f && lf.cap > 0f) {
                    P.setStyle(Paint.Style.FILL);
                    P.setColor(0x33FFFFFF);
                    R.set(x0 * s, 31f * s, x1 * s, 35f * s);
                    c.drawRoundRect(R, 2f * s, 2f * s, P);
                    P.setColor(tight ? GOLD : 0xE6FFFFFF);
                    R.right = (x0 + (x1 - x0) * Math.min(1f, lf.load / lf.cap)) * s;
                    c.drawRoundRect(R, 2f * s, 2f * s, P);
                }
            }
        }
        // 統一發票：第一頁是三個大獎的號碼和獎金；第二頁是其他獎怎麼對（都是對頭獎號碼的末幾碼）
        if (cInv >= 0) {
            int i = cInv;
            t("統一發票", cx[i] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
            if (iv == null) {
                t("—", cx[i] + 10f, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f);
                line(wait(lf.invTried), i, FAINT, 0f);
            } else {
                String cl = claim(iv.term);
                t(iv.term, cx[i] + cw[i] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[i] - 30f - mw("統一發票", 11f, 1));
                float xv = cx[i] + 10f + invLab, xr = cx[i] + cw[i] - 10f;
                if (invPg < 2) {
                    String[] lab = invPg == 0 ? new String[]{"特別獎", "特獎"} : new String[]{"頭獎", "", ""};
                    String[] val = invPg == 0 ? new String[]{iv.special, iv.grand} : iv.first;
                    String[] amt = invPg == 0 ? new String[]{"1,000 萬", "200 萬"} : new String[]{"20 萬", "", ""};
                    for (int k = 0; k < val.length && k < 3; k++) {
                        float y = 20.5f + k * 12.5f, aw = amt[k].isEmpty() ? 0f : t(amt[k], xr, y + 0.5f, 9f, 0, FAINT, Paint.Align.RIGHT, 0f);
                        t(lab[k], cx[i] + 10f, y, 9.5f, 0, FAINT, Paint.Align.LEFT, 0f);
                        t(val[k], xv, y - 0.5f, 10.5f, 1, invPg == 0 && k == 0 ? GOLD : WHITE, Paint.Align.LEFT, xr - aw - 8f - xv);
                    }
                    if (invPg == 0 && !cl.isEmpty()) t("領獎 " + cl, cx[i] + 10f, 45.5f, 9.5f, 0, FAINT, Paint.Align.LEFT, cw[i] - 20f);
                } else {
                    // 六獎（頭獎末 3 碼）最常中，號碼直接列出來；二到五獎只寫對幾碼
                    float x0 = cx[i] + 10f, lw = t("六獎", x0, 20.5f, 9.5f, 0, FAINT, Paint.Align.LEFT, 0f);
                    t(tails(iv).replace("　", " "), x0 + lw + 8f, 20f, 10.5f, 1, GOLD, Paint.Align.LEFT, xr - x0 - lw - 8f);
                    t("頭獎末 3 碼・200 元", x0, 33f, 9.5f, 0, SOFT, Paint.Align.LEFT, xr - x0);
                    t("末 4～7 碼：1 千～4 萬", x0, 45.5f, 9.5f, 0, SOFT, Paint.Align.LEFT, xr - x0);
                }
            }
        }
        // 水庫
        {
            int i = cRes;
            t("水庫", cx[i] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
            if (rMain == null) {
                t("—", cx[i] + 10f, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f);
            } else {
                t(resSub, cx[i] + cw[i] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[i] - 30f - mw("水庫", 11f, 1));
                float bw = t(f1(rMain.pct), cx[i] + 10f, 19f, 20f, 2, rMain.pct < 30f ? GOLD : WHITE, Paint.Align.LEFT, 0f);
                t("%", cx[i] + 12f + bw, 30f, 10f, 0, FAINT, Paint.Align.LEFT, 0f);
            }
            line(resLine, i, rMain != null && rMain.pct < 30f ? GOLD : FAINT, 0f);
        }
        // 蔬果批發
        {
            int i = cCrop;
            t("物價", cx[i] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
            if (cr == null) {
                t("—", cx[i] + 10f, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f);
                line(wait(lf.prices.tried), i, FAINT, 0f);
            } else {
                // 左邊：三個總指標（夠寬才放）；右邊：漲跌最大的幾樣，一頁排滿幾欄，每一拍換一頁
                final boolean idx = cw[i] >= 20f + giW + 20f + colW - 2f && !Float.isNaN(gi[0]);
                final float left = idx ? giW + 20f : 0f;
                if (idx) {
                    for (int k = 0; k < 3; k++) {
                        float y = 20.5f + k * 12.5f, xl = cx[i] + 10f, xr = xl + giW;
                        float lw = t(giName[k], xl, y, 9.5f, 1, SOFT, Paint.Align.LEFT, 0f);
                        if (Float.isNaN(gi[k])) {
                            t("—", xr, y, 9.5f, 0, FAINT, Paint.Align.RIGHT, 0f);
                            continue;
                        }
                        int pc = Math.round(gi[k]);
                        t("比月均", xl + lw + 5f, y + 0.8f, 8.5f, 0, FAINT, Paint.Align.LEFT, 0f);
                        t(pc == 0 ? "持平" : (pc > 0 ? "▲" : "▼") + Math.abs(pc) + "%", xr, y, 9.5f, 1, pc > 0 ? UP : pc < 0 ? DOWN : FAINT, Paint.Align.RIGHT, 0f);
                    }
                    P.setColor(0x26FFFFFF);
                    c.drawRect((cx[i] + 10f + giW + 9.7f) * s, 21f * s, (cx[i] + 10f + giW + 10.3f) * s, 55f * s, P);
                }
                cols = (int) clamp((float) Math.floor((cw[i] - 20f - left + 16f + 2f) / (colW + 16f)), 1f, 4f);
                int per = cols * 3, total = cr.length < per ? cr.length : Math.min(cr.length / per, 3) * per, pages = (total + per - 1) / per, pg = (int) (tick % pages);
                t(crHead + "・元/公斤" + (pages > 1 ? "・" + (pg + 1) + "/" + pages : ""), cx[i] + cw[i] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[i] - 30f - mw("物價", 11f, 1));
                float cwid = (cw[i] - 20f - left - 16f * (cols - 1)) / cols;
                for (int k = 0; k < per && pg * per + k < total; k++) {
                    Life.Crop c1 = cr[pg * per + k];
                    float x0 = cx[i] + 10f + left + (k / 3) * (cwid + 16f), y = 20.5f + (k % 3) * 12.5f, xr = x0 + cwid;
                    String d = delta(c1);
                    t(d, xr, y + 0.8f, 8.5f, 0, c1.prev < 0f ? FAINT : c1.price > c1.prev ? UP : c1.price < c1.prev ? DOWN : FAINT, Paint.Align.RIGHT, 0f);
                    t(f1(c1.price), xr - dMax - 5f, y, 9.5f, 1, WHITE, Paint.Align.RIGHT, 0f);      // 每一列的價格右緣對齊，漲跌在它右邊
                    t(c1.name, x0, y, 9.5f, 0, SOFT, Paint.Align.LEFT, cwid - numW - 4f);
                }
            }
        }
        commit(b);
    }

    /** 領獎期間：開獎（期別最後一個月的下個月 25 日）的次月 6 日起，到再三個月後的 5 日。「115年09–10月」→「12/6–3/5」。 */
    static String claim(String term) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([0-9]{1,2})[^0-9]+([0-9]{1,2})月").matcher(term);
        if (!m.find()) return "";
        int last = Integer.parseInt(m.group(2)), from = (last + 1) % 12 + 1, to = (last + 4) % 12 + 1;
        return from + "/6–" + to + "/5";
    }

    /** 三個頭獎的末 3 碼。 */
    private static String tails(Life.Invoice iv) {
        StringBuilder sb = new StringBuilder();
        for (String f : iv.first) sb.append(sb.length() > 0 ? "　" : "").append(f.substring(f.length() - 3));
        return sb.toString();
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (String x : a) sb.append(sb.length() > 0 ? "　" : "").append(x);
        return sb.toString();
    }

    /** 和前一個交易日比：「▲1.2」「▼0.8」「—」。 */
    private static String delta(Life.Crop c1) {
        if (c1.prev < 0f) return "";
        float d = c1.price - c1.prev;
        return Math.abs(d) < 0.05f ? "持平" : (d > 0 ? "▲" : "▼") + f1(Math.abs(d));
    }

    private void paintArts() {
        final Arts ar = arts;
        long tick = ms() / PAGE_MS;
        final int n = 4, SHOWN = 8;
        float[] want = new float[n];
        Arts.Item[][] ls = new Arts.Item[n][];
        for (int k = 0; k < 3; k++) {
            ls[k] = ar == null ? null : ar.lists[k];
            float m = 150f;
            for (int q = 0; ls[k] != null && q < Math.min(SHOWN, ls[k].length); q++)
                m = Math.max(m, Math.max(mw(ls[k][q].title, 11f, 0), mw(ls[k][q].place, 9.5f, 0)) + 20f);
            want[k] = clamp(m, 150f, 236f);
        }
        ls[3] = ar == null ? null : ar.lists[Arts.FILM];
        float fn = 0f, fa = 0f;
        for (int q = 0; ls[3] != null && q < Math.min(9, ls[3].length); q++) {
            fn = Math.max(fn, mw(ls[3][q].title, 9.5f, 0));
            fa = Math.max(fa, mw(Arts.money(ls[3][q].gross), 9.5f, 1));
        }
        want[3] = ls[3] == null ? 150f : clamp(20f + 12f + fn + 10f + fa, 170f, 230f);
        Bitmap b = begin(want, n);
        String home = Weather.NAMES[Weather.index(city)];
        for (int k = 0; k < 3; k++) {
            Arts.Item[] a = ls[k];
            t(Arts.CATS[k], cx[k] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
            if (a == null || a.length == 0) {
                t("—", cx[k] + 10f, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f);
                line(a != null ? "近期沒有資料" : wait(ar != null && ar.tried[k]), k, FAINT, 0f);
                continue;
            }
            int cnt = Math.min(SHOWN, a.length), q = (int) (tick % cnt);
            Arts.Item it = a[q];
            boolean near = it.km >= 0f ? it.km < 40f : it.city.equals(home);
            t((q + 1) + "/" + cnt + (near ? "・" + home + "附近" : it.city.isEmpty() ? "" : "・" + it.city), cx[k] + cw[k] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[k] - 30f - mw(Arts.CATS[k], 11f, 1));
            t(it.title, cx[k] + 10f, 20f, 11f, 0, WHITE, Paint.Align.LEFT, cw[k] - 20f);
            String wh = Arts.when(it);
            float ww = t(wh, cx[k] + cw[k] - 10f, 35f, 9.5f, 1, wh.startsWith("今天") || wh.startsWith("明天") ? GOLD : SOFT, Paint.Align.RIGHT, 0f);
            t(it.place, cx[k] + 10f, 35f, 9.5f, 0, FAINT, Paint.Align.LEFT, cw[k] - 26f - ww);
            line((it.cat == Arts.SHOW ? it.kind + (it.price.isEmpty() ? "" : "・") : "") + it.price, k, FAINT, 0f);
        }
        // 院線票房：近兩個月上映的片，照累計票房排，一頁三部
        t(Arts.CATS[3], cx[3] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
        Arts.Item[] f = ls[3];
        if (f == null || f.length == 0) {
            t("—", cx[3] + 10f, 19f, 20f, 2, WHITE, Paint.Align.LEFT, 0f);
            line(wait(ar != null && ar.tried[Arts.FILM]), 3, FAINT, 0f);
        } else {
            int cnt = Math.min(9, f.length), pages = (cnt + 2) / 3, pg = (int) (tick % pages);
            t("近兩個月上映・累計" + (pages > 1 ? "・" + (pg + 1) + "/" + pages : ""), cx[3] + cw[3] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[3] - 30f - mw(Arts.CATS[3], 11f, 1));
            for (int k = 0; k < 3 && pg * 3 + k < cnt; k++) {
                Arts.Item it = f[pg * 3 + k];
                float y = 20.5f + k * 12.5f;
                float aw = t(Arts.money(it.gross), cx[3] + cw[3] - 10f, y, 9.5f, 1, SOFT, Paint.Align.RIGHT, 0f);
                t(String.valueOf(pg * 3 + k + 1), cx[3] + 10f, y, 9.5f, 1, pg * 3 + k < 3 ? GOLD : FAINT, Paint.Align.LEFT, 0f);
                t(it.title, cx[3] + 22f, y, 9.5f, 0, WHITE, Paint.Align.LEFT, cw[3] - 38f - aw);
            }
        }
        commit(b);
    }

    // ------------------------------------------------------------------ 氣象通

    private static final String[] MOON = {"新月", "眉月", "上弦月", "盈凸月", "滿月", "虧凸月", "下弦月", "殘月"};

    /** 月相：0 新月、0.5 滿月（平均朔望月推算，誤差半天以內）。 */
    private static float moonPhase(long ms) {
        double p = ((ms / 86400000.0 - 10962.76) / 29.530588853) % 1.0;
        return (float) (p < 0 ? p + 1 : p);
    }

    private void moon(float mx, float my, float r, float p) {
        P.setStyle(Paint.Style.FILL);
        P.setColor(0x30FFFFFF);
        c.drawCircle(mx * s, my * s, r * s, P);
        boolean wax = p <= 0.5f;
        float k = (float) Math.cos(Math.PI * 2 * (wax ? p : 1f - p)), sx = wax ? 1f : -1f;
        path.reset();
        for (int i = 0; i <= 24; i++) {
            double th = -Math.PI / 2 + Math.PI * i / 24;
            float x = (mx + sx * r * (float) Math.cos(th)) * s, y = (my + r * (float) Math.sin(th)) * s;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        for (int i = 24; i >= 0; i--) {
            double th = -Math.PI / 2 + Math.PI * i / 24;
            path.lineTo((mx + sx * k * r * (float) Math.cos(th)) * s, (my + r * (float) Math.sin(th)) * s);
        }
        path.close();
        P.setColor(0xF0FFFFFF);
        c.drawPath(path, P);
    }

    private static final long ROLL_MS = 3500L;
    private final java.util.ArrayList<String> alLines = new java.util.ArrayList<>();
    private final java.util.ArrayList<Boolean> alHead = new java.util.ArrayList<>();
    /** 特報超過兩行：資訊列要每 3.5 秒重畫一次來捲動。 */
    private volatile boolean alertRoll;
    /** 除息、申購不只一頁：金融圈那一列也要每 5 秒重畫來換頁。 */
    private volatile boolean divRoll;
    private static final long DIV_MS = 5000L;
    /** 除錯：假裝某個市場開盤中（1 台股、2 美股），用來看盤中那一頁的版面。 */
    static volatile int fakeOpen;

    /** 氣象通由左到右：降雨、體感、特報（跟現在的天氣直接有關的排一起），再來紫外線、日出日落。 */
    private static final int[] WX_ORDER = {0, 3, 4, 1, 2};

    private void paintWeather(Weather.Now w) {
        Bitmap b = begin(WX_ORDER);
        if (w == null || w.hours < 24 || w.days < 1) {
            String[] names = {"降雨", "紫外線", "日出日落", "體感", "特報"};
            for (int i = 0; i < 5; i++) {
                head(cx[i], cw[i], names[i], "", "—", "", false);
                line("等待天氣資料", i, FAINT, 0f);
            }
            commit(b);
            return;
        }
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int hr = cal.get(java.util.Calendar.HOUR_OF_DAY), i0 = Math.min(hr, w.hours - 1);
        String nowStr = String.format(Locale.US, "%02d:%02d", hr, cal.get(java.util.Calendar.MINUTE));
        // 1. 逐時降雨：現在的機率、未來十二小時每小時一根
        int n = Math.min(12, w.hours - i0), first = -1, mx = 0;
        for (int k = 0; k < n; k++) {
            int pr = w.hProb[i0 + k];
            if (pr >= 40 && first < 0) first = k;
            mx = Math.max(mx, pr);
        }
        head(cx[0], cw[0], "降雨", "未來 12 小時", String.valueOf(w.hProb[i0]), "%", w.hProb[i0] >= 60);
        line(first < 0 ? "暫時不太會下雨" : first == 0 ? "現在可能下雨・最高 " + mx + "%" : (hr + first) % 24 + " 點起可能下雨", 0, first < 0 ? FAINT : GOLD, 80f);
        for (int k = 0; k < n; k++) {
            int pr = w.hProb[i0 + k];
            float bx = cx[0] + cw[0] - 10f - (12 - k) * 6f, hgt = 26f * Math.max(0.06f, pr / 100f);
            P.setColor(0x33FFFFFF);
            R.set(bx * s, 26f * s, (bx + 4f) * s, 52f * s);
            c.drawRoundRect(R, 2f * s, 2f * s, P);
            P.setColor(pr >= 60 ? GOLD : 0xE6FFFFFF);
            R.set(bx * s, (52f - hgt) * s, (bx + 4f) * s, 52f * s);
            c.drawRoundRect(R, 2f * s, 2f * s, P);
        }
        // 2. 紫外線與空氣品質
        float uv = w.hUv[i0];
        head(cx[1], cw[1], "紫外線", Weather.uvLevel(uv), String.format(Locale.US, "%.1f", uv), "", uv >= 8f);
        int aq = feeds.aqi;
        if (aq >= 0) {
            line("空品 " + aq + "・" + Feeds.aqiLevel(aq), 1, aq > 100 ? GOLD : FAINT, 0f);
            if (feeds.pm25 >= 0f) {
                t("PM2.5", cx[1] + cw[1] - 10f, 22f, 9f, 0, FAINT, Paint.Align.RIGHT, 0f);
                t(String.valueOf(Math.round(feeds.pm25)), cx[1] + cw[1] - 10f, 32f, 11f, 1, SOFT, Paint.Align.RIGHT, 0f);
            }
        } else line("空氣品質讀取中", 1, FAINT, 0f);
        // 3. 日出日落與月相：大字是下一個（日出或日落）
        String rise = w.dRise[0], set = w.dSet[0], label, at;
        if (nowStr.compareTo(rise) < 0) { label = "日出"; at = rise; }
        else if (nowStr.compareTo(set) < 0) { label = "日落"; at = set; }
        else { label = "明天日出"; at = w.days > 1 ? w.dRise[1] : rise; }
        float ph = moonPhase(System.currentTimeMillis());
        head(cx[2], cw[2], label, MOON[Math.round(ph * 8f) % 8], at, "", false);
        line("日出 " + rise + "・日落 " + set, 2, FAINT, 0f);
        moon(cx[2] + cw[2] - 22f, 33f, 10f, ph);
        // 4. 體感與風
        head(cx[3], cw[3], "體感", "濕度 " + w.hum + "%", String.valueOf(w.feels), "°", w.feels >= 36 || w.feels <= 10);
        t(Weather.windDir(w.hDir[i0]) + " " + w.wind + " km/h", cx[3] + cw[3] - 10f, 22f, 9.5f, 0, SOFT, Paint.Align.RIGHT, 0f);
        t("氣溫 " + w.temp + "°", cx[3] + cw[3] - 10f, 35f, 9.5f, 0, SOFT, Paint.Align.RIGHT, 0f);
        line("今天 " + w.hi + "° / " + w.lo + "°", 3, FAINT, 0f);
        // 5. 特報（颱風、豪雨、地震等，來自 NCDR 民生示警）
        String[] al = feeds.alerts;
        boolean stale = feeds.alertsAt > 0 && SystemClock.elapsedRealtime() - feeds.alertsAt > 20 * 60_000L;
        t("特報", cx[4] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
        t(al == null ? "讀取中" : stale ? "資料過期" : al.length > 1 ? "共 " + al.length + " 則" : "防災示警", cx[4] + cw[4] - 10f, 6.5f, 9f, 0, stale ? GOLD : FAINT, Paint.Align.RIGHT, 0f);
        if (al == null || al.length == 0) alertRoll = false;
        if (al == null || al.length == 0) {
            t(al == null ? "—" : "目前沒有特報", cx[4] + 10f, 22f, 11f, 0, al == null ? FAINT : WHITE, Paint.Align.LEFT, cw[4] - 20f);
            t("颱風、豪雨、地震等警特報會顯示在這裡", cx[4] + 10f, 40f, 9f, 0, FAINT, Paint.Align.LEFT, cw[4] - 20f);
        } else {
            // 每則依卡片寬度折行；超過兩行就每 3.5 秒往下捲一行、循環（每則的第一行金色，續行白色）
            TP.setTypeface(faces[0]);
            TP.setTextSize(10.5f * s);
            final float maxW = (cw[4] - 20f) * s;
            alLines.clear();
            alHead.clear();
            for (String a : al) {
                if (a == null) continue;
                a = a.trim();
                boolean lead = true;
                while (!a.isEmpty() && alLines.size() < 60) {
                    int k = Math.max(1, TP.breakText(a, true, maxW, null));
                    alLines.add(a.substring(0, k));
                    alHead.add(lead);
                    lead = false;
                    a = a.substring(k).trim();
                }
            }
            int ln = alLines.size();
            alertRoll = ln > 2;
            int off = alertRoll ? (int) (ms() / ROLL_MS % ln) : 0;
            for (int k = 0; k < Math.min(2, ln); k++) {
                int q = (off + k) % ln;
                t(alLines.get(q), cx[4] + 10f, 22f + k * 15f, 10.5f, 0, alHead.get(q) ? GOLD : SOFT, Paint.Align.LEFT, 0f);
            }
        }
        commit(b);
    }

    private void paint() {
        Bitmap b = begin();
        // 1. CPU
        spark(cx[0], cw[0], hCpu, 0f, 100f);
        head(cx[0], cw[0], "CPU", Build.HARDWARE + "・" + cores + " 核", String.valueOf(Math.round(cpu)), "%", cpu > 85f);
        t((cpuByFreq ? "頻率負載・" : "") + (ghz > 0f ? String.format(Locale.US, "%.2f GHz", ghz) : ""), cx[0] + 10f, 46f, 9f, 0, FAINT, Paint.Align.LEFT, 0f);
        for (int k = 0; k < cores; k++) {
            float bx = cx[0] + cw[0] - 12f - (cores - k) * 7f, hgt = 26f * Math.max(0.06f, Math.min(1f, core[k] / 100f));
            P.setColor(0x33FFFFFF);
            R.set(bx * s, 26f * s, (bx + 4f) * s, 52f * s);
            c.drawRoundRect(R, 2f * s, 2f * s, P);
            P.setColor(core[k] > 85f ? GOLD : 0xE6FFFFFF);
            R.set(bx * s, (52f - hgt) * s, (bx + 4f) * s, 52f * s);
            c.drawRoundRect(R, 2f * s, 2f * s, P);
        }
        // 2. GPU
        spark(cx[1], cw[1], hFps, 20f, 62f);
        int f = fps;
        boolean janky = f >= 10 && frameMs > 25f;
        if (gpu >= 0f) head(cx[1], cw[1], "GPU", gpuName, String.valueOf(Math.round(gpu)), "%", gpu > 90f || janky);
        else head(cx[1], cw[1], "GPU", gpuName, String.valueOf(f), "fps", janky);
        t(f + " fps・每格 " + String.format(Locale.US, "%.1f", frameMs) + " ms" + (bgDiv > 1 ? "・背景 " + f / bgDiv + " fps" : ""), cx[1] + 10f, 46f, 9f, 0, FAINT,
                Paint.Align.LEFT, cw[1] - 20f);
        // 3. 記憶體
        long[] m = act.memory();
        float tot = m[1] / 1024f, avail = m[0] / 1024f, used = tot - avail;
        boolean low = tot > 0f && avail / tot < 0.15f;
        head(cx[2], cw[2], "記憶體", "共 " + String.format(Locale.US, "%.1f", tot) + " GB", gb(used), "GB", low);
        t("可用 " + gb(avail) + " GB", cx[2] + 10f, 46f, 9f, 0, FAINT, Paint.Align.LEFT, 0f);
        P.setStyle(Paint.Style.STROKE);
        P.setStrokeWidth(3.2f * s);
        P.setColor(0x33FFFFFF);
        float rcx = cx[2] + cw[2] - 26f, rcy = 38f;
        R.set((rcx - 13f) * s, (rcy - 13f) * s, (rcx + 13f) * s, (rcy + 13f) * s);
        c.drawOval(R, P);
        P.setColor(low ? GOLD : 0xE6FFFFFF);
        P.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(R, -90f, tot > 0f ? 360f * used / tot : 0f, false, P);
        P.setStrokeCap(Paint.Cap.BUTT);
        P.setStyle(Paint.Style.FILL);
        // 4. 網路
        String title = "未連線", sub = "";
        try {
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            if (ni != null && ni.isConnected()) {
                if (ni.getType() == ConnectivityManager.TYPE_ETHERNET) {
                    title = "有線網路";
                    sub = "乙太網路";
                } else {
                    title = "Wi-Fi";
                    WifiInfo wi = ((WifiManager) act.getApplicationContext().getSystemService(android.content.Context.WIFI_SERVICE)).getConnectionInfo();
                    if (wi != null && wi.getRssi() > -120) sub = (wi.getFrequency() > 4900 ? "5G" : "2.4G") + "・" + wi.getRssi() + " dBm・" + wi.getLinkSpeed() + " Mbps";
                }
            }
        } catch (Throwable ignored) {
        }
        spark(cx[3], cw[3], hPing, 0f, 120f);
        float pg = ping;
        if (pg >= 0f) {
            head(cx[3], cw[3], title, sub, String.valueOf(Math.round(pg)), "ms", pg > 80f);
            t((gate >= 0f ? "閘道 " + Math.round(gate) + " ms・" : "") + "抖動 " + String.format(Locale.US, "%.1f", jitter) + " ms", cx[3] + 10f, 46f, 9f, 0, FAINT, Paint.Align.LEFT, 0f);
        } else {
            head(cx[3], cw[3], title, sub, "—", "ms", false);
            long off = offlineSince == 0 ? 0 : (SystemClock.elapsedRealtime() - offlineSince) / 1000;
            t(pingN == 0 && off == 0 ? "量測中" : "斷線 " + (off >= 60 ? off / 60 + " 分" : off + " 秒"), cx[3] + 10f, 46f, 9f, 0, FAINT, Paint.Align.LEFT, 0f);
        }
        t("↓ " + String.format(Locale.US, "%.1f", down) + " Mbps", cx[3] + cw[3] - 10f, 22f, 9.5f, 0, SOFT, Paint.Align.RIGHT, 0f);
        t("↑ " + String.format(Locale.US, "%.1f", up) + " Mbps", cx[3] + cw[3] - 10f, 35f, 9.5f, 0, SOFT, Paint.Align.RIGHT, 0f);
        // 5. 系統
        t("系統", cx[4] + 10f, 5f, 11f, 1, SOFT, Paint.Align.LEFT, 0f);
        t(Build.MODEL, cx[4] + cw[4] - 10f, 6.5f, 9f, 0, FAINT, Paint.Align.RIGHT, cw[4] - 54f);
        long up = SystemClock.elapsedRealtime() / 60000;
        t("Android " + Build.VERSION.RELEASE + "・開機 " + (up >= 1440 ? up / 1440 + " 天 " : "") + (up % 1440) / 60 + " 時 " + up % 60 + " 分", cx[4] + 10f, 21f, 10.5f, 0, WHITE,
                Paint.Align.LEFT, cw[4] - 20f);
        String ip = act.ip();
        int cut = ip.indexOf('（');
        float usedGb = 0f, totGb = 0f;
        try {
            StatFs st = new StatFs("/data");
            totGb = st.getTotalBytes() / 1e9f;
            usedGb = totGb - st.getAvailableBytes() / 1e9f;
        } catch (Throwable ignored) {
        }
        t("IP " + (cut > 0 ? ip.substring(0, cut) : ip), cx[4] + 10f, 36f, 9f, 0, FAINT, Paint.Align.LEFT, 0f);
        t("儲存 " + String.format(Locale.US, "%.1f / %.1f GB", usedGb, totGb), cx[4] + cw[4] - 10f, 36f, 9f, 0, FAINT, Paint.Align.RIGHT, 0f);
        P.setColor(0x33FFFFFF);
        R.set((cx[4] + 10f) * s, 52f * s, (cx[4] + cw[4] - 10f) * s, 55f * s);
        c.drawRoundRect(R, 1.5f * s, 1.5f * s, P);
        P.setColor(totGb > 0f && usedGb / totGb > 0.9f ? GOLD : 0xE6FFFFFF);
        R.right = (cx[4] + 10f + (cw[4] - 20f) * (totGb > 0f ? usedGb / totGb : 0f)) * s;
        c.drawRoundRect(R, 1.5f * s, 1.5f * s, P);
        commit(b);
    }

    // ------------------------------------------------------------------ 火箭清理的結果

    /** 中央的結果卡：環形圖（清理前後的使用量）、釋放了多少、可用記憶體前後。250×214dp。 */
    static Bitmap result(Typeface[] faces, float u, long beforeMb, long afterMb, long totalMb) {
        int w = Math.round(250f * u), h = Math.round(214f * u);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF(0f, 0f, w, h);
        // 底是一片真的毛玻璃（Launcher 的 resG），這裡只畫內容
        float cx = w * 0.5f, cy = 18f * u + 66f * u, rad = 61.5f * u;
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(9f * u);
        p.setColor(0x26FFFFFF);
        c.drawOval(r, p);
        float usedB = totalMb > 0 ? 360f * (totalMb - beforeMb) / totalMb : 0f, usedA = totalMb > 0 ? 360f * (totalMb - afterMb) / totalMb : 0f;
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0x47FFFFFF);
        c.drawArc(r, -90f, usedB, false, p);            // 釋放掉的那一段留一圈淡的
        p.setColor(0xF2FFFFFF);
        c.drawArc(r, -90f, Math.min(usedA, usedB), false, p);
        p.setStyle(Paint.Style.FILL);
        TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        t.setTextAlign(Paint.Align.CENTER);
        t.setColor(WHITE);
        t.setTypeface(faces[2]);
        t.setTextSize(34f * u);
        String mb = String.valueOf(Math.max(0, afterMb - beforeMb));
        float mw = t.measureText(mb);
        c.drawText(mb, cx - 12f * u, cy + 8f * u, t);
        t.setTypeface(faces[0]);
        t.setTextSize(13f * u);
        t.setColor(SOFT);
        t.setTextAlign(Paint.Align.LEFT);
        c.drawText("MB", cx - 12f * u + mw * 0.5f + 3f * u, cy + 8f * u, t);
        t.setTextAlign(Paint.Align.CENTER);
        t.setTextSize(12f * u);
        t.setColor(FAINT);
        c.drawText("已釋放", cx, cy + 28f * u, t);
        t.setTextSize(13f * u);
        t.setColor(SOFT);
        c.drawText("可用記憶體  " + gb(beforeMb / 1024f) + " → " + gb(afterMb / 1024f) + " GB", cx, h - 22f * u, t);
        return b;
    }
}
