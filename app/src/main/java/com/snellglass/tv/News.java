package com.snellglass.tv;

import android.content.Context;
import android.os.SystemClock;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.util.ArrayList;

/**
 * 各國公共媒體的中文新聞標題：使用者訂閱哪幾家，電視就直接去抓那幾家公開的 RSS（啟動器只是閱讀器，不經手、不轉發），只取標題和原文連結，照原樣顯示並標明來源，
 * 不抓內文、不改寫、不摘要。只有簡體版的三家用 [Zh] 轉成繁體字形。
 * 有人在看才抓，每家 20 分鐘一次；抓不到就留著舊的。
 */
final class News {
    static final class Src {
        /** 名稱、國家、性質（公共媒體／政府出資的說明）、RSS 位址；simp＝原文是簡體。 */
        final String name, country, kind, url;
        final boolean simp;

        Src(String name, String country, String kind, String url, boolean simp) {
            this.name = name;
            this.country = country;
            this.kind = kind;
            this.url = url;
            this.simp = simp;
        }
    }

    static final Src[] SRC = {
            // 排序：從台灣往外，東亞 → 大洋洲 → 歐洲（由東往西）→ 美洲
            new Src("公視新聞", "台灣", "公共媒體", "https://news.pts.org.tw/xml/newsfeed.xml", false),
            new Src("中央社", "台灣", "國家通訊社・政府出資", "https://feeds.feedburner.com/rsscna/intworld", false),
            new Src("報導者", "台灣", "民間非營利・捐款支持", "https://www.twreporter.org/a/rss2.xml", false),
            // NHK World 沒有 RSS：這是它繁體中文新聞頁自己載入的資料檔（JSON），格式或位址可能說改就改
            new Src("NHK World", "日本", "公共媒體", "https://www3.nhk.or.jp/nhkworld/data/zt/news/all.json", false),
            new Src("共同社", "日本", "非營利通訊社・報社合組", "https://tchina.kyodonews.net/rss/news.xml", false),
            new Src("KBS World", "韓國", "公共媒體", "https://world.kbs.co.kr/rss/rss_news.htm?lang=c", true),
            new Src("韓聯社", "韓國", "國家基幹通訊社・政府出資", "https://cn.yna.co.kr/RSS/news.xml", true),
            new Src("ABC 中文", "澳洲", "公共媒體", "https://www.abc.net.au/news/feed/8537074/rss.xml", true),
            new Src("德國之聲 DW", "德國", "公共媒體・聯邦預算", "https://rss.dw.com/rdf/rss-chi-all", true),
            new Src("法廣 RFI", "法國", "公共媒體・國家出資", "https://www.rfi.fr/tw/rss", false),
            new Src("BBC 中文", "英國", "公共媒體", "https://feeds.bbci.co.uk/zhongwen/trad/rss.xml", false),
            new Src("美國之音 VOA", "美國", "政府出資", "https://www.voachinese.com/api/", true),
            new Src("自由亞洲 RFA", "美國", "非營利・國會撥款", "https://www.rfa.org/mandarin/rss2.xml", true)};

    /** 預設全部訂閱；使用者可以在設定裡一家一家關掉（Conf.newsMask 的第 i 個位元）。 */
    static final int ALL = (1 << SRC.length) - 1;
    volatile int mask = ALL;

    static final class Item {
        final int src;
        final String title, link;

        Item(int src, String title, String link) {
            this.src = src;
            this.title = title;
            this.link = link;
        }
    }

    private static final int PER = 6;
    private final Item[][] bySrc = new Item[SRC.length][];
    private final long[] at = new long[SRC.length];
    /** 各家輪流排：每家第一則、每家第二則…；null＝還沒抓到任何一則。 */
    volatile Item[] items;
    /** 每一家自己的那幾則（[來源][第幾則]，還沒抓到的是 null）；每次更新換一份新的陣列。 */
    volatile Item[][] lists = new Item[SRC.length][];
    volatile int seq;
    volatile long touched;
    private Thread thread;
    private final Context ctx;

    News(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "news");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void loop() {
        Zh.load(ctx);
        while (true) {
            try {
                if (SystemClock.uptimeMillis() - touched > 5000) {
                    Thread.sleep(2000);
                    continue;
                }
                long now = SystemClock.elapsedRealtime();
                boolean got = false;
                for (int i = 0; i < SRC.length; i++) {
                    if ((mask >> i & 1) == 0) {         // 沒訂閱的不連線
                        if (bySrc[i] != null) {
                            bySrc[i] = null;
                            at[i] = 0;
                            mix();
                        }
                        continue;
                    }
                    if (at[i] != 0 && now - at[i] < (bySrc[i] == null ? 3 * 60_000L : 20 * 60_000L)) continue;
                    at[i] = now;
                    try {
                        Item[] a = parse(i, get(SRC[i].url));
                        if (a.length > 0) {
                            bySrc[i] = a;
                            got = true;
                        }
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "news " + SRC[i].name + ": " + e);
                    }
                    if (got) mix();           // 抓到一家就先排出來，不等八家都好
                }
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private void mix() {
        ArrayList<Item> out = new ArrayList<>();
        for (int r = 0; r < PER; r++) for (Item[] a : bySrc) if (a != null && r < a.length) out.add(a[r]);
        items = out.toArray(new Item[0]);
        lists = bySrc.clone();
        seq++;
    }

    /** 一份 RSS／RDF／Atom（或 NHK World 的 JSON）→ 前幾則的標題與連結。 */
    static Item[] parse(int src, String xml) throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        if (xml.startsWith("{")) {
            org.json.JSONArray a = new org.json.JSONObject(xml).getJSONArray("data");
            for (int i = 0; i < a.length() && out.size() < PER; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String title = o.optString("title").trim(), url = o.optString("page_url");
                if (!title.isEmpty()) out.add(new Item(src, title, url.startsWith("/") ? "https://www3.nhk.or.jp" + url : url));
            }
            return out.toArray(new Item[0]);
        }
        boolean atom = xml.contains("<entry");
        String open = atom ? "<entry" : "<item", close = atom ? "</entry>" : "</item>";
        int p = 0;
        while (out.size() < PER) {
            int a = xml.indexOf(open, p);
            if (a < 0) break;
            char nx = a + open.length() < xml.length() ? xml.charAt(a + open.length()) : ' ';
            if (nx != '>' && nx != ' ') {               // DW 的 RDF 前面有一段 <items> 目錄，不是一則新聞
                p = a + open.length();
                continue;
            }
            int b = xml.indexOf(close, a);
            if (b < 0) break;
            p = b + close.length();
            String it = xml.substring(a, b), title = clean(tag(it, "title")), link = clean(tag(it, "link"));
            if (link.isEmpty()) {                       // Atom：<link rel="alternate" href="…"/>
                int h = it.indexOf("href=\"", Math.max(0, it.indexOf("<link")));
                int e = h < 0 ? -1 : it.indexOf('"', h + 6);
                if (e > 0) link = it.substring(h + 6, e);
            }
            if (title.isEmpty() || title.contains("外汇牌价") || title.contains("外匯牌價")) continue;      // KBS 每天一則匯率表，不是新聞
            if (title.startsWith("[")) {                // 央廣的標題前面有「[國際] 」
                int e = title.indexOf(']');
                if (e > 0 && e < 8) title = title.substring(e + 1).trim();
            }
            if (SRC[src].simp) title = Zh.s2t(title);
            out.add(new Item(src, title, link));
        }
        return out.toArray(new Item[0]);
    }

    private static String tag(String s, String name) {
        int a = s.indexOf("<" + name);
        if (a < 0) return "";
        a = s.indexOf('>', a);
        int b = s.indexOf("</" + name + ">", a);
        return a < 0 || b < 0 ? "" : s.substring(a + 1, b);
    }

    private static String clean(String s) {
        s = s.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) s = s.substring(9, s.length() - 3);
        if (s.indexOf('&') >= 0) {
            StringBuilder o = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                int e = c == '&' ? s.indexOf(';', i) : -1;
                if (e > i && e - i <= 9) {
                    String n = s.substring(i + 1, e);
                    String r = n.equals("amp") ? "&" : n.equals("lt") ? "<" : n.equals("gt") ? ">" : n.equals("quot") ? "\"" : n.equals("apos") ? "'" : n.equals("nbsp") ? " " : null;
                    if (r == null && n.startsWith("#")) {
                        try {
                            r = new String(Character.toChars(n.startsWith("#x") || n.startsWith("#X") ? Integer.parseInt(n.substring(2), 16) : Integer.parseInt(n.substring(1))));
                        } catch (Exception ignored) {
                        }
                    }
                    if (r != null) {
                        o.append(r);
                        i = e;
                        continue;
                    }
                }
                o.append(c);
            }
            s = o.toString();
        }
        return s.replace('\u3000', ' ').replaceAll("\\s+", " ").trim();
    }

    /** 只讀前 200 KB：央廣一次給四百多 KB，前幾則就夠了。 */
    static String get(String address) throws Exception {
        HttpURLConnection c = Net.open(address);
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try (InputStream in = c.getInputStream()) {
            InputStreamReader rd = new InputStreamReader(in, "UTF-8");
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while (sb.length() < 200_000 && (n = rd.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    /** 除錯：抓一輪，把結果寫進 logcat。 */
    static void dump(Context ctx) {
        new Thread(() -> {
            Zh.load(ctx);
            for (int i = 0; i < SRC.length; i++) {
                try {
                    for (Item it : parse(i, get(SRC[i].url)))
                        android.util.Log.i("SnellNews", SRC[i].country + "・" + SRC[i].name + "（" + SRC[i].kind + "）" + it.title + " | " + it.link);
                } catch (Throwable e) {
                    android.util.Log.i("SnellNews", SRC[i].name + " 失敗：" + e);
                }
            }
            android.util.Log.i("SnellNews", "s2t 測試：" + Zh.s2t("头发理发以后皇后公里这里干净干部面条方面重复恢复日历历史关系联系台风台湾标准批准冲突汇率词汇计划旅游游泳收获尽管钟表杂志周一制造老板关于并且云端其余什么范围采访战斗占领建筑愿意杰出克里姆林宫合并"));
            android.util.Log.i("SnellNews", "done");
        }, "news-dump").start();
    }
}
