package tw.liuli.launcher.ui.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 玻璃需要的背景：給玻璃取樣的小張背景、它的版本（換色時遞增）、整個畫面的大小。 */
@Immutable
class GlassBackdrop(
    val image: ImageBitmap?,
    val version: () -> Long,
    val screen: Size,
    val lensing: Boolean,
)

/**
 * 這一區的玻璃目前完全看不到（主畫面被抽屜蓋住、透明度 0）＝true：不重畫、不重烘。
 * 不處理的話，背景每換一次色，被蓋住的十幾片玻璃照樣在背後重烘、重新錄製。在繪製階段讀取。
 */
val LocalGlassHidden = staticCompositionLocalOf<() -> Boolean> { { false } }

/**
 * 玻璃可以交叉淡化＝true（在繪製階段讀取）。所在的畫面整個半透明時（側邊欄、抽屜開著主畫面變淡、精簡模式切換、整頁淡入淡出）
 * 要回 false：半透明是「每一筆繪圖各自乘透明度」，淡化畫的兩層（上一張＋新的一張疊上去）各乘一次，底下的背景會透出來、
 * 透出的量跟著淡化進度變——每次玻璃更新就閃一下（技術宅狀態列在側邊欄開著時亮度一直抖）。這時直接換圖。
 */
val LocalGlassFade = staticCompositionLocalOf<() -> Boolean> { { true } }

val LocalGlassBackdrop = staticCompositionLocalOf { GlassBackdrop(null, { 0L }, Size.Zero, false) }

/**
 * Liquid Glass 材質。
 *
 * 做法：每一片玻璃在背景執行緒「烘」成一張小圖（[GlassBake]），GPU 每格只是把這張圖填進圓角矩形——一次貼圖填色，
 * 沒有即時模糊、沒有著色器折射，Android 9 的 Mali-470 也畫得動。
 * 烘出來的內容（全部在玻璃「裡面」，外框是乾淨的圓角，不往外暈）：
 * - 中間：霧化的背景（引擎給的 120×68 小圖放大）＋很淡的白霧與由上往下的淡光。
 * - 邊緣是一圈超橢圓的斜面（磨圓的厚玻璃邊，底部最寬；中間平、坡度集中在最外圈），
 *   每個像素依斜面的斜率用 Snell 定律（折射率 1.5）算視線偏折了多少，到霧化的背景上那個位置取樣——安靜、不搶眼。
 *   不做色散（試過折射清楚的背景、分色，邊緣會一格一格地跳，不如沒有）。
 * - 邊緣的亮線是反射（Fresnel）：越斜的地方反射越多，反射的是左上方一盞柔和的白光，所以左上亮、右下暗；反射掉的光不再透過來。
 * - 厚玻璃的邊（光影參考 snell-glass，MIT，只參考做法、沒有搬程式碼）：最外緣一條 0.6dp 的髮絲亮邊（整圈都有、朝光的那側最亮），
 *   往裡約 6dp 第二道比較柔的反光（只在朝光的那側），兩者之間夾一條淡淡的暗縫。
 * 只有背景小圖更新、玻璃的位置或大小改變時才重烘（背景在動時每秒最多十幾次，在背景執行緒）；
 * 焦點動畫只改圖層屬性，不會重烘、也不會重畫。
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(26.dp),
    tint: Float = 0.03f,
    /** 0～1：讓玻璃更亮。在繪製階段讀取。 */
    highlight: () -> Float = { 0f },
    /**
     * 滑入動畫的位移（像素）：玻璃取樣背景時扣掉，以「停下來的位置」為準。
     * 這樣滑動中玻璃的內容不變，整塊面板可以畫成一張圖只移動位置。
     */
    slide: () -> Offset = { Offset.Zero },
    /** true＝動畫中，不更新取樣位置。 */
    frozen: () -> Boolean = { false },
    /** 邊緣的折射帶、色散與亮線。 */
    edge: Boolean = true,
    /** 大片面板的受光：光的位置（0～1 的比例）；null＝不加。在繪製階段讀取。 */
    light: (() -> Offset)? = null,
    /** 第一張烘好時通知（面板等它烘好才開始滑入）。 */
    gate: GlassGate? = null,
): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current
    val hidden = LocalGlassHidden.current
    val fadeOk = LocalGlassFade.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val bake = remember(backdrop.image) { GlassBake(backdrop, edge) }
    bake.gate = gate
    LaunchedEffect(bake) { bake.run() }
    LaunchedEffect(bake) { bake.animateFades() }
    val matrix = remember { android.graphics.Matrix() }
    val rough = remember(backdrop.image) {
        backdrop.image?.let { img ->
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                shader = android.graphics.BitmapShader(img.asAndroidBitmap(), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
            }
        }
    }

    this
        .onGloballyPositioned {
            if (frozen() && origin != Offset.Zero) return@onGloballyPositioned
            // 取整數像素：滑動中位置的浮點誤差不會讓 origin 每格都「改變」而觸發重畫
            val p = it.positionInRoot() - slide()
            val o = Offset(p.x.roundToInt().toFloat(), p.y.roundToInt().toFloat())
            if (o != origin) origin = o
        }
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val path = Path().apply { addOutline(outline) }
            val androidPath = path.asAndroidPath()
            val rr = when (outline) {
                is Outline.Rounded -> outline.roundRect
                else -> RoundRect(0f, 0f, size.width, size.height, 0f, 0f)
            }
            val radii = floatArrayOf(rr.topLeftCornerRadius.x, rr.topRightCornerRadius.x, rr.bottomRightCornerRadius.x, rr.bottomLeftCornerRadius.x)
            val dens = density

            onDrawBehind {
                if (tw.liuli.launcher.ui.bg.PerfProbe.noGlass) return@onDrawBehind
                if (hidden()) return@onDrawBehind   // 先讀這個：看不到的時候不訂閱背景版本，背景怎麼變都不會被叫起來重畫
                if (tw.liuli.launcher.ui.bg.UiTrace.enabled) tw.liuli.launcher.ui.bg.UiTrace.hit("glassDraw${size.width.toInt()}x${size.height.toInt()}")
                val tq = System.nanoTime()
                val v = backdrop.version() // 背景換色時跟著重烘
                @Suppress("UNUSED_VARIABLE") val t = bake.tick // 烘好一張就重畫
                val hl = highlight()
                if (backdrop.image == null || backdrop.screen.width <= 0f) {
                    drawPath(path, Color(0x99141A2E))
                    return@onDrawBehind
                }
                val lp = light?.invoke()
                // 面板滑動中（整塊是一張離屏圖在移動）：已經有烘好的就不再重烘——一重烘，整張離屏圖就得重畫一次
                if (!(frozen() && bake.baked && gate?.baked != false)) bake.request(origin, size, radii, tint, hl, v, dens, lp?.x ?: -1f, lp?.y ?: 0f)
                val paint = bake.paint(matrix)
                // 交叉淡化：新的一張從上一張淡進來（玻璃每秒只換 10 次，中間靠淡化補，看起來是連續流動的）。
                // 兩張都是不透明的圖：先畫上一張、再用透明度 a 蓋上新的一張＝兩張照比例混合
                @Suppress("UNUSED_VARIABLE") val f = bake.frame   // 淡化中每格重畫
                val a = if (fadeOk()) bake.fadeAlpha() else 1f
                val prev = if (paint != null && a < 1f) bake.prevPaint(matrix) else null
                if (paint != null) drawIntoCanvas {
                    val c = it.nativeCanvas
                    if (prev != null) {
                        fillGlass(c, prev, size, radii, androidPath)
                        paint.alpha = (a * 255f + .5f).toInt()
                    }
                    fillGlass(c, paint, size, radii, androidPath)
                    paint.alpha = 255
                }
                // 第一張還沒烘好（剛出現的那一兩格）：直接貼霧化的背景小圖＋同樣的白霧——和烘好的中間幾乎一樣，只差邊緣那一圈，
                // 不會先看到一塊深色的板子再跳成玻璃
                else if (rough != null) drawIntoCanvas {
                    val img = backdrop.image!!
                    matrix.setScale(backdrop.screen.width / img.width, backdrop.screen.height / img.height)
                    matrix.postTranslate(-origin.x, -origin.y)
                    rough.shader.setLocalMatrix(matrix)
                    it.nativeCanvas.drawPath(androidPath, rough)
                    drawPath(path, Color.White.copy(alpha = (tint + .05f).coerceIn(0f, 1f)))
                }
                tw.liuli.launcher.ui.bg.UiTrace.time("glass", System.nanoTime() - tq)
            }
        }
}

/** 把烘好的圖填進玻璃的圓角形狀。 */
private fun fillGlass(c: android.graphics.Canvas, paint: android.graphics.Paint, size: Size, radii: FloatArray, androidPath: android.graphics.Path) {
    if (size.width * size.height > 500_000f) {   // 只有側邊欄、抽屜這種大面板；時鐘、天氣的玻璃會整片淡入淡出（逐筆乘透明度），重疊的地方會多疊一層
        // 大片面板（側邊欄、抽屜）：中間絕大部分是一個不透明、不用反鋸齒的矩形（GPU 不必混合、不必算邊緣覆蓋率），
        // 只有上下兩條含圓角的窄帶才用反鋸齒的路徑。海信上抽屜的玻璃是整個畫面最貴的一筆填色
        val top = kotlin.math.ceil(max(radii[0], radii[1]))
        val bot = kotlin.math.ceil(max(radii[2], radii[3]))
        // 兩條窄帶各往中間多畫 3 像素、先畫；中間的矩形最後蓋上去。
        // 這一片玻璃在布丁變形的圖層裡會被非整數地縮放、位移：不重疊的話，矩形的邊（不反鋸齒、貼齊像素）和窄帶的裁切邊
        // 可能落在不同的像素列，中間露出一條一個像素的縫（閃一格的橫線）
        val lap = 3f
        if (top > 0f) { c.save(); c.clipRect(0f, 0f, size.width, top + lap); c.drawPath(androidPath, paint); c.restore() }
        if (bot > 0f) { c.save(); c.clipRect(0f, size.height - bot - lap, size.width, size.height); c.drawPath(androidPath, paint); c.restore() }
        paint.isAntiAlias = false
        c.drawRect(0f, top, size.width, size.height - bot, paint)
        paint.isAntiAlias = true
    } else c.drawPath(androidPath, paint)
}

/** 一片玻璃「第一張烘好了沒」（可觀察）。面板滑入之前先等它。 */
class GlassGate {
    var baked by mutableStateOf(false)
}

/** 給所有玻璃共用的背景小圖像素（每個版本只讀一次）。 */
private object BackdropPixels {
    var px = IntArray(0); var w = 0; var h = 0
    private var version = Long.MIN_VALUE
    fun sync(image: ImageBitmap, v: Long) {
        if (v == version && px.isNotEmpty()) return
        val b = image.asAndroidBitmap()
        if (px.size != b.width * b.height) px = IntArray(b.width * b.height)
        w = b.width; h = b.height
        b.getPixels(px, 0, w, 0, 0, w, h)
        version = v
    }
}

/** 量測用（ACTION=gllog:1）：每 200 次烘焙要求印一次「跳過／只取色／整個重算」各幾次、重算的原因。 */
private object BakeStats {
    private val n = IntArray(3)
    private var px = 0L
    private val why = HashMap<String, Int>()
    private var since = 0L
    @Volatile var ns = 0L
    fun note(kind: Int, pixels: Int, reason: String? = null) {
        if (!tw.liuli.launcher.ui.bg.GlBackground.verbose) return
        if (since == 0L) since = android.os.SystemClock.uptimeMillis()
        n[kind]++; px += pixels
        if (reason != null) why[reason] = (why[reason] ?: 0) + 1
        if (n.sum() >= 200) {
            val s = (android.os.SystemClock.uptimeMillis() - since) / 1000f
            android.util.Log.i("LiuliGlass", "%.1fs: skip ${n[0]} color ${n[1]} full ${n[2]}, %.0fk px/s, cpu %.0fms/s, why $why".format(s, px / s / 1000f, ns / 1e6f / s))
            n.fill(0); px = 0; why.clear(); since = 0L; ns = 0L
        }
    }
}

/**
 * 一片玻璃的幾何快取（每個像素七個整數，定點數：電視的 CPU 上整數運算比浮點快得多）：
 * [idx] 背景小圖取樣的左上角索引、[w] 雙線性權重（x、y 各 0～256，打包成一個數）、
 * [gw]／[xw] 白霧底值與受光（×65536）、[sh] 明暗（×256）、[tr] 透光比例（×256）、[rf] 反射進來的白光＋抖色（×256）。
 */
private class Geo(val n: Int) {
    val idx = IntArray(n); val w = IntArray(n)
    val gw = IntArray(n); val xw = IntArray(n); val sh = IntArray(n)
    val tr = IntArray(n); val rf = IntArray(n)
}

/** 一片玻璃的烘焙：參數改變時在背景執行緒重算，算好寫回點陣圖。 */
private class GlassBake(private val backdrop: GlassBackdrop, private val edge: Boolean) {
    var tick by mutableIntStateOf(0)
        private set
    var gate: GlassGate? = null
    val baked: Boolean get() = bakedFor != null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private class Req(
        val ox: Float, val oy: Float, val w: Float, val h: Float, val radii: FloatArray,
        val tint: Float, val hl: Float, val version: Long, val density: Float, val lx: Float, val ly: Float,
    ) {
        fun same(o: Req?) = sameGeo(o) && version == o!!.version
        /** 幾何（位置、大小、圓角、霧、光）都一樣，只差背景版本：可以沿用快取的幾何，只重新取色。 */
        fun sameGeo(o: Req?) = o != null && ox == o.ox && oy == o.oy && w == o.w && h == o.h && tint == o.tint && hl == o.hl &&
            lx == o.lx && ly == o.ly && density == o.density && radii.contentEquals(o.radii)
    }

    private var wanted: Req? = null
    private var bitmap: android.graphics.Bitmap? = null
    private var paint: android.graphics.Paint? = null
    private var q = 1
    private var bakedFor: Req? = null
    private var buf = IntArray(0)
    private var geo: Geo? = null
    /** 上一次烘的時候，背景小圖的像素（用來判斷這片玻璃後面的顏色變了多少）。 */
    private var lastSrc = IntArray(0)

    /** 量測用：幾何為什麼要重算。 */
    private fun whyNew(r: Req): String {
        val o = geoFor ?: return "first"
        return when {
            o.ox != r.ox || o.oy != r.oy -> "pos"
            o.w != r.w || o.h != r.h -> "size"
            o.hl != r.hl -> "hl"
            o.lx != r.lx || o.ly != r.ly -> "light"
            o.tint != r.tint -> "tint"
            else -> "other"
        }
    }

    private fun rememberBackdrop() {
        val src = BackdropPixels.px
        if (lastSrc.size != src.size) lastSrc = IntArray(src.size)
        src.copyInto(lastSrc)
    }

    /** 這片玻璃涵蓋的背景小圖範圍（多留 3 格，折射會取到外面一點）裡，任一通道跟上次烘的時候差 3 階以上。 */
    private fun backdropChanged(r: Req, sx: Float, sy: Float, sw: Int, sh: Int): Boolean {
        val src = BackdropPixels.px
        if (lastSrc.size != src.size || src.size != sw * sh) return true
        val x0 = ((r.ox * sx).toInt() - 3).coerceIn(0, sw - 1); val x1 = (((r.ox + r.w) * sx).toInt() + 3).coerceIn(0, sw - 1)
        val y0 = ((r.oy * sy).toInt() - 3).coerceIn(0, sh - 1); val y1 = (((r.oy + r.h) * sy).toInt() + 3).coerceIn(0, sh - 1)
        for (y in y0..y1) {
            val row = y * sw
            for (x in x0..x1) {
                val a = src[row + x]; val b = lastSrc[row + x]
                if (a == b) continue
                if (kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255)) >= 3 ||
                    kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)) >= 3 ||
                    kotlin.math.abs((a and 255) - (b and 255)) >= 3) return true
            }
        }
        return false
    }
    private var geoFor: Req? = null
    private var geoQ = 0
    private var geoSw = 0
    private var geoSh = 0

    fun request(origin: Offset, size: Size, radii: FloatArray, tint: Float, hl: Float, version: Long, density: Float, lx: Float, ly: Float) {
        val image = backdrop.image ?: return
        if (size.width < 2f || size.height < 2f) return
        val r = Req(origin.x, origin.y, size.width, size.height, radii, tint, hl, version, density, lx, ly)
        if (r.same(wanted)) {
            // 參數沒變、但有人在等「烘好了」的通知（面板重新打開）：叫醒一下，讓它回報
            if (gate?.baked == false) wake.trySend(Unit)
            return
        }
        BackdropPixels.sync(image, version)
        wanted = r
        wake.trySend(Unit)
    }

    // ── 交叉淡化（只有「形狀沒變、背景換色」的那種更新才淡化；位置、大小、光改變時直接換，框才不會拖影） ──
    /** 上一張（淡化的起點）：和目前那張輪流寫入。 */
    private var prevBitmap: android.graphics.Bitmap? = null
    private var prevPaintObj: android.graphics.Paint? = null
    private var fadeStartNs = 0L
    private var fadeNs = 0L
    private var lastBakeMs = 0L
    private val fadeWake = Channel<Unit>(Channel.CONFLATED)
    /** 淡化中每格加一（繪製階段讀它，淡化時才會每格重畫）。 */
    var frame by mutableIntStateOf(0)
        private set

    /** 新的一張目前的比例（1＝完全換成新的，不用畫上一張）。 */
    fun fadeAlpha(): Float {
        if (fadeNs <= 0L) return 1f
        val a = (System.nanoTime() - fadeStartNs).toFloat() / fadeNs
        return if (a >= 1f) { fadeNs = 0L; 1f } else max(0f, a)
    }

    /** 淡化的起點那張（大小、粗細跟目前這張一樣才會用到）。 */
    fun prevPaint(m: android.graphics.Matrix): android.graphics.Paint? {
        val p = prevPaintObj ?: return null
        val b = prevBitmap ?: return null
        val cur = bitmap ?: return null
        if (b.width != cur.width || b.height != cur.height) return null
        p.shader.setLocalMatrix(m)   // [paint] 已經把 m 設成這片玻璃的縮放
        return p
    }

    /** 淡化進行中每格叫醒繪製。 */
    suspend fun animateFades() {
        while (true) {
            fadeWake.receive()
            // 照時間結束（玻璃被蓋住時繪製不會跑、不會把 fadeNs 歸零，不能靠它，不然會一直要求下一格）
            while (fadeNs > 0L && System.nanoTime() - fadeStartNs < fadeNs) withFrameNanos { frame++ }
        }
    }

    /** 目前烘好的圖（給圓角矩形填色用）；大小對不上（剛改過大小）就先不用。 */
    fun paint(m: android.graphics.Matrix): android.graphics.Paint? {
        val b = bakedFor ?: return null
        val w = wanted ?: return null
        if (b.w != w.w || b.h != w.h) return null
        val p = paint ?: return null
        m.setScale(q.toFloat(), q.toFloat())
        p.shader.setLocalMatrix(m)
        return p
    }

    suspend fun run() {
        while (true) {
            wake.receive()
            val r = wanted ?: continue
            if (r.same(bakedFor)) { gate?.baked = true; continue }
            val area = r.w * r.h
            // 越大片烘得越粗（中間本來就是模糊的背景，粗一點看不出來）：抽屜 1880×976 用 ÷6，約 5 萬個像素
            val nq = when { area <= 40_000f -> 1; area <= 160_000f -> 2; area <= 500_000f -> 3; area <= 1_000_000f -> 4; else -> 6 }
            val bw = max(1, (r.w / nq + .999f).toInt()); val bh = max(1, (r.h / nq + .999f).toInt())
            if (buf.size != bw * bh) buf = IntArray(bw * bh)
            val out = buf
            val sx = BackdropPixels.w / backdrop.screen.width; val sy = BackdropPixels.h / backdrop.screen.height
            val sw = BackdropPixels.w; val sh = BackdropPixels.h
            // 幾何（取樣位置、折射、反射、受光）只跟玻璃的形狀位置有關：形狀沒變就沿用，背景換色時只重新取色——
            // 海信實測：每片玻璃每秒重算 15 次完整的折射，主畫面上十幾片加起來要吃掉兩個多 CPU 核心
            val g0 = geo
            val reuse = g0 != null && r.sameGeo(geoFor) && g0.n == bw * bh && geoQ == nq && geoSw == sw && geoSh == sh
            // 形狀沒變、這片玻璃後面的背景和上次烘的時候差不到 3 階：看不出差別，不烘（差異會累積，超過門檻才烘下一張）。
            // 慢慢流動的背景，大部分的更新都是這種
            if (reuse && !backdropChanged(r, sx, sy, sw, sh)) {
                bakedFor = r
                gate?.baked = true
                BakeStats.note(0, 0)
                continue
            }
            BakeStats.note(if (reuse) 1 else 2, bw * bh, if (reuse) null else whyNew(r))
            withContext(Dispatchers.Default) {
                val t0 = android.os.SystemClock.currentThreadTimeMillis()
                val n0 = android.os.Debug.threadCpuTimeNanos()
                val g = if (reuse) g0!! else Geo(bw * bh).also { buildGeo(it, bw, bh, nq, r, sx, sy, sw, sh, edge) }
                shade(out, g, bw, bh)
                BakeStats.ns += (android.os.SystemClock.currentThreadTimeMillis() - t0) * 1_000_000L
                GlassRate.addCpu(android.os.Debug.threadCpuTimeNanos() - n0)
                if (!reuse) { geo = g; geoFor = r; geoQ = nq; geoSw = sw; geoSh = sh }
            }
            rememberBackdrop()
            val nowMs = android.os.SystemClock.uptimeMillis()
            val gap = nowMs - lastBakeMs
            lastBakeMs = nowMs
            val cur0 = bitmap
            // 只換色（形狀沒變）而且已經有一張同樣大小的：新的寫進另一張，從目前這張淡化過去。
            // 淡化時間＝這次和上次的間隔（每秒 10 次≈0.1 秒；背景變得慢、隔比較久才烘一張，就淡得慢一點，最多 0.3 秒）
            // 玻璃每秒 15 次以上不淡化：間隔夠短、看不出跳；淡化每格要畫兩層，海信上背景會被擠掉一兩檔解析度
            val fade = GlassRate.fade && GlassRate.perSec < GlassRate.FADE_BELOW && reuse && cur0 != null && cur0.width == bw && cur0.height == bh && gap in 1..2000
            if (fade) {
                var pb = prevBitmap
                if (pb == null || pb.width != bw || pb.height != bh) {
                    pb = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
                    pb.setHasAlpha(false)
                    prevPaintObj = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                        shader = android.graphics.BitmapShader(pb, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
                    }
                }
                // 輪替：目前這張變成起點，新的寫進原本的起點那張
                val pp = prevPaintObj
                prevBitmap = cur0; prevPaintObj = paint
                bitmap = pb; paint = pp
                pb!!.setPixels(out, 0, bw, 0, 0, bw, bh)
                fadeNs = min(gap, 300L).coerceAtLeast(40L) * 1_000_000L
                fadeStartNs = System.nanoTime()
                fadeWake.trySend(Unit)
            } else {
                fadeNs = 0L
                var b = bitmap
                if (b == null || b.width != bw || b.height != bh) {
                    b = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
                    b.setHasAlpha(false)   // 不透明：GPU 填色時不用混合
                    bitmap = b
                    paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                        shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
                    }
                }
                b!!.setPixels(out, 0, bw, 0, 0, bw, bh)
            }
            q = nq
            bakedFor = r
            tick++
            tw.liuli.launcher.ui.bg.UiTrace.hit("bake")
            gate?.baked = true
            // 背景在動時每秒最多烘十幾次：玻璃後面是模糊的背景，慢一兩格看不出來
            // 面板上的光正在移動：馬上接著烘下一張（不然光是一段一段跳過去的）
            val lightMoving = wanted?.let { it.lx != r.lx } == true
            // 下一張只是背景換了顏色（形狀沒變）：跟著背景小圖（每秒幾張見 GlassRate；取色是整數運算、幾何有快取，抽屜一張約幾毫秒），中間交叉淡化。
            // （以前限制每秒 5 張、大片 3 張、直接換，抽屜的玻璃看起來一頓一頓）
            // 海信實測：主畫面十幾片玻璃，每秒各取色 10 次要 0.4 個 CPU 核心
            val onlyColor = wanted?.sameGeo(r) == true
            delay(if (lightMoving) 1L else if (nq >= 3 && !onlyColor) 120L else (GlassRate.intervalMs * .5f).toLong().coerceIn(15L, 60L))
        }
    }

    private companion object {
        // 玻璃的折射率（一般的玻璃）。色散看起來不自然、已經拿掉：三個顏色用同一個折射率，邊緣不會有色邊
        const val N_G = 1.5f
        /** 垂直入射的反射率 ((n−1)/(n+1))²。 */
        const val R0 = .04f
        /** 主光在畫面上的方向（左上，單位向量）：決定髮絲亮邊、第二道反光哪一側亮。 */
        const val LX2 = -.592f
        const val LY2 = -.806f

        /** 超橢圓斜面的高度（0～1）：h(t)＝(1−s⁴)^¼，s＝1−t。 */
        private fun squircleH(t: Float): Float {
            val s = 1f - t
            val s2 = s * s
            return sqrt(sqrt(max(1f - s2 * s2, 0f)))
        }

        /** 超橢圓斜面的斜率 dh/dt＝s³·(1−s⁴)^(−¾)，最陡夾在 10。 */
        private fun squircleSlope(t: Float): Float {
            val s = 1f - t
            val s3 = s * s * s
            val m = max(1f - s3 * s, 1e-4f)
            return min(s3 / (sqrt(m) * sqrt(sqrt(m))), 10f)
        }

        /** 垂直入射的視線穿過斜率為 [slope] 的玻璃表面後，水平方向的偏移量（每單位厚度；正值＝往斜面升高的方向，也就是往玻璃裡面）。 */
        private fun refract(slope: Float, n: Float): Float {
            // 表面法線 N＝(-slope, 1)／len（朝外、朝觀看者），入射 I＝(0, -1)。Snell：T＝ηI＋(η·cosi − √(1 − η²(1 − cos²i)))·N
            val inv = 1f / sqrt(1f + slope * slope)
            val cosi = inv
            val eta = 1f / n
            val k = 1f - eta * eta * (1f - cosi * cosi)
            val coef = eta * cosi - sqrt(k)
            val tx = coef * (-slope * inv)
            val tz = -eta + coef * inv
            return tx / -tz
        }

        /** 一片玻璃的幾何：每個像素的取樣位置、白霧底值、受光、明暗、反射（只跟形狀位置有關，背景換色時不用重算）。 */
        fun buildGeo(geo: Geo, bw: Int, bh: Int, q: Int, r: Req, sx: Float, sy: Float, sw: Int, sh: Int, edge: Boolean) {
            if (sw < 2 || sh < 2) return
            val hw = r.w / 2f; val hh = r.h / 2f
            val short = min(r.w, r.h)
            // 邊緣是一圈超橢圓的斜面（像磨圓的厚玻璃邊）：斜面的寬度＝短邊的 20%，夾在 6～20dp；中間是平的。
            // 超橢圓的坡度集中在最外圈，所以比以前的四分之一圓寬一點，看起來的彎曲範圍差不多
            val bevel0 = if (edge) (short * .20f).coerceIn(6f * r.density, 20f * r.density) else 0f
            val mid = r.tint + .10f * r.hl
            val top = 1f - (1f - mid) * (1f - (.06f + .06f * r.hl))
            val maxX = sw - 1.001f; val maxY = sh - 1.001f
            // 一盞柔和的主光，在左上方、朝向觀看者
            val lxk = -.50f; val lyk = -.68f; val lzk = .54f
            for (y in 0 until bh) {
                val py = (y + .5f) * q
                val cy = py - hh
                // 由上往下的淡光：頂端 top → 0.6 高度處 mid
                val g = top + (mid - top) * (py / (r.h * .6f)).coerceIn(0f, 1f)
                val row = y * bw
                for (x in 0 until bw) {
                    val px = (x + .5f) * q
                    val cx = px - hw
                    val u = (r.ox + px) * sx - .5f
                    val v = (r.oy + py) * sy - .5f
                    var dG = 0f     // 取樣偏移（像素，沿著往外的法線；負的＝往裡面）
                    var nx = 0f; var ny = 0f
                    var fres = 0f; var env = 0f
                    var rimA = 0f; var bandA = 0f; var seamK = 0f
                    if (edge) {
                        // 到圓角矩形邊緣的距離（裡面是負的）與往外的法線
                        val rad = if (cy < 0f) (if (cx < 0f) r.radii[0] else r.radii[1]) else (if (cx < 0f) r.radii[3] else r.radii[2])
                        val rc = min(rad, min(hw, hh))
                        val qx = abs(cx) - hw + rc; val qy = abs(cy) - hh + rc
                        val d: Float
                        if (qx > 0f && qy > 0f) {
                            val l = sqrt(qx * qx + qy * qy)
                            d = l - rc
                            nx = qx / l * (if (cx < 0f) -1f else 1f); ny = qy / l * (if (cy < 0f) -1f else 1f)
                        } else if (qx > qy) { d = qx - rc; nx = if (cx < 0f) -1f else 1f } else { d = qy - rc; ny = if (cy < 0f) -1f else 1f }
                        // 斜面的寬度：底部最寬、上緣次之、兩側最窄（玻璃的形狀本身下厚上薄）
                        val bevel = bevel0 * (.75f + .60f * max(ny, 0f) + .15f * max(-ny, 0f))
                        // 這個像素涵蓋的寬度（像素）：大片面板烘得粗，一個像素涵蓋更寬，細的亮線要在這個範圍裡取平均
                        val foot = max(q.toFloat(), 1.5f)
                        if (d > -bevel) {
                            // 斜面的剖面是超橢圓：高度 h＝B·(1−(1−t)⁴)^¼，t＝離邊緣的距離／斜面寬度。
                            // 中間幾乎是平的，坡度集中在最外面那一小圈（以前是四分之一圓，整條斜面都在彎，邊緣糊成一片）
                            var t = -d / bevel
                            if (t < .04f) t = .04f
                            val hgt = squircleH(t)
                            val slope = squircleSlope(t)
                            // 光線在玻璃裡走的厚度＝這一點的高度＋底下那一層平的玻璃；偏移最多兩個斜面寬
                            val thick = bevel * (hgt + 1.2f)
                            // 折射（Snell）：偏移的方向是往玻璃裡面
                            dG = max(-refract(slope, N_G) * thick, -2f * bevel)
                            // 反射（Fresnel，Schlick 近似）：越斜的地方反射越多；反射進眼睛的是那盞主光加一點環境光。
                            // 最陡的那一圈比一個像素還窄，所以在這個像素涵蓋的範圍內取三點平均
                            val fp = foot / bevel
                            var fSum = 0f; var rSum = 0f
                            for (kk in -1..1) {
                                var tt = -d / bevel + kk * .4f * fp
                                if (tt < .01f) tt = .01f else if (tt > 1f) tt = 1f
                                val sl = squircleSlope(tt)
                                val inv = 1f / sqrt(1f + sl * sl)
                                val om = 1f - inv
                                val f = R0 + (1f - R0) * om * om * om * om * om
                                // 反射方向 R＝I＋2cosi·N，N＝(往外的法線·斜率, 1)·inv
                                val k2 = 2f * inv * inv
                                var sp = k2 * sl * (nx * lxk + ny * lyk) + (-1f + k2) * lzk
                                if (sp < 0f) sp = 0f
                                fSum += f; rSum += f * (.16f + .84f * sp * sp * sp)
                            }
                            fres = fSum / 3f
                            env = rSum / fSum
                        }
                        // 厚玻璃的邊（參考 snell-glass 的光影）：離邊緣 12dp 以內。facing＝這段邊緣朝向那盞主光的程度（−1～1）
                        val dp = r.density
                        if (-d < 12f * dp) {
                            val facing = nx * LX2 + ny * LY2
                            val lit = .5f + .5f * facing
                            // 髮絲亮邊：最外緣一條 0.6dp 的亮線，整圈都有、朝光的那邊最亮。在這個像素涵蓋的範圍內取三點平均
                            var line = 0f
                            for (kk in -1..1) line += exp(-max(-d + kk * .4f * foot, 0f) / (.6f * dp))
                            rimA = (line / 3f * (.15f + .50f * lit * lit)).coerceIn(0f, 1f)
                            // 往裡約 6dp 第二道比較柔的反光（只在朝光的那邊），和亮邊之間夾一條淡淡的暗縫
                            val inset = -d / dp
                            val bz = (inset - 6f) / 3f
                            val f0 = max(facing, 0f)
                            bandA = (exp(-bz * bz) * f0 * sqrt(f0) * .16f).coerceIn(0f, 1f)
                            val sz = (inset - 2.6f) / 1.2f
                            seamK = exp(-sz * sz) * .12f * (1f - .5f * lit)
                        }
                    }
                    val k = row + x
                    val u1 = u + nx * dG * sx; val v1 = v + ny * dG * sy
                    val uu = if (u1 < 0f) 0f else if (u1 > maxX) maxX else u1
                    val vv = if (v1 < 0f) 0f else if (v1 > maxY) maxY else v1
                    val ix = uu.toInt(); val iy = vv.toInt()
                    geo.idx[k] = iy * sw + ix
                    geo.w[k] = ((uu - ix) * 256f).toInt() or (((vv - iy) * 256f).toInt() shl 16)
                    geo.gw[k] = (g * 65536f).toInt()
                    var extra = 0f
                    var shade = 1f
                    if (r.lx >= 0f) {
                        // 大片面板的受光：上緣一道光、一片柔光（跟著焦點那一欄）、往下漸暗
                        val ty = py / r.h
                        val tg = 1f - ty / .5f
                        if (tg > 0f) extra += .09f * tg * tg
                        val ddx = (px / r.w - r.lx) / .34f; val ddy = (ty - r.ly) / .62f
                        val dd2 = ddx * ddx + ddy * ddy
                        if (dd2 < 4f) { val kk = 1f - dd2 / 4f; extra += .13f * kk * kk * kk }
                        shade = 1f - .22f * ty * sqrt(ty)
                    }
                    geo.xw[k] = (extra * 65536f).toInt()
                    geo.sh[k] = (shade * 256f).toInt()
                    // 能量守恆：反射掉的部分不再透過來；反射進來的是白光（沒有顏色）
                    var trF = 1f - fres
                    var rfF = 255f * fres * env
                    // 第二道反光、髮絲亮邊：往白色混（透過來的少一點、白光多一點）；暗縫：兩者一起變暗
                    trF *= 1f - bandA; rfF = rfF * (1f - bandA) + 255f * bandA
                    trF *= 1f - rimA; rfF = rfF * (1f - rimA) + 255f * rimA
                    trF *= 1f - seamK; rfF *= 1f - seamK
                    geo.tr[k] = (trF * 256f).toInt()
                    // 抖色：寫成 8 位元之前加不到一階的規則噪點，大面積的緩漸層不會斷成一條一條
                    val dn = (((x * 5 + y * 11) and 15) + .5f) / 16f
                    geo.rf[k] = ((rfF + dn) * 256f).toInt()
                }
            }
        }

        /** 依目前的背景小圖取色、疊白霧與反射，寫出這片玻璃（每次背景換色都要做，但只剩取樣和幾個乘加）。 */
        fun shade(out: IntArray, geo: Geo, bw: Int, bh: Int) {
            val src = BackdropPixels.px; val sw = BackdropPixels.w
            if (src.isEmpty() || sw < 2) return
            val idx = geo.idx; val wv = geo.w; val gw = geo.gw; val xw = geo.xw; val sh = geo.sh; val trA = geo.tr; val rfA = geo.rf
            val n = bw * bh
            for (k in 0 until n) {
                val i = idx[k]
                val wp = wv[k]
                val wx = wp and 0xFFFF; val wy = wp ushr 16
                val ix = 256 - wx; val iy = 256 - wy
                val a = src[i]; val b = src[i + 1]; val c = src[i + sw]; val d = src[i + sw + 1]
                // 雙線性取樣（定點數，權重 0～256）
                val cr = ((((a shr 16) and 255) * ix + ((b shr 16) and 255) * wx) * iy + (((c shr 16) and 255) * ix + ((d shr 16) and 255) * wx) * wy) ushr 16
                val cg = ((((a shr 8) and 255) * ix + ((b shr 8) and 255) * wx) * iy + (((c shr 8) and 255) * ix + ((d shr 8) and 255) * wx) * wy) ushr 16
                val cb = (((a and 255) * ix + (b and 255) * wx) * iy + ((c and 255) * ix + (d and 255) * wx) * wy) ushr 16
                // 玻璃本身的一點白霧：背景越亮加得越少（亮背景上不會整片發白）；white 是 ×65536 的定點數
                val lum = (cr * 3 + cg * 6 + cb) * 6554 ushr 16          // ÷10
                var white = ((gw[k].toLong() * (65536 - lum * 128)) ushr 16).toInt() + xw[k]
                if (white > 65536) white = 65536
                val shd = sh[k]
                val r0 = cr * shd ushr 8; val g0 = cg * shd ushr 8; val b0 = cb * shd ushr 8
                // 白霧用 screen 疊上去：255−(255−c)(1−white)；再乘透光比例、加反射的白光（×256 的定點數）
                val inv = (65536 - white) ushr 8                          // 0～256
                val tr = trA[k]; val rf = rfA[k]
                var rr = ((65280 - (255 - r0) * inv) * tr ushr 8) + rf
                var gg = ((65280 - (255 - g0) * inv) * tr ushr 8) + rf
                var bb = ((65280 - (255 - b0) * inv) * tr ushr 8) + rf
                rr = rr shr 8; gg = gg shr 8; bb = bb shr 8
                if (rr > 255) rr = 255 else if (rr < 0) rr = 0
                if (gg > 255) gg = 255 else if (gg < 0) gg = 0
                if (bb > 255) bb = 255 else if (bb < 0) bb = 0
                out[k] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
    }
}
