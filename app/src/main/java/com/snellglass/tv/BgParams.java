package com.snellglass.tv;

/**
 * 每個背景樣式開放給使用者調的參數。樣式的程式用 b.par(編號) 取目前的值；設定畫面照這張表列出滑桿。
 * 預設值就是原本寫死的數值——全部用預設值時，畫面要和開放參數之前一模一樣。
 */
final class BgParams {
    static final class Par {
        final String label, hint;
        final float min, max, step, def;
        final int decimals;

        Par(String label, String hint, float min, float max, float step, float def, int decimals) {
            this.label = label;
            this.hint = hint;
            this.min = min;
            this.max = max;
            this.step = step;
            this.def = def;
            this.decimals = decimals;
        }
    }

    static final Par[][] PARS = new Par[Backdrop.COUNT][];

    private static Par p(String label, String hint, float min, float max, float step, float def, int decimals) {
        return new Par(label, hint, min, max, step, def, decimals);
    }

    private static void def(int style, Par... pars) {
        PARS[style] = pars;
    }

    static {
        for (int i = 0; i < Backdrop.COUNT; i++) PARS[i] = new Par[0];
        // 每個樣式的參數寫在這裡，編號就是順序（樣式的程式用 b.par(編號) 取值，改順序要兩邊一起改）。
        // 「色彩跨度」＝調色盤裡各個顏色和主色差多少色相的倍數：0 是單色，1 是原本的配色。
        def(Backdrop.MESH,
                p("漩渦", null, 0f, 1f, 0.02f, 0.12f, 2),
                p("扭曲", null, 0f, 1.5f, 0.05f, 0.8f, 2),
                p("色彩跨度", null, 0f, 2f, 0.1f, 1f, 1),
                p("焦點吸力", "主色那一團跟著玻璃走的程度", 0f, 1f, 0.05f, 0.35f, 2));
        def(Backdrop.BOKEH,
                p("光斑數量", null, 0.2f, 1.6f, 0.1f, 1f, 1),
                p("光斑大小", null, 0.5f, 1.5f, 0.1f, 1f, 1),
                p("亮度", null, 0.4f, 1.6f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 2.5f, 0.1f, 1f, 1));
        def(Backdrop.SPIRAL,
                p("圈數", "畫面高度裡有幾圈", 3f, 10f, 0.2f, 5.6f, 1),
                p("條紋粗細", "條紋佔一圈的比例的一半", 0.08f, 0.42f, 0.01f, 0.25f, 2),
                p("條紋亮度", null, 0.2f, 0.7f, 0.02f, 0.5f, 2),
                p("條紋色相差", "條紋和底色差幾度色相", -90f, 90f, 5f, 15f, 0));
        def(Backdrop.WAVES,
                p("浪高", null, 0.3f, 2.5f, 0.1f, 1f, 1),
                p("浪的密度", null, 0.5f, 2.5f, 0.1f, 1f, 1),
                p("焦點凹陷", "浪頂在玻璃的位置被壓下去多深", 0f, 2f, 0.1f, 1.1f, 1),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.TRIANGLES,
                p("三角密度", "橫向幾格", 8f, 16f, 1f, 12f, 0),
                p("隆起高度", "玻璃底下被頂起來多高", 0f, 80f, 4f, 40f, 0),
                p("起伏", "各個頂點自己上下浮動的幅度", 0f, 4f, 0.2f, 1f, 1),
                p("明暗對比", null, 0.3f, 2f, 0.1f, 1f, 1));
        def(Backdrop.DOTS,
                p("間距", null, 8.5f, 20f, 0.5f, 12f, 1),
                p("圓點大小", null, 0.4f, 1.25f, 0.05f, 1f, 2),
                p("波紋強度", "掃過的波讓圓點變大多少", 0f, 0.6f, 0.05f, 0.4f, 2),
                p("亮區範圍", null, 0.5f, 2f, 0.1f, 1f, 1));
        def(Backdrop.TRAILS,
                p("光軌數量", null, 4f, 24f, 1f, 14f, 0),
                p("粗細", null, 0.5f, 2f, 0.1f, 1f, 1),
                p("光暈強度", null, 0f, 0.3f, 0.02f, 0.16f, 2),
                p("焦點吸力", null, 0f, 2f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.CONTOUR,
                p("等高線間距", null, 0.08f, 0.3f, 0.01f, 0.12f, 2),
                p("線條粗細", null, 0.5f, 3f, 0.1f, 1f, 1),
                p("山峰高度", "玻璃底下那座山", 0.4f, 2f, 0.05f, 1.25f, 2),
                p("山峰範圍", null, 0.08f, 0.26f, 0.01f, 0.17f, 2));
        def(Backdrop.BEAMS,
                p("光束數量", null, 20f, 90f, 2f, 56f, 0),
                p("光束寬度", null, 0.5f, 2.5f, 0.1f, 1f, 1),
                p("亮度", null, 0.4f, 1.6f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 2f, 0.1f, 1f, 1),
                p("飄移幅度", null, 0f, 4f, 0.2f, 1f, 1));
        def(Backdrop.SOLID,
                p("亮度", null, 0.3f, 2.5f, 0.1f, 1f, 1),
                p("焦點光暈", null, 0f, 0.4f, 0.02f, 0.14f, 2),
                p("暗角", null, 0f, 0.6f, 0.02f, 0.28f, 2),
                p("色彩跨度", null, 0f, 5f, 0.25f, 1f, 2));
        def(Backdrop.GALAXY,
                p("星星數量", null, 0.3f, 1.5f, 0.1f, 1f, 1),
                p("星星大小", null, 0.6f, 1.8f, 0.1f, 1f, 1),
                p("星雲亮度", null, 0f, 1.8f, 0.1f, 1f, 1),
                p("星座連線", "連線的亮度；0＝不連", 0f, 0.5f, 0.02f, 0.2f, 2),
                p("流星間隔", "秒", 4f, 60f, 2f, 12f, 0));
        def(Backdrop.DEEPSEA,
                p("光束強度", null, 0f, 2f, 0.1f, 1f, 1),
                p("光束寬度", null, 0.5f, 2f, 0.1f, 1f, 1),
                p("微粒數量", null, 0f, 100f, 2f, 46f, 0),
                p("水面柔光", null, 0f, 0.25f, 0.01f, 0.09f, 2),
                p("陰影深度", "緩慢飄過的陰影有多暗", 0f, 0.5f, 0.02f, 0.18f, 2));
        def(Backdrop.AURORA,
                p("亮度", null, 0.4f, 2f, 0.1f, 1f, 1),
                p("起伏", null, 0f, 2f, 0.1f, 1f, 1),
                p("光帶厚度", null, 0.5f, 1.7f, 0.1f, 1f, 1),
                p("光幕高度", null, 0.4f, 2.5f, 0.1f, 1f, 1),
                p("色相差", "光帶兩種顏色差幾度色相", 0f, 150f, 5f, 55f, 0));
        def(Backdrop.CURTAIN,
                p("亮度", null, 0.4f, 1.8f, 0.1f, 1f, 1),
                p("簾腳起伏", null, 0f, 2f, 0.1f, 1f, 1),
                p("光幕高度", null, 0.5f, 2.5f, 0.1f, 1f, 1),
                p("細絲對比", null, 0f, 2.5f, 0.1f, 1f, 1),
                p("細絲密度", null, 20f, 80f, 5f, 60f, 0));
        def(Backdrop.BLINDS,
                p("葉片密度", null, 4f, 12f, 1f, 7f, 0),
                p("傾斜", "弧度；0＝直立", -1.2f, 1.2f, 0.02f, 0.62f, 2),
                p("光照範圍", null, 0.5f, 2.5f, 0.1f, 1f, 1),
                p("亮度", null, 0.4f, 2f, 0.1f, 1f, 1));
        def(Backdrop.SIMPLEX,
                p("圖案密度", null, 0.3f, 1.5f, 0.05f, 0.75f, 2),
                p("色階密度", null, 2f, 6.5f, 0.5f, 5f, 1),
                p("細節", "第二層細雜訊的比重", 0f, 0.8f, 0.05f, 0.5f, 2),
                p("色彩跨度", null, 0f, 2f, 0.1f, 1f, 1),
                p("邊緣柔和", "色塊交界暈開多寬", 1f, 5f, 0.5f, 1f, 1));
        def(Backdrop.WARP,
                p("扭曲", null, 0f, 0.6f, 0.05f, 0.25f, 2),
                p("漩渦", null, 0f, 1.5f, 0.05f, 0.8f, 2),
                p("色帶邊緣柔和", null, 0.1f, 1f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 4f, 0.25f, 1f, 2));
        def(Backdrop.TRUCHET,
                p("格子列數", "畫面高度分成幾格", 4f, 9f, 1f, 7f, 0),
                p("緞帶寬度", null, 0.5f, 1.3f, 0.05f, 1f, 2),
                p("緞帶亮度", null, 0.25f, 0.7f, 0.01f, 0.48f, 2),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.SAUCE,
                p("捲度", "中心捲進去幾圈", 0f, 0.9f, 0.05f, 0.45f, 2),
                p("漩渦範圍", null, 0.15f, 0.6f, 0.05f, 0.3f, 2),
                p("瓣數", null, 6f, 15f, 3f, 9f, 0),
                p("瓣的不均勻", "各瓣寬窄相差多少", 0f, 2.5f, 0.1f, 1.5f, 1),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1),
                p("自然扭曲", "交界線不規則地起伏、慢慢流動", 0f, 1f, 0.05f, 0.4f, 2),
                p("扭曲細碎度", "起伏的波紋有多密", 0.3f, 2f, 0.1f, 1f, 1));
        def(Backdrop.WATERCOLOR,
                p("顏料大小", null, 0.5f, 1.6f, 0.1f, 1f, 1),
                p("滴落間隔", "秒", 3f, 20f, 1f, 7f, 0),
                p("濃度", null, 0.4f, 1.5f, 0.1f, 1f, 1),
                p("邊緣水痕", null, 0f, 1f, 0.05f, 0.55f, 2),
                p("顏料色差", "自己滴下的顏料的色相範圍（度，以主色為中心）", 0f, 180f, 10f, 70f, 0));
        def(Backdrop.ETHER,
                p("顏料消散", "越大消失得越快", 0.03f, 0.5f, 0.01f, 0.12f, 2),
                p("自動攪動", "沒有移動玻璃時自己流動的力道", 0f, 2f, 0.1f, 1f, 1),
                p("筆刷大小", null, 0.5f, 2f, 0.1f, 1f, 1),
                p("亮度", null, 0.5f, 2.5f, 0.1f, 1.3f, 1),
                p("色彩跨度", null, 0f, 2f, 0.1f, 1f, 1));
        def(Backdrop.NEURO,
                p("亮度", null, 0f, 1f, 0.05f, 0.3f, 2),
                p("對比", "越大網線越細、越銳利", 0f, 1f, 0.05f, 0.3f, 2),
                p("紋路大小", null, 0.5f, 2f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1),
                p("焦點透鏡", "焦點把附近的紋路撐開、照亮的力道", 0f, 1.5f, 0.1f, 1f, 1));
        def(Backdrop.ORBIT,
                p("格子列數", "畫面高度分成幾格", 4f, 12f, 1f, 7f, 0),
                p("圓點大小", null, 0.3f, 1.2f, 0.05f, 0.75f, 2),
                p("大小差異", null, 0f, 1f, 0.05f, 0.5f, 2),
                p("軌道", "圓點繞著格子中心移動多遠", 0f, 1.5f, 0.05f, 0.7f, 2),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.VORONOI,
                p("細胞列數", "畫面高度分成幾格", 3f, 9f, 1f, 5f, 0),
                p("晃動", "種子離開格子中心多遠", 0f, 0.5f, 0.05f, 0.4f, 2),
                p("間隙", null, 0f, 0.12f, 0.01f, 0.03f, 2),
                p("內光", "細胞邊緣比中心亮多少", 0f, 1f, 0.05f, 0.5f, 2),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.METABALLS,
                p("球數", null, 1f, 12f, 1f, 7f, 0),
                p("大小", null, 0.4f, 1.8f, 0.1f, 1f, 1),
                p("焦點球", "跟著焦點走的那顆球的大小（0 = 沒有）", 0f, 1.5f, 0.1f, 1f, 1),
                p("色彩跨度", null, 0f, 3f, 0.1f, 1f, 1));
        def(Backdrop.YUSHAN, p("星軌亮度", null, 0f, 2f, 0.1f, 1f, 1), p("星軌長度", null, 0.3f, 2f, 0.1f, 1f, 1), p("山嵐濃度", null, 0f, 1.5f, 0.1f, 1f, 1), p("視差強度", null, 0f, 1.5f, 0.1f, 1f, 1));
    }

    /** 全部樣式的預設值。 */
    static float[][] defaults() {
        float[][] v = new float[Backdrop.COUNT][];
        for (int s = 0; s < Backdrop.COUNT; s++) {
            v[s] = new float[PARS[s].length];
            for (int i = 0; i < v[s].length; i++) v[s][i] = PARS[s][i].def;
        }
        return v;
    }

    private BgParams() {
    }
}
