package com.snellglass.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 天氣：Open-Meteo（不用金鑰），台灣 22 縣市用縣市中心的固定座標。現在的觀測、8 天逐日、8 天逐時。
 * 每 30 分鐘更新，失敗 5 分鐘後再試（期間沿用舊資料）。
 */
final class Weather {
    static final String[] KEYS = {"keelung", "taipei", "newtaipei", "taoyuan", "hsinchu", "hsinchucounty", "miaoli", "taichung",
            "changhua", "nantou", "yunlin", "chiayi", "chiayicounty", "tainan", "kaohsiung", "pingtung", "yilan", "hualien",
            "taitung", "penghu", "kinmen", "lienchiang"};
    static final String[] NAMES = {"基隆市", "臺北市", "新北市", "桃園市", "新竹市", "新竹縣", "苗栗縣", "臺中市",
            "彰化縣", "南投縣", "雲林縣", "嘉義市", "嘉義縣", "臺南市", "高雄市", "屏東縣", "宜蘭縣", "花蓮縣",
            "臺東縣", "澎湖縣", "金門縣", "連江縣"};
    static final float[] LAT = {25.13f, 25.04f, 25.01f, 24.99f, 24.80f, 24.84f, 24.56f, 24.15f,
            24.08f, 23.91f, 23.71f, 23.48f, 23.45f, 23.00f, 22.63f, 22.67f, 24.75f, 23.98f,
            22.76f, 23.57f, 24.43f, 26.15f};
    static final float[] LON = {121.74f, 121.56f, 121.46f, 121.30f, 120.97f, 121.00f, 120.82f, 120.67f,
            120.54f, 120.68f, 120.54f, 120.45f, 120.25f, 120.21f, 120.30f, 120.49f, 121.75f, 121.60f,
            121.14f, 119.58f, 118.32f, 119.95f};

    // 天氣大類
    static final int CLEAR = 0, PARTLY = 1, CLOUDY = 2, FOG = 3, DRIZZLE = 4, RAIN = 5, SNOW = 6, THUNDER = 7;

    static final class Now {
        String city;
        // 現在的觀測
        int temp, feels, hum, wind, code;
        boolean isDay = true;
        int hi, lo, rain;          // 今天
        // 逐日（第 0 天是今天）
        int days;
        int[] dCode, dHi, dLo, dRain;
        float[] dUv, dSum;
        String[] dDate, dRise, dSet;
        // 逐時（從今天 0 點起，每天 24 筆）
        int hours;
        float[] hTemp, hFeel, hPrec, hUv, hWind;
        int[] hHum, hCode, hProb, hDir;
        boolean[] hDay;

        /** 第 [day] 天第 [slot] 段（每段 3 小時）有沒有逐時資料。 */
        boolean has(int day, int slot) {
            return day >= 0 && slot >= 0 && day * 24 + slot * 3 < hours;
        }

        /** 這一段的降雨機率（取最大）。 */
        int slotProb(int day, int slot) {
            int m = 0;
            for (int i = day * 24 + slot * 3, e = Math.min(hours, i + 3); i < e; i++) m = Math.max(m, hProb[i]);
            return m;
        }

        /** 這一段的雨量（加總）。 */
        float slotPrec(int day, int slot) {
            float s = 0f;
            for (int i = day * 24 + slot * 3, e = Math.min(hours, i + 3); i < e; i++) s += hPrec[i];
            return s;
        }

        /** 明天的提示（只挑一則）；回傳 {文字, 重要＝"1"}。沒有明天的資料回傳 null。 */
        String[] tomorrow() {
            if (days < 2) return null;
            if (hours >= 48) {
                String[] part = {"凌晨", "早上", "下午", "晚上"};
                StringBuilder names = new StringBuilder();
                int n = 0, max = 0;
                for (int p = 0; p < 4; p++) {
                    int m = 0;
                    for (int i = 24 + p * 6; i < 24 + p * 6 + 6; i++) m = Math.max(m, hProb[i]);
                    if (m >= 40) {
                        names.append(n > 0 ? "、" : "").append(part[p]);
                        n++;
                        max = Math.max(max, m);
                    }
                }
                if (n >= 3) return new String[]{"明天整天有雨・記得帶傘", "1"};
                if (n > 0) return new String[]{"明天" + names + "有雨 " + max + "%", "1"};
            }
            if (dRain[1] >= 40) return new String[]{"明天可能下雨 " + dRain[1] + "%", "1"};
            if (dRain[0] >= 60 && dRain[1] < 30) return new String[]{"明天雨停", "1"};
            if (dHi[1] - dHi[0] <= -3) return new String[]{"明天轉涼・最高 " + dHi[1] + "°", "1"};
            if (dHi[1] - dHi[0] >= 3) return new String[]{"明天回暖・最高 " + dHi[1] + "°", "1"};
            if (dLo[1] - dLo[0] <= -3) return new String[]{"明早較冷・最低 " + dLo[1] + "°", "1"};
            if (dUv[1] >= 8f) return new String[]{"明天紫外線" + uvLevel(dUv[1]), "1"};
            return new String[]{"明天 " + dHi[1] + "° / " + dLo[1] + "°", "0"};
        }
    }

    interface Sink {
        void onWeather(Now now);
    }

    private volatile boolean running;
    private volatile String city = "taipei";
    /** 鄉鎮的座標；null＝用縣市的。 */
    private volatile float[] spot;
    private volatile String spotName = "";
    private Thread thread;
    private final Sink sink;

    Weather(Sink sink) {
        this.sink = sink;
    }

    // ---- 全臺一覽：氣象的詳細頁開著才抓，22 個縣市一次問完
    /** [縣市] = {現在溫度, 天氣代碼, 最高, 最低, 降雨機率}；null＝還沒有。 */
    static volatile int[][] all;
    private static volatile long allAt;

    static void touchAll() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (allAt != 0 && now - allAt < (all == null ? 60_000L : 30 * 60_000L)) return;
        allAt = now;
        Thread t = new Thread(() -> {
            try {
                StringBuilder la = new StringBuilder(), lo = new StringBuilder();
                for (int i = 0; i < LAT.length; i++) {
                    la.append(i > 0 ? "," : "").append(LAT[i]);
                    lo.append(i > 0 ? "," : "").append(LON[i]);
                }
                org.json.JSONArray a = new org.json.JSONArray(Feeds.get("https://api.open-meteo.com/v1/forecast?latitude=" + la + "&longitude=" + lo
                        + "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=Asia%2FTaipei&forecast_days=1"));
                int[][] v = new int[a.length()][];
                for (int i = 0; i < v.length; i++) {
                    JSONObject o = a.getJSONObject(i), c = o.getJSONObject("current"), d = o.getJSONObject("daily");
                    v[i] = new int[]{(int) Math.round(c.optDouble("temperature_2m", 0)), c.optInt("weather_code", 0),
                            (int) Math.round(d.getJSONArray("temperature_2m_max").optDouble(0, 0)), (int) Math.round(d.getJSONArray("temperature_2m_min").optDouble(0, 0)),
                            d.getJSONArray("precipitation_probability_max").optInt(0, 0)};
                }
                if (v.length == LAT.length) all = v;
            } catch (Throwable ignored) {
            }
        }, "weather-all");
        t.setDaemon(true);
        t.start();
    }

    static int index(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return 1;
    }

    void setCity(String key, float[] at, String town) {
        city = key;
        spot = at;
        spotName = at == null || town == null ? "" : town;
        if (thread != null) thread.interrupt();
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(() -> {
            while (running) {
                boolean ok = false;
                try {
                    String town = spotName;
                    Now n = fetch(index(city), spot);
                    if (!town.isEmpty()) n.city = NAMES[index(city)] + town;        // 選了鄉鎮：縣市和鄉鎮都寫出來（全臺有很多「北區」）；主畫面那一行放得下最長的 7 個字，不必縮寫
                    sink.onWeather(n);
                    ok = true;
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(ok ? 30 * 60_000L : 5 * 60_000L);
                } catch (InterruptedException ignored) {
                }
            }
        }, "weather");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) thread.interrupt();
        thread = null;
    }

    private static Now fetch(int i, float[] at) throws Exception {
        URL url = new URL("https://api.open-meteo.com/v1/forecast?latitude=" + (at == null ? LAT[i] : at[0]) + "&longitude=" + (at == null ? LON[i] : at[1])
                + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m"
                + "&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,precipitation_probability,precipitation,"
                + "wind_speed_10m,wind_direction_10m,uv_index,is_day"
                + "&daily=weather_code,sunrise,sunset,temperature_2m_max,temperature_2m_min,precipitation_probability_max,uv_index_max,precipitation_sum"
                + "&timezone=auto&forecast_days=8");
        HttpURLConnection c = Net.open(url.toString());
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            JSONObject o = new JSONObject(out.toString("UTF-8"));
            JSONObject cur = o.getJSONObject("current"), day = o.getJSONObject("daily"), hr = o.getJSONObject("hourly");
            Now w = new Now();
            w.city = NAMES[i];
            w.temp = (int) Math.round(cur.getDouble("temperature_2m"));
            w.feels = (int) Math.round(cur.optDouble("apparent_temperature", w.temp));
            w.hum = (int) Math.round(cur.optDouble("relative_humidity_2m", 0));
            w.wind = (int) Math.round(cur.optDouble("wind_speed_10m", 0));
            w.code = cur.getInt("weather_code");
            w.isDay = cur.optInt("is_day", 1) != 0;
            JSONArray hi = day.getJSONArray("temperature_2m_max"), lo = day.getJSONArray("temperature_2m_min"), cd = day.getJSONArray("weather_code"),
                    rn = day.getJSONArray("precipitation_probability_max"), tm = day.getJSONArray("time"), uv = day.getJSONArray("uv_index_max"),
                    sum = day.getJSONArray("precipitation_sum"), rise = day.getJSONArray("sunrise"), set = day.getJSONArray("sunset");
            int nd = w.days = Math.min(hi.length(), Math.min(lo.length(), Math.min(cd.length(), tm.length())));
            w.dHi = new int[nd];
            w.dLo = new int[nd];
            w.dCode = new int[nd];
            w.dRain = new int[nd];
            w.dUv = new float[nd];
            w.dSum = new float[nd];
            w.dDate = new String[nd];
            w.dRise = new String[nd];
            w.dSet = new String[nd];
            for (int k = 0; k < nd; k++) {
                w.dHi[k] = (int) Math.round(hi.optDouble(k, 0));
                w.dLo[k] = (int) Math.round(lo.optDouble(k, 0));
                w.dCode[k] = cd.optInt(k, 0);
                w.dRain[k] = rn.optInt(k, 0);
                w.dUv[k] = (float) uv.optDouble(k, 0);
                w.dSum[k] = (float) sum.optDouble(k, 0);
                w.dDate[k] = tm.optString(k, "");
                w.dRise[k] = clock(rise.optString(k, ""));
                w.dSet[k] = clock(set.optString(k, ""));
            }
            w.hi = nd > 0 ? w.dHi[0] : w.temp;
            w.lo = nd > 0 ? w.dLo[0] : w.temp;
            w.rain = nd > 0 ? w.dRain[0] : 0;
            JSONArray ht = hr.getJSONArray("temperature_2m"), hf = hr.getJSONArray("apparent_temperature"), hh = hr.getJSONArray("relative_humidity_2m"),
                    hc = hr.getJSONArray("weather_code"), hp = hr.getJSONArray("precipitation_probability"), hq = hr.getJSONArray("precipitation"),
                    hw = hr.getJSONArray("wind_speed_10m"), hd = hr.getJSONArray("wind_direction_10m"), hu = hr.getJSONArray("uv_index"),
                    hi2 = hr.getJSONArray("is_day");
            int nh = w.hours = Math.min(ht.length(), hc.length());
            w.hTemp = new float[nh];
            w.hFeel = new float[nh];
            w.hPrec = new float[nh];
            w.hUv = new float[nh];
            w.hWind = new float[nh];
            w.hHum = new int[nh];
            w.hCode = new int[nh];
            w.hProb = new int[nh];
            w.hDir = new int[nh];
            w.hDay = new boolean[nh];
            for (int k = 0; k < nh; k++) {
                w.hTemp[k] = (float) ht.optDouble(k, 0);
                w.hFeel[k] = (float) hf.optDouble(k, 0);
                w.hPrec[k] = (float) hq.optDouble(k, 0);
                w.hUv[k] = (float) hu.optDouble(k, 0);
                w.hWind[k] = (float) hw.optDouble(k, 0);
                w.hHum[k] = hh.optInt(k, 0);
                w.hCode[k] = hc.optInt(k, 0);
                w.hProb[k] = hp.optInt(k, 0);
                w.hDir[k] = hd.optInt(k, 0);
                w.hDay[k] = hi2.optInt(k, 1) != 0;
            }
            return w;
        } finally {
            c.disconnect();
        }
    }

    /** "2026-12-07T06:25" → "06:25"。 */
    private static String clock(String iso) {
        int t = iso.indexOf('T');
        return t >= 0 && iso.length() >= t + 6 ? iso.substring(t + 1, t + 6) : "—";
    }

    static int kind(int code) {
        if (code == 0) return CLEAR;
        if (code == 1 || code == 2) return PARTLY;
        if (code == 45 || code == 48) return FOG;
        if (code >= 51 && code <= 57) return DRIZZLE;
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return RAIN;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return SNOW;
        if (code >= 95 && code <= 99) return THUNDER;
        return CLOUDY;
    }

    private static final String[] KIND_TEXT = {"晴", "晴時多雲", "陰", "霧", "毛毛雨", "雨", "雪", "雷雨"};

    /** WMO 天氣代碼的中文。 */
    static String text(int code) {
        return KIND_TEXT[kind(code)];
    }

    static String windDir(int deg) {
        String[] d = {"北風", "東北風", "東風", "東南風", "南風", "西南風", "西風", "西北風"};
        return d[(int) Math.floor(((deg % 360 + 360) % 360 + 22.5f) / 45f) % 8];
    }

    static String uvLevel(float v) {
        return v < 3f ? "低" : v < 6f ? "中" : v < 8f ? "高" : v < 11f ? "過量" : "危險";
    }
}
