package com.snellglass.tv;

import com.nlf.calendar.JieQi;
import com.nlf.calendar.Lunar;
import com.nlf.calendar.LunarMonth;
import com.nlf.calendar.LunarTime;
import com.nlf.calendar.Solar;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;

/**
 * 農民曆：農曆日期、節氣、宜忌、沖煞、吉時、節日。曆法由 lunar 函式庫算（輸出簡體字，這裡用小對照表轉成正體）。
 * 一個 Almanac 是「某個國曆日」的資料；主畫面用 [now]：農曆的一天從 23:00（子時）起算，國曆節日照國曆。
 */
final class Almanac {
    int y, m, d;             // 國曆
    String year = "";        // 丙午年
    String zodiac = "";      // 馬
    String month = "";       // 十月 / 閏六月
    String dayText = "";     // 廿九
    String date = "";        // 十月廿九
    int lunarMonth, day;     // 農曆月（閏月為負）、日
    boolean monthEnd;
    String term;             // 這一天是節氣才有
    String nextTerm = "";    // 冬至　12月22日
    final List<String> yiList = new ArrayList<>(), jiList = new ArrayList<>(), fests = new ArrayList<>();
    String chong = "", hours = "";
    String festival;         // 節日（好幾個用・隔開），沒有是 null
    // 主畫面用
    String tag;              // 金色標籤：今天的節日／初一十五／節氣，都沒有就看明天
    String shichen = "";     // 現在的時辰

    boolean baiBai() {
        return day == 1 || day == 15;
    }

    boolean zuoYa() {
        return day == 2 || day == 16;
    }

    /** 月曆格子的小字：節日 > 節氣 > 初一顯示月份 > 農曆日。 */
    String cell() {
        if (!fests.isEmpty()) return fests.get(0);
        if (term != null) return term;
        return day == 1 ? month : dayText;
    }

    boolean cellGold() {
        return !fests.isEmpty() || term != null;
    }

    static String head(List<String> l, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size() && i < n; i++) sb.append(i > 0 ? "・" : "").append(l.get(i));
        return sb.length() == 0 ? "—" : sb.toString();
    }

    static String shiChen(int hour) {
        return "子丑寅卯辰巳午未申酉戌亥".charAt(((hour + 1) / 2) % 12) + "時";
    }

    private static final HashMap<Integer, Almanac> cache = new HashMap<>();

    /** 只看算過的；還沒算就回 null（不等正在算的那一天）。 */
    static Almanac peek(int y, int m, int d) {
        Almanac a = done.get(y * 500 + m * 32 + d);
        return a != null ? a : lite.get(y * 500 + m * 32 + d);
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, Almanac> lite = new java.util.concurrent.ConcurrentHashMap<>();

    /** 月曆格子用：只算農曆日、節氣、節日；宜忌、沖煞、吉時、下個節氣不算（那些佔掉大半時間，只有選中的那一天要）。 */
    static synchronized Almanac light(int y, int m, int d) {
        int key = y * 500 + m * 32 + d;
        Almanac a = done.get(key);
        if (a == null) a = lite.get(key);
        if (a != null) return a;
        if (lite.size() > 800) lite.clear();
        a = build(y, m, d, false);
        lite.put(key, a);
        return a;
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, Almanac> done = new java.util.concurrent.ConcurrentHashMap<>();

    /** 某個國曆日的農民曆（整天，不管子時換日）。算過的留著。 */
    static synchronized Almanac day(int y, int m, int d) {
        int key = y * 500 + m * 32 + d;
        Almanac a = cache.get(key);
        if (a != null) return a;
        if (cache.size() > 400) {
            cache.clear();
            done.clear();
        }
        a = build(y, m, d, true);
        cache.put(key, a);
        done.put(key, a);
        return a;
    }

    private static Almanac build(int y, int m, int d, boolean full) {
        Almanac a = new Almanac();
        a.y = y;
        a.m = m;
        a.d = d;
        try {
            Lunar lu = Solar.fromYmd(y, m, d).getLunar();
            a.day = lu.getDay();
            a.lunarMonth = lu.getMonth();
            a.year = lu.getYearInGanZhi() + "年";
            a.zodiac = hant(lu.getYearShengXiao());
            a.month = hant(lu.getMonthInChinese()) + "月";
            a.dayText = hant(lu.getDayInChinese());
            a.date = a.month + a.dayText;
            String jq = lu.getJieQi();
            a.term = jq == null || jq.isEmpty() ? null : hant(jq);
            Calendar t = Calendar.getInstance();
            if (full) {
            // 下一個節氣：從明天算起（今天就是節氣時不要再報今天）
            t.clear();
            t.set(y, m - 1, d);
            t.add(Calendar.DAY_OF_MONTH, 1);
            JieQi nj = Solar.fromYmd(t.get(Calendar.YEAR), t.get(Calendar.MONTH) + 1, t.get(Calendar.DAY_OF_MONTH)).getLunar().getNextJieQi(true);
            Solar ns = nj.getSolar();
            a.nextTerm = hant(nj.getName()) + "　" + ns.getMonth() + "月" + ns.getDay() + "日";
            for (String s : lu.getDayYi()) a.yiList.add(hant(s));
            for (String s : lu.getDayJi()) a.jiList.add(hant(s));
            a.chong = "沖" + hant(lu.getDayChongShengXiao()) + "　煞" + hant(lu.getDaySha());
            StringBuilder h = new StringBuilder();
            List<LunarTime> ts = lu.getTimes();
            for (int i = 0; i < ts.size() && i < 12; i++) {
                if ("吉".equals(ts.get(i).getTianShenLuck())) h.append(h.length() > 0 ? "　" : "").append(ts.get(i).getZhi());
            }
            a.hours = h.length() == 0 ? "—" : h.toString();
            }
            int lm = a.lunarMonth, ld = a.day;
            LunarMonth mm = LunarMonth.fromYm(lu.getYear(), lm);
            a.monthEnd = mm != null && ld == mm.getDayCount();
            // 國曆節日
            add(a, m == 1 && d == 1, "元旦");
            add(a, m == 2 && d == 14, "西洋情人節");
            add(a, m == 2 && d == 28, "和平紀念日");
            add(a, m == 3 && d == 8, "婦女節");
            add(a, m == 3 && d == 12, "植樹節");
            add(a, m == 4 && d == 4, "兒童節");
            add(a, m == 5 && d == 1, "勞動節");
            t.clear();
            t.set(y, m - 1, d);
            add(a, m == 5 && t.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY && d >= 8 && d <= 14, "母親節");
            add(a, m == 8 && d == 8, "父親節");
            add(a, m == 9 && d == 28, "教師節");
            add(a, m == 10 && d == 10, "國慶日");
            add(a, m == 10 && d == 25, "臺灣光復節");
            add(a, m == 10 && d == 31, "萬聖節");
            add(a, m == 12 && d == 24, "平安夜");
            add(a, m == 12 && d == 25, "聖誕節");
            add(a, m == 12 && d == 31, "跨年夜");
            // 農曆節日（閏月不算）
            add(a, lm == 1 && ld == 1, "春節");
            add(a, lm == 1 && ld == 2, "回娘家");
            add(a, lm == 1 && ld == 9, "天公生");
            add(a, lm == 1 && ld == 15, "元宵節");
            add(a, lm == 2 && ld == 2, "土地公生");
            add(a, lm == 3 && ld == 23, "媽祖生");
            add(a, lm == 5 && ld == 5, "端午節");
            add(a, lm == 7 && ld == 1, "開鬼門");
            add(a, lm == 7 && ld == 7, "七夕");
            add(a, lm == 7 && ld == 15, "中元節");
            add(a, lm == 7 && a.monthEnd, "關鬼門");
            add(a, lm == 8 && ld == 15, "中秋節");
            add(a, lm == 9 && ld == 9, "重陽節");
            add(a, lm == 12 && ld == 8, "臘八");
            add(a, lm == 12 && ld == 16, "尾牙");
            add(a, lm == 12 && ld == 24, "送神");
            add(a, lm == 12 && a.monthEnd, "除夕");
            add(a, "清明".equals(a.term), "清明節");
            if ("冬至".equals(a.term) || "立春".equals(a.term)) a.fests.add(a.term);
            if (!a.fests.isEmpty()) a.festival = join(a.fests, "・");
        } catch (Throwable ignored) {
        }
        return a;
    }

    private static void add(Almanac a, boolean on, String name) {
        if (on) a.fests.add(name);
    }

    private static long nowKey = -1;
    private static Almanac nowCache;

    /** 主畫面：現在。23:00 以後農曆、宜忌算下一天，國曆節日仍照今天。 */
    static Almanac now(Calendar now) {
        int hour = now.get(Calendar.HOUR_OF_DAY);
        long key = (now.get(Calendar.YEAR) * 400L + now.get(Calendar.DAY_OF_YEAR)) * 24 + hour;
        if (key == nowKey && nowCache != null) return nowCache;
        Calendar l = (Calendar) now.clone();
        if (hour >= 23) l.add(Calendar.DAY_OF_MONTH, 1);
        Almanac lunar = day(l.get(Calendar.YEAR), l.get(Calendar.MONTH) + 1, l.get(Calendar.DAY_OF_MONTH));
        Almanac solar = day(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH));
        Almanac a = new Almanac();
        a.y = solar.y;
        a.m = solar.m;
        a.d = solar.d;
        a.year = lunar.year;
        a.zodiac = lunar.zodiac;
        a.month = lunar.month;
        a.dayText = lunar.dayText;
        a.date = lunar.date;
        a.day = lunar.day;
        a.lunarMonth = lunar.lunarMonth;
        a.term = lunar.term;
        a.nextTerm = lunar.nextTerm;
        a.yiList.addAll(lunar.yiList);
        a.jiList.addAll(lunar.jiList);
        a.chong = lunar.chong;
        a.hours = lunar.hours;
        a.shichen = shiChen(hour);
        // 節日：國曆的看今天，農曆的看農曆日
        for (String s : solar.fests) if (isSolarFest(s)) a.fests.add(s);
        for (String s : lunar.fests) if (!isSolarFest(s) && !a.fests.contains(s)) a.fests.add(s);
        if (!a.fests.isEmpty()) a.festival = join(a.fests, "・");
        if (a.festival != null) a.tag = a.festival;
        else if (a.baiBai()) a.tag = "今日" + (a.day == 1 ? "初一" : "十五") + "・拜拜";
        else if (a.term != null) a.tag = a.term;
        else {
            // 明天：從農曆日再往後一天
            l.add(Calendar.DAY_OF_MONTH, 1);
            Almanac t = day(l.get(Calendar.YEAR), l.get(Calendar.MONTH) + 1, l.get(Calendar.DAY_OF_MONTH));
            if (t.festival != null) a.tag = "明天" + t.fests.get(0);
            else if (t.baiBai()) a.tag = "明天" + (t.day == 1 ? "初一" : "十五");
        }
        nowKey = key;
        nowCache = a;
        return a;
    }

    private static final String SOLAR_FESTS = " 元旦 西洋情人節 和平紀念日 婦女節 植樹節 兒童節 勞動節 母親節 父親節 教師節 國慶日 臺灣光復節 萬聖節 平安夜 聖誕節 跨年夜 ";

    private static boolean isSolarFest(String s) {
        return SOLAR_FESTS.contains(" " + s + " ");
    }

    private static String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() > 0 ? sep : "").append(s);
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
