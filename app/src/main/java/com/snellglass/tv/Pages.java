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
            // 主畫面上看得到的東西
            p.nav("地點", null, () -> ui.open(cities())).val = () -> Weather.NAMES[Weather.index(conf.city)];
            p.nav("鄉鎮市區", null, () -> ui.open(towns())).val = () -> conf.town.isEmpty() ? "全區" : conf.town;
            p.nav("資訊列", "主畫面下方那一行：要顯示哪些類型、順序、自動輪播", () -> ui.open(carousel())).val = () -> !conf.bar ? "關" : conf.carList.length + " 個類型" + (conf.barAuto ? "・輪播" : "");
            p.nav("新聞", "各國公共媒體、事實查核；輪播、配圖、訂閱來源", () -> ui.open(news())).val = () -> conf.newsBar ? "開・" + Long.bitCount(conf.newsMask & News.ALL) + " 家" : "關";
            p.nav("簡潔模式", "閒置時只留時間與天氣", () -> ui.open(minimal())).val = () -> conf.idle <= 0 ? "手動" : IDLE.text(idleIndex());
            p.nav("訊號源", "HDMI、AV、電視", () -> ui.open(sources()));
            p.nav("顯示／隱藏 App", null, () -> ui.open(hiddenApps()));
            // 樣子
            p.nav("外觀", "背景、顏色、玻璃樣式", () -> ui.open(appearance()));
            p.nav("螢幕小時鐘", "看其他 App 時角落的時間", () -> ui.open(clock())).val = () -> conf.clockOn ? Conf.CORNERS[conf.clockCorner] + "・" + conf.clockSize + " sp" : "關";
            // 資訊
            p.nav("資訊頁", "氣象通、生活通、金融圈、藝文咖、技術宅、農民曆、天氣、新聞", () -> ui.open(info()));
            Launcher.Row qk = p.add("地震資訊", "地震時時鐘換成實測震度與氣象署報告（依地點）／TREM 為非官方資訊，以中央氣象署發布為準");
            qk.val = () -> Conf.QUAKES[conf.quake];
            qk.adj = (dir, rep) -> conf.quake = (conf.quake + (dir < 0 ? 2 : 1)) % 3;
            // 遙控器與系統
            p.nav("遙控器按鍵", !Keys.enabled(ui.act) ? "按鍵服務未啟用" : "改綁、防誤入原廠主畫面", () -> ui.open(keys())).val = () -> {
                int n = Keys.load(ui.act).size();
                return n == 0 ? "" : "已綁定 " + n + " 個";
            };
            p.nav("網路", null, () -> ui.act.openSettings(Settings.ACTION_WIFI_SETTINGS));
            p.nav("系統設定", null, () -> ui.act.openSettings(Settings.ACTION_SETTINGS));
            p.nav("進階", "效能、渲染解析度、預設主畫面", () -> ui.open(advanced()));
            p.nav("關於琉璃", null, () -> ui.open(about())).val = () -> ui.act.version();
        });
    }

    // ---------------------------------------------------------------- 資訊頁

    /** 八個全頁資訊都從這裡進：資訊列的五個類型（跟在資訊列按確定是同一頁），加上農民曆、天氣、新聞。 */
    Launcher.Page info() {
        return new Launcher.Page("資訊頁", "跟在主畫面資訊列按確定看到的是同一頁", p -> {
            p.nav("氣象通", "降雨、體感、特報、紫外線、日出日落、一週、全臺", () -> ui.openPanel(Geek.WEATHER)).val = () -> ui.now == null ? "" : ui.now.temp + "°";
            p.nav("生活通", "災防假、物價、油價、用電、水庫、統一發票", () -> ui.openPanel(Geek.LIFE)).val = () -> {
                ui.life.touch();
                Leave.Row[] lv = ui.life.leave;
                return lv == null ? "" : Leave.lines(lv, Weather.NAMES[Weather.index(conf.city)]) == null ? "" : "有縣市宣布災防假";
            };
            p.nav("金融圈", "台股、期貨、匯率、美股、加密貨幣", () -> ui.openPanel(Geek.FINANCE));
            p.nav("藝文咖", "展覽、演出、節慶活動、院線票房（依地點由近到遠）", () -> ui.openFull(ui.artsScreen));
            p.nav("技術宅", "CPU、畫面、記憶體、網路、系統", () -> ui.openPanel(Geek.GEEK));
            p.nav("農民曆", "月曆、宜忌、節氣", () -> ui.openFull(ui.calScreen)).val = () -> ui.alm.date;
            p.nav("天氣", "現在、逐時、一週", () -> ui.openFull(ui.wxScreen));
            p.nav("新聞", "各國公共媒體、事實查核", () -> ui.openFull(ui.newsScreen));
        });
    }

    // ---------------------------------------------------------------- 新聞

    /** 新聞的設定都在這一頁：總開關、輪播、新聞頁要顯示什麼、訂閱哪些來源。 */
    private Launcher.Page news() {
        return new Launcher.Page("新聞", "電視直接向各家讀取公開的 RSS，照原樣顯示並標明來源", p -> {
            toggle(p, "顯示新聞", "時鐘下方輪播標題；選行首的圖示進新聞頁。開著時會在背景先載入", () -> conf.newsBar, () -> conf.newsBar = !conf.newsBar);
            final Conf.Def nd = new Conf.Def(null, null, "2 秒", "3 秒", "5 秒", "8 秒", "10 秒", "15 秒", "30 秒");
            final int[] ns = {2, 3, 5, 8, 10, 15, 30};
            Launcher.Row nm = p.add("輪播方式", "照標題長度決定停多久，或每一則停一樣久");
            nm.val = () -> conf.newsDyn ? "動態調整" : "固定循環";
            nm.adj = (dir, rep) -> {
                conf.newsDyn = !conf.newsDyn;
                ui.refresh();
            };
            if (conf.newsDyn) {
                Launcher.Row nx = p.add("最長", "標題排滿一整行時停幾秒");
                nx.val = () -> conf.newsMax + " 秒";
                nx.adj = (dir, rep) -> conf.newsMax = Math.max(conf.newsMin, Math.min(30, conf.newsMax + dir));
                Launcher.Row nn = p.add("最短", "標題很短時至少停幾秒");
                nn.val = () -> conf.newsMin + " 秒";
                nn.adj = (dir, rep) -> conf.newsMin = Math.max(1, Math.min(conf.newsMax, conf.newsMin + dir));
            } else {
                Launcher.Row nr = p.add("輪播間隔", "主畫面每隔多久換下一則");
                nr.val = () -> nd.text(newsIndex(ns));
                nr.adj = (dir, rep) -> conf.newsSec = ns[Math.round(nd.step(newsIndex(ns), dir, rep))];
            }
            toggle(p, "顯示配圖", "來源有附圖才有；連結失效或不是圖片的不顯示", () -> conf.newsPic, () -> conf.newsPic = !conf.newsPic);
            toggle(p, "顯示時間與作者", "來源有提供才有", () -> conf.newsMeta, () -> conf.newsMeta = !conf.newsMeta);
            toggle(p, "簡體轉成繁體", "只轉字形，不改用語；關掉就照原文顯示簡體", () -> conf.newsS2t, () -> conf.newsS2t = !conf.newsS2t);
            p.nav("中文來源", "預設全部訂閱", () -> ui.open(newsSources("中文來源", 0))).val = () -> newsCount(0);
            p.nav("英文來源", "各國公共媒體與查核單位的英文版；預設不訂閱", () -> ui.open(newsSources("英文來源", 1))).val = () -> newsCount(1);
            p.nav("各國語言來源", "日文、韓文、德文、法文；預設不訂閱", () -> ui.open(newsSources("各國語言來源", 2))).val = () -> newsCount(2);
        });
    }

    /** 0＝中文、1＝英文、2＝其他語言。 */
    private static int newsGroup(News.Src s) {
        return s.lang == News.ZH ? 0 : "English".equals(s.lang) ? 1 : 2;
    }

    private String newsCount(int group) {
        int on = 0, all = 0;
        for (int i = 0; i < News.SRC.length; i++) {
            if (newsGroup(News.SRC[i]) != group) continue;
            all++;
            if ((conf.newsMask >> i & 1) != 0) on++;
        }
        return on + "／" + all;
    }

    private Launcher.Page newsSources(String title, int group) {
        return new Launcher.Page(title, "左右鍵或確定切換訂閱；沒訂閱的不會連線", p -> {
            for (int i = 0; i < News.SRC.length; i++) {
                final News.Src s = News.SRC[i];
                if (newsGroup(s) != group) continue;
                final long bit = 1L << i;
                toggle(p, s.country + "・" + s.name, (group == 2 ? s.lang + "・" : "") + s.kind, () -> (conf.newsMask & bit) != 0, () -> {
                    conf.newsMask ^= bit;
                    conf.save();
                });
            }
        });
    }

    private int newsIndex(int[] ns) {
        for (int i = 0; i < ns.length; i++) if (ns[i] == conf.newsSec) return i;
        return 0;       // 2 秒
    }

    /** 災防假：每個縣市一列，內容是公告頁的原文（不縮寫）；設定的縣市排第一。 */
    private Launcher.Page leave() {
        return new Launcher.Page("災防假", "天然災害停止上班上課。各縣市隨時可能更改，以各縣市政府宣布為準", p -> {
            ui.life.touch();
            Leave.Row[] lv = ui.life.leave;
            String home = Weather.NAMES[Weather.index(conf.city)];
            if (lv == null) {
                p.add("讀取中…", "資料來自行政院人事行政總處的公告頁");
                return;
            }
            p.add(lv.length == 0 ? "目前沒有停班停課訊息" : "公告頁更新時間", "行政院人事行政總處").val = () -> ui.life.leaveAt;
            for (int pass = 0; pass < 2; pass++) {
                for (Leave.Row r : lv) {
                    if (r.city.replace('台', '臺').equals(home) != (pass == 0)) continue;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < r.text.size(); i++)
                        sb.append(sb.length() > 0 ? "　" : "").append(r.area.get(i).isEmpty() ? "" : r.area.get(i) + "：").append(r.text.get(i));
                    p.add(r.city + (pass == 0 ? "（你的地點）" : ""), sb.toString());
                }
            }
        });
    }

    private static final Conf.Def CAR = new Conf.Def(null, null, "2 秒", "3 秒", "5 秒", "10 秒", "20 秒", "30 秒", "1 分鐘", "2 分鐘", "5 分鐘");
    private static final int[] CAR_SEC = {2, 3, 5, 10, 20, 30, 60, 120, 300};

    private static int find(int[] a, int v) {
        for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
        return -1;
    }

    /**
     * 資訊列：開關、自動輪播、五個類型的順序與開關。
     * 在一個類型上按確定＝拿起來：上下改位置、左右開或關（關掉的留在原位），再按確定或返回＝放好。
     */
    private Launcher.Page carousel() {
        final Launcher.Page[] self = new Launcher.Page[1];
        final int[] held = {0};
        self[0] = new Launcher.Page("資訊列", "在類型上按確定後：上下改順序、左右開或關，再按確定放好", p -> {
            Launcher.Row use = p.add("顯示資訊列", "主畫面下方的一行資訊卡；焦點移到它上面時左右換類型、確定進詳細頁");
            use.val = () -> conf.bar ? "開" : "關";
            use.adj = (dir, rep) -> {
                conf.bar = !conf.bar;
                conf.save();
            };
            Launcher.Row au = p.add("自動輪播", "沒在操作時每隔一段時間換下一個類型");
            au.val = () -> conf.barAuto ? "開" : "關";
            au.adj = (dir, rep) -> {
                conf.barAuto = !conf.barAuto;
                conf.save();
            };
            Launcher.Row cr = p.add("輪播間隔", "每隔多久換下一個");
            cr.val = () -> CAR.text(carouselIndex(CAR_SEC));
            cr.adj = (dir, rep) -> conf.carousel = CAR_SEC[Math.round(CAR.step(carouselIndex(CAR_SEC), dir, rep))];
            final int base = p.rows.size();
            if (self[0] != null && self[0].grab == null) held[0] = 0;
            for (final int m : conf.barOrder) {
                final boolean on = (conf.barOff >> m & 1) == 0;
                Launcher.Row r = p.add((held[0] == m ? "↕ " : "") + Conf.MODES[m], THEME_HINT[find(Conf.THEMES_HINT, m)]);
                r.val = () -> held[0] == m ? (on ? "◀ 開 ▶" : "◀ 關 ▶") : on ? "開" : "關";
                r.ok = () -> {
                    if (held[0] == m) {
                        held[0] = 0;
                        self[0].grab = null;
                    } else {
                        held[0] = m;
                        self[0].grab = (dx, dy) -> {
                            int k = find(conf.barOrder, m);
                            if (dx != 0) conf.barOff ^= 1 << m;
                            else {
                                int to = k + dy;
                                if (to < 0 || to >= conf.barOrder.length) return;
                                int[] nl = conf.barOrder.clone();
                                nl[k] = nl[to];
                                nl[to] = m;
                                conf.barOrder = nl;
                                self[0].sel = base + to;
                            }
                            conf.barSync();
                            conf.mode = conf.barNext(conf.mode, 0);
                            conf.save();
                        };
                    }
                    ui.refresh();
                };
            }
        });
        return self[0];
    }

    private static final String[] THEME_HINT = {"CPU、GPU、記憶體、網路、系統", "加權、台指期、匯率與美股、開收盤、加密貨幣", "降雨、紫外線、日出日落、體感、特報",
            "災防假、物價、油價、用電、水庫、統一發票", "展覽、演出、節慶活動、院線票房"};

    private int carouselIndex(int[] cs) {
        for (int i = 0; i < cs.length; i++) if (cs[i] == conf.carousel) return i;
        return 2;       // 5 秒
    }

    // ---------------------------------------------------------------- 螢幕小時鐘

    /** 螢幕小時鐘：看其他 App 時角落的時間（由按鍵服務疊在最上層）。設定頁開著時主畫面上也顯示，方便預覽。 */
    private Launcher.Page clock() {
        ClockOverlay.preview = true;
        ClockOverlay.refresh();
        final Runnable apply = () -> conf.save();          // 存檔＝通知小時鐘重畫
        Launcher.Page page = new Launcher.Page("螢幕小時鐘", "看 Netflix、YouTube 時角落仍看得到時間；回到琉璃會自動隱藏", p -> {
            if (!Keys.enabled(ui.act)) p.nav("先啟用按鍵服務", "小時鐘由按鍵服務顯示在其他 App 上層", () -> ui.open(grant()));
            toggle(p, "顯示小時鐘", "每分鐘微移幾個像素，避免烙印", () -> conf.clockOn, () -> {
                conf.clockOn = !conf.clockOn;
                apply.run();
            });
            Launcher.Row c = p.add("位置", null);
            c.val = () -> Conf.CORNERS[conf.clockCorner];
            c.adj = (dir, rep) -> {
                conf.clockCorner = (conf.clockCorner + dir + 4) % 4;
                apply.run();
            };
            slider(p, "文字大小", "sp", new Conf.Def(null, null, 12f, 72f, 2f, 0), () -> conf.clockSize, v -> {
                conf.clockSize = Math.round(v);
                apply.run();
            });
            slider(p, "水平位移", "從角落往內（dp）", new Conf.Def(null, null, 0f, 480f, 4f, 0), () -> conf.clockX, v -> {
                conf.clockX = Math.round(v);
                apply.run();
            });
            slider(p, "垂直位移", "從角落往內（dp）", new Conf.Def(null, null, 0f, 270f, 4f, 0), () -> conf.clockY, v -> {
                conf.clockY = Math.round(v);
                apply.run();
            });
            Launcher.Row b = p.add("背景", "亮的畫面上半透明底比較好讀");
            b.val = () -> conf.clockBg == 1 ? "半透明底" : "只有陰影";
            b.adj = (dir, rep) -> {
                conf.clockBg = 1 - conf.clockBg;
                apply.run();
            };
            p.add("地震資訊", "照「設定 › 地震資訊」：搖晃中顯示實測震度，之後輪播氣象署報告").val = () -> Conf.QUAKES[conf.quake];
            p.add("恢復預設位置與大小", null).ok = () -> {
                conf.clockCorner = 2;
                conf.clockSize = 22;
                conf.clockX = 40;
                conf.clockY = 28;
                conf.clockBg = 0;
                apply.run();
                ui.refresh();
            };
        });
        page.onBack = () -> {
            ClockOverlay.preview = false;
            ClockOverlay.refresh();
        };
        return page;
    }

    // ---------------------------------------------------------------- 遙控器按鍵

    private static final String KEYS_TITLE = "遙控器按鍵";

    /** 遙控器按鍵：啟用服務、新增綁定（攔截一顆鍵 → 選按法 → 選功能）、已綁定清單、按鍵測試、主畫面保護。 */
    private Launcher.Page keys() {
        return new Launcher.Page(KEYS_TITLE, null, p -> {
            final boolean on = Keys.enabled(ui.act);
            p.sub = !on ? "按鍵服務：未啟用。改綁、防止回到原廠主畫面、螢幕小時鐘都需要它"
                    : KeyService.instance == null ? "按鍵服務：已啟用，正在啟動…" : "按鍵服務：已啟用";
            if (!on) p.nav("啟用按鍵服務", "第一步：自我授權，不需電腦", () -> ui.open(grant()));
            final int pend = Keys.pending(ui.act);
            p.nav("新增綁定", !on ? "需先啟用按鍵服務" : pend != 0 ? "已攔截：" + Keys.keyName(pend) + "，繼續設定" : "攔截一顆鍵 → 選按法 → 選功能", () -> {
                if (!on) ui.act.toast("請先啟用按鍵服務");
                else if (pend != 0) ui.open(capture());
                else learn();
            });
            final int n = Keys.load(ui.act).size();
            p.nav("已綁定的按鍵", null, () -> ui.open(bindings())).val = () -> n == 0 ? "還沒有" : n + " 個";
            p.nav("按鍵測試", "看看哪些鍵琉璃收得到", () -> {
                if (on) ui.open(keyTest());
                else ui.act.toast("請先啟用按鍵服務");
            });
            toggle(p, "防止回到原廠主畫面", "攔 Home 鍵；原廠主畫面跳出來就切回琉璃", () -> Keys.guardHome(ui.act), () -> Keys.setGuardHome(ui.act, !Keys.guardHome(ui.act)));
            if (!on) p.nav("用電腦啟用", "ADB 指令", () -> ui.open(note("用電腦啟用", "電視的無障礙選單不列第三方服務、也沒有開網路 ADB 時，可以從電腦執行：\n\n" + Keys.adbCommand(ui.act))));
        });
    }

    /** 回到「遙控器按鍵」那一頁（流程做完，把中間幾頁都收掉）。 */
    private void backToKeys() {
        while (ui.stack.size() > 1 && !KEYS_TITLE.equals(ui.stack.get(ui.stack.size() - 1).title)) ui.popPage();
    }

    /** 攔截一顆鍵：15 秒內按一下要改的鍵。 */
    private void learn() {
        if (KeyService.instance == null) {
            ui.act.toast("按鍵服務還在啟動，請過幾秒再試");
            return;
        }
        final Launcher.Page page = new Launcher.Page("按一下要改的鍵", "15 秒內按一下要改的那顆鍵。方向、確定、返回、音量、電源是基本鍵，不能改", p ->
                p.add("取消", null).ok = () -> ui.popPage());
        final KeyService.Listener l = code -> ui.act.gl(() -> {
            Keys.setPending(ui.act, code);          // 存起來：不小心離開再回來也還在
            if (!ui.stack.isEmpty() && ui.stack.get(ui.stack.size() - 1) == page) ui.popPage();
            ui.open(capture());
        });
        page.onBack = () -> {
            if (KeyService.learner == l) KeyService.learner = null;
        };
        KeyService.learner = l;
        ui.open(page);
        ui.act.later(15_000L, () -> {
            if (KeyService.learner != l) return;
            KeyService.learner = null;
            ui.act.gl(() -> {           // 15 秒都沒收到：說明原因，不要默默關掉
                if (ui.stack.isEmpty() || ui.stack.get(ui.stack.size() - 1) != page) return;
                ui.popPage();
                ui.open(new Launcher.Page("沒有收到按鍵", "那顆鍵可能由電視系統直接處理（常見於 Netflix、YouTube 等品牌鍵），琉璃收不到；或按鍵服務被系統停用了", p -> {
                    p.add("再試一次", null).ok = () -> {
                        ui.popPage();
                        learn();
                    };
                    p.add("按鍵測試", "看看哪些鍵收得到").ok = () -> {
                        ui.popPage();
                        ui.open(keyTest());
                    };
                    p.add("關閉", null).ok = () -> ui.popPage();
                }));
            });
        });
    }

    /** 已經攔到一顆鍵：下一步設定「按一下」或「按住半秒」，或重新攔截。 */
    private Launcher.Page capture() {
        final int code = Keys.pending(ui.act);
        return new Launcher.Page("已攔截：" + Keys.keyName(code), "選擇要設定哪一種按法（右邊是目前的設定）", p -> {
            p.nav("設定「按一下」", null, () -> ui.open(choose(code, false))).val = () -> Keys.label(Keys.find(ui.act, code, false));
            p.nav("設定「按住半秒」", null, () -> ui.open(choose(code, true))).val = () -> Keys.label(Keys.find(ui.act, code, true));
            p.add("重新攔截新的按鍵", null).ok = () -> {
                Keys.setPending(ui.act, 0);
                ui.popPage();
                learn();
            };
            p.add("清除，不設定了", null).ok = () -> {
                Keys.setPending(ui.act, 0);
                ui.popPage();
            };
        });
    }

    /** 存一條綁定（[action]＝null 刪除），說一聲，回到綁定清單。 */
    private void pick(int code, boolean hold, String action) {
        if (Keys.isProtected(code)) {
            ui.act.toast("這是基本鍵，不能改綁");
            return;
        }
        Keys.put(ui.act, code, hold, action);
        Keys.setPending(ui.act, 0);
        ui.act.toast(Keys.keyName(code) + "・" + Keys.pressName(hold) + " → " + Keys.label(action));
        backToKeys();
        ui.open(bindings());
    }

    private Launcher.Page group(final String title, final int code, final boolean hold, final String[] actions) {
        final String cur = Keys.find(ui.act, code, hold);
        return new Launcher.Page(title, Keys.keyName(code) + "・" + Keys.pressName(hold), p -> {
            for (final String a : actions) {
                Launcher.Row r = p.add(Keys.label(a), null);
                r.on = () -> a.equals(cur);
                r.ok = () -> pick(code, hold, a);
            }
        });
    }

    /** 這顆鍵（這種按法）要做什麼。 */
    private Launcher.Page choose(final int code, final boolean hold) {
        final String cur = Keys.find(ui.act, code, hold);
        final String title = Keys.keyName(code) + "・" + Keys.pressName(hold);
        return new Launcher.Page(title, hold ? "只設「按住半秒」時，這顆鍵按一下會失去原本的功能（琉璃攔下後沒辦法把原本的按鍵送回去）" : "目前：" + Keys.label(cur), p -> {
            p.nav("開啟 App…", "從清單選一個", () -> ui.open(new Launcher.Page("開啟哪個 App", title, q -> {
                for (final Apps.App a : ui.apps) {
                    Launcher.Row r = q.add(a.label, a.tv ? null : "手機版");
                    r.on = () -> cur != null && cur.startsWith("app:") && Keys.head(cur).equals(a.pkg);
                    r.ok = () -> pick(code, hold, "app:" + a.pkg + "|" + a.label);
                }
            })));
            p.nav("訊號源…", ui.sources.isEmpty() ? "訊號源選單" : "指定 HDMI 等", () -> {
                String[] acts = new String[ui.sources.size() + 1];
                acts[0] = "inputs";
                for (int i = 0; i < ui.sources.size(); i++) acts[i + 1] = "source:" + ui.sources.get(i)[0] + "|" + ui.sources.get(i)[1];
                ui.open(group("訊號源", code, hold, acts));
            });
            p.nav("音量…", "加大、減小、靜音", () -> ui.open(group("音量", code, hold, Keys.VOLUME)));
            p.nav("媒體播放…", "播放／暫停、快轉…", () -> {
                String[] acts = new String[Keys.MEDIA.length];
                for (int i = 0; i < acts.length; i++) acts[i] = "media:" + Keys.MEDIA[i];
                ui.open(group("媒體播放", code, hold, acts));
            });
            p.nav("琉璃功能…", "主畫面、所有 App、月曆…", () -> ui.open(group("琉璃功能", code, hold, Keys.LIULI)));
            p.nav("系統功能…", "返回、通知、語音助理…", () -> ui.open(group("系統功能", code, hold, Keys.SYSTEM)));
            Launcher.Row blk = p.add("停用這顆鍵", "按了沒有反應");
            blk.on = () -> "block".equals(cur);
            blk.ok = () -> pick(code, hold, "block");
            if (cur != null) p.add("還原成原本的功能", "刪除這個綁定").ok = () -> pick(code, hold, null);
        });
    }

    /** 已綁定的按鍵：每一條都能修改或刪除。 */
    private Launcher.Page bindings() {
        return new Launcher.Page("已綁定的按鍵", "按確定可以修改或刪除", p -> {
            final java.util.List<Keys.Rule> rules = Keys.load(ui.act);
            if (rules.isEmpty()) p.add("還沒有任何綁定", "回上一頁按「新增綁定」開始");
            for (final Keys.Rule r : rules) {
                final String title = Keys.keyName(r.code) + "・" + Keys.pressName(r.hold);
                p.nav(title, Keys.label(r.action), () -> ui.open(new Launcher.Page(title, "目前：" + Keys.label(r.action), q -> {
                    q.nav("改成其他動作", null, () -> ui.open(choose(r.code, r.hold)));
                    q.add("刪除這個綁定", "這顆鍵恢復原本的功能").ok = () -> pick(r.code, r.hold, null);
                })));
            }
            if (rules.size() > 1) p.nav("全部刪除", null, () -> ui.open(new Launcher.Page("刪除全部 " + rules.size() + " 個綁定？", "所有按鍵都會恢復原本的功能", q -> {
                q.add("全部刪除", null).ok = () -> {
                    Keys.clear(ui.act);
                    ui.act.toast("已刪除全部綁定");
                    backToKeys();
                    ui.open(bindings());
                };
                q.add("取消", null).ok = () -> ui.popPage();
            })));
        });
    }

    private String lastKey = "（還沒按）";

    /** 按鍵測試：按任何鍵，顯示琉璃收到了什麼（收不到＝電視系統直接處理，無法改綁）。 */
    private Launcher.Page keyTest() {
        lastKey = "（還沒按）";
        final KeyService.Listener l = code -> ui.act.gl(() -> {
            lastKey = Keys.keyName(code);
            ui.refresh();
        });
        KeyService.monitor = l;
        Launcher.Page page = new Launcher.Page("按鍵測試", "按遙控器上的任何鍵。按了沒有變化＝這顆鍵由電視系統直接處理，琉璃收不到。按返回結束", p ->
                p.add("收到的按鍵", null).val = () -> lastKey);
        page.onBack = () -> {
            if (KeyService.monitor == l) KeyService.monitor = null;
        };
        return page;
    }

    private boolean adbBusy;

    private void adbResult(Adb.Result r, String okText, Runnable then) {
        adbBusy = false;
        if (r.code == Adb.OK) {
            ui.act.toast(okText);
            if (then != null) then.run();
        } else if (r.code == Adb.NEED_AUTH) ui.act.toast("請在電視上按「一律允許」後，再按一次開始");
        else if (r.code == Adb.NO_CONNECT) ui.act.toast("連不上本機 ADB，請確認已開啟網路 ADB 偵錯（" + r.detail + "）");
        else ui.act.toast("失敗：" + r.detail);
    }

    /** 自我授權：透過電視自己的網路 ADB 啟用按鍵服務（很多電視沒有無障礙設定選單）。只在使用者按下「開始」時才連線。 */
    private Launcher.Page grant() {
        return new Launcher.Page("自我授權啟用", "第一次電視會跳出「允許偵錯？」，請選「一律允許」再回來按一次。需先在開發人員選項開啟網路 ADB 偵錯", p -> {
            p.add("開始（連線本機 ADB）", null).ok = () -> {
                if (adbBusy) return;
                adbBusy = true;
                ui.act.toast("連線中…請注意電視是否跳出授權對話框");
                new Thread(() -> {
                    final Adb.Result r = Adb.enableKeys(ui.act);
                    ui.act.gl(() -> adbResult(r, "已啟用按鍵服務", () -> {
                        ui.popPage();
                        ui.refresh();
                    }));
                }, "adb").start();
            };
            p.add("改用無障礙設定", "到系統的無障礙選單自己打開").ok = () -> {
                ui.closePanel();
                ui.act.openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            };
        });
    }

    /** 效能最佳化：透過本機 ADB 把琉璃預先編譯成機器碼（弱處理器的電視差最多）。 */
    private Launcher.Page perf() {
        return new Launcher.Page("效能最佳化", "把琉璃預先編譯成機器碼，第一次開面板、抽屜不再頓一下。約 10 秒，完成後自動重新啟動。需要網路 ADB 偵錯", p -> {
            p.add("開始最佳化", null).ok = () -> {
                if (adbBusy) return;
                adbBusy = true;
                ui.act.toast("編譯中…約 10 秒，請稍候");
                new Thread(() -> {
                    final Adb.Result r = Adb.compileSelf(ui.act);
                    ui.act.gl(() -> adbResult(r, "完成，重新啟動中", () -> ui.act.later(800L, () -> ui.act.restartSelf())));
                }, "adb").start();
            };
            p.add("技術宅儀表的 CPU 讀數", Adb.allowed(ui.act) ? "已允許本機 ADB：讀真正的使用率" : "允許本機 ADB 後改讀真正的使用率（現在用頻率估）");
        });
    }

    /** 除錯入口：直接開某一頁。 */
    Launcher.Page byName(String name) {
        return "about".equals(name) ? about() : "advanced".equals(name) ? advanced() : "licenses".equals(name) ? licenses()
                : "appearance".equals(name) ? appearance() : "minimalpage".equals(name) ? minimal() : "texture".equals(name) ? texture()
                : "frame".equals(name) ? frame() : "glass".equals(name) ? glass(Conf.SIDE) : "sources".equals(name) ? sources() : "sourcepick".equals(name) ? sourcePick() : "clock".equals(name) ? clock()
                : "keys".equals(name) ? keys() : "grant".equals(name) ? grant() : "perf".equals(name) ? perf() : "bindings".equals(name) ? bindings()
                : "newspage".equals(name) ? news() : "carousel".equals(name) ? carousel() : "system".equals(name) ? system() : "leave".equals(name) ? leave() : "info".equals(name) ? info() : "newsen".equals(name) ? newsSources("英文來源", 1) : "choose".equals(name) ? choose(android.view.KeyEvent.KEYCODE_PROG_RED, false) : root();
    }

    /** 進階：不常用、偏技術的項目。 */
    private Launcher.Page advanced() {
        return new Launcher.Page("進階", "不常用、偏技術的項目", p -> {
            p.nav("效能最佳化", "預先編譯成機器碼，操作更順", () -> ui.open(perf()));
            Conf.Def q = new Conf.Def(null, null, "100%", "75%", "50%");
            Launcher.Row r = p.add("渲染解析度", "電視跑不順時調低");
            r.val = () -> q.text(conf.quality);
            r.adj = (dir, rep) -> {
                conf.quality = Math.round(q.step(conf.quality, dir, rep));
                ui.act.applyQuality(conf.quality);
            };
            p.add("預設主畫面", "開啟系統的主畫面應用程式設定").ok = () -> {
                ui.closePanel();
                ui.act.homeSettings();
            };
            p.add("重新整理 App 清單", "安裝或移除 App 後清單沒更新時用").ok = () -> ui.act.reloadApps();
        });
    }

    static final String PROJECT_URL = "https://github.com/candy999/liuli-launcher";
    private boolean[][] qr;

    /** 關於琉璃：版本、專案網址的 QR code（用手機掃描打開專案頁面）、授權。 */
    private Launcher.Page about() {
        Launcher.Page page = new Launcher.Page("關於琉璃", "琉璃 Launcher：給 Google TV／Android TV 的主畫面。", p -> {
            // 軟體更新只有這一列：檢查、下載進度、有新版、交給系統安裝、失敗重試，全部在這裡按確定
            Launcher.Row up = p.add(Updater.title(), Updater.subtitle(ui.act, ui.act.version()));
            up.val = Updater::hint;
            up.ok = () -> {
                Updater.press(ui.act);
                ui.refresh();
            };
            p.add("專案網址", "github.com/candy999/liuli-launcher");
            p.add("授權", "MIT・開源");
            p.nav("第三方授權與資料來源", "Paper Shaders、Subframe、lunar、天氣與行情來源", () -> ui.open(licenses()));
        });
        page.head = 132f;
        page.live = true;          // 下載進度、安裝狀態每秒更新
        page.painter = (c, l) -> {
            if (qr == null) qr = Qr.encode(PROJECT_URL);
            if (qr == null) return;
            // QR code：白底圓角方塊，每個模組對齊到整數像素（邊緣銳利才好掃）
            final float u = l.u, x0 = 24f * u, y0 = 84f * u, side = 120f * u, pad = 8f * u;
            android.graphics.Paint q = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            q.setColor(0xFFFFFFFF);
            c.drawRoundRect(new android.graphics.RectF(x0, y0, x0 + side, y0 + side), 12f * u, 12f * u, q);
            int n = qr.length, cell = (int) Math.floor((side - 2f * pad) / n);
            float ox = Math.round(x0 + (side - cell * n) * 0.5f), oy = Math.round(y0 + (side - cell * n) * 0.5f);
            q.setAntiAlias(false);
            q.setColor(0xFF111318);
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (qr[y][x]) c.drawRect(ox + x * cell, oy + y * cell, ox + (x + 1) * cell, oy + (y + 1) * cell, q);
            l.ct(c, "用手機掃描", 160f, 110f, 15f, 0, 0xFFFFFFFF, android.graphics.Paint.Align.LEFT, 0f);
            l.ct(c, "打開專案頁面", 160f, 132f, 15f, 0, 0xFFFFFFFF, android.graphics.Paint.Align.LEFT, 0f);
            l.ct(c, "原始碼、說明、問題回報", 160f, 162f, 11.5f, 0, 0x8CFFFFFF, android.graphics.Paint.Align.LEFT, 0f);
        };
        return page;
    }

    /** 第三方授權與資料來源。授權全文在 assets/licenses，按確定可以整篇讀。 */
    private Launcher.Page licenses() {
        return new Launcher.Page("第三方授權", "琉璃本身是 MIT 授權；以下是參照的開源專案與資料來源。", p -> {
            p.nav("Paper Shaders", "Apache License 2.0・github.com/paper-design/shaders", () -> ui.open(reader("Paper Shaders 授權", "licenses/paper-shaders-LICENSE.txt")));
            p.add("Powered by Paper Shaders", "https://shaders.paper.design");
            p.nav("Paper 參照的部分", "網格漸層、色塊雜訊、扭曲色帶、神經網紋、點陣軌道、細胞鑲嵌、融球", () -> ui.open(note("Paper 參照的部分",
                    "「網格漸層」「色塊雜訊」「扭曲色帶」「神經網紋」「點陣軌道」「細胞鑲嵌」「融球」這幾個背景的外觀參照 Paper Shaders。\n\n"
                            + "做法是琉璃自己的：形狀、顏色與動畫在 CPU 用全精度算成頂點，顯示晶片只做內插與貼圖（OpenGL ES 2.0）；顏色跟著主畫面的主色。\n\n"
                            + "Paper Shaders 以 Apache License 2.0 授權，全文附在 App 裡（上一頁的「Paper Shaders」）。")));
            p.nav("Subframe", "MIT License・aurora-curtain、truchet-ribbon", () -> ui.open(reader("Subframe 授權", "licenses/subframe-LICENSE.txt")));
            p.nav("Subframe 參照的部分", "極光簾、特魯謝緞帶", () -> ui.open(note("Subframe 參照的部分",
                    "「極光簾」背景的樣子參照 Subframe 的 aurora-curtain；「特魯謝緞帶」緞帶的外緣、亮面與細線參照 truchet-ribbon。\n\n"
                            + "兩個都改成在 CPU 算頂點、顏色跟著主色。Subframe 以 MIT License 授權（Copyright (c) 2026 Subframe）。")));
            p.nav("lunar", "MIT License・github.com/6tail/lunar-java", () -> ui.open(reader("lunar 授權", "licenses/lunar-LICENSE.txt")));
            p.nav("新聞來源", "各國公共媒體、通訊社、事實查核單位", () -> {
                StringBuilder sb = new StringBuilder("新聞由這台電視直接向各家讀取公開的 RSS，琉璃不經手、不儲存、不轉發；標題、摘要、配圖的著作權屬於各來源，照原樣顯示並標明來源，"
                        + "只有簡體原文會轉成繁體字形（可在「設定 → 新聞」關閉）。看全文請掃 QR code 到原網站。不想看的來源可以在「設定 → 新聞」一家一家關掉。\n\n");
                for (News.Src s : News.SRC) sb.append(s.country).append("・").append(s.name).append("（").append(s.lang == News.ZH ? "" : s.lang + "・").append(s.kind).append("）\n");
                ui.open(note("新聞來源", sb.toString()));
            });
            p.nav("資料來源", "天氣、警特報、地震、行情", () -> ui.open(note("資料來源",
                    "天氣、空氣品質：Open-Meteo（open-meteo.com，CC BY 4.0）。\n\n"
                            + "警特報：國家災害防救科技中心（NCDR）民生示警公開資料平台，內容來自中央氣象署等發布單位。\n\n"
                            + "地震：實測震度來自 ExpTech Studio 的 TREM 臺灣即時地震監測，屬非官方資訊；地震報告來自中央氣象署。"
                            + "琉璃只顯示觀測與報告，不推算預計震度、不做抵達倒數；一切以中央氣象署發布為準。\n\n"
                            + "臺股：臺灣證券交易所（加權指數、除權息、休市日）、臺灣期貨交易所（臺指期）。\n\n"
                            + "三大法人、類股指數、成交量排行：臺灣證券交易所。\n\n"
                            + "加密貨幣：CoinGecko；恐懼與貪婪指數來自 alternative.me。\n\n"
                            + "美股、匯率、黃金、原油與各區間走勢：Yahoo Finance。\n\n"
                            + "行情可能延遲或中斷，僅供參考，不構成投資建議。\n\n"
                            + "生活通：油價來自台灣中油的牌價；用電來自台灣電力公司的今日電力資訊；統一發票中獎號碼來自財政部；"
                            + "物價：蔬菜、水果的批發價來自農業部農產品批發市場交易行情站（台北第一果菜批發市場）；毛豬、雞、鴨、牛、羊的產地與拍賣價來自中央畜產會畜產行情資訊網；"
                            + "魚蝦的批發價來自漁業署（台北魚市場）；雞蛋產地價來自農業部開放資料；黃豆、玉米、小麥、糖、咖啡豆是 Yahoo Finance 的國際期貨報價。"
                            + "都是批發、產地或拍賣的價格，不是零售價；每天只讀一次，歷史存在這台電視裡。\n\n"
                            + "災防假（天然災害停止上班上課）來自行政院人事行政總處的公告頁，各縣市隨時可能更改，以各縣市政府宣布為準。\n\n"
                            + "油價歷史來自台灣中油；備轉容量、發電結構、各區供需來自台灣電力公司的開放資料；"
                            + "水庫蓄水來自國家災害防救科技中心，讀不到時改用 TaiwanStat（water.taiwanstat.com，CC BY-NC-SA 4.0）整理的水利署資料；"
                            + "各鄉鎮對應哪座水庫是依台灣自來水公司供水系統範圍與水利署公開說明整理的，僅供參考。\n\n"
                            + "鄉鎮市區的位置：中華郵政「3 碼郵遞區號與行政區中心點經緯度對照表」（政府資料開放授權）。\n\n"
                            + "藝文咖與藝文頁：展覽、演出來自文化部藝文活動開放資料；節慶與地方活動來自交通部觀光署；"
                            + "院線票房來自國家電影及視聽文化中心（統計到上週日）。活動內容以主辦單位公告為準。")));
        });
    }

    /** 整篇文字的頁（授權全文）：上下鍵捲動、左右鍵翻頁。 */
    private Launcher.Page reader(String title, String asset) {
        // 授權檔每 80 個字就斷行，面板比較窄：同一段的行接回去，交給排版自己折行
        String t = ui.act.assetText(asset).replace("\r", "").replaceAll("(?<!\\n)\\n(?!\\n)[ \\t]*", " ").replaceAll("(?m)^[ \\t]+", "").replaceAll("[ \\t]{2,}", " ");
        return note(title, t);
    }

    private Launcher.Page note(String title, final String text) {
        final int[] scroll = {0};
        final Object[] cache = {null, 0f};          // 排好版的文字、排版時的 u
        final Launcher.Page page = new Launcher.Page(title, "上下鍵捲動　左右鍵翻頁　返回：關閉", p -> {
        });
        final float top = 82f, bottom = Launcher.PH - 18f;
        page.painter = (c, l) -> {
            final float u = l.u;
            if (cache[0] == null || (Float) cache[1] != u) {
                android.text.TextPaint tp = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                tp.setTypeface(l.faces[0]);
                tp.setTextSize(12f * u);
                tp.setColor(0xE6FFFFFF);
                cache[0] = new android.text.StaticLayout(text, tp, Math.round((Launcher.PW - 48f) * u), android.text.Layout.Alignment.ALIGN_NORMAL, 1.25f, 0f, false);
                cache[1] = u;
            }
            android.text.StaticLayout sl = (android.text.StaticLayout) cache[0];
            int view = Math.round((bottom - top) * u), max = Math.max(0, sl.getHeight() - view);
            scroll[0] = Math.max(0, Math.min(max, scroll[0]));
            c.save();
            c.clipRect(0f, top * u, Launcher.PW * u, bottom * u);
            c.translate(24f * u, top * u - scroll[0]);
            sl.draw(c);
            c.restore();
            if (max > 0) {          // 右邊一條細細的位置指示
                android.graphics.Paint q = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                float h = view * (float) view / sl.getHeight(), y = top * u + (view - h) * scroll[0] / (float) max, x = (Launcher.PW - 12f) * u;
                q.setColor(0x59FFFFFF);
                c.drawRoundRect(new android.graphics.RectF(x, y, x + 2f * u, y + h), u, u, q);
            }
        };
        page.dir = (d, rep) -> {
            // 上下（±12）一次三行，左右（±1）一次一頁；按確定（0）也往下翻一頁
            float step = Math.abs(d) >= 12 ? Math.signum(d) * 48f : d == 0 ? 330f : d * 330f;
            scroll[0] = Math.max(0, scroll[0] + Math.round(step * ui.u));
        };
        return page;
    }

    private Launcher.Page appearance() {
        return new Launcher.Page("外觀", null, p -> {
            p.bright = true;
            // 背景：樣式、它的參數與時刻、流動、質感
            p.nav("背景樣式", null, () -> ui.open(bgStyle())).val = () -> (conf.bgRandom ? "隨機・" : "") + Backdrop.NAMES[conf.bg];
            if (BgParams.PARS[conf.bg].length > 0) p.nav("背景參數", Backdrop.NAMES[conf.bg] + " 的細部調整", () -> ui.open(bgParams(conf.bg)));
            p.nav("時光", "會隨時間變化的背景用的時刻", () -> ui.open(timeOfDay())).val = () -> conf.timeFixed < 0 ? "實時" : clock(conf.timeFixed);
            slider(p, "背景流動", "0 = 靜止", new Conf.Def(null, null, 0f, 4f, 0.25f, 2), () -> conf.flow, v -> conf.flow = v);
            p.nav("背景質感", "背景模糊、細緻噪點", () -> ui.open(texture())).val = () -> {
                String t = (conf.bgBlur > 0 ? "模糊 " + conf.bgBlur : "") + (conf.bgBlur > 0 && conf.grain > 0 ? "・" : "") + (conf.grain > 0 ? "噪點 " + Conf.GRAINS[conf.grain] : "");
                return t.isEmpty() ? "關" : t;
            };
            // 顏色
            toggle(p, "自動色彩", "背景顏色跟著焦點上的 App", () -> conf.follow, () -> conf.follow = !conf.follow);
            p.nav("背景顏色", conf.follow ? "選了就固定用這個顏色（自動色彩會關掉）" : "色盤：色相與鮮豔度", () -> {
                final boolean was = conf.follow;
                final float h0 = conf.hue, s0 = conf.sat;
                conf.follow = false;         // 選顏色＝要固定顏色（預覽也才看得到）
                final Launcher.Page pk = picker("背景顏色", 0.05f, 0.62f, true, () -> conf.hue, () -> conf.sat, (h, sv) -> {
                    conf.hue = h;
                    conf.sat = sv;
                });
                final Runnable undo = pk.onBack;
                pk.onBack = () -> {
                    undo.run();
                    if (conf.hue == h0 && conf.sat == s0) conf.follow = was;      // 取消（或沒有改）：自動色彩維持原樣
                };
                ui.open(pk);
            }).val = () -> "色相 " + Math.round(conf.hue) + "°";
            // 玻璃與邊框
            p.nav("玻璃樣式", "抽屜、按鈕、側邊設定各自一組", () -> ui.open(glassGroups()));
            p.nav("邊框", "畫面黑框、圓角、往內漸變", () -> ui.open(frame())).val = () ->
                    conf.frameT == 0 && conf.frameR == 0 && conf.frameF == 0 ? "關" : "粗 " + conf.frameT + "・圓 " + conf.frameR + "・漸 " + conf.frameF;
        });
    }

    /** 背景質感：背景模糊（越強背景的圖越小，反而越省）、細緻噪點（原生解析度的幾個色階，打散色帶）。 */
    private Launcher.Page texture() {
        return new Launcher.Page("背景質感", "左右鍵調整，即時預覽", p -> {
            p.bright = true;
            final int n = Conf.BLUR_SIGMA.length;
            Launcher.Row b = p.add("背景模糊", "整個背景變柔；越強越省效能");
            b.val = () -> conf.bgBlur == 0 ? "關" : conf.bgBlur + "・σ " + Math.round(Conf.BLUR_SIGMA[conf.bgBlur]) + " px";
            b.frac = () -> conf.bgBlur / (float) (n - 1);
            b.adj = (dir, rep) -> conf.bgBlur = rep > 0 ? Math.max(0, Math.min(n - 1, conf.bgBlur + dir)) : (conf.bgBlur + dir + n) % n;
            Launcher.Row g = p.add("細緻噪點", "補上 1～3 個色階的顆粒，漸層不會一圈一圈斷開");
            g.val = () -> conf.grain == 0 ? "關" : Conf.GRAINS[conf.grain] + "・" + conf.grain + " 階";
            g.adj = (dir, rep) -> conf.grain = (conf.grain + dir + Conf.GRAINS.length) % Conf.GRAINS.length;
            p.add("全部關閉", null).ok = () -> {
                conf.bgBlur = 0;
                conf.grain = 0;
                ui.refresh();
            };
        });
    }

    /** 邊框：像電視邊框／暗角。蓋在背景與常用列上，不遮時鐘、天氣這些固定的介面。 */
    private Launcher.Page frame() {
        return new Launcher.Page("邊框", "黑框蓋在背景與常用列上，不遮時鐘與天氣", p -> {
            p.bright = true;
            slider(p, "黑框粗細", "四邊留黑（0 = 不內縮，只有圓角）", new Conf.Def(null, null, 0f, 120f, 1f, 0), () -> conf.frameT, v -> conf.frameT = Math.round(v));
            slider(p, "圓角半徑", "黑框內側四個角修圓", new Conf.Def(null, null, 0f, 200f, 2f, 0), () -> conf.frameR, v -> conf.frameR = Math.round(v));
            slider(p, "漸變範圍", "從黑框往內漸漸變透明的寬度", new Conf.Def(null, null, 0f, 240f, 4f, 0), () -> conf.frameF, v -> conf.frameF = Math.round(v));
            p.add("全部關閉", null).ok = () -> {
                conf.frameT = conf.frameR = conf.frameF = 0;
                ui.refresh();
            };
        });
    }

    interface Pick {
        void set(float hue, float sat);
    }

    private static int hsl(float h, float sat, float l, int alpha) {
        h = ((h % 360f) + 360f) % 360f;
        float c = (1f - Math.abs(2f * l - 1f)) * sat, x = c * (1f - Math.abs((h / 60f) % 2f - 1f)), m = l - c * 0.5f;
        float r = h < 60f ? c : h < 120f ? x : h < 240f ? 0f : h < 300f ? x : c;
        float g = h < 60f ? x : h < 180f ? c : h < 240f ? x : 0f;
        float b = h < 120f ? 0f : h < 180f ? x : h < 300f ? c : x;
        return alpha << 24 | Math.round((r + m) * 255f) << 16 | Math.round((g + m) * 255f) << 8 | Math.round((b + m) * 255f);
    }

    /**
     * 二維色盤：左右是色相（一圈 360°）、上下是鮮豔度（上面最鮮豔、下面接近灰）。方向鍵移動游標，畫面即時跟著變；
     * 確定完成、返回取消（還原）。色盤與游標用 Canvas 畫進面板那張貼圖（按鍵時才重畫），顯示晶片只貼圖。
     * [bg]：選的是背景顏色（下面畫一張迷你桌面預覽）；否則畫一塊色票。
     */
    private Launcher.Page picker(String title, final float satMin, final float satMax, final boolean bg, final Get hue, final Get sat, final Pick set) {
        final float h0 = hue.get(), s0 = sat.get();
        final boolean[] kept = {false};
        final Launcher.Page page = new Launcher.Page(title, "←→ 色相　↑↓ 鮮豔度　確定：完成　返回：取消", p -> {
        });
        page.bright = true;
        page.painter = (c, l) -> {
            final float u = l.u, x0 = 24f * u, y0 = 88f * u, w = (Launcher.PW - 48f) * u, hgt = 190f * u;
            android.graphics.Paint q = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            android.graphics.RectF rc = new android.graphics.RectF(x0, y0, x0 + w, y0 + hgt);
            int[] cols = new int[13];
            for (int i = 0; i < 13; i++) cols[i] = hsl(i * 30f, 0.8f, 0.5f, 255);
            q.setShader(new android.graphics.LinearGradient(x0, 0f, x0 + w, 0f, cols, null, android.graphics.Shader.TileMode.CLAMP));
            c.drawRoundRect(rc, 16f * u, 16f * u, q);
            q.setShader(new android.graphics.LinearGradient(0f, y0, 0f, y0 + hgt, 0x00777777, 0xFF6E6E6E, android.graphics.Shader.TileMode.CLAMP));
            c.drawRoundRect(rc, 16f * u, 16f * u, q);
            q.setShader(null);
            float hv = hue.get(), sv = sat.get(), k = (sv - satMin) / (satMax - satMin);
            float px = x0 + hv / 360f * w, py = y0 + (1f - k) * hgt;
            q.setStyle(android.graphics.Paint.Style.STROKE);
            q.setStrokeWidth(2f * u);
            q.setColor(0x59000000);
            c.drawCircle(px, py, 15f * u, q);
            q.setStrokeWidth(3f * u);
            q.setColor(0xFFFFFFFF);
            c.drawCircle(px, py, 13f * u, q);
            q.setStyle(android.graphics.Paint.Style.FILL);
            // 預覽
            float bx = 24f * u, by = 306f * u, bw = 160f * u, bh = 90f * u;
            android.graphics.RectF pr = new android.graphics.RectF(bx, by, bx + bw, by + bh);
            if (bg) {
                float sm = Math.min(1f, sv * 1.6f);
                q.setShader(new android.graphics.LinearGradient(bx, by, bx + bw * 0.4f, by + bh, hsl(hv - 8f, 0.7f * sm, 0.06f, 255), hsl(hv + 14f, 0.8f * sm, 0.16f, 255), android.graphics.Shader.TileMode.CLAMP));
                c.drawRoundRect(pr, 10f * u, 10f * u, q);
                q.setShader(new android.graphics.RadialGradient(bx + bw * 0.3f, by + bh * 0.62f, bw * 0.55f, hsl(hv, 0.9f * sm, 0.5f, 128), hsl(hv, 0.9f * sm, 0.5f, 0), android.graphics.Shader.TileMode.CLAMP));
                c.drawRoundRect(pr, 10f * u, 10f * u, q);
                q.setShader(null);
                float m = bw / 32f;
                q.setColor(0xD9FFFFFF);
                c.drawRoundRect(new android.graphics.RectF(bx + m * 2f, by + m * 2f, bx + m * 9f, by + m * 4.2f), m, m, q);
                q.setColor(0x66FFFFFF);
                c.drawRoundRect(new android.graphics.RectF(bx + m * 2f, by + m * 5f, bx + m * 12f, by + m * 5.9f), m * 0.45f, m * 0.45f, q);
                for (int i = 0; i < 5; i++) {
                    q.setColor(i == 0 ? 0xF2FFFFFF : 0xB3FFFFFF);
                    c.drawRoundRect(new android.graphics.RectF(bx + m * (2f + i * 5.8f), by + m * 9.5f, bx + m * (7f + i * 5.8f), by + m * 12.4f), m * 0.7f, m * 0.7f, q);
                }
            } else {
                q.setColor(android.graphics.Color.HSVToColor(new float[]{hv, Math.max(0f, Math.min(1f, sv)), 1f}));
                c.drawRoundRect(pr, 10f * u, 10f * u, q);
            }
            l.ct(c, "色相 " + Math.round(hv) + "°", 200f, 326f, 17f, 0, 0xFFFFFFFF, android.graphics.Paint.Align.LEFT, 0f);
            l.ct(c, "鮮豔度 " + Math.round(k * 100f) + "%", 200f, 354f, 13f, 0, 0x8CFFFFFF, android.graphics.Paint.Align.LEFT, 0f);
        };
        page.pick = (x, y) -> {                   // 指標：直接點或拖色盤上的位置
            float w = Launcher.PW - 48f;
            if (x < 24f - 12f || x > 24f + w + 12f || y < 88f - 12f || y > 88f + 190f + 12f) return false;
            float k = 1f - Math.max(0f, Math.min(1f, (y - 88f) / 190f));
            set.set(Math.max(0f, Math.min(359.9f, (x - 24f) / w * 360f)), satMin + k * (satMax - satMin));
            return true;
        };
        page.dir = (d, rep) -> {
            if (d == 0) {                         // 確定：完成
                kept[0] = true;
                ui.popPage();
                return;
            }
            float hv = hue.get(), sv = sat.get();
            if (Math.abs(d) >= 12) sv = Math.max(satMin, Math.min(satMax, sv - Math.signum(d) * (satMax - satMin) / 12f));
            else hv = ((hv + d * 10f) % 360f + 360f) % 360f;
            set.set(hv, sv);
        };
        page.onBack = () -> {
            if (!kept[0]) set.set(h0, s0);
        };
        return page;
    }

    private Launcher.Page bgStyle() {
        final int before = conf.bg;
        final boolean[] kept = {false};
        Launcher.Page page = new Launcher.Page("背景樣式", "上下移動直接預覽　確定：選用　返回：取消", p -> {
            p.bright = true;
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
            p.bright = true;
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
            Launcher.Row d = p.add("微光", "壓暗畫面並調低螢幕亮度：省電、保護面板");
            d.val = () -> dim.text(conf.dim);
            d.adj = (dir, rep) -> conf.dim = Math.round(dim.step(conf.dim, dir, rep));
            toggle(p, "微飄移", "時間與天氣緩慢飄動，避免烙印", () -> conf.drift, () -> conf.drift = !conf.drift);
            toggle(p, "自動清理記憶體", "進入時結束背景程式，中央顯示 3 秒結果", () -> conf.minClean, () -> conf.minClean = !conf.minClean);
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
            p.bright = true;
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
            // 一鍵快捷：直接固定在這個時刻
            for (int i = 0; i < TIME_NAMES.length; i++) {
                final int pm = TIME_MIN[i];
                Launcher.Row r = p.add(TIME_NAMES[i], null);
                r.val = () -> clock(pm);
                r.on = () -> conf.timeFixed == pm;
                r.ok = () -> {
                    conf.timeSim = conf.timeFixed = pm;
                    ui.refresh();
                };
            }
        });
    }

    private static final String[] TIME_NAMES = {"深夜・星軌", "黎明藍調", "日出", "早晨", "正午", "午後", "夕陽", "暮色"};
    private static final int[] TIME_MIN = {60, 5 * 60 + 40, 6 * 60 + 20, 8 * 60, 12 * 60, 15 * 60, 17 * 60, 17 * 60 + 40};

    Launcher.Page sources() {
        return new Launcher.Page("訊號源", null, p -> {
            java.util.List<String[]> l = ui.act.sources();
            if (l.isEmpty()) p.add("這台裝置沒有訊號源", "電視盒通常沒有 HDMI 輸入");
            else p.nav("主畫面要顯示哪些", "在主畫面長按訊號源也可以開這一頁", () -> ui.open(sourcePick()));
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

    /** 選要顯示在主畫面的訊號源：列出全部，左右鍵或確定切換；改了馬上存、主畫面那一排跟著變。 */
    Launcher.Page sourcePick() {
        return new Launcher.Page("顯示哪些訊號源", "「顯示」的才會出現在主畫面（最多 6 個）。按返回儲存", p -> {
            java.util.List<String[]> l = ui.allSources;
            if (l.isEmpty()) p.add("這台裝置沒有訊號源", "電視盒通常沒有 HDMI 輸入");
            for (final String[] s : l) {
                Launcher.Row r = p.add(s[1], s.length > 7 && "1".equals(s[7]) ? s[2] + "・系統設定裡是隱藏的" : s[2]);
                r.val = () -> ui.sourceVisible(s) ? "顯示" : "隱藏";
                final Runnable flip = () -> ui.flipSource(s);
                r.adj = (dir, rep) -> flip.run();
                r.ok = flip;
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
            p.add("畫面", ui.r.W + " × " + ui.r.H + "　背景：" + Backdrop.NAMES[conf.bg]).val = () -> ui.r.fps + " fps";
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

    static long[] storage() {
        try {
            android.os.StatFs s = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            return new long[]{s.getAvailableBytes() >> 20, s.getTotalBytes() >> 20};
        } catch (Throwable e) {
            return new long[]{0, 1};
        }
    }

    static String temp() {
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

    private Launcher.Page bgParams(final int style) {
        return new Launcher.Page("背景參數", Backdrop.NAMES[style], p -> {
            p.bright = true;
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
                if (i == Conf.G_TINT) {       // 染色：開關＋色盤（和背景顏色同一個選擇器），不用固定的幾個顏色
                    // 關／色盤選的顏色／跟隨主題（背景現在的顏色，自動色彩時跟著焦點上的 App 變）
                    slider(p, "染色", "玻璃帶一點顏色", new Conf.Def(null, null, "關", "色盤", "跟隨主題"),
                            () -> v[Conf.G_TINT] < 0.5f ? 0f : Math.round(v[Conf.G_TINT]) == Conf.TINT_THEME ? 2f : 1f, x -> {
                                int n = Math.round(x);
                                v[Conf.G_TINT] = n == 0 ? 0f : n == 2 ? Conf.TINT_THEME : Conf.TINT_CUSTOM;
                                ui.refresh();
                            });
                    if (Math.round(v[Conf.G_TINT]) == Conf.TINT_CUSTOM) {
                        p.nav("染色顏色", "色盤：色相與鮮豔度", () -> ui.open(picker("染色顏色", 0f, 1f, false, () -> v[Conf.G_TINT_HUE], () -> v[Conf.G_TINT_SAT], (h, sv) -> {
                            v[Conf.G_TINT_HUE] = h;
                            v[Conf.G_TINT_SAT] = sv;
                        }))).val = () -> "色相 " + Math.round(v[Conf.G_TINT_HUE]) + "°";
                    }
                    continue;
                }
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
        return new Launcher.Page("顯示／隱藏 App", "原廠主畫面不列出手機版 App，這裡可以自己決定", p -> {
            for (final Apps.App a : ui.apps) {
                Launcher.Row r = p.add(a.label, null);
                r.val = () -> (a.tv ? "" : "手機版・") + (conf.hidden.contains(a.pkg) ? "隱藏" : "顯示");
                r.adj = (dir, rep) -> {
                    if (!conf.hidden.remove(a.pkg)) conf.hidden.add(a.pkg);
                    conf.save();
                    ui.rebuildLists();
                };
            }
        });
    }

    private Launcher.Page towns() {
        final int ci = Weather.index(conf.city);
        final String[] names = Towns.names(ci);
        Launcher.Page page = new Launcher.Page("鄉鎮市區", Weather.NAMES[ci] + "・天氣改用這一區的位置；換縣市會回到全區", p -> {
            for (int i = -1; i < names.length; i++) {
                final String t = i < 0 ? "" : names[i];
                Launcher.Row r = p.add(i < 0 ? "全區" : t, null);
                r.on = () -> conf.town.equals(t);
                r.ok = () -> {
                    conf.town = t;
                    conf.save();
                    ui.act.setCity(conf.city);
                    ui.popPage();
                };
            }
        });
        page.sel = Math.max(0, java.util.Arrays.asList(names).indexOf(conf.town) + 1);
        return page;
    }

    private Launcher.Page cities() {
        Launcher.Page page = new Launcher.Page("地點", "天氣用的縣市", p -> {
            for (int i = 0; i < Weather.KEYS.length; i++) {
                final String key = Weather.KEYS[i];
                Launcher.Row r = p.add(Weather.NAMES[i], null);
                r.on = () -> conf.city.equals(key);
                r.ok = () -> {
                    if (!conf.city.equals(key)) conf.town = "";       // 換縣市：鄉鎮回到全區，免得套到別的縣市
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

    /** 長按系統 App 的選單：只有開啟與應用程式資訊。 */
    Launcher.Page sysMenu(final Apps.App a) {
        return new Launcher.Page(a.label, "系統應用", p -> {
            p.add("開啟", null).ok = () -> {
                ui.closePanel();
                ui.act.launch(a.pkg, a.cls);
            };
            p.add("應用程式資訊", "強制停止、清除快取").ok = () -> ui.act.appInfo(a.pkg);
        });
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
                    p.add("移動位置", "回到主畫面用左右鍵搬，確定放好").ok = () -> ui.startMove(a);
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
