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
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 玻璃需要的背景：給玻璃取樣的小張背景（模糊的，frost 用）、它的版本（換色時遞增）、整個畫面的大小，
 * 以及同一個畫面「清楚」的那一張（[sharp]，邊緣的折射與色散在這張上取樣；沒有就退回用模糊的那張）。
 */
@Immutable
class GlassBackdrop(
    val image: ImageBitmap?,
    val version: () -> Long,
    val screen: Size,
    val lensing: Boolean,
    val sharp: () -> GlassSharp? = { null },
)

/** 清楚（沒有模糊）的背景像素：整個畫面縮成 [w]×[h]。內容由背景引擎的執行緒寫入，兩張輪替。 */
class GlassSharp(val px: IntArray, val w: Int, val h: Int)

/**
 * 一片玻璃的光學參數。名稱、意義、算法都照 snell-glass 的 GlassOptions（見 [liquidGlass] 的說明）；
 * 長度的單位是 dp（snell 是 CSS px：它乘 devicePixelRatio，這裡乘 density）。
 *
 * 沒有搬過來的選項：
 * - blur（frost 的模糊半徑，snell 預設 σ＝9 CSS px）：琉璃的模糊是背景引擎做的一張全畫面小圖（σ≈39 個 1080p 像素≈20dp），
 *   所有玻璃共用，不能每片各自設定。
 * - radius：用 Compose 的 shape；backdrop／background／liveInterval／paused：背景由背景引擎提供。
 */
@Immutable
data class GlassParams(
    /** tone：false＝'light'（往白色洗）、true＝'dark'（往煙燻色洗；這時 liquidGlass 的 tint／highlight 不作用）。 */
    val dark: Boolean = false,
    /** 折射率。1＝不偏折，玻璃約 1.5。 */
    val ior: Float = 1.5f,
    /** 玻璃的厚度（dp）：邊緣的視線可以伸到多遠去取它看到的東西。 */
    val depth: Float = 26f,
    /** 磨圓的邊有多寬（dp）：所有的偏折都發生在這一圈。不會超過圓角半徑。 */
    val bezel: Float = 18f,
    /** 色散：邊緣紅、藍分開多少（紅＝偏移×(1＋色散)，藍＝偏移×(1−色散)）。 */
    val dispersion: Float = .14f,
    /** 0＝清楚、1＝全霧。中間的值是清楚與模糊兩張照比例混合。 */
    val frost: Float = .5f,
    /** 白霧（light：從左上斜斜往右下漸淡的漸層白；dark：由上往下的煙燻）強度，0～約 1.5。 */
    val wash: Float = .14f,
    /** 透過玻璃看到的顏色飽和度。琉璃的背景小圖在引擎裡已經提高過飽和度（expose，×1.35），所以這裡預設 1。 */
    val saturation: Float = 1f,
    /** 亮邊與反光的強度。 */
    val shine: Float = 1f,
    /** 光轉向「游標」的程度 0～1。電視沒有游標：有給 light（大片面板的受光位置）時，光轉向那個位置；預設 0＝固定在左上。 */
    val lightFollow: Float = 0f,
) {
    companion object {
        /**
         * 一般的玻璃（主畫面的按鈕、磚、時鐘卡、技術宅卡片）：邊緣 18dp 的折射帶、清楚與模糊各半——
         * 邊緣看得到背景被拉彎、紅藍分開，中間還有一半的霧，上面的白字讀得到。
         */
        val Default = GlassParams()
        /**
         * 大片面板（側邊欄、抽屜、設定面板；面積超過 50 萬像素的自動用這組）：全霧。
         * 上面是整排的文字清單，而且這種大小是 ÷4～÷6 粗烘的，清楚的折射細節本來就留不住；邊緣照 snell 的做法還留 15% 的清楚影像。
         */
        val Panel = GlassParams(frost = 1f)
        /** snell-glass README 的預設值（CSS px 直接當 dp）。對照用。 */
        val Snell = GlassParams(depth = 50f, bezel = 36f, frost = 0f, wash = .35f, saturation = 1.1f, lightFollow = .8f)
        /** snell-glass 展示頁的那顆膠囊（厚度 44、邊 30、色散 0.14、不霧、白霧 0.85）。對照用。 */
        val Playground = GlassParams(depth = 44f, bezel = 30f, frost = 0f, wash = .85f, saturation = 1.1f, lightFollow = .8f)
    }
}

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
 *
 * 烘出來的內容＝ snell-glass 最後一道著色器（src/shader.ts 的 FRAG，uPass＝2）逐項移植到 CPU（[GlassBake.buildGeo]／[GlassBake.shade]）：
 * - 玻璃是一塊平頂、邊緣磨圓的板子。圓角矩形的距離場求出「往外的方向」，邊緣 [GlassParams.bezel] 寬的一圈是超橢圓的斜面
 *   h(t)＝(1−(1−t)⁴)^¼；垂直往下看的視線在斜面上照 Snell 定律偏折（[GlassParams.ior]），落在 [GlassParams.depth] 底下的背景上——
 *   中間幾乎不變形，所有的彎曲都在磨圓的那一圈，往玻璃中間拉。
 * - 色散：紅、綠、藍沿同一條視線各取一次（偏移 ×(1＋色散)、×1、×(1−色散)），在「清楚」的背景（[GlassBackdrop.sharp]）上取。
 * - 霧（[GlassParams.frost]）：清楚的影像與模糊的背景小圖照比例混合，最外緣保留一點清楚的細節。
 * - 飽和度、白霧（wash）、Fresnel 反光、髮絲亮邊（0.6dp）。
 *   光影是琉璃自己的樣子（docs/ux-design.md 的「玻璃」：白色淡疊色、上緣高光、1dp 厚度邊，不要發光外框）：
 *   white 從左上斜斜往右下漸淡、亮邊沿同一道斜的漸層（左上亮、右下回亮一點，和焦點的 GlassLit 一樣）、
 *   斜面反光只留一點。snell 的光澤帶、18 次方高光、第二道反光與暗縫在電視的小按鈕上像 XP 的果凍按鈕，light 不用（dark 照原始碼）。
 * 琉璃自己另外加的：tint／highlight（一層很淡、背景越亮加得越少的白霧）、大片面板的受光（light）、抖色。
 * 和 snell 不同的地方（都是因為 Mali-470 上不能每格跑著色器）：結果烘成圖、幾何有快取（見 [Geo]），大片面板粗烘；
 * 模糊用背景引擎的全畫面小圖（不是每片各自高斯模糊）；「清楚」的背景解析度是引擎給的（見 BackgroundEngine.sharpScale）。
 *
 * snell-glass：Copyright (c) 2026 Mason Wong，MIT License，https://github.com/masonwongcs/snell-glass
 * （授權全文見 assets/licenses/snell-glass-LICENSE.txt）。
 *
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
    /** 光學參數；null＝依大小自動選（超過 50 萬像素的大片面板用 [GlassParams.Panel]，其餘 [GlassParams.Default]）。 */
    glass: GlassParams? = null,
): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current
    val hidden = LocalGlassHidden.current
    val fadeOk = LocalGlassFade.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val bake = remember(backdrop.image) { GlassBake(backdrop, edge) }
    bake.params = glass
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

/** 給所有玻璃共用的背景小圖像素（每個版本只讀一次），和同一個版本的清楚背景。只在主執行緒寫入。 */
private object BackdropPixels {
    var px = IntArray(0); var w = 0; var h = 0
    /** 清楚的背景（引擎還沒給的時候是 null：退回用模糊的那張）。 */
    var sharp: GlassSharp? = null
    private var sharpPx = IntArray(0)
    private var version = Long.MIN_VALUE
    fun sync(image: ImageBitmap, v: Long, sharpNow: GlassSharp?) {
        if (v == version && px.isNotEmpty()) return
        val b = image.asAndroidBitmap()
        if (px.size != b.width * b.height) px = IntArray(b.width * b.height)
        w = b.width; h = b.height
        b.getPixels(px, 0, w, 0, 0, w, h)
        // 清楚的那張也複製一份（和上面模糊的那張一樣）：引擎的兩份輪替在轉場中（版本不變）還是會一直換，
        // 不複製的話，玻璃可能讀到引擎正在寫的那一份
        sharp = sharpNow?.takeIf { it.w >= 2 && it.h >= 2 && it.px.size >= it.w * it.h }?.let { s ->
            val n = s.w * s.h
            if (sharpPx.size != n) sharpPx = IntArray(n)
            System.arraycopy(s.px, 0, sharpPx, 0, n)
            GlassSharp(sharpPx, s.w, s.h)
        }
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
 * 一片玻璃的幾何快取（每個像素十個整數，定點數：電視的 CPU 上整數運算比浮點快得多）：
 * [idx]／[w] 模糊的背景小圖上，偏折後的取樣位置（左上角索引、雙線性權重：x、y 各 0～256，打包成一個數）；
 * [idxG]／[wG] 清楚的背景上同一個位置（綠色通道；沒有色散的像素三個通道都用它）；
 * [kf] 清楚的那張佔多少（0～256；0＝只取模糊的、256＝只取清楚的），加上 [SPLIT] 旗標＝這個像素紅、藍另外取樣；
 * [gw] 琉璃的白霧底值（背景越亮加得越少）、[xw] snell 的 wash＋大片面板的受光（都是 ×65536）、[sh] 明暗（×256）、
 * [tr] 透光比例（×256）、[rf] 加進來的白光＋抖色（×256）。
 * 紅、藍另外取樣的像素（只有邊緣那一圈）照掃描順序存在 [eR]／[eRw]／[eB]／[eBw]（共 [ne] 個）：取色時用一個游標依序讀，不用每個像素都佔位置。
 */
private class Geo(val n: Int) {
    val idx = IntArray(n); val w = IntArray(n)
    val idxG = IntArray(n); val wG = IntArray(n); val kf = IntArray(n)
    val gw = IntArray(n); val xw = IntArray(n); val sh = IntArray(n)
    val tr = IntArray(n); val rf = IntArray(n)
    var eR = IntArray(0); var eRw = IntArray(0); var eB = IntArray(0); var eBw = IntArray(0)
    var ne = 0
    /** tone＝dark：wash 往煙燻色（0.02）洗，不是往白色。 */
    var dark = false
    /** 飽和度（×256）。 */
    var sat = 256

    fun addSplit(ri: Int, rw: Int, bi: Int, bwt: Int) {
        if (ne == eR.size) {
            val cap = max(256, ne * 2)
            eR = eR.copyOf(cap); eRw = eRw.copyOf(cap); eB = eB.copyOf(cap); eBw = eBw.copyOf(cap)
        }
        eR[ne] = ri; eRw[ne] = rw; eB[ne] = bi; eBw[ne] = bwt
        ne++
    }

    companion object {
        const val SPLIT = 1 shl 16
    }
}

/** 一片玻璃的烘焙：參數改變時在背景執行緒重算，算好寫回點陣圖。 */
private class GlassBake(private val backdrop: GlassBackdrop, private val edge: Boolean) {
    var tick by mutableIntStateOf(0)
        private set
    var gate: GlassGate? = null
    /** 光學參數（null＝依大小自動選）。組合階段寫入。 */
    var params: GlassParams? = null
    val baked: Boolean get() = bakedFor != null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private class Req(
        val ox: Float, val oy: Float, val w: Float, val h: Float, val radii: FloatArray,
        val tint: Float, val hl: Float, val version: Long, val density: Float, val lx: Float, val ly: Float,
        val p: GlassParams,
    ) {
        fun same(o: Req?) = sameGeo(o) && version == o!!.version
        /** 幾何（位置、大小、圓角、霧、光）都一樣，只差背景版本：可以沿用快取的幾何，只重新取色。 */
        fun sameGeo(o: Req?) = o != null && ox == o.ox && oy == o.oy && w == o.w && h == o.h && tint == o.tint && hl == o.hl &&
            lx == o.lx && ly == o.ly && density == o.density && p == o.p && radii.contentEquals(o.radii)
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
            o.p != r.p -> "params"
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

    /** 上一次烘的時候，清楚的背景在這片玻璃範圍裡的像素（只存這一塊）。 */
    private var lastSharp = IntArray(0)
    private var lsX0 = 0; private var lsY0 = 0; private var lsW = 0; private var lsH = 0
    private var lsMapW = 0; private var lsMapH = 0

    /** 這片玻璃在清楚的背景上涵蓋的範圍（多留 3 格）。回傳 x0、y0、寬、高。 */
    private fun sharpRegion(r: Req, sp: GlassSharp, out: IntArray) {
        val tx = sp.w / backdrop.screen.width; val ty = sp.h / backdrop.screen.height
        val x0 = ((r.ox * tx).toInt() - 3).coerceIn(0, sp.w - 1); val x1 = (((r.ox + r.w) * tx).toInt() + 3).coerceIn(0, sp.w - 1)
        val y0 = ((r.oy * ty).toInt() - 3).coerceIn(0, sp.h - 1); val y1 = (((r.oy + r.h) * ty).toInt() + 3).coerceIn(0, sp.h - 1)
        out[0] = x0; out[1] = y0; out[2] = max(0, x1 - x0 + 1); out[3] = max(0, y1 - y0 + 1)
    }
    private val region = IntArray(4)

    private fun rememberSharp(r: Req, sp: GlassSharp?) {
        if (sp == null) { lsW = 0; lsH = 0; return }
        sharpRegion(r, sp, region)
        val x0 = region[0]; val y0 = region[1]; val rw = region[2]; val rh = region[3]
        if (lastSharp.size < rw * rh) lastSharp = IntArray(rw * rh)
        for (y in 0 until rh) System.arraycopy(sp.px, (y0 + y) * sp.w + x0, lastSharp, y * rw, rw)
        lsX0 = x0; lsY0 = y0; lsW = rw; lsH = rh; lsMapW = sp.w; lsMapH = sp.h
    }

    /**
     * 清楚的背景在這片玻璃的範圍裡，任一通道跟上次烘的時候差 [delta] 階以上。
     * [delta]＝3 ÷ 清楚影像最多佔的比例：全霧的面板邊緣只有 15% 是清楚的，清楚的背景要變 20 階，玻璃上才差 3 階。
     */
    private fun sharpChanged(r: Req, sp: GlassSharp?, delta: Int): Boolean {
        if (sp == null) return false
        sharpRegion(r, sp, region)
        val x0 = region[0]; val y0 = region[1]; val rw = region[2]; val rh = region[3]
        if (x0 != lsX0 || y0 != lsY0 || rw != lsW || rh != lsH || sp.w != lsMapW || sp.h != lsMapH || lastSharp.size < rw * rh) return true
        val src = sp.px; val last = lastSharp
        for (y in 0 until rh) {
            val row = (y0 + y) * sp.w + x0; val lrow = y * rw
            for (x in 0 until rw) {
                val a = src[row + x]; val b = last[lrow + x]
                if (a == b) continue
                if (abs(((a shr 16) and 255) - ((b shr 16) and 255)) >= delta ||
                    abs(((a shr 8) and 255) - ((b shr 8) and 255)) >= delta ||
                    abs((a and 255) - (b and 255)) >= delta) return true
            }
        }
        return false
    }
    private var geoFor: Req? = null
    private var geoQ = 0
    private var geoSw = 0
    private var geoSh = 0
    private var geoTw = 0
    private var geoTh = 0

    fun request(origin: Offset, size: Size, radii: FloatArray, tint: Float, hl: Float, version: Long, density: Float, lx: Float, ly: Float) {
        val image = backdrop.image ?: return
        if (size.width < 2f || size.height < 2f) return
        val p = params ?: if (size.width * size.height > 500_000f) GlassParams.Panel else GlassParams.Default
        val r = Req(origin.x, origin.y, size.width, size.height, radii, tint, hl, version, density, lx, ly, p)
        if (r.same(wanted)) {
            // 參數沒變、但有人在等「烘好了」的通知（面板重新打開）：叫醒一下，讓它回報
            if (gate?.baked == false) wake.trySend(Unit)
            return
        }
        BackdropPixels.sync(image, version, backdrop.sharp())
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
            // 清楚的背景：這一張烘的時候從頭到尾用同一份（陣列和大小一起拿，引擎換解析度時不會對不上）
            val sp = BackdropPixels.sharp
            val shW = sp?.w ?: sw; val shH = sp?.h ?: sh
            // 清楚的影像在這片玻璃上最多佔多少（中間 1−frost，最外緣再加 15%·frost）：決定清楚的背景要變多少才值得重烘
            val fr = r.p.frost.coerceIn(0f, 1f)
            val kMax = if (fr <= .001f) 1f else (1f - fr) + (if (edge) .15f * fr else 0f)
            val sharpDelta = if (kMax <= .01f) 256 else (3f / kMax + .999f).toInt()
            // 幾何（取樣位置、折射、反射、受光）只跟玻璃的形狀位置有關：形狀沒變就沿用，背景換色時只重新取色——
            // 海信實測：每片玻璃每秒重算 15 次完整的折射，主畫面上十幾片加起來要吃掉兩個多 CPU 核心
            val g0 = geo
            val reuse = g0 != null && r.sameGeo(geoFor) && g0.n == bw * bh && geoQ == nq && geoSw == sw && geoSh == sh && geoTw == shW && geoTh == shH
            // 形狀沒變、這片玻璃後面的背景和上次烘的時候差不到 3 階：看不出差別，不烘（差異會累積，超過門檻才烘下一張）。
            // 慢慢流動的背景，大部分的更新都是這種
            if (reuse && !backdropChanged(r, sx, sy, sw, sh) && !sharpChanged(r, sp, sharpDelta)) {
                bakedFor = r
                gate?.baked = true
                BakeStats.note(0, 0)
                continue
            }
            BakeStats.note(if (reuse) 1 else 2, bw * bh, if (reuse) null else whyNew(r))
            withContext(Dispatchers.Default) {
                val t0 = android.os.SystemClock.currentThreadTimeMillis()
                val n0 = android.os.Debug.threadCpuTimeNanos()
                val g = if (reuse) g0!! else Geo(bw * bh).also {
                    buildGeo(it, bw, bh, nq, r, sx, sy, sw, sh, shW / backdrop.screen.width, shH / backdrop.screen.height, shW, shH, edge)
                }
                shade(out, g, bw, bh, sp?.px ?: BackdropPixels.px, shW)
                BakeStats.ns += (android.os.SystemClock.currentThreadTimeMillis() - t0) * 1_000_000L
                GlassRate.addCpu(android.os.Debug.threadCpuTimeNanos() - n0)
                if (!reuse) { geo = g; geoFor = r; geoQ = nq; geoSw = sw; geoSh = sh; geoTw = shW; geoTh = shH }
            }
            rememberBackdrop()
            rememberSharp(r, sp)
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
        // ── 以下的光學計算移植自 snell-glass（Copyright (c) 2026 Mason Wong，MIT License，
        //    https://github.com/masonwongcs/snell-glass，src/shader.ts 的 FRAG 與 src/glass.ts；授權全文見 assets/licenses/snell-glass-LICENSE.txt）。
        //    每一段前面附上原本的 GLSL。 ──

        /** 光的方向（從玻璃指向光，畫面座標、y 往下）：glass.ts 的 LIGHT_DIR＝[-0.55, -0.85]，左上方。 */
        const val LIGHT_X = -.55f
        const val LIGHT_Y = -.85f

        /**
         * 圓角矩形的距離場（裡面是負的）。
         * `vec2 q = abs(p) - b + r; return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;`
         */
        private fun sdRoundBox(px: Float, py: Float, bx: Float, by: Float, r: Float): Float {
            val qx = abs(px) - bx + r; val qy = abs(py) - by + r
            val mx = max(qx, 0f); val my = max(qy, 0f)
            return sqrt(mx * mx + my * my) + min(max(qx, qy), 0f) - r
        }

        /** 螢幕座標換成小圖上的取樣位置（左上角索引＋雙線性權重），夾在圖裡。回傳索引，權重放在 [wOut]。 */
        private fun tap(xs: Float, ys: Float, kx: Float, ky: Float, mw: Int, maxX: Float, maxY: Float, wOut: IntArray): Int {
            val u = xs * kx - .5f; val v = ys * ky - .5f
            val uu = if (u < 0f) 0f else if (u > maxX) maxX else u
            val vv = if (v < 0f) 0f else if (v > maxY) maxY else v
            val ix = uu.toInt(); val iy = vv.toInt()
            wOut[0] = ((uu - ix) * 256f).toInt() or (((vv - iy) * 256f).toInt() shl 16)
            return iy * mw + ix
        }

        /**
         * 一片玻璃的幾何：每個像素的取樣位置（模糊的一份、清楚的紅綠藍各一份）、清楚與模糊的比例、白霧、受光、反光
         * （只跟形狀、位置、參數有關，背景換色時不用重算）。
         * [sx]／[sy]、[sw]／[sh]：模糊的背景小圖（每個螢幕像素幾格、寬高）；[tx]／[ty]、[shW]／[shH]：清楚的那張。
         * 長度都是實體像素：snell 的 uBezel／uDepth／uRadius＝CSS px × uDpr，這裡＝dp × density；uDpr＝density。
         */
        fun buildGeo(
            geo: Geo, bw: Int, bh: Int, q: Int, r: Req,
            sx: Float, sy: Float, sw: Int, sh: Int, tx: Float, ty: Float, shW: Int, shH: Int, edge: Boolean,
        ) {
            if (sw < 2 || sh < 2 || shW < 2 || shH < 2) return
            val p = r.p
            val dark = p.dark
            val dpr = r.density
            val hw = r.w / 2f; val hh = r.h / 2f
            val half = min(hw, hh)
            // float rad = min(min(halfSize.x, halfSize.y), uRadius);
            // float bezel = max(min(uBezel, rad), 1.0);
            // （琉璃的四個角可以不一樣圓：距離場用這個像素所在那一角的半徑，斜面的寬度用最圓的那一角，整片一致）
            val radMax = min(half, max(max(r.radii[0], r.radii[1]), max(r.radii[2], r.radii[3])))
            val bezel = max(min(p.bezel * dpr, radMax), 1f)
            val depth = p.depth * dpr
            val eta = 1f / max(1f, p.ior)             // gl.uniform1f(loc.ior, Math.max(1, o.ior))
            val reach = bezel * 2f
            val disp = p.dispersion
            val frost = p.frost.coerceIn(0f, 1f)
            val shine = p.shine
            val wash = p.wash
            // 光：預設在左上；lightFollow > 0 而且有給受光位置時轉向它（glass.ts：target = LIGHT_DIR·(1−follow) + 指向游標的單位向量·follow）
            var lgx = LIGHT_X; var lgy = LIGHT_Y
            val follow = p.lightFollow.coerceIn(0f, 1f)
            if (follow > 0f && r.lx >= 0f) {
                val dx = (r.lx - .5f) * r.w; val dy = (r.ly - .5f) * r.h
                val len = sqrt(dx * dx + dy * dy)
                if (len > 1f) { lgx = LIGHT_X * (1f - follow) + dx / len * follow; lgy = LIGHT_Y * (1f - follow) + dy / len * follow }
            }
            if (sqrt(lgx * lgx + lgy * lgy) < .05f) lgy -= .1f
            // vec2 lightDir = normalize(uLight);
            val lgl = sqrt(lgx * lgx + lgy * lgy)
            lgx /= lgl; lgy /= lgl
            // 漸層白的方向：從光那一側往對面（預設左上 → 右下）
            val diagX = max(-lgx, 0f) + .001f; val diagY = max(-lgy, 0f) + .001f
            val diagL = r.w * diagX + r.h * diagY
            // float light = (uTone < 0.5 ? 1.0 : 0.55) * uShine;
            val lightK = (if (dark) .55f else 1f) * shine
            // 琉璃自己的那層白霧（tint／highlight）；dark 時不用（wash 往煙燻色洗，和白霧混不起來）
            val mid = if (dark) 0f else r.tint + .10f * r.hl
            val sMaxX = sw - 1.001f; val sMaxY = sh - 1.001f
            val tMaxX = shW - 1.001f; val tMaxY = shH - 1.001f
            // 離邊緣比這個遠的像素：斜面是平的（偏移 0）、亮邊與第二道反光都已經衰減到 0，整段跳過
            val inner = max(bezel, 16f * dpr) + q
            val wt = IntArray(1)
            geo.dark = dark
            geo.sat = (p.saturation * 256f + .5f).toInt().coerceIn(0, 1024)
            for (y in 0 until bh) {
                val py = (y + .5f) * q
                val cy = py - hh
                // float y = clamp(glassPx.y / uSize.y, 0.0, 1.0);
                // light：clamp((0.2 + 0.06 * uFrost + 0.78 * pow(1.0 - y, 0.85)) * uWash, 0.0, 1.0) 往白色混
                // dark ：clamp((0.25 + 0.5 * pow(1.0 - y, 1.3)) * uWash, 0.0, 1.0) 往 vec3(0.02) 混
                val yn = (py / r.h).coerceIn(0f, 1f)
                // light：琉璃改成「從左上斜斜照進來的漸層白」（見下面每個像素的 sd），不是 snell 由上往下的一層——
                // 照搬由上往下、再加 snell 的光澤帶，按鈕上緣是一道硬的白弧，看起來像 XP 的果凍按鈕
                val washDark = (.25f + .5f * (1f - yn).pow(1.3f)) * wash
                val row = y * bw
                for (x in 0 until bw) {
                    val px = (x + .5f) * q
                    val cx = px - hw
                    val k = row + x
                    // 沿著光的方向（左上 → 右下）在這片玻璃上走到哪裡：0＝左上角、1＝右下角
                    val sd = ((px * diagX + py * diagY) / diagL).coerceIn(0f, 1f)
                    val sdi = 1f - sd
                    val washA = if (dark) washDark.coerceIn(0f, 1f)
                        else (wash * (.15f + .85f * sdi * sdi * sdi)).coerceIn(0f, 1f)
                    var shx = 0f; var shy = 0f      // 取樣偏移（實體像素）
                    var t = 1f
                    var addA = 0f; var rimA = 0f; var bandA = 0f; var seamK = 0f
                    if (edge) {
                        val rad = if (cy < 0f) (if (cx < 0f) r.radii[0] else r.radii[1]) else (if (cx < 0f) r.radii[3] else r.radii[2])
                        val rc = min(rad, half)
                        // float d = sdRoundBox(c, halfSize, rad);
                        val d = sdRoundBox(cx, cy, hw, hh, rc)
                        if (-d < inner) {
                            // Outward direction of the silhouette, from the distance field.
                            // float e = 0.5; vec2 grad = vec2(sd(c + (e,0)) - sd(c - (e,0)), sd(c + (0,e)) - sd(c - (0,e)));
                            // vec2 out2 = length(grad) > 1e-5 ? normalize(grad) : vec2(0.0, -1.0);
                            val e = .5f
                            val gx = sdRoundBox(cx + e, cy, hw, hh, rc) - sdRoundBox(cx - e, cy, hw, hh, rc)
                            val gy = sdRoundBox(cx, cy + e, hw, hh, rc) - sdRoundBox(cx, cy - e, hw, hh, rc)
                            val gl = sqrt(gx * gx + gy * gy)
                            var ox = 0f; var oy = -1f
                            if (gl > 1e-5f) { ox = gx / gl; oy = gy / gl }
                            // Squircle bezel: h(t) = (1 - (1 - t)^4)^(1/4), t = 0 at the rim, 1 where the top goes flat.
                            // float t = clamp(-d / bezel, 0.0, 1.0); float s = 1.0 - t; float s3 = s * s * s;
                            // float slope = min(s3 * pow(max(1.0 - s3 * s, 1e-4), -0.75), 10.0);
                            // vec3 n = normalize(vec3(out2 * slope * (uDepth / bezel) * 0.65, 1.0));
                            t = (-d / bezel).coerceIn(0f, 1f)
                            val s = 1f - t
                            val s3 = s * s * s
                            val slope = min(s3 * max(1f - s3 * s, 1e-4f).pow(-.75f), 10f)
                            val kn = slope * (depth / bezel) * .65f
                            val ninv = 1f / sqrt(kn * kn * (ox * ox + oy * oy) + 1f)
                            val nx = ox * kn * ninv; val ny = oy * kn * ninv; val nz = ninv
                            // A ray looking straight down bends at the curved top (Snell's law) and lands on the page uDepth below.
                            // vec3 r = refract(vec3(0.0, 0.0, -1.0), n, 1.0 / uIor);
                            //   GLSL refract(I, N, eta)：k = 1 − eta²(1 − dot(N,I)²)；k < 0 回傳 0，否則 eta·I − (eta·dot(N,I) + √k)·N
                            // vec2 shift = r.xy / max(-r.z, 0.25) * uDepth;
                            // float reach = bezel * 2.0; if (length(shift) > reach) shift = normalize(shift) * reach;
                            val ndi = -nz
                            val kk = 1f - eta * eta * (1f - ndi * ndi)
                            if (kk >= 0f) {
                                val c = eta * ndi + sqrt(kk)
                                val rx = -c * nx; val ry = -c * ny; val rz = -eta - c * nz
                                val div = max(-rz, .25f)
                                shx = rx / div * depth; shy = ry / div * depth
                                val sl = sqrt(shx * shx + shy * shy)
                                if (sl > reach) { shx = shx / sl * reach; shy = shy / sl * reach }
                            }
                            // Lighting. uLight points from the glass toward the light.
                            // float fres = pow(1.0 - n.z, 2.0); float facing = dot(out2, lightDir);
                            // float key = pow(max(facing, 0.0), 2.0); float fill = pow(max(-facing, 0.0), 2.0) * 0.12;
                            // col += vec3(fres * (key + fill) * 0.3 * light);
                            // col += vec3(fres * pow(max(facing, 0.0), 18.0) * 0.35 * light);
                            val fres = (1f - nz) * (1f - nz)
                            val facing = ox * lgx + oy * lgy
                            val fp = max(facing, 0f); val fn = max(-facing, 0f)
                            val key = fp * fp; val fill = fn * fn * .12f
                            // 琉璃：斜面的反光只留很淡的一點（snell 的 ×0.3 加 18 次方高光，在電視的小按鈕上是一道亮白的光澤弧，像 XP）
                            addA = fres * (key + fill) * .08f * lightK
                            // Hairline rim: bright all round, brightest on the side facing the light.
                            // float line = exp(-max(-d, 0.0) / (0.6 * uDpr)); float lit = 0.5 + 0.5 * facing;
                            // float rim = (uTone < 0.5 ? mix(0.25, 0.8, lit * lit) : mix(0.08, 0.45, lit * lit)) * uShine;
                            // col = mix(col, vec3(1.0), clamp(line * rim, 0.0, 1.0));
                            // （粗烘的大片面板一個像素涵蓋 q 個實體像素：亮線只有 0.6dp，在這個範圍裡取三點平均；q＝1 時就是原本的一點）
                            var line: Float
                            if (q == 1) line = exp(-max(-d, 0f) / (.6f * dpr))
                            else {
                                line = 0f
                                for (j in -1..1) line += exp(-max(-d + j * .33f * q, 0f) / (.6f * dpr))
                                line /= 3f
                            }
                            val lit = .5f + .5f * facing
                            val l2 = lit * lit
                            // 琉璃：亮邊的強弱照位置走一道斜的漸層（和焦點的亮邊 GlassLit 同一個樣子：左上最亮、中段淡、右下回亮一點），
                            // 不照每段邊的朝向——照朝向的話，圓角那一小段會突然亮起來，像一顆塑膠鈕
                            val rim = if (dark) (.08f + (.45f - .08f) * l2) * shine
                                else (.10f + .38f * sdi * sdi + .10f * sd * sd * sd) * shine
                            rimA = (line * rim).coerceIn(0f, 1f)
                            // Thick glass catches a second, softer reflection a few px inside the rim, with a faint dark seam between the two.
                            // float inset = -d / uDpr;
                            // float band = exp(-pow((inset - 6.0) / 3.0, 2.0)); float seam = exp(-pow((inset - 2.6) / 1.2, 2.0));
                            // col = mix(col, vec3(1.0), clamp(band * pow(max(facing, 0.0), 1.5) * (uTone < 0.5 ? 0.2 : 0.1) * uShine, 0.0, 1.0));
                            // col *= 1.0 - seam * (uTone < 0.5 ? 0.10 : 0.18) * (1.0 - 0.5 * lit);
                            val inset = -d / dpr
                            val bz = (inset - 6f) / 3f
                            val sz = (inset - 2.6f) / 1.2f
                            // 琉璃：第二道反光和暗縫拿掉（亮線＋暗縫＋亮帶疊在一起，就是 XP 按鈕的立體邊）；dark 照 snell
                            if (dark) {
                                bandA = (exp(-bz * bz) * fp * sqrt(fp) * .1f * shine).coerceIn(0f, 1f)
                                seamK = exp(-sz * sz) * .18f * (1f - .5f * lit)
                            }
                        }
                    }
                    // Red bends less than blue: split the channels along the same ray.
                    // vec2 at = glassPx + uPad;
                    // sharp = (sampleAt(uSharp, at + shift * (1.0 + uDispersion)).r, sampleAt(uSharp, at + shift).g,
                    //          sampleAt(uSharp, at + shift * (1.0 - uDispersion)).b)
                    // vec3 soft = uFrost > 0.001 ? sampleAt(uTex, at + shift) : sharp;
                    // float edge = 1.0 - smoothstep(0.0, 1.0, t);
                    // vec3 col = mix(soft, sharp, mix(1.0, 0.15 * edge, uFrost));
                    val ax = r.ox + px; val ay = r.oy + py
                    geo.idx[k] = tap(ax + shx, ay + shy, sx, sy, sw, sMaxX, sMaxY, wt); geo.w[k] = wt[0]
                    geo.idxG[k] = tap(ax + shx, ay + shy, tx, ty, shW, tMaxX, tMaxY, wt); geo.wG[k] = wt[0]
                    val edgeV = 1f - t * t * (3f - 2f * t)
                    val ks = if (frost <= .001f) 256 else ((1f + (.15f * edgeV - 1f) * frost) * 256f + .5f).toInt().coerceIn(0, 256)
                    var flags = 0
                    if (ks > 0 && disp != 0f && (shx != 0f || shy != 0f)) {
                        val ri = tap(ax + shx * (1f + disp), ay + shy * (1f + disp), tx, ty, shW, tMaxX, tMaxY, wt); val rw = wt[0]
                        val bi = tap(ax + shx * (1f - disp), ay + shy * (1f - disp), tx, ty, shW, tMaxX, tMaxY, wt)
                        geo.addSplit(ri, rw, bi, wt[0])
                        flags = Geo.SPLIT
                    }
                    geo.kf[k] = ks or flags
                    geo.gw[k] = (mid * 65536f).toInt()
                    var extra = washA
                    var shade = 1f
                    if (r.lx >= 0f) {
                        // 大片面板的受光（琉璃自己的）：上緣一道光、一片柔光（跟著焦點那一欄）、往下漸暗
                        val tyy = py / r.h
                        val tg = 1f - tyy / .5f
                        if (tg > 0f && !dark) extra += .09f * tg * tg
                        val ddx = (px / r.w - r.lx) / .34f; val ddy = (tyy - r.ly) / .62f
                        val dd2 = ddx * ddx + ddy * ddy
                        if (dd2 < 4f && !dark) { val kq = 1f - dd2 / 4f; extra += .13f * kq * kq * kq }
                        shade = 1f - .22f * tyy * sqrt(tyy)
                    }
                    geo.xw[k] = (min(extra, 1f) * 65536f).toInt()
                    geo.sh[k] = (shade * 256f).toInt()
                    // 光影合成一次乘加（都是對顏色的線性運算，照著色器的順序疊起來）：
                    // col += A → mix(col, 1, rim) → mix(col, 1, band) → col *= 1 − seam
                    val keep = (1f - rimA) * (1f - bandA) * (1f - seamK)
                    val add = ((addA * (1f - rimA) + rimA) * (1f - bandA) + bandA) * (1f - seamK)
                    geo.tr[k] = (keep * 256f).toInt()
                    // 抖色：寫成 8 位元之前加不到一階的規則噪點，大面積的緩漸層不會斷成一條一條
                    val dn = (((x * 5 + y * 11) and 15) + .5f) / 16f
                    geo.rf[k] = ((255f * add + dn) * 256f).toInt()
                }
            }
        }

        /**
         * 依目前的背景取色、混合清楚與模糊、疊白霧與光影，寫出這片玻璃（每次背景換色都要做，只剩取樣和幾個乘加）。
         * [shp]／[shW]：清楚的背景像素與寬度（沒有清楚的背景時就是模糊的那張）。
         */
        fun shade(out: IntArray, geo: Geo, bw: Int, bh: Int, shp: IntArray, shW: Int) {
            val src = BackdropPixels.px; val sw = BackdropPixels.w
            if (src.isEmpty() || sw < 2 || shW < 2) return
            val idx = geo.idx; val wv = geo.w; val idxG = geo.idxG; val wG = geo.wG; val kfA = geo.kf
            val gw = geo.gw; val xw = geo.xw; val sh = geo.sh; val trA = geo.tr; val rfA = geo.rf
            val eR = geo.eR; val eRw = geo.eRw; val eB = geo.eB; val eBw = geo.eBw
            val sat = geo.sat
            // wash 往哪個顏色洗：light＝白（255），dark＝vec3(0.02)（5）
            val wk = if (geo.dark) 5 else 255
            val wk256 = wk * 256
            var ep = 0
            val n = bw * bh
            for (k in 0 until n) {
                val kf = kfA[k]
                val ks = kf and 0x1FF
                var cr: Int; var cg: Int; var cb: Int
                if (ks != 0) {
                    // 清楚的背景（雙線性取樣，定點數，權重 0～256）
                    val i = idxG[k]
                    val wp = wG[k]
                    val wx = wp and 0xFFFF; val wy = wp ushr 16
                    val ix = 256 - wx; val iy = 256 - wy
                    val a = shp[i]; val b = shp[i + 1]; val c = shp[i + shW]; val d = shp[i + shW + 1]
                    cg = ((((a shr 8) and 255) * ix + ((b shr 8) and 255) * wx) * iy + (((c shr 8) and 255) * ix + ((d shr 8) and 255) * wx) * wy) ushr 16
                    if ((kf and Geo.SPLIT) != 0) {
                        // 色散：紅、藍各在自己的位置取
                        val i2 = eR[ep]; val w2 = eRw[ep]
                        val wx2 = w2 and 0xFFFF; val wy2 = w2 ushr 16
                        val ix2 = 256 - wx2; val iy2 = 256 - wy2
                        cr = ((((shp[i2] shr 16) and 255) * ix2 + ((shp[i2 + 1] shr 16) and 255) * wx2) * iy2 +
                            (((shp[i2 + shW] shr 16) and 255) * ix2 + ((shp[i2 + shW + 1] shr 16) and 255) * wx2) * wy2) ushr 16
                        val i3 = eB[ep]; val w3 = eBw[ep]
                        val wx3 = w3 and 0xFFFF; val wy3 = w3 ushr 16
                        val ix3 = 256 - wx3; val iy3 = 256 - wy3
                        cb = (((shp[i3] and 255) * ix3 + (shp[i3 + 1] and 255) * wx3) * iy3 +
                            ((shp[i3 + shW] and 255) * ix3 + (shp[i3 + shW + 1] and 255) * wx3) * wy3) ushr 16
                        ep++
                    } else {
                        cr = ((((a shr 16) and 255) * ix + ((b shr 16) and 255) * wx) * iy + (((c shr 16) and 255) * ix + ((d shr 16) and 255) * wx) * wy) ushr 16
                        cb = (((a and 255) * ix + (b and 255) * wx) * iy + ((c and 255) * ix + (d and 255) * wx) * wy) ushr 16
                    }
                    if (ks != 256) {
                        // col = mix(soft, sharp, ks)
                        val j = idx[k]
                        val vp = wv[k]
                        val vx = vp and 0xFFFF; val vy = vp ushr 16
                        val jx = 256 - vx; val jy = 256 - vy
                        val a2 = src[j]; val b2 = src[j + 1]; val c2 = src[j + sw]; val d2 = src[j + sw + 1]
                        val sr = ((((a2 shr 16) and 255) * jx + ((b2 shr 16) and 255) * vx) * jy + (((c2 shr 16) and 255) * jx + ((d2 shr 16) and 255) * vx) * vy) ushr 16
                        val sg = ((((a2 shr 8) and 255) * jx + ((b2 shr 8) and 255) * vx) * jy + (((c2 shr 8) and 255) * jx + ((d2 shr 8) and 255) * vx) * vy) ushr 16
                        val sb = (((a2 and 255) * jx + (b2 and 255) * vx) * jy + ((c2 and 255) * jx + (d2 and 255) * vx) * vy) ushr 16
                        cr = sr + ((cr - sr) * ks shr 8)
                        cg = sg + ((cg - sg) * ks shr 8)
                        cb = sb + ((cb - sb) * ks shr 8)
                    }
                } else {
                    // 只有模糊的背景
                    val j = idx[k]
                    val vp = wv[k]
                    val vx = vp and 0xFFFF; val vy = vp ushr 16
                    val jx = 256 - vx; val jy = 256 - vy
                    val a2 = src[j]; val b2 = src[j + 1]; val c2 = src[j + sw]; val d2 = src[j + sw + 1]
                    cr = ((((a2 shr 16) and 255) * jx + ((b2 shr 16) and 255) * vx) * jy + (((c2 shr 16) and 255) * jx + ((d2 shr 16) and 255) * vx) * vy) ushr 16
                    cg = ((((a2 shr 8) and 255) * jx + ((b2 shr 8) and 255) * vx) * jy + (((c2 shr 8) and 255) * jx + ((d2 shr 8) and 255) * vx) * vy) ushr 16
                    cb = (((a2 and 255) * jx + (b2 and 255) * vx) * jy + ((c2 and 255) * jx + (d2 and 255) * vx) * vy) ushr 16
                }
                if (sat != 256) {
                    // float luma = dot(col, vec3(0.2126, 0.7152, 0.0722)); col = mix(vec3(luma), col, uSaturation);
                    val luma = (cr * 54 + cg * 183 + cb * 19) shr 8
                    cr = luma + ((cr - luma) * sat shr 8); cg = luma + ((cg - luma) * sat shr 8); cb = luma + ((cb - luma) * sat shr 8)
                    if (cr > 255) cr = 255 else if (cr < 0) cr = 0
                    if (cg > 255) cg = 255 else if (cg < 0) cg = 0
                    if (cb > 255) cb = 255 else if (cb < 0) cb = 0
                }
                // 琉璃自己的一點白霧：背景越亮加得越少（亮背景上不會整片發白）；再加 snell 的 wash 與面板受光。white 是 ×65536 的定點數
                val lum = (cr * 3 + cg * 6 + cb) * 6554 ushr 16          // ÷10
                var white = ((gw[k].toLong() * (65536 - lum * 128)) ushr 16).toInt() + xw[k]
                if (white > 65536) white = 65536
                val shd = sh[k]
                val r0 = cr * shd ushr 8; val g0 = cg * shd ushr 8; val b0 = cb * shd ushr 8
                // col = mix(col, 白或煙燻色, white)；再乘透光比例、加白光（×256 的定點數）
                val inv = (65536 - white) ushr 8                          // 0～256
                val tr = trA[k]; val rf = rfA[k]
                var rr = ((wk256 - (wk - r0) * inv) * tr ushr 8) + rf
                var gg = ((wk256 - (wk - g0) * inv) * tr ushr 8) + rf
                var bb = ((wk256 - (wk - b0) * inv) * tr ushr 8) + rf
                rr = rr shr 8; gg = gg shr 8; bb = bb shr 8
                if (rr > 255) rr = 255 else if (rr < 0) rr = 0
                if (gg > 255) gg = 255 else if (gg < 0) gg = 0
                if (bb > 255) bb = 255 else if (bb < 0) bb = 0
                out[k] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
    }
}
