package com.snellglass.tv;

import android.os.SystemClock;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;

/**
 * 藝文咖的資料，都是公開、不用金鑰的來源，由電視直接連：
 * 展覽與演出（文化部藝文活動開放資料）、節慶與地方活動（交通部觀光署活動資料）、院線票房（國家電影及視聽文化中心開放資料）。
 * 只留進行中和 45 天內開始的，照離設定的縣市遠近排；內容照原樣顯示，不改寫。
 * 有人在看藝文咖（或輪播有排到它、或開著藝文頁）才抓。
 */
final class Arts {
    static final int EXPO = 0, SHOW = 1, FEST = 2, FILM = 3;
    static final String[] CATS = {"展覽", "演出", "節慶活動", "院線票房"};
    static final String[] FROM = {"文化部藝文活動", "文化部藝文活動", "交通部觀光署", "國家電影及視聽文化中心"};
    private static final long DAY = 86400_000L;

    static final class Item {
        int cat;
        String title = "", kind = "", place = "", city = "", price = "", text = "", link = "", img = "";
        /** 起訖（毫秒）；演出的 start 是下一場的開演時間。電影的 start 是上映日。 */
        long start, end;
        float lat, lon, km = -1f;
        /** 電影：累計票房（元）、累計人次、上映戲院數。 */
        long gross, tickets;
        int theaters;
    }

    /** 每一類排好的清單；null＝還沒抓到。 */
    final Item[][] lists = new Item[4][];
    final boolean[] tried = new boolean[4];
    volatile int seq;
    volatile long touched;
    volatile float lat = 25.04f, lon = 121.56f;
    volatile String cityName = "臺北市";

    private long cultureAt, festAt, filmAt;
    private float sortedLat = Float.NaN;
    private Thread thread;

    synchronized void touch() {
        touched = SystemClock.uptimeMillis();
        if (thread != null) return;
        thread = new Thread(this::loop, "arts");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static boolean due(long at, long now, boolean ok, long every) {
        return at == 0 || now - at > (ok ? every : 60_000L);         // 沒抓到：一分鐘後再試
    }

    private void loop() {
        while (true) {
            try {
                Thread.sleep(1500);
                if (SystemClock.uptimeMillis() - touched > 5000) continue;
                long now = SystemClock.elapsedRealtime();
                if (sortedLat != lat) {                    // 換了縣市：距離重算、重排
                    sortedLat = lat;
                    for (int c = 0; c < 3; c++) if (lists[c] != null) lists[c] = sort(new ArrayList<>(java.util.Arrays.asList(lists[c])), c);
                    seq++;
                }
                if (due(cultureAt, now, lists[EXPO] != null && lists[SHOW] != null, 6 * 3600_000L)) {
                    cultureAt = now;
                    try {
                        lists[EXPO] = sort(culture(6, "展覽"), EXPO);
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts expo " + e);
                    }
                    tried[EXPO] = true;
                    seq++;
                    ArrayList<Item> all = new ArrayList<>();
                    int[] ids = {17, 1, 2, 3, 5, 4};
                    String[] kinds = {"演唱會", "音樂", "戲劇", "舞蹈", "獨立音樂", "親子"};
                    for (int i = 0; i < ids.length; i++) {
                        Thread.sleep(700);             // 同一台伺服器連抓七份，中間隔一下
                        try {
                            all.addAll(culture(ids[i], kinds[i]));
                        } catch (Throwable e) {
                            android.util.Log.w("SnellGlass", "arts show " + ids[i] + " " + e);
                        }
                    }
                    if (!all.isEmpty()) lists[SHOW] = sort(all, SHOW);
                    tried[SHOW] = true;
                    seq++;
                }
                if (due(festAt, now, lists[FEST] != null, 12 * 3600_000L)) {
                    festAt = now;
                    try {
                        lists[FEST] = sort(festivals(), FEST);
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts fest " + e);
                    }
                    tried[FEST] = true;
                    seq++;
                }
                if (due(filmAt, now, lists[FILM] != null, 12 * 3600_000L)) {
                    filmAt = now;
                    try {
                        lists[FILM] = films();
                    } catch (Throwable e) {
                        android.util.Log.w("SnellGlass", "arts film " + e);
                    }
                    tried[FILM] = true;
                    seq++;
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                android.util.Log.w("SnellGlass", "arts", e);
            }
        }
    }

    // ------------------------------------------------------------------ 共用

    static long today() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 「2026/12/10」「2026/12/10 19:30:00」「2026-12-10T19:30:00+08:00」→ 毫秒（當地時間）；看不懂回 0。 */
    static long time(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})(?:[ T](\\d{1,2}):(\\d{2}))?").matcher(s);
        if (!m.find()) return 0;
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)), m.group(4) == null ? 0 : Integer.parseInt(m.group(4)),
                m.group(5) == null ? 0 : Integer.parseInt(m.group(5)));
        return c.getTimeInMillis();
    }

    private static double num(String s) {
        try {
            return s == null || s.isEmpty() ? 0.0 : Double.parseDouble(s.trim());
        } catch (Throwable e) {
            return 0.0;
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replaceAll("[\\t\\x0B\\f\\r ]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{2,}", "\n").trim();
    }

    /** 地址開頭的縣市（「台」一律寫成「臺」，去掉前面的郵遞區號）；看不出來回 ""。 */
    static String cityOf(String addr) {
        if (addr == null) return "";
        String a = addr.replaceAll("^[\\d\\s-]+", "").replace('台', '臺');
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(..[市縣])").matcher(a);
        return m.find() ? m.group(1) : "";
    }

    private float km(float la, float lo) {
        if (la < 20f || la > 27f || lo < 117f || lo > 123f) return -1f;
        double dy = (la - lat) * 111.0, dx = (lo - lon) * 111.0 * Math.cos(Math.toRadians(lat));
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** 離家近的排前面（40 公里內、120 公里內、其他）；同一圈裡展覽看誰先結束，演出和活動看誰先開始。 */
    private Item[] sort(ArrayList<Item> in, final int cat) {
        final String home = cityName;
        final long t0 = today();
        for (Item it : in) it.km = it.lat != 0f ? km(it.lat, it.lon) : -1f;
        Collections.sort(in, (a, b) -> {
            int ra = ring(a, home), rb = ring(b, home);
            if (ra != rb) return ra - rb;
            long ka = cat == EXPO ? a.end : Math.max(a.start, t0), kb = cat == EXPO ? b.end : Math.max(b.start, t0);
            return ka != kb ? Long.compare(ka, kb) : a.title.compareTo(b.title);
        });
        return in.subList(0, Math.min(in.size(), 80)).toArray(new Item[0]);
    }

    private static int ring(Item a, String home) {
        if (a.km >= 0f) return a.km < 40f ? 0 : a.km < 120f ? 1 : 2;
        return a.city.equals(home) ? 0 : 2;
    }

    // ------------------------------------------------------------------ 文化部：展覽、演出

    private ArrayList<Item> culture(int category, String kind) throws Exception {
        JSONArray a = new JSONArray(Feeds.get("https://cloud.culture.tw/frontsite/trans/SearchShowAction.do?method=doFindTypeJ&category=" + category));
        ArrayList<Item> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        long t0 = today(), now = System.currentTimeMillis(), horizon = t0 + 45 * DAY;
        boolean expo = category == 6;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String title = clean(o.optString("title"));
            long start = time(o.optString("startDate")), end = time(o.optString("endDate"));
            if (title.isEmpty() || start == 0 || end < t0 || start > horizon) continue;
            JSONArray si = o.optJSONArray("showInfo");
            JSONObject pick = null;
            long at = 0;
            for (int k = 0; si != null && k < si.length(); k++) {         // 演出：還沒演的那幾場裡最早的一場
                JSONObject s = si.getJSONObject(k);
                long t = time(s.optString("time"));
                if (pick == null || (!expo && t >= now - 20 * 60_000L && (at < now - 20 * 60_000L || t < at))) {
                    pick = s;
                    at = t;
                }
            }
            if (pick == null) continue;
            if (!expo && (at < now - 20 * 60_000L || at > horizon)) continue;
            Item it = new Item();
            it.cat = expo ? EXPO : SHOW;
            it.kind = kind;
            it.title = title;
            it.start = expo ? start : at;
            it.end = expo ? end : Math.max(end, at);
            it.place = clean(pick.optString("locationName"));
            String addr = clean(pick.optString("location"));
            it.city = cityOf(addr);
            if (it.place.isEmpty()) it.place = addr;
            it.price = price(pick.optString("price"), "Y".equalsIgnoreCase(pick.optString("onSales")));
            it.lat = (float) num(pick.optString("latitude"));
            it.lon = (float) num(pick.optString("longitude"));
            it.text = clean(o.optString("descriptionFilterHtml"));
            if (it.text.length() > 1200) it.text = it.text.substring(0, 1200) + "…";
            String web = o.optString("webSales").trim();
            it.link = web.startsWith("http") ? web : o.optString("sourceWebPromote").trim();
            if (!it.link.startsWith("http")) it.link = "";
            String img = o.optString("imageUrl").trim();
            it.img = img.startsWith("http") ? img : "";
            if (!seen.add(it.title + "|" + it.place)) continue;
            out.add(it);
        }
        return out;
    }

    /** 各單位的票價寫法不一：「3000、2800」「全票+50;團體票+30」「/+150」。整理成一行；空的＝沒寫。 */
    static String price(String raw, boolean onSale) {
        String p = clean(raw).replace('\n', ' ').replaceAll("^[/、;,+\\s]+", "").replace("+", " ").replaceAll("\\s*[;；]\\s*", "、").replaceAll("\\s+", " ").trim();
        if (p.matches("[\\d、,，\\s]+")) p = p.replace("，", "、").replace(",", "、").replaceAll("\\s+", "") + " 元";
        if (p.equals("0 元") || p.equals("0")) p = "免費";
        return p.length() > 60 ? p.substring(0, 60) + "…" : p;
    }

    // ------------------------------------------------------------------ 觀光署：節慶、地方活動（檔案 2.5 MB，邊讀邊挑）

    private static JsonReader stream(HttpURLConnection c) throws Exception {
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        InputStream in = c.getInputStream();
        PushbackReader r = new PushbackReader(new InputStreamReader(new java.io.BufferedInputStream(in, 32768), "UTF-8"), 1);
        int ch = r.read();
        if (ch != 0xFEFF && ch >= 0) r.unread(ch);                // 開頭的 BOM
        return new JsonReader(r);
    }

    private static String str(JsonReader r) throws Exception {
        if (r.peek() == JsonToken.NULL) {
            r.nextNull();
            return "";
        }
        if (r.peek() == JsonToken.STRING || r.peek() == JsonToken.NUMBER) return r.nextString();
        r.skipValue();
        return "";
    }

    private ArrayList<Item> festivals() throws Exception {
        HttpURLConnection c = Net.open("https://media.taiwan.net.tw/XMLReleaseALL_public/v2.0/Zh_tw/EventList.json");
        ArrayList<Item> out = new ArrayList<>();
        long t0 = today(), horizon = t0 + 45 * DAY;
        try (JsonReader r = stream(c)) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"Events".equals(r.nextName())) {
                    r.skipValue();
                    continue;
                }
                r.beginArray();
                while (r.hasNext()) {
                    Item it = new Item();
                    it.cat = FEST;
                    it.kind = "活動";
                    String town = "", street = "";
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        switch (k) {
                            case "EventName": it.title = clean(str(r)); break;
                            case "Description": it.text = clean(str(r)); break;
                            case "PositionLat": it.lat = (float) num(str(r)); break;
                            case "PositionLon": it.lon = (float) num(str(r)); break;
                            case "WebsiteURL": it.link = str(r).trim(); break;
                            case "FeeInfo": it.price = clean(str(r)).replace('\n', ' '); break;
                            case "StartDateTime": it.start = time(str(r)); break;
                            case "EndDateTime": it.end = time(str(r)); break;
                            case "PostalAddress":
                                if (r.peek() != JsonToken.BEGIN_OBJECT) {
                                    r.skipValue();
                                    break;
                                }
                                r.beginObject();
                                while (r.hasNext()) {
                                    String a = r.nextName();
                                    if ("City".equals(a)) it.city = str(r).replace('台', '臺');
                                    else if ("Town".equals(a)) town = str(r);
                                    else if ("StreetAddress".equals(a)) street = str(r);
                                    else r.skipValue();
                                }
                                r.endObject();
                                break;
                            case "Images":
                                if (r.peek() != JsonToken.BEGIN_ARRAY) {
                                    r.skipValue();
                                    break;
                                }
                                r.beginArray();
                                while (r.hasNext()) {
                                    if (r.peek() != JsonToken.BEGIN_OBJECT) {
                                        r.skipValue();
                                        continue;
                                    }
                                    r.beginObject();
                                    while (r.hasNext()) {
                                        if ("URL".equals(r.nextName()) && it.img.isEmpty()) it.img = str(r).trim();
                                        else r.skipValue();
                                    }
                                    r.endObject();
                                }
                                r.endArray();
                                break;
                            default: r.skipValue();
                        }
                    }
                    r.endObject();
                    if (it.title.isEmpty() || it.start == 0 || it.end < t0 || it.start > horizon) continue;
                    if (it.text.length() > 1200) it.text = it.text.substring(0, 1200) + "…";
                    if (it.img.contains("not-found") || !it.img.startsWith("http")) it.img = "";
                    if (!it.link.startsWith("http")) it.link = "";
                    it.place = (it.city + town + (street.length() <= 24 ? street : "")).trim();
                    if (it.price.length() > 60) it.price = it.price.substring(0, 60) + "…";
                    out.add(it);
                }
                r.endArray();
            }
        } finally {
            c.disconnect();
        }
        return out;
    }

    // ------------------------------------------------------------------ 票房：近兩個月上映的片，照累計票房排

    private Item[] films() throws Exception {
        HttpURLConnection c = Net.open("https://boxofficetw.tfai.org.tw/OpenData/statistic/since2016");
        ArrayList<Item> out = new ArrayList<>();
        long since = today() - 60 * DAY;
        try (JsonReader r = stream(c)) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"List".equals(r.nextName())) {
                    r.skipValue();
                    continue;
                }
                r.beginArray();
                while (r.hasNext()) {
                    Item it = new Item();
                    it.cat = FILM;
                    r.beginObject();
                    while (r.hasNext()) {
                        String k = r.nextName();
                        switch (k) {
                            case "Name": it.title = str(r).trim(); break;
                            case "Country": it.kind = str(r).trim(); break;
                            case "Issue": it.place = str(r).replace("##", "、").trim(); break;
                            case "ReleaseDate": it.start = time(str(r)); break;
                            case "TheaterCount": it.theaters = (int) num(str(r)); break;
                            case "TotalTickets": it.tickets = (long) num(str(r)); break;
                            case "TotalAmounts": it.gross = (long) num(str(r)); break;
                            default: r.skipValue();
                        }
                    }
                    r.endObject();
                    if (it.title.isEmpty() || it.start < since || it.gross <= 0) continue;
                    if ("中華民國".equals(it.kind)) it.kind = "臺灣";
                    it.link = "https://boxofficetw.tfai.org.tw/";
                    out.add(it);
                }
                r.endArray();
            }
        } finally {
            c.disconnect();
        }
        if (out.isEmpty()) throw new IllegalStateException("no films");
        Collections.sort(out, (a, b) -> Long.compare(b.gross, a.gross));
        return out.subList(0, Math.min(out.size(), 30)).toArray(new Item[0]);
    }

    // ------------------------------------------------------------------ 畫面共用的寫法

    private static String md(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return (c.get(Calendar.MONTH) + 1) + "/" + c.get(Calendar.DAY_OF_MONTH);
    }

    private static final String[] WEEK = {"日", "一", "二", "三", "四", "五", "六"};

    /** 短的時間說明：展覽「剩 12 天」、演出「12/13（日）19:30」、活動「進行中・到 12/31」。 */
    static String when(Item it) {
        long t0 = today();
        if (it.cat == FILM) return md(it.start) + " 上映";
        if (it.cat == SHOW) {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(it.start);
            long days = (it.start - t0) / DAY;
            String d = days == 0 ? "今天" : days == 1 ? "明天" : md(it.start) + "（" + WEEK[c.get(Calendar.DAY_OF_WEEK) - 1] + "）";
            int h = c.get(Calendar.HOUR_OF_DAY), m = c.get(Calendar.MINUTE);
            return h == 0 && m == 0 ? d : d + " " + h + ":" + (m < 10 ? "0" : "") + m;
        }
        if (it.start > t0) {
            long days = (it.start - t0) / DAY;
            return (days == 1 ? "明天" : days + " 天後") + "開始";
        }
        long left = (it.end - t0) / DAY;
        return left <= 0 ? "今天最後一天" : left <= 60 ? "剩 " + left + " 天" : "到 " + md(it.end);
    }

    /** 完整的期間：「12/10 – 12/31」或單日「12/13（日）19:30」。 */
    static String span(Item it) {
        if (it.cat == SHOW || it.cat == FILM) return when(it);
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance(), n = Calendar.getInstance();
        a.setTimeInMillis(it.start);
        b.setTimeInMillis(it.end);
        String ya = a.get(Calendar.YEAR) != n.get(Calendar.YEAR) ? a.get(Calendar.YEAR) + "/" : "", yb = b.get(Calendar.YEAR) != n.get(Calendar.YEAR) ? b.get(Calendar.YEAR) + "/" : "";
        return it.end - it.start < DAY ? ya + md(it.start) : ya + md(it.start) + " – " + yb + md(it.end);
    }

    /** 票房金額：「1.23 億」「4,567 萬」。 */
    static String money(long v) {
        return v >= 100_000_000L ? String.format(java.util.Locale.US, "%.2f 億", v / 1e8) : String.format(java.util.Locale.US, "%,d 萬", v / 10_000L);
    }
}
