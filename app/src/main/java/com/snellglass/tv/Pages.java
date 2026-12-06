package com.snellglass.tv;

import android.provider.Settings;

/** 設定面板的每一頁：設定、外觀、背景樣式與參數、三組玻璃樣式、顯示／隱藏 App、App 的長按選單。 */
final class Pages {
    private final Launcher ui;
    private final Conf conf;

    Pages(Launcher ui) {
        this.ui = ui;
        this.conf = ui.conf;
    }

    Launcher.Page root() {
        return new Launcher.Page("設定", null, p -> {
            p.nav("外觀", "背景、顏色、玻璃樣式", () -> ui.open(appearance()));
            p.nav("簡潔模式", "閒置時只留時間與天氣", () -> ui.open(minimal())).val = () -> conf.idle <= 0 ? "手動" : IDLE.text(idleIndex());
            p.nav("農民曆", null, () -> ui.open(almanac())).val = () -> ui.alm.date;
            p.nav("訊號源", "HDMI、AV、電視", () -> ui.open(sources()));
            p.nav("系統資訊", "記憶體、畫面、網路", () -> ui.open(system()));
            p.nav("顯示／隱藏 App", null, () -> ui.open(hiddenApps()));
            p.nav("地點", null, () -> ui.open(cities())).val = () -> Weather.NAMES[Weather.index(conf.city)];
            p.nav("網路", null, () -> ui.act.openSettings(Settings.ACTION_WIFI_SETTINGS));
            p.nav("系統設定", null, () -> ui.act.openSettings(Settings.ACTION_SETTINGS));
            p.add("重新整理 App 清單", null).ok = () -> ui.act.reloadApps();
            p.add("關於", "新引擎（GL 單一圖層）移植中").val = () -> ui.act.version();
        });
    }

    private Launcher.Page appearance() {
        return new Launcher.Page("外觀", null, p -> {
            p.nav("背景樣式", null, () -> ui.open(bgStyle())).val = () -> (conf.bgRandom ? "隨機・" : "") + Backdrop.NAMES[conf.bg];
            if (BgParams.PARS[conf.bg].length > 0) p.nav("背景參數", Backdrop.NAMES[conf.bg] + " 的細部調整", () -> ui.open(bgParams(conf.bg)));
            toggle(p, "自動色彩", "背景顏色跟著焦點上的 App", () -> conf.follow, () -> conf.follow = !conf.follow);
            slider(p, "背景色相", conf.follow ? "非 App 的項目用這個顏色" : null, new Conf.Def(null, null, 0f, 354f, 6f, 0), () -> conf.hue, v -> conf.hue = v);
            if (!conf.follow) slider(p, "背景飽和度", null, new Conf.Def(null, null, 0.05f, 0.62f, 0.03f, 2), () -> conf.sat, v -> conf.sat = v);
            slider(p, "背景流動", "0 = 靜止", new Conf.Def(null, null, 0f, 4f, 0.25f, 2), () -> conf.flow, v -> conf.flow = v);
            p.nav("時光", "會隨時間變化的背景用的時刻", () -> ui.open(timeOfDay())).val = () -> conf.timeFixed < 0 ? "實時" : clock(conf.timeFixed);
            p.nav("玻璃樣式", "抽屜、按鈕、側邊設定各自一組", () -> ui.open(glassGroups()));
            slider(p, "畫面黑框", "四邊留黑（0 = 關）", new Conf.Def(null, null, 0f, 40f, 1f, 0), () -> conf.frameT, v -> conf.frameT = Math.round(v));
            slider(p, "畫面圓角", "畫面四個角修圓（0 = 關）", new Conf.Def(null, null, 0f, 60f, 2f, 0), () -> conf.frameR, v -> conf.frameR = Math.round(v));
            Conf.Def q = new Conf.Def(null, null, "100%", "75%", "50%");
            Launcher.Row r = p.add("渲染解析度", "電視跑不順時調低");
            r.val = () -> q.text(conf.quality);
            r.adj = (dir, rep) -> {
                conf.quality = Math.round(q.step(conf.quality, dir, rep));
                ui.act.applyQuality(conf.quality);
            };
        });
    }

    private Launcher.Page bgStyle() {
        final int before = conf.bg;
        final boolean[] kept = {false};
        Launcher.Page page = new Launcher.Page("背景樣式", "上下移動直接預覽　確定：選用　返回：取消", p -> {
            Launcher.Row rnd = p.nav("隨機", "每次重新啟動時換一個", () -> ui.open(randomPool()));
            rnd.val = () -> conf.bgRandom ? "使用中・" + conf.pool.size() + " 個" : conf.pool.size() + " 個";
            for (int i = 0; i < Backdrop.COUNT; i++) {
                final int s = i;
                Launcher.Row r = p.add(Backdrop.NAMES[i], null);
                r.on = () -> !conf.bgRandom && (kept[0] ? conf.bg : before) == s;
                r.ok = () -> {
                    conf.bg = s;
                    conf.bgRandom = false;
                    kept[0] = true;
                    ui.popPage();
                };
            }
        });
        page.sel = conf.bgRandom ? 0 : before + 1;
        page.onMove = () -> conf.bg = page.sel == 0 ? before : page.sel - 1;
        page.onBack = () -> {
            if (!kept[0]) conf.bg = before;
        };
        return page;
    }

    private Launcher.Page randomPool() {
        return new Launcher.Page("隨機背景", "勾選要加入隨機的樣式", p -> {
            Launcher.Row use = p.add("使用隨機", "從 " + conf.pool.size() + " 個樣式裡抽");
            use.val = () -> conf.bgRandom ? "開" : "關";
            use.adj = (dir, rep) -> conf.bgRandom = !conf.bgRandom;
            for (int i = 0; i < Backdrop.COUNT; i++) {
                final int s = i;
                Launcher.Row r = p.add(Backdrop.NAMES[i], null);
                r.val = () -> conf.pool.contains(s) ? "✓" : "";
                r.adj = (dir, rep) -> {
                    if (!conf.pool.remove(s)) conf.pool.add(s);
                    else if (conf.pool.isEmpty()) conf.pool.add(s);     // 至少要留一個
                };
            }
        });
    }

    private static final Conf.Def IDLE = new Conf.Def(null, null, "手動", "15 秒", "30 秒", "1 分鐘", "2 分鐘", "5 分鐘");
    private static final int[] IDLE_SEC = {0, 15, 30, 60, 120, 300};

    private int idleIndex() {
        for (int i = 0; i < IDLE_SEC.length; i++) if (IDLE_SEC[i] == conf.idle) return i;
        return 3;
    }

    private Launcher.Page minimal() {
        return new Launcher.Page("簡潔模式", "主畫面最上方再按上鍵也能進入", p -> {
            Launcher.Row r = p.add("閒置自動進入", null);
            r.val = () -> IDLE.text(idleIndex());
            r.adj = (dir, rep) -> conf.idle = IDLE_SEC[Math.round(IDLE.step(idleIndex(), dir, rep))];
            final Conf.Def dim = new Conf.Def(null, null, "關", "輕", "中", "深");
            Launcher.Row d = p.add("微光", "壓暗整個畫面：省電、保護面板");
            d.val = () -> dim.text(conf.dim);
            d.adj = (dir, rep) -> conf.dim = Math.round(dim.step(conf.dim, dir, rep));
            toggle(p, "微飄移", "時間與天氣緩慢飄動，避免烙印", () -> conf.drift, () -> conf.drift = !conf.drift);
            p.add("現在進入簡潔模式", null).ok = () -> {
                ui.closePanel();
                ui.enterMinimal();
            };
        });
    }

    private static String clock(int min) {
        return String.format(java.util.Locale.US, "%d:%02d", min / 60, min % 60);
    }

    private Launcher.Page timeOfDay() {
        return new Launcher.Page("時光", "玉山星軌等會隨時間變化的背景", p -> {
            Launcher.Row m = p.add("時間", null);
            m.val = () -> conf.timeFixed < 0 ? "實時" : "固定";
            m.adj = (dir, rep) -> conf.timeFixed = conf.timeFixed < 0 ? conf.timeSim : -1;
            if (conf.timeFixed >= 0) {
                Launcher.Row t = p.add("時刻", "左右調整，每格 15 分鐘");
                t.val = () -> clock(conf.timeFixed);
                t.frac = () -> conf.timeFixed / 1440f;
                t.adj = (dir, rep) -> {
                    int step = rep > 12 ? 60 : 15;
                    conf.timeSim = conf.timeFixed = ((conf.timeFixed / 15 * 15 + dir * step) % 1440 + 1440) % 1440;
                };
            }
        });
    }

    private Launcher.Page sources() {
        return new Launcher.Page("訊號源", null, p -> {
            java.util.List<String[]> l = ui.act.sources();
            if (l.isEmpty()) p.add("這台裝置沒有訊號源", "電視盒通常沒有 HDMI 輸入");
            for (final String[] s : l) {
                Launcher.Row r = p.add(s[1], null);
                r.val = () -> s[2];
                r.ok = () -> {
                    ui.closePanel();
                    ui.act.openSource(s);
                };
            }
        });
    }

    private String freed;

    /** 系統資訊（技術宅）：每秒更新；可以清理背景程式。 */
    private Launcher.Page system() {
        freed = null;
        Launcher.Page page = new Launcher.Page("系統資訊", android.os.Build.MODEL + "　Android " + android.os.Build.VERSION.RELEASE, p -> {
            final long[] m = ui.act.memory();
            Launcher.Row mem = p.add("記憶體", "可用 " + m[0] + " MB ／ 全部 " + m[1] + " MB");
            mem.frac = () -> 1f - m[0] / (float) Math.max(1, m[1]);
            mem.val = () -> Math.round(100f - 100f * m[0] / Math.max(1, m[1])) + "%";
            p.add("清理記憶體", freed != null ? freed : "結束背景程式").ok = () -> {
                long f = ui.act.clean();
                freed = "多出 " + f + " MB";
                ui.refresh();
            };
            p.add("畫面", ui.W + " × " + ui.H + "　背景：" + Backdrop.NAMES[conf.bg]).val = () -> ui.r.fps + " fps";
            p.add("繪圖晶片", ui.r.gpuName());
            String t = temp();
            if (t != null) p.add("溫度", null).val = () -> t;
            p.add("網路", ui.act.ip());
            long up = android.os.SystemClock.elapsedRealtime() / 60000L;
            p.add("開機時間", null).val = () -> (up >= 1440 ? up / 1440 + " 天 " : "") + (up % 1440) / 60 + " 小時 " + up % 60 + " 分";
            long[] st = storage();
            Launcher.Row sr = p.add("儲存空間", "可用 " + fmtGb(st[0]) + " ／ 全部 " + fmtGb(st[1]));
            sr.frac = () -> 1f - st[0] / (float) Math.max(1, st[1]);
        });
        page.live = true;
        return page;
    }

    private static String fmtGb(long mb) {
        return String.format(java.util.Locale.US, "%.1f GB", mb / 1024f);
    }

    private static long[] storage() {
        try {
            android.os.StatFs s = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            return new long[]{s.getAvailableBytes() >> 20, s.getTotalBytes() >> 20};
        } catch (Throwable e) {
            return new long[]{0, 1};
        }
    }

    private static String temp() {
        for (int i = 0; i < 4; i++) {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/sys/class/thermal/thermal_zone" + i + "/temp"))) {
                float v = Float.parseFloat(r.readLine().trim());
                if (v > 1000f) v /= 1000f;
                if (v > 5f && v < 130f) return Math.round(v) + " °C";
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 農民曆：今天的農曆、節氣、宜忌。 */
    Launcher.Page almanac() {
        return new Launcher.Page("農民曆", null, p -> {
            Almanac a = ui.alm;
            p.title = "農曆" + a.date;
            p.sub = a.year + (a.festival != null ? "　" + a.festival : a.term != null ? "　今日" + a.term : "");
            list(p, "宜", a.yi);
            list(p, "忌", a.ji);
            p.add("沖煞", a.chong);
            p.add("吉時", a.hours);
            p.add("下一個節氣", a.nextTerm);
            p.nav("月曆", "左右鍵換月、上下鍵換年", () -> ui.open(calendar()));
        });
    }

    /** 月曆：國曆日期下面一行農曆（節氣、初一標月份），今天有底色。 */
    private Launcher.Page calendar() {
        final int[] off = {0};
        Launcher.Page page = new Launcher.Page("月曆", null, p -> {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(java.util.Calendar.DAY_OF_MONTH, 1);
            c.add(java.util.Calendar.MONTH, off[0]);
            p.title = c.get(java.util.Calendar.YEAR) + " 年 " + (c.get(java.util.Calendar.MONTH) + 1) + " 月";
            p.sub = off[0] == 0 ? "左右鍵換月　上下鍵換年" : "確定鍵：回到這個月";
        });
        page.dir = (d, rep) -> off[0] = d == 0 ? 0 : Math.max(-1200, Math.min(1200, off[0] + d));
        page.painter = (cv, l) -> {
            java.util.Calendar today = java.util.Calendar.getInstance(), c = java.util.Calendar.getInstance();
            c.set(java.util.Calendar.DAY_OF_MONTH, 1);
            c.add(java.util.Calendar.MONTH, off[0]);
            int y = c.get(java.util.Calendar.YEAR), m = c.get(java.util.Calendar.MONTH) + 1;
            int first = c.get(java.util.Calendar.DAY_OF_WEEK) - 1, days = c.getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
            float cw = (Launcher.PW - 32f) / 7f, ch = 62f, x0 = 16f, y0 = Launcher.LIST_TOP + 26f;
            String[] wk = {"日", "一", "二", "三", "四", "五", "六"};
            for (int i = 0; i < 7; i++) {
                l.ct(cv, wk[i], x0 + cw * (i + 0.5f), Launcher.LIST_TOP, 12f, 0, i == 0 || i == 6 ? 0x99FFD0C0 : 0x99FFFFFF, android.graphics.Paint.Align.CENTER, 0f);
            }
            android.graphics.Paint bg = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0x38FFFFFF);
            for (int d = 1; d <= days; d++) {
                int k = first + d - 1, col = k % 7, row = k / 7;
                float cx = x0 + cw * (col + 0.5f), top = y0 + row * ch;
                boolean now = off[0] == 0 && d == today.get(java.util.Calendar.DAY_OF_MONTH);
                if (now) {
                    cv.drawRoundRect(new android.graphics.RectF((cx - cw * 0.5f + 2f) * l.u, top * l.u, (cx + cw * 0.5f - 2f) * l.u, (top + ch - 8f) * l.u),
                            12f * l.u, 12f * l.u, bg);
                }
                l.ct(cv, String.valueOf(d), cx, top + 6f, 18f, now ? 1 : 0, col == 0 || col == 6 ? 0xFFFFE0D4 : 0xFFFFFFFF, android.graphics.Paint.Align.CENTER, 0f);
                String lab = Almanac.dayLabel(y, m, d);
                boolean special = lab.length() == 2 && !lab.startsWith("初") && !lab.startsWith("十") && !lab.startsWith("廿") && !lab.startsWith("二") && !lab.startsWith("三")
                        || lab.endsWith("月");
                l.ct(cv, lab, cx, top + 32f, 10f, 0, special ? 0xFFFFD99A : 0x99FFFFFF, android.graphics.Paint.Align.CENTER, 0f);
            }
        };
        return page;
    }

    /** 長的清單拆成幾列（每列一行字放得下）。 */
    private static void list(Launcher.Page p, String label, String items) {
        String[] it = items.split("・");
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < it.length; i++) {
            if (sb.length() > 0 && sb.length() + it[i].length() + 1 > 22) {
                p.add(first ? label : "", sb.toString());
                first = false;
                sb.setLength(0);
            }
            if (sb.length() > 0) sb.append("・");
            sb.append(it[i]);
        }
        if (sb.length() > 0 || first) p.add(first ? label : "", sb.length() > 0 ? sb.toString() : "—");
    }

    /** 天氣：目前的資料與地點。 */
    Launcher.Page weather() {
        return new Launcher.Page("天氣", null, p -> {
            Weather.Now n = ui.now;
            if (n != null) {
                p.title = n.city + "　" + n.temp + "°";
                p.sub = Weather.text(n.code);
                p.sub = Weather.text(n.code) + "　" + n.hi + "° / " + n.lo + "°　降雨 " + n.rain + "%";
                String[] wk = {"週日", "週一", "週二", "週三", "週四", "週五", "週六"};
                for (int i = 0; i < n.dDate.length; i++) {
                    final int k = i;
                    String name = i == 0 ? "今天" : i == 1 ? "明天" : n.dDate[i];
                    try {
                        String[] ymd = n.dDate[i].split("-");
                        java.util.Calendar c = java.util.Calendar.getInstance();
                        c.set(Integer.parseInt(ymd[0]), Integer.parseInt(ymd[1]) - 1, Integer.parseInt(ymd[2]));
                        String md = Integer.parseInt(ymd[1]) + "/" + Integer.parseInt(ymd[2]) + " " + wk[c.get(java.util.Calendar.DAY_OF_WEEK) - 1];
                        name = i == 0 ? "今天" : i == 1 ? "明天　" + md : md;
                    } catch (Exception ignored) {
                    }
                    p.add(name, Weather.text(n.dCode[k]) + "　降雨 " + n.dRain[k] + "%").val = () -> n.dHi[k] + "° / " + n.dLo[k] + "°";
                }
            } else p.add("還沒有天氣資料", "請確認網路連線");
            p.nav("地點", null, () -> ui.open(cities())).val = () -> Weather.NAMES[Weather.index(conf.city)];
        });
    }

    private Launcher.Page bgParams(final int style) {
        return new Launcher.Page("背景參數", Backdrop.NAMES[style], p -> {
            BgParams.Par[] ps = BgParams.PARS[style];
            for (int i = 0; i < ps.length; i++) {
                final int k = i;
                final BgParams.Par d = ps[i];
                slider(p, d.label, d.hint, new Conf.Def(null, null, d.min, d.max, d.step, d.decimals), () -> conf.bgPar[style][k], v -> conf.bgPar[style][k] = v);
            }
            p.add("恢復預設", null).ok = () -> {
                for (int i = 0; i < ps.length; i++) conf.bgPar[style][i] = ps[i].def;
                ui.refresh();
            };
        });
    }

    private Launcher.Page glassGroups() {
        return new Launcher.Page("玻璃樣式", "每一組各自調整", p -> {
            for (int g = 0; g < Conf.GROUPS; g++) {
                final int grp = g;
                p.nav(Conf.GROUP_NAMES[g], g == Conf.DRAWER ? "所有 App 的抽屜" : g == Conf.BUTTON ? "圓形按鈕、時鐘與天氣的底" : "這個設定面板", () -> ui.open(glass(grp)));
            }
        });
    }

    private Launcher.Page glass(final int grp) {
        Launcher.Page page = new Launcher.Page(Conf.GROUP_NAMES[grp] + "的玻璃", "左右調整，馬上看得到", p -> {
            final float[] v = conf.glass[grp];
            for (int i = 0; i < Conf.G_COUNT; i++) {
                if (!Conf.glassVisible(grp, v, i)) continue;
                final int k = i;
                Conf.Def d = Conf.GLASS[i];
                slider(p, d.label, d.hint, d, () -> v[k], x -> v[k] = x);
            }
            for (int o = 0; o < Conf.GROUPS; o++) {
                if (o == grp) continue;
                final int other = o;
                p.add("套用到「" + Conf.GROUP_NAMES[o] + "」", "圓角半徑除外").ok = () -> {
                    float keep = conf.glass[other][Conf.G_RADIUS];
                    System.arraycopy(v, 0, conf.glass[other], 0, Conf.G_COUNT);
                    conf.glass[other][Conf.G_RADIUS] = keep;
                };
            }
            p.add("恢復預設", null).ok = () -> {
                System.arraycopy(Conf.glassDefaults(grp), 0, v, 0, Conf.G_COUNT);
                ui.refresh();
            };
        });
        page.previewDrawer = grp == Conf.DRAWER;
        return page;
    }

    private Launcher.Page hiddenApps() {
        return new Launcher.Page("顯示／隱藏 App", "隱藏的 App 不會出現在主畫面與抽屜", p -> {
            for (final Apps.App a : ui.apps) {
                Launcher.Row r = p.add(a.label, null);
                r.val = () -> conf.hidden.contains(a.pkg) ? "隱藏" : "顯示";
                r.adj = (dir, rep) -> {
                    if (!conf.hidden.remove(a.pkg)) conf.hidden.add(a.pkg);
                    conf.save();
                    ui.rebuildLists();
                };
            }
        });
    }

    private Launcher.Page cities() {
        Launcher.Page page = new Launcher.Page("地點", "天氣用的縣市", p -> {
            for (int i = 0; i < Weather.KEYS.length; i++) {
                final String key = Weather.KEYS[i];
                Launcher.Row r = p.add(Weather.NAMES[i], null);
                r.on = () -> conf.city.equals(key);
                r.ok = () -> {
                    conf.city = key;
                    conf.save();
                    ui.act.setCity(key);
                    ui.popPage();
                };
            }
        });
        page.sel = Weather.index(conf.city);
        return page;
    }

    /** 長按 App 的選單。 */
    Launcher.Page appMenu(final Apps.App a, final boolean fromDock) {
        return new Launcher.Page(a.label, a.tv ? null : "手機版 App：遙控器可能不好操作", p -> {
            p.add("開啟", null).ok = () -> {
                ui.closePanel();
                ui.act.launch(a.pkg, a.cls);
            };
            final int at = conf.dock.indexOf(a.pkg);
            if (at >= 0) {
                if (fromDock) {
                    Launcher.Row mv = p.add("移動位置", "左右鍵移動");
                    mv.val = () -> (conf.dock.indexOf(a.pkg) + 1) + " / " + conf.dock.size();
                    mv.adj = (dir, rep) -> {
                        int i = conf.dock.indexOf(a.pkg), j = i + dir;
                        if (i < 0 || j < 0 || j >= conf.dock.size()) return;
                        conf.dock.set(i, conf.dock.get(j));
                        conf.dock.set(j, a.pkg);
                        conf.save();
                        ui.rebuildLists();
                    };
                }
                p.add("從常用移除", null).ok = () -> {
                    conf.dock.remove(a.pkg);
                    conf.save();
                    ui.rebuildLists();
                    ui.closePanel();
                };
            } else if (conf.dock.size() < 7) {
                p.add("加入常用", null).ok = () -> {
                    conf.dock.add(a.pkg);
                    conf.save();
                    ui.rebuildLists();
                    ui.closePanel();
                };
            }
            p.add("從主畫面隱藏", "之後可在 設定 › 顯示／隱藏 App 找回來").ok = () -> {
                conf.hidden.add(a.pkg);
                conf.dock.remove(a.pkg);
                conf.save();
                ui.rebuildLists();
                ui.closePanel();
            };
            p.add("應用程式資訊", null).ok = () -> ui.act.appInfo(a.pkg);
            if (!a.system) p.add("解除安裝", null).ok = () -> {
                ui.closePanel();
                ui.act.uninstall(a.pkg);
            };
        });
    }

    // ---------------------------------------------------------------- 列的樣板

    interface Get {
        float get();
    }

    interface Set {
        void set(float v);
    }

    interface GetB {
        boolean get();
    }

    private static void slider(Launcher.Page p, String label, String hint, final Conf.Def d, final Get get, final Set set) {
        Launcher.Row r = p.add(label, hint);
        r.val = () -> d.text(get.get());
        r.adj = (dir, rep) -> set.set(d.step(get.get(), dir, rep));
        if (d.options == null) r.frac = () -> (get.get() - d.min) / (d.max - d.min);
    }

    private static void toggle(Launcher.Page p, String label, String hint, final GetB get, final Runnable flip) {
        Launcher.Row r = p.add(label, hint);
        r.val = () -> get.get() ? "開" : "關";
        r.adj = (dir, rep) -> flip.run();
    }
}
