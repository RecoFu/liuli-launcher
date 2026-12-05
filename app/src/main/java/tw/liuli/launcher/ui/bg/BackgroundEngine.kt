package tw.liuli.launcher.ui.bg

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 背景樣式（順序依意象相近排列）。[ambient]＝一直在動（水下光影、山嵐流動、星星閃爍與星座網、光束流動）：轉場結束也不停，
 * 用 [BgState.at] 這個「只在背景真的有畫的時候才前進」的時鐘，暫停（面板滑動、離開琉璃）後接著動、不會跳。
 */
enum class BgStyle(val id: String, val label: String, val note: String, val ambient: Boolean = false, val gl: Boolean = false) {
    // 夜空與光
    RIDGE("ridge", "玉山星軌", "向量平塗的玉山，顏色跟著一天的時間走；山嵐在山谷間隨風流動，星軌整天慢慢轉", ambient = true),
    GALAXY("galaxy", "星空銀河", "斜跨的銀河與三層星星，漂移的星點時連時斷地織成星座網", ambient = true),
    SOFTAURORA("softaurora", "柔極光", "暗色天空上三條柔和的極光帶起伏飄動", ambient = true, gl = true),
    CURTAIN("curtain", "極光簾", "極光的簾腳彎曲起伏，往上透出帶細絲的光幕", ambient = true, gl = true),
    BEAMS("beams", "光束", "粗細不一的垂直光束呼吸、流動，往焦點聚攏", ambient = true),
    DEEPSEA("deepsea", "深海", "寬而模糊、錯落重疊的耶穌光灑進深海，光影晃動、微粒緩緩飄落", ambient = true),
    // 光點與光軌
    TRAILS("trails", "光軌", "長曝光光軌，兩端交錯開合"),
    BOKEH("bokeh", "光斑", "前後景深視差，焦點時光斑脈動"),
    DOTS("dots", "波點圓圈", "遠近兩層波點，焦點處聚光"),
    // 線條與幾何
    CONTOUR("contour", "等高線", "焦點是山峰，等高線跟著流動"),
    WAVES("waves", "流線浪潮", "波峰朝焦點聚集"),
    SPIRAL("spiral", "螺旋", "一條螺旋線繞著焦點慢慢轉", ambient = true),
    TRUCHET("truchet", "特魯謝緞帶", "隨機拼接的圓弧連成蜿蜒的緞帶，整片慢慢捲動", ambient = true),
    BLINDS("blinds", "漸層百葉", "一排直立的百葉片，朝向焦點的那一側亮起，焦點處聚光", gl = true),
    TRIANGLES("triangles", "幾何三角", "曲面隆起並跟著焦點移動，三角面拉伸變形"),
    // 色彩與流體
    MESH("mesh", "網格漸層", "幾團顏色沿著各自的軌跡緩緩流動、互相暈染，最亮的那團跟著焦點", ambient = true, gl = true),
    SIMPLEX("simplex", "色塊雜訊", "幾種顏色像地圖色塊一樣分層，慢慢流動", ambient = true, gl = true),
    WARP("warp", "扭曲色帶", "幾種顏色被一層層漩渦扭成柔和流動的色帶", ambient = true, gl = true),
    WATERCOLOR("watercolor", "水彩暈染", "焦點換到哪，就在那裡滴下一滴顏料慢慢暈開；邊緣柔，乾掉的水痕顏色較深", ambient = true, gl = true),
    LIQUID("liquid", "液態以太", "流體模擬：焦點移動時把彩色的流體推開，閒置時輕輕攪動", ambient = true, gl = true),
    SAUCE("sauce", "三色濃醬", "巧克力、焦糖、奶油三色交錯，焦點是攪拌的中心，越靠中心捲得越多；移過去時舊的捲紋慢慢鬆開"),
    // 單色
    SOLID("solid", "純色", "雙色漸層純色"),
    BLACK("black", "純黑（OLED）", "幾乎全黑，焦點下方一抹主色");

    companion object {
        /** 設定值「隨機」：每次冷啟動（背景從黑畫面重新載入）時抽一個樣式。 */
        const val RANDOM_ID = "random"

        /** 隨機的預設範圍：純色、純黑以外全部。 */
        val DEFAULT_POOL: Set<String> get() = entries.filter { it != SOLID && it != BLACK }.map { it.id }.toSet()

        /** 從 [pool]（使用者勾選的樣式 id）隨機抽一個，不和 [except]（上一次抽到的）重複；只勾一個就是那一個。 */
        fun random(except: BgStyle? = null, pool: Set<String> = DEFAULT_POOL): BgStyle {
            val all = entries.filter { it.id in pool }.ifEmpty { entries.filter { it.id in DEFAULT_POOL } }
            return all.filter { it != except }.ifEmpty { all }.random()
        }

        fun byId(id: String?) = entries.firstOrNull { it.id == id } ?: when (id) {
            // 舊版樣式改名：翻牌方陣／雨窗 → 星空銀河、絲綢 → 深海、極光 → 光束、紙雕層疊 → 山稜
            "flip", "rain" -> GALAXY
            "silk" -> DEEPSEA
            "aurora" -> BEAMS
            "paper" -> RIDGE
            else -> WAVES
        }
    }
}

/**
 * 每一幀繪圖需要的狀態（全部是普通欄位，不是 Compose state，繪圖時讀取零成本）。
 * 色相 [h]、飽和度 [s]、焦點位置 [fx]/[fy]（0～1）、脈動 [pulse]、移動方向 [dir]、漣漪相位 [ripple]。
 */
class BgState {
    var h = 228f
    var s = 0.5f
    var fx = 0.2f
    var fy = 0.7f
    var pulse = 0f
    var dir = 0f
    var ripple = 0f
    var nowMs = 0L
    /** 持續動畫的時鐘（秒）：只在背景真的有畫的時候前進，每格最多 0.1 秒（暫停後接著動，不跳）。 */
    var at = 0f

    // 色彩歷史：翻牌方陣用「過去某時間點的顏色」做出從焦點擴散的色彩波
    private val ht = LongArray(HISTORY)
    private val hh = FloatArray(HISTORY)
    private val hs = FloatArray(HISTORY)
    private var count = 0
    private var head = 0

    fun record(t: Long) {
        ht[head] = t; hh[head] = h; hs[head] = s
        head = (head + 1) % HISTORY
        if (count < HISTORY) count++
    }

    /** 取得 [agoMs] 毫秒前的色相與飽和度，寫進 [out]（0＝h、1＝s）。 */
    fun sampleAt(agoMs: Float, out: FloatArray) {
        out[0] = h; out[1] = s
        if (count == 0) return
        val target = nowMs - agoMs.toLong()
        var i = (head - 1 + HISTORY) % HISTORY
        repeat(count) {
            if (ht[i] <= target) { out[0] = hh[i]; out[1] = hs[i]; return }
            i = (i - 1 + HISTORY) % HISTORY
        }
        val oldest = (head - count + HISTORY) % HISTORY
        out[0] = hh[oldest]; out[1] = hs[oldest]
    }

    /** 整份複製（給背景執行緒畫玻璃用的快照，避免畫到一半被主執行緒改掉）。 */
    fun copyFrom(o: BgState) {
        h = o.h; s = o.s; fx = o.fx; fy = o.fy; pulse = o.pulse; dir = o.dir; ripple = o.ripple; nowMs = o.nowMs; at = o.at
        o.ht.copyInto(ht); o.hh.copyInto(hh); o.hs.copyInto(hs)
        count = o.count; head = o.head
    }

    private companion object {
        const val HISTORY = 256
    }
}

/**
 * 背景引擎：「電容式」緩衝（docs/ux-design.md、design/home-v4.html）。
 * 1. 停留延遲：焦點停留 [DWELL] 毫秒才開始反應，快速掃過不會每個都換色
 * 2. 兩級 RC：目標 → mid → cur，S 曲線起步慢、收尾柔、不過衝
 * 3. 脈動是充放電，漣漪相位連續前進
 * 只在轉場期間逐幀繪製，追上目標後停止。
 */
/**
 * 量測用（adb，ACTION=uitrace:1／0）：主執行緒每一則超過 8ms 的訊息印到 logcat（LiuliUi trace）——
 * 畫面那一則分成「動畫＋重新組合＋排版」與「繪製」兩段，後面附上這一格裡各元件重新組合／重畫的次數。不存設定。
 */
object UiTrace {
    @Volatile var enabled = false
    private var installed = false
    private val counts = java.util.TreeMap<String, Int>()
    @Volatile private var t0 = 0L
    private var tPre = 0L
    private var what = ""
    fun hit(name: String) { if (enabled && android.os.Looper.myLooper() === android.os.Looper.getMainLooper()) counts[name] = (counts[name] ?: 0) + 1 }
    /** 量測：主執行緒上某段繪圖花的時間（奈秒），uitrace:0 時印出每一項的總時間與平均。 */
    private val times = java.util.TreeMap<String, LongArray>()
    fun time(name: String, ns: Long) {
        if (!enabled || android.os.Looper.myLooper() !== android.os.Looper.getMainLooper()) return
        val a = times.getOrPut(name) { LongArray(2) }
        a[0] += ns; a[1]++
    }
    // 取樣：訊息跑超過 6ms 之後，每 3ms 看一次主執行緒停在哪（堆疊最上面 10 層），uitrace:0 時把次數最多的印出來
    private val stacks = HashMap<String, Int>()
    @Volatile private var running = false
    @Volatile private var kind = ""
    private fun dump() {
        for ((k, a) in times) Log.i("LiuliUi", "time $k: total %.0fms, n=${a[1]}, avg %.2fms".format(a[0] / 1e6f, a[0] / 1e6f / a[1].coerceAtLeast(1)))
        times.clear()
        val top = synchronized(stacks) { val l = stacks.entries.sortedByDescending { it.value }.take(40).map { it.value to it.key }; stacks.clear(); l }
        for ((n, k) in top) Log.i("LiuliUi", "stack x$n $k")
    }
    private fun startSampler() {
        val main = android.os.Looper.getMainLooper().thread
        Thread({
            while (true) {
                Thread.sleep(3)
                if (!enabled || !running || System.nanoTime() - t0 < 6_000_000L) continue
                val st = main.stackTrace
                if (st.isEmpty() || !running) continue
                val sb = StringBuilder(kind).append(" | ")
                var n = 0
                for (e in st) { if (n++ >= 10) break; sb.append(e.className.removePrefix("android.")).append('.').append(e.methodName).append(" < ") }
                val k = sb.toString()
                synchronized(stacks) { stacks[k] = (stacks[k] ?: 0) + 1 }
            }
        }, "uitrace").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
    }
    fun set(on: Boolean, view: android.view.View) {
        if (!on && enabled) { enabled = false; dump(); return }
        enabled = on
        if (!on || installed) return
        installed = true
        startSampler()
        view.viewTreeObserver.addOnPreDrawListener { if (enabled) tPre = System.nanoTime(); true }
        android.os.Looper.getMainLooper().setMessageLogging { s ->
            if (!enabled) return@setMessageLogging
            val now = System.nanoTime()
            if (s.startsWith(">")) {
                t0 = now; tPre = 0L; what = s
                kind = if (s.contains("Choreographer")) "frame" else s.substringAfter("} ").substringBefore("@").take(40)
                running = true
            } else {
                running = false
                val d = (now - t0) / 1e6f
                val frame = what.contains("Choreographer")
                if (d > 8f) {
                    val w = what.substringAfter("Dispatching to ").take(90)
                    if (frame && tPre != 0L) Log.i("LiuliUi", "trace %.0fms (compose+layout %.0f, draw %.0f) %s".format(d, (tPre - t0) / 1e6f, (now - tPre) / 1e6f, counts.toString()))
                    else Log.i("LiuliUi", "trace %.0fms %s %s".format(d, w, counts.toString()))
                }
                if (frame) counts.clear()
            }
        }
    }
}

/** 量測用：按鍵 → 處理完按鍵之後的第一格畫面畫完，隔了多久。 */
object KeyLat {
    @Volatile var enabled = false
    @Volatile private var keyAt = 0L
    @Volatile private var handledNs = 0L
    fun onKey(eventTimeMs: Long) { if (!enabled) return; keyAt = eventTimeMs; handledNs = System.nanoTime() }
    fun onFrame(vsyncNs: Long, totalNs: Long) {
        val k = keyAt
        if (!enabled || k == 0L || vsyncNs < handledNs - 17_000_000L) return
        keyAt = 0L
        Log.i("LiuliBg", "keylat total=%.1fms (dispatch=%.1f frame=%.1f)".format((vsyncNs + totalNs) / 1e6f - k, handledNs / 1e6f - k, totalNs / 1e6f))
    }
}

class BackgroundEngine {
    val st = BgState()

    var style by mutableStateOf(BgStyle.WAVES)
        private set
    var follow by mutableStateOf(true)
        private set

    /** 每畫一幀加一；全螢幕畫布與玻璃面板在繪製階段讀它，所以只有轉場時才重畫。 */
    var frame by mutableLongStateOf(0L)
        private set

    /** 轉場中＝true。 */
    var moving by mutableStateOf(false)
        private set

    /**
     * 背景的繪製解析度＝裝置原生解析度 ÷ [renderDiv]（1～5 的整數）。
     * 整數倍放大，每個低解析度像素剛好對到 d×d 個實體像素，和物理點陣的落差最小。
     * 1080p：÷1＝1920×1080、÷2＝960×540、÷3＝640×360、÷4＝480×270、÷5＝384×216。
     * 不能整除的螢幕由 [BackgroundLayer] 無條件進位到下一個整數像素再裁切多出來的邊。
     */
    var renderDiv by mutableIntStateOf(1)
        private set

    /**
     * 每種樣式各自學到的兩個旋鈕（樣式之間的繪圖成本差很多）：
     * 解析度除數 1～5，以及背景更新間隔檔位（索引對應 [INTERVALS]：30／20／15fps）。
     */
    private val learnedDiv = IntArray(BgStyle.entries.size) { DEFAULT_DIV }
    private val learnedIv = IntArray(BgStyle.entries.size)
    /** 這個樣式降解析度沒有用（瓶頸在 CPU 不在 GPU）：只調更新率，解析度保持原生。 */
    private val cpuBound = BooleanArray(BgStyle.entries.size)
    /** 升檔退避：降檔後要等這麼久才允許再試著升檔；試探失敗就加倍。 */
    private var upBackoff = BASE_BACKOFF_MS
    private var upBlockedUntil = 0L
    private var lastUpgradeAt = 0L
    @Volatile private var yieldUntil = 0L
    /** 蓋在背景上的不透明面板（目前只有 App 抽屜）：背景不畫被蓋住的部分。 */
    var cover by mutableStateOf<PanelCover?>(null)
    /** 背景壓暗（0～1，設定面板開著時）：在背景的小圖裡畫，不用全螢幕再疊一層半透明黑。 */
    var dim by mutableStateOf(0f)

    /** 面板／抽屜滑入滑出的動畫期間：背景暫停（不推進、不重畫），GPU 全部留給動畫。 */
    @Volatile private var uiHoldUntil = 0L
    /** 面板或抽屜開著（背景大半被蓋住）：背景一直用省力模式（÷3、每秒 30 格，速度不變）。 */
    @Volatile var covered = false
    /** 這個樣式付得起每秒 60 格（一幀總耗時夠短）：背景的流動就不會一格一格跳。 */
    private val fastOk = BooleanArray(BgStyle.entries.size)
    private val fastFails = IntArray(BgStyle.entries.size)
    private var fastBlockedUntil = 0L
    private var fastBackoff = 8000L
    // 量測用：記錄背景每一格的間隔
    @Volatile private var paceLeft = 0
    private val paceBuf = FloatArray(300)
    private var paceN = 0
    private var paceLastNs = 0L
    private var atD = 0.0
    /** 下一格把動畫時鐘撥到這一秒（-1＝不撥）：離開主畫面時歸零（[restartClock]）；量測用 adb ACTION=bgat:秒（例如 3593，七秒後跨過循環的接縫）。 */
    @Volatile var debugAtJump = -1.0

    /**
     * 開了別的 App、螢幕關掉（主畫面看不到）：背景整個重整，回來時從頭開始，主畫面不會因為一直開著而累積狀態。
     * - 動畫時鐘歸零（主畫面一直開著好幾天也沒關係，時鐘本來就每 [Loop.P] 秒無縫循環）
     * - 逐格累積的樣式清掉重來：水彩的顏料（回來時在焦點滴第一滴）、液態以太的流體、三色濃醬的攪拌
     * - 著色器背景的 GL（環境、緩衝、程式）原本就在系統通知「介面看不到」時整個釋放（[trimMemory]），回來重建
     * 看不到的時候做，不會看到跳。
     */
    fun refreshHidden() {
        debugAtJump = 0.0
        Watercolor.reset()
        LiquidEther.reset()
        GlStyles.Sauce.reset()
        Log.i(TAG, "主畫面看不到：背景重整")
    }

    /** 回到主畫面：毛玻璃馬上照目前的背景重取一張（不沿用離開前的）。 */
    fun onReturn() {
        requestGlass()
        frame++
    }
    private var coldStart = true
    fun startPaceLog() { paceN = 0; paceLastNs = 0L; paceLeft = paceBuf.size }
    private fun pace(ns: Long) {
        if (paceLeft <= 0) return
        if (paceLastNs != 0L) { paceBuf[paceN++] = (ns - paceLastNs) / 1e6f; paceLeft-- }
        paceLastNs = ns
        if (paceLeft == 0 && paceN > 0) {
            val a = paceBuf.copyOf(paceN); a.sort()
            val mean = a.average().toFloat()
            var sd = 0f; for (v in a) sd += (v - mean) * (v - mean); sd = kotlin.math.sqrt(sd / a.size)
            fun cnt(lo: Float, hi: Float) = a.count { it >= lo && it < hi }
            Log.i(TAG, "pace ${style.id} n=${a.size} mean=%.1f sd=%.1f p50=%.1f p90=%.1f max=%.1f | <25ms:${cnt(0f, 25f)} 25-42:${cnt(25f, 42f)} 42-60:${cnt(42f, 60f)} >60:${cnt(60f, 1e9f)}".format(mean, sd, a[a.size / 2], a[(a.size * 9) / 10], a[a.size - 1]))
        }
    }
    private var glassDirty = false
    /** 目前播放速度（1＝正常；GPU 跟不上時 <1）。 */
    private var speed = 1f
    /** 背景節拍的間隔（毫秒，平滑過）。 */
    private var tickMs = 33.3f
    /** 最後一次按鍵的時間（靜止後補畫昂貴的原生解析度幀要避開操作）。 */
    @Volatile private var inputAt = 0L

    // ── 每種樣式最近量到的「每幀總耗時」與當時的解析度除數（推估付不付得起更清楚的檔位） ──
    private val costLat = FloatArray(BgStyle.entries.size) { -1f }
    private val costDiv = IntArray(BgStyle.entries.size) { 1 }

    // ── FrameMetrics：背景格的 vsync 時間 ↔ 回報的總耗時 ──
    private val metricLock = Any()
    private val tickNs = LongArray(TICKS)
    private val tickOk = BooleanArray(TICKS)
    private var tickHead = 0
    private val mVsync = LongArray(M_CAP)
    private val mTotal = LongArray(M_CAP)
    private var mCount = 0
    private val latBuf = FloatArray(16)
    private var latN = 0

    // ── 背景模糊 ──
    /** 背景模糊等級（0＝關，見 [BLUR_SIGMAS]）。 */
    var blurLevel by mutableIntStateOf(0)
        private set
    private val blurOn get() = blurLevel > 0
    /** 模糊後的小圖（GPU 雙線性放大到全螢幕）；尺寸隨等級改變。 */
    var blurImage by mutableStateOf<ImageBitmap?>(null)
        private set
    /** [blurImage] 每更新一次加一。 */
    var blurVersion by mutableLongStateOf(0L)
        private set
    /** 上一張模糊圖：背景執行緒趕不上 30fps 時，GPU 在兩張之間交叉淡化（模糊的畫面內插起來很自然）。 */
    var blurPrev: ImageBitmap? = null
        private set
    /** 交叉淡化的時間（＝最近兩張模糊圖的平均間隔；0＝不淡化）。 */
    @Volatile var blurFadeMs = 0
        private set
    private val blurReq = Channel<Unit>(Channel.CONFLATED)
    private var viewW = 1920
    private var viewH = 1080

    init {
        active = this
    }

    /** 給玻璃取樣的小張背景（120×68，已模糊＋過曝）。只在主執行緒寫入。 */
    val glass: ImageBitmap = ImageBitmap(GLASS_W, GLASS_H)
    private val glassBitmap = glass.asAndroidBitmap()

    /** [glass] 每更新一次加一；玻璃面板與模糊桌布在繪製階段讀它。 */
    var glassVersion by mutableLongStateOf(0L)
        private set

    /**
     * 給玻璃邊緣折射／色散取樣的「清楚」背景（[SHARP_W]×[SHARP_H]，沒有模糊、同樣過曝）：和 [glass] 是同一張畫出來的。
     * 兩份輪替（玻璃的烘焙執行緒讀這一份時，背景執行緒寫另一份）。只在主執行緒換。
     */
    @Volatile var glassSharp: tw.liuli.launcher.ui.glass.GlassSharp? = null
        private set
    private var sharpBack: tw.liuli.launcher.ui.glass.GlassSharp? = null

    // ── 背景執行緒專用：把樣式畫到這張小圖（清楚的那張的大小）、縮小、模糊，結果放在 px ──
    private var workImage = ImageBitmap(GLASS_W, GLASS_H)
    private val workScope = CanvasDrawScope()
    private var workCanvas = Canvas(workImage)
    private var workBitmap = workImage.asAndroidBitmap()
    private val workState = BgState()
    private val px = IntArray(GLASS_W * GLASS_H)
    private val tmp = IntArray(GLASS_W * GLASS_H)
    private val glassReq = Channel<Unit>(Channel.CONFLATED)

    private var tH = 228f; private var tS = 0.5f; private var tFx = 0.2f; private var tFy = 0.7f
    private var mH = 228f; private var mS = 0.5f; private var mFx = 0.2f; private var mFy = 0.7f
    private var charge = 0f
    private var rippleTarget = 0f
    private var dirT = 0f
    private var lastT = 0L
    private var holdMs = 0L
    private var glassTick = 0
    private var holdUntil = 0L
    private var first = true
    private var dwellJob: Job? = null
    private var pendingSince = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * 冷啟動：背景先全黑、完全不畫，把 CPU／GPU 留給介面載入。
     * 第一次有焦點（預設是第一個 App）時才開始，從焦點位置往外擴散（[revealFrom]，畫面比例 0～1）；
     * 等太久沒有焦點（例如沒有任何 App）就從畫面中央開始。null＝還沒開始。
     */
    var revealFrom by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)
        private set
    private val started = kotlinx.coroutines.CompletableDeferred<Unit>()

    private fun startReveal(fx: Float, fy: Float) {
        if (started.isCompleted) return
        revealFrom = androidx.compose.ui.geometry.Offset(fx, fy)
        started.complete(Unit)
        requestGlass() // 玻璃從黑色換成真正的背景
        // 從焦點盪出一圈漣漪，和擴散一起出現
        charge = max(charge, 0.35f)
        rippleTarget += 1f
        wake.trySend(Unit)
        Log.i(TAG, "reveal from ${"%.2f".format(fx)},${"%.2f".format(fy)}")
    }

    /** 等到冷啟動擴散開始（最多 [REVEAL_FALLBACK_MS]）。 */
    private suspend fun awaitStart() {
        // 等太久都沒有 App 取得焦點（例如常用列是空的）：從最後的焦點位置開始；連焦點都沒有就從中央
        if (withTimeoutOrNull(REVEAL_FALLBACK_MS) { started.await() } == null) {
            if (first) startReveal(0.5f, 0.5f) else startReveal(tFx, tFy)
        }
    }

    fun applyStyle(s: BgStyle) {
        style = s
        charge = max(charge, 0.35f)
        rippleTarget += 1f
        wake.trySend(Unit)
    }

    /** 自動色彩（跟著焦點）開關；關閉時背景用固定的 [hue]／[sat]。 */
    fun applyFollow(f: Boolean, hue: Float = 228f, sat: Float = 0.5f) {
        follow = f
        if (!f) { tH = hue; tS = sat }
        wake.trySend(Unit)
    }

    /** 目前的目標（色相、飽和度、焦點位置）：簡潔模式離開時用來還原。 */
    fun snapshotTarget(): FloatArray = floatArrayOf(tH, tS, tFx, tFy)

    fun restoreTarget(t: FloatArray) {
        if (follow) { tH = t[0]; tS = t[1] }
        tFx = t[2]; tFy = t[3]
        wake.trySend(Unit)
    }

    // ── 簡潔模式的彈跳點：像老 DVD 待機畫面的標誌，一個看不見的點以很慢的等速斜著走、碰到邊緣就反彈；
    //    背景的焦點位置跟著它，碰到邊緣時換一個顏色（只在自動色彩開著時）。背景因此一直平順地流動。 ──
    @Volatile private var bounce = false
    private var bx = .5f; private var by = .5f
    private var bvx = BOUNCE_VX; private var bvy = BOUNCE_VY
    private var lastBounceT = 0L

    fun startBounce() {
        bx = st.fx.coerceIn(BOUNCE_MIN, BOUNCE_MAX); by = st.fy.coerceIn(BOUNCE_MIN, BOUNCE_MAX)
        bvx = if (bx < .5f) BOUNCE_VX else -BOUNCE_VX
        bvy = if (by < .5f) BOUNCE_VY else -BOUNCE_VY
        lastBounceT = 0L
        bounce = true
        if (follow) tS = tS.coerceIn(.42f, .62f)
        wake.trySend(Unit)
    }

    fun stopBounce() { bounce = false }

    /** 簡潔模式的彈跳中（背景焦點一直慢慢漂移）。 */
    val bouncing: Boolean get() = bounce

    /** 每格推進彈跳點（在背景迴圈裡呼叫）。 */
    private fun stepBounce(t: Long) {
        if (!bounce) { lastBounceT = 0L; return }
        val dt = if (lastBounceT == 0L) 0f else min(100L, t - lastBounceT) / 1000f
        lastBounceT = t
        var hit = false
        bx += bvx * dt; by += bvy * dt
        if (bx < BOUNCE_MIN) { bx = BOUNCE_MIN; bvx = -bvx; hit = true }
        if (bx > BOUNCE_MAX) { bx = BOUNCE_MAX; bvx = -bvx; hit = true }
        if (by < BOUNCE_MIN) { by = BOUNCE_MIN; bvy = -bvy; hit = true }
        if (by > BOUNCE_MAX) { by = BOUNCE_MAX; bvy = -bvy; hit = true }
        if (hit && follow) tH = (tH + 47f) % 360f
        tFx = bx; tFy = by
        // 背景直接跟著（不要再經過兩級 RC 拖慢；彈跳點本身已經是平順的等速移動）
        mFx = bx; mFy = by
    }

    /** 固定顏色（色彩選擇器移動時即時預覽；引擎本身的緩衝讓換色平滑）。 */
    fun applyFixedColor(hue: Float, sat: Float) {
        if (follow) return
        tH = hue; tS = sat
        wake.trySend(Unit)
    }

    /**
     * 焦點改變：主題色（ARGB，null＝不換色）、焦點中心在畫面上的位置（0～1）、移動方向（-1/0/1）。
     */
    fun focus(scope: CoroutineScope, color: Int?, fx: Float, fy: Float, dir: Int, isApp: Boolean = false) {
        if (!started.isCompleted) {
            // 冷啟動、擴散開始之前：直接定位、不做轉場（背景還是黑的）。
            // App 清單載入前焦點可能先停在時鐘上——等焦點落到 App 磚（預設第一個）才從那裡擴散，顏色也是那個 App 的
            first = false
            if (follow && color != null) {
                val hs = colorToHs(color)
                tH = hs[0]; mH = tH; st.h = tH
                tS = hs[1]; mS = tS; st.s = tS
            }
            tFx = fx; mFx = fx; st.fx = fx
            tFy = fy; mFy = fy; st.fy = fy
            requestGlass()
            frame++
            if (isApp) startReveal(fx, fy)
            return
        }
        dwellJob?.cancel()
        // 停留延遲是「去抖動」：快速掃過不會每個都換色。但連續按著方向時不能一直不動——
        // 從第一次變化起最多等 MAX_WAIT 就套用目前的焦點，背景跟著走（約每 0.45 秒更新一次目標）。
        val now = android.os.SystemClock.uptimeMillis()
        if (pendingSince == 0L) pendingSince = now
        val wait = max(if (now - pendingSince >= MAX_WAIT) 0L else DWELL, uiHoldUntil - now)
        dwellJob = scope.launch {
            delay(wait)
            pendingSince = 0L
            if (follow && color != null) {
                val hs = colorToHs(color)
                tH = hs[0]; tS = hs[1]
            }
            tFx = fx; tFy = fy; dirT = dir.toFloat()
            charge = min(0.45f, charge + 0.45f)
            rippleTarget = floor(rippleTarget) + 1f
            // 只有翻牌方陣需要讓色彩波傳完（其他樣式追上目標就停）
            wake.trySend(Unit)
        }
    }

    /**
     * 介面要做一段滑入／滑出動畫（面板、抽屜）：接下來 [ms] 背景暫停，焦點造成的換色也延到動畫結束才開始。
     * 海信實測：抽屜一打開焦點落到第一個 App，背景 0.18 秒後開始換色，剛好和還在滑的抽屜疊在一起，每格延遲 50～86ms。
     */
    fun holdForUi(ms: Long) {
        uiHoldUntil = max(uiHoldUntil, android.os.SystemClock.uptimeMillis() + ms)
    }

    /** 使用者按了鍵：接下來 [YIELD_MS] 內背景改用省力模式（÷3、每秒 30 格），GPU 留給 UI（焦點彈簧、捲動）。 */
    fun noteInput() {
        val now = android.os.SystemClock.uptimeMillis()
        inputAt = now
        yieldUntil = now + YIELD_MS
    }

    /**
     * 由 LaunchedEffect 執行：被喚醒後推進背景，追上目標就停。
     *
     * 排程原則（UI 順暢優先）：
     * 1. 操作中（按鍵後 [YIELD_MS]）：背景照常動，但降到 ÷3、每秒 30 格，GPU 留給 UI（焦點彈簧、捲動）。
     * 2. 畫質階梯（解析度 ÷1～÷5 ＋ 更新率）依「每一幀的實際總耗時」（FrameMetrics）調整。
     *    GPU 跟不上時會把幀排隊：只看幀與幀的間隔會嚴重低估（海信實測：間隔 50ms、實際延遲 130ms，按鍵也跟著慢 0.1 秒）。
     *    總耗時超過更新間隔＝開始排隊，連續兩窗就降一檔，超過 1.8 倍立刻降。
     *    升檔前先用目前的成本推估下一檔（約 70% 成本跟像素數成正比），推估付得起才升，不會為了試探讓 UI 卡一下。
     * 3. 提前對焦：依剩餘動畫時間逐檔升解析度，但只升到「這台機器付得起」的檔位；
     *    更清楚的檔位（例如弱機上的原生解析度）等停下來、遙控器閒置一下再補畫——只有一幀，不影響操作。
     * 4. 播放速度平滑：每格最多推進 [MAX_STEP_MS]；變慢立即、變快緩慢。
     * 5. 背景模糊開啟時：GPU 不畫向量，改由背景執行緒畫小圖＋模糊（[runBlur]），GPU 只放大一張圖。
     */
    suspend fun run() {
        awaitStart()
        var pending = false
        while (true) {
            if (!pending) wake.receive()
            pending = false
            lastT = 0L
            speed = 1f
            tickMs = 33.3f
            moving = true
            val si = style.ordinal
            var div = learnedDiv[si]
            // 著色器樣式：解析度與格數都歸 GlBackground 的控制器（依 GPU 時間升降解析度、每秒 30 格不變）。
            // 引擎這邊固定每秒 30 格送畫面、不做自己的升降檔——引擎量的是主執行緒的成本，跟 GPU 無關，
            // 以前照樣會判成「卡在 CPU、改降更新率」，把著色器樣式降到每秒 20 格（海信上特魯謝緞帶一頓一頓）
            val glOwned = style.gl && !GlBackground.failedFor(style)
            if (glOwned) learnedIv[si] = 0
            var iv = learnedIv[si]
            var interval = INTERVALS[iv]
            val forced = debugDiv in 1..MAX_DIV
            // 著色器樣式的格數由 GlBackground 固定（每秒 30 或 15 格），不升到每秒 60 格：
            // 引擎多跑一倍的節拍，著色器就跟著多畫一倍（海信上色塊雜訊因此從 15 格變成 30 格）
            var fast = fastOk[si] && !debugNoFast && !forced && iv == 0 && !style.gl
            if (fast) interval = FAST_INTERVAL
            var fastUp = 0
            var fpsDrops = 0
            // 剛啟動的前幾秒（載入 App 清單、圖示、第一次烘玻璃）每一幀都慢，不拿來決定檔位
            val evalFrom = android.os.SystemClock.uptimeMillis() + if (coldStart) 7000L else 0L
            coldStart = false
            bgFps = (1000f / interval + .5f).toInt()
            if (!blurOn) renderDiv = if (forced) debugDiv else div // 降解析度立即生效（在動，看不出切換）
            if (forced) interval = 16.7f * debugEvery.coerceIn(1, 8)
            // 剛降過解析度：下一個量測窗要確認有沒有變快（沒變快＝CPU 瓶頸）
            var checkDivFrom = 0f
            var done = false
            var lastBgT = 0L
            var wasBusy = false
            var nextRestoreT = 0L
            var bgTicks = 0
            var lastGlassGl = -1L
            var lastGlassMs = 0L
            var skipMeasure = 2
            var winSum = 0f
            var winN = 0
            // 這一窗裡「晚了一格以上」的間隔有幾個：平均看不出來的頓（33、50ms 交錯，平均 40ms 剛好在門檻下）
            var winLong = 0
            latN = 0
            var fastWins = 0
            var slowWins = 0
            var ramping = false
            var rampTarget = 1
            var nextRampT = 0L
            synchronized(metricLock) { mCount = 0 }
            var held = false
            var lastAmbT = 0L
            while (!done) {
                withFrameNanos<Unit> { ns ->
                    val t = ns / 1_000_000L
                    val blur = blurOn
                    // 面板／抽屜滑動中：暫停（下一格從這裡接著走，不會跳）
                    if (android.os.SystemClock.uptimeMillis() < uiHoldUntil) {
                        held = true
                        return@withFrameNanos
                    }
                    if (held) { held = false; lastT = 0L; lastBgT = 0L; lastAmbT = 0L; skipMeasure = 2 }
                    // 操作中（按鍵後一小段時間）或面板／抽屜開著：背景照常動，但降到 ÷3、每秒 30 格，GPU 留給 UI。
                    // 速度不變，所以不會停住、也不會變慢。
                    val busy = android.os.SystemClock.uptimeMillis() < yieldUntil || covered
                    // 讓路模式：解析度降到 ÷3 是為了換流暢——更新率不再壓到每秒 15 格（以前取「15 格」與「這個樣式量到的更新率」
                    // 較慢的那個，結果又糊又卡）。改成：這個樣式付得起每秒 30 格就 30 格，再重的樣式也至少每秒 20 格。
                    // （不一律強制 30 格：星空這類 CPU 計算重的樣式，降解析度省不了多少，強制 30 格會拖慢焦點動畫）
                    // 每秒 60 格的時候操作中也維持 60 格（只降解析度）：更新率一變，流動看起來就頓一下
                    val due = if (busy && !fast) min(max(interval, BUSY_INTERVAL), BUSY_SLOWEST) else interval
                    if (lastBgT != 0L && t - lastBgT < due - 6f) return@withFrameNanos
                    val divBefore = renderDiv
                    var measure = false
                    if (busy) {
                        wasBusy = true
                        // 每秒 60 格的樣式夠便宜，操作中不用降解析度（一降一升，細的光束看起來忽粗忽細）
                        // 這個樣式本來就便宜（量到的一幀總耗時 12ms 以內）也不用降：一降一升，背景看起來忽糊忽清楚
                        val cheap = costLat[si] in 0f..12f && costDiv[si] <= renderDiv
                        if (!forced && !blur && !fast && !cheap && renderDiv < BUSY_DIV) renderDiv = BUSY_DIV // 降解析度立即生效
                    } else if (wasBusy) {
                        // 操作結束：重新量測，解析度之後逐檔拉回
                        wasBusy = false
                        skipMeasure = 2
                        nextRestoreT = t + RAMP_STEP_MS
                    } else if (lastBgT != 0L) {
                        // 量測：兩格背景之間實際隔多久（備援指標；主要看 FrameMetrics 的總耗時）
                        if (skipMeasure > 0) skipMeasure-- else {
                            val gap = (t - lastBgT).toFloat()
                            winSum += gap; winN++; measure = true
                            if (gap > interval * LONG_GAP) winLong++
                        }
                    }
                    lastBgT = t
                    pace(ns)
                    if (holdMs > 0) { holdUntil = t + holdMs; holdMs = 0 }
                    stepBounce(t)
                    // 持續動畫的樣式（星空、深海、光束）與簡潔模式的彈跳點：追上目標也不停
                    val settled = step(t)
                    // 三色濃醬：攪拌中心還在動、還沒捲緊或鬆完就繼續畫（彈簧與捲緊要 3 秒左右，比轉場長）；
                    // 停穩後才停，之後補一張原生解析度、不再重畫（向量路徑每格重填很吃畫面執行緒）
                    done = settled && t > holdUntil && !style.ambient && !bounce && !(style == BgStyle.SAUCE && GlStyles.Sauce.settling)
                    if (done) snapToTarget()
                    // 累加用雙精度（單精度一路加上去，幾個小時後每一格加的量會被捨入吃掉一部分，流動就不均勻）
                    // 持續流動也跟著播放速度（跟不上每秒 30 格時放慢，每格的變化量不變大）
                    if (debugAtJump >= 0.0) { atD = debugAtJump % Loop.P; debugAtJump = -1.0; Log.i(TAG, "動畫時鐘撥到 ${atD.toInt()} 秒") }
                    if (lastAmbT != 0L) { atD = (atD + min(t - lastAmbT, 100L) / 1000.0 * speed) % Loop.P; st.at = atD.toFloat() }
                    lastAmbT = t
                    st.nowMs = t
                    st.record(t)

                    if (!blur && !forced) {
                        // 操作結束後：解析度逐檔拉回到這段轉場的檔位（不一下子變清楚）
                        if (!busy && !ramping && renderDiv > div && t >= nextRestoreT) {
                            renderDiv--
                            nextRestoreT = t + RAMP_STEP_MS
                            skipMeasure = 2
                        }
                        // 提前對焦：剩餘時間只夠「每 RAMP_STEP_MS 升一檔」升到付得起的檔位時，就開始逐檔升
                        if (!busy && !done) {
                            if (!ramping) {
                                val target = affordableDiv(si, interval)
                                if (renderDiv > target) {
                                    val rem = max(remainingMs() / max(speed, 0.2f), (holdUntil - t).toFloat())
                                    if (rem < (renderDiv - target) * RAMP_STEP_MS + RAMP_LEAD_MS) {
                                        ramping = true
                                        rampTarget = target
                                        nextRampT = t
                                        Log.i(TAG, "${style.id} early sharpen: ${rem.toInt()}ms left, div $renderDiv -> $target")
                                    }
                                }
                            }
                            if (ramping && renderDiv > rampTarget && t >= nextRampT) {
                                renderDiv--
                                nextRampT = t + RAMP_STEP_MS
                            }
                            // 持續流動的樣式沒有「轉場結束」：提前對焦升完就把它當成新的檔位、繼續量測。
                            // 以前這裡一直停在「對焦中」，之後再也不評估——剛啟動時量到的慢檔位（÷3～4、每秒 20～30 格）就這樣卡到最後
                            if (ramping && renderDiv <= rampTarget && style.ambient) {
                                ramping = false
                                div = renderDiv; learnedDiv[si] = div
                                skipMeasure = 2
                            }
                        }
                    }

                    // 玻璃（畫小張背景＋高斯模糊）在背景執行緒做，主執行緒只送出要求；忙的話自動合併成一次
                    // 著色器樣式：用這一格的狀態排一張 GL 小圖（畫好才重畫全螢幕背景）。
                    // 操作中（按鍵後一小段時間、面板開著）讓路：每兩格才畫一張，GPU 留給焦點動畫與捲動
                    // 讓路的方式和 CPU 樣式一樣：重的樣式降一檔解析度，每秒 30 格不變（以前是每兩格才畫一張，抽屜打開時背景只剩每秒 15 格）
                    if (style.gl) GlBackground.request(style, st, busy)
                    // 玻璃每秒更新幾次由 GlassRate 依負載決定（玻璃總共最多用掉一個核心的 80%，每秒 8～30 次）。
                    // 每更新一次，畫面上每一片液態玻璃都要重新取色；玻璃在兩次之間交叉淡化（見 LiquidGlass 的 GlassBake），任何頻率看起來都連續。
                    // 照時間抽（不照格數）；容許早 8ms，不然每秒 30 格時 66.7ms 的間隔常常要等到第三格
                    // 著色器樣式：GL 那邊照同一個間隔畫玻璃小圖，每畫好一張就更新一次——以前照引擎的格數另外抽，
                    // 和 GL 的節奏對不上，有時拿到同一張、有時跳過，實際只剩每秒 3～5 次
                    tw.liuli.launcher.ui.glass.GlassRate.busy = busy
                    val glassNow = android.os.SystemClock.uptimeMillis()
                    val glassDue = glassNow - lastGlassMs >= tw.liuli.launcher.ui.glass.GlassRate.intervalMs - 8f
                    if (style.gl) {
                        val gv = GlBackground.version
                        if (done || gv != lastGlassGl) { lastGlassGl = gv; requestGlass() }
                        bgTicks++
                    } else {
                        bgTicks++
                        if (done || glassDue) { lastGlassMs = glassNow; requestGlass() }
                    }
                    if (blur) blurReq.trySend(Unit)
                    if (glassDirty) { glassDirty = false; glassVersion++ }
                    // 這一格的實際耗時稍後由 FrameMetrics 送回；只採計「穩定在同一檔、不在操作中」的格
                    noteTick(ns, measure && !blur && !forced && !ramping && renderDiv == div && renderDiv == divBefore)
                    frame++
                }
                drainLatency()
                if (android.os.SystemClock.uptimeMillis() < evalFrom) { winSum = 0f; winN = 0; winLong = 0; latN = 0 }
                else if (glOwned) { winSum = 0f; winN = 0; winLong = 0; latN = 0 }
                else if (!forced && !blurOn && !ramping && renderDiv == div && (latN >= LAT_WINDOW || winN >= ADAPT_WINDOW * 2)) {
                    // 總耗時（中位數）：沒有排隊時就是這一幀真正的成本；超過更新間隔＝開始排隊
                    val lat = if (latN > 0) median(latBuf, latN) else -1f
                    val avg = if (winN > 0) winSum / winN else interval
                    // 頓的比例：Android 9 的 FrameMetrics 總耗時不含等 GPU 畫完，顯示晶片跟不上時「總耗時」看起來很好，
                    // 只有畫面的間隔會一格 33、一格 50ms 地頓（海信 Mali-470 上星空銀河四成的間隔是 50ms，平均 40ms 剛好在門檻下）
                    val longFrac = if (winN > 0) winLong.toFloat() / winN else 0f
                    winSum = 0f; winN = 0; winLong = 0; latN = 0
                    if (lat >= 0f) { costLat[si] = lat; costDiv[si] = div }
                    // 成本取總耗時與實際間隔較大的那個：顯示晶片跟不上時總耗時偏低，間隔才是真的
                    val cost = if (lat >= 0f) max(lat, avg) else avg
                    val slow = avg > interval * SLOW_RATIO || lat > interval * LAT_SLOW || longFrac > LONG_SLOW
                    val verySlow = avg > interval * VERY_SLOW_RATIO || lat > interval * LAT_VERY_SLOW
                    // 背景優先於毛玻璃：跟不上時先降毛玻璃的更新次數，到最低了才降背景（剛升完檔就跟不上是試探失敗，照常退回）
                    if (slow && android.os.SystemClock.uptimeMillis() - lastUpgradeAt > 4000 && tw.liuli.launcher.ui.glass.GlassRate.yieldToBackground()) { slowWins = 0; skipMeasure = 2; continue }
                    // 升檔要「推估」付得起：先加回更新率，再加解析度
                    val canUp = avg < interval * FAST_RATIO && longFrac <= LONG_OK && when {
                        iv > 0 -> lat < 0f || lat <= INTERVALS[iv - 1] * LAT_UP
                        div > 1 -> lat < 0f || lat * scaleCost(div, div - 1) <= interval * LAT_UP
                        else -> false
                    }
                    val now = android.os.SystemClock.uptimeMillis()
                    // ── 每秒 60 格：這個樣式一幀夠便宜就升上去（優先於升解析度——流暢比清楚重要）；跟不上就退回 30 格，退避時間加倍 ──
                    if (fast) {
                        if (!debugNoFast && slow && now - lastUpgradeAt < 3000 && div < MAX_DIV) {
                            // 剛升完解析度就跟不上：解析度退回去、過一陣子再試，60 格留著
                            div++; learnedDiv[si] = div; renderDiv = div; skipMeasure = 2; slowWins = 0
                            upBackoff = min(upBackoff * 2, MAX_BACKOFF_MS); upBlockedUntil = now + upBackoff
                            continue
                        }
                        if (debugNoFast || (slow && (++slowWins >= 2 || verySlow))) {
                            slowWins = 0; fast = false; fastOk[si] = false
                            // 試過兩次都撐不住：這次執行期間不再試（每試一次，流動的節奏就變一次，反而頓）
                            if (++fastFails[si] >= 2) fastBlockedUntil = Long.MAX_VALUE
                            else { fastBlockedUntil = now + fastBackoff; fastBackoff = min(fastBackoff * 2, 120_000L) }
                            interval = INTERVALS[iv]; bgFps = (1000f / interval + .5f).toInt(); skipMeasure = 2
                            Log.i(TAG, "${style.id} 60->30fps lat=${lat.toInt()}ms gap=${avg.toInt()}ms")
                        } else if (!slow) {
                            slowWins = 0
                            // 60 格還有餘裕：解析度一檔一檔升回去（推估付得起才升）
                            if (div > 1 && lat >= 0f && lat * scaleCost(div, div - 1) <= interval * LAT_UP && now >= upBlockedUntil) {
                                if (++fastWins >= 2) {
                                    fastWins = 0; div--; learnedDiv[si] = div; renderDiv = div; skipMeasure = 2; lastUpgradeAt = now
                                    Log.i(TAG, "${style.id} 60fps div ${div + 1}->$div lat=${lat.toInt()}ms")
                                }
                            } else fastWins = 0
                        }
                        continue
                    }
                    if (!debugNoFast && !style.gl && iv == 0 && checkDivFrom == 0f && !slow && lat >= 0f && lat <= FAST_AFFORD && avg < interval * FAST_RATIO && now >= fastBlockedUntil) {
                        if (++fastUp >= 2) {
                            fastUp = 0; fast = true; fastOk[si] = true; slowWins = 0; fastWins = 0
                            interval = FAST_INTERVAL; bgFps = 60; skipMeasure = 2
                            Log.i(TAG, "${style.id} 30->60fps lat=${lat.toInt()}ms")
                            continue
                        }
                    } else fastUp = 0
                    val oldDiv = div
                    val oldIv = iv
                    if (checkDivFrom > 0f) {
                        // 降解析度後幾乎沒變快、而且還是跟不上：這個樣式卡在 CPU，解析度還原、改降更新率
                        if (slow && cost > checkDivFrom * 0.85f && cost > interval * LAT_UP) {
                            cpuBound[si] = true
                            div = max(1, div - 1)
                            if (slow && iv < INTERVALS.lastIndex) iv++
                            Log.i(TAG, "${style.id} cpu-bound (${checkDivFrom.toInt()}ms -> ${cost.toInt()}ms), use fps instead")
                        }
                        checkDivFrom = 0f
                    } else {
                        when {
                            slow -> {
                                fastWins = 0
                                if (++slowWins >= 2 || verySlow) {
                                    slowWins = 0
                                    // 「卡在 CPU」的判斷可能是量測時剛好被別的事拖慢而誤判：靠降更新率降了兩次還是慢，就改回降解析度再試
                                    if (cpuBound[si] && ++fpsDrops >= 2 && div < MAX_DIV) { cpuBound[si] = false; fpsDrops = 0 }
                                    if (!cpuBound[si] && div < MAX_DIV) {
                                        div++
                                        checkDivFrom = cost
                                    } else if (iv < INTERVALS.lastIndex) {
                                        iv++
                                    }
                                    // 剛升檔就變慢＝試探失敗：退避時間加倍
                                    upBackoff = if (now - lastUpgradeAt < 1500) min(upBackoff * 2, MAX_BACKOFF_MS) else BASE_BACKOFF_MS
                                    upBlockedUntil = now + upBackoff
                                }
                            }
                            canUp -> {
                                slowWins = 0
                                if (++fastWins >= 2 && now >= upBlockedUntil) {
                                    fastWins = 0
                                    if (iv > 0) iv-- else div--
                                    lastUpgradeAt = now
                                }
                            }
                            else -> { fastWins = 0; slowWins = 0 }
                        }
                    }
                    if (div != oldDiv || iv != oldIv) {
                        Log.i(TAG, "${style.id} div $oldDiv->$div, ${(1000f / INTERVALS[oldIv]).toInt()}->${(1000f / INTERVALS[iv]).toInt()}fps lat=${lat.toInt()}ms gap=${avg.toInt()}ms")
                        learnedDiv[si] = div
                        learnedIv[si] = iv
                        interval = INTERVALS[iv]
                        bgFps = (1000f / interval + .5f).toInt()
                        renderDiv = div
                        skipMeasure = 2
                    }
                }
            }
            moving = false
            if (blurOn) blurReq.trySend(Unit)
            if (glassDirty) { glassDirty = false; glassVersion++ }
            frame++
            if (blurOn) continue
            // 著色器樣式（只在轉場時動的）：停下來、遙控器閒置一下之後補畫一張原生解析度（和 CPU 樣式靜止後補原生一樣）
            if (style.gl && !style.ambient && !GlBackground.failedFor(style)) {
                val stoppedAt = android.os.SystemClock.uptimeMillis()
                var interrupted = false
                while (true) {
                    val wait = max(inputAt, stoppedAt) + STATIC_IDLE_MS - android.os.SystemClock.uptimeMillis()
                    if (wait <= 0) break
                    if (withTimeoutOrNull(wait) { wake.receive() } != null) { interrupted = true; break }
                }
                if (interrupted) { pending = true; continue }
                GlBackground.request(style, st, still = true)
                continue
            }
            // 靜止後逐檔升回原生解析度。這台機器付不起的檔位（轉場中用不到的）要等遙控器閒置
            // [STATIC_IDLE_MS] 才畫——只畫一幀，但弱機上這一幀可能要 0.1 秒，不能剛好擋到按鍵。新的焦點變化一來就中斷。
            val afford = if (forced) 1 else affordableDiv(si, interval)
            val stoppedAt = android.os.SystemClock.uptimeMillis()
            while (renderDiv > 1) {
                val expensive = renderDiv - 1 < afford
                var wait = RAMP_STEP_MS
                if (expensive) wait = max(wait, max(inputAt, stoppedAt) + STATIC_IDLE_MS - android.os.SystemClock.uptimeMillis())
                if (withTimeoutOrNull(wait) { wake.receive() } != null) { pending = true; break }
                if (expensive && android.os.SystemClock.uptimeMillis() - inputAt < STATIC_IDLE_MS) continue
                renderDiv--
                frame++
            }
        }
    }

    /** 目前這個樣式在轉場中付得起的最清楚解析度（由最近量到的總耗時推估）；還沒量過＝原生。 */
    private fun affordableDiv(si: Int, interval: Float): Int {
        val lat = costLat[si]
        if (lat < 0f) return 1
        val d0 = costDiv[si]
        var d = d0
        while (d > 1 && lat * scaleCost(d0, d - 1) <= interval * LAT_UP) d--
        // 量到的檔位本身就付不起：至少維持在量到的檔位（降檔由控制器處理）
        return d
    }

    /** 記下這一格背景的 vsync 時間；FrameMetrics 回報時用它對上是哪一格。 */
    private fun noteTick(ns: Long, ok: Boolean) {
        synchronized(metricLock) {
            tickNs[tickHead] = ns
            tickOk[tickHead] = ok
            tickHead = (tickHead + 1) % TICKS
        }
    }

    /** 把 FrameMetrics 回報的總耗時對到背景格，放進 [latBuf]。 */
    private fun drainLatency() {
        synchronized(metricLock) {
            for (k in 0 until mCount) {
                val v = mVsync[k]
                for (j in 0 until TICKS) {
                    if (tickOk[j] && abs(tickNs[j] - v) < 1_500_000L) {
                        tickOk[j] = false
                        if (latN < latBuf.size) latBuf[latN++] = mTotal[k] / 1e6f
                        break
                    }
                }
            }
            mCount = 0
        }
    }

    /** 由 Activity 的 FrameMetrics 監聽器（另一條執行緒）呼叫：每一幀的 vsync 時間與總耗時（奈秒）。 */
    fun onFrameMetrics(vsyncNs: Long, totalNs: Long, uiNs: Long) {
        // 開面板、第一次組合新畫面時，主執行緒會忙上幾十～幾百毫秒；那是介面的成本，不能讓背景降檔（更不能被判成 CPU 瓶頸）
        if (uiNs > UI_NOISE_NS) return
        synchronized(metricLock) {
            if (mCount < M_CAP) { mVsync[mCount] = vsyncNs; mTotal[mCount] = totalNs; mCount++ }
        }
    }

    /**
     * 估計動畫還要多久停（毫秒）：各通道以指數收斂估「降到停止門檻」所需時間，取最大。
     * 兩級 RC 的尾巴大約以 TAU2 收斂，中間級的差距也算進去。
     */
    private fun remainingMs(): Float {
        fun tail(res: Float, thr: Float, tau: Float) = if (res <= thr) 0f else tau * ln(res / thr)
        val hue = abs(hueDelta(st.h, tH)) + abs(hueDelta(mH, tH))
        val pos = max(abs(tFx - st.fx) + abs(tFx - mFx), abs(tFy - st.fy) + abs(tFy - mFy))
        val sat = abs(tS - st.s) + abs(tS - mS)
        return maxOf(
            maxOf(tail(hue, 1f, TAU2), tail(pos, 0.003f, TAU2), tail(sat, 0.006f, TAU2)),
            maxOf(tail(charge, 0.02f, TAU_PULSE_OUT), tail(abs(rippleTarget - st.ripple), 0.02f, TAU_RIPPLE)),
        )
    }

    private fun step(t: Long): Boolean {
        // 播放速度：每格的變化量要跟每秒 30 格時一樣——實際畫面的間隔（平滑過）超過 1/30 秒（容許一點抖動）就等比放慢，最慢 [SPEED_MIN]；
        // 著色器樣式看 GL 實際交出畫面的間隔（引擎的節拍正常，GPU 卻可能跟不上）。單一格太久（>1/15 秒）也照舊限制推進量。
        // 速度變慢立即生效、變快則慢慢加速
        val raw = if (lastT == 0L) 16.7f else (t - lastT).toFloat().coerceAtLeast(1f)
        lastT = t
        tickMs += (raw.coerceAtMost(100f) - tickMs) * .15f
        val eff = if (style.gl && !GlBackground.failedFor(style)) max(tickMs, GlBackground.frameMs) else tickMs
        val targetSpeed = min(min(1f, max(SPEED_MIN, SPEED_REF_MS / eff)), MAX_STEP_MS / raw)
        speed = if (targetSpeed < speed) targetSpeed else speed + (targetSpeed - speed) * rc(TAU_SPEED, raw)
        val dt = raw * speed
        val a1 = rc(TAU1, dt)
        val a2 = rc(TAU2, dt)
        mH = towardHue(mH, tH, a1); st.h = towardHue(st.h, mH, a2)
        mS += (tS - mS) * a1; st.s += (mS - st.s) * a2
        mFx += (tFx - mFx) * a1; st.fx += (mFx - st.fx) * a2
        mFy += (tFy - mFy) * a1; st.fy += (mFy - st.fy) * a2
        charge *= exp(-dt / TAU_PULSE_OUT)
        st.pulse += (charge - st.pulse) * rc(TAU_PULSE_IN, dt)
        st.dir += (dirT - st.dir) * a1
        st.ripple += (rippleTarget - st.ripple) * rc(TAU_RIPPLE, dt)
        // 剩下的差距小到看不出來就停（色相 <1°、位置 <0.3%、脈動 <2%），停下時直接對齊目標
        val dh = abs(hueDelta(st.h, tH))
        return dh < 1f && abs(tS - st.s) < 0.006f && abs(tFx - st.fx) < 0.003f && abs(tFy - st.fy) < 0.003f &&
            charge < 0.02f && st.pulse < 0.02f && abs(rippleTarget - st.ripple) < 0.02f
    }

    private fun snapToTarget() {
        st.h = tH; mH = tH; st.s = tS; mS = tS
        st.fx = tFx; mFx = tFx; st.fy = tFy; mFy = tFy
        charge = 0f; st.pulse = 0f; st.ripple = rippleTarget; st.dir = dirT
    }

    /** 把目前狀態送給玻璃執行緒（只做快照排隊，主執行緒幾乎不花時間）。 */
    private fun requestGlass() {
        glassReq.trySend(Unit)
    }

    /**
     * 玻璃更新迴圈（由 LaunchedEffect 在主執行緒啟動）。
     * 在主執行緒拍快照 → 背景執行緒畫一張清楚的小圖（[SHARP_W]×[SHARP_H]，給玻璃邊緣的折射／色散取樣）→
     * 把它縮成 120×68＋三次盒狀模糊（≈高斯）→ 兩張都過曝 → 回主執行緒寫進 [glass] 與 [glassSharp]。
     * 樣式只畫一次：模糊的那張是從清楚的那張縮出來的。
     * 電視 CPU 上這一套約 30～40ms，以前放在主執行緒會讓每次背景更新都卡一格；現在 UI 完全不等它。
     */
    suspend fun runGlass() {
        var gN = 0; var gDraw = 0L; var gRest = 0L; var gSince = 0L; var gCpu = 0L
        while (true) {
            glassReq.receive()
            val g0 = System.nanoTime()
            var g1 = 0L
            workState.copyFrom(st)
            val s = style
            val revealed = started.isCompleted
            val sc = sharpScale.coerceIn(1, 4)
            val shW = GLASS_W * sc; val shH = GLASS_H * sc
            val back = sharpBack?.takeIf { it.w == shW && it.h == shH } ?: tw.liuli.launcher.ui.glass.GlassSharp(IntArray(shW * shH), shW, shH)
            val spx = back.px
            withContext(Dispatchers.Default) {
                val c0 = android.os.SystemClock.currentThreadTimeMillis()
                val n0 = android.os.Debug.threadCpuTimeNanos()
                try {
                if (!revealed) {
                    // 冷啟動、背景還是黑的：玻璃也只透出黑色（不然時鐘的焦點玻璃會先露出彩色背景）
                    px.fill(0xFF000000.toInt())
                    spx.fill(0xFF000000.toInt())
                } else {
                    if (workBitmap.width != shW || workBitmap.height != shH) {
                        workImage = ImageBitmap(shW, shH)
                        workCanvas = Canvas(workImage)
                        workBitmap = workImage.asAndroidBitmap()
                    }
                    workScope.draw(Density(1f), LayoutDirection.Ltr, workCanvas, Size(shW.toFloat(), shH.toFloat())) {
                        scale(shW / LOGICAL_W, shH / LOGICAL_H, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                            drawStyle(s, workState, dither = false)
                        }
                    }
                    workBitmap.getPixels(spx, 0, shW, 0, 0, shW, shH)
                    g1 = System.nanoTime()
                    // 模糊的那張：清楚的那張每 sc×sc 格平均成一格，再模糊
                    shrink(spx, shW, px, GLASS_W, GLASS_H, sc)
                    repeat(3) {
                        boxBlurH(px, tmp, GLASS_W, GLASS_H, BLUR_R)
                        boxBlurV(tmp, px, GLASS_W, GLASS_H, BLUR_R)
                    }
                }
                expose(px)
                exposeFast(spx)
                } finally {
                    gCpu += android.os.SystemClock.currentThreadTimeMillis() - c0
                    tw.liuli.launcher.ui.glass.GlassRate.addCpu(android.os.Debug.threadCpuTimeNanos() - n0)
                }
            }
            // 量測：玻璃小圖每張的 CPU 成本（畫樣式／模糊＋過曝）與每秒張數，每 60 張印一次
            val g2 = System.nanoTime()
            if (g1 != 0L) { gDraw += g1 - g0; gRest += g2 - g1 }
            if (gN == 0) gSince = g0
            if (++gN >= 60) {
                if (GlBackground.verbose) Log.i(TAG, "glass ${s.id}: draw %.1fms + blur %.1fms, %.1f/s, cpu %.0fms/s".format(gDraw / 60 / 1e6f, gRest / 60 / 1e6f, 60e9f / (g2 - gSince), gCpu * 1e9f / (g2 - gSince)))
                gN = 0; gDraw = 0; gRest = 0; gCpu = 0
            }
            glassBitmap.setPixels(px, 0, GLASS_W, 0, 0, GLASS_W, GLASS_H)
            // 清楚的那張：剛寫好的換到前面，原本前面的那份下一次拿來寫
            sharpBack = glassSharp
            glassSharp = back
            // 轉場中：等下一格背景一起重畫（省一次整個畫面的重繪）；靜止時立刻更新
            tw.liuli.launcher.ui.bg.UiTrace.hit("glassImg")
            if (moving) glassDirty = true else glassVersion++
            tw.liuli.launcher.ui.glass.GlassRate.updated()
        }
    }

    /**
     * 背景模糊（[blurLevel] > 0）：在背景執行緒把樣式畫在小圖上、三次盒狀模糊（半徑 2，≈高斯 σ 2.45 個小圖像素），
     * GPU 只負責把小圖雙線性放大到全螢幕——向量完全不上 GPU。
     *
     * 為什麼可以畫這麼小（docs/blur-shortcut.md 的實驗）：小圖上的模糊 σ ≥ 2 個小圖像素時，
     * 「小圖＋模糊＋放大」和「原生解析度畫完再做高斯模糊」差異 ≤ 3／255，看不出來，也不會有鋸齒；
     * 低於 2 個像素誤差會跳到 15～40 階（出現格子與鋸齒）。所以縮小倍數 f ＝ 目標 σ ÷ 2.5，模糊越強、小圖越小、越省。
     */
    suspend fun runBlur() {
        awaitStart()
        val scope = CanvasDrawScope()
        val state = BgState()
        var work: ImageBitmap? = null
        var canvas: Canvas? = null
        var bpx = IntArray(0)
        var btmp = IntArray(0)
        var n = 0
        var spentDraw = 0L
        var spentBlur = 0L
        // 三張輪替：一張正在顯示、一張是淡化的起點、一張給這次寫入
        val ring = arrayOfNulls<ImageBitmap>(3)
        var ri = 0
        var lastOutAt = 0L
        var gapAvg = 0f
        while (true) {
            blurReq.receive()
            if (trimPending) {
                // 離開琉璃：輪替圖、工作圖都放掉；回來後下一次要求時重建
                trimPending = false
                ring.fill(null); work = null; canvas = null; bpx = IntArray(0); btmp = IntArray(0)
                if (tw.liuli.launcher.MemoryTrim.hidden) continue
            }
            val lvl = blurLevel
            if (lvl <= 0) { blurImage = null; blurPrev = null; continue }
            val f = blurFactor(lvl)
            val bw = max(8, ceil(viewW / f).toInt())
            val bh = max(8, ceil(viewH / f).toInt())
            if (work == null || work.width != bw || work.height != bh) {
                work = ImageBitmap(bw, bh)
                canvas = Canvas(work)
                bpx = IntArray(bw * bh)
                btmp = IntArray(bw * bh)
            }
            state.copyFrom(st)
            val s = style
            val wImg = work!!
            val c = canvas!!
            val px = bpx
            val tmp = btmp
            var tDraw = 0L
            val t0 = android.os.SystemClock.uptimeMillis()
            withContext(Dispatchers.Default) {
                val bmp = wImg.asAndroidBitmap()
                bmp.eraseColor(0xFF000000.toInt())
                scope.draw(Density(1f), LayoutDirection.Ltr, c, Size(bw.toFloat(), bh.toFloat())) {
                    scale(bw / LOGICAL_W, bh / LOGICAL_H, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                        drawStyle(s, state, dither = false)
                    }
                }
                bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                tDraw = android.os.SystemClock.uptimeMillis()
                repeat(3) { pass ->
                    boxBlurH(px, tmp, bw, bh, BG_BLUR_R)
                    // 最後一次：抖色（每個通道各自加不到一階的噪點再取整數），模糊後的大面積漸層不會斷成色帶
                    boxBlurV(tmp, px, bw, bh, BG_BLUR_R, dither = pass == 2)
                }
            }
            val t1 = android.os.SystemClock.uptimeMillis()
            // 輸出圖：三張輪替（在主執行緒、兩幀之間寫入，RenderThread 不會讀到一半；正在顯示與淡化起點的那兩張不動）
            ri = (ri + 1) % ring.size
            var out = ring[ri]
            if (out == null || out.width != bw || out.height != bh) { out = ImageBitmap(bw, bh); ring[ri] = out }
            out.asAndroidBitmap().setPixels(px, 0, bw, 0, 0, bw, bh)
            val cur = blurImage
            blurPrev = if (cur != null && cur.width == bw && cur.height == bh) cur else null
            // 交叉淡化時間＝輸出間隔的平均；隔很久才來一張（靜止後第一張）就直接換
            val gap = (t1 - lastOutAt).toFloat()
            gapAvg = if (lastOutAt == 0L || gap > 600f) 0f else if (gapAvg == 0f) gap else gapAvg + (gap - gapAvg) * 0.3f
            lastOutAt = t1
            blurFadeMs = if (gapAvg > 45f && blurPrev != null) min(gapAvg, 300f).toInt() else 0
            blurImage = out
            blurVersion++
            spentDraw += tDraw - t0
            spentBlur += t1 - tDraw
            if (++n % 60 == 0) {
                Log.i(TAG, "blur L$lvl ${bw}x$bh (f=${"%.1f".format(f)}): draw ${spentDraw / 60}ms + blur ${spentBlur / 60}ms, fade ${blurFadeMs}ms")
                spentDraw = 0; spentBlur = 0
            }
        }
    }

    /** 模糊等級 → 縮小倍數：σ（以 1080p 為準，依螢幕高度等比）÷ 2.5（三次半徑 2 盒狀模糊＋取樣＋放大的總 σ ≈ 2.5f）。 */
    private fun blurFactor(level: Int): Float {
        val sigma = BLUR_SIGMAS[level.coerceIn(0, BLUR_SIGMAS.lastIndex)] * viewH / 1080f
        return max(1.5f, sigma / 2.5f)
    }

    /** 背景模糊等級：0＝關。 */
    @Volatile private var trimPending = false

    /** 離開琉璃：模糊用的輪替圖與工作圖交給系統回收（下一次要畫時再建）。 */
    fun trimMemory() {
        trimPending = true
        YushanRidge.release()
        GlBackground.release()
        blurImage = null
        blurPrev = null
        blurReq.trySend(Unit)
    }

    /** 回到琉璃：如果開著背景模糊，馬上重算一張。 */
    fun untrimMemory() {
        blurReq.trySend(Unit)
        frame++
    }

    fun applyBlur(level: Int) {
        blurLevel = level.coerceIn(0, BLUR_SIGMAS.lastIndex)
        blurReq.trySend(Unit)
        frame++
    }

    /** 由背景圖層告知實際的畫面像素尺寸（模糊小圖依此計算）。 */
    fun setViewport(w: Int, h: Int) {
        if (w > 0 && h > 0 && (w != viewW || h != viewH)) {
            viewW = w; viewH = h
            blurReq.trySend(Unit)
        }
    }

    companion object {
        const val LOGICAL_W = 480f
        const val LOGICAL_H = 270f
        // 玻璃用的背景小圖：原生 1080p 的 1／16。很模糊，所以可以畫得極小再由 GPU 線性放大（docs/blur-shortcut.md：
        // 小圖上的模糊 σ ≥ 2 個小圖像素就不會出現格子或鋸齒）。半徑 2 的盒狀模糊三次 ≈ σ 2.45 小圖像素 ≈ 1080p 上 39 像素。
        // 以前是 240×135、半徑 5（σ ≈ 44 像素），模糊程度幾乎一樣，CPU 每張要算的像素只剩 1／4。
        const val GLASS_W = 120
        const val GLASS_H = 68
        /**
         * 玻璃邊緣折射／色散用的「清楚」背景＝玻璃小圖的幾倍（1～4）：2＝240×136（1080p 上一格 8 像素）、4＝480×272（一格 4 像素）。
         * 越大，邊緣折射出來的細節、紅藍分開的色邊越清楚；成本是這張圖要畫的像素（CPU 樣式是軟體繪圖，照像素數成長；
         * 著色器樣式是多畫、多讀回這麼大的一張）。1＝和玻璃小圖一樣大（最省，折射看不太出來）。
         * 預設 2：樣式的繪圖成本是以前 120×68 的 4 倍（[tw.liuli.launcher.ui.glass.GlassRate] 會照實測的 CPU 自動調低玻璃每秒更新的次數）。
         * adb ACTION=glasssharp:N 可以即時切換比較（不存）。
         */
        @Volatile var sharpScale = 2
        val SHARP_W: Int get() = GLASS_W * sharpScale.coerceIn(1, 4)
        val SHARP_H: Int get() = GLASS_H * sharpScale.coerceIn(1, 4)
        /** 冷啟動等第一個焦點最多多久（毫秒），之後從中央開始擴散。 */
        private const val REVEAL_FALLBACK_MS = 4000L
        /** 彈跳點的速度（畫面寬／高的比例，每秒）：橫越一次約 25 秒，慢得不會有急迫感。 */
        private const val BOUNCE_VX = .03f
        private const val BOUNCE_VY = .021f
        private const val BOUNCE_MIN = .1f
        private const val BOUNCE_MAX = .9f
        private const val DWELL = 180L
        private const val MAX_WAIT = 450L
        private const val TAU1 = 380f
        private const val TAU2 = 460f
        private const val TAU_PULSE_IN = 260f
        private const val TAU_PULSE_OUT = 600f
        private const val TAU_RIPPLE = 900f
        private const val BLUR_R = 2
        /** 背景模糊在小圖上的盒狀模糊半徑（三次 ≈ 高斯 σ 2.45 個小圖像素，≥2 才不會有格子與鋸齒）。 */
        private const val BG_BLUR_R = 2
        /** 背景模糊等級對應的 σ（1080p 像素）。 */
        val BLUR_SIGMAS = floatArrayOf(0f, 8f, 12f, 18f, 24f, 36f, 48f)

        /** 目前的引擎（給 Activity 的 FrameMetrics 監聽器）。 */
        @Volatile var active: BackgroundEngine? = null
        private const val TICKS = 32
        private const val M_CAP = 64
        /** 每幾格（有 FrameMetrics 的）背景評估一次。 */
        private const val LAT_WINDOW = 4
        /** 總耗時超過更新間隔的倍數：1.0＝開始排隊（連續兩窗降檔）；1.8＝立刻降。 */
        private const val LAT_SLOW = 1.0f
        private const val LAT_VERY_SLOW = 1.8f
        /** 推估的下一檔總耗時要在更新間隔的 85% 以內才升檔。 */
        private const val LAT_UP = 0.85f
        /** 靜止後，付不起的清楚檔位要等遙控器閒置這麼久才補畫。 */
        private const val STATIC_IDLE_MS = 700L
        /** 這一幀之前主執行緒的延遲＋重新組合超過 8ms＝被介面拖慢，不採計。 */
        private const val UI_NOISE_NS = 8_000_000L

        /** 解析度除數 from → to 的成本倍數：約 30% 固定（CPU、合成）＋70% 跟像素數成正比。 */
        private fun scaleCost(from: Int, to: Int) = 0.3f + 0.7f * (from * from).toFloat() / (to * to).toFloat()

        private fun median(a: FloatArray, n: Int): Float {
            val c = a.copyOf(n); c.sort(); return c[n / 2]
        }

        private const val TAG = "LiuliBg"

        /**
         * 量測用（adb）：強制背景解析度除數與更新間隔（幾個畫面一次），0＝自動。
         * adb shell am start -n tw.liuli.launcher/.MainActivity --ei bgDiv 2 --ei bgEvery 2
         */
        @Volatile var debugDiv = 0
        @Volatile var debugEvery = 2
        const val MAX_DIV = 5

        /**
         * 背景更新間隔檔位：30／20／15fps。
         * 太慢時先降解析度（GPU 瓶頸）；降解析度沒有用的樣式（CPU 瓶頸）改降更新率；再慢就靠慢速播放。
         */
        private val INTERVALS = floatArrayOf(33.3f, 50f, 66.7f)
        /** 每秒 60 格的間隔，以及升到 60 格的門檻：30 格時量到的一幀總耗時要在這個數以內（毫秒）。 */
        private const val FAST_INTERVAL = 16.7f
        private const val FAST_AFFORD = 11f
        /** 量測用：不升到每秒 60 格。 */
        @Volatile var debugNoFast = false
        /** 目前背景的更新率（fps，自動在 30／20／15 之間調整）；技術宅模式的儀表列會顯示。 */
        @Volatile var bgFps = 0
        /** 起始解析度除數（AOC 電視實測：÷2 的背景一幀 GPU 約 18ms，可以穩定 30fps）。 */
        private const val DEFAULT_DIV = 2
        /** 提前對焦／靜止後：每隔多久升一檔解析度。 */
        private const val RAMP_STEP_MS = 200L
        /** 提前對焦多留一點時間，讓最後一檔在停下之前就到位。 */
        private const val RAMP_LEAD_MS = 150L
        private const val BASE_BACKOFF_MS = 800L
        private const val MAX_BACKOFF_MS = 6000L
        /** 每一格背景最多推進的動畫時間（1/15 秒）。 */
        private const val MAX_STEP_MS = 66.7f
        /** 播放速度的基準：實際畫面間隔超過這個（每秒 30 格＋一點抖動的容許）就等比放慢。 */
        private const val SPEED_REF_MS = 36f
        /** 播放速度下限：再慢就像停住了。 */
        private const val SPEED_MIN = .5f
        /** 播放速度回升的時間常數（越大越慢）。 */
        private const val TAU_SPEED = 800f
        /** 按鍵後背景省力的時間。 */
        private const val YIELD_MS = 320L
        /** 操作中的背景：至少 ÷3、每秒 30 格（解析度降下來就是為了換流暢）。 */
        private const val BUSY_DIV = 3
        private const val BUSY_INTERVAL = 33.3f
        /** 讓路模式最慢也要每秒 20 格。 */
        private const val BUSY_SLOWEST = 50f
        /** 每幾格背景評估一次（30fps 約 0.27 秒）。 */
        private const val ADAPT_WINDOW = 8
        /** 背景格間隔超過排定的 1.25 倍＝跟不上（連續兩窗才降）；超過 1.8 倍直接降；在 1.1 倍內＝準時，可以試著升。 */
        private const val SLOW_RATIO = 1.25f
        /** 間隔超過更新間隔的這個倍數＝晚了一格（30 格時 46.7ms）。 */
        private const val LONG_GAP = 1.4f
        /** 一窗裡晚一格的間隔超過這個比例就算跟不上；不超過 [LONG_OK] 才可以升檔。 */
        private const val LONG_SLOW = .2f
        private const val LONG_OK = .06f
        private const val VERY_SLOW_RATIO = 1.8f
        private const val FAST_RATIO = 1.1f

        private fun rc(tau: Float, dt: Float) = 1f - exp(-dt / tau)
        private fun hueDelta(from: Float, to: Float) = ((to - from + 540f) % 360f) - 180f
        private fun towardHue(from: Float, to: Float, a: Float) = (from + hueDelta(from, to) * a + 360f) % 360f

        /** ARGB → HSL 的色相與飽和度；飽和度限制在 0.12～0.62，黃色偏移到琥珀色（深色上才不會變橄欖褐）。 */
        fun colorToHs(color: Int): FloatArray {
            val r = ((color shr 16) and 0xFF) / 255f
            val g = ((color shr 8) and 0xFF) / 255f
            val b = (color and 0xFF) / 255f
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val d = mx - mn
            val l = (mx + mn) / 2f
            val s = if (d == 0f) 0f else d / (1f - abs(2f * l - 1f))
            var h = when {
                d == 0f -> 0f
                mx == r -> ((g - b) / d) % 6f
                mx == g -> (b - r) / d + 2f
                else -> (r - g) / d + 4f
            }
            h = (h * 60f + 360f) % 360f
            if (h in 40f..78f) h = 34f + (h - 40f) * 0.25f
            return floatArrayOf(h, s.coerceIn(0.12f, 0.62f))
        }
    }
}

// ───────────── 玻璃背景的影像處理（CPU，小圖） ─────────────

/**
 * 水平盒狀模糊：src → dst，半徑 r，邊緣延伸。
 * 弱 CPU 上的寫法：除法換成「乘倒數再右移 16 位」，夾邊界只在左右兩端做（中間每個像素不呼叫 coerceIn）。
 */
private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
    val mul = (65536 + 2 * r) / (2 * r + 1) // 無條件進位：255 不會變 254
    val last = w - 1
    for (y in 0 until h) {
        val row = y * w
        var sr = 0; var sg = 0; var sb = 0
        for (k in -r..r) {
            val c = src[row + (if (k < 0) 0 else if (k > last) last else k)]
            sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
        }
        for (x in 0 until w) {
            dst[row + x] = (0xFF shl 24) or (((sr * mul) ushr 16) shl 16) or (((sg * mul) ushr 16) shl 8) or ((sb * mul) ushr 16)
            val xo = x - r
            val xi = x + r + 1
            val out = src[row + (if (xo < 0) 0 else xo)]
            val inn = src[row + (if (xi > last) last else xi)]
            sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            sb += (inn and 0xFF) - (out and 0xFF)
        }
    }
}

/**
 * 垂直盒狀模糊：src → dst（同上的寫法）。
 * [dither]：取整數前每個通道各自加 [0,1) 階的均勻噪點（floor(x+u) 的平均正好是 x），
 * 介於兩階之間的顏色依比例交錯成相鄰兩階——平均是正確的中間色，不會出現一圈一圈的色帶。
 */
private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, dither: Boolean = false) {
    val mul = (65536 + 2 * r) / (2 * r + 1) // 無條件進位：255 不會變 254
    val last = h - 1
    if (dither) { boxBlurVDither(src, dst, w, h, r, mul); return }
    for (x in 0 until w) {
        var sr = 0; var sg = 0; var sb = 0
        for (k in -r..r) {
            val c = src[(if (k < 0) 0 else if (k > last) last else k) * w + x]
            sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
        }
        var idx = x
        for (y in 0 until h) {
            dst[idx] = (0xFF shl 24) or (((sr * mul) ushr 16) shl 16) or (((sg * mul) ushr 16) shl 8) or ((sb * mul) ushr 16)
            val yo = y - r
            val yi = y + r + 1
            val out = src[(if (yo < 0) 0 else yo) * w + x]
            val inn = src[(if (yi > last) last else yi) * w + x]
            sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            sb += (inn and 0xFF) - (out and 0xFF)
            idx += w
        }
    }
}

private const val DITHER_SEED = 0x2545F491

private fun boxBlurVDither(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, mul: Int) {
    val last = h - 1
    // 每次都用同一組亂數：噪點圖樣固定，模糊圖一張張更新時不會閃（每張重新亂數＝畫面一直沸騰）
    var z = DITHER_SEED
    for (x in 0 until w) {
        var sr = 0; var sg = 0; var sb = 0
        for (k in -r..r) {
            val c = src[(if (k < 0) 0 else if (k > last) last else k) * w + x]
            sr += (c shr 16) and 0xFF; sg += (c shr 8) and 0xFF; sb += c and 0xFF
        }
        var idx = x
        for (y in 0 until h) {
            // xorshift32：兩個 32 位元亂數切成三個 16 位元噪點（R、G、B 各自獨立）
            z = z xor (z shl 13); z = z xor (z ushr 17); z = z xor (z shl 5)
            val n1 = z
            z = z xor (z shl 13); z = z xor (z ushr 17); z = z xor (z shl 5)
            val n2 = z
            val vr = ((sr * mul + (n1 and 0xFFFF)) ushr 16).coerceAtMost(255)
            val vg = ((sg * mul + (n1 ushr 16)) ushr 16).coerceAtMost(255)
            val vb = ((sb * mul + (n2 and 0xFFFF)) ushr 16).coerceAtMost(255)
            dst[idx] = (0xFF shl 24) or (vr shl 16) or (vg shl 8) or vb
            val yo = y - r
            val yi = y + r + 1
            val out = src[(if (yo < 0) 0 else yo) * w + x]
            val inn = src[(if (yi > last) last else yi) * w + x]
            sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            sb += (inn and 0xFF) - (out and 0xFF)
            idx += w
        }
    }
}

/** 把 [sw] 寬的圖每 [f]×[f] 格平均成一格，寫進 [dw]×[dh] 的 [dst]（[sw]＝[dw]×[f]）。 */
private fun shrink(src: IntArray, sw: Int, dst: IntArray, dw: Int, dh: Int, f: Int) {
    if (f <= 1) { System.arraycopy(src, 0, dst, 0, dw * dh); return }
    val n = f * f
    val half = n / 2
    for (y in 0 until dh) {
        for (x in 0 until dw) {
            var r = 0; var g = 0; var b = 0
            for (j in 0 until f) {
                var i = (y * f + j) * sw + x * f
                for (k in 0 until f) {
                    val c = src[i++]
                    r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
                }
            }
            dst[y * dw + x] = (0xFF shl 24) or (((r + half) / n) shl 16) or (((g + half) / n) shl 8) or ((b + half) / n)
        }
    }
}

/** [expose] 的整數版（清楚的那張比較大，用整數算；結果和浮點版差不到一階）。 */
private fun exposeFast(px: IntArray) {
    for (i in px.indices) {
        val c = px[i]
        var r = (c shr 16) and 0xFF; var g = (c shr 8) and 0xFF; var b = c and 0xFF
        val l = (r * 77 + g * 150 + b * 29) shr 8
        // 飽和度 ×1.35（346／256）
        r = l + ((r - l) * 346 shr 8); g = l + ((g - l) * 346 shr 8); b = l + ((b - l) * 346 shr 8)
        if (r < 0) r = 0 else if (r > 255) r = 255
        if (g < 0) g = 0 else if (g > 255) g = 255
        if (b < 0) b = 0 else if (b > 255) b = 255
        // 濾色往白色推 0.22：1 − (1 − c)·0.78（200／256）
        r = 255 - ((255 - r) * 200 shr 8); g = 255 - ((255 - g) * 200 shr 8); b = 255 - ((255 - b) * 200 shr 8)
        px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * 過曝：像相機多開半格光圈——先提高飽和度，再以「濾色」方式往白色推一點，
 * 暗部提亮多、亮部提亮少，看起來像霧面玻璃透光，而不是蓋一層白。
 */
private fun expose(px: IntArray) {
    val sat = 1.35f
    val lift = 0.22f
    for (i in px.indices) {
        val c = px[i]
        var r = ((c shr 16) and 0xFF) / 255f
        var g = ((c shr 8) and 0xFF) / 255f
        var b = (c and 0xFF) / 255f
        val l = 0.299f * r + 0.587f * g + 0.114f * b
        r = l + (r - l) * sat; g = l + (g - l) * sat; b = l + (b - l) * sat
        r = 1f - (1f - r.coerceIn(0f, 1f)) * (1f - lift)
        g = 1f - (1f - g.coerceIn(0f, 1f)) * (1f - lift)
        b = 1f - (1f - b.coerceIn(0f, 1f)) * (1f - lift)
        px[i] = (0xFF shl 24) or ((r * 255f).toInt() shl 16) or ((g * 255f).toInt() shl 8) or (b * 255f).toInt()
    }
}
