# 安裝與更新

[← 回首頁](../../README.md)

## 需要什麼

- Android TV 或 Google TV，Android 5.0 以上。
- 電視要允許安裝來源不明的 App（各家電視的選單位置不同）。

## 安裝

1. 到 [Releases](https://github.com/candy999/liuli-launcher/releases/latest) 下載 `LiuliLauncher-版本.apk`。
2. 用隨身碟、檔案管理 App，或 `adb install` 裝到電視上。
3. 打開琉璃，到 設定 › 地點 選縣市與鄉鎮市區。
4. 想讓 Home 鍵回到琉璃：設定 › 進階 › 預設主畫面；有些電視還要在 設定 › 遙控器按鍵 啟用按鍵服務，防止被原廠主畫面搶回去。

## 更新

設定 › 關於琉璃 › 軟體更新，按確定。只在你按下時檢查，不會自動更新。

- Android 5～7 的電視如果停在 2.0.1 而且檢查更新失敗，請手動下載新版 APK 安裝一次，之後就能在 App 裡更新。

## 從 1.x 更新

- 在舊版的 設定 › 關於琉璃 › 軟體更新 按確定，或下載 APK 直接安裝，會蓋過 1.x。
- 常用列與隱藏的 App 會保留，其他設定回到預設值。
- 1.x（Kotlin／Compose，最後一版 1.3.1，需要 Android 8）留在 [`legacy-1.x`](https://github.com/candy999/liuli-launcher/tree/legacy-1.x) 分支，不再更新。

## 每一版改了什麼

[docs/releases](../releases) 裡每一版一份說明，最新的是 [2.2.2](../releases/v2.2.2.md)。
