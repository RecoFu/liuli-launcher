# 老電視也跑得動

[← 回首頁](../../README.md)

## 技術宅

資訊列的第五種，給想知道電視現在在忙什麼的人。

![技術宅：CPU](../screenshots/geek.jpg)

- **CPU**：整體與每個核心的使用率、最近一分鐘的走勢、晶片型號與頻率。
- **GPU**：繪圖晶片、畫面更新率、每一格花多久。
- **記憶體**：用了多少、還剩多少、儲存空間；可以清理背景程式。
- **網路**：有線或無線、延遲與抖動、上下傳流量。
- **系統**：型號、Android 版本、開機多久、溫度。解析度分三項：渲染解析度（琉璃畫的大小）、系統輸出、面板解析度。很多 4K 電視的介面層只有 1920×1080，由電視自己放大；面板解析度是依廠商提供的資訊判斷，系統沒有提供時會照實說。

## 做法

2.x 把畫面引擎整個重寫：純 Java ＋ OpenGL ES 2.0，整個畫面只有一個 GL 圖層。

- **形狀與顏色在 CPU（或頂點著色器，全精度）算好，片段著色器只內插與貼圖。** 入門電視的顯示晶片（例如 Mali-470）片段著色器只有半精度，逐像素算折射會有鋸齒又慢；改成網格之後可以在原生 1080p 跑 60fps。
- **玻璃**（`GlassMesh`）：圓角矩形的距離場 → 輪廓 → 沿法線往內的等高線環加上內部格網；每個頂點算好折射位移、色散、打光。
- **背景**（`Backdrop`）：每格由 CPU 組出一批頂點，同一份幾何可以畫到螢幕，也畫到給玻璃取樣的貼圖。
- **畫面上只有一個 GL 圖層**，設定面板、天氣頁、詳細頁也畫在 GL 裡：這類電視的圖層全部由顯示晶片合成，多一個全螢幕圖層就多一次全螢幕混色。
- **資料**：每個來源各有更新間隔，物價這類一天一筆的資料存在電視裡，不重複去讀。Android 5～7 內建的根憑證太舊，App 自己帶了需要的根憑證，系統不認得時才用它再驗一次，驗證沒有放寬。
- 實測過的電視：海信 A4（Android 9、Mali-470）與一台 Android 11 的 4K 電視（PowerVR）。Android 5～7 沒有實機，只在電腦上模擬過連線。

## 建置

需要 JDK 17、Android SDK（platform 34）與 Gradle 8.7 以上，執行 `gradle assembleRelease`。

- 沒有簽章金鑰時，建出來的套件名稱是 `com.snellglass.tv`（debug 簽章），可以和正式版並存，但不會登記成主畫面，也不能用 App 內的軟體更新。
- 正式版由 GitHub Actions 建置：推 `v` 開頭的 tag 會用正式金鑰簽章並發布到 Releases，版本說明取自 `docs/releases/<tag>.md`。
- `deploy.ps1` 是作者本機用的腳本（路徑與電視位址寫死）。

## 來源與授權

琉璃 Launcher 以 [MIT 授權](../../LICENSE)釋出。

- 玻璃的折射、色散、打光模型移植自 [snell-glass](https://www.npmjs.com/package/snell-glass)（MIT License）。
- 網格漸層的做法出自 [Paper Shaders](https://shaders.paper.design) 的 mesh-gradient（Apache License 2.0）。
- 部分背景參照 Subframe（MIT License）；農曆計算使用 [lunar](https://github.com/6tail/lunar-java)（MIT License）。
- 背景樣式的外觀參照 1.x（`legacy-1.x` 分支）的同名背景重新寫成。
- 完整的第三方授權與各項資料的來源，列在 App 的 設定 › 關於琉璃 › 第三方授權與資料來源。
