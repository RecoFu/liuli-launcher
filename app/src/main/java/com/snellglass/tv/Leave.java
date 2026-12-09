package com.snellglass.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 災防假（天然災害停止上班上課）：解析行政院人事行政總處的公告頁，整理成資訊列放得下的一行一行。
 *
 * 公告頁在有狀況時會列出全部縣市，每個縣市一格、裡面用換行分成好幾句，實際出現過的寫法：
 * 「今天停止上班、停止上課。」「明天照常上班、照常上課。」「尚未列入警戒區。」
 * 「六龜區:明天停止上班、停止上課。」（只有部分鄉鎮）、「○○國民小學:今天照常上班、停止上課。」（個別學校只停課）、
 * 「蘭嶼鄉:今天中午12:00起停止上班、停止上課。」（從幾點起）、「古坑鄉:明天已達停止上班及上課標準。」
 * 沒看過的句子（例如預告幾點宣布）照原文顯示，不猜意思。各縣市隨時會改，所以畫面上要帶公告頁的更新時間。
 */
final class Leave {
    private Leave() {}

    static final int NONE = 0, NORMAL = 1, CLASS = 2, OFF = 3, OTHER = 4;

    static final class Row {
        String city = "";
        /** 每一句：適用的區域（""＝整個縣市）、原文、種類。 */
        final ArrayList<String> area = new ArrayList<>(), text = new ArrayList<>();
        final ArrayList<Integer> kind = new ArrayList<>();

        /** 有沒有值得顯示的（停班、停課，或看不懂的句子）。 */
        boolean notable() {
            for (int k : kind) if (k >= CLASS) return true;
            return false;
        }

        int worst() {
            int w = NONE;
            for (int k : kind) if (k != OTHER) w = Math.max(w, k);
            return w;
        }
    }

    private static String strip(String s) {
        return s.replaceAll("(?s)<[^>]*>", " ").replace("&nbsp;", " ").replaceAll("[\\s\\u3000]+", " ").trim();
    }

    /** 公告頁的「更新時間：2026/12/09 21:10:15」→「12/9 21:10」；找不到回 ""。 */
    static String updated(String html) {
        Matcher m = Pattern.compile("更新時間[：:]\\s*\\d{4}/(\\d{1,2})/(\\d{1,2})\\s+(\\d{1,2}):(\\d{2})").matcher(html);
        return m.find() ? Integer.parseInt(m.group(1)) + "/" + Integer.parseInt(m.group(2)) + " " + Integer.parseInt(m.group(3)) + ":" + m.group(4) : "";
    }

    /** 每個縣市一筆；頁面上沒有表格（平常沒有任何狀況）回傳長度 0。 */
    static Row[] parse(String html) {
        ArrayList<Row> out = new ArrayList<>();
        int a = html.indexOf("Table_Body\">");
        if (a < 0) a = html.indexOf("<TBODY");
        if (a < 0) return new Row[0];
        int e = html.indexOf("</TABLE>", a);
        String body = e < 0 ? html.substring(a) : html.substring(a, e);
        Matcher m = Pattern.compile("(?is)<TR[^>]*>(.*?)</TR>").matcher(body);
        Pattern cell = Pattern.compile("(?is)<TD[^>]*>(.*?)</TD>"), lead = Pattern.compile("^(.{1,60}?)\\s*[:：](?!\\d\\d)\\s*");
        while (m.find()) {
            Matcher td = cell.matcher(m.group(1));
            String city = td.find() ? strip(td.group(1)) : "", what = td.find() ? td.group(1) : "";
            if (city.isEmpty() || city.length() > 6 || !city.matches(".*[市縣]$")) continue;       // 最後那一列是注意事項，不是縣市
            Row r = new Row();
            r.city = city;
            for (String part : what.split("(?i)<br\\s*/?>")) {
                String t = strip(part);
                if (t.isEmpty()) continue;
                Matcher l = lead.matcher(t);
                String area = "";
                if (l.find()) {                                  // 「六龜區:明天…」；「今天中午12:00起」裡的冒號不算
                    area = l.group(1).trim();
                    t = t.substring(l.end());
                }
                r.area.add(area);
                r.text.add(t);
                r.kind.add(kind(t));
            }
            if (!r.text.isEmpty()) out.add(r);
        }
        return out.toArray(new Row[0]);
    }

    static int kind(String t) {
        if (t.contains("照常上班") && t.contains("停止上課")) return CLASS;
        if (t.contains("停止上班")) return OFF;
        if (t.contains("停止上課")) return CLASS;
        if (t.contains("照常上班") || t.contains("照常上課")) return NORMAL;
        if (t.contains("尚未列入警戒")) return NONE;
        return OTHER;
    }

    /** 縮短常見的句子；沒看過的句子只去掉句尾的句號。 */
    static String brief(String t) {
        return t.replaceAll("[。\\s]+$", "").replace("已達停止上班及上課標準", "達停班停課標準").replace("停止上班、停止上課", "停班停課")
                .replace("照常上班、停止上課", "照常上班、停課").replace("照常上班、照常上課", "照常上班上課");
    }

    private static boolean school(String area) {
        return area.replaceAll("[（(][^（()）]*[)）]$", "").matches(".*(學|學校|小|中|園|分校|分班)$");
    }

    /**
     * 一個縣市整理成一行（不含縣市名）。整個縣市的句子用「・」接；只有部分地區的照同一種宣布合併：
     * 「六龜區、桃源區等 9 處：明天停班停課」「13 所學校：明天照常上班、停課」。
     */
    static String line(Row r) {
        StringBuilder whole = new StringBuilder();
        LinkedHashMap<String, ArrayList<String>> part = new LinkedHashMap<>();
        boolean partial = false;
        for (int i = 0; i < r.text.size(); i++) if (!r.area.get(i).isEmpty()) partial = true;
        for (int i = 0; i < r.text.size(); i++) {
            String b = brief(r.text.get(i));
            if (r.area.get(i).isEmpty()) {
                if (partial && r.kind.get(i) == NONE) continue;        // 「尚未列入警戒區」但有鄉鎮另外宣布：只講那些鄉鎮
                whole.append(whole.length() > 0 ? "・" : "").append(b);
            } else {
                ArrayList<String> g = part.get(b);
                if (g == null) part.put(b, g = new ArrayList<>());
                g.add(r.area.get(i));
            }
        }
        StringBuilder sb = new StringBuilder(whole);
        for (Map.Entry<String, ArrayList<String>> g : part.entrySet()) {
            ArrayList<String> places = new ArrayList<>();
            int schools = 0;
            for (String a : g.getValue()) {
                if (school(a)) schools++;
                else places.add(a.startsWith(r.city) && a.length() > r.city.length() ? a.substring(r.city.length()) : a);
            }
            StringBuilder who = new StringBuilder();
            for (int i = 0; i < Math.min(2, places.size()); i++) who.append(i > 0 ? "、" : "").append(places.get(i));
            if (places.size() > 2) who.append("等 ").append(places.size()).append(" 處");
            if (schools > 0) who.append(who.length() > 0 ? "、" : "").append(schools).append(" 所學校");
            sb.append(sb.length() > 0 ? "；" : "").append(who).append("：").append(g.getKey());
        }
        return sb.toString();
    }

    /** 很多縣市宣布同一件事的時候先講總數：「全臺 20 個縣市今天停班停課」。回傳 {那一句, 被它涵蓋的單行寫法…}；沒有回傳 null。 */
    static String[] nation(Row[] rows) {
        LinkedHashMap<String, Integer> n = new LinkedHashMap<>();
        for (Row r : rows) {
            if (r.worst() < CLASS) continue;
            String l = line(r);
            Integer c = n.get(l);
            n.put(l, c == null ? 1 : c + 1);
        }
        String best = null;
        int cnt = 0;
        for (Map.Entry<String, Integer> e : n.entrySet()) if (e.getValue() > cnt) {
            cnt = e.getValue();
            best = e.getKey();
        }
        return cnt >= 6 ? new String[]{(cnt >= rows.length ? "全臺 " : "") + cnt + " 個縣市：" + best, best} : null;
    }

    /**
     * 資訊列要顯示的每一行，設定的縣市排第一（就算它照常上班也列出來，讓人知道看過了）。
     * 回傳的第一個元素：「0」第一行不是設定的縣市、「1」是但它沒有停班停課、「2」是而且有。沒有任何縣市有狀況回傳 null。
     */
    static ArrayList<String> lines(Row[] rows, String home) {
        boolean any = false;
        for (Row r : rows) any |= r.notable();
        if (!any) return null;
        ArrayList<String> out = new ArrayList<>();
        out.add("0");
        String[] nat = nation(rows);
        for (Row r : rows) {
            if (r.city.replace('台', '臺').equals(home)) {
                out.set(0, r.notable() ? "2" : "1");
                out.add(r.city + "：" + line(r));
            }
        }
        if (nat != null) out.add(nat[0]);
        for (Row r : rows) {
            if (r.city.replace('台', '臺').equals(home) || !r.notable()) continue;
            String l = line(r);
            if (nat != null && l.equals(nat[1])) continue;
            out.add(r.city + "：" + l);
        }
        return out;
    }
}
