package com.snellglass.tv;

/**
 * QR code 編碼（位元組模式、容錯等級 L、第 1～20 版），給新聞頁的「掃描看原文」用。
 * 自己寫是因為整個 App 才幾百 KB，不想為一個方塊帶進大型函式庫。遮罩固定用第 0 種（不評分挑選）。
 */
final class Qr {
    private static final int[] ECC = {-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28};
    private static final int[] BLK = {-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8};

    /** 資料區有幾個模組（扣掉定位、校正、時序、格式、版本）。 */
    private static int raw(int ver) {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int n = ver / 7 + 2;
            r -= (25 * n - 10) * n - 55;
            if (ver >= 7) r -= 36;
        }
        return r;
    }

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    /** 回傳 [y][x]，true＝黑；太長（超過第 20 版）回傳 null。 */
    static boolean[][] encode(String text) {
        byte[] in;
        try {
            in = text.getBytes("UTF-8");
        } catch (Exception e) {
            return null;
        }
        int ver = 1, cap = 0;
        for (; ver <= 20; ver++) {
            cap = raw(ver) / 8 - ECC[ver] * BLK[ver];
            if (4 + (ver < 10 ? 8 : 16) + in.length * 8 <= cap * 8) break;
        }
        if (ver > 20) return null;
        // 資料碼字：模式 0100、長度、內容、結尾、補滿
        byte[] cw = new byte[cap];
        int[] bit = {0};
        put(cw, bit, 4, 4);
        put(cw, bit, in.length, ver < 10 ? 8 : 16);
        for (byte b : in) put(cw, bit, b & 0xFF, 8);
        put(cw, bit, 0, Math.min(4, cap * 8 - bit[0]));
        bit[0] = (bit[0] + 7) / 8 * 8;
        for (int pad = 0xEC; bit[0] < cap * 8; pad ^= 0xEC ^ 0x11) put(cw, bit, pad, 8);
        // 分塊、算 Reed–Solomon、交錯
        int nb = BLK[ver], ecLen = ECC[ver], rawCw = raw(ver) / 8, nShort = nb - rawCw % nb, shortLen = rawCw / nb;
        int[] div = new int[ecLen];
        div[ecLen - 1] = 1;
        for (int i = 0, root = 1; i < ecLen; i++) {
            for (int j = 0; j < ecLen; j++) {
                div[j] = mul(div[j], root);
                if (j + 1 < ecLen) div[j] ^= div[j + 1];
            }
            root = mul(root, 2);
        }
        int[][] blocks = new int[nb][shortLen + 1];
        for (int i = 0, k = 0; i < nb; i++) {
            int len = shortLen - ecLen + (i < nShort ? 0 : 1);
            int[] rem = new int[ecLen];
            for (int j = 0; j < len; j++) {
                int d = cw[k + j] & 0xFF, f = d ^ rem[0];
                blocks[i][j] = d;
                System.arraycopy(rem, 1, rem, 0, ecLen - 1);
                rem[ecLen - 1] = 0;
                for (int q = 0; q < ecLen; q++) rem[q] ^= mul(div[q], f);
            }
            k += len;
            System.arraycopy(rem, 0, blocks[i], shortLen + 1 - ecLen, ecLen);
        }
        int[] all = new int[rawCw];
        for (int i = 0, k = 0; i <= shortLen; i++)
            for (int j = 0; j < nb; j++) if (i != shortLen - ecLen || j >= nShort) all[k++] = blocks[j][i];
        // 畫功能圖形
        int size = ver * 4 + 17;
        boolean[][] m = new boolean[size][size], fn = new boolean[size][size];
        for (int i = 0; i < size; i++) {
            set(m, fn, 6, i, i % 2 == 0);
            set(m, fn, i, 6, i % 2 == 0);
        }
        int[][] fc = {{3, 3}, {size - 4, 3}, {3, size - 4}};
        for (int[] f : fc)
            for (int dy = -4; dy <= 4; dy++)
                for (int dx = -4; dx <= 4; dx++) {
                    int d = Math.max(Math.abs(dx), Math.abs(dy)), x = f[0] + dx, y = f[1] + dy;
                    if (x >= 0 && x < size && y >= 0 && y < size) set(m, fn, x, y, d != 2 && d != 4);
                }
        if (ver >= 2) {
            int n = ver / 7 + 2, step = (ver * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
            int[] pos = new int[n];
            pos[0] = 6;
            for (int i = n - 1, p = size - 7; i >= 1; i--, p -= step) pos[i] = p;
            for (int i = 0; i < n; i++)
                for (int j = 0; j < n; j++) {
                    if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue;
                    for (int dy = -2; dy <= 2; dy++)
                        for (int dx = -2; dx <= 2; dx++) set(m, fn, pos[i] + dx, pos[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                }
        }
        // 格式資訊：容錯 L（01）、遮罩 0
        int fd = 1 << 3, rem = fd;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int fb = (fd << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(m, fn, 8, i, (fb >>> i & 1) != 0);
        set(m, fn, 8, 7, (fb >>> 6 & 1) != 0);
        set(m, fn, 8, 8, (fb >>> 7 & 1) != 0);
        set(m, fn, 7, 8, (fb >>> 8 & 1) != 0);
        for (int i = 9; i < 15; i++) set(m, fn, 14 - i, 8, (fb >>> i & 1) != 0);
        for (int i = 0; i < 8; i++) set(m, fn, size - 1 - i, 8, (fb >>> i & 1) != 0);
        for (int i = 8; i < 15; i++) set(m, fn, 8, size - 15 + i, (fb >>> i & 1) != 0);
        set(m, fn, 8, size - 8, true);
        if (ver >= 7) {
            int vr = ver;
            for (int i = 0; i < 12; i++) vr = (vr << 1) ^ ((vr >>> 11) * 0x1F25);
            int vb = ver << 12 | vr;
            for (int i = 0; i < 18; i++) {
                boolean b = (vb >>> i & 1) != 0;
                int a = size - 11 + i % 3, c = i / 3;
                set(m, fn, a, c, b);
                set(m, fn, c, a, b);
            }
        }
        // 資料：從右下角往上蛇行；遮罩 0＝(x + y) 是偶數的反相
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++)
                for (int j = 0; j < 2; j++) {
                    int x = right - j, y = ((right + 1) & 2) == 0 ? size - 1 - vert : vert;
                    if (fn[y][x]) continue;
                    boolean b = i < all.length * 8 && (all[i >>> 3] >>> (7 - (i & 7)) & 1) != 0;
                    i++;
                    m[y][x] = b ^ ((x + y) % 2 == 0);
                }
        }
        return m;
    }

    private static void put(byte[] cw, int[] bit, int val, int len) {
        for (int i = len - 1; i >= 0; i--, bit[0]++) if ((val >>> i & 1) != 0) cw[bit[0] >>> 3] |= 0x80 >>> (bit[0] & 7);
    }

    private static void set(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark;
        fn[y][x] = true;
    }
}
