package com.snellglass.tv;

import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 地震：直接連 ExpTech 的公開 SSE 串流（不帶 token、不經我們的伺服器），收兩種資料——
 * 搖晃當下的 TREM 震度速報（各鄉鎮「實測」震度，非官方）與中央氣象署的地震報告。
 * 只顯示觀測與報告：不推算預計震度、不倒數（那是對大眾發布警報，氣象法不允許）。
 * 流量：平常只有每 30 秒一行心跳；畫面沒在用這項功能就斷線。
 */
final class Quake {
    static final String SRC_TREM = "資料來源：ExpTech Studio TREM（exptech.dev）・非商業使用・非官方資訊，以中央氣象署發布為準";
    static final String SRC_CWA = "資料來源：中央氣象署、ExpTech Studio（exptech.dev）";
    static final String[] LEVEL = {"0 級", "1 級", "2 級", "3 級", "4 級", "5 弱", "5 強", "6 弱", "6 強", "7 級"};
    static final int SHAKE = 1, REPORT = 2;

    /** 各縣市的郵遞區號範圍（成對的起訖），順序同 Weather.KEYS。 */
    private static final int[][] ZIP = {
            {200, 206}, {100, 116}, {207, 208, 220, 253}, {320, 338}, {300, 300}, {302, 315}, {350, 369}, {400, 439},
            {500, 530}, {540, 558}, {630, 655}, {600, 600}, {602, 625}, {700, 745}, {800, 852}, {900, 947}, {260, 272}, {970, 983},
            {950, 966}, {880, 885}, {890, 896}, {209, 212}};

    /** 一筆要顯示的事件（建好就不再改）。 */
    static final class Ev {
        int kind;
        int local, max;        // 0–9：設定的縣市、全臺最大
        float mag, depth;
        String loc = "";
        long time;             // 發震／發報時間（Unix 毫秒）
        long until;            // 顯示到什麼時候（elapsedRealtime）
        boolean fin;
    }

    volatile boolean on;
    volatile int city = 1;
    volatile long touched;
    volatile Ev ev;
    volatile int seq;

    private Thread thread;
    private final HashMap<String, Integer> serials = new HashMap<>();
    private volatile HttpURLConnection conn;

    void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "quake");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private boolean wanted() {
        return on && SystemClock.uptimeMillis() - touched < 8000;
    }

    private void loop() {
        long wait = 3000;
        while (true) {
            try {
                if (!wanted()) {
                    Thread.sleep(1500);
                    wait = 3000;
                    continue;
                }
                int code = stream();
                // 文件的重連規則：3 秒起加倍到 60 秒，加隨機延遲；429 至少等 60 秒；請求本身有錯就不要一直試
                if (code == 200) wait = 3000;
                else if (code == 429) wait = 65_000;
                else if (code == 400 || code == 401 || code == 403) wait = 600_000;
                else wait = Math.min(60_000, wait * 2);
                Thread.sleep(wait + (long) (Math.random() * 1500));
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    /** 連上去一直讀到斷線或不需要了；回傳 HTTP 狀態（連不上＝0）。 */
    private int stream() {
        HttpURLConnection c = null;
        int code = 0;
        try {
            c = (HttpURLConnection) new URL("https://api.lb.exptech.dev/api/v1/sse?topics=trem.intensity.v1,eq.report.v1").openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout(90_000);      // 90 秒沒收到任何東西＝斷線
            c.setRequestProperty("Accept", "text/event-stream");
            conn = c;
            code = c.getResponseCode();
            if (code != 200) return code;
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"), 16384);
            String line, event = "";
            StringBuilder data = new StringBuilder();
            while ((line = in.readLine()) != null) {
                if (!wanted()) break;
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        try {
                            handle(event, data.toString());
                        } catch (Throwable ignored) {
                        }
                    }
                    if ("close".equals(event)) break;
                    event = "";
                    data.setLength(0);
                } else if (line.startsWith("event:")) event = line.substring(6).trim();
                else if (line.startsWith("data:")) data.append(line.substring(5).trim());
            }
        } catch (Throwable ignored) {
        } finally {
            conn = null;
            if (c != null) c.disconnect();
        }
        return code;
    }

    private void handle(String event, String data) throws Exception {
        if ("trem.intensity.v1".equals(event)) intensity(unzip(data), System.currentTimeMillis());
        else if ("eq.report.v1".equals(event)) report(unzip(data), System.currentTimeMillis());
    }

    private static String unzip(String b64) throws Exception {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.decode(b64, Base64.DEFAULT)))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static final Pattern AREA = Pattern.compile("<Area level=\"([^\"]+)\">(.*?)</Area>", Pattern.DOTALL);
    private static final Pattern TOWN = Pattern.compile("code=\"(\\d+)\"");

    private static String tag(String xml, String name, int from) {
        int a = xml.indexOf("<" + name + ">", from);
        if (a < 0) return "";
        int b = xml.indexOf("</" + name + ">", a);
        return b < 0 ? "" : xml.substring(a + name.length() + 2, b).trim();
    }

    /** 震度速報的記號（0–4、5-、5+、6-、6+、7）→ 0–9。 */
    private static int level(String s) {
        switch (s) {
            case "5-": return 5;
            case "5+": return 6;
            case "6-": return 7;
            case "6+": return 8;
            case "7": return 9;
            default:
                try {
                    return Math.max(0, Math.min(4, Integer.parseInt(s)));
                } catch (Exception e) {
                    return 0;
                }
        }
    }

    private boolean inCity(int zip) {
        int[] z = ZIP[Math.max(0, Math.min(ZIP.length - 1, city))];
        for (int i = 0; i + 1 < z.length; i += 2) if (zip >= z[i] && zip <= z[i + 1]) return true;
        return false;
    }

    /** TREM 震度速報（XML）。同一場搖晃後到的報取代先到的。 */
    void intensity(String xml, long nowMs) throws Exception {
        int head = Math.max(0, xml.indexOf("<Head>"));
        String id = tag(xml, "EventID", head);
        int serial = Integer.parseInt(tag(xml, "Serial", head));
        Integer seen = serials.get(id);
        if (seen != null && serial <= seen) return;
        if (serials.size() > 64) serials.clear();
        serials.put(id, serial);
        Ev e = new Ev();
        e.kind = SHAKE;
        e.fin = "最終".equals(tag(xml, "InfoType", head));
        e.max = level(tag(xml, "MaxInt", 0));
        Matcher a = AREA.matcher(xml);
        while (a.find()) {
            int lv = level(a.group(1));
            Matcher t = TOWN.matcher(a.group(2));
            while (t.find()) if (inCity(Integer.parseInt(t.group(1)))) e.local = Math.max(e.local, lv);
        }
        String dt = tag(xml, "ReportDateTime", head);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT+8"));
        e.time = dt.length() >= 19 ? f.parse(dt.substring(0, 19)).getTime() : nowMs;
        // 連線時會補送 240 秒內的舊報：照發報時間算還要顯示多久（最終報再留 90 秒，其餘留 240 秒）
        long left = Math.min(e.time + (e.fin ? 90_000L : 240_000L) - nowMs, 240_000L);
        if (left <= 0) return;
        Ev cur = ev;
        if (cur != null && cur.kind == REPORT && SystemClock.elapsedRealtime() < cur.until) return;   // 正式報告已經出來了
        e.until = SystemClock.elapsedRealtime() + left;
        ev = e;
        seq++;
    }

    /** 中央氣象署地震報告（JSON）。 */
    void report(String json, long nowMs) throws Exception {
        JSONObject d = new JSONObject(json).getJSONObject("data");
        Ev e = new Ev();
        e.kind = REPORT;
        e.time = d.optLong("time");
        if (Math.abs(nowMs - e.time) > 20 * 60_000L) return;      // 回填的舊報告
        e.mag = (float) d.optDouble("mag", 0);
        e.depth = (float) d.optDouble("depth", 0);
        String loc = d.optString("loc", "");
        int p = loc.indexOf("(位於");
        e.loc = p >= 0 ? loc.substring(p + 3).replace(")", "").trim() : loc.replaceAll("\\s+", " ").trim();
        JSONObject list = d.optJSONObject("list");
        String name = Weather.NAMES[Math.max(0, Math.min(Weather.NAMES.length - 1, city))];
        if (list != null) {
            for (Iterator<String> it = list.keys(); it.hasNext(); ) {
                String k = it.next();
                int v = Math.max(0, Math.min(9, list.getJSONObject(k).optInt("int")));
                e.max = Math.max(e.max, v);
                if (k.equals(name)) e.local = v;
            }
        }
        e.fin = true;
        e.until = SystemClock.elapsedRealtime() + 180_000L;
        ev = e;
        seq++;
    }

    /** 除錯：塞一筆假資料走同一套解析（1＝震度速報、2＝地震報告）。 */
    void test(int what) {
        long now = System.currentTimeMillis();
        try {
            if (what == 1) {
                SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("GMT+8"));
                intensity("<Report><Head><ReportDateTime>" + f.format(new java.util.Date(now)) + ".000+08:00</ReportDateTime><EventID>T" + now
                        + "</EventID><InfoType>更新</InfoType><Serial>2</Serial></Head><Body><Intensity><Observation><MaxInt>5-</MaxInt>"
                        + "<Area level=\"5-\"><Town code=\"970\"></Town></Area><Area level=\"3\"><Town code=\"100\"></Town><Town code=\"220\"></Town></Area>"
                        + "<Area level=\"2\"><Town code=\"400\"></Town></Area></Observation></Intensity></Body></Report>", now);
            } else {
                report("{\"reason\":0,\"data\":{\"id\":\"T\",\"lat\":23.62,\"lon\":120.66,\"depth\":10.5,\"loc\":\"雲林縣政府東南東方  23.2  公里 (位於雲林縣古坑鄉)\","
                        + "\"mag\":4.2,\"time\":" + (now - 240_000L) + ",\"list\":{\"雲林縣\":{\"int\":3,\"town\":{}},\"臺北市\":{\"int\":1,\"town\":{}}}}}", now);
            }
        } catch (Throwable ignored) {
        }
    }
}
