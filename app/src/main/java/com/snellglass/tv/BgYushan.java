package com.snellglass.tv;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.util.Calendar;

/**
 * 玉山星軌：七層向量山稜（遠山、東峰、主峰、右側稜、近稜、近稜下方的稜、最前面的稜），顏色跟著一天的時間走，
 * 山與山之間有慢慢流動的山嵐，深夜星星繞著山後面的南天極拉成星軌。外觀參照琉璃 Launcher 的「山稜」重新寫成。
 *
 * 做法（片段著色器只內插顏色）：
 * - 山：離線把向量圖轉成三角網格（tools/yushan/YushanConvert.java → resources/com/snellglass/tv/yushan.bin）。
 *   每個頂點只存位置、所屬色塊的「受光、遠近」類別、反鋸齒邊往外的方向；色塊照原圖的疊放順序由後往前畫。
 *   每一格只把整層平移（視差）、類別換成當下時段的顏色；兩者都沒變時直接沿用上一格算好的頂點。
 * - 天空：一張疏的頂點色格子（漸層＋日月光暈都在頂點算），每一欄只畫到「一定被山蓋住」的地方為止。
 * - 星軌：同心圓弧拆成短線段（兩側各一個像素的反鋸齒邊），整組繞天極轉；只算看得到的那幾段。
 * - 山嵐：每道霧是一張跟著霧一起流動的頂點透明度格子，夾在山的各層之間畫，被前面的山擋住的格子不畫。
 */
final class BgYushan {
    private static final String RES = "/com/snellglass/tv/yushan.bin";
    private static final float LW = Backdrop.LW, LH = Backdrop.LH;
    private static final float DIM = 0.92f;                       // 整體壓暗一點，背景不搶前景
    private static final float POLE_X = LW * 0.56f, POLE_Y = LH * 1.02f;   // 南天極（在山後面）
    private static final float TRAIL_SPEED = (float) (0.6 * Math.PI / 180.0);   // 星軌每秒轉的弧度（真實是每小時 15°，加快到看得出在流動）

    private final Backdrop b;

    // ---- 山的網格（讀進來之後不變）
    private boolean loaded, failed;
    private int nl, nv;
    private float parMax = 1f;
    private final float[] clsL = new float[10], clsD = new float[10];
    private int covN;
    private float covStep;
    private float[][] cov;                     // cov[i]＝第 i 層以後的山一定蓋住的 y（邏輯座標，每 covStep 一個取樣）
    private float[] layK, layTop;
    private int[] layV0, layVn, layI0, layIn;
    private float[] mLx, mLy, mNx, mNy;        // 邏輯座標、外擴方向
    private byte[] mCls, mFlag;
    private short[] mIdx;                      // 已加上各層起點的頂點編號

    // ---- 依螢幕大小算一次的
    private float sizedK = -1f;
    private float[] mPx, mPy, mVig;            // 沒有視差時的像素座標、暗角係數
    private float[] cache;                     // 上一格的山（完整的頂點資料）
    private float[] appliedOx, appliedOy;
    private final float[] appliedCol = new float[31];
    private final float[] clsCol = new float[30];

    // ---- 時段
    private float palMin = -1f, sunElev, sunTst;
    private boolean sunPm;
    private int dayOfYear = 1;
    private long dayChecked;
    private final float[] pal = new float[PW];
    private final float[] skyTop = new float[3], skyMid = new float[3], skyHor = new float[3], body = new float[3], haze = new float[3],
            light = new float[3], glow = new float[3], fogNear = new float[3], fogFar = new float[3], tmp = new float[3];
    private float nightK, starsK, glowA, vigA, invVigR;

    // ---- 星軌、星星、霧
    private int arcN;
    private float[] arcR, arcPhi, arcLen, arcBright, arcW, arcC0, arcS0, arcStepC, arcStepS, arcCol;
    private int[] arcSeg;
    private float arcLenScale = -1f, arcK = -1f;
    private static final int STARS = 60;
    private final float[] starX = new float[STARS], starY = new float[STARS];
    private static final int FC = 64, FR = 9;
    private final float[][] fogProf = new float[3][FC * FR];

    BgYushan(Backdrop b) {
        this.b = b;
        buildArcs();
        buildFog();
    }

    // ------------------------------------------------------------------ 時段色票
    // 每列：天空頂、天空中段、地平線、山的陰影、最遠的山嵐、受光面、雲霧的受光色、日月光暈（各 3 個，0～255），受光強度、光暈強度、星星
    private static final int PW = 27;
    private static final float[][] PALS = {
            /* 0 深夜     */ {8, 18, 42, 18, 40, 74, 54, 64, 86, 8, 14, 28, 46, 66, 104, 132, 152, 192, 124, 140, 176, 255, 186, 136, .45f, .16f, 1f},
            /* 1 黎明藍調 */ {14, 24, 58, 42, 60, 110, 128, 112, 150, 10, 16, 36, 64, 82, 130, 150, 145, 190, 140, 135, 180, 210, 150, 170, .32f, .22f, .45f},
            /* 2 朝霞     */ {38, 64, 132, 160, 132, 168, 255, 172, 122, 20, 20, 46, 124, 120, 166, 255, 168, 132, 255, 188, 162, 255, 150, 92, .85f, .48f, .04f},
            /* 3 日照金山 */ {52, 102, 192, 165, 172, 212, 255, 214, 168, 14, 24, 54, 142, 162, 212, 255, 192, 128, 255, 228, 202, 255, 200, 140, 1f, .36f, 0f},
            /* 4 晨光     */ {60, 126, 222, 150, 190, 240, 240, 236, 226, 11, 28, 56, 140, 186, 236, 242, 208, 172, 255, 250, 244, 255, 232, 192, .85f, .24f, 0f},
            /* 5 上午     */ {62, 136, 232, 140, 195, 245, 226, 240, 250, 10, 30, 60, 145, 192, 242, 226, 212, 196, 255, 255, 255, 255, 246, 226, .72f, .16f, 0f},
            /* 6 正午     */ {44, 114, 236, 118, 180, 246, 205, 230, 250, 11, 33, 66, 150, 198, 248, 236, 232, 224, 255, 255, 255, 255, 255, 240, .6f, .1f, 0f},
            /* 7 午後     */ {88, 160, 242, 170, 214, 246, 237, 247, 249, 10, 29, 58, 147, 197, 248, 216, 190, 170, 255, 252, 246, 255, 240, 210, .8f, .18f, 0f},
            /* 8 黃金時刻 */ {70, 120, 206, 192, 190, 214, 255, 218, 168, 16, 24, 50, 160, 170, 214, 255, 190, 128, 255, 230, 196, 255, 200, 130, .95f, .36f, 0f},
            /* 9 夕照     */ {56, 80, 156, 212, 150, 140, 255, 164, 94, 24, 20, 44, 170, 140, 170, 255, 150, 94, 255, 176, 126, 255, 140, 70, 1f, .5f, 0f},
            /* 10 晚霞    */ {34, 44, 104, 150, 100, 142, 250, 128, 100, 18, 16, 38, 120, 100, 146, 236, 130, 120, 255, 150, 130, 255, 110, 80, .55f, .45f, .05f},
            /* 11 暮色藍調*/ {16, 26, 66, 46, 58, 112, 150, 100, 130, 10, 15, 34, 58, 72, 120, 150, 126, 172, 140, 120, 166, 200, 120, 140, .3f, .2f, .4f},
    };
    /** 太陽仰角（度）對應的色票：上午、下午各一條（同樣的仰角，早上偏冷偏粉、傍晚偏暖偏橘紫）。 */
    private static final float[] KEY_ELEV = {-18f, -10f, -3f, 4f, 12f, 30f, 55f, 90f};
    private static final int[] KEY_AM = {0, 1, 2, 3, 4, 5, 6, 6}, KEY_PM = {0, 11, 10, 9, 8, 7, 6, 6};

    /** 玉山（北緯 23.47°、東經 120.96°、UTC+8）的太陽位置：仰角、真太陽時。季節不同時日出日落自動跟著變。 */
    private void sun(float minutes) {
        long now = System.currentTimeMillis();
        if (dayChecked == 0 || now - dayChecked > 600000L) {
            dayChecked = now;
            dayOfYear = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        }
        double lat = Math.toRadians(23.47), g = Backdrop.TAU / 365.0 * (dayOfYear - 1 + (minutes / 60.0 - 12.0) / 24.0);
        double eqt = 229.18 * (0.000075 + 0.001868 * Math.cos(g) - 0.032077 * Math.sin(g) - 0.014615 * Math.cos(2 * g) - 0.040849 * Math.sin(2 * g));
        double decl = 0.006918 - 0.399912 * Math.cos(g) + 0.070257 * Math.sin(g) - 0.006758 * Math.cos(2 * g) + 0.000907 * Math.sin(2 * g)
                - 0.002697 * Math.cos(3 * g) + 0.00148 * Math.sin(3 * g);
        double tst = minutes + eqt + 4.0 * 120.96 - 60.0 * 8.0;
        double ha = Math.toRadians(tst / 4.0 - 180.0);
        double cz = Math.sin(lat) * Math.sin(decl) + Math.cos(lat) * Math.cos(decl) * Math.cos(ha);
        sunElev = (float) (90.0 - Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, cz)))));
        sunTst = (float) tst;
        sunPm = tst > 720.0;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    /** 這一格的顏色：時段色票（相鄰兩個之間平順內插）＋山的暗面帶一點主色。 */
    private void colors() {
        float m = b.clockMin;
        if (Math.abs(m - palMin) > 0.02f) {
            palMin = m;
            sun(m);
            int[] keys = sunPm ? KEY_PM : KEY_AM;
            int k = 0;
            while (k < KEY_ELEV.length - 2 && sunElev > KEY_ELEV[k + 1]) k++;
            float f = clamp01((sunElev - KEY_ELEV[k]) / (KEY_ELEV[k + 1] - KEY_ELEV[k])), s = f * f * (3f - 2f * f);
            float[] p0 = PALS[keys[k]], p1 = PALS[keys[k + 1]];
            for (int i = 0; i < PW; i++) pal[i] = (p0[i] + (p1[i] - p0[i]) * s) * (i < 24 ? 1f / 255f : 1f);
        }
        float litK = pal[24];
        starsK = pal[26];
        nightK = clamp01((starsK - 0.5f) / 0.5f);
        glowA = pal[25] * (1f + 0.35f * b.pulse);     // 焦點換位置時光暈輕輕亮一下
        for (int c = 0; c < 3; c++) {
            skyTop[c] = pal[c] * DIM;
            skyMid[c] = pal[3 + c] * DIM;
            skyHor[c] = pal[6 + c] * DIM;
            body[c] = pal[9 + c] * DIM;
            haze[c] = pal[12 + c] * DIM;
            glow[c] = pal[21 + c] * DIM;
        }
        // 山的暗面帶一點主色（換主色時跟著慢慢轉）：同亮度的主色混進來，亮面、天空不動
        Backdrop.hsl(b.hue, Math.min(b.sat * 1.15f, 0.7f), 0.45f, tmp);
        float la = Math.max(0.01f, 0.3f * tmp[0] + 0.59f * tmp[1] + 0.11f * tmp[2]), lb = 0.3f * body[0] + 0.59f * body[1] + 0.11f * body[2];
        float tk = (0.2f + 0.08f * nightK) * Math.max(0.4f, Math.min(1.2f, b.sat / 0.5f));
        for (int c = 0; c < 3; c++) body[c] += (clamp01(tmp[c] * lb / la) - body[c]) * tk;
        for (int c = 0; c < 3; c++) {
            float mid = body[c] + (haze[c] - body[c]) * 0.55f, cl = pal[18 + c] * DIM;
            light[c] = (pal[15 + c] * DIM - mid) * litK;
            // 霧的顏色：山嵐色帶一點雲的受光色（白天偏亮、傍晚帶暖、夜裡沉成深藍）；越遠越接近山嵐
            fogNear[c] = haze[c] + (cl - haze[c]) * 0.5f;
            fogFar[c] = haze[c] + (cl - haze[c]) * 0.3f;
        }
        vigA = 0.16f + 0.1f * nightK;
        // 每一種色塊類別的顏色：陰影色 ＋（山嵐色 － 陰影色）× 遠近 ＋ 光 × 受光
        for (int i = 0; i < 10; i++) {
            for (int c = 0; c < 3; c++) clsCol[i * 3 + c] = clamp01(body[c] + (haze[c] - body[c]) * clsD[i] + light[c] * clsL[i]);
        }
    }

    /** 暗角留下的亮度（和 Backdrop.keep 同一個形狀，強度用這個樣式自己的）。 */
    private float vig(float x, float y) {
        float dx = x - b.W * 0.5f, dy = y - b.H * 0.48f;
        float t = ((float) Math.sqrt(dx * dx + dy * dy) * invVigR - 0.22f) / 0.78f;
        return t <= 0f ? 1f : 1f - vigA * (t > 1f ? 1f : t);
    }

    private float param(int i, float def) {
        float[] p = b.pv[Backdrop.YUSHAN];
        return p != null && p.length > i ? p[i] : def;
    }

    // ------------------------------------------------------------------ 讀網格
    private void load() {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(BgYushan.class.getResourceAsStream(RES), 1 << 16))) {
            if (in.readInt() != 0x59534831) throw new IllegalStateException();
            nl = in.readInt();
            parMax = in.readFloat();
            for (int i = 0; i < 10; i++) {
                clsL[i] = in.readFloat();
                clsD[i] = in.readFloat();
            }
            covN = in.readInt();
            covStep = in.readFloat();
            cov = new float[nl][covN];
            for (int i = 0; i < nl; i++) for (int s = 0; s < covN; s++) cov[i][s] = in.readFloat();
            layK = new float[nl];
            layTop = new float[nl];
            layV0 = new int[nl];
            layVn = new int[nl];
            layI0 = new int[nl];
            layIn = new int[nl];
            float[][] lx = new float[nl][], ly = new float[nl][], nx = new float[nl][], ny = new float[nl][];
            byte[][] cl = new byte[nl][], fl = new byte[nl][];
            short[][] ix = new short[nl][];
            int tv = 0, ti = 0;
            for (int l = 0; l < nl; l++) {
                layK[l] = in.readFloat();
                layTop[l] = in.readFloat();
                int n = in.readInt(), ni = in.readInt();
                layV0[l] = tv;
                layVn[l] = n;
                layI0[l] = ti;
                layIn[l] = ni;
                lx[l] = new float[n];
                ly[l] = new float[n];
                nx[l] = new float[n];
                ny[l] = new float[n];
                cl[l] = new byte[n];
                fl[l] = new byte[n];
                for (int i = 0; i < n; i++) {
                    lx[l][i] = in.readShort() / 32f;
                    ly[l][i] = in.readShort() / 32f;
                    nx[l][i] = in.readByte() / 48f;
                    ny[l][i] = in.readByte() / 48f;
                    cl[l][i] = in.readByte();
                    fl[l][i] = in.readByte();
                }
                ix[l] = new short[ni];
                for (int i = 0; i < ni; i++) ix[l][i] = (short) (in.readUnsignedShort() + tv);
                tv += n;
                ti += ni;
            }
            if (tv > 50000 || ti > 150000) throw new IllegalStateException();
            nv = tv;
            mLx = new float[tv];
            mLy = new float[tv];
            mNx = new float[tv];
            mNy = new float[tv];
            mCls = new byte[tv];
            mFlag = new byte[tv];
            mIdx = new short[ti];
            for (int l = 0; l < nl; l++) {
                System.arraycopy(lx[l], 0, mLx, layV0[l], layVn[l]);
                System.arraycopy(ly[l], 0, mLy, layV0[l], layVn[l]);
                System.arraycopy(nx[l], 0, mNx, layV0[l], layVn[l]);
                System.arraycopy(ny[l], 0, mNy, layV0[l], layVn[l]);
                System.arraycopy(cl[l], 0, mCls, layV0[l], layVn[l]);
                System.arraycopy(fl[l], 0, mFlag, layV0[l], layVn[l]);
                System.arraycopy(ix[l], 0, mIdx, layI0[l], layIn[l]);
            }
            mPx = new float[tv];
            mPy = new float[tv];
            mVig = new float[tv];
            cache = new float[tv * Backdrop.VSZ];
            appliedOx = new float[nl];
            appliedOy = new float[nl];
            loaded = true;
        } catch (Exception e) {
            failed = true;      // 沒有網格：只畫天空、星軌
        }
    }

    /** 螢幕大小變了：頂點的像素座標（反鋸齒邊往外一個像素）、暗角係數重算。 */
    private void resized() {
        sizedK = b.k;
        if (!loaded) return;
        float k = b.k, inv = 1f / (LW * 0.75f * k);
        for (int i = 0; i < nv; i++) {
            float w = mFlag[i] == 2 ? 1f : mFlag[i] == 1 ? 1.5f : 0f;
            float x = mLx[i] * k + mNx[i] * w, y = mLy[i] * k + mNy[i] * w;
            mPx[i] = x;
            mPy[i] = y;
            float dx = x - b.W * 0.5f, dy = y - b.H * 0.48f;
            mVig[i] = Math.max(0f, Math.min(1f, ((float) Math.sqrt(dx * dx + dy * dy) * inv - 0.22f) / 0.78f));
        }
        for (int l = 0; l < nl; l++) appliedOx[l] = Float.NaN;
        appliedCol[30] = -1f;
    }

    // ------------------------------------------------------------------ 每一格
    void build() {
        if (!loaded && !failed) load();
        final Backdrop b = this.b;
        if (b.k != sizedK) resized();
        colors();
        invVigR = 1f / (LW * 0.75f * b.k);
        float pk = Math.max(0f, Math.min(parMax, param(3, 1f)));
        float par = -(b.sfx - 0.5f) * pk, parY = -(b.sfy - 0.5f) * pk;   // 慢半拍的焦點：玉山每秒只重畫三十格，視差走得慢才不會一頓一頓

        // 山的頂點放在最前面（編號固定，索引可以整塊複製）；天空、星軌、霧的頂點接在後面
        if (loaded) mountains(par, parY);
        sky();
        stars(par);
        trails(par);
        if (!loaded) return;
        float fogK = param(2, 1f);
        float[] top = layTop;
        fog(top[0] + 4f, 22f, 0.6f, 0.004f, 0, fogFar, 0.77f * fogK, par, 0);
        layer(0);
        fog(top[0] + 18f, 38f, 1.1f, 0.007f, 1, fogFar, 0.8f * fogK, par, 1);
        layer(1);
        layer(2);
        // 每道山谷一道寬霧＋一道窄一點的，彼此上下重疊；被前面的稜線擋住下半＝霧從山谷裡漫出來
        fog(top[3] + 4f, 58f, 1.6f, 0.028f, 0, fogNear, 0.6f * fogK, par, 3);
        fog(top[3] + 16f, 40f, 2.3f, 0.032f, 2, fogNear, 0.42f * fogK, par, 3);
        layer(3);
        fog(top[4] + 6f, 62f, 2.1f, 0.042f, 1, fogNear, 0.58f * fogK, par, 4);
        fog(top[4] + 20f, 42f, 2.9f, 0.048f, 0, fogNear, 0.4f * fogK, par, 4);
        layer(4);
        fog(top[5] + 10f, 66f, 3f, 0.06f, 2, fogNear, 0.56f * fogK, par, 5);
        layer(5);
        fog(top[5] + 22f, 64f, 3.2f, 0.07f, 1, fogNear, 0.46f * fogK, par, 6);
        fog(top[6] + 12f, 62f, 3.6f, 0.078f, 0, fogNear, 0.48f * fogK, par, 6);
        layer(6);
        // 最前面的稜自己前面：貼著它的山頂一道，再一道貼著畫面底部、流得最快
        fog(top[6] + 24f, 62f, 4.4f, 0.09f, 2, fogNear, 0.38f * fogK, par, -1);
        fog(LH - 10f, 70f, 5.2f, 0.1f, 1, fogNear, 0.34f * fogK, par, -1);
    }

    // ------------------------------------------------------------------ 山
    /** 更新快取（位移或顏色變了的才重算），整塊複製進批次的最前面。 */
    private void mountains(float par, float parY) {
        final float[] c = cache, cc = clsCol;
        boolean recolor = Math.abs(vigA - appliedCol[30]) > 0.002f;
        for (int i = 0; i < 30 && !recolor; i++) recolor = Math.abs(cc[i] - appliedCol[i]) > 0.0015f;
        if (recolor) {
            System.arraycopy(cc, 0, appliedCol, 0, 30);
            appliedCol[30] = vigA;
            final float va = vigA;
            for (int i = 0, o = 2; i < nv; i++, o += Backdrop.VSZ) {
                if (mFlag[i] == 2) {
                    c[o] = c[o + 1] = c[o + 2] = c[o + 3] = 0f;       // 反鋸齒邊的外緣：透明
                } else {
                    int q = mCls[i] * 3;
                    float m = 1f - va * mVig[i];
                    c[o] = cc[q] * m;
                    c[o + 1] = cc[q + 1] * m;
                    c[o + 2] = cc[q + 2] * m;
                    c[o + 3] = 1f;
                }
            }
        }
        // 整層一起平移（視差），不變形。位移不到 1/50 像素就不重算
        for (int l = 0; l < nl; l++) {
            float ox = par * b.W * layK[l], oy = parY * b.H * 0.35f * layK[l];
            if (Math.abs(ox - appliedOx[l]) < 0.02f && Math.abs(oy - appliedOy[l]) < 0.02f) continue;   // NaN（還沒算過）不會成立
            appliedOx[l] = ox;
            appliedOy[l] = oy;
            for (int i = layV0[l], e = i + layVn[l], o = i * Backdrop.VSZ; i < e; i++, o += Backdrop.VSZ) {
                c[o] = mPx[i] + ox;
                c[o + 1] = mPy[i] + oy;
            }
        }
        System.arraycopy(c, 0, b.va, 0, nv * Backdrop.VSZ);
        b.vn = nv;
    }

    private void layer(int l) {
        b.mode(Backdrop.BLEND);
        System.arraycopy(mIdx, layI0[l], b.ia, b.in, layIn[l]);
        b.in += layIn[l];
    }

    /** x（像素）這一帶「第 from 層以後的山一定蓋住」的 y（像素）；from < 0 或沒有網格＝沒有東西擋。 */
    private float coverPx(int from, float x0, float x1) {
        if (from < 0 || !loaded) return 1e9f;
        float inv = 1f / (covStep * b.k);
        int a = Math.max(0, (int) Math.floor(x0 * inv)), e = Math.min(covN - 1, (int) Math.ceil(x1 * inv));
        float m = 0f;
        final float[] cv = cov[from];
        for (int i = a; i <= e; i++) if (cv[i] > m) m = cv[i];
        return a > e ? 1e9f : m * b.k;
    }

    // ------------------------------------------------------------------ 天空
    private static final float[] SKY_Y = {0f, 12f, 24f, 36f, 46.98f, 54f, 60f, 65f, 69f, 72.5f, 75.5f, 78.3f, 81f, 84f, 87.5f, 92f, 97f, 103f,
            109.35f, 120f, 135f, 160f, 200f, 270f};
    private static final int SKY_NX = 24;
    private final float[] skyBot = new float[SKY_NX + 1];

    /**
     * 天空：頂 → 中 → 地平線，地平線以下接遠山的山嵐色；再加日、月的光暈（上午在東＝左、下午在西＝右，越低越貼近地平線；
     * 夜裡是地平線一抹遠方城鎮的暖光）。橫列在地平線附近排得密（光暈在那裡變化最快）。
     */
    private void sky() {
        final Backdrop b = this.b;
        b.mode(Backdrop.OPAQUE);
        final float k = b.k;
        boolean day = sunElev > -6f;
        float frac = clamp01((sunTst - 360f) / 720f);
        float gx = day ? LW * (0.06f + 0.88f * frac) : LW * 0.3f;
        float gy = day ? LH * (0.3f - 0.26f * clamp01(sunElev / 50f)) : LH * 0.28f;
        float r1x = LW * (day ? 0.75f : 0.6f), r1y = r1x * (day ? 0.55f : 0.2f);
        float r2x = LW * 0.9f, r2y = r2x * 0.07f, g2y = LH * 0.29f;
        float a1 = glowA, a2 = glowA * 0.8f;
        final int ny = SKY_Y.length;
        int first = b.vn;
        for (int i = 0; i <= SKY_NX; i++) {
            float xl = LW * i / SKY_NX, x = xl * k;
            float bot = Math.min(LH, coverPx(0, x - LW / SKY_NX * k, x + LW / SKY_NX * k) / k);
            skyBot[i] = bot;
            for (int j = 0; j < ny; j++) {
                float yl = Math.min(SKY_Y[j], bot);
                float r, g, bl;
                if (yl < 46.98f) {
                    float t = yl / 46.98f;
                    r = skyTop[0] + (skyMid[0] - skyTop[0]) * t; g = skyTop[1] + (skyMid[1] - skyTop[1]) * t; bl = skyTop[2] + (skyMid[2] - skyTop[2]) * t;
                } else if (yl < 81f) {
                    float t = (yl - 46.98f) / 34.02f;
                    r = skyMid[0] + (skyHor[0] - skyMid[0]) * t; g = skyMid[1] + (skyHor[1] - skyMid[1]) * t; bl = skyMid[2] + (skyHor[2] - skyMid[2]) * t;
                } else {
                    float t = Math.min(1f, (yl - 81f) / 28.35f);
                    r = skyHor[0] + (haze[0] - skyHor[0]) * t; g = skyHor[1] + (haze[1] - skyHor[1]) * t; bl = skyHor[2] + (haze[2] - skyHor[2]) * t;
                }
                // 兩道光暈（加色）：一團大的、一道貼著地平線的扁長光帶；都是高斯形、到邊緣歸零
                float dx = (xl - gx) / r1x, dy = (yl - gy) / r1y, d2 = dx * dx + dy * dy, add = 0f;
                if (d2 < 1f) add = a1 * Backdrop.expn(4.5f * d2) * Math.min(1f, (1f - (float) Math.sqrt(d2)) * 6f);
                dx = (xl - gx) / r2x;
                dy = (yl - g2y) / r2y;
                d2 = dx * dx + dy * dy;
                if (d2 < 1f) add += a2 * Backdrop.expn(4.5f * d2) * Math.min(1f, (1f - (float) Math.sqrt(d2)) * 6f);
                float y = yl * k, m = vig(x, y);
                b.vert(x, y, Math.min(1f, r + glow[0] * add) * m, Math.min(1f, g + glow[1] * add) * m, Math.min(1f, bl + glow[2] * add) * m, 1f);
            }
        }
        for (int i = 0; i < SKY_NX; i++) {
            for (int j = 0; j < ny - 1; j++) {
                if (SKY_Y[j] >= skyBot[i] && SKY_Y[j] >= skyBot[i + 1]) break;      // 再往下一定是山
                int a = first + i * ny + j;
                b.quad(a, a + ny, a + ny + 1, a + 1);
            }
        }
    }

    // ------------------------------------------------------------------ 星星、星軌
    private static float hash(int n, int s) {
        int x = n * 0x2C1B3C6D + s * 0x297A2D39;
        x ^= x >>> 15;
        x *= 0x85EBCA6B;
        x ^= x >>> 13;
        x *= 0xC2B2AE35;
        x ^= x >>> 16;
        return (x >>> 8) / 16777216f;
    }

    /** 星軌：每一圈半徑上隨機放幾段弧（位置、長度、亮度、冷暖各自不同）；順便放黎明、暮色才看得到的那幾顆亮星。 */
    private void buildArcs() {
        int max = 3 * 160;
        arcR = new float[max];
        arcPhi = new float[max];
        arcLen = new float[max];
        arcBright = new float[max];
        arcW = new float[max];
        arcCol = new float[max * 3];
        int n = 0, ring = 0;
        for (float r = 90f; r < 330f && n + 3 <= max; r += 1.6f, ring++) {
            for (int j = 0; j < 3; j++) {
                int id = ring * 3 + j;
                if (hash(id, 1) > 0.6f) continue;
                arcR[n] = r;
                arcPhi[n] = hash(id, 2) * (float) Backdrop.TAU;
                arcLen[n] = 0.18f + 0.55f * hash(id, 3);
                float br = 0.35f + 0.65f * hash(id, 4), warm = hash(id, 5);
                arcBright[n] = br;
                arcW[n] = 0.55f + 0.35f * br;
                arcCol[n * 3] = (180f + 75f * warm) / 255f;
                arcCol[n * 3 + 1] = (210f + 15f * warm) / 255f;
                arcCol[n * 3 + 2] = (255f - 70f * warm) / 255f;
                n++;
            }
        }
        arcN = n;
        arcC0 = new float[n];
        arcS0 = new float[n];
        arcStepC = new float[n];
        arcStepS = new float[n];
        arcSeg = new int[n];
        for (int i = 0; i < STARS; i++) {
            starX[i] = hash(i, 11) * LW;
            starY[i] = (float) Math.pow(hash(i, 12), 1.4) * LH * 0.3f;
        }
    }

    /** 弧的分段：每段的弦高誤差不到 0.2 像素；段數是偶數（亮度在弧的中點轉折）。長度或螢幕大小變了才重算。 */
    private void arcSteps(float lenScale) {
        arcLenScale = lenScale;
        arcK = b.k;
        for (int i = 0; i < arcN; i++) {
            float len = Math.min(5.8f, arcLen[i] * lenScale);
            double dth = Math.sqrt(1.6 / (arcR[i] * b.k));
            int seg = Math.max(2, 2 * (int) Math.ceil(len / (2 * dth)));
            arcSeg[i] = seg;
            arcStepC[i] = (float) Math.cos(len / seg);
            arcStepS[i] = (float) Math.sin(len / seg);
            arcC0[i] = (float) Math.cos(arcPhi[i] - len);
            arcS0[i] = (float) Math.sin(arcPhi[i] - len);
        }
    }

    /** 黎明、暮色：剩幾顆亮星（深夜改成星軌）。 */
    private void stars(float par) {
        float a = starsK * (1f - nightK) * 0.8f;
        if (a <= 0.01f) return;
        final Backdrop b = this.b;
        b.mode(Backdrop.SPRITE);
        float ox = par * b.W * 0.003f, r = 0.4f * b.k;
        for (int i = 0; i < STARS; i++) {
            float x = starX[i] * b.k + ox, y = starY[i] * b.k, m = a * vig(x, y);
            b.ca[0] = 0.88f * m;
            b.ca[1] = 0.92f * m;
            b.ca[2] = m;
            b.ca[3] = a;
            b.dot(x, y, r);
        }
    }

    /**
     * 星軌：面向南方，星星繞著地平線下的南天極轉。每段弧由尾（透明）到頭（最亮），整條是一串共用頂點的四邊形，
     * 沒有接頭重疊的亮點。全天都在轉，白天只剩淡淡的痕跡。只算畫面裡、山的上面的那幾段。
     */
    private void trails(float par) {
        float ga = (0.07f + 0.88f * nightK) * param(0, 1f);
        if (ga <= 0.004f) return;
        final Backdrop b = this.b;
        float lenScale = param(1, 1f);
        if (lenScale != arcLenScale || b.k != arcK) arcSteps(lenScale);
        b.mode(Backdrop.BLEND_DITHER);
        final float k = b.k, W = b.W, H = b.H;
        double rot = (b.at * TRAIL_SPEED) % Backdrop.TAU;
        float cr = (float) Math.cos(rot), sr = (float) Math.sin(rot);
        float px = POLE_X * k + par * W * 0.004f, py = POLE_Y * k;
        final float[] cv = loaded ? cov[0] : null;
        float covInv = loaded ? 1f / (covStep * k) : 0f;
        // 天極在畫面下緣之下：半徑 r 的圓只有最上面那一段在畫面裡，圓上 y 比畫面底還低的部分整段跳過
        for (int i = 0; i < arcN; i++) {
            float r = arcR[i] * k, c = arcC0[i] * cr - arcS0[i] * sr, s = arcS0[i] * cr + arcC0[i] * sr;
            float sc = arcStepC[i], ss = arcStepS[i];
            int seg = arcSeg[i];
            float w = arcW[i] * k, wm = 1f;
            if (w < 1f) { wm = w; w = 1f; }
            float hi = (w - 1f) * 0.5f, ho = hi + 1f;
            float br = arcBright[i] * ga * wm, colR = arcCol[i * 3], colG = arcCol[i * 3 + 1], colB = arcCol[i * 3 + 2];
            boolean prevIn = false;
            int prev = -1;
            float pc = 0f, ps = 0f;
            for (int j = 0; j <= seg; j++) {
                float x = px + r * c, y = py + r * s;
                boolean in = x > -4f && x < W + 4f && y > -4f && y < H;
                if (in && cv != null) {
                    int ci = (int) (x * covInv + 0.5f);
                    in = y < cv[ci < 0 ? 0 : ci >= covN ? covN - 1 : ci] * k;
                }
                if (j > 0 && (in || prevIn)) {
                    if (!b.room(8, 18)) return;
                    if (prev < 0) prev = joint(px, py, r, hi, ho, pc, ps, alphaAt(j - 1, seg) * br, colR, colG, colB);
                    int cur = joint(px, py, r, hi, ho, c, s, alphaAt(j, seg) * br, colR, colG, colB);
                    b.quad(prev, prev + 1, cur + 1, cur);
                    b.quad(prev + 1, prev + 2, cur + 2, cur + 1);
                    b.quad(prev + 2, prev + 3, cur + 3, cur + 2);
                    prev = cur;
                } else prev = -1;
                prevIn = in;
                pc = c;
                ps = s;
                float nc = c * sc - s * ss;
                s = s * sc + c * ss;
                c = nc;
            }
        }
    }

    /** 弧上第 j 個節點的透明度（還沒乘亮度）：尾端 0 → 中點 1/4 → 頭 1。 */
    private static float alphaAt(int j, int seg) {
        float u = j / (float) seg;
        return u < 0.5f ? 0.5f * u : 0.25f + 1.5f * (u - 0.5f);
    }

    /** 星軌的一個節點：沿半徑方向四個頂點（外緣透明、中間兩個是線的顏色）。 */
    private int joint(float px, float py, float r, float hi, float ho, float c, float s, float a, float cr, float cg, float cb) {
        final Backdrop b = this.b;
        float x = px + r * c, y = py + r * s, m = a * vig(x, y);
        int v = b.vert(px + (r + ho) * c, py + (r + ho) * s, 0f, 0f, 0f, 0f);
        b.vert(px + (r + hi) * c, py + (r + hi) * s, cr * m, cg * m, cb * m, a);
        b.vert(px + (r - hi) * c, py + (r - hi) * s, cr * m, cg * m, cb * m, a);
        b.vert(px + (r - ho) * c, py + (r - ho) * s, 0f, 0f, 0f, 0f);
        return v;
    }

    // ------------------------------------------------------------------ 山嵐
    /**
     * 三種霧帶的濃淡分布（水平方向首尾相接，可以無縫重複）：沿著霧帶有濃有稀、偶爾幾乎斷開；
     * 垂直方向是高斯形，中線與厚度慢慢起伏，上下兩端柔和地淡到 0。存成 FC 欄 × FR 列的透明度。
     */
    private void buildFog() {
        final float[][] phase = {{0.9f, 4.1f, 2.2f, 5.6f, 1.3f, 3.4f}, {5.2f, 0.7f, 3.9f, 1.8f, 4.6f, 0.2f}, {2.8f, 5.9f, 0.4f, 3.1f, 2.0f, 5.0f}};
        for (int v = 0; v < 3; v++) {
            float[] ph = phase[v];
            for (int i = 0; i < FC; i++) {
                double u = i * Backdrop.TAU / FC;
                float d = clamp01((float) (0.5 + 0.26 * Math.sin(u + ph[0]) + 0.18 * Math.sin(2 * u + ph[1]) + 0.12 * Math.sin(3 * u + ph[2]) + 0.07 * Math.sin(5 * u + ph[3])));
                float dd = d * d * (3f - 2f * d);
                float mid = (float) (0.5 + 0.09 * Math.sin(2 * u + ph[4]) + 0.04 * Math.sin(5 * u + ph[5])), sig = 0.2f + 0.1f * dd;
                for (int j = 0; j < FR; j++) {
                    float y = j / (float) (FR - 1);
                    double win = Math.pow(Math.sin(Math.PI * y), 1.5);
                    fogProf[v][i * FR + j] = j == 0 || j == FR - 1 ? 0f : (float) (dd * Math.exp(-(y - mid) * (y - mid) / (2 * sig * sig)) * win);
                }
            }
        }
    }

    /**
     * 一道霧：中線 [cy]、高 [h]（邏輯單位），由左往右以 [spd] 流動，[dk]＝視差；[v]＝哪一種濃淡分布。
     * 格子跟著霧一起移動（頂點固定在霧上，濃淡不會閃）。[from]＝會擋住這道霧的第一層山：一定被擋住的格子不畫。
     */
    private void fog(float cy, float h, float spd, float dk, int v, float[] col, float alpha, float par, int from) {
        if (alpha <= 0.005f) return;
        final Backdrop b = this.b;
        final float k = b.k;
        float period = LW * (1.5f + 0.25f * v), step = period / FC;
        double off = (b.at * spd + par * LW * dk + v * 97.0) % period;
        if (off < 0) off += period;
        int i0 = (int) Math.floor(-off / step), i1 = (int) Math.ceil((LW - off) / step), cols = i1 - i0 + 1;
        if (!b.room(cols * FR, (cols - 1) * (FR - 1) * 6)) return;
        b.mode(Backdrop.BLEND_DITHER);
        final float[] prof = fogProf[v];
        float top = (cy - h * 0.5f) * k, dy = h * k / (FR - 1);
        int first = b.vn;
        for (int i = i0; i <= i1; i++) {
            float x = (float) (off + i * step) * k;
            int ti = ((i % FC) + FC) % FC * FR;
            for (int j = 0; j < FR; j++) {
                float y = top + dy * j, a = prof[ti + j] * alpha, m = a * vig(x, y);
                b.vert(x, y, col[0] * m, col[1] * m, col[2] * m, a);
            }
        }
        for (int i = i0; i < i1; i++) {
            float x0 = (float) (off + i * step) * k, cover = coverPx(from, x0, x0 + step * k);
            int ta = ((i % FC) + FC) % FC * FR, tb = (((i + 1) % FC) + FC) % FC * FR;
            for (int j = 0; j < FR - 1; j++) {
                if (top + dy * j >= cover) break;                       // 再往下都被前面的山擋住
                if (prof[ta + j] + prof[ta + j + 1] + prof[tb + j] + prof[tb + j + 1] < 0.01f) continue;   // 幾乎透明
                int a = first + (i - i0) * FR + j;
                b.quad(a, a + FR, a + FR + 1, a + 1);
            }
        }
    }
}
