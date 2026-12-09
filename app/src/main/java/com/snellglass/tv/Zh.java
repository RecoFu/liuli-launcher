package com.snellglass.tv;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 簡體轉繁體，給只有簡體版的新聞標題用。不連網：一份單字對照表（assets/s2t.txt，每兩個字一組「簡繁」）
 * 加上這裡的修正——對照表對一簡對多繁的字很保守（后、于、云…都不轉），所以常用的那一邊在 FIX 補上，
 * 另一邊用 PHRASE 的詞來救（头发→頭髮、皇后不變）。只轉字形，不換兩岸用語（互联网還是互聯網）。
 */
final class Zh {
    private static char[] map;

    /** 單字的預設轉法：對照表沒有、或給了台灣不常用的寫法的。 */
    private static final String FIX = "后後于於并並云雲余餘么麼范範采採丑醜斗鬥伙夥夸誇咸鹹占佔筑築冲衝游遊愿願涂塗杰傑脏髒"
            + "台台症症凶凶芸芸";

    /** 整個詞照這裡的寫法（左簡右繁，字數一樣），蓋過單字的結果。 */
    private static final String PHRASE = "头发>頭髮 理发>理髮 毛发>毛髮 白发>白髮 金发>金髮 黑发>黑髮 长发>長髮 短发>短髮 发型>髮型 假发>假髮 脱发>脫髮 染发>染髮 洗发>洗髮 秀发>秀髮 毫发>毫髮"
            + " 皇后>皇后 王后>王后 太后>太后 天后>天后 影后>影后 歌后>歌后 球后>球后 封后>封后"
            + " 这里>這裡 那里>那裡 哪里>哪裡 里面>裡面 里头>裡頭 里边>裡邊 心里>心裡 家里>家裡 城里>城裡 手里>手裡 夜里>夜裡 眼里>眼裡 嘴里>嘴裡 屋里>屋裡 村里>村裡 市里>市裡"
            + " 年里>年裡 月里>月裡 天里>天裡 内里>內裡 里外>裡外 水里>水裡 车里>車裡 日子里>日子裡 时间里>時間裡 世界里>世界裡"
            + " 干部>幹部 骨干>骨幹 能干>能幹 干事>幹事 干掉>幹掉 干将>幹將 主干>主幹 树干>樹幹 干线>幹線 干细胞>幹細胞 干劲>幹勁 实干>實幹 干活>幹活"
            + " 干净>乾淨 干燥>乾燥 干旱>乾旱 干杯>乾杯 饼干>餅乾 干脆>乾脆 烘干>烘乾 晒干>曬乾 干涸>乾涸 干货>乾貨 干洗>乾洗"
            + " 面条>麵條 面包>麵包 面粉>麵粉 拉面>拉麵 泡面>泡麵 方便面>方便麵 面食>麵食 面馆>麵館 面团>麵團 炒面>炒麵 汤面>湯麵 牛肉面>牛肉麵"
            + " 人云亦云>人云亦云 不知所云>不知所云"
            + " 合并>合併 并购>併購 吞并>吞併 兼并>兼併 并入>併入 并吞>併吞 并发症>併發症"
            + " 台风>颱風"
            + " 心脏>心臟 内脏>內臟 肾脏>腎臟 肝脏>肝臟 脏器>臟器 五脏>五臟"
            + " 风采>風采 神采>神采 丰采>丰采"
            + " 小丑>小丑 北斗>北斗 漏斗>漏斗 泰斗>泰斗 斗篷>斗篷"
            + " 伙食>伙食 家伙>傢伙"
            + " 席卷>席捲 卷入>捲入 卷土重来>捲土重來 卷走>捲走"
            + " 杂志>雜誌 标志>標誌"
            + " 周一>週一 周二>週二 周三>週三 周四>週四 周五>週五 周六>週六 周日>週日 上周>上週 本周>本週 下周>下週 周末>週末 每周>每週 一周>一週 两周>兩週 数周>數週 周年>週年 周刊>週刊 这周>這週"
            + " 老板>老闆 手表>手錶 钟表>鐘錶"
            + " 制造>製造 制作>製作 制品>製品 制药>製藥 研制>研製 制成>製成 复制>複製 印制>印製 特制>特製 监制>監製 制片>製片 制衣>製衣 精制>精製 炼制>煉製"
            + " 征收>徵收 象征>象徵 特征>特徵 征兆>徵兆 征求>徵求 征召>徵召 征兵>徵兵 征税>徵稅 征用>徵用 应征>應徵 征询>徵詢 征集>徵集"
            + " 批准>批准 核准>核准 准许>准許 获准>獲准 不准>不准 准予>准予"
            + " 冲洗>沖洗 冲绳>沖繩 冲泡>沖泡 冲刷>沖刷 冲淡>沖淡 冲走>沖走 冲毁>沖毀"
            + " 词汇>詞彙 汇报>彙報 汇总>彙總 汇编>彙編 汇集>彙集 汇整>彙整"
            + " 划船>划船 划算>划算"
            + " 游泳>游泳 上游>上游 下游>下游 中游>中游 游击>游擊 游牧>游牧 游离>游離 游资>游資"
            + " 收获>收穫"
            + " 尽管>儘管 尽快>儘快 尽量>儘量 尽早>儘早"
            + " 复杂>複雜 重复>重複 复合>複合 复数>複數 复印>複印 繁复>繁複 复式>複式 回复>回覆 答复>答覆 批复>批覆 复核>覆核"
            + " 日历>日曆 农历>農曆 公历>公曆 阳历>陽曆 阴历>陰曆 历法>曆法"
            + " 关系>關係 联系>聯繫 维系>維繫 干系>干係"
            + " 一只>一隻 两只>兩隻 船只>船隻 只身>隻身 数只>數隻 多只>多隻"
            + " 放松>放鬆 轻松>輕鬆 宽松>寬鬆 松动>鬆動 松懈>鬆懈 松绑>鬆綁 松散>鬆散 松开>鬆開 松口>鬆口"
            + " 钟爱>鍾愛 钟情>鍾情"
            + " 谷物>穀物 稻谷>稻穀 五谷>五穀"
            + " 胡子>鬍子 胡须>鬍鬚"
            + " 标签>標籤 书签>書籤"
            + " 沈阳>瀋陽"
            + " 借口>藉口 凭借>憑藉"
            + " 忧郁>憂鬱 抑郁>抑鬱 郁闷>鬱悶"
            + " 细致>細緻 精致>精緻 别致>別緻"
            + " 迂回>迂迴 巡回>巡迴 回旋>迴旋 回避>迴避 轮回>輪迴 回响>迴響"
            + " 舍弃>捨棄 不舍>不捨 取舍>取捨 施舍>施捨 舍得>捨得"
            + " 苏醒>甦醒 复苏>復甦"
            + " 防御>防禦 抵御>抵禦"
            + " 占卜>占卜 咸丰>咸豐 姓于>姓于";

    private static String[] phS, phT;

    /** 開機時叫一次（背景執行緒）；沒載入過就原樣回傳。 */
    static synchronized void load(Context ctx) {
        if (map != null) return;
        char[] m = new char[0x10000];
        try (InputStream in = ctx.getAssets().open("s2t.txt")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String s = out.toString("UTF-8");
            for (int i = 0; i + 1 < s.length(); i += 2) m[s.charAt(i)] = s.charAt(i + 1);
        } catch (Throwable e) {
            android.util.Log.w("SnellGlass", "s2t", e);
        }
        for (int i = 0; i + 1 < FIX.length(); i += 2) m[FIX.charAt(i)] = FIX.charAt(i + 1);
        String[] p = PHRASE.split(" ");
        String[] a = new String[p.length], b = new String[p.length];
        int k = 0;
        for (String q : p) {
            int at = q.indexOf('>');
            if (at <= 0 || at * 2 + 1 != q.length()) continue;       // 左右字數要一樣
            a[k] = q.substring(0, at);
            b[k++] = q.substring(at + 1);
        }
        phS = java.util.Arrays.copyOf(a, k);
        phT = java.util.Arrays.copyOf(b, k);
        map = m;
    }

    static String s2t(String s) {
        char[] m = map;
        if (m == null || s == null || s.isEmpty()) return s;
        char[] o = s.toCharArray();
        for (int i = 0; i < o.length; i++) if (m[o[i]] != 0) o[i] = m[o[i]];
        for (int k = 0; k < phS.length; k++) {
            String p = phS[k];
            for (int at = s.indexOf(p); at >= 0; at = s.indexOf(p, at + p.length())) phT[k].getChars(0, p.length(), o, at);
        }
        return new String(o);
    }
}
