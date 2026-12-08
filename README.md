# 琉璃 Launcher

給 Google TV／Android TV 的主畫面。這是 2.x：新引擎（純 Java ＋ OpenGL ES 2.0，畫面上只有一個 GL 圖層），最低 Android 5.0。

- 正式版（GitHub Releases 的 `v2.x`）套件名稱是 `tw.liuli.launcher`，和 1.x 同一把簽章、版本號接著數，可以直接蓋過 1.3.1 更新。
- 1.x（Kotlin／Compose，最後一版 1.3.1）留在 [`legacy-1.x`](https://github.com/candy999/liuli-launcher/tree/legacy-1.x) 分支，不再更新；Android 5–7 的舊版在 `android5` 分支。
- 2.x 沒有沿用 1.x 的程式碼，只把功能照著重新寫進新引擎。本機沒有簽章金鑰時建出來的套件名稱是 `com.snellglass.tv`，可以和正式版並存。

## 做法

- **形狀與顏色在 CPU（或頂點著色器，全精度）算好，片段著色器只內插與貼圖。** 入門電視的 GPU（例如 Mali-470、OpenGL ES 2.0）片段著色器只有半精度，逐像素算折射會有鋸齒又慢；改成網格之後可以在原生 1080p 跑 60fps。
- **玻璃**（`GlassMesh`）：圓角矩形的距離場 → 輪廓 → 沿法線往內的等高線環加上內部格網；每個頂點算好折射位移、色散、打光。兩片可以融合。
- **背景**（`Backdrop`）：海報牆、網格漸層、光斑、螺旋。同一份幾何可以畫到螢幕、給玻璃取樣的貼圖、給霧面的小圖，不需要讀回。
- **畫面上只有一個 GL 圖層**，設定面板也畫在 GL 裡：這類電視的圖層全部由 GPU 合成，多一個全螢幕視窗圖層就多一次全螢幕混色。
- 純 Java ＋ OpenGL ES 2.0，不依賴 Compose。最低 Android 5.0（API 21）；目前只在 Android 9（海信 A4）實測過。

## 建置

需要 JDK 17、Android SDK（platform 34）與 Gradle 8.7。`deploy.ps1` 是作者本機用的腳本（路徑與電視位址寫死），一般用 `gradle assembleRelease` 即可。

## 來源與授權

- 玻璃的折射、色散、打光模型移植自 [snell-glass](https://www.npmjs.com/package/snell-glass)（MIT License）。
- 網格漸層的做法出自 [Paper Shaders](https://shaders.paper.design) 的 mesh-gradient（Apache License 2.0）。
- 背景樣式的外觀參照琉璃 Launcher 1.x（`legacy-1.x` 分支）的同名背景重新寫成。
