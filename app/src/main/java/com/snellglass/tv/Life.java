package com.snellglass.tv;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 生活通資訊列的資料，全部是政府或公營事業公開、不用金鑰的來源，由電視直接連：
 * 油價（台灣中油牌價）、用電（台電今日電力資訊）、統一發票中獎號碼（財政部 RSS）、
 * 蔬果批發行情（農業部，台北一市場）、災防假（天然災害停止上班上課，行政院人事行政總處的公告頁，解析在 Leave）。
 * 有人在看生活通（或輪播有排到它）才抓；抓不到就留著舊的。只顯示公告的數字，不做預測。
 */
final class Life {
    volatile long touched;
    /** 每換一次資料加一：畫面看這個決定要不要重畫。 */
    volatile int seq;

    /** 92、95、98、超級柴油（元／公升）；null＝還沒抓到。 */
    volatile float[] oil;
    volatile String oilDate = "";
    volatile boolean oilTried, leaveTried;

    /** 目前用電（萬瓩）；-1＝還沒抓到。 */
    volatile float load = -1f, util, peak, cap, resvRate;
    /** 台電的備轉燈號：G 綠、Y 黃、O 橘、R 紅、B 黑。 */
    volatile String light = "";
    volatile boolean powerTried;

    /** 統一發票：最近兩期（兩期都還可能在領獎期間）。 */
    static final class Invoice {
        String term = "", special = "", grand = "";
        String[] first = new String[0];
    }

    volatile Invoice[] invoices;
    volatile boolean invTried;

    static final class Crop {
        final String name;
        final float price, prev;        // 元／公斤；prev＜0＝沒有前一個交易日可比

        Crop(String name, float price, float prev) {
            this.name = name;
            this.price = price;
            this.prev = prev;
        }
    }

    /** 物價（蔬果、蛋肉水產）：每天的價格和歷史。 */
    final Prices prices = new Prices();

    volatile Crop[] crops;
    volatile String cropDate = "";
    volatile boolean cropTried;

    /** 災防假（天然災害停止上班上課）：每個縣市一筆；長度 0＝公告頁上沒有任何狀況；null＝還沒抓到。 */
    volatile Leave.Row[] leave;
    /** 公告頁自己寫的更新時間（「12/9 21:10」）：各縣市隨時會改，畫面上要帶著。 */
    volatile String leaveAt = "";
    /** 除錯：不連線，改用這份網頁原始碼（拿以前颱風天的公告頁看版面）。 */
    static volatile String fakeLeave;

    private long oilAt, powerAt, invAt, cropAt, offAt;
    /** 存快取的資料夾（MainActivity 一開始就設好）。 */
    static volatile java.io.File dir;
    /** 蔬果行情是什麼時候抓的（「12/9 更新」）；空字串＝還沒有。 */
    volatile String cropSaved = "";
    private long cropTime;         // 上次成功抓到的時間（System.currentTimeMillis）
    private boolean cropLoaded;

    /** 蔬果行情一天只抓一次（農業部的主機常常連不上，抓太勤也沒有意義：一天只有一個交易日）。抓到就存起來，下次開機、或主機連不上時先用存的。 */
    private void cropLoad() {
        cropLoaded = true;
        try {
            java.io.File fl = new java.io.File(dir, "crops.txt");
            if (dir == null || !fl.exists()) return;
            byte[] b = new byte[(int) fl.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(fl)) {
                int n = 0, k;
                while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            }
            String[] ln = new String(b, "UTF-8").split("\n");
            String[] h = ln[0].split("\\|");
            ArrayList<Crop> out = new ArrayList<>();
            for (int i = 1; i < ln.length; i++) {
                String[] c = ln[i].split(",");
                if (c.length == 3) out.add(new Crop(c[0], Float.parseFloat(c[1]), Float.parseFloat(c[2])));
            }
            if (out.isEmpty() || h.length < 2) return;
            cropTime = Long.parseLong(h[0]);
            cropDate = h[1];
            cropSaved = new java.text.SimpleDateFormat("M/d", java.util.Locale.US).format(new java.util.Date(cropTime)) + " 更新";
            crops = out.toArray(new Crop[0]);
        } catch (Throwable ignored) {
        }
    }

    private void cropSave() {
        try {
            if (dir == null || crops == null) return;
            StringBuilder sb = new StringBuilder().append(cropTime).append('|').append(cropDate);
            for (Crop c : crops) sb.append('\n').append(c.name).append(',').append(c.price).append(',').append(c.prev);
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(dir, "crops.txt"))) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
        } catch (Throwable ignored) {
        }
    }
    private Thread thread;

    synchronized void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "life");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    // ---- 用電的趨勢：生活通的詳細頁開著才抓（都是台電的開放資料）
    volatile long extraTouched;
    /** 今年每天的備轉容量率（%），舊到新；resvDay 是對應的日期（M/D）。 */
    volatile float[] resvH;
    volatile String[] resvDay;
    /** 未來一週的預估：{M/D, 備轉容量率, 備轉容量（萬瓩）}。 */
    volatile String[][] fore;
    static final String[] MIX = {"燃氣", "燃煤", "核能", "風力", "太陽能", "水力", "汽電共生", "燃油", "儲能與其他"};
    /** 現在各類發電的量（MW），照 MIX 的順序；mixAt 是資料時間。 */
    volatile float[] mix;
    volatile String mixAt = "";
    /** 各類發電每天尖峰時段的佔比（%），[類別][天]，舊到新，最多一年。 */
    volatile float[][] mixH;
    /** 各區的發電與用電：{區域, 發電（萬瓩）, 用電（萬瓩）}。 */
    volatile String[][] region;
    private long mixT, histT, resT, oilHT;
    /** 四種油每次調價後的牌價（1999 年至今，舊到新）和生效日（yyyy-MM-dd）；順序 92、95、98、柴油。 */
    volatile float[][] oilH;
    volatile String[][] oilHDay;

    private void oilHistory() {
        float[][] h = new float[4][];
        String[][] d = new String[4][];
        Pattern p = Pattern.compile("(?s)<牌價生效時間>([0-9-]{10}).*?<參考牌價>([0-9.]+)</參考牌價>");
        for (int k = 0; k < 4; k++) {
            try {
                Matcher m = p.matcher(Feeds.get("https://vipmbr.cpc.com.tw/CPCSTN/ListPriceWebService.asmx/getCPCMainProdListPrice_Historical?prodid=" + (k + 1)));
                ArrayList<String> day = new ArrayList<>();
                ArrayList<Float> val = new ArrayList<>();
                while (m.find()) {
                    day.add(m.group(1));
                    val.add(Float.parseFloat(m.group(2)));
                }
                if (val.size() < 2) return;
                h[k] = new float[val.size()];
                for (int i = 0; i < h[k].length; i++) h[k][i] = val.get(i);
                d[k] = day.toArray(new String[0]);
                Thread.sleep(400);
            } catch (Throwable e) {
                return;
            }
        }
        oilHDay = d;
        oilH = h;
    }

    /** 一座水庫：有效蓄水量（萬立方公尺）、蓄水率（%）、資料時間。 */
    static final class Res {
        String name = "", at = "";
        float vol, pct;
    }

    volatile Res[] reservoirs;
    /** 水庫資料是從哪裡來的（畫面上要標）。 */
    volatile String resFrom = "";
    volatile boolean resTried;

    /** 各縣市主要靠哪幾座水庫供水（概略；沒列的縣市以河川、地下水或小型水庫為主）。 */
    static String[] supply(String city, String town) {
        String[] t = TownWater.find(city, town);
        return t != null ? t : supply(city);
    }

    static String[] supply(String city) {
        String c = city.replace('台', '臺');
        if (c.startsWith("基隆")) return new String[]{"新山"};
        if (c.startsWith("臺北")) return new String[]{"翡翠"};
        if (c.startsWith("新北")) return new String[]{"翡翠", "石門"};
        if (c.startsWith("桃園")) return new String[]{"石門"};
        if (c.startsWith("新竹")) return new String[]{"寶山第二", "永和山", "石門"};
        if (c.startsWith("苗栗")) return new String[]{"永和山", "明德", "鯉魚潭"};
        if (c.startsWith("臺中")) return new String[]{"鯉魚潭", "德基"};
        if (c.startsWith("南投")) return new String[]{"日月潭"};
        if (c.startsWith("雲林")) return new String[]{"湖山"};
        if (c.startsWith("嘉義")) return new String[]{"仁義潭", "曾文"};
        if (c.startsWith("臺南")) return new String[]{"南化", "曾文", "烏山頭"};
        if (c.startsWith("高雄")) return new String[]{"南化", "阿公店"};
        if (c.startsWith("屏東")) return new String[]{"牡丹"};
        return new String[0];
    }

    private void reservoirs() {
        java.util.ArrayList<Res> l = new java.util.ArrayList<>();
        try {
            // 國家災害防救科技中心：名稱、有效蓄水量、蓄水率、時間
            for (String ln : Feeds.get("https://watch.ncdr.nat.gov.tw/php/list_reservoir_level_csv.php").split("\n")) {
                String[] c = ln.trim().split(",");
                if (c.length < 6 || !c[2].endsWith("水庫")) continue;
                Res r = new Res();
                r.name = c[2];
                r.vol = f0(c[3]);
                r.pct = f0(c[4]);
                r.at = c[5].length() >= 16 ? Integer.parseInt(c[5].substring(5, 7)) + "/" + Integer.parseInt(c[5].substring(8, 10)) + " " + c[5].substring(11, 16) : c[5];
                if (r.pct >= 0f) l.add(r);
            }
            if (!l.isEmpty()) resFrom = "國家災害防救科技中心";
        } catch (Throwable ignored) {
        }
        if (l.isEmpty()) try {
            // 備援：TaiwanStat 整理的水利署資料
            org.json.JSONObject o = new org.json.JSONObject(Feeds.get("https://water.taiwanstat.com/data/data.json"));
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                org.json.JSONObject x = o.getJSONObject(it.next());
                Res r = new Res();
                r.name = x.optString("name");
                r.vol = f0(x.optString("volumn"));
                r.pct = Math.min(100f, (float) x.optDouble("percentage", -1));
                r.at = x.optString("updateAt");
                if (r.pct >= 0f && r.name.endsWith("水庫")) l.add(r);
            }
            if (!l.isEmpty()) resFrom = "TaiwanStat（水利署資料）";
        } catch (Throwable ignored) {
        }
        if (!l.isEmpty()) reservoirs = l.toArray(new Res[0]);
        resTried = true;
    }
    private static final String TP = "https://service.taipower.com.tw/data/opendata/apply/file/";

    void extra() {
        extraTouched = SystemClock.uptimeMillis();
    }

    private static String md(String ymd) {
        return ymd.length() == 8 ? Integer.parseInt(ymd.substring(4, 6)) + "/" + Integer.parseInt(ymd.substring(6)) : ymd;
    }

    private static float f0(String s) {
        try {
            return Float.parseFloat(s.trim());
        } catch (Throwable e) {
            return 0f;
        }
    }

    private static int kind(String t) {
        return t.contains("燃氣") ? 0 : t.contains("燃煤") ? 1 : t.contains("核能") ? 2 : t.contains("風力") ? 3 : t.contains("太陽能") ? 4 : t.contains("水力") ? 5 : t.contains("汽電") ? 6
                : t.contains("油") ? 7 : 8;
    }

    private void extras(long now) {
        if (due(mixT, now, mix != null, 10 * 60_000L)) {
            mixT = now;
            try {
                String s = Feeds.get(TP + "d006001/001.json");
                org.json.JSONObject o = new org.json.JSONObject(s.substring(s.indexOf('{')));
                org.json.JSONArray a = o.getJSONArray("aaData");
                float[] v = new float[MIX.length];
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject r = a.getJSONObject(i);
                    String type = r.optString("機組類型"), val = r.optString("淨發電量(MW)");
                    if (!r.optString("機組名稱").startsWith("小計") || type.contains("儲能負載")) continue;
                    int p = val.indexOf('(');
                    v[kind(type)] += f0(p > 0 ? val.substring(0, p) : val);
                }
                String t = o.optString("DateTime");
                mixAt = t.length() >= 16 ? t.substring(11, 16) : "";
                mix = v;
            } catch (Throwable ignored) {
            }
            try {
                String[] ln = Feeds.get(TP + "d006019/001.csv").replace("\uFEFF", "").split("\n");
                java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
                for (int i = 1; i < ln.length; i++) {
                    String[] c = ln[i].trim().split(",");
                    if (c.length >= 4) l.add(new String[]{c[1], c[2], c[3]});
                }
                if (!l.isEmpty()) region = l.toArray(new String[0][]);
            } catch (Throwable ignored) {
            }
            seq++;
        }
        if (due(oilHT, now, oilH != null, 24 * 3600_000L)) {
            oilHT = now;
            oilHistory();
            seq++;
        }
        if (due(histT, now, resvH != null && mixH != null, 12 * 3600_000L)) {
            histT = now;
            try {
                String[] ln = Feeds.get(TP + "d006002/001.csv").split("\n");
                float[] h = new float[ln.length];
                String[] d = new String[ln.length];
                int n = 0;
                for (int i = 1; i < ln.length; i++) {
                    String[] c = ln[i].trim().split(",");
                    if (c.length < 3 || c[2].isEmpty()) continue;
                    d[n] = md(c[0]);
                    h[n++] = f0(c[2]);
                }
                if (n >= 2) {
                    resvDay = java.util.Arrays.copyOf(d, n);
                    resvH = java.util.Arrays.copyOf(h, n);
                }
            } catch (Throwable ignored) {
            }
            try {
                String[] ln = Feeds.get(TP + "d006007/001.csv").split("\n");
                java.util.ArrayList<String[]> l = new java.util.ArrayList<>();
                for (int i = 1; i < ln.length; i++) {
                    String[] c = ln[i].trim().split(",");
                    if (c.length >= 5) l.add(new String[]{md(c[0]), c[3], c[4]});
                }
                if (!l.isEmpty()) fore = l.toArray(new String[0][]);
            } catch (Throwable ignored) {
            }
            try {
                // 每天尖峰時段各機組的發電量；欄位照電廠排：核能 7–12、燃煤 13–36、汽電共生 37、燃氣 38–49、燃油 50–52、水力 53–68、風力 69、太陽能 70
                String[] ln = Feeds.get(TP + "d006005/001.csv").split("\n");
                int from = Math.max(1, ln.length - 365), n = 0;
                float[][] h = new float[8][ln.length - from];
                for (int i = from; i < ln.length; i++) {
                    String[] c = ln[i].trim().split(",", -1);
                    if (c.length < 71) continue;
                    float[] v = new float[8];
                    float sum = 0f;
                    for (int k = 7; k <= 70; k++) {
                        float x = f0(c[k]);
                        v[k <= 12 ? 2 : k <= 36 ? 1 : k == 37 ? 6 : k <= 49 ? 0 : k <= 52 ? 7 : k <= 68 ? 5 : k == 69 ? 3 : 4] += x;
                        sum += x;
                    }
                    if (sum <= 0f) continue;
                    for (int k = 0; k < 8; k++) h[k][n] = v[k] / sum * 100f;
                    n++;
                }
                if (n >= 2) {
                    // 每天的佔比跳動很大（假日、天氣），取 7 天平均才看得出趨勢
                    for (int k = 0; k < 8; k++) {
                        float[] o = new float[n];
                        for (int i = 0; i < n; i++) {
                            float sm = 0f;
                            int cnt = 0;
                            for (int j = Math.max(0, i - 6); j <= i; j++, cnt++) sm += h[k][j];
                            o[i] = sm / cnt;
                        }
                        h[k] = o;
                    }
                    mixH = h;
                }
            } catch (Throwable ignored) {
            }
            seq++;
        }
    }

    private static boolean due(long at, long now, boolean ok, long every) {
        return at == 0 || now - at > (ok ? every : 3 * 60_000L);
    }

    private void loop() {
        while (true) {
            try {
                Thread.sleep(1500);
                if (SystemClock.uptimeMillis() - touched > 5000) continue;
                long now = SystemClock.elapsedRealtime();
                if (due(offAt, now, leave != null, 5 * 60_000L)) {       // 宣布之後到隔天早上都可能再改：每 5 分鐘看一次
                    offAt = now;
                    try {
                        String fk = fakeLeave, html = fk != null ? fk : Feeds.get("https://www.dgpa.gov.tw/typh/daily/nds.html");
                        Leave.Row[] rows = Leave.parse(html);
                        leaveAt = Leave.updated(html);
                        leave = rows;
                    } catch (Throwable ignored) {
                    }
                    leaveTried = true;
                    seq++;
                }
                if (due(powerAt, now, load >= 0f, 10 * 60_000L)) {
                    powerAt = now;
                    try {
                        power(Feeds.get("https://service.taipower.com.tw/data/opendata/apply/file/d006020/001.json"));
                    } catch (Throwable ignored) {
                    }
                    powerTried = true;
                    seq++;
                }
                if (SystemClock.uptimeMillis() - extraTouched < 8000) extras(now);
                if (due(oilAt, now, oil != null, 6 * 3600_000L)) {
                    oilAt = now;
                    try {
                        oil(Feeds.get("https://vipmbr.cpc.com.tw/CPCSTN/ListPriceWebService.asmx/getCPCMainProdListPrice_XML"));
                    } catch (Throwable ignored) {
                    }
                    oilTried = true;
                    seq++;
                }
                if (due(invAt, now, invoices != null, 6 * 3600_000L)) {
                    invAt = now;
                    try {
                        invoices = parseInvoice(Feeds.get("https://invoice.etax.nat.gov.tw/invoice.xml"));
                    } catch (Throwable ignored) {
                    }
                    invTried = true;
                    seq++;
                }
                if (prices.step()) seq++;
                // 備用：行情站連續三天沒有新的蔬菜行情，才改問農業部開放資料（那台主機常常連不上），抓到的併進同一份歷史
                if (prices.tried && prices.lastDay(Prices.VEG) < Prices.today() - 3 && (cropAt == 0 || now - cropAt > 6 * 3600_000L)) {
                    cropAt = now;
                    try {
                        crops();
                        Crop[] cr = crops;
                        String[] md = cropDate.split("/");
                        if (cr != null && md.length == 2) {
                            java.util.Calendar cal = java.util.Calendar.getInstance();
                            cal.set(java.util.Calendar.MONTH, Integer.parseInt(md[0]) - 1);
                            cal.set(java.util.Calendar.DAY_OF_MONTH, Integer.parseInt(md[1]));
                            int d = (int) ((cal.getTimeInMillis() + 8 * 3600_000L) / 86400_000L);
                            if (d > Prices.today() + 1) d -= 365;
                            for (Crop c : cr) for (Prices.Item it : prices.items) if (it.name.equals(c.name) && d > it.lastDay()) it.put(d, c.price);
                        }
                    } catch (Throwable ignored) {
                    }
                    seq++;
                }
                if (due(resT, now, reservoirs != null, 30 * 60_000L)) {
                    resT = now;
                    reservoirs();
                    seq++;
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "life", e);
            }
        }
    }

    private static String strip(String s) {
        return s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replaceAll("\\s+", " ").trim();
    }

    private void power(String json) throws Exception {
        JSONArray rec = new JSONObject(json).getJSONArray("records");
        JSONObject all = new JSONObject();
        for (int i = 0; i < rec.length(); i++) {
            JSONObject o = rec.getJSONObject(i);
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                all.put(k, o.get(k));
            }
        }
        float l = (float) all.optDouble("curr_load", -1);
        if (l <= 0f) return;
        util = (float) all.optDouble("curr_util_rate", 0);
        peak = (float) all.optDouble("fore_peak_dema_load", 0);
        cap = (float) all.optDouble("fore_maxi_sply_capacity", 0);
        resvRate = (float) all.optDouble("fore_peak_resv_rate", 0);
        light = all.optString("fore_peak_resv_indicator", "");
        load = l;
    }

    private void oil(String xml) {
        String[] names = {"92無鉛汽油", "95無鉛汽油", "98無鉛汽油", "超級柴油"};
        float[] v = new float[4];
        String date = "";
        Matcher m = Pattern.compile("(?s)<產品名稱>(.*?)</產品名稱>.*?<參考牌價_金額>(.*?)</參考牌價_金額>.*?<牌價生效日期>(.*?)</牌價生效日期>").matcher(xml);
        while (m.find()) {
            for (int i = 0; i < 4; i++) {
                if (!names[i].equals(m.group(1).trim()) || v[i] > 0f) continue;
                v[i] = Float.parseFloat(m.group(2).trim());
                String d = m.group(3).trim();                      // 民國 yyymmdd
                if (i == 1 && d.length() == 7) date = Integer.parseInt(d.substring(3, 5)) + "/" + Integer.parseInt(d.substring(5, 7));
            }
        }
        if (v[1] <= 0f) return;
        oilDate = date;
        oil = v;
    }

    static Invoice[] parseInvoice(String xml) {
        ArrayList<Invoice> out = new ArrayList<>();
        Matcher m = Pattern.compile("(?s)<item>.*?<title>(.*?)</title>.*?<description>(.*?)</description>").matcher(xml);
        while (m.find() && out.size() < 2) {
            Invoice v = new Invoice();
            v.term = strip(m.group(1).replace("<![CDATA[", "").replace("]]>", "")).replace("~", "–").replaceAll("\\s+", "");
            String d = m.group(2);
            Matcher a = Pattern.compile("特別獎[：:]\\s*(\\d{8})").matcher(d);
            if (a.find()) v.special = a.group(1);
            a = Pattern.compile("特獎[：:]\\s*(\\d{8})").matcher(d);
            if (a.find()) v.grand = a.group(1);
            a = Pattern.compile("頭獎[：:]([^<]*)").matcher(d);
            if (a.find()) {
                ArrayList<String> f = new ArrayList<>();
                Matcher n = Pattern.compile("\\d{8}").matcher(a.group(1));
                while (n.find()) f.add(n.group());
                v.first = f.toArray(new String[0]);
            }
            if (!v.special.isEmpty()) out.add(v);
        }
        if (out.isEmpty()) throw new IllegalStateException("no invoice");
        return out.toArray(new Invoice[0]);
    }

    /** 常買的幾樣：{查詢用的名稱, 顯示的名稱, 品項名稱要以什麼開頭（排除「球莖甘藍」「胡蘿蔔」這種）}。 */
    private static final String[][] CROPS = {
            {"甘藍", "高麗菜", "甘藍-"}, {"小白菜", "小白菜", "小白菜"}, {"青江白菜", "青江菜", "青江白菜"}, {"花椰菜", "花椰菜", "花椰菜"},
            {"番茄", "牛番茄", "番茄-牛"}, {"蘿蔔", "白蘿蔔", "蘿蔔-"}, {"胡蘿蔔", "紅蘿蔔", "胡蘿蔔"}, {"青蔥", "青蔥", "青蔥-"}, {"洋蔥", "洋蔥", "洋蔥"},
            {"香蕉", "香蕉", "香蕉"}, {"番石榴", "芭樂", "番石榴"}, {"鳳梨", "鳳梨", "鳳梨-"}};

    /** 每樣抓台北一市場最近幾個交易日，取當天交易量最大的品種的平均價，和它前一個交易日比。 */
    private void crops() throws Exception {
        ArrayList<Crop> out = new ArrayList<>();
        String latest = "";
        for (String[] c : CROPS) {
            try {
                JSONArray a = new JSONArray(Feeds.get("https://data.moa.gov.tw/Service/OpenData/FromM/FarmTransData.aspx?$top=40&Crop="
                        + URLEncoder.encode(c[0], "UTF-8") + "&Market=" + URLEncoder.encode("台北一", "UTF-8")));
                String day = "", code = "";
                double vol = -1, price = 0;
                for (int i = 0; i < a.length(); i++) {             // 最新的一天
                    JSONObject o = a.getJSONObject(i);
                    String d = o.optString("交易日期");
                    if (!o.optString("作物名稱").startsWith(c[2]) || o.optDouble("平均價", 0) <= 0) continue;
                    if (d.compareTo(day) > 0) {
                        day = d;
                        vol = -1;
                    }
                    if (d.equals(day) && o.optDouble("交易量", 0) > vol) {
                        vol = o.optDouble("交易量", 0);
                        price = o.optDouble("平均價", 0);
                        code = o.optString("作物代號");
                    }
                }
                if (day.isEmpty()) continue;
                String pday = "";
                double prev = -1;
                for (int i = 0; i < a.length(); i++) {             // 同一個品種的前一個交易日
                    JSONObject o = a.getJSONObject(i);
                    String d = o.optString("交易日期");
                    if (!code.equals(o.optString("作物代號")) || d.compareTo(day) >= 0 || d.compareTo(pday) <= 0 || o.optDouble("平均價", 0) <= 0) continue;
                    pday = d;
                    prev = o.optDouble("平均價", 0);
                }
                if (day.compareTo(latest) > 0) latest = day;
                out.add(new Crop(c[1], (float) price, (float) prev));
                Thread.sleep(600);
            } catch (InterruptedException e) {
                throw e;
            } catch (Throwable ignored) {
            }
        }
        Crop[] old = crops;
        if (out.isEmpty() || (old != null && out.size() < old.length * 2 / 3)) return;      // 只抓到零星幾樣：當作失敗，留著原本那一份
        String[] p = latest.split("\\.");
        cropDate = p.length == 3 ? Integer.parseInt(p[1]) + "/" + Integer.parseInt(p[2]) : "";
        crops = out.toArray(new Crop[0]);
        cropTime = System.currentTimeMillis();
        cropSaved = new java.text.SimpleDateFormat("M/d", java.util.Locale.US).format(new java.util.Date(cropTime)) + " 更新";
        cropSave();
    }
}
