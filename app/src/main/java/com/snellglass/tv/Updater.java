package com.snellglass.tv;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 手動更新：只看 GitHub Releases 的「最新正式版」（latest，不含預覽版）。
 *
 * 全部都是使用者自己按才做——不自動檢查、不自動下載、更不自動安裝。「關於琉璃」裡只有一列，從頭到尾都在同一列按確定：
 * 1. 檢查：讀最新正式版的資訊、下載 APK（顯示進度），讀出它的版本碼和目前安裝的比（不比版本名稱）。
 * 2. 真的比較新：同一列變成「更新到 x.y.z」，再按一次交給系統的安裝畫面（系統還會再確認一次；第一次會先請使用者允許琉璃安裝 App）。
 * 3. 裝完琉璃會被系統重新啟動。簽章相同，所以是直接覆蓋、資料都保留。
 * 本機測試版（套件名稱不是正式的那個）裝不上正式版，直接說明，不下載。
 */
final class Updater {
    static final int IDLE = 0, CHECKING = 1, UP_TO_DATE = 2, AVAILABLE = 3, INSTALLING = 4, ERROR = 5;
    private static final String LATEST = "https://api.github.com/repos/candy999/liuli-launcher/releases/latest";
    private static final String OFFICIAL = "tw.liuli.launcher";
    static final String ACTION = "com.snellglass.tv.UPDATE_STATUS";

    static volatile int state = IDLE;
    /** 下載進度 0～1；-1＝還不知道。 */
    static volatile float progress = -1f;
    static volatile String tag = "", versionName = "", message = "", highlight;
    static volatile boolean newerInstalled, stalled, canRetry;
    static volatile File file;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Runnable stall;

    // ---------------------------------------------------------------- 這一列的三段文字

    static String title() {
        switch (state) {
            case CHECKING: return "正在檢查更新…";
            case UP_TO_DATE: return "已是最新版本";
            case AVAILABLE: return "更新到 " + versionName;
            case INSTALLING: return "請在系統畫面按「安裝」";
            case ERROR: return canRetry ? "沒有更新完成" : "檢查失敗";
            default: return "軟體更新";
        }
    }

    static String subtitle(Context c, String current) {
        switch (state) {
            case CHECKING: return progress >= 0f ? "下載中 " + Math.round(progress * 100f) + "%" : "連線中…";
            case UP_TO_DATE: return newerInstalled ? "目前 " + current + " 比正式版 " + (tag.startsWith("v") ? tag.substring(1) : tag) + " 還新" : "目前 " + current;
            case AVAILABLE: return highlight != null ? highlight : "目前 " + current + "・更新後設定都會保留";
            case INSTALLING: return stalled ? "系統畫面沒有出現？按確定重新開啟" : !canInstall(c) ? "第一次會先請你允許琉璃安裝 App，允許後按返回，再按「安裝」" : "安裝完成後琉璃會自動重新開啟，設定都會保留";
            case ERROR: return message;
            default: return official(c) ? "目前 " + current + "・只在你按下時檢查正式版，不會自動更新" : "目前 " + current + "・本機建置，不能從這裡更新";
        }
    }

    static String hint() {
        switch (state) {
            case IDLE: return "按確定檢查";
            case UP_TO_DATE: return "再檢查";
            case AVAILABLE: return "按確定安裝";
            case INSTALLING: return stalled ? "重試" : "";
            case ERROR: return "重試";
            default: return "";
        }
    }

    static boolean official(Context c) {
        return OFFICIAL.equals(c.getPackageName());
    }

    private static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26 || c.getPackageManager().canRequestPackageInstalls();
    }

    /** 使用者在這一列按了確定：依目前的狀態做下一步。 */
    static void press(final Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!official(c)) {
            state = ERROR;
            canRetry = false;
            message = "這是本機建置的版本（" + c.getPackageName() + "），簽章與正式版不同，不能從這裡更新";
            return;
        }
        if (state == CHECKING) return;
        if (state == AVAILABLE || (state == INSTALLING && stalled) || (state == ERROR && canRetry && file != null)) {
            install(c);
            return;
        }
        if (state == INSTALLING) return;
        state = CHECKING;
        progress = -1f;
        new Thread(() -> check(c), "update").start();
    }

    /** 除錯：只跑「檢查＋下載＋比版本」，結果寫到 log；本機測試版照樣不會安裝。 */
    static void debugCheck(Context ctx) {
        final Context c = ctx.getApplicationContext();
        state = CHECKING;
        new Thread(() -> {
            check(c);
            android.util.Log.d("SnellGlass", "update state=" + state + " tag=" + tag + " ver=" + versionName + " file=" + (file == null ? 0 : file.length())
                    + " point=" + highlight + " msg=" + message);
        }, "update").start();
    }

    private static void fail(String m, boolean retry) {
        message = m.length() > 44 ? m.substring(0, 44) : m;
        canRetry = retry;
        state = ERROR;
    }

    private static void check(Context c) {
        try {
            JSONObject j = new JSONObject(text(LATEST));
            String t = j.optString("tag_name");
            JSONArray assets = j.getJSONArray("assets");
            JSONObject apk = null;
            for (int i = 0; i < assets.length() && apk == null; i++) if (assets.getJSONObject(i).optString("name").endsWith(".apk")) apk = assets.getJSONObject(i);
            if (apk == null) {
                fail("正式版沒有附 APK", false);
                return;
            }
            File dir = new File(c.getCacheDir(), "update");
            dir.mkdirs();
            File f = new File(dir, t + ".apk");
            File[] old = dir.listFiles();
            if (old != null) for (File o : old) if (!o.equals(f)) o.delete();          // 只留這一個版本的檔案
            long size = apk.optLong("size");
            if (!f.exists() || f.length() != size) download(apk.getString("browser_download_url"), f, size);
            PackageManager pm = c.getPackageManager();
            PackageInfo theirs = pm.getPackageArchiveInfo(f.getPath(), 0), mine = pm.getPackageInfo(c.getPackageName(), 0);
            if (theirs == null) {
                fail("下載的檔案無法讀取", false);
                return;
            }
            long tv = code(theirs), mv = code(mine);
            tag = t;
            if (tv > mv) {
                file = f;
                versionName = theirs.versionName == null ? t : theirs.versionName;
                highlight = firstPoint(j.optString("body"));
                state = AVAILABLE;
            } else {
                f.delete();
                newerInstalled = mv > tv;
                state = UP_TO_DATE;
            }
        } catch (Throwable e) {
            fail("檢查失敗：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), false);
        }
    }

    @SuppressWarnings("deprecation")
    private static long code(PackageInfo p) {
        return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
    }

    /** 版本說明的第一個重點（第一個「- 」開頭的項目），去掉 Markdown 符號、截成一行。 */
    private static String firstPoint(String body) {
        for (String line : body.split("\n")) {
            String s = line.trim();
            if (!s.startsWith("- ")) continue;
            s = s.substring(2).replace("**", "").replace("`", "").split("[：，；。]")[0].trim();
            if (s.isEmpty()) return null;
            return s.length() > 28 ? s.substring(0, 27) + "…" : s;
        }
        return null;
    }

    /** 交給系統的套件安裝程式（系統會再顯示確認畫面）。 */
    private static void install(final Context c) {
        final File f = file;
        if (f == null) return;
        if (stall != null) main.removeCallbacks(stall);
        try {
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            for (PackageInstaller.SessionInfo s : pi.getMySessions()) {          // 之前沒完成的先丟掉，免得越積越多
                try {
                    pi.abandonSession(s.getSessionId());
                } catch (Throwable ignored) {
                }
            }
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            int id = pi.createSession(params);
            PackageInstaller.Session session = pi.openSession(id);
            try (OutputStream out = session.openWrite("liuli.apk", 0, f.length()); InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            // 一定要指名接收者：系統回報結果是用這個 Intent 送廣播，沒有指名類別的話，沒登記 intent-filter 的接收者收不到
            Intent in = new Intent(c, Status.class).setAction(ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, id, in, flags).getIntentSender());
            session.close();
            stalled = false;
            state = INSTALLING;
            stall = () -> {
                if (state == INSTALLING) stalled = true;          // 等了一陣子系統畫面都沒出現：讓使用者可以再按一次
            };
            main.postDelayed(stall, 20_000L);
        } catch (Throwable e) {
            fail("無法安裝：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), true);
        }
    }

    /** 系統安裝程式回報的結果（需要使用者確認時，打開系統的確認畫面）。 */
    public static final class Status extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent in) {
            int st = in.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = in.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    try {
                        c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable ignored) {
                    }
                }
            } else if (st == PackageInstaller.STATUS_SUCCESS) {
                // 裝完系統會重新啟動琉璃
            } else {
                if (stall != null) main.removeCallbacks(stall);
                String m = in.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                fail(st == PackageInstaller.STATUS_FAILURE_ABORTED ? "已取消安裝" : "沒有安裝：" + (m == null ? "系統沒有說明原因" : m), true);
            }
        }
    }

    private static String text(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (c.getResponseCode() / 100 != 2) throw new java.io.IOException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                return o.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static void download(String url, File to, long size) throws Exception {
        File tmp = new File(to.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        try {
            if (c.getResponseCode() / 100 != 2) throw new java.io.IOException("下載 HTTP " + c.getResponseCode());
            long total = size > 0 ? size : c.getContentLength(), done = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0) progress = (float) done / total;
                }
            }
        } finally {
            c.disconnect();
        }
        if (!tmp.renameTo(to)) throw new java.io.IOException("無法儲存下載檔");
    }

    private Updater() {
    }
}
