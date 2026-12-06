import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玉山星軌的離線轉檔：把向量圖（yushan_svg.json，7 層、10 種平塗色）轉成新引擎直接能畫的三角網格。
 *
 * 用法（JDK 17，不需要其他函式庫）：
 *   java YushanConvert.java <yushan_svg.json> <輸出 yushan.bin> [簡化容許誤差，邏輯單位，預設 0.1]
 *
 * 每一層的做法：
 * 1. 照原圖的疊放順序（底色剪影 → 延伸色塊 → 各色塊，需要的套上裁切）算出每一種顏色「最後看得到」的區域，彼此不重疊。
 * 2. 一定被前面的山蓋住的部分（已算進視差最大的位移）與畫面外的部分切掉：少畫、少頂點。
 * 3. 輪廓簡化（小於容許誤差的彎折拿掉）、座標量化後三角化（耳切法，洞用橋接併進外圈）：
 *    同一塊裡的三角形共用頂點，沒有 T 形接點，不會破圖。
 * 4. 每條輪廓邊往外加一圈：看得到的邊＝一個像素的反鋸齒邊（外側透明）；
 *    之後會被同層後畫的顏色或前面的山蓋住的邊＝實心的裙邊（墊在下面，接縫不會露出後面的東西）。
 *    外圈頂點只存「往外的方向」，寬度（像素）在執行時依螢幕解析度決定。
 *
 * 輸出檔（big-endian）：
 *   int 'YSH1'、int 層數、float 視差上限、10×(float 受光, float 遠近)、
 *   int 遮蔽線取樣數、float 取樣間距、(層數)×取樣數 個 float：第 i 條＝「第 i 層以後的山一定蓋住」的 y（畫面座標，天空、霧用來少畫）
 *   每層：float K、float topY、int 頂點數、int 索引數、
 *         頂點×(short x·32, short y·32, byte nx·48, byte ny·48, byte 顏色類別, byte 旗標：0＝本體、1＝實心裙邊、2＝透明的反鋸齒邊)、
 *         索引×unsigned short（層內編號，已照同層的繪製順序排好）
 */
public class YushanConvert {
    static final double PARMAX = 1.5;        // 視差參數的上限：遮蔽範圍照這個算
    static final double Q = 32;              // 座標量化：1/32 邏輯單位
    static final double NQ = 48;             // 外擴方向量化
    static final double MITER = 2.5;
    static final int NCLS = 10;
    static double ERODE = 1.0, DEEP_TOL = 0.4;   // 被後面的色塊蓋住的部分：留這麼寬墊在下面，其餘挖掉；埋在下面的輪廓可以簡化得很粗
    static double LOW_TOL = 0.3;
    static double UNDER = 0;   // 往後面的色塊底下多墊的寬度（試過 1.0：頂點變多、還有缺口，先關掉）
    static double CONTRAST = 0.08;   // 兩側顏色差不到這麼多的邊不加反鋸齒邊
    static final double[][] CLS = new double[NCLS][2];
    static double AMIN = 0.12;   // 面積（邏輯單位平方）不到這麼大的碎片、小洞拿掉

    /** 「之後才畫的色塊」蓋住的範圍（點陣，每單位 8 格）：判斷一條邊看不看得到、一個點是不是深深埋在下面。 */
    static final class Mask {
        static final double S = 8, X0 = -110, Y0 = -60;
        final int w = (int) (700 * S), h = (int) (380 * S);
        final BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        final byte[] px = ((java.awt.image.DataBufferByte) img.getRaster().getDataBuffer()).getData();
        final Graphics2D g = img.createGraphics();

        Mask() {
            g.setColor(java.awt.Color.WHITE);
            g.scale(S, S);
            g.translate(-X0, -Y0);
        }

        void add(Area a) {
            g.fill(a);
        }

        /** 塗的時候用的灰階值 ÷ 16（顏色類別＋1）。 */
        int val(double x, double y) {
            int ix = (int) Math.floor((x - X0) * S), iy = (int) Math.floor((y - Y0) * S);
            return ix >= 0 && iy >= 0 && ix < w && iy < h ? ((px[iy * w + ix] & 255) + 8) / 16 : 0;
        }

        boolean at(double x, double y) {
            int ix = (int) Math.floor((x - X0) * S), iy = (int) Math.floor((y - Y0) * S);
            return ix >= 0 && iy >= 0 && ix < w && iy < h && px[iy * w + ix] != 0;
        }

        /** (x,y) 周圍半徑 r 的方塊是不是整個被蓋住（每一格都看，細縫也不會漏掉）。 */
        boolean deep(double x, double y, double r) {
            int x0 = (int) Math.floor((x - r - X0) * S), x1 = (int) Math.floor((x + r - X0) * S);
            int y0 = (int) Math.floor((y - r - Y0) * S), y1 = (int) Math.floor((y + r - Y0) * S);
            if (x0 < 0 || y0 < 0 || x1 >= w || y1 >= h) return false;
            int c = ((int) Math.floor((y - Y0) * S)) * w + (int) Math.floor((x - X0) * S);
            if (px[c] == 0) return false;
            for (int j = y0; j <= y1; j++) for (int i = x0, o = j * w + x0; i <= x1; i++, o++) if (px[o] == 0) return false;
            return true;
        }
    }

    /** 往內縮 [e]。 */
    static Area erode(Area a, double e) {
        Area r = new Area(a);
        r.subtract(flat(new java.awt.BasicStroke((float) (2 * e), java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND).createStrokedShape(a)));
        return r;
    }

    static double[] bounds(double[] p) {
        double[] b = {1e9, 1e9, -1e9, -1e9};
        for (int i = 0; i < p.length; i += 2) {
            b[0] = Math.min(b[0], p[i]); b[2] = Math.max(b[2], p[i]);
            b[1] = Math.min(b[1], p[i + 1]); b[3] = Math.max(b[3], p[i + 1]);
        }
        return b;
    }
    static double TOL = 0.1;

    // ------------------------------------------------------------------ JSON（只要夠讀這個檔）
    static final class Json {
        final String s;
        int p;

        Json(String s) {
            this.s = s;
        }

        void ws() {
            while (p < s.length() && s.charAt(p) <= ' ') p++;
        }

        Object value() {
            ws();
            char c = s.charAt(p);
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                p++;
                ws();
                if (s.charAt(p) == '}') { p++; return m; }
                while (true) {
                    ws();
                    String k = str();
                    ws();
                    p++;   // :
                    m.put(k, value());
                    ws();
                    if (s.charAt(p++) == '}') return m;
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                p++;
                ws();
                if (s.charAt(p) == ']') { p++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(p++) == ']') return l;
                }
            }
            if (c == '"') return str();
            int st = p;
            while (p < s.length() && "-+.eE0123456789truefalsn".indexOf(s.charAt(p)) >= 0) p++;
            String t = s.substring(st, p);
            if (t.equals("true")) return Boolean.TRUE;
            if (t.equals("false")) return Boolean.FALSE;
            if (t.equals("null")) return null;
            return Double.parseDouble(t);
        }

        String str() {
            StringBuilder b = new StringBuilder();
            p++;
            while (s.charAt(p) != '"') {
                char c = s.charAt(p++);
                if (c == '\\') {
                    char e = s.charAt(p++);
                    if (e == 'u') { b.append((char) Integer.parseInt(s.substring(p, p + 4), 16)); p += 4; }
                    else b.append(e == 'n' ? '\n' : e == 't' ? '\t' : e);
                } else b.append(c);
            }
            p++;
            return b.toString();
        }
    }

    static double num(Object o) {
        return ((Number) o).doubleValue();
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) {
        return o == null ? new ArrayList<>() : (List<Object>) o;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    // ------------------------------------------------------------------ 路徑
    static Path2D.Double loops(List<Object> loops) {
        Path2D.Double p = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (Object lo : loops) {
            List<Object> lp = list(lo);
            if (lp.size() < 6) continue;
            p.moveTo(num(lp.get(0)), num(lp.get(1)));
            for (int j = 2; j + 1 < lp.size(); j += 2) p.lineTo(num(lp.get(j)), num(lp.get(j + 1)));
            p.closePath();
        }
        return p;
    }

    /** SVG 路徑字串（用到 H M Z c h l s v）→ 邏輯座標的路徑。 */
    static Path2D.Double svgPath(String d, double sx, double ox, double oy) {
        Path2D.Double p = new Path2D.Double(Path2D.WIND_NON_ZERO);
        int n = d.length(), i = 0;
        char cmd = 0;
        double cx = 0, cy = 0, mx = 0, my = 0, lcx = 0, lcy = 0;
        boolean lastCurve = false;
        double[] a = new double[6];
        while (i < n) {
            char ch = d.charAt(i);
            if (ch == ' ' || ch == ',' || ch == '\n' || ch == '\t' || ch == '\r') { i++; continue; }
            if (Character.isLetter(ch)) {
                cmd = ch;
                i++;
                if (cmd == 'Z' || cmd == 'z') {
                    p.closePath();
                    cx = mx;
                    cy = my;
                    lastCurve = false;
                }
                continue;
            }
            int need = switch (cmd) {
                case 'M', 'm', 'L', 'l' -> 2;
                case 'H', 'h', 'V', 'v' -> 1;
                case 'C', 'c' -> 6;
                case 'S', 's' -> 4;
                default -> throw new IllegalStateException("沒處理的指令 " + cmd);
            };
            for (int q = 0; q < need; q++) {
                while (i < n && (d.charAt(i) == ' ' || d.charAt(i) == ',')) i++;
                int st = i;
                if (i < n && (d.charAt(i) == '-' || d.charAt(i) == '+')) i++;
                boolean dot = false;
                while (i < n) {
                    char c2 = d.charAt(i);
                    if (c2 >= '0' && c2 <= '9') i++;
                    else if (c2 == '.' && !dot) { dot = true; i++; }
                    else break;
                }
                a[q] = Double.parseDouble(d.substring(st, i));
            }
            boolean rel = Character.isLowerCase(cmd);
            double bx = rel ? cx : 0, by = rel ? cy : 0;
            switch (Character.toUpperCase(cmd)) {
                case 'M' -> {
                    cx = bx + a[0]; cy = by + a[1];
                    mx = cx; my = cy;
                    p.moveTo(cx * sx + ox, cy * sx + oy);
                    cmd = rel ? 'l' : 'L';
                    lastCurve = false;
                }
                case 'L' -> { cx = bx + a[0]; cy = by + a[1]; p.lineTo(cx * sx + ox, cy * sx + oy); lastCurve = false; }
                case 'H' -> { cx = bx + a[0]; p.lineTo(cx * sx + ox, cy * sx + oy); lastCurve = false; }
                case 'V' -> { cy = by + a[0]; p.lineTo(cx * sx + ox, cy * sx + oy); lastCurve = false; }
                case 'C' -> {
                    double x1 = bx + a[0], y1 = by + a[1], x2 = bx + a[2], y2 = by + a[3], x = bx + a[4], y = by + a[5];
                    p.curveTo(x1 * sx + ox, y1 * sx + oy, x2 * sx + ox, y2 * sx + oy, x * sx + ox, y * sx + oy);
                    lcx = x2; lcy = y2; cx = x; cy = y; lastCurve = true;
                }
                case 'S' -> {
                    double x1 = lastCurve ? 2 * cx - lcx : cx, y1 = lastCurve ? 2 * cy - lcy : cy;
                    double x2 = bx + a[0], y2 = by + a[1], x = bx + a[2], y = by + a[3];
                    p.curveTo(x1 * sx + ox, y1 * sx + oy, x2 * sx + ox, y2 * sx + oy, x * sx + ox, y * sx + oy);
                    lcx = x2; lcy = y2; cx = x; cy = y; lastCurve = true;
                }
                default -> throw new IllegalStateException();
            }
        }
        return p;
    }

    /** 曲線先攤平成多邊形再做布林運算（快，也不會留下曲線）。 */
    static Area flat(java.awt.Shape src) {
        PathIterator pi = src.getPathIterator(null);
        Path2D.Double p = new Path2D.Double(pi.getWindingRule());
        double[] c = new double[6];
        for (PathIterator it = new FlatteningPathIterator(pi, 0.02, 12); !it.isDone(); it.next()) {
            switch (it.currentSegment(c)) {
                case PathIterator.SEG_MOVETO -> p.moveTo(c[0], c[1]);
                case PathIterator.SEG_LINETO -> p.lineTo(c[0], c[1]);
                default -> p.closePath();
            }
        }
        return new Area(p);
    }

    static List<double[]> polys(Area a) {
        List<double[]> out = new ArrayList<>();
        double[] c = new double[6];
        ArrayList<Double> cur = new ArrayList<>();
        for (PathIterator it = a.getPathIterator(null, 0.02); !it.isDone(); it.next()) {
            int t = it.currentSegment(c);
            if (t == PathIterator.SEG_MOVETO) {
                flush(cur, out);
                cur.add(c[0]); cur.add(c[1]);
            } else if (t == PathIterator.SEG_LINETO) {
                cur.add(c[0]); cur.add(c[1]);
            } else flush(cur, out);
        }
        flush(cur, out);
        return out;
    }

    static void flush(ArrayList<Double> cur, List<double[]> out) {
        if (cur.size() >= 6) {
            double[] d = new double[cur.size()];
            for (int i = 0; i < d.length; i++) d[i] = cur.get(i);
            out.add(d);
        }
        cur.clear();
    }

    static double areaOf(double[] p) {
        double s = 0;
        int n = p.length / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) s += (p[j * 2] - p[i * 2]) * (p[i * 2 + 1] + p[j * 2 + 1]);
        return s / 2;
    }

    static double areaOf(Area a) {
        double s = 0;
        for (double[] p : polys(a)) s += areaOf(p);   // 外圈與洞方向相反，直接相加
        return Math.abs(s);
    }

    // ------------------------------------------------------------------ 輪廓簡化、量化
    static void dp(double[] p, int a, int b, boolean[] keep, double[] deep) {
        if (b <= a + 1) return;
        double ax = p[a * 2], ay = p[a * 2 + 1], bx = p[b * 2], by = p[b * 2 + 1], dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy;
        double best = -1;
        int bi = -1;
        for (int i = a + 1; i < b; i++) {
            double px = p[i * 2] - ax, py = p[i * 2 + 1] - ay, d;
            if (l2 < 1e-12) d = Math.hypot(px, py);
            else {
                double t = Math.max(0, Math.min(1, (px * dx + py * dy) / l2));
                d = Math.hypot(px - t * dx, py - t * dy);
            }
            d /= deep[i];
            if (d > best) { best = d; bi = i; }
        }
        if (best > 1) {
            keep[bi] = true;
            dp(p, a, bi, keep, deep);
            dp(p, bi, b, keep, deep);
        }
    }

    /** 封閉輪廓：簡化、量化到格點、去掉重複點與共線點。太小的回傳 null。 */
    /** 這個點周圍（半徑 0.5）是不是都有顏色、而且彼此差不多：這種交界線的鋸齒看不出來，可以簡化得粗一點。 */
    static boolean flatAround(Mask top, double x, double y) {
        double l0 = 9, l1 = -9, d0 = 9, d1 = -9;
        for (int j = -4; j <= 4; j++) {
            for (int i = -4; i <= 4; i++) {
                int o = top.val(x + i * 0.125, y + j * 0.125);
                if (o == 0) return false;
                l0 = Math.min(l0, CLS[o - 1][0]); l1 = Math.max(l1, CLS[o - 1][0]);
                d0 = Math.min(d0, CLS[o - 1][1]); d1 = Math.max(d1, CLS[o - 1][1]);
            }
        }
        return l1 - l0 + 0.6 * (d1 - d0) < CONTRAST;
    }

    static double[] simplify(double[] p, Mask mask, Mask top) {
        int n = p.length / 2;
        if (n >= 2 && p[0] == p[n * 2 - 2] && p[1] == p[n * 2 - 1]) n--;
        if (n < 3) return null;
        int far = 0;
        double fd = -1;
        for (int i = 1; i < n; i++) {
            double d = Math.hypot(p[i * 2] - p[0], p[i * 2 + 1] - p[1]);
            if (d > fd) { fd = d; far = i; }
        }
        double[] q = new double[(n + 1) * 2];
        System.arraycopy(p, 0, q, 0, n * 2);
        q[n * 2] = p[0];
        q[n * 2 + 1] = p[1];
        // 每個點容許的誤差：看得到的＝TOL；被後面的色塊蓋住、離邊緣還有一段的可以粗一點；深埋的更粗
        boolean[] keep = new boolean[n + 1];
        double[] deep = new double[n + 1];
        for (int i = 0; i <= n; i++) deep[i] = mask.deep(q[i * 2], q[i * 2 + 1], ERODE * 0.55) ? DEEP_TOL : mask.deep(q[i * 2], q[i * 2 + 1], 0.5) ? Math.max(TOL, 0.3) : flatAround(top, q[i * 2], q[i * 2 + 1]) ? Math.max(TOL, LOW_TOL) : TOL;
        keep[0] = keep[far] = keep[n] = true;
        dp(q, 0, far, keep, deep);
        dp(q, far, n, keep, deep);
        ArrayList<double[]> pts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (!keep[i]) continue;
            double x = Math.rint(q[i * 2] * Q) / Q, y = Math.rint(q[i * 2 + 1] * Q) / Q;
            if (!pts.isEmpty() && pts.get(pts.size() - 1)[0] == x && pts.get(pts.size() - 1)[1] == y) continue;
            pts.add(new double[]{x, y});
        }
        boolean changed = true;
        while (changed && pts.size() >= 3) {
            changed = false;
            for (int i = 0; i < pts.size() && pts.size() >= 3; i++) {
                double[] a = pts.get((i + pts.size() - 1) % pts.size()), b = pts.get(i), c = pts.get((i + 1) % pts.size());
                boolean same = b[0] == c[0] && b[1] == c[1];
                double cr = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
                if (same || cr == 0) { pts.remove(i); i--; changed = true; }
            }
        }
        if (pts.size() < 3) return null;
        double[] r = new double[pts.size() * 2];
        for (int i = 0; i < pts.size(); i++) { r[i * 2] = pts.get(i)[0]; r[i * 2 + 1] = pts.get(i)[1]; }
        if (Math.abs(areaOf(r)) < 0.03) return null;
        return r;
    }

    static boolean inside(double[] poly, int s, int e, double x, double y) {
        boolean in = false;
        for (int i = s, j = e - 1; i < e; j = i++) {
            double xi = poly[i * 2], yi = poly[i * 2 + 1], xj = poly[j * 2], yj = poly[j * 2 + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    static boolean inside(double[] poly, double x, double y) {
        return inside(poly, 0, poly.length / 2, x, y);
    }

    // ------------------------------------------------------------------ 耳切法（雙向鏈結串列；洞先用橋接併進外圈）
    static final class Node {
        final int i;
        final double x, y;
        Node prev, next;

        Node(int i, double x, double y) {
            this.i = i;
            this.x = x;
            this.y = y;
        }
    }

    static Node ring(double[] d, int start, int end, boolean clockwise) {
        double s = 0;
        for (int i = start, j = end - 1; i < end; j = i++) s += (d[j * 2] - d[i * 2]) * (d[i * 2 + 1] + d[j * 2 + 1]);
        Node last = null;
        if (clockwise == (s > 0)) for (int i = start; i < end; i++) last = insert(i, d[i * 2], d[i * 2 + 1], last);
        else for (int i = end - 1; i >= start; i--) last = insert(i, d[i * 2], d[i * 2 + 1], last);
        if (last != null && eq(last, last.next)) {
            remove(last);
            last = last.next;
        }
        return last;
    }

    static Node insert(int i, double x, double y, Node last) {
        Node p = new Node(i, x, y);
        if (last == null) {
            p.prev = p;
            p.next = p;
        } else {
            p.next = last.next;
            p.prev = last;
            last.next.prev = p;
            last.next = p;
        }
        return p;
    }

    static void remove(Node p) {
        p.next.prev = p.prev;
        p.prev.next = p.next;
    }

    static boolean eq(Node a, Node b) {
        return a.x == b.x && a.y == b.y;
    }

    static double ar(Node p, Node q, Node r) {
        return (q.y - p.y) * (r.x - q.x) - (q.x - p.x) * (r.y - q.y);
    }

    static Node filter(Node start, Node end) {
        if (start == null) return null;
        if (end == null) end = start;
        Node p = start;
        boolean again;
        do {
            again = false;
            if (eq(p, p.next) || ar(p.prev, p, p.next) == 0) {
                remove(p);
                p = end = p.prev;
                if (p == p.next) break;
                again = true;
            } else p = p.next;
        } while (again || p != end);
        return end;
    }

    static void earcut(Node ear, List<int[]> tris, int pass) {
        if (ear == null) return;
        Node stop = ear;
        while (ear.prev != ear.next) {
            Node prev = ear.prev, next = ear.next;
            if (isEar(ear)) {
                tris.add(new int[]{prev.i, ear.i, next.i});
                remove(ear);
                ear = next.next;
                stop = next.next;
                continue;
            }
            ear = next;
            if (ear == stop) {
                if (pass == 0) earcut(filter(ear, null), tris, 1);
                else if (pass == 1) {
                    ear = cure(filter(ear, null), tris);
                    earcut(ear, tris, 2);
                } else if (pass == 2) split(ear, tris);
                break;
            }
        }
    }

    static boolean isEar(Node ear) {
        Node a = ear.prev, b = ear, c = ear.next;
        if (ar(a, b, c) >= 0) return false;
        Node p = c.next;
        while (p != a) {
            if (inTri(a.x, a.y, b.x, b.y, c.x, c.y, p.x, p.y) && ar(p.prev, p, p.next) >= 0) return false;
            p = p.next;
        }
        return true;
    }

    static boolean inTri(double ax, double ay, double bx, double by, double cx, double cy, double px, double py) {
        return (cx - px) * (ay - py) >= (ax - px) * (cy - py) && (ax - px) * (by - py) >= (bx - px) * (ay - py) && (bx - px) * (cy - py) >= (cx - px) * (by - py);
    }

    static Node cure(Node start, List<int[]> tris) {
        Node p = start;
        do {
            Node a = p.prev, b = p.next.next;
            if (!eq(a, b) && intersects(a, p, p.next, b) && locallyInside(a, b) && locallyInside(b, a)) {
                tris.add(new int[]{a.i, p.i, b.i});
                remove(p);
                remove(p.next);
                p = start = b;
            }
            p = p.next;
        } while (p != start);
        return filter(p, null);
    }

    static void split(Node start, List<int[]> tris) {
        Node a = start;
        do {
            Node b = a.next.next;
            while (b != a.prev) {
                if (a.i != b.i && validDiagonal(a, b)) {
                    Node c = splitPoly(a, b);
                    a = filter(a, a.next);
                    c = filter(c, c.next);
                    earcut(a, tris, 0);
                    earcut(c, tris, 0);
                    return;
                }
                b = b.next;
            }
            a = a.next;
        } while (a != start);
    }

    static Node eliminateHoles(double[] d, int[] holeStart, int[] holeEnd, Node outer) {
        ArrayList<Node> q = new ArrayList<>();
        for (int h = 0; h < holeStart.length; h++) {
            Node list = ring(d, holeStart[h], holeEnd[h], false);
            if (list == null) continue;
            Node p = list, left = list;
            do {
                if (p.x < left.x || (p.x == left.x && p.y < left.y)) left = p;
                p = p.next;
            } while (p != list);
            q.add(left);
        }
        q.sort((a, b) -> Double.compare(a.x, b.x));
        for (Node h : q) outer = eliminateHole(h, outer);
        return outer;
    }

    static Node eliminateHole(Node hole, Node outer) {
        Node bridge = findBridge(hole, outer);
        if (bridge == null) return outer;
        Node rev = splitPoly(bridge, hole);
        filter(rev, rev.next);
        return filter(bridge, bridge.next);
    }

    static Node findBridge(Node hole, Node outer) {
        Node p = outer, m = null;
        double hx = hole.x, hy = hole.y, qx = Double.NEGATIVE_INFINITY;
        do {
            if (hy <= p.y && hy >= p.next.y && p.next.y != p.y) {
                double x = p.x + (hy - p.y) * (p.next.x - p.x) / (p.next.y - p.y);
                if (x <= hx && x > qx) {
                    qx = x;
                    m = p.x < p.next.x ? p : p.next;
                    if (x == hx) return m;
                }
            }
            p = p.next;
        } while (p != outer);
        if (m == null) return null;
        Node stop = m;
        double mx = m.x, my = m.y, tanMin = Double.POSITIVE_INFINITY;
        p = m;
        do {
            if (hx >= p.x && p.x >= mx && hx != p.x && inTri(hy < my ? hx : qx, hy, mx, my, hy < my ? qx : hx, hy, p.x, p.y)) {
                double tan = Math.abs(hy - p.y) / (hx - p.x);
                if (locallyInside(p, hole) && (tan < tanMin || (tan == tanMin && (p.x > m.x || (p.x == m.x && sectorContains(m, p)))))) {
                    m = p;
                    tanMin = tan;
                }
            }
            p = p.next;
        } while (p != stop);
        return m;
    }

    static boolean sectorContains(Node m, Node p) {
        return ar(m.prev, m, p.prev) < 0 && ar(p.next, m, m.next) < 0;
    }

    static boolean validDiagonal(Node a, Node b) {
        return a.next.i != b.i && a.prev.i != b.i && !intersectsPolygon(a, b)
                && (locallyInside(a, b) && locallyInside(b, a) && middleInside(a, b) && (ar(a.prev, a, b.prev) != 0 || ar(a, b.prev, b) != 0)
                || eq(a, b) && ar(a.prev, a, a.next) > 0 && ar(b.prev, b, b.next) > 0);
    }

    static int sign(double v) {
        return v > 0 ? 1 : v < 0 ? -1 : 0;
    }

    static boolean onSeg(Node p, Node q, Node r) {
        return q.x <= Math.max(p.x, r.x) && q.x >= Math.min(p.x, r.x) && q.y <= Math.max(p.y, r.y) && q.y >= Math.min(p.y, r.y);
    }

    static boolean intersects(Node p1, Node q1, Node p2, Node q2) {
        int o1 = sign(ar(p1, q1, p2)), o2 = sign(ar(p1, q1, q2)), o3 = sign(ar(p2, q2, p1)), o4 = sign(ar(p2, q2, q1));
        if (o1 != o2 && o3 != o4) return true;
        if (o1 == 0 && onSeg(p1, p2, q1)) return true;
        if (o2 == 0 && onSeg(p1, q2, q1)) return true;
        if (o3 == 0 && onSeg(p2, p1, q2)) return true;
        return o4 == 0 && onSeg(p2, q1, q2);
    }

    static boolean intersectsPolygon(Node a, Node b) {
        Node p = a;
        do {
            if (p.i != a.i && p.next.i != a.i && p.i != b.i && p.next.i != b.i && intersects(p, p.next, a, b)) return true;
            p = p.next;
        } while (p != a);
        return false;
    }

    static boolean locallyInside(Node a, Node b) {
        return ar(a.prev, a, a.next) < 0 ? ar(a, b, a.next) >= 0 && ar(a, a.prev, b) >= 0 : ar(a, b, a.prev) < 0 || ar(a, a.next, b) < 0;
    }

    static boolean middleInside(Node a, Node b) {
        Node p = a;
        boolean in = false;
        double px = (a.x + b.x) / 2, py = (a.y + b.y) / 2;
        do {
            if ((p.y > py) != (p.next.y > py) && p.next.y != p.y && px < (p.next.x - p.x) * (py - p.y) / (p.next.y - p.y) + p.x) in = !in;
            p = p.next;
        } while (p != a);
        return in;
    }

    static Node splitPoly(Node a, Node b) {
        Node a2 = new Node(a.i, a.x, a.y), b2 = new Node(b.i, b.x, b.y), an = a.next, bp = b.prev;
        a.next = b;
        b.prev = a;
        a2.next = an;
        an.prev = a2;
        b2.next = a2;
        a2.prev = b2;
        bp.next = b2;
        b2.prev = bp;
        return b2;
    }

    // ------------------------------------------------------------------ 輸出用的網格
    static final class Mesh {
        final ArrayList<double[]> v = new ArrayList<>();   // x, y, nx, ny, 類別, 旗標
        final ArrayList<Integer> idx = new ArrayList<>();
        double triArea;
    }

    static int nHid, nVis;
    static double badArea;

    interface Hidden {
        /** 邊的中點 (mx,my)、指向沒有顏色那一側的單位法線 (nx,ny)、這一塊的顏色類別：這條邊要不要省掉反鋸齒邊。 */
        boolean test(double mx, double my, double nx, double ny, int cls);
    }

    /** 一塊（外圈＋洞）：三角化，再加外圈（反鋸齒邊或裙邊）。 */
    static void emit(Mesh m, int cls, double[] outer, List<double[]> holes, Hidden hidden) {
        int total = outer.length / 2;
        for (double[] h : holes) total += h.length / 2;
        double[] d = new double[total * 2];
        System.arraycopy(outer, 0, d, 0, outer.length);
        int[] hs = new int[holes.size()], he = new int[holes.size()];
        int o = outer.length / 2;
        for (int h = 0; h < holes.size(); h++) {
            System.arraycopy(holes.get(h), 0, d, o * 2, holes.get(h).length);
            hs[h] = o;
            o += holes.get(h).length / 2;
            he[h] = o;
        }
        int base = m.v.size();
        for (int i = 0; i < total; i++) m.v.add(new double[]{d[i * 2], d[i * 2 + 1], 0, 0, cls, 0});
        Node on = ring(d, 0, outer.length / 2, true);
        if (on == null || on.next == on.prev) return;
        if (hs.length > 0) on = eliminateHoles(d, hs, he, on);
        List<int[]> tris = new ArrayList<>();
        earcut(on, tris, 0);
        for (int[] t : tris) {
            m.idx.add(base + t[0]); m.idx.add(base + t[1]); m.idx.add(base + t[2]);
            m.triArea += Math.abs((d[t[1] * 2] - d[t[0] * 2]) * (d[t[2] * 2 + 1] - d[t[0] * 2 + 1]) - (d[t[2] * 2] - d[t[0] * 2]) * (d[t[1] * 2 + 1] - d[t[0] * 2 + 1])) / 2;
        }
        double exp = Math.abs(areaOf(outer)), got = 0;
        for (double[] h : holes) exp -= Math.abs(areaOf(h));
        for (int[] t : tris) got += Math.abs((d[t[1] * 2] - d[t[0] * 2]) * (d[t[2] * 2 + 1] - d[t[0] * 2 + 1]) - (d[t[2] * 2] - d[t[0] * 2]) * (d[t[1] * 2 + 1] - d[t[0] * 2 + 1])) / 2;
        if (Math.abs(exp - got) > 0.05) { badArea += Math.abs(exp - got); System.out.printf("  三角化面積不符：應為 %.2f，得到 %.2f（%d 點、%d 個洞，起點 %.1f,%.1f）%n", exp, got, total, holes.size(), d[0], d[1]); }
        fringe(m, base, d, 0, outer.length / 2, false, hidden);
        for (int h = 0; h < hs.length; h++) fringe(m, base, d, hs[h], he[h], true, hidden);
    }

    static void fringe(Mesh m, int base, double[] d, int s, int e, boolean isHole, Hidden hidden) {
        int n = e - s;
        double[] nx = new double[n], ny = new double[n];
        boolean[] hid = new boolean[n];
        // 每條邊的單位法線（先取行進方向的右手邊），再用最長的一條邊實測右手邊在圈內還是圈外
        int longest = 0;
        double ll = -1;
        for (int i = 0; i < n; i++) {
            int a = s + i, b = s + (i + 1) % n;
            double dx = d[b * 2] - d[a * 2], dy = d[b * 2 + 1] - d[a * 2 + 1], l = Math.hypot(dx, dy);
            nx[i] = dy / l;
            ny[i] = -dx / l;
            if (l > ll) { ll = l; longest = i; }
        }
        int la = s + longest, lb = s + (longest + 1) % n;
        boolean rightInLoop = inside(d, s, e, (d[la * 2] + d[lb * 2]) / 2 + nx[longest] * 0.004, (d[la * 2 + 1] + d[lb * 2 + 1]) / 2 + ny[longest] * 0.004);
        // 要的是指向「沒有這個顏色」的那一側：外圈＝圈外，洞＝圈內
        boolean flip = rightInLoop != isHole;
        for (int i = 0; i < n; i++) {
            if (flip) { nx[i] = -nx[i]; ny[i] = -ny[i]; }
            int a = s + i, b = s + (i + 1) % n;
            double mx = (d[a * 2] + d[b * 2]) / 2, my = (d[a * 2 + 1] + d[b * 2 + 1]) / 2;
            hid[i] = hidden.test(mx, my, nx[i], ny[i], (int) m.v.get(base + s)[4]);
        }
        int[] outer = new int[n];
        for (int i = 0; i < n; i++) {
            int pe = (i + n - 1) % n;
            outer[i] = -1;
            if (hid[pe] && hid[i]) continue;
            // 相鄰兩條邊的法線合成外擴方向（尖角限制長度）；只有一邊看得到時就用那一邊的法線
            double ax = nx[pe] + nx[i], ay = ny[pe] + ny[i], den = 1 + nx[pe] * nx[i] + ny[pe] * ny[i];
            double vx, vy;
            if (hid[pe]) { vx = nx[i]; vy = ny[i]; }
            else if (hid[i]) { vx = nx[pe]; vy = ny[pe]; }
            else if (den < 0.05) { vx = nx[i]; vy = ny[i]; }
            else { vx = ax / den; vy = ay / den; }
            double l = Math.hypot(vx, vy);
            if (l > MITER) { vx *= MITER / l; vy *= MITER / l; }
            outer[i] = m.v.size();
            m.v.add(new double[]{d[(s + i) * 2], d[(s + i) * 2 + 1], vx, vy, m.v.get(base + s + i)[4], 2});
        }
        for (int i = 0; i < n; i++) {
            if (hid[i]) { nHid++; continue; }
            nVis++;
            int j = (i + 1) % n, a = base + s + i, b = base + s + j;
            m.idx.add(a); m.idx.add(b); m.idx.add(outer[j]);
            m.idx.add(a); m.idx.add(outer[j]); m.idx.add(outer[i]);
        }
    }

    // ------------------------------------------------------------------ 主程式
    static final double RX0 = -100, RX1 = 580, RS = 2, RYB = 286;   // 遮蔽計算用的點陣範圍
    static final double INF = 1e6;

    /** 每一欄：從哪個 y 開始一路蓋到畫面底（沒蓋到底＝INF）。 */
    static double[] solid(Area sil) {
        int w = (int) ((RX1 - RX0) * RS), h = (int) (300 * RS);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = img.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        AffineTransform t = new AffineTransform();
        t.scale(RS, RS);
        t.translate(-RX0, 0);
        g.fill(t.createTransformedShape(sil));
        g.dispose();
        double[] out = new double[w];
        int yb = (int) (RYB * RS);
        for (int x = 0; x < w; x++) {
            int y = yb;
            while (y >= 0 && (img.getRaster().getSample(x, y, 0) > 0)) y--;
            out[x] = y == yb ? INF : (y + 2) / RS;
        }
        return out;
    }

    /** 以視差係數 [k0] 的東西為準，x 在 [xa, xb] 這一段「一定被第 first 層以後的山蓋住」的 y。 */
    static double cover(double[][] solid, double[] K, int first, double k0, double xa, double xb) {
        double best = INF;
        for (int j = first; j < solid.length; j++) {
            double dx = 240 * Math.abs(K[j] - k0) * PARMAX + 1.5, dy = 135 * 0.35 * Math.abs(K[j] - k0) * PARMAX + 1.5;
            int a = (int) Math.floor((xa - dx - RX0) * RS), b = (int) Math.ceil((xb + dx - RX0) * RS);
            double m = 0;
            for (int x = a; x <= b; x++) m = Math.max(m, x < 0 || x >= solid[j].length ? INF : solid[j][x]);
            best = Math.min(best, m + dy);
        }
        return best;
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 2) TOL = Double.parseDouble(args[2]);
        if (args.length > 3) AMIN = Double.parseDouble(args[3]);
        if (args.length > 4) ERODE = Double.parseDouble(args[4]);
        if (args.length > 5) DEEP_TOL = Double.parseDouble(args[5]);
        if (args.length > 6) CONTRAST = Double.parseDouble(args[6]);
        Map<String, Object> root = map(new Json(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8)).value());
        Map<String, Object> svg = map(root.get("svg"));
        double sx = num(svg.get("sx")), ox = num(svg.get("ox")), oy = num(svg.get("oy"));
        Map<String, Object> colors = map(root.get("colors"));
        List<Object> layers = list(root.get("layers"));
        int nl = layers.size();
        double[] K = new double[nl], topY = new double[nl];
        ArrayList<ArrayList<Object[]>> G = new ArrayList<>();
        double[][] solid = new double[nl][];
        for (int li = 0; li < nl; li++) {
            Map<String, Object> L = map(layers.get(li));
            K[li] = num(L.get("K"));
            topY[li] = num(L.get("topY"));
            ArrayList<Object[]> shapes = new ArrayList<>();
            Map<String, Object> base = map(L.get("base"));
            shapes.add(new Object[]{cls((String) base.get("c")), new Area(loops(list(base.get("loops"))))});
            for (Object eo : list(L.get("ext"))) shapes.add(new Object[]{cls((String) map(eo).get("c")), new Area(loops(list(map(eo).get("loops"))))});
            List<Object> clipLoops = list(L.get("clip"));
            Area clip = clipLoops.isEmpty() ? null : new Area(loops(clipLoops));
            for (Object io : list(L.get("items"))) {
                Map<String, Object> it = map(io);
                Area a = flat(svgPath((String) it.get("d"), sx, ox, oy));
                if (clip != null && it.get("clip") != null && num(it.get("clip")) == 1) a.intersect(clip);
                shapes.add(new Object[]{cls((String) it.get("c")), a});
            }
            // 同一種顏色、中間沒有被別的顏色壓到的色塊併成一塊（少重疊、少頂點），疊放順序不變
            ArrayList<Object[]> groups = new ArrayList<>();
            for (Object[] sh : shapes) {
                int c = (Integer) sh[0];
                Area a = (Area) sh[1];
                if (a.isEmpty()) continue;
                Rectangle2D bb = a.getBounds2D();
                int g = groups.size() - 1;
                boolean ok = true;
                for (; g >= 0; g--) {
                    Object[] gr = groups.get(g);
                    if ((Integer) gr[0] == c) break;
                    Area ga = (Area) gr[1];
                    if (ga.getBounds2D().intersects(bb)) {
                        Area t = new Area(ga);
                        t.intersect(a);
                        if (!t.isEmpty()) { ok = false; break; }
                    }
                }
                if (ok && g >= 0) ((Area) groups.get(g)[1]).add(a);
                else groups.add(new Object[]{c, new Area(a)});
            }
            G.add(groups);
            Area sil = new Area();
            for (Object[] gr : groups) sil.add((Area) gr[1]);
            solid[li] = solid(sil);
            if (System.getProperty("dbg") != null) {
                BufferedImage img = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new java.awt.Color(40, 60, 120)); g.fillRect(0, 0, 1920, 1080);
                g.scale(4, 4);
                int[] cc = {0x101010, 0xfff0e0, 0xffffff, 0x9090c0, 0x303048, 0x484868, 0x707098, 0x8888b8, 0xb0b0e0, 0x202030};
                for (Object[] gr : groups) { g.setColor(new java.awt.Color(cc[(Integer) gr[0]])); g.fill((Area) gr[1]); }
                g.dispose();
                javax.imageio.ImageIO.write(img, "png", new java.io.File(System.getProperty("dbg") + li + ".png"));
            }
            System.out.println("層 " + li + " " + L.get("name") + " 色塊 " + shapes.size() + " → " + groups.size());
        }

        for (int c = 0; c < NCLS; c++) {
            CLS[c][0] = num(list(colors.get("st" + c)).get(0));
            CLS[c][1] = num(list(colors.get("st" + c)).get(1));
        }
        DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(args[1])));
        out.writeInt(0x59534831);
        out.writeInt(nl);
        out.writeFloat((float) PARMAX);
        for (int c = 0; c < NCLS; c++) {
            List<Object> lc = list(colors.get("st" + c));
            out.writeFloat((float) num(lc.get(0)));
            out.writeFloat((float) num(lc.get(1)));
        }
        final int NS = 121;
        out.writeInt(NS);
        out.writeFloat(4f);
        for (int i = 0; i < nl; i++) {
            for (int s = 0; s < NS; s++) out.writeFloat((float) Math.min(300, cover(solid, K, i, 0, s * 4 - 4, s * 4 + 4)));
        }

        int tv = 0, ti = 0;
        double fill = 0;
        for (int li = 0; li < nl; li++) {
            // 切掉一定被前面蓋住的、畫面外的
            Path2D.Double cutP = new Path2D.Double();
            boolean first = true;
            for (double x = RX0; x <= RX1; x += 6) {
                double y = Math.min(1000, cover(solid, K, li + 1, K[li], x - 6, x + 6));
                if (first) cutP.moveTo(x, y);
                else cutP.lineTo(x, y);
                first = false;
            }
            cutP.lineTo(RX1, 2000);
            cutP.lineTo(RX0, 2000);
            cutP.closePath();
            final Area cut = new Area(cutP);
            double mx = 240 * K[li] * PARMAX + 2, my = 135 * 0.35 * K[li] * PARMAX + 2;
            final Rectangle2D.Double view = new Rectangle2D.Double(-mx, -50, 480 + 2 * mx, 50 + 270 + my);
            final boolean hasCut = li + 1 < nl && System.getProperty("cut") != null;
            final Mask mask = new Mask();
            // edge 的分類：0＝看得到（加反鋸齒邊）、1＝被切掉的那條線或深埋在後面的色塊底下（什麼都不加）
            // 這一層畫完之後每個位置最上面是哪一種顏色（0＝沒有）
            final Mask top = new Mask();
            for (Object[] gr : G.get(li)) {
                Area t = new Area((Area) gr[1]);
                if (hasCut) t.subtract(cut);
                t.intersect(new Area(view));
                top.g.setColor(new java.awt.Color(((Integer) gr[0] + 1) * 16, 0, 0));
                top.add(t);
            }
            final double[][] LD = CLS;
            Hidden hid = (ex, ey, nx, ny, cls) -> {
                double x = ex + nx * 0.3, y = ey + ny * 0.3;
                // 被切掉的那條線、畫面外
                if (!view.contains(x, y) || (hasCut && cut.contains(x, y))) return true;
                // 整條邊埋在後面的色塊底下（往裡一點也還是被蓋住）
                if (mask.at(x, y) && mask.at(ex, ey) && mask.at(ex - nx * 0.15, ey - ny * 0.15)) return true;
                // 另一側的顏色幾乎一樣：鋸齒看不出來
                int o = top.val(x, y);
                if (o == 0) return false;
                o--;
                return Math.abs(LD[o][0] - LD[cls][0]) + 0.6 * Math.abs(LD[o][1] - LD[cls][1]) < CONTRAST;
            };
            Mesh m = new Mesh();
            double want = 0;
            int np = 0;
            ArrayList<Object[]> gl = G.get(li);
            // 從最上面的色塊往回處理：每一塊先挖掉「一定被後面的色塊蓋住」的部分（後面色塊的聯集往內縮 ERODE）
            Mesh[] meshes = new Mesh[gl.size()];
            Area later = new Area();
            for (int gi = gl.size() - 1; gi >= 0; gi--) {
                Area ar = (Area) gl.get(gi)[1];
                if (hasCut) ar.subtract(cut);
                ar.intersect(new Area(view));
                Area orig = new Area(ar);
                if (!later.isEmpty() && !ar.isEmpty()) {
                    Rectangle2D bb = ar.getBounds2D();
                    Area near = new Area(new Rectangle2D.Double(bb.getX() - 3, bb.getY() - 3, bb.getWidth() + 6, bb.getHeight() + 6));
                    near.intersect(later);
                    if (!near.isEmpty()) {
                        // 往後面的色塊底下多墊 UNDER 這麼寬：兩塊剛好相接的地方各自簡化後也不會露出縫
                        Area grow = flat(new java.awt.BasicStroke((float) (2 * UNDER), java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND).createStrokedShape(ar));
                        grow.intersect(near);
                        ar.subtract(erode(near, ERODE));
                        if (UNDER > 0) ar.add(grow);
                    }
                }
                ArrayList<double[]> loops = new ArrayList<>();
                for (double[] p : polys(ar)) {
                    double[] s2 = simplify(p, mask, top);
                    if (s2 != null) loops.add(s2);
                }
                Mesh gm = new Mesh();
                meshes[gi] = gm;
                int c = (Integer) gl.get(gi)[0];
                int n = loops.size();
                int[] depth = new int[n], parent = new int[n];
                double[][] bb = new double[n][];
                for (int i = 0; i < n; i++) bb[i] = bounds(loops.get(i));
                for (int i = 0; i < n; i++) {
                    parent[i] = -1;
                    double[] p = loops.get(i);
                    double bestA = Double.MAX_VALUE;
                    for (int j = 0; j < n; j++) {
                        if (j == i || p[0] < bb[j][0] || p[0] > bb[j][2] || p[1] < bb[j][1] || p[1] > bb[j][3]) continue;
                        double[] q = loops.get(j);
                        if (inside(q, p[0], p[1]) && inside(q, p[2], p[3])) {
                            depth[i]++;
                            double aa = Math.abs(areaOf(q));
                            if (aa < bestA) { bestA = aa; parent[i] = j; }
                        }
                    }
                }
                for (int i = 0; i < n; i++) {
                    if (depth[i] % 2 != 0) continue;
                    double area = Math.abs(areaOf(loops.get(i)));
                    if (area < AMIN) continue;                       // 不到一個像素的碎片
                    ArrayList<double[]> holes = new ArrayList<>();
                    for (int j = 0; j < n; j++) if (depth[j] % 2 == 1 && parent[j] == i && Math.abs(areaOf(loops.get(j))) >= AMIN) holes.add(loops.get(j));
                    emit(gm, c, loops.get(i), holes, hid);
                    np++;
                }
                want += areaOf(ar);
                later.add(orig);
                mask.add(orig);
            }
            for (Mesh gm : meshes) {
                int base = m.v.size();
                m.v.addAll(gm.v);
                for (int i : gm.idx) m.idx.add(base + i);
                m.triArea += gm.triArea;
            }
            if (System.getProperty("verify") != null) {
                // 檢查：網格實際蓋到的範圍（不含反鋸齒邊）有沒有少於這一層該蓋的範圍
                Mask want2 = new Mask(), got = new Mask();
                want2.add(later);
                Path2D.Double tp = new Path2D.Double(Path2D.WIND_NON_ZERO);
                for (int t = 0; t + 2 < m.idx.size(); t += 3) {
                    double[] a = m.v.get(m.idx.get(t)), b2 = m.v.get(m.idx.get(t + 1)), c2 = m.v.get(m.idx.get(t + 2));
                    if (a[5] != 0 || b2[5] != 0 || c2[5] != 0) continue;
                    tp.reset();
                    tp.moveTo(a[0], a[1]); tp.lineTo(b2[0], b2[1]); tp.lineTo(c2[0], c2[1]); tp.closePath();
                    got.g.fill(tp);
                }
                int miss = 0;
                for (int y = 2; y < got.h - 2; y++) {
                    for (int x = 2; x < got.w - 2; x++) {
                        int o = y * got.w + x;
                        if (got.px[o] != 0) continue;
                        boolean in = true;
                        for (int j = -2; j <= 2 && in; j++) for (int i = -2; i <= 2 && in; i++) in = want2.px[o + j * got.w + i] != 0;
                        if (in) { if (miss++ % 40 == 0 && miss < 400) System.out.printf("    缺 %.2f,%.2f%n", x / Mask.S + Mask.X0, y / Mask.S + Mask.Y0); }
                    }
                }
                System.out.println("  檢查：缺 " + miss + " 格");
                String vc = System.getProperty("vcrop");
                if (vc != null && Integer.parseInt(vc.split(",")[0]) == li) {
                    String[] q = vc.split(",");
                    double cx0 = Double.parseDouble(q[1]), cy0 = Double.parseDouble(q[2]), cw = Double.parseDouble(q[3]), chh = Double.parseDouble(q[4]);
                    int z = (int) (960 / cw);
                    BufferedImage ci = new BufferedImage((int) (cw * z), (int) (chh * z), BufferedImage.TYPE_INT_RGB);
                    for (int y = 0; y < ci.getHeight(); y++) for (int x = 0; x < ci.getWidth(); x++) {
                        double lx2 = cx0 + (x + 0.5) / z, ly2 = cy0 + (y + 0.5) / z;
                        ci.setRGB(x, y, got.at(lx2, ly2) ? 0x207020 : want2.at(lx2, ly2) ? 0xff2020 : 0x000030);
                    }
                    Graphics2D g2 = ci.createGraphics();
                    g2.setColor(java.awt.Color.WHITE);
                    for (int t = 0; t + 2 < m.idx.size(); t += 3) {
                        double[] a = m.v.get(m.idx.get(t)), b2 = m.v.get(m.idx.get(t + 1)), c2 = m.v.get(m.idx.get(t + 2));
                        if (a[5] != 0 || b2[5] != 0 || c2[5] != 0) continue;
                        double[][] tr = {a, b2, c2};
                        for (int e = 0; e < 3; e++) g2.drawLine((int) ((tr[e][0] - cx0) * z), (int) ((tr[e][1] - cy0) * z), (int) ((tr[(e + 1) % 3][0] - cx0) * z), (int) ((tr[(e + 1) % 3][1] - cy0) * z));
                    }
                    javax.imageio.ImageIO.write(ci, "png", new java.io.File(System.getProperty("vout")));
                }
            }
            if (m.v.size() > 65535) throw new IllegalStateException("頂點太多 " + m.v.size());
            out.writeFloat((float) K[li]);
            out.writeFloat((float) topY[li]);
            out.writeInt(m.v.size());
            out.writeInt(m.idx.size());
            for (double[] p : m.v) {
                out.writeShort((int) Math.rint(p[0] * Q));
                out.writeShort((int) Math.rint(p[1] * Q));
                out.writeByte((int) Math.rint(p[2] * NQ));
                out.writeByte((int) Math.rint(p[3] * NQ));
                out.writeByte((int) p[4]);
                out.writeByte((int) p[5]);
            }
            for (int i : m.idx) out.writeShort(i);
            tv += m.v.size();
            ti += m.idx.size();
            fill += m.triArea;
            System.out.printf("層 %d 頂點 %d 三角形 %d 面積 %.0f（三角形合計 %.0f）%n", li, m.v.size(), m.idx.size() / 3, want, m.triArea);
        }
        out.close();
        System.out.println("看得到的邊 " + nVis + "、埋住的邊 " + nHid);
        System.out.printf("合計 頂點 %d 三角形 %d 檔案 %d bytes，山的填充量＝%.2f 個畫面%n", tv, ti / 3, Files.size(Paths.get(args[1])), fill / (480 * 270));
    }

    static int cls(String c) {
        return Integer.parseInt(c.substring(2));
    }
}
