package com.snellglass.tv;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 天氣：Open-Meteo（不用金鑰），台灣 22 縣市用縣市中心的固定座標。每 30 分鐘更新，失敗 5 分鐘後再試。 */
final class Weather {
    static final String[] KEYS = {"keelung", "taipei", "newtaipei", "taoyuan", "hsinchu", "hsinchucounty", "miaoli", "taichung",
            "changhua", "nantou", "yunlin", "chiayi", "chiayicounty", "tainan", "kaohsiung", "pingtung", "yilan", "hualien",
            "taitung", "penghu", "kinmen", "lienchiang"};
    static final String[] NAMES = {"基隆市", "臺北市", "新北市", "桃園市", "新竹市", "新竹縣", "苗栗縣", "臺中市",
            "彰化縣", "南投縣", "雲林縣", "嘉義市", "嘉義縣", "臺南市", "高雄市", "屏東縣", "宜蘭縣", "花蓮縣",
            "臺東縣", "澎湖縣", "金門縣", "連江縣"};
    private static final float[] LAT = {25.13f, 25.04f, 25.01f, 24.99f, 24.80f, 24.84f, 24.56f, 24.15f,
            24.08f, 23.91f, 23.71f, 23.48f, 23.45f, 23.00f, 22.63f, 22.67f, 24.75f, 23.98f,
            22.76f, 23.57f, 24.43f, 26.15f};
    private static final float[] LON = {121.74f, 121.56f, 121.46f, 121.30f, 120.97f, 121.00f, 120.82f, 120.67f,
            120.54f, 120.68f, 120.54f, 120.45f, 120.25f, 120.21f, 120.30f, 120.49f, 121.75f, 121.60f,
            121.14f, 119.58f, 118.32f, 119.95f};

    static final class Now {
        int temp, hi, lo, code, rain;
        String city;
        // 一週預報（第 0 天是今天）
        int[] dHi = new int[0], dLo = dHi, dCode = dHi, dRain = dHi;
        String[] dDate = new String[0];
    }

    interface Sink {
        void onWeather(Now now);
    }

    private volatile boolean running;
    private volatile String city = "taipei";
    private Thread thread;
    private final Sink sink;

    Weather(Sink sink) {
        this.sink = sink;
    }

    static int index(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return 1;
    }

    void setCity(String key) {
        city = key;
        if (thread != null) thread.interrupt();
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(() -> {
            while (running) {
                boolean ok = false;
                try {
                    Now n = fetch(index(city));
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

    private static Now fetch(int i) throws Exception {
        URL url = new URL("https://api.open-meteo.com/v1/forecast?latitude=" + LAT[i] + "&longitude=" + LON[i]
                + "&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                + "&forecast_days=7&timezone=auto");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            JSONObject o = new JSONObject(out.toString("UTF-8"));
            JSONObject cur = o.getJSONObject("current"), day = o.getJSONObject("daily");
            Now w = new Now();
            w.temp = (int) Math.round(cur.getDouble("temperature_2m"));
            w.code = cur.getInt("weather_code");
            w.hi = (int) Math.round(day.getJSONArray("temperature_2m_max").getDouble(0));
            w.lo = (int) Math.round(day.getJSONArray("temperature_2m_min").getDouble(0));
            w.rain = day.getJSONArray("precipitation_probability_max").optInt(0, 0);
            w.city = NAMES[i];
            org.json.JSONArray hi = day.getJSONArray("temperature_2m_max"), lo = day.getJSONArray("temperature_2m_min"),
                    cd = day.getJSONArray("weather_code"), rn = day.getJSONArray("precipitation_probability_max"), tm = day.getJSONArray("time");
            int nd = Math.min(hi.length(), Math.min(lo.length(), Math.min(cd.length(), tm.length())));
            w.dHi = new int[nd];
            w.dLo = new int[nd];
            w.dCode = new int[nd];
            w.dRain = new int[nd];
            w.dDate = new String[nd];
            for (int k = 0; k < nd; k++) {
                w.dHi[k] = (int) Math.round(hi.optDouble(k, 0));
                w.dLo[k] = (int) Math.round(lo.optDouble(k, 0));
                w.dCode[k] = cd.optInt(k, 0);
                w.dRain[k] = rn.optInt(k, 0);
                w.dDate[k] = tm.optString(k, "");
            }
            return w;
        } finally {
            c.disconnect();
        }
    }

    /** WMO 天氣代碼的中文。 */
    static String text(int code) {
        if (code == 0) return "晴";
        if (code == 1) return "大致晴朗";
        if (code == 2) return "多雲";
        if (code == 3) return "陰";
        if (code == 45 || code == 48) return "霧";
        if (code >= 51 && code <= 57) return "毛毛雨";
        if (code >= 61 && code <= 67) return "雨";
        if (code >= 71 && code <= 77) return "雪";
        if (code >= 80 && code <= 82) return "陣雨";
        if (code >= 85 && code <= 86) return "陣雪";
        if (code >= 95) return "雷雨";
        return "—";
    }
}
