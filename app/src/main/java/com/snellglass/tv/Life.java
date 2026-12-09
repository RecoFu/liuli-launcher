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
 * 蔬果批發行情（農業部，台北一市場）、天然災害停班停課（行政院人事行政總處的公告頁）。
 * 有人在看生活通（或輪播有排到它）才抓；抓不到就留著舊的。只顯示公告的數字，不做預測。
 */
final class Life {
    volatile long touched;
    /** 每換一次資料加一：畫面看這個決定要不要重畫。 */
    volatile int seq;

    /** 92、95、98、超級柴油（元／公升）；null＝還沒抓到。 */
    volatile float[] oil;
    volatile String oilDate = "";
    volatile boolean oilTried;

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

    volatile Crop[] crops;
    volatile String cropDate = "";
    volatile boolean cropTried;

    /** 停班停課：每筆 {縣市, 內容}；長度 0＝目前沒有；null＝還沒抓到。 */
    volatile String[][] offs;

    private long oilAt, powerAt, invAt, cropAt, offAt;
    private Thread thread;

    void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "life");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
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
                if (due(offAt, now, offs != null, 10 * 60_000L)) {
                    offAt = now;
                    try {
                        offs = parseOff(Feeds.get("https://www.dgpa.gov.tw/typh/daily/nds.html"));
                    } catch (Throwable ignored) {
                    }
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
                if (due(cropAt, now, crops != null, 3 * 3600_000L)) {
                    cropAt = now;
                    try {
                        crops();
                    } catch (Throwable ignored) {
                    }
                    cropTried = true;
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

    /** 人事總處的公告頁是一張表：每列「縣市｜是否停止上班上課情形」；沒有任何縣市宣布時表裡只有一句說明。 */
    static String[][] parseOff(String html) {
        ArrayList<String[]> out = new ArrayList<>();
        int a = html.indexOf("Table_Body\">");
        if (a < 0) a = html.indexOf("<TBODY");
        int e = a < 0 ? -1 : html.indexOf("</TABLE>", a);
        if (a < 0) throw new IllegalStateException("no table");
        String body = e < 0 ? html.substring(a) : html.substring(a, e);
        Matcher m = Pattern.compile("(?is)<TR[^>]*>(.*?)</TR>").matcher(body);
        while (m.find()) {
            Matcher td = Pattern.compile("(?is)<TD[^>]*>(.*?)</TD>").matcher(m.group(1));
            String city = td.find() ? strip(td.group(1)) : "", what = td.find() ? strip(td.group(1)) : "";
            if (city.isEmpty() || what.isEmpty() || city.length() > 8) continue;       // 只有一格的那一列是「無停班停課訊息」之類的說明
            out.add(new String[]{city, what});
        }
        return out.toArray(new String[0][]);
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
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty()) return;
        String[] p = latest.split("\\.");
        cropDate = p.length == 3 ? Integer.parseInt(p[1]) + "/" + Integer.parseInt(p[2]) : "";
        crops = out.toArray(new Crop[0]);
    }
}
