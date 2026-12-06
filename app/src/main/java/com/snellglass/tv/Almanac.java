package com.snellglass.tv;

import com.nlf.calendar.Lunar;
import com.nlf.calendar.LunarMonth;
import com.nlf.calendar.LunarTime;
import com.nlf.calendar.Solar;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * 農民曆：農曆日期、節氣、宜忌、沖煞、吉時、節日。農曆的一天從 23:00（子時）起算，國曆節日照國曆。
 * 曆法由 lunar 函式庫算（輸出簡體字，這裡用小對照表轉成正體）。一天只算一次。
 */
final class Almanac {
    String year = "";        // 丙午年（馬）
    String date = "";        // 十月廿九
    String term;             // 今天是節氣才有
    String nextTerm = "";    // 冬至　12月22日
    String yi = "", ji = "", chong = "", hours = "";
    String festival;         // 今天的節日（可能好幾個，用・隔開）
    int day;                 // 農曆日

    /** 主畫面第二行：今天最值得提的一件事，沒有就給宜忌。 */
    String line() {
        if (festival != null) return festival;
        if (day == 1 || day == 15) return "今日" + (day == 1 ? "初一" : "十五") + "・拜拜";
        if (term != null) return "今日" + term;
        String a = head(yi, 3), b = head(ji, 2);
        if (a.isEmpty() && b.isEmpty()) return "";
        return (a.isEmpty() ? "" : "宜 " + a) + (a.isEmpty() || b.isEmpty() ? "" : "　") + (b.isEmpty() ? "" : "忌 " + b);
    }

    private static String head(String s, int n) {
        String[] p = s.split("・");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.length && i < n; i++) {
            if (p[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append("・");
            sb.append(p[i]);
        }
        return sb.toString();
    }

    private static long cacheKey = -1;
    private static Almanac cache;

    static Almanac of(Calendar now) {
        Calendar l = (Calendar) now.clone();
        if (l.get(Calendar.HOUR_OF_DAY) >= 23) l.add(Calendar.DAY_OF_MONTH, 1);
        long key = (now.get(Calendar.YEAR) * 400L + now.get(Calendar.DAY_OF_YEAR)) * 2 + (now.get(Calendar.HOUR_OF_DAY) >= 23 ? 1 : 0);
        if (key == cacheKey && cache != null) return cache;
        Almanac a = new Almanac();
        try {
            Lunar lu = Solar.fromYmd(l.get(Calendar.YEAR), l.get(Calendar.MONTH) + 1, l.get(Calendar.DAY_OF_MONTH)).getLunar();
            a.day = lu.getDay();
            a.year = lu.getYearInGanZhi() + "年（" + hant(lu.getYearShengXiao()) + "）";
            a.date = hant(lu.getMonthInChinese()) + "月" + hant(lu.getDayInChinese());
            String jq = lu.getJieQi();
            a.term = jq == null || jq.isEmpty() ? null : hant(jq);
            // 下一個節氣：從明天算起（今天就是節氣時不要再報今天）
            Calendar t = (Calendar) l.clone();
            t.add(Calendar.DAY_OF_MONTH, 1);
            com.nlf.calendar.JieQi nj = Solar.fromYmd(t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, t.get(Calendar.DAY_OF_MONTH)).getLunar().getNextJieQi(true);
            Solar ns = nj.getSolar();
            a.nextTerm = hant(nj.getName()) + "　" + ns.getMonth() + "月" + ns.getDay() + "日";
            a.yi = join(lu.getDayYi());
            a.ji = join(lu.getDayJi());
            a.chong = "沖" + hant(lu.getDayChongShengXiao()) + "　煞" + hant(lu.getDaySha());
            StringBuilder h = new StringBuilder();
            List<LunarTime> ts = lu.getTimes();
            for (int i = 0; i < ts.size() && i < 12; i++) {
                if ("吉".equals(ts.get(i).getTianShenLuck())) h.append(h.length() > 0 ? " " : "").append(ts.get(i).getZhi());
            }
            a.hours = h.toString();

            // 節日：農曆的照農曆日（23:00 換日），國曆的照國曆
            List<String> f = new ArrayList<>();
            int lm = lu.getMonth(), ld = lu.getDay();
            if (lm == 1 && ld == 1) f.add("春節");
            if (lm == 1 && ld == 15) f.add("元宵節");
            if (lm == 5 && ld == 5) f.add("端午節");
            if (lm == 7 && ld == 7) f.add("七夕");
            if (lm == 7 && ld == 15) f.add("中元節");
            if (lm == 8 && ld == 15) f.add("中秋節");
            if (lm == 9 && ld == 9) f.add("重陽節");
            if (lm == 12 && ld == 8) f.add("臘八節");
            if (lm == 12) {
                LunarMonth mm = LunarMonth.fromYm(lu.getYear(), 12);
                if (mm != null && ld == mm.getDayCount()) f.add("除夕");
            }
            int sm = now.get(Calendar.MONTH) + 1, sd = now.get(Calendar.DAY_OF_MONTH);
            if (sm == 1 && sd == 1) f.add("元旦");
            if (sm == 2 && sd == 14) f.add("情人節");
            if (sm == 2 && sd == 28) f.add("和平紀念日");
            if (sm == 4 && sd == 4) f.add("兒童節");
            if (sm == 5 && sd == 1) f.add("勞動節");
            if (sm == 9 && sd == 28) f.add("教師節");
            if (sm == 10 && sd == 10) f.add("國慶日");
            if (sm == 12 && sd == 25) f.add("聖誕節");
            if (sm == 12 && sd == 31) f.add("跨年夜");
            if (sm == 5 && now.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY && sd >= 8 && sd <= 14) f.add("母親節");
            if (sm == 8 && sd == 8) f.add("父親節");
            if (!f.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (String s : f) sb.append(sb.length() > 0 ? "・" : "").append(s);
                a.festival = sb.toString();
            }
        } catch (Throwable ignored) {
        }
        cacheKey = key;
        cache = a;
        return a;
    }

    /** 月曆格子裡那一天的小字：節氣優先，初一顯示月份，其餘顯示農曆日。 */
    static String dayLabel(int y, int m, int d) {
        try {
            Lunar lu = Solar.fromYmd(y, m, d).getLunar();
            String jq = lu.getJieQi();
            if (jq != null && !jq.isEmpty()) return hant(jq);
            if (lu.getDay() == 1) return hant(lu.getMonthInChinese()) + "月";
            return hant(lu.getDayInChinese());
        } catch (Throwable e) {
            return "";
        }
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        if (l != null) for (String s : l) sb.append(sb.length() > 0 ? "・" : "").append(hant(s));
        return sb.toString();
    }

    // 農民曆用字很少：成對列出「簡體、正體」
    private static final String PAIRS = "动動纳納财財开開斋齋会會亲親进進盖蓋栋棟竖豎庙廟谢謝词詞讼訟诉訴订訂结結网網猎獵渔漁补補扫掃坏壞诸諸"
            + "经經络絡酝醞酿釀养養种種归歸宁寧问問带帶头頭疗療针針医醫绘繪仓倉栖棲门門硙磑筑築帐帳寿壽殓殮启啟钻鑽坟墳涂塗饰飾墙牆"
            + "习習艺藝学學货貨产產机機无無岁歲鸡雞龙龍马馬猪豬腊臘惊驚蛰蟄满滿处處东東冲沖复復对對鱼魚乐樂礼禮灯燈药藥园園车車书書"
            + "个個为為闭閉关關离離见見贵貴间間时時义義过過传傳厨廚献獻祷禱愿願赏賞执執鸣鳴兴興举舉达達远遠迁遷发發余餘庆慶缘緣馀餘"
            + "丧喪挂掛桥橋厕廁断斷蚁蟻闰閏";

    static String hant(String s) {
        if (s == null) return "";
        s = s.replace("理发", "理髮").replace("上梁", "上樑").replace("谷雨", "穀雨").replace("雇佣", "僱傭");
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int k = PAIRS.indexOf(ch);
            sb.append(k >= 0 && (k & 1) == 0 ? PAIRS.charAt(k + 1) : ch);
        }
        return sb.toString();
    }
}
