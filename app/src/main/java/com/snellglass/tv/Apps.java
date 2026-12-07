package com.snellglass.tv;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** App 清單：電視 App（有 LEANBACK 入口）排前面，再來是一般 App；每個 App 一張 16:9 的圓角圖卡與一個代表色。在背景執行緒載入。 */
final class Apps {
    static final class App {
        String pkg, cls, label;
        boolean tv, system;
        boolean extra;               // 按了「顯示系統應用」才列出來的系統 App（不在一般清單裡）
        Bitmap tile;                 // 留著：GL 環境重建時要重新上傳
        GlassRenderer.Tex tex;
        Launcher.Txt name;
        float hue = 228f, sat = 0.4f;
    }

    /** 沒設定過常用列時的優先順序（串流類）。 */
    private static final String[] PREFERRED = {"com.google.android.youtube.tv", "com.netflix.ninja", "com.disney.disneyplus",
            "com.amazon.amazonvideo.livingroom", "com.google.android.youtube.tvmusic", "net.fetnet.fetvod.tv", "com.kktv.kktv.tv",
            "com.spotify.tv.android", "tv.twitch.android.app"};

    static List<App> load(Context ctx, int tw, int th, float radius) {
        PackageManager pm = ctx.getPackageManager();
        List<App> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        String self = ctx.getPackageName();
        for (int pass = 0; pass < 2; pass++) {
            Intent in = new Intent(Intent.ACTION_MAIN).addCategory(pass == 0 ? Intent.CATEGORY_LEANBACK_LAUNCHER : Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list;
            try {
                list = pm.queryIntentActivities(in, 0);
            } catch (Exception e) {
                continue;
            }
            for (ResolveInfo ri : list) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(self) || !seen.add(pkg)) continue;
                App a = new App();
                a.pkg = pkg;
                a.cls = ri.activityInfo.name;
                a.tv = pass == 0;
                a.system = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                CharSequence l = ri.loadLabel(pm);
                a.label = l == null ? pkg : l.toString();
                try {
                    Drawable banner = pass == 0 ? ri.activityInfo.loadBanner(pm) : null;
                    Drawable icon = banner == null ? ri.loadIcon(pm) : null;
                    a.tile = tile(banner, icon, tw, th, radius);
                    color(a);
                } catch (Throwable t) {
                    a.tile = tile(null, null, tw, th, radius);
                }
                out.add(a);
            }
        }
        final Collator col = Collator.getInstance(Locale.TAIWAN);
        Collections.sort(out, (x, y) -> x.tv != y.tv ? (x.tv ? -1 : 1) : col.compare(x.label, y.label));
        return out;
    }

    /**
     * 系統 App：系統內建、沒有出現在一般清單裡（沒有電視或手機的啟動入口）、但有可以從外面開啟的畫面的套件，
     * 例如各種設定頁、原廠工具。[have]＝已經在清單裡的套件。每個套件取第一個開得起來的畫面。
     */
    static List<App> loadSystem(Context ctx, java.util.Set<String> have, int tw, int th, float radius) {
        PackageManager pm = ctx.getPackageManager();
        List<App> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>(have);
        seen.add(ctx.getPackageName());
        List<ResolveInfo> list;
        try {
            list = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN), 0);
        } catch (Exception e) {
            return out;
        }
        for (ResolveInfo ri : list) {
            if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            String pkg = ri.activityInfo.packageName;
            if (seen.contains(pkg) || !ri.activityInfo.exported || !ri.activityInfo.enabled || !ai.enabled) continue;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0 || ri.activityInfo.permission != null) continue;      // 要權限才能開的畫面開不起來
            seen.add(pkg);
            App a = new App();
            a.pkg = pkg;
            a.cls = ri.activityInfo.name;
            a.tv = true;
            a.system = true;
            a.extra = true;
            CharSequence l = null;
            try {
                l = ai.loadLabel(pm);
            } catch (Throwable ignored) {
            }
            a.label = l == null ? pkg : l.toString();
            try {
                Drawable banner = ri.activityInfo.loadBanner(pm);
                if (banner == null) banner = ai.loadBanner(pm);
                a.tile = tile(banner, banner == null ? ri.loadIcon(pm) : null, tw, th, radius);
                color(a);
            } catch (Throwable t) {
                a.tile = tile(null, null, tw, th, radius);
            }
            out.add(a);
        }
        final Collator col = Collator.getInstance(Locale.TAIWAN);
        Collections.sort(out, (x, y) -> col.compare(x.label, y.label));
        return out;
    }

    /** 第一次啟動的常用列：偏好的串流 App，不夠就用電視 App 補到五個。 */
    static void defaultDock(List<App> apps, List<String> dock) {
        for (String p : PREFERRED) {
            for (App a : apps) if (a.pkg.equals(p) && dock.size() < 7) dock.add(p);
        }
        for (App a : apps) {
            if (dock.size() >= 5) break;
            if (a.tv && !dock.contains(a.pkg)) dock.add(a.pkg);
        }
        for (App a : apps) {
            if (dock.size() >= 5) break;
            if (!dock.contains(a.pkg)) dock.add(a.pkg);
        }
    }

    private static Bitmap tile(Drawable banner, Drawable icon, int tw, int th, float radius) {
        Bitmap raw = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(raw);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (banner != null) {
            // 橫幅：等比例放大到蓋滿
            int bw = Math.max(1, banner.getIntrinsicWidth()), bh = Math.max(1, banner.getIntrinsicHeight());
            float s = Math.max(tw / (float) bw, th / (float) bh);
            int dw = Math.round(bw * s), dh = Math.round(bh * s);
            banner.setBounds((tw - dw) / 2, (th - dh) / 2, (tw - dw) / 2 + dw, (th - dh) / 2 + dh);
            banner.draw(c);
        } else {
            int base = 0xFF30343C;
            Bitmap ib = null;
            if (icon != null) {
                int n = Math.round(th * 0.62f);
                ib = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
                icon.setBounds(0, 0, n, n);
                icon.draw(new Canvas(ib));
                base = cardColor(ib);
            }
            p.setShader(new LinearGradient(0, 0, 0, th, lighten(base, 0.10f), base, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, tw, th, p);
            p.setShader(null);
            if (ib != null) {
                c.drawBitmap(ib, (tw - ib.getWidth()) / 2f, (th - ib.getHeight()) / 2f, p);
                ib.recycle();
            }
        }
        Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        p.setShader(new BitmapShader(raw, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(out).drawRoundRect(new RectF(0, 0, tw, th), radius, radius, p);
        raw.recycle();
        return out;
    }

    private static int lighten(int c, float f) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        r += (255 - r) * f; g += (255 - g) * f; b += (255 - b) * f;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 圖示卡片的底色：圖示的平均色壓暗。 */
    private static int cardColor(Bitmap ib) {
        Bitmap s = Bitmap.createScaledBitmap(ib, 8, 8, true);
        float r = 0, g = 0, b = 0, w = 0;
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int px = s.getPixel(x, y);
                float a = (px >>> 24) / 255f;
                r += ((px >> 16) & 255) * a; g += ((px >> 8) & 255) * a; b += (px & 255) * a; w += a;
            }
        }
        s.recycle();
        if (w < 1f) return 0xFF30343C;
        float k = 0.42f / w;
        return 0xFF000000 | ((int) (r * k + 22) << 16) | ((int) (g * k + 24) << 8) | (int) (b * k + 28);
    }

    /** 代表色：鮮豔的像素權重大。算出色相與飽和度（飽和度夾在背景好看的範圍）。 */
    private static void color(App a) {
        Bitmap s = Bitmap.createScaledBitmap(a.tile, 16, 9, true);
        float sx = 0, sy = 0, sw = 0, ssat = 0;
        float[] hsv = new float[3];
        for (int y = 1; y < 8; y++) {
            for (int x = 1; x < 15; x++) {
                android.graphics.Color.colorToHSV(s.getPixel(x, y), hsv);
                float w = hsv[1] * hsv[1] * hsv[2] + 0.002f;
                sx += Math.cos(Math.toRadians(hsv[0])) * w;
                sy += Math.sin(Math.toRadians(hsv[0])) * w;
                ssat += hsv[1] * w;
                sw += w;
            }
        }
        s.recycle();
        float conc = (float) Math.sqrt(sx * sx + sy * sy) / sw;      // 色相集中的程度
        a.hue = ((float) Math.toDegrees(Math.atan2(sy, sx)) + 360f) % 360f;
        a.sat = Math.max(0.12f, Math.min(0.62f, ssat / sw * (0.4f + 0.6f * conc)));
    }

    private Apps() {
    }
}
