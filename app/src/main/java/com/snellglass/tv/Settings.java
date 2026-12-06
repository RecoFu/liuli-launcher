package com.snellglass.tv;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 所有可調項目的定義、目前數值與預設組合。長度單位是「720p 參考像素」。 */
final class Settings {
    static final int MODE = 0, PRESET = 1, TONE = 2, TINT = 3, TINT_AMT = 4, PROFILE = 5, PRESS = 6, CORNERS = 7,
            IOR = 8, DEPTH = 9, BEZEL = 10, DISPERSION = 11, FROST = 12, BLUR = 13, WASH = 14, SATURATION = 15,
            SHINE = 16, LIGHT = 17, RADIUS = 18, R_TL = 19, R_TR = 20, R_BR = 21, R_BL = 22, MERGE = 23,
            WIDTH = 24, HEIGHT = 25, SPEED = 26, WALL_SPEED = 27, LABEL = 28, QUALITY = 29,
            MOTION = 30, POS_X = 31, POS_Y = 32, BG = 33, HUE = 34, COUNT = 35;
    static final int RESET = 100;

    static final int[] TINT_COLORS = {0x00000000, 0xFF0A84FF, 0xFFFF3B30, 0xFF34C759, 0xFFAF52DE};

    static final class Item {
        final int id;
        final String label;
        final String hint;
        String[] options;       // 非 null = 選項型
        float min, max, step;   // 滑桿型
        int decimals;
        boolean swatches;       // 以色塊顯示
        boolean action;         // 按 OK 觸發

        Item(int id, String label, String hint) {
            this.id = id;
            this.label = label;
            this.hint = hint;
        }
    }

    final List<Item> items = new ArrayList<>();
    final float[] v = defaults();

    Settings() {
        choice(MODE, "模式", null, "單片玻璃", "兩片融合");
        choice(MOTION, "位置", null, "自動彈跳", "固定位置");
        slider(POS_X, "水平位置", "0 最左 → 100 最右", 0f, 100f, 2f, 0);
        slider(POS_Y, "垂直位置", "0 最上 → 100 最下", 0f, 100f, 2f, 0);
        slider(SPEED, "移動速度", "0 = 停住不動", 0f, 400f, 10f, 0);
        choice(BG, "背景", null, "海報牆", "網格漸層", "光斑", "螺旋");
        slider(HUE, "背景色相", "撞到邊界時會再換一個顏色", 0f, 354f, 6f, 0);
        slider(WALL_SPEED, "背景流動", "0 = 靜止", 0f, 4f, 0.25f, 2);
        choice(PRESET, "預設樣式", null, "自訂", "Lens", "Island", "Button", "Panel", "Smoke", "Auto");
        choice(TONE, "色調", null, "亮", "暗", "自動");
        choice(TINT, "染色", null, "無", "藍", "紅", "綠", "紫").swatches = true;
        slider(TINT_AMT, "染色強度", null, 0.1f, 1f, 0.05f, 2);
        choice(PROFILE, "邊緣輪廓", null, "Squircle", "Circle", "Chamfer");
        choice(PRESS, "按壓回饋", "互動：按 OK 或撞到邊界時發光放大", "靜態", "互動");
        choice(CORNERS, "圓角", null, "一致", "四角各自");
        slider(IOR, "折射率 (IOR)", "1 是空氣，玻璃約 1.5", 1f, 2.5f, 0.05f, 2);
        slider(DEPTH, "厚度", "邊緣能折射到多遠的內容", 0f, 160f, 2f, 0);
        slider(BEZEL, "邊緣寬度", "發生折射的圓弧邊寬", 4f, 140f, 2f, 0);
        slider(DISPERSION, "色散", "邊緣紅藍分離的程度", 0f, 0.6f, 0.02f, 2);
        slider(FROST, "霧面", "0 透明 → 1 全霧", 0f, 1f, 0.05f, 2);
        slider(BLUR, "霧面模糊", "霧面的模糊半徑", 0f, 30f, 1f, 0);
        slider(WASH, "染白 / 染暗", "由上往下的薄霧，讓標籤好讀", 0f, 1.5f, 0.05f, 2);
        slider(SATURATION, "飽和度", null, 0f, 2f, 0.05f, 2);
        slider(SHINE, "亮邊強度", "邊緣高光與反光", 0f, 2f, 0.05f, 2);
        slider(LIGHT, "光源角度", "由正上方順時針的角度", -180f, 180f, 3f, 0);
        slider(RADIUS, "圓角半徑", null, 0f, 300f, 2f, 0);
        slider(R_TL, "左上圓角", null, 0f, 300f, 2f, 0);
        slider(R_TR, "右上圓角", null, 0f, 300f, 2f, 0);
        slider(R_BR, "右下圓角", null, 0f, 300f, 2f, 0);
        slider(R_BL, "左下圓角", null, 0f, 300f, 2f, 0);
        slider(MERGE, "融合距離", "兩片靠多近就會黏在一起", 0f, 120f, 2f, 0);
        slider(WIDTH, "寬度", null, 80f, 900f, 10f, 0);
        slider(HEIGHT, "高度", null, 60f, 600f, 10f, 0);
        choice(LABEL, "玻璃上的字", null, "顯示", "隱藏");
        choice(QUALITY, "渲染解析度", "電視跑不順時調低", "100%", "75%", "50%");
        Item reset = new Item(RESET, "全部重設", null);
        reset.action = true;
        items.add(reset);
    }

    /** 開啟時與「全部重設」的數值：2026-12-06 在電視上調好的那一組（小顆全霧的膠囊）。 */
    static float[] defaults() {
        float[] d = base();
        d[PROFILE] = 1f;
        d[PRESS] = 1f;
        d[IOR] = 1.55f;
        d[DEPTH] = 48f;
        d[BEZEL] = 140f;
        d[DISPERSION] = 0.16f;
        d[FROST] = 1f;
        d[BLUR] = 3f;
        d[WASH] = 0.35f;
        d[SATURATION] = 1.8f;
        d[SHINE] = 0.1f;
        d[LIGHT] = -51f;
        d[RADIUS] = d[R_TL] = d[R_TR] = d[R_BR] = d[R_BL] = 150f;
        d[WIDTH] = 200f;
        d[HEIGHT] = 60f;
        return d;
    }

    /** 預設樣式（Lens、Island……）的底：snell-glass 原本的預設值，各樣式只改其中幾項。 */
    static float[] base() {
        float[] d = new float[COUNT];
        d[TINT_AMT] = 0.5f;
        d[IOR] = 1.5f;
        d[DEPTH] = 60f;
        d[BEZEL] = 44f;
        d[DISPERSION] = 0.14f;
        d[BLUR] = 9f;
        d[WASH] = 0.2f;
        d[SATURATION] = 1.1f;
        d[SHINE] = 1f;
        d[LIGHT] = -33f;
        d[RADIUS] = d[R_TL] = d[R_TR] = d[R_BR] = d[R_BL] = 56f;
        d[MERGE] = 40f;
        d[WIDTH] = 480f;
        d[HEIGHT] = 290f;
        d[SPEED] = 120f;
        d[POS_X] = 40f;
        d[POS_Y] = 50f;
        d[WALL_SPEED] = 1f;
        d[HUE] = 228f;
        d[LABEL] = 1f;
        return d;
    }

    private Item choice(int id, String label, String hint, String... options) {
        Item it = new Item(id, label, hint);
        it.options = options;
        items.add(it);
        return it;
    }

    private void slider(int id, String label, String hint, float min, float max, float step, int decimals) {
        Item it = new Item(id, label, hint);
        it.min = min;
        it.max = max;
        it.step = step;
        it.decimals = decimals;
        items.add(it);
    }

    boolean visible(Item it) {
        switch (it.id) {
            case TINT_AMT:
                return v[TINT] > 0.5f;
            case RADIUS:
                return v[CORNERS] < 0.5f;
            case R_TL:
            case R_TR:
            case R_BR:
            case R_BL:
                return v[CORNERS] > 0.5f;
            case MERGE:
                return v[MODE] > 0.5f;
            case POS_X:
            case POS_Y:
                return v[MOTION] > 0.5f;
            case SPEED:   // 固定位置時，只有兩片模式的第二片還在動
                return v[MOTION] < 0.5f || v[MODE] > 0.5f;
            case HUE:
                return v[BG] > 0.5f;
            case BLUR:
                return v[FROST] > 0.001f;
            default:
                return true;
        }
    }

    List<Item> visibleItems() {
        List<Item> out = new ArrayList<>();
        for (Item it : items) if (visible(it)) out.add(it);
        return out;
    }

    /** 左右鍵：dir = -1 / +1。回傳數值是否有變。 */
    boolean adjust(Item it, int dir, int repeat) {
        if (it.action) return false;
        float old = v[it.id];
        if (it.options != null) {
            int n = it.options.length;
            int i = Math.round(old) + dir;
            if (repeat > 0) i = Math.max(0, Math.min(n - 1, i));   // 長按不繞圈
            else i = (i % n + n) % n;
            v[it.id] = i;
        } else {
            int mult = repeat > 20 ? 4 : repeat > 6 ? 2 : 1;
            float nv = old + dir * it.step * mult;
            nv = Math.round(nv / it.step) * it.step;
            v[it.id] = Math.max(it.min, Math.min(it.max, nv));
        }
        if (v[it.id] == old) return false;
        if (it.id == PRESET) {
            applyPreset(Math.round(v[PRESET]));
        } else if (it.id == CORNERS && v[CORNERS] > 0.5f) {
            v[R_TL] = v[R_TR] = v[R_BR] = v[R_BL] = v[RADIUS];
        } else if (isLook(it.id)) {
            v[PRESET] = 0;
        }
        return true;
    }

    private static boolean isLook(int id) {
        return id != MODE && id != SPEED && id != WALL_SPEED && id != LABEL && id != QUALITY && id != MERGE
                && id != MOTION && id != POS_X && id != POS_Y && id != BG && id != HUE;
    }

    /** 預設樣式：數值取自 snell-glass 的 PRESETS，尺寸則依樣式名稱配的。 */
    private void applyPreset(int preset) {
        if (preset == 0) return;
        float[] d = base();
        for (int i = 0; i < COUNT; i++) if (isLook(i)) v[i] = d[i];
        v[PRESET] = preset;
        switch (preset) {
            case 1: // Lens
                v[WASH] = 0.05f; v[DEPTH] = 90f; v[BEZEL] = 110f; v[DISPERSION] = 0.24f;
                v[WIDTH] = 300f; v[HEIGHT] = 300f; setRadius(150f);
                break;
            case 2: // Island (nav)
                v[WASH] = 0.85f; v[DEPTH] = 44f; v[BEZEL] = 30f;
                v[WIDTH] = 460f; v[HEIGHT] = 100f; setRadius(50f);
                break;
            case 3: // Button
                v[WASH] = 0.6f; v[DEPTH] = 36f; v[BEZEL] = 24f; v[PRESS] = 1f;
                v[WIDTH] = 280f; v[HEIGHT] = 90f; setRadius(45f);
                break;
            case 4: // Panel
                v[FROST] = 0.85f; v[BLUR] = 12f; v[WASH] = 0.4f;
                v[WIDTH] = 480f; v[HEIGHT] = 320f; setRadius(36f);
                break;
            case 5: // Smoke (card)
                v[TONE] = 1f; v[WASH] = 0.95f; setRadius(32f);
                break;
            case 6: // Auto
                v[TONE] = 2f; v[WASH] = 0.6f;
                break;
        }
    }

    private void setRadius(float r) {
        v[RADIUS] = v[R_TL] = v[R_TR] = v[R_BR] = v[R_BL] = r;
    }

    void reset() {
        System.arraycopy(defaults(), 0, v, 0, COUNT);
    }

    String valueText(Item it) {
        if (it.options != null) return it.options[Math.max(0, Math.min(it.options.length - 1, Math.round(v[it.id])))];
        if (it.decimals == 0) return String.valueOf(Math.round(v[it.id]));
        return String.format(java.util.Locale.US, "%." + it.decimals + "f", v[it.id]);
    }

    void load(SharedPreferences sp) {
        for (Item it : items) {
            if (it.action || !sp.contains("v" + it.id)) continue;
            float x = sp.getFloat("v" + it.id, v[it.id]);
            if (it.options != null) x = Math.max(0, Math.min(it.options.length - 1, Math.round(x)));
            else x = Math.max(it.min, Math.min(it.max, x));
            v[it.id] = x;
        }
    }

    void save(SharedPreferences sp) {
        SharedPreferences.Editor e = sp.edit();
        for (int i = 0; i < COUNT; i++) e.putFloat("v" + i, v[i]);
        e.apply();
    }
}
