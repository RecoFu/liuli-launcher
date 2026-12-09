package com.snellglass.tv;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 物價：蔬菜、水果的批發價（農產品批發市場交易行情站，台北一市場），毛豬、雞、鴨、牛、羊的產地或拍賣價（中央畜產會），
 * 魚蝦的批發價（漁業署，台北市場），雞蛋產地價（農業部開放資料，主機常常連不上）。
 *
 * 每個來源一天只抓到「有新的一天」為止；每天的價格都存在電視裡，走勢圖從這裡讀，不會為了畫圖去連續打對方的主機。
 * 當天還沒公布（或休市）就停在最近一個有交易的日子，畫面上寫明是哪一天。
 */
final class Prices {
    static final int VEG = 0, FRUIT = 1, MEAT = 2;
    private static final int KEEP = 760;            // 每樣留大約兩年

    static final class Item {
        final String key, name, unit, why;
        final int group;
        final String[] codes;          // 來源那邊的代碼或品名；同一樣東西有幾個品種時，取當天交易量最大的
        int[] day = new int[0];        // 台北時間的日序（1970/1/1 起第幾天），舊到新
        float[] val = new float[0];
        String variety = "";

        Item(int group, String key, String name, String unit, String why, String... codes) {
            this.group = group;
            this.key = key;
            this.name = name;
            this.unit = unit;
            this.why = why;
            this.codes = codes;
        }

        synchronized void put(int d, float v) {
            if (v <= 0f) return;
            int n = day.length, i = n;
            while (i > 0 && day[i - 1] >= d) i--;
            if (i < n && day[i] == d) {
                val[i] = v;
                return;
            }
            int[] nd = new int[n + 1];
            float[] nv = new float[n + 1];
            System.arraycopy(day, 0, nd, 0, i);
            System.arraycopy(val, 0, nv, 0, i);
            nd[i] = d;
            nv[i] = v;
            System.arraycopy(day, i, nd, i + 1, n - i);
            System.arraycopy(val, i, nv, i + 1, n - i);
            if (nd.length > KEEP) {
                nd = java.util.Arrays.copyOfRange(nd, nd.length - KEEP, nd.length);
                nv = java.util.Arrays.copyOfRange(nv, nv.length - KEEP, nv.length);
            }
            day = nd;
            val = nv;
        }

        synchronized int lastDay() { return day.length == 0 ? 0 : day[day.length - 1]; }
        synchronized float last() { return val.length == 0 ? -1f : val[val.length - 1]; }
        synchronized float prev() { return val.length < 2 ? -1f : val[val.length - 2]; }

        /** 最近 days 天（0＝全部）的價格，舊到新。 */
        synchronized float[] span(int days) {
            if (day.length == 0) return new float[0];
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            return java.util.Arrays.copyOfRange(val, from, val.length);
        }

        /** span(days) 每一點是哪一天（「12/9」）。 */
        synchronized String[] spanDays(int days) {
            if (day.length == 0) return new String[0];
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            String[] o = new String[day.length - from];
            for (int i = from; i < day.length; i++) o[i - from] = md(day[i]);
            return o;
        }

        synchronized int firstDay(int days) {
            if (day.length == 0) return 0;
            int from = 0, cut = day[day.length - 1] - days;
            if (days > 0) while (from < day.length - 1 && day[from] <= cut) from++;
            return day[from];
        }

        /** 和前一個交易日比的漲跌（%）；沒得比回 0。 */
        float pct() {
            float a = last(), b = prev();
            return a > 0f && b > 0f ? (a - b) / b * 100f : 0f;
        }
    }

    private static final String KG = "元／公斤";
    final Item[] items = {
            // ---- 蔬菜
            new Item(VEG, "cabbage", "高麗菜", KG, "用量最大的蔬菜，颱風豪雨後漲得最兇，也最常上新聞；看它就知道整體菜價的方向。", "LA1", "LA2"),
            new Item(VEG, "pakchoi", "小白菜", KG, "生長期只有三四週，豪雨後幾天內價格就反映，是最靈敏的指標。", "LB2", "LB1"),
            new Item(VEG, "qingjiang", "青江菜", KG, "自助餐和便當最常用的葉菜，跟小白菜一樣反應快。", "LD1"),
            new Item(VEG, "kangkong", "空心菜", KG, "夏天的主力葉菜，颱風季波動大。", "LF2", "LF1"),
            new Item(VEG, "spinach", "菠菜", KG, "冬天盛產、夏天量少價高，季節差很明顯。", "LH1"),
            new Item(VEG, "lettuce", "大陸妹", KG, "火鍋和小吃常用，雨後容易爛，價格跳動大。", "LI3", "LI4"),
            new Item(VEG, "cauli", "花椰菜", KG, "冬夏價差大，夏天多靠高冷地和進口。", "FB1", "FB2"),
            new Item(VEG, "tomato", "牛番茄", KG, "全年都有，寒流和雨季都會影響產量。", "FJ3"),
            new Item(VEG, "cucumber", "小黃瓜", KG, "對天氣很敏感，漲跌都快。", "FD1"),
            new Item(VEG, "loofah", "絲瓜", KG, "夏天的代表瓜類，颱風後常常缺貨。", "FF1"),
            new Item(VEG, "eggplant", "茄子", KG, "全年供應，風災後恢復得慢。", "FI2", "FI1"),
            new Item(VEG, "radish", "白蘿蔔", KG, "冬天盛產，夏天價高。", "SA3"),
            new Item(VEG, "carrot", "紅蘿蔔", KG, "耐儲存、價格穩定，當作對照：它沒動而葉菜在漲，就是天氣造成的。", "SB2"),
            new Item(VEG, "onion", "洋蔥", KG, "耐儲存、走勢平緩，也是對照基準；本產和進口交替供應。", "SD1", "SD9"),
            new Item(VEG, "scallion", "青蔥", KG, "波動最劇烈的品項之一，颱風後可以漲好幾倍。", "SE2", "SE6"),
            new Item(VEG, "coriander", "香菜", KG, "量小、價格彈性最大，缺貨時每公斤可以破千。", "LP1"),
            // ---- 水果
            new Item(FRUIT, "banana", "香蕉", KG, "全年供應，價格大起大落有名。", "A1"),
            new Item(FRUIT, "guava", "芭樂", KG, "全年供應、價格平穩，當作水果的對照基準。", "P1"),
            new Item(FRUIT, "pineapple", "鳳梨", KG, "春夏盛產，產期前後價差大。", "B2"),
            new Item(FRUIT, "papaya", "木瓜", KG, "全年供應，風災後減產明顯。", "I1"),
            new Item(FRUIT, "watermelon", "西瓜", KG, "夏天的代表，受雨量影響大。", "T1", "T5"),
            new Item(FRUIT, "mango", "愛文芒果", KG, "夏天限定，產期短、價格變化快；非產季沒有交易。", "R1"),
            new Item(FRUIT, "orange", "柳丁", KG, "冬天的代表，盛產期常常崩盤。", "E1"),
            new Item(FRUIT, "ponkan", "椪柑", KG, "冬天的代表，年節前需求高。", "C1"),
            new Item(FRUIT, "lemon", "檸檬", KG, "夏天貴、冬天便宜，季節循環很明顯。", "F1", "F5"),
            new Item(FRUIT, "waxapple", "蓮霧", KG, "冬春的高價水果，寒害和雨害都會反映。", "Q1"),
            // ---- 蛋、肉、水產
            new Item(MEAT, "egg", "雞蛋", "元／台斤", "最貼近日常的物價指標；禽流感、飼料、天氣熱都會影響，缺蛋時最先反映。這是產地價。", "雞蛋"),
            new Item(MEAT, "pig", "毛豬", KG, "國人吃最多的肉。這是全臺肉品市場的拍賣均價（活體），疫情、節日前後、飼料成本都會反映。", "毛豬"),
            new Item(MEAT, "broiler", "白肉雞", KG, "便當、速食、炸雞的原料，是外食成本的基準。台北市家禽批發市場的價格（活體）。", "白肉雞總貨"),
            new Item(MEAT, "native", "土雞", KG, "年節和進補需求明顯，冬至到過年前會漲。台北市家禽批發市場的價格（活體）。", "土雞總貨"),
            new Item(MEAT, "duck", "白毛鴨", KG, "薑母鴨、烤鴨的原料，冬天需求高。高雄鳳山市場的價格（活體）。", "白毛鴨"),
            new Item(MEAT, "cattle", "肉牛", KG, "國產溫體牛量少，主要看趨勢。閹公牛的產地價（活體），一週一筆。", "閹公牛"),
            new Item(MEAT, "goat", "肉羊", KG, "冬天進補是旺季，季節循環清楚。閹公羊的拍賣價（活體）。", "閹公羊"),
            new Item(MEAT, "tilapia", "吳郭魚", KG, "最平價的國產魚，寒流時養殖池容易有損失。台北魚市的批發價。", "1011"),
            new Item(MEAT, "milkfish", "虱目魚", KG, "南部養殖的代表，怕冷，寒害後價格會動。台北魚市的批發價。", "1041"),
            new Item(MEAT, "shrimp", "白蝦", KG, "餐廳和火鍋常用，養殖受天氣和病害影響。台北魚市的批發價。", "4015"),
            new Item(MEAT, "bass", "金目鱸", KG, "常見的養殖魚，當作一般魚價的參考。台北魚市的批發價。", "1071"),
    };

    volatile int seq;
    /** 抓過至少一輪了（不管有沒有成功）。 */
    volatile boolean tried;
    private File dir;
    private boolean loaded;
    private long amisAt, naifAt, fishAt, eggAt;        // 上次「抓成功」的時間（System.currentTimeMillis）
    private long amisTry, naifTry, fishTry, eggTry;    // 上次嘗試的時間

    static int today() {
        return (int) ((System.currentTimeMillis() + 8 * 3600_000L) / 86400_000L);
    }

    /** 日序 → 「12/9」。 */
    static String md(int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+8"));
        c.setTimeInMillis(d * 86400_000L);
        return (c.get(java.util.Calendar.MONTH) + 1) + "/" + c.get(java.util.Calendar.DAY_OF_MONTH);
    }

    private static int dayOf(int y, int m, int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
        c.clear();
        c.set(y, m - 1, d);
        return (int) (c.getTimeInMillis() / 86400_000L);
    }

    /** 只有月日的日期：取不超過明天的最近那一年。 */
    private static int dayOf(int m, int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+8"));
        int y = c.get(java.util.Calendar.YEAR), t = today(), x = dayOf(y, m, d);
        return x > t + 1 ? dayOf(y - 1, m, d) : x;
    }

    private static String roc(int d) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
        c.setTimeInMillis(d * 86400_000L);
        return String.format(java.util.Locale.US, "%03d/%02d/%02d", c.get(java.util.Calendar.YEAR) - 1911, c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    Item find(String key) {
        for (Item it : items) if (it.key.equals(key)) return it;
        return null;
    }

    /** 這一組裡最新的那一天。 */
    int lastDay(int group) {
        int d = 0;
        for (Item it : items) if (it.group == group) d = Math.max(d, it.lastDay());
        return d;
    }

    // ---------------------------------------------------------------- 存檔

    private void load() {
        loaded = true;
        dir = Life.dir;
        try {
            File f = new File(dir, "prices.txt");
            if (dir == null || !f.exists()) return;
            byte[] b = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int n = 0, k;
                while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            }
            for (String ln : new String(b, "UTF-8").split("\n")) {
                String[] p = ln.split("\\|", -1);
                if (p.length == 5 && "#".equals(p[0])) {
                    amisAt = Long.parseLong(p[1]);
                    naifAt = Long.parseLong(p[2]);
                    fishAt = Long.parseLong(p[3]);
                    eggAt = Long.parseLong(p[4]);
                    continue;
                }
                Item it = p.length == 3 ? find(p[0]) : null;
                if (it == null || p[2].isEmpty()) continue;
                String[] q = p[2].split(",");
                int[] d = new int[q.length];
                float[] v = new float[q.length];
                for (int i = 0; i < q.length; i++) {
                    int c = q[i].indexOf(':');
                    d[i] = Integer.parseInt(q[i].substring(0, c));
                    v[i] = Float.parseFloat(q[i].substring(c + 1));
                }
                synchronized (it) {
                    it.day = d;
                    it.val = v;
                    it.variety = p[1];
                }
            }
            seq++;
        } catch (Throwable ignored) {
        }
    }

    private void save() {
        try {
            if (dir == null) return;
            StringBuilder sb = new StringBuilder("#|").append(amisAt).append('|').append(naifAt).append('|').append(fishAt).append('|').append(eggAt);
            for (Item it : items) synchronized (it) {
                if (it.day.length == 0) continue;
                sb.append('\n').append(it.key).append('|').append(it.variety).append('|');
                for (int i = 0; i < it.day.length; i++) sb.append(i > 0 ? "," : "").append(it.day[i]).append(':').append(it.val[i]);
            }
            File tmp = new File(dir, "prices.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(sb.toString().getBytes("UTF-8"));
            }
            tmp.renameTo(new File(dir, "prices.txt"));
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 排程

    /** 這個來源現在該不該抓：已經有今天的就不抓；成功過 6 小時內不抓；失敗 30 分鐘後再試。 */
    private static boolean due(int lastDay, long okAt, long tryAt) {
        long now = System.currentTimeMillis();
        if (lastDay >= today()) return false;
        if (now - okAt < 6 * 3600_000L) return false;
        return now - tryAt > 30 * 60_000L;
    }

    /** 生活通的資料執行緒每一輪叫一次；一次最多只跑一個來源。回傳有沒有新資料。 */
    boolean step() {
        if (!loaded) load();
        long now = System.currentTimeMillis();
        boolean did = false, ok = false;
        try {
            if (due(Math.min(lastDay(VEG), lastDay(FRUIT)), amisAt, amisTry)) {
                amisTry = now;
                did = true;
                boolean a = amis(VEG), b = amis(FRUIT);
                if (a && b) amisAt = now;
                ok = a || b;
            } else if (due(find("pig").lastDay(), naifAt, naifTry)) {
                naifTry = now;
                did = true;
                if (ok = naif()) naifAt = now;
            } else if (due(find("tilapia").lastDay(), fishAt, fishTry)) {
                fishTry = now;
                did = true;
                if (ok = fish()) fishAt = now;
            } else if (due(find("egg").lastDay(), eggAt, eggTry)) {
                eggTry = now;
                did = true;
                if (ok = egg()) eggAt = now;
            }
        } catch (Throwable ignored) {
        }
        if (did) {
            tried = true;
            if (ok) save();
            seq++;
        }
        return did;
    }

    // ---------------------------------------------------------------- 抓資料

    private static String read(HttpURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 3_000_000) throw new java.io.IOException("too big");
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = Net.open(url);
        c.setConnectTimeout(10000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV) LiuliLauncher");
        return c;
    }

    private static String post(String url, String body, String cookie) throws Exception {
        HttpURLConnection c = open(url);
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("Referer", url);
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.getBytes("UTF-8"));
        }
        if (c.getResponseCode() != 200) {
            c.disconnect();
            throw new java.io.IOException("http " + c.getResponseCode());
        }
        return read(c);
    }

    private static final Pattern TR = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TD = Pattern.compile("<t[dh][^>]*>(.*?)</t[dh]>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** 把 HTML 裡每一列表格拆成一格一格的文字。 */
    private static ArrayList<String[]> rows(String html) {
        ArrayList<String[]> out = new ArrayList<>();
        Matcher m = TR.matcher(html);
        while (m.find()) {
            ArrayList<String> c = new ArrayList<>();
            Matcher d = TD.matcher(m.group(1));
            while (d.find()) c.add(d.group(1).replaceAll("<[^>]+>|&nbsp;", "").replaceAll("\\s+", " ").trim());
            if (!c.isEmpty()) out.add(c.toArray(new String[0]));
        }
        return out;
    }

    private static float num(String s) {
        try {
            return Float.parseFloat(s.replace(",", "").trim());
        } catch (Throwable e) {
            return -1f;
        }
    }

    private static String hidden(String html, String id) {
        Matcher m = Pattern.compile("id=\"" + id + "\" value=\"([^\"]*)\"").matcher(html);
        return m.find() ? m.group(1) : "";
    }

    private static void add(StringBuilder sb, String k, String v) throws Exception {
        if (sb.length() > 0) sb.append('&');
        sb.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v, "UTF-8"));
    }

    /**
     * 農產品批發市場交易行情站：台北一市場、這一組用到的品種，從上次有資料的隔天（最多往回 30 天）查到今天，一次問完。
     * 這個站是傳統的表單網頁：先讀一次頁面拿到隱藏欄位，再照表單送出查詢。沒有資料時頁面會說「查無符合條件資料」，那也算成功。
     */
    private boolean amis(int group) {
        try {
            final String kind = group == VEG ? "Veg" : "Fruit";
            final String url = "https://amis.afa.gov.tw/m_" + kind.toLowerCase(java.util.Locale.US) + "/" + kind + "ProdDayTransInfo.aspx";
            int t = today(), from = Math.max(lastDay(group) + 1, t - 30);
            if (from > t) return true;
            HttpURLConnection g = open(url);
            StringBuilder ck = new StringBuilder();
            g.connect();
            java.util.List<String> sc = g.getHeaderFields().get("Set-Cookie");
            if (sc != null) for (String s : sc) ck.append(ck.length() > 0 ? "; " : "").append(s.split(";", 2)[0]);
            String page = read(g);
            String vs = hidden(page, "__VIEWSTATE");
            if (vs.isEmpty()) return false;
            final String P = "ctl00$contentPlaceHolder$", M = "uc" + kind + "Market", R = "uc" + kind + "Product";
            StringBuilder b = new StringBuilder();
            add(b, "__EVENTTARGET", "");
            add(b, "__EVENTARGUMENT", "");
            add(b, "__VIEWSTATE", vs);
            add(b, "__VIEWSTATEGENERATOR", hidden(page, "__VIEWSTATEGENERATOR"));
            add(b, "__EVENTVALIDATION", hidden(page, "__EVENTVALIDATION"));
            add(b, P + "ucDateScope$rblDateScope", "P");
            add(b, P + "ucSolarLunar$radlSolarLunar", "S");
            add(b, P + "txtSTransDate", roc(from));
            add(b, P + "txtETransDate", roc(t));
            add(b, "ctl00_contentPlaceHolder_" + M, "109");
            add(b, P + M + "$radlMarketRange", "P");
            add(b, P + M + "$lstMarket", "109");
            HashMap<String, Item> by = new HashMap<>();
            StringBuilder all = new StringBuilder();
            for (Item it : items) if (it.group == group) for (String c : it.codes) {
                by.put(c, it);
                all.append(all.length() > 0 ? "," : "").append(c);
            }
            add(b, "ctl00_contentPlaceHolder_" + R, by.keySet().iterator().next());
            add(b, P + R + "$radlProductRange", "S");
            for (String c : by.keySet()) add(b, P + R + "$lstProduct", c);
            add(b, P + "btnQuery", "查詢");
            Thread.sleep(1500);
            String html = post(url, b.toString(), ck.toString());
            int at = html.indexOf("查詢結果");
            if (at < 0) return html.contains("查無符合條件資料");
            // 同一樣東西同一天可能有兩個品種：留交易量大的
            HashMap<String, float[]> best = new HashMap<>();       // key＝品項|日序 → {量, 價}
            HashMap<String, String> kindOf = new HashMap<>();
            Pattern date = Pattern.compile("(\\d{2,3})/(\\d{1,2})/(\\d{1,2})");
            for (String[] c : rows(html.substring(at))) {
                if (c.length < 8) continue;
                Matcher dm = date.matcher(c[0]);
                if (!dm.matches()) continue;
                int sp = c[1].indexOf(' ');
                String code = sp < 0 ? c[1] : c[1].substring(0, sp);
                Item it = by.get(code);
                float price = num(c[5]), vol = num(c[7]);
                if (it == null || price <= 0f) continue;
                int d = dayOf(Integer.parseInt(dm.group(1)) + 1911, Integer.parseInt(dm.group(2)), Integer.parseInt(dm.group(3)));
                String k = it.key + "|" + d;
                float[] o = best.get(k);
                if (o == null || vol > o[0]) {
                    best.put(k, new float[]{vol, price});
                    kindOf.put(k, sp < 0 ? "" : c[1].substring(sp + 1).trim());
                }
            }
            for (java.util.Map.Entry<String, float[]> e : best.entrySet()) {
                String[] k = e.getKey().split("\\|");
                Item it = find(k[0]);
                int d = Integer.parseInt(k[1]);
                it.put(d, e.getValue()[1]);
                if (d >= it.lastDay()) it.variety = kindOf.get(e.getKey());
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 中央畜產會的行情總覽頁：一頁就有毛豬（最近五天）、肉牛（每週）、羊、雞鴨。各列自己帶日期，舊的那幾列不收。 */
    private boolean naif() {
        try {
            String html = read(open("https://ppg.naif.org.tw/naif/MarketInformation/Reference/reference.aspx"));
            int sect = 0, t = today(), pd = 0, got = 0;
            String pm = "";
            Pattern md = Pattern.compile("(\\d{1,2})/(\\d{1,2})"), ymd = Pattern.compile("(\\d{4})/(\\d{1,2})/(\\d{1,2})");
            for (String[] c : rows(html)) {
                String h = c[0];
                if (c.length == 5 && "日期".equals(h) && c[1].contains("成交頭數")) { sect = 1; continue; }
                if (c.length == 5 && "市場".equals(h)) { sect = 0; continue; }
                if (c.length == 3 && h.contains("週起始日")) { sect = 2; continue; }
                if (c.length == 5 && "日期".equals(h) && "品項".equals(c[2])) { sect = 3; continue; }
                if (c.length == 5 && "日期".equals(h) && "產品".equals(c[2])) { sect = 4; continue; }
                Matcher m;
                if (sect == 1 && c.length == 5 && (m = md.matcher(h)).matches()) {
                    find("pig").put(dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))), num(c[3]));
                    got++;
                } else if (sect == 2 && c.length == 3 && (m = ymd.matcher(h)).matches()) {
                    if (c[1].equals("閹公牛")) find("cattle").put(dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))), num(c[2]));
                } else if (sect == 3 && c.length == 5 && (m = md.matcher(h)).matches()) {
                    int d = dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                    Item g = find("goat");
                    if (c[2].equals("閹公羊") && d > g.lastDay() && d > t - 14) g.put(d, num(c[4]));
                } else if (sect == 4) {
                    String prod, price;
                    if (c.length == 5 && (m = md.matcher(h)).matches()) {
                        pd = dayOf(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
                        pm = c[1];
                        prod = c[2];
                        price = c[4];
                    } else if (c.length == 3) {
                        prod = c[0];
                        price = c[2];
                    } else continue;
                    if (pd < t - 7 || pd > t + 1) continue;             // 這一列的日期不對（例如停在去年底）：不收
                    if (pm.contains("台北") && prod.equals("白肉雞總貨")) find("broiler").put(pd, num(price));
                    else if (pm.contains("台北") && prod.equals("土雞總貨")) find("native").put(pd, num(price));
                    else if (prod.startsWith("白毛鴨")) find("duck").put(pd, num(price));
                }
            }
            return got > 0;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 漁業署的魚市場行情（台北）：今天沒有就往前找，最多四天。 */
    private boolean fish() {
        try {
            int t = today(), have = find("tilapia").lastDay();
            for (int d = t; d > Math.max(have, t - 4); d--) {
                java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT"));
                c.setTimeInMillis(d * 86400_000L);
                int y = c.get(java.util.Calendar.YEAR) - 1911, mo = c.get(java.util.Calendar.MONTH) + 1, dd = c.get(java.util.Calendar.DAY_OF_MONTH);
                String html = post("https://efish.fa.gov.tw/efish/statistics/daysinglemarketmultifish.htm",
                        "calendarType=tw&year=" + y + "&month=" + mo + "&day=" + dd + "&dateStr=" + y + "." + mo + "." + dd + "&mid=F109&numbers=999&orderby=w", null);
                int got = 0;
                for (String[] r : rows(html)) {
                    if (r.length < 8) continue;
                    for (Item it : items) if (it.group == MEAT && it.codes[0].equals(r[0])) {
                        float p = num(r[7]);
                        if (p > 0f) {
                            it.put(d, p);
                            got++;
                        }
                    }
                }
                if (got > 0) return true;
                Thread.sleep(1500);
            }
            return true;            // 這幾天都沒有交易（休市）也算問過了
        } catch (Throwable e) {
            return false;
        }
    }

    /** 雞蛋產地價：農業部開放資料。這台主機常常整台連不上，連不上就留著上次的。 */
    private boolean egg() {
        try {
            org.json.JSONArray a = new org.json.JSONArray(Feeds.get("https://data.moa.gov.tw/Service/OpenData/FromM/PoultryTransBoiledChickenData.aspx?$top=40"));
            int got = 0;
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.getJSONObject(i);
                String date = "", price = "";
                for (java.util.Iterator<String> k = o.keys(); k.hasNext(); ) {
                    String key = k.next();
                    if (key.contains("日期")) date = o.optString(key);
                    else if (key.contains("雞蛋") && key.contains("產地")) price = o.optString(key);
                }
                String[] p = date.trim().split("[^0-9]+");
                if (p.length < 3) continue;
                int y = Integer.parseInt(p[0]);
                float v = num(price);
                if (v <= 0f) continue;
                find("egg").put(dayOf(y < 1911 ? y + 1911 : y, Integer.parseInt(p[1]), Integer.parseInt(p[2])), v);
                got++;
            }
            return got > 0;
        } catch (Throwable e) {
            return false;
        }
    }
}
