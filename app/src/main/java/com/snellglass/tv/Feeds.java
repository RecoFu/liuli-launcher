package com.snellglass.tv;

import android.os.SystemClock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;

/**
 * 資訊列用的外部資料：空氣品質（Open-Meteo）、防災特報（NCDR 民生示警的公開 Atom）。
 * 一條背景執行緒，有人在看對應的模式才抓；抓不到就留著舊的，並記下最後成功的時間讓畫面標「過期」。
 */
final class Feeds {
    /** 現在要哪一種資料（Geek 的模式編號；0＝都不用）。 */
    volatile int mode;
    volatile long touched;
    volatile float lat = 25.04f, lon = 121.56f;
    volatile String cityName = "臺北市";
    /** 每換一次資料加一：畫面看這個決定要不要重畫。 */
    volatile int seq;

    // 空氣品質
    volatile int aqi = -1;
    volatile float pm25 = -1f;
    private long aqiAt, aqiTry;
    private float aqiLat;
    // 特報
    volatile String[] alerts;        // 每則一行（「類別・標題」）；null＝還沒抓到
    volatile long alertsAt;          // 最後一次成功（elapsedRealtime）
    private long alertsTry;

    private Thread thread;

    void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "feeds");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void loop() {
        while (true) {
            try {
                Thread.sleep(2000);
                if (SystemClock.uptimeMillis() - touched > 5000) continue;
                long now = SystemClock.elapsedRealtime();
                if (mode == Geek.WEATHER) {
                    boolean moved = aqiLat != lat;
                    if (moved || aqiTry == 0 || now - aqiTry > (aqi >= 0 && now - aqiAt < 40 * 60_000L ? 30 * 60_000L : 3 * 60_000L)) {
                        aqiTry = now;
                        aqiLat = lat;
                        if (moved) { aqi = -1; pm25 = -1f; }
                        try {
                            JSONObject cur = new JSONObject(get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + lat + "&longitude=" + lon
                                    + "&current=us_aqi,pm2_5&timezone=auto")).getJSONObject("current");
                            aqi = (int) Math.round(cur.optDouble("us_aqi", -1));
                            pm25 = (float) cur.optDouble("pm2_5", -1);
                            aqiAt = now;
                        } catch (Throwable ignored) {
                        }
                        seq++;
                    }
                    if (alertsTry == 0 || now - alertsTry > 5 * 60_000L) {
                        alertsTry = now;
                        try {
                            alerts = parseAlerts(get("https://alerts.ncdr.nat.gov.tw/RssAtomFeeds.ashx"), cityName);
                            alertsAt = now;
                        } catch (Throwable ignored) {
                        }
                        seq++;
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "feeds", e);
            }
        }
    }

    static String aqiLevel(int v) {
        return v <= 50 ? "良好" : v <= 100 ? "普通" : v <= 150 ? "敏感族群不佳" : v <= 200 ? "不健康" : v <= 300 ? "非常不健康" : "危害";
    }

    /** Atom 裡每個 entry 取類別與標題；提到這個縣市的排前面。 */
    static String[] parseAlerts(String xml, String city) {
        ArrayList<String> mine = new ArrayList<>(), other = new ArrayList<>();
        String bare = city.replace("臺", "台");
        int p = 0;
        while (true) {
            int a = xml.indexOf("<entry", p), e = a < 0 ? -1 : xml.indexOf("</entry>", a);
            if (a < 0 || e < 0) break;
            String en = xml.substring(a, e);
            p = e + 8;
            String title = tag(en, "title"), sum = tag(en, "summary"), cat = attr(en, "category", "term");
            String head = sum.isEmpty() ? title : sum;
            if (head.isEmpty()) continue;
            String line = (cat.isEmpty() || head.startsWith(cat) ? "" : cat + "・") + head.replaceAll("\\s+", " ").trim();
            if (mine.contains(line) || other.contains(line)) continue;
            String all = title + sum;
            if (all.contains(city) || all.contains(bare)) mine.add(line);
            else other.add(line);
        }
        mine.addAll(other);
        return mine.toArray(new String[0]);
    }

    private static String tag(String s, String name) {
        int a = s.indexOf("<" + name);
        if (a < 0) return "";
        a = s.indexOf('>', a);
        int e = s.indexOf("</" + name + ">", a);
        if (a < 0 || e < 0) return "";
        String v = s.substring(a + 1, e).trim();
        if (v.startsWith("<![CDATA[")) v = v.substring(9, Math.max(9, v.length() - 3));
        return v.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
    }

    private static String attr(String s, String name, String at) {
        int a = s.indexOf("<" + name);
        if (a < 0) return "";
        int e = s.indexOf('>', a), k = s.indexOf(at + "=\"", a);
        if (k < 0 || k > e) return "";
        k += at.length() + 2;
        int q = s.indexOf('"', k);
        return q < 0 ? "" : s.substring(k, q);
    }

    static String get(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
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
