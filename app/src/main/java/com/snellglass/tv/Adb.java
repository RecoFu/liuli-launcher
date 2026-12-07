package com.snellglass.tv;

import android.content.ComponentName;
import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * 連到電視自己的網路 ADB（127.0.0.1:5555），讓使用者不用電腦就能：啟用按鍵服務、把琉璃預先編譯成機器碼、
 * 讀 CPU 使用率（Android 8 以後一般 App 讀不到 /proc/stat）。
 *
 * 只在使用者自己按下「開始」時才會送出公鑰（電視會跳出「允許偵錯？」讓使用者決定）；
 * 背景的讀數只用已經被允許過的金鑰簽章，被拒絕就算了，絕不主動跳出授權畫面。
 * 金鑰產生一次，存在 App 自己的資料夾裡。
 */
final class Adb implements Closeable {
    static final int OK = 0, NEED_AUTH = 1, NO_CONNECT = 2, FAILED = 3;

    /** 做完一件事的結果：[code] 是上面四種之一，[detail] 給人看。 */
    static final class Result {
        final int code;
        final String detail;

        Result(int code, String detail) {
            this.code = code;
            this.detail = detail == null ? "" : detail;
        }
    }

    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final int VERSION = 0x01000000, MAX_DATA = 256 * 1024;
    // SHA-1 的 DigestInfo：ADB 把 20 位元組的 token 當成 SHA-1 雜湊值來簽
    private static final byte[] SHA1_INFO = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final Socket socket = new Socket();
    private final KeyPair key;
    private final String keyName;
    private InputStream in;
    private OutputStream out;
    private int nextId = 1;

    private Adb(KeyPair key, String keyName) {
        this.key = key;
        this.keyName = keyName;
    }

    private static final class Msg {
        int cmd, a0, a1;
        byte[] data;
    }

    private static final class NeedAuth extends Exception {
    }

    // ---------------------------------------------------------------- 給外面用的三件事

    /** 之前有沒有被這台電視允許過（允許過，背景讀數才會去連）。 */
    static boolean allowed(Context ctx) {
        return ctx.getSharedPreferences("adb", Context.MODE_PRIVATE).getBoolean("ok", false);
    }

    private static void remember(Context ctx, boolean ok) {
        ctx.getSharedPreferences("adb", Context.MODE_PRIVATE).edit().putBoolean("ok", ok).apply();
    }

    interface Job {
        Result run(Adb adb) throws Exception;
    }

    /** 連上去做一件事。[prompt]＝沒被允許過時要不要送出公鑰（電視會跳出授權畫面）。要在背景執行緒呼叫。 */
    static Result with(Context ctx, boolean prompt, int readTimeoutMs, Job job) {
        Adb adb = null;
        try {
            adb = new Adb(loadKey(ctx), "liuli-launcher@tv");
            adb.connect(prompt, 8000);
            remember(ctx, true);
            adb.socket.setSoTimeout(readTimeoutMs);
            return job.run(adb);
        } catch (NeedAuth e) {
            return new Result(NEED_AUTH, "");
        } catch (java.net.ConnectException e) {
            return new Result(NO_CONNECT, e.getMessage());
        } catch (java.net.SocketTimeoutException e) {
            // 送出公鑰後等不到回應：多半是使用者還沒在電視上按允許
            return new Result(prompt ? NEED_AUTH : NO_CONNECT, "逾時");
        } catch (Throwable e) {
            return new Result(FAILED, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (adb != null) adb.close();
        }
    }

    /** 啟用按鍵服務：把自己的無障礙服務加進啟用清單（不動別人已經啟用的），並打開無障礙總開關。 */
    static Result enableKeys(final Context ctx) {
        final String me = Keys.service(ctx).flattenToString();
        return with(ctx, true, 15_000, adb -> {
            String cur = adb.shell("settings get secure enabled_accessibility_services").trim();
            StringBuilder sb = new StringBuilder();
            boolean have = false;
            if (!cur.isEmpty() && !"null".equals(cur)) {
                for (String s : cur.split(":")) {
                    if (s.trim().isEmpty()) continue;
                    ComponentName c = ComponentName.unflattenFromString(s.trim());
                    if (c != null && c.equals(ComponentName.unflattenFromString(me))) have = true;
                    sb.append(sb.length() > 0 ? ":" : "").append(s.trim());
                }
            }
            if (!have) sb.append(sb.length() > 0 ? ":" : "").append(me);
            adb.shell("settings put secure enabled_accessibility_services " + sb);
            adb.shell("settings put secure accessibility_enabled 1");
            String after = adb.shell("settings get secure enabled_accessibility_services");
            return after.contains("KeyRemapService") ? new Result(OK, "") : new Result(FAILED, "寫入後沒有生效：" + after.trim());
        });
    }

    /**
     * 效能最佳化：把琉璃整個預先編譯成機器碼（側載的 App 一開始多半是直譯／JIT，弱處理器第一次開面板會頓一下）。
     * 成功後由 ADB 那邊開一個脫離連線的程序，一秒後把琉璃叫回來（琉璃自己結束後連線會斷）。
     */
    static Result compileSelf(final Context ctx) {
        final String pkg = ctx.getPackageName();
        return with(ctx, true, 180_000, adb -> {
            String o = adb.shell("cmd package compile -m speed -f " + pkg);
            if (!o.contains("Success")) return new Result(FAILED, o.trim().length() > 120 ? o.trim().substring(0, 120) : o.trim());
            try {
                adb.shell("setsid sh -c 'sleep 1; am start -n " + pkg + "/" + MainActivity.class.getName() + "' > /dev/null 2>&1 < /dev/null &");
            } catch (Throwable ignored) {
            }
            return new Result(OK, "");
        });
    }

    /** /proc/stat 裡 cpu 開頭的那幾行（技術宅儀表用）。只用已允許的金鑰，連不上或沒被允許回傳 null。 */
    static String procStat(Context ctx) {
        if (!allowed(ctx)) return null;
        final String[] got = {null};
        Result r = with(ctx, false, 4000, adb -> {
            got[0] = adb.shell("grep ^cpu /proc/stat");
            return new Result(OK, "");
        });
        if (r.code == NEED_AUTH) remember(ctx, false);      // 授權被收回了：之後不再試，等使用者重新授權
        return r.code == OK ? got[0] : null;
    }

    // ---------------------------------------------------------------- 連線與通道

    private void connect(boolean prompt, int timeoutMs) throws Exception {
        socket.connect(new InetSocketAddress("127.0.0.1", 5555), timeoutMs);
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(timeoutMs);
        in = socket.getInputStream();
        out = socket.getOutputStream();
        send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes("UTF-8"));
        boolean signed = false, sentKey = false;
        for (int i = 0; i < 6; i++) {
            Msg m = receive();
            if (m.cmd == CNXN) return;
            if (m.cmd != AUTH) throw new java.io.IOException("未預期的回應 0x" + Integer.toHexString(m.cmd));
            if (m.a0 != 1) continue;
            if (!signed) {                       // 第一次：用金鑰簽 token（之前允許過就直接通過）
                signed = true;
                send(AUTH, 2, 0, sign(m.data));
            } else if (!sentKey) {               // 簽章不被接受：這把金鑰還沒被允許
                if (!prompt) throw new NeedAuth();
                sentKey = true;
                socket.setSoTimeout(30_000);      // 等使用者在電視上按「允許」
                send(AUTH, 3, 0, publicKey());
            } else throw new NeedAuth();
        }
        throw new NeedAuth();
    }

    /** 跑一行 shell 指令，等它結束，回傳輸出。 */
    String shell(String command) throws Exception {
        int local = nextId++, remote = 0;
        send(OPEN, local, 0, ("shell:" + command + "\0").getBytes("UTF-8"));
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        while (true) {
            Msg m = receive();
            if (m.a1 != local && m.cmd != CLSE) continue;
            if (m.cmd == OKAY) remote = m.a0;
            else if (m.cmd == WRTE) {
                o.write(m.data);
                send(OKAY, local, m.a0, new byte[0]);
            } else if (m.cmd == CLSE) {
                if (m.a1 != local && m.a1 != 0) continue;
                send(CLSE, local, m.a0, new byte[0]);
                break;
            }
        }
        return o.toString("UTF-8");
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (Throwable ignored) {
        }
    }

    private void send(int cmd, int a0, int a1, byte[] data) throws Exception {
        int sum = 0;
        for (byte b : data) sum += b & 255;
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(~cmd);
        out.write(h.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private Msg receive() throws Exception {
        byte[] hb = new byte[24];
        DataInputStream d = new DataInputStream(in);
        d.readFully(hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.a0 = h.getInt();
        m.a1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > MAX_DATA) throw new java.io.IOException("資料長度不對");
        m.data = new byte[len];
        d.readFully(m.data);
        return m;
    }

    // ---------------------------------------------------------------- 金鑰

    private static KeyPair loadKey(Context ctx) throws Exception {
        File priv = new File(ctx.getFilesDir(), "adbkey"), pub = new File(ctx.getFilesDir(), "adbkey.pub");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            try {
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(read(pub))), kf.generatePrivate(new PKCS8EncodedKeySpec(read(priv))));
            } catch (Throwable ignored) {
            }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        write(priv, kp.getPrivate().getEncoded());
        write(pub, kp.getPublic().getEncoded());
        return kp;
    }

    private static byte[] read(File f) throws Exception {
        try (FileInputStream i = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }

    private static void write(File f, byte[] b) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(b);
        }
    }

    /** 簽 token：PKCS#1 v1.5，token 直接當成 SHA-1 的雜湊值（不再雜湊一次）。 */
    private byte[] sign(byte[] token) throws Exception {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(key.getPrivate());
        s.update(SHA1_INFO);
        s.update(token);
        return s.sign();
    }

    /**
     * ADB 自己的公鑰格式：{字數 64、n0inv、n（小端序）、R²mod n（小端序）、指數} 做 base64，後面接空白與名稱，再補一個 0。
     * n0inv＝−n⁻¹ mod 2³²；R＝2²⁰⁴⁸。
     */
    private byte[] publicKey() throws Exception {
        RSAPublicKey p = (RSAPublicKey) key.getPublic();
        BigInteger n = p.getModulus(), r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32)), rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(n0inv.intValue());
        b.put(little(n)).put(little(rr));
        b.putInt(p.getPublicExponent().intValue());
        String s = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " " + keyName;
        byte[] raw = s.getBytes("UTF-8"), z = new byte[raw.length + 1];
        System.arraycopy(raw, 0, z, 0, raw.length);
        return z;
    }

    private static byte[] little(BigInteger v) {
        byte[] be = v.toByteArray(), le = new byte[256];
        for (int i = 0; i < 256 && i < be.length; i++) le[i] = be[be.length - 1 - i];
        return le;
    }
}
