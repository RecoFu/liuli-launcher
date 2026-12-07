package com.snellglass.tv;

import java.nio.charset.StandardCharsets;

/**
 * QR code（位元組模式、容錯等級 L、版本 1～5：單一區塊，最多 106 個位元組），給「關於」頁的專案網址用。
 * 回傳每個模組是黑是白的方陣；畫的時候一格一個矩形。
 */
final class Qr {
    private static final int[] DATA = {0, 19, 34, 55, 80, 108}, ECC = {0, 7, 10, 15, 20, 26};

    private final int size;
    private final boolean[][] dark, func;

    private Qr(int version) {
        size = 17 + version * 4;
        dark = new boolean[size][size];
        func = new boolean[size][size];
    }

    /** 編不下（太長）回傳 null。 */
    static boolean[][] encode(String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int ver = 0;
        for (int v = 1; v <= 5 && ver == 0; v++) if (raw.length + 2 <= DATA[v]) ver = v;
        if (ver == 0) return null;
        // 資料：模式 0100、長度 8 位元、內容、結尾 0000、補滿
        int n = DATA[ver];
        byte[] data = new byte[n];
        int bit = 0;
        bit = put(data, bit, 4, 4);
        bit = put(data, bit, raw.length, 8);
        for (byte b : raw) bit = put(data, bit, b & 255, 8);
        bit = put(data, bit, 0, Math.min(4, n * 8 - bit));
        int at = (bit + 7) / 8;
        for (int k = 0; at < n; at++, k++) data[at] = (byte) ((k & 1) == 0 ? 0xEC : 0x11);
        byte[] ecc = remainder(data, divisor(ECC[ver]));
        byte[] all = new byte[n + ecc.length];
        System.arraycopy(data, 0, all, 0, n);
        System.arraycopy(ecc, 0, all, n, ecc.length);

        Qr q = new Qr(ver);
        q.patterns(ver);
        q.place(all);
        int best = 0;
        long bestScore = Long.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            q.mask(m);
            q.format(m);
            long s = q.penalty();
            if (s < bestScore) {
                bestScore = s;
                best = m;
            }
            q.mask(m);       // 再套一次＝還原
        }
        q.mask(best);
        q.format(best);
        return q.dark;
    }

    private static int put(byte[] d, int bit, int v, int len) {
        for (int i = len - 1; i >= 0; i--, bit++) if (((v >>> i) & 1) != 0) d[bit >>> 3] |= (byte) (0x80 >>> (bit & 7));
        return bit;
    }

    private void fn(int x, int y, boolean on) {
        if (x < 0 || y < 0 || x >= size || y >= size) return;
        dark[y][x] = on;
        func[y][x] = true;
    }

    private void patterns(int ver) {
        for (int i = 0; i < size; i++) {
            fn(6, i, i % 2 == 0);
            fn(i, 6, i % 2 == 0);
        }
        int[][] f = {{3, 3}, {size - 4, 3}, {3, size - 4}};
        for (int[] c : f) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dx = -4; dx <= 4; dx++) {
                    int d = Math.max(Math.abs(dx), Math.abs(dy));
                    fn(c[0] + dx, c[1] + dy, d != 2 && d != 4);
                }
            }
        }
        if (ver >= 2) {
            int p = 4 * ver + 10;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) fn(p + dx, p + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
        }
        format(0);       // 先佔位
    }

    private void format(int mask) {
        int data = 1 << 3 | mask, rem = data;       // 容錯等級 L＝01
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) fn(8, i, bit(bits, i));
        fn(8, 7, bit(bits, 6));
        fn(8, 8, bit(bits, 7));
        fn(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) fn(14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) fn(size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) fn(8, size - 15 + i, bit(bits, i));
        fn(8, size - 8, true);
    }

    private static boolean bit(int v, int i) {
        return ((v >>> i) & 1) != 0;
    }

    private void place(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean up = ((right + 1) & 2) == 0;
                    int y = up ? size - 1 - vert : vert;
                    if (!func[y][x] && i < data.length * 8) {
                        dark[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void mask(int m) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (func[y][x]) continue;
                boolean inv;
                switch (m) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (inv) dark[y][x] = !dark[y][x];
            }
        }
    }

    /** 挑遮罩用的扣分：同色連續五格以上、2×2 同色方塊、黑白比例偏離一半。 */
    private long penalty() {
        long s = 0;
        int black = 0;
        for (int y = 0; y < size; y++) {
            int runX = 1, runY = 1;
            for (int x = 0; x < size; x++) {
                if (dark[y][x]) black++;
                if (x > 0) {
                    if (dark[y][x] == dark[y][x - 1]) {
                        if (++runX == 5) s += 3;
                        else if (runX > 5) s++;
                    } else runX = 1;
                    if (dark[x][y] == dark[x - 1][y]) {
                        if (++runY == 5) s += 3;
                        else if (runY > 5) s++;
                    } else runY = 1;
                    if (y > 0 && dark[y][x] == dark[y][x - 1] && dark[y][x] == dark[y - 1][x] && dark[y][x] == dark[y - 1][x - 1]) s += 3;
                }
            }
        }
        int total = size * size;
        s += 10L * (Math.abs(black * 20 - total * 10) / total);
        return s;
    }

    // ---------------------------------------------------------------- Reed–Solomon（GF(256)，多項式 0x11D）

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static byte[] divisor(int degree) {
        byte[] r = new byte[degree];
        r[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                r[j] = (byte) mul(r[j] & 255, root);
                if (j + 1 < degree) r[j] ^= r[j + 1];
            }
            root = mul(root, 2);
        }
        return r;
    }

    private static byte[] remainder(byte[] data, byte[] div) {
        byte[] r = new byte[div.length];
        for (byte b : data) {
            int factor = (b ^ r[0]) & 255;
            System.arraycopy(r, 1, r, 0, r.length - 1);
            r[r.length - 1] = 0;
            for (int i = 0; i < r.length; i++) r[i] ^= (byte) mul(div[i] & 255, factor);
        }
        return r;
    }
}
