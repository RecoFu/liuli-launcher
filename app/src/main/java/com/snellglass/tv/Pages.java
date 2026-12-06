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
            p.nav("背景樣式", null, () -> ui.open(bgStyle())).val = () -> Backdrop.NAMES[conf.bg];
            if (BgParams.PARS[conf.bg].length > 0) p.nav("背景參數", Backdrop.NAMES[conf.bg] + " 的細部調整", () -> ui.open(bgParams(conf.bg)));
            toggle(p, "自動色彩", "背景顏色跟著焦點上的 App", () -> conf.follow, () -> conf.follow = !conf.follow);
            slider(p, "背景色相", conf.follow ? "非 App 的項目用這個顏色" : null, new Conf.Def(null, null, 0f, 354f, 6f, 0), () -> conf.hue, v -> conf.hue = v);
            if (!conf.follow) slider(p, "背景飽和度", null, new Conf.Def(null, null, 0.05f, 0.62f, 0.03f, 2), () -> conf.sat, v -> conf.sat = v);
            slider(p, "背景流動", "0 = 靜止", new Conf.Def(null, null, 0f, 4f, 0.25f, 2), () -> conf.flow, v -> conf.flow = v);
            p.nav("玻璃樣式", "抽屜、按鈕、側邊設定各自一組", () -> ui.open(glassGroups()));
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
            for (int i = 0; i < Backdrop.COUNT; i++) {
                final int s = i;
                Launcher.Row r = p.add(Backdrop.NAMES[i], null);
                r.on = () -> (kept[0] ? conf.bg : before) == s;
                r.ok = () -> {
                    conf.bg = s;
                    kept[0] = true;
                    ui.popPage();
                };
            }
        });
        page.sel = before;
        page.onMove = () -> conf.bg = page.sel;
        page.onBack = () -> {
            if (!kept[0]) conf.bg = before;
        };
        return page;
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
