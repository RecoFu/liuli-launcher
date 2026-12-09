package com.snellglass.tv;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 金融圈資訊列的資料：只抓指標、只顯示，不做自選、不給任何買賣建議。
 * 來源都不用金鑰，由電視直接連：加權指數（證交所基本市況）、台指期日夜盤（期交所行情）、
 * 美股三大指數、VIX、台積電 ADR 與美元台幣（Yahoo Finance 的圖表接口，非正式）、加密貨幣（CoinGecko）、除息預告（證交所開放資料）。
 * 沒人看金融圈模式就不抓；抓不到就留著舊的。
 */
final class Finance {
    static final class Q {
        final double last, prev;
        /** 今天到現在的走勢（5 分鐘一點，舊到新）；沒有就是 null。 */
        float[] h;

        Q(double last, double prev) {
            this.last = last;
            this.prev = prev;
        }

        double diff() {
            return last - prev;
        }

        double pct() {
            return prev > 0 ? (last - prev) / prev * 100.0 : 0;
        }
    }

    volatile long touched;
    volatile int seq;
    volatile Q taiex, txf, dji, spx, ndq, twd, btc, eth, vix, tsm;
    /** 加權指數今天的最高、最低；0＝沒有。 */
    volatile double taiexHi, taiexLo;
    /** 加權指數今天的走勢（Yahoo 的 5 分鐘線）；台指期沒有現成的，用自己每分鐘記下來的。 */
    volatile float[] taiexH, txfH;
    private final float[] txRing = new float[300];
    private int txN;
    private long txAt;
    private boolean txWasNight;
    /** 加權指數的累計成交金額（億元）；-1＝沒有。 */
    volatile double turnover = -1;
    volatile boolean txNight, txClosed;
    volatile String txName = "";
    /** 權值股與大型 ETF 接下來的除息（每筆一行）；null＝還沒抓到。 */
    volatile String[] exDiv;
    /** 公開申購（抽籤）：還沒截止的，每筆「12/16–18 名稱 承銷價」；來源是證交所的抽籤日程表。 */
    volatile String[] subs;

    private static final HashSet<String> HEAVY = new HashSet<>(Arrays.asList("2330", "2317", "2454", "2308", "2382", "2881", "2882", "2891",
            "2412", "3711", "2303", "2886", "2884", "1301", "1303", "2002", "0050", "0056", "00878", "00919", "006208", "00929"));
    /** 抓過一輪了嗎（抓過還是空的＝抓不到，不是還在讀）；各組最後一次成功的時間（elapsedRealtime，0＝還沒成功過）。 */
    volatile boolean fastTried, slowTried;
    volatile long idxOk, txOk, slowOk;
    /** 證交所公告的休市日（西元 yyyymmdd）；null＝還沒抓到（只當週末休市）。 */
    volatile HashSet<Integer> closed;
    private long fastAt, slowAt, divAt, holAt;

    /** 這一組多久沒抓到新資料就算「沒更新」。 */
    boolean stale(long okAt) {
        return okAt != 0 && SystemClock.elapsedRealtime() - okAt > 10 * 60_000L;
    }

    /** 這一天（台北時間）台股休市嗎：週末，或證交所休市日表裡的日子。 */
    boolean twClosed(Calendar c) {
        int dow = c.get(Calendar.DAY_OF_WEEK);
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) return true;
        HashSet<Integer> h = closed;
        return h != null && h.contains(c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH));
    }

    /**
     * 證交所的休市日表（openapi 的 holidaySchedule）：每筆 {Name, Date（民國 yyymmdd）, Weekday, Description}。
     * 表裡混著「國曆新年開始交易日」「農曆春節前最後交易日」這種照常交易的日子，名稱有「交易日」的不算休市；
     * 「市場無交易，僅辦理結算交割作業」算休市。
     */
    static HashSet<Integer> holidays(String json) throws Exception {
        JSONArray a = new JSONArray(json);
        HashSet<Integer> out = new HashSet<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            if (o.optString("Name").contains("交易日")) continue;
            try {
                out.add(Integer.parseInt(o.optString("Date").trim()) + 19110000);
            } catch (Exception ignored) {
            }
        }
        return out;
    }
    private Thread thread;

    synchronized void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "finance");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    static Calendar taipei() {
        return Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
    }

    private void loop() {
        while (true) {
            try {
                Thread.sleep(2000);
                if (SystemClock.uptimeMillis() - touched > 5000) continue;
                long now = SystemClock.elapsedRealtime();
                Calendar c = taipei();
                int dow = c.get(Calendar.DAY_OF_WEEK), min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
                // 休市日表：一天抓兩次就夠（還沒抓到時每 10 分鐘再試）
                if (holAt == 0 || now - holAt > (closed == null ? 10 * 60_000L : 12 * 3600_000L)) {
                    holAt = now;
                    try {
                        closed = holidays(http("https://openapi.twse.com.tw/v1/holidaySchedule/holidaySchedule", null));
                    } catch (Throwable ignored) {
                    }
                    seq++;
                }
                boolean weekday = !twClosed(c);
                boolean day = weekday && min >= 8 * 60 + 45 && min < 15 * 60;
                boolean live = weekday && (min >= 8 * 60 + 45 && min <= 13 * 60 + 50 || min >= 15 * 60) || dow != Calendar.SUNDAY && dow != Calendar.MONDAY && min < 5 * 60 + 5;
                if (fastAt == 0 || now - fastAt > (live ? 15_000L : 180_000L)) {
                    fastAt = now;
                    try {
                        index();
                    } catch (Throwable ignored) {
                    }
                    try {
                        futures(!day);
                    } catch (Throwable ignored) {
                    }
                    fastTried = true;
                    seq++;
                }
                if (slowAt == 0 || now - slowAt > 60_000L) {
                    slowAt = now;
                    Q q;
                    if ((q = yahoo("%5ETWII")) != null) taiexH = q.h;
                    if ((q = yahoo("%5EDJI")) != null) dji = q;
                    if ((q = yahoo("%5EGSPC")) != null) spx = q;
                    if ((q = yahoo("%5EIXIC")) != null) ndq = q;
                    if ((q = yahoo("%5EVIX")) != null) vix = q;
                    if ((q = yahoo("TSM")) != null) tsm = q;
                    if ((q = yahoo("TWD=X")) != null) {
                        twd = q;
                        slowOk = now;
                    }
                    try {
                        JSONObject j = new JSONObject(http("https://api.coingecko.com/api/v3/simple/price?ids=bitcoin,ethereum&vs_currencies=usd&include_24hr_change=true", null));
                        Q bh = yahoo("BTC-USD"), b0 = coin(j.getJSONObject("bitcoin"));
                        if (b0 != null && bh != null) b0.h = bh.h;
                        btc = b0;
                        eth = coin(j.getJSONObject("ethereum"));
                    } catch (Throwable ignored) {
                    }
                    slowTried = true;
                    seq++;
                }
                if (divAt == 0 || now - divAt > (exDiv == null ? 10 * 60_000L : 6 * 3600_000L)) {
                    divAt = now;
                    try {
                        exDiv = dividends(http("https://openapi.twse.com.tw/v1/exchangeReport/TWT48U_ALL", null), c);
                    } catch (Throwable ignored) {
                    }
                    try {
                        subs = subscriptions(http("https://www.twse.com.tw/rwd/zh/announcement/publicForm?response=json", null), c);
                    } catch (Throwable ignored) {
                    }
                    seq++;
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static double num(String s) {
        try {
            return Double.parseDouble(s.replace(",", "").trim());
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /** 加權指數：z 最新、y 昨收、m 累計成交金額（十萬元）。 */
    private void index() throws Exception {
        JSONObject o = new JSONObject(http("https://mis.twse.com.tw/stock/api/getStockInfo.jsp?ex_ch=tse_t00.tw&json=1&delay=0", null))
                .getJSONArray("msgArray").getJSONObject(0);
        double z = num(o.optString("z")), y = num(o.optString("y")), m = num(o.optString("m"));
        if (!Double.isNaN(z) && !Double.isNaN(y)) {
            taiex = new Q(z, y);
            idxOk = SystemClock.elapsedRealtime();
        }
        if (!Double.isNaN(m)) turnover = m / 1000.0;
        double h = num(o.optString("h")), l = num(o.optString("l"));
        if (!Double.isNaN(h) && !Double.isNaN(l)) {
            taiexHi = h;
            taiexLo = l;
        }
    }

    /** 台指期近月：日盤或夜盤；順便拿現貨當加權指數的備援。 */
    private void futures(boolean night) throws Exception {
        String body = "{\"MarketType\":\"" + (night ? "1" : "0") + "\",\"SymbolType\":\"F\",\"KindID\":\"1\",\"CID\":\"TXF\",\"ExpireMonth\":\"\","
                + "\"RowSize\":\"全部\",\"PageNo\":\"\",\"SortColumn\":\"\",\"AscDesc\":\"A\"}";
        JSONArray a = new JSONObject(http("https://mis.taifex.com.tw/futures/api/getQuoteList", body)).getJSONObject("RtData").getJSONArray("QuoteList");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String id = o.optString("SymbolID");
            double last = num(o.optString("CLastPrice")), ref = num(o.optString("CRefPrice"));
            if (id.endsWith("-S") && taiex == null && !Double.isNaN(last) && !Double.isNaN(ref)) taiex = new Q(last, ref);
            if ((id.endsWith("-F") || id.endsWith("-M")) && !Double.isNaN(last) && !Double.isNaN(ref)) {
                txf = new Q(last, ref);
                long t = SystemClock.elapsedRealtime();
                if (night != txWasNight) txN = 0;            // 換盤：重新記
                txWasNight = night;
                if (!"TC".equals(o.optString("Status")) && (txN == 0 || t - txAt >= 60_000L)) {
                    txAt = t;
                    if (txN == txRing.length) {
                        System.arraycopy(txRing, 1, txRing, 0, txN - 1);
                        txN--;
                    }
                    txRing[txN++] = (float) last;
                    if (txN >= 2) txfH = Arrays.copyOf(txRing, txN);
                }
                txOk = SystemClock.elapsedRealtime();
                txNight = night;
                txClosed = "TC".equals(o.optString("Status"));
                txName = o.optString("DispCName");
                return;
            }
        }
    }

    private static Q yahoo(String sym) {
        try {
            JSONObject r = new JSONObject(http("https://query1.finance.yahoo.com/v8/finance/chart/" + sym + "?interval=5m&range=1d", null))
                    .getJSONObject("chart").getJSONArray("result").getJSONObject(0);
            JSONObject m = r.getJSONObject("meta");
            double p = m.optDouble("regularMarketPrice"), y = m.optDouble("chartPreviousClose");
            if (Double.isNaN(p) || Double.isNaN(y)) return null;
            Q q = new Q(p, y);
            try {
                JSONArray cl = r.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0).getJSONArray("close");
                float[] h = new float[cl.length()];
                int n = 0;
                for (int i = 0; i < cl.length(); i++) {
                    double v = cl.optDouble(i);
                    if (!Double.isNaN(v) && v > 0) h[n++] = (float) v;
                }
                if (n >= 2) q.h = Arrays.copyOf(h, n);
            } catch (Throwable ignored) {
            }
            return q;
        } catch (Throwable e) {
            return null;
        }
    }

    private static Q coin(JSONObject o) {
        double p = o.optDouble("usd"), ch = o.optDouble("usd_24h_change");
        return Double.isNaN(p) ? null : new Q(p, Double.isNaN(ch) ? p : p / (1.0 + ch / 100.0));
    }

    /** 除權除息預告表：只留權值股與大型 ETF、今天以後的，照日期排前兩筆。 */
    static String[] dividends(String json, Calendar today) throws Exception {
        JSONArray a = new JSONArray(json);
        int t = (today.get(Calendar.YEAR) - 1911) * 10000 + (today.get(Calendar.MONTH) + 1) * 100 + today.get(Calendar.DAY_OF_MONTH);
        ArrayList<String> out = new ArrayList<>();
        ArrayList<Integer> keys = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            if (!HEAVY.contains(o.optString("Code"))) continue;
            int d;
            try {
                d = Integer.parseInt(o.optString("Date"));
            } catch (Exception e) {
                continue;
            }
            if (d < t) continue;
            double cash = num(o.optString("CashDividend"));
            String s = d / 100 % 100 + "/" + d % 100 + " " + o.optString("Name") + (Double.isNaN(cash) ? "" : String.format(Locale.US, " %.2f", cash));
            int k = 0;
            while (k < keys.size() && keys.get(k) <= d) k++;
            keys.add(k, d);
            out.add(k, s);
        }
        return out.toArray(new String[0]);
    }

    /** 抽籤日程表 → 申購還沒截止的那幾筆，照申購開始日排。欄位照表頭的名字找，不靠固定位置。 */
    static String[] subscriptions(String json, Calendar today) throws Exception {
        JSONObject j = new JSONObject(json);
        JSONArray f = j.getJSONArray("fields"), a = j.getJSONArray("data");
        int iName = -1, iFrom = -1, iTo = -1, iPrice = -1;
        for (int i = 0; i < f.length(); i++) {
            String n = f.getString(i).trim();
            if (n.equals("證券名稱")) iName = i;
            else if (n.equals("申購開始日")) iFrom = i;
            else if (n.equals("申購結束日")) iTo = i;
            else if (n.equals("承銷價(元)")) iPrice = i;
        }
        if (iName < 0 || iFrom < 0 || iTo < 0 || iPrice < 0) return new String[0];
        int t = (today.get(Calendar.YEAR) - 1911) * 10000 + (today.get(Calendar.MONTH) + 1) * 100 + today.get(Calendar.DAY_OF_MONTH);
        ArrayList<String> out = new ArrayList<>();
        ArrayList<Integer> keys = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONArray r = a.getJSONArray(i);
            int from, to;
            try {
                from = Integer.parseInt(r.getString(iFrom).replace("/", "").trim());
                to = Integer.parseInt(r.getString(iTo).replace("/", "").trim());
            } catch (Exception e) {
                continue;
            }
            if (to < t) continue;
            double price = num(r.getString(iPrice));
            String s = from / 100 % 100 + "/" + from % 100 + "–" + (to / 100 % 100 == from / 100 % 100 ? "" : to / 100 % 100 + "/") + to % 100 + " " + r.getString(iName).trim()
                    + (Double.isNaN(price) ? "" : " " + (price == Math.rint(price) ? String.valueOf((long) price) : String.valueOf(price)));
            int k = 0;
            while (k < keys.size() && keys.get(k) <= from) k++;
            keys.add(k, from);
            out.add(k, s);
        }
        return out.toArray(new String[0]);
    }

    static String http(String address, String post) throws Exception {
        HttpURLConnection c = Net.open(address);
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        if (post != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.getOutputStream().write(post.getBytes("UTF-8"));
        }
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }
}
