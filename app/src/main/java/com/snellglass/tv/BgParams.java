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
        // 每個樣式的參數寫在這裡，編號就是順序。例：
        // def(Backdrop.BOKEH, p("光斑數量", null, 0.3f, 2f, 0.1f, 1f, 1), p("光斑大小", null, 0.5f, 2f, 0.1f, 1f, 1));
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
