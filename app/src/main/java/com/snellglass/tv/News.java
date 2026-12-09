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
        final String name, country, kind, url, lang;
        final boolean simp;

        Src(String name, String country, String kind, String url, boolean simp) {
            this(name, country, kind, url, ZH, simp);
        }

        /** 不是中文的來源：lang 寫那個語言自己的名字（English、日本語…）。 */
        Src(String name, String country, String kind, String url, String lang) {
            this(name, country, kind, url, lang, false);
        }

        private Src(String name, String country, String kind, String url, String lang, boolean simp) {
            this.name = name;
            this.country = country;
            this.kind = kind;
            this.url = url;
            this.lang = lang;
            this.simp = simp;
        }
    }

    static final String ZH = "中文";

    static final Src[] SRC = {
            // 排序：從台灣往外，東亞 → 大洋洲 → 歐洲（由東往西）→ 美洲；同一國先中文、再英文、再當地語言。
            // 中文的預設訂閱，其他語言預設不訂閱（設定 → 新聞 → 訂閱來源 可以一家一家開關）。
            new Src("公視新聞", "台灣", "公共媒體", "https://news.pts.org.tw/xml/newsfeed.xml", false),
            new Src("中央社", "台灣", "國家通訊社・政府出資", "https://feeds.feedburner.com/rsscna/intworld", false),
            new Src("報導者", "台灣", "民間非營利・捐款支持", "https://www.twreporter.org/a/rss2.xml", false),
            // 事實查核：查的是網路上流傳的訊息，不是替上面各家的新聞打分數；判定是查核單位自己寫的
            new Src("事實查核中心", "台灣", "事實查核・非營利基金會", "https://tfc-taiwan.org.tw/fact-check-reports/feed/", false),
            new Src("MyGoPen", "台灣", "事實查核・民間", "https://www.mygopen.com/feeds/posts/default?alt=rss&max-results=8", false),
            new Src("疾管署", "台灣", "政府公告・衛福部疾病管制署新聞稿", "https://www.cdc.gov.tw/RSS/RssXml/Hh094B49-DRwe2RR4eFfrQ?type=1", false),
            new Src("Focus Taiwan", "台灣", "中央社英文版・政府出資", "https://feeds.feedburner.com/rsscna/engnews", "English"),
            // NHK World 沒有 RSS：這是它繁體中文新聞頁自己載入的資料檔（JSON），格式或位址可能說改就改
            new Src("NHK World", "日本", "公共媒體", "https://www3.nhk.or.jp/nhkworld/data/zt/news/all.json", false),
            new Src("共同社", "日本", "非營利通訊社・報社合組", "https://tchina.kyodonews.net/rss/news.xml", false),
            new Src("日本ファクトチェックセンター", "日本", "事實查核・非營利", "https://www.factcheckcenter.jp/feed", "日本語"),
            new Src("KBS World", "韓國", "公共媒體", "https://world.kbs.co.kr/rss/rss_news.htm?lang=c", true),
            new Src("韓聯社", "韓國", "國家基幹通訊社・政府出資", "https://cn.yna.co.kr/RSS/news.xml", true),
            new Src("KBS World English", "韓國", "公共媒體", "https://world.kbs.co.kr/rss/rss_news.htm?lang=e", "English"),
            new Src("Yonhap", "韓國", "國家基幹通訊社・政府出資", "https://en.yna.co.kr/RSS/news.xml", "English"),
            new Src("연합뉴스", "韓國", "國家基幹通訊社・政府出資", "https://www.yna.co.kr/rss/news.xml", "한국어"),
            new Src("ABC 中文", "澳洲", "公共媒體", "https://www.abc.net.au/news/feed/8537074/rss.xml", true),
            new Src("ABC News", "澳洲", "公共媒體", "https://www.abc.net.au/news/feed/51120/rss.xml", "English"),
            new Src("德國之聲 DW", "德國", "公共媒體・聯邦預算", "https://rss.dw.com/rdf/rss-chi-all", true),
            new Src("DW English", "德國", "公共媒體・聯邦預算", "https://rss.dw.com/rdf/rss-en-all", "English"),
            new Src("DW Deutsch", "德國", "公共媒體・聯邦預算", "https://rss.dw.com/rdf/rss-de-all", "Deutsch"),
            new Src("tagesschau", "德國", "公共媒體 ARD", "https://www.tagesschau.de/index~rss2.xml", "Deutsch"),
            new Src("法廣 RFI", "法國", "公共媒體・國家出資", "https://www.rfi.fr/tw/rss", false),
            new Src("RFI English", "法國", "公共媒體・國家出資", "https://www.rfi.fr/en/rss", "English"),
            new Src("France 24 English", "法國", "公共媒體・國家出資", "https://www.france24.com/en/rss", "English"),
            new Src("RFI Français", "法國", "公共媒體・國家出資", "https://www.rfi.fr/fr/rss", "Français"),
            new Src("France 24 Français", "法國", "公共媒體・國家出資", "https://www.france24.com/fr/rss", "Français"),
            new Src("BBC 中文", "英國", "公共媒體", "https://feeds.bbci.co.uk/zhongwen/trad/rss.xml", false),
            new Src("BBC News", "英國", "公共媒體", "https://feeds.bbci.co.uk/news/rss.xml", "English"),
            new Src("Full Fact", "英國", "事實查核・慈善機構", "https://fullfact.org/feed/", "English"),
            new Src("美國之音 VOA", "美國", "政府出資", "https://www.voachinese.com/api/", true),
            new Src("自由亞洲 RFA", "美國", "非營利・國會撥款", "https://www.rfa.org/mandarin/rss2.xml", true),
            new Src("VOA English", "美國", "政府出資", "https://www.voanews.com/api/", "English"),
            new Src("RFA English", "美國", "非營利・國會撥款", "https://www.rfa.org/english/rss2.xml", "English"),
            new Src("NPR", "美國", "民間非營利公共媒體", "https://feeds.npr.org/1001/rss.xml", "English"),
            new Src("PBS NewsHour", "美國", "民間非營利公共媒體", "https://www.pbs.org/newshour/feeds/rss/headlines", "English"),
            new Src("ProPublica", "美國", "非營利調查報導", "https://www.propublica.org/feeds/propublica/main", "English"),
            new Src("FactCheck.org", "美國", "事實查核・大學非營利", "https://www.factcheck.org/feed/", "English"),
            new Src("CBC News", "加拿大", "公共媒體", "https://www.cbc.ca/webfeed/rss/rss-topstories", "English"),
            new Src("Radio-Canada", "加拿大", "公共媒體", "https://ici.radio-canada.ca/rss/4159", "Français")};

    /** 訂閱狀態是一個 long 的位元（第 i 個＝SRC[i]），所以來源最多 64 家。ALL＝全部；DEFAULT＝預設訂閱的（中文的）。 */
    static final long ALL = SRC.length >= 64 ? -1L : (1L << SRC.length) - 1, DEFAULT;

    static {
        long d = 0;
        for (int i = 0; i < SRC.length; i++) if (SRC[i].lang == ZH) d |= 1L << i;
        DEFAULT = d;
    }

    volatile long mask = DEFAULT;
    /** 簡體原文要不要轉成繁體字形（設定裡可以關）。 */
    static volatile boolean s2t = true;

    /** 設定改了（簡轉繁開關）：下一輪全部重抓。 */
    void refresh() {
        java.util.Arrays.fill(at, 0);
    }

    static final class Item {
        final int src;
        final String title, link, img;       // img＝RSS 附的配圖網址，沒有就是 ""

        /** 發布時間（毫秒，0＝來源沒給或看不懂）；作者（來源沒給就是 ""）。 */
        final long time;
        final String by;
        /** 標題最前面「【錯誤】」這種標記（查核單位的判定、媒體自己的欄目名），拿掉括號；沒有就是 ""。 */
        final String tag;
        /** RSS 裡附的內文或摘要（純文字、段落用換行分開）；沒附就是 ""。只有 RSS 給的這些，不另外去抓網頁。 */
        final String text;

        Item(int src, String title, String link, String img, long time, String by, String tag, String text) {
            this.tag = tag;
            this.text = text == null ? "" : text;
            this.src = src;
            this.title = title;
            this.link = link;
            this.img = img == null ? "" : img;
            this.time = time;
            this.by = by == null ? "" : by;
        }
    }

    private static final int PER = 6;
    private final Item[][] bySrc = new Item[SRC.length][];
    private final long[] at = new long[SRC.length];
    /** 每家要幾則（預設 6，新聞頁往下按到底每次再加 6）；done＝那一家的 RSS 已經給到底了。 */
    private final int[] want = new int[SRC.length];
    private final boolean[] done = new boolean[SRC.length];
    private static final int MAX = 60;

    /** 這一家再多載 6 則；回傳 false＝已經到底（RSS 就只給這麼多）。 */
    boolean more(int i) {
        if (done[i] || want[i] >= MAX) return false;
        want[i] = Math.max(PER, want[i]) + PER;
        at[i] = 0;
        synchronized (this) {
            notifyAll();
        }
        return true;
    }

    boolean ended(int i) {
        return done[i] || want[i] >= MAX;
    }
    /** 各家輪流排：每家第一則、每家第二則…；null＝還沒抓到任何一則。 */
    volatile Item[] items;
    /** 每一家自己的那幾則（[來源][第幾則]，還沒抓到的是 null）；每次更新換一份新的陣列。 */
    volatile Item[][] lists = new Item[SRC.length][];
    volatile int seq;
    volatile long touched;
    private Thread thread;
    private final java.util.concurrent.ExecutorService feedPool = java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "news-feed");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Context ctx;

    News(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    synchronized void touch() {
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
                    final int k = i;
                    feedPool.execute(() -> {             // 各家同時抓：一家慢不會卡住後面的
                        try {
                            int w = Math.max(PER, want[k]);
                            Item[] a = parse(k, get(SRC[k].url), w);
                            done[k] = a.length < w;
                            if (a.length > 0) {
                                bySrc[k] = a;
                                mix();                   // 抓到一家就先排出來，不等全部
                                pic(a[0].img);           // 第一則的配圖先抓好
                            }
                        } catch (Throwable e) {
                            android.util.Log.w("SnellGlass", "news " + SRC[k].name + ": " + e);
                        }
                    });
                }
                synchronized (this) {
                    wait(2000);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private synchronized void mix() {
        ArrayList<Item> out = new ArrayList<>();
        for (int r = 0; r < PER; r++) for (Item[] a : bySrc) if (a != null && r < a.length) out.add(a[r]);
        items = out.toArray(new Item[0]);
        lists = bySrc.clone();
        seq++;
    }

    /** 一份 RSS／RDF／Atom（或 NHK World 的 JSON）→ 前幾則的標題與連結。 */
    static Item[] parse(int src, String xml, int max) throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        if (xml.startsWith("{")) {
            org.json.JSONArray a = new org.json.JSONObject(xml).getJSONArray("data");
            for (int i = 0; i < a.length() && out.size() < max; i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String title = o.optString("title").trim(), url = o.optString("page_url");
                org.json.JSONObject th = o.optJSONObject("thumbnails");
                String im = th == null ? "" : th.optString("middle");
                if (im.startsWith("/")) im = "https://www3.nhk.or.jp" + im;
                long when = 0;
                try {
                    when = Long.parseLong(o.optString("updated_at", "0"));
                } catch (Exception ignored) {
                }
                if (!title.isEmpty()) out.add(new Item(src, title, url.startsWith("/") ? "https://www3.nhk.or.jp" + url : url, im, when, "", "", o.optString("description").trim()));
            }
            return out.toArray(new Item[0]);
        }
        boolean atom = xml.contains("<entry");
        String open = atom ? "<entry" : "<item", close = atom ? "</entry>" : "</item>";
        int p = 0;
        while (out.size() < max) {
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
            if (SRC[src].simp && s2t) title = Zh.s2t(title);
            String mark = "";
            if (title.startsWith("【")) {
                int e = title.indexOf('】');
                if (e > 1 && e <= 6 && e + 1 < title.length() && !title.substring(1, e).matches(".*[0-9/].*")) {
                    mark = title.substring(1, e);
                    title = title.substring(e + 1).trim();
                }
            }
            String date = tag(it, "pubDate");
            if (date.isEmpty()) date = tag(it, "dc:date");
            if (date.isEmpty()) date = tag(it, "updated");
            if (date.isEmpty()) date = tag(it, "published");
            out.add(new Item(src, title, link, image(it).replace("/s72-c/", "/s640/"), when(clean(date)), author(src, it), mark, body(src, it, title)));       // Blogger（MyGoPen）給的是 72 像素小圖，換成大的
        }
        return out.toArray(new Item[0]);
    }

    private static final java.util.regex.Pattern MEDIA = java.util.regex.Pattern.compile("<(?:media:thumbnail|media:content|enclosure)\\b[^>]*>");

    /** 一則裡附的配圖：media:thumbnail／media:content／enclosure 的 url（影片、聲音的不算）。 */
    private static String image(String it) {
        java.util.regex.Matcher m = MEDIA.matcher(it);
        while (m.find()) {
            String t = m.group();
            if (t.contains("type=\"audio") || t.contains("type=\"video") || t.contains("medium=\"video")) continue;
            int a = t.indexOf("url=\""), b = a < 0 ? -1 : t.indexOf('"', a + 5);
            if (b < 0) continue;
            String u = clean(t.substring(a + 5, b));
            if (u.startsWith("https://") || u.startsWith("http://")) return u;
        }
        return "";
    }

    /** RSS 附的內文：content:encoded／description／summary／content，去掉 HTML 標籤，段落留換行；最多 3000 字。 */
    private static String body(int src, String it, String title) {
        String raw = tag(it, "content:encoded");
        if (raw.isEmpty()) raw = tag(it, "description");
        if (raw.isEmpty()) raw = tag(it, "summary");
        if (raw.isEmpty()) raw = tag(it, "content");
        if (raw.isEmpty()) return "";
        String t = clean(raw);                              // 拆 CDATA、把 &lt;p&gt; 還原成標籤
        t = t.replaceAll("(?is)<(script|style|figure|figcaption|iframe)[^>]*>.*?</\\1>", " ");
        t = t.replaceAll("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>|</blockquote>", "\n");
        t = t.replaceAll("<[^>]{0,2000}>", "");
        StringBuilder sb = new StringBuilder();
        for (String ln : t.split("\n")) {
            ln = clean(ln);
            if (ln.isEmpty() || ln.equals(title)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(ln);
            if (sb.length() > 3000) break;
        }
        String out = sb.length() > 3000 ? sb.substring(0, 3000) + "…" : sb.toString();
        return SRC[src].simp && s2t ? Zh.s2t(out) : out;
    }

    /** 「Wed, 09 Dec 2026 17:08:58 +0800」或「2026-12-09T17:00:53+08:00」→ 毫秒；看不懂回傳 0。 */
    static long when(String s) {
        if (s.isEmpty()) return 0;
        try {
            if (s.length() > 10 && s.charAt(4) == '-' && s.charAt(10) == 'T') {
                String t = s.endsWith("Z") ? s.substring(0, s.length() - 1) + "+0000" : s;
                int n = t.length();
                if (n > 6 && t.charAt(n - 3) == ':' && (t.charAt(n - 6) == '+' || t.charAt(n - 6) == '-')) t = t.substring(0, n - 3) + t.substring(n - 2);
                int dot = t.indexOf('.');
                if (dot > 0) t = t.substring(0, dot) + t.substring(Math.max(t.lastIndexOf('+'), t.lastIndexOf('-')));
                return new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US).parse(t).getTime();
            }
            return new java.text.SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss z", java.util.Locale.US).parse(s).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 作者：dc:creator／author（Atom 是裡面的 name）。只是媒體自己的名字（「KBS WORLD Radio」「美國之音」）就不算。 */
    private static String author(int src, String it) {
        String a = tag(it, "dc:creator");
        if (a.isEmpty()) a = tag(it, "author");
        if (a.contains("<name")) a = tag(a, "name");
        a = clean(a);
        int p = a.indexOf('('), q = a.lastIndexOf(')');
        if (a.contains("@") && p >= 0 && q > p) a = a.substring(p + 1, q).trim();        // 「信箱 (名字)」
        else if (a.contains("@")) return "";
        if (SRC[src].simp && s2t) a = Zh.s2t(a);
        if (a.startsWith("記者：") || a.startsWith("記者:")) a = a.substring(3).trim();
        if (a.matches("[a-z0-9_.-]+")) return "";          // 後台的登入帳號（「maxchiu」），不是署名
        String up = a.toUpperCase(java.util.Locale.US);
        if (a.isEmpty() || a.length() > 30 || up.contains("KBS") || a.contains("美國之音") || up.contains("VOA") || up.contains("MYGOPEN") || a.contains(SRC[src].name)) return "";
        return a;
    }

    // ---------------------------------------------------------------- 配圖

    private static final Object FAIL = new Object();
    /** 網址 → Bitmap（好了）／FAIL（連結壞了或不是圖）／LOADING；最近用的 24 張，舊的丟掉。 */
    private final java.util.LinkedHashMap<String, Object> pics = new java.util.LinkedHashMap<String, Object>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, Object> e) {
            return size() > 24;
        }
    };
    private final java.util.concurrent.ExecutorService picPool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "news-pic");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** 這張圖：好了回傳 Bitmap；還在抓或壞了回傳 null（第一次問就開始抓，抓好會讓 seq 加一）。 */
    android.graphics.Bitmap pic(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (pics) {
            Object o = pics.get(url);
            if (o instanceof android.graphics.Bitmap) return (android.graphics.Bitmap) o;
            if (o != null) return null;
            pics.put(url, Boolean.TRUE);
        }
        picPool.execute(() -> {
            Object res = FAIL;
            try {
                android.graphics.Bitmap b = fetchPic(url);
                if (b != null) res = b;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "news pic: " + e);
            }
            synchronized (pics) {
                pics.put(url, res);
            }
            seq++;
        });
        return null;
    }

    /** 這張圖確定沒有（沒附、連結壞了、不是圖）：版面就不用留位置。 */
    boolean picFailed(String url) {
        if (url == null || url.isEmpty()) return true;
        synchronized (pics) {
            return pics.get(url) == FAIL;
        }
    }

    /** 下載並驗證：要回 200、內容要真的解得出圖（錯誤頁、失效連結都會在這裡被擋掉）；縮到寬 512 以內。 */
    private static android.graphics.Bitmap fetchPic(String address) throws Exception {
        HttpURLConnection c = Net.open(address);
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) return null;
            String ct = c.getContentType();
            if (ct != null && !ct.startsWith("image/") && !ct.startsWith("application/octet-stream") && !ct.startsWith("binary/")) return null;
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 4_000_000) return null;
            }
            byte[] d = bo.toByteArray();
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length, o);
            if (o.outWidth < 40 || o.outHeight < 40) return null;          // 解不出來，或是 1×1 的追蹤點
            int ss = 1;
            while (o.outWidth / (ss * 2) >= 512) ss *= 2;
            o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = ss;
            o.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            return android.graphics.BitmapFactory.decodeByteArray(d, 0, d.length, o);
        } finally {
            c.disconnect();
        }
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
            while (sb.length() < 400_000 && (n = rd.read(buf)) > 0) sb.append(buf, 0, n);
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
                    for (Item it : parse(i, get(SRC[i].url), PER))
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
