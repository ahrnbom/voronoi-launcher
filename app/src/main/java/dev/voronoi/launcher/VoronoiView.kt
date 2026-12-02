package dev.voronoi.launcher

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import android.util.SizeF
import android.view.DragEvent
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.ScrollView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

const val DRAG_LABEL = "voronoi-app"
private val ASPECTS = floatArrayOf(0.4f, 0.6f, 0.8f, 1f, 1.3f, 1.7f, 2.2f, 3f)

/**
 * The home surface. Geometry is only recomputed in [refresh] (items moved/added/removed,
 * settings changed); plain redraws and scrolling reuse the cached paths.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class VoronoiView(ctx: Context, private val host: Host) : ViewGroup(ctx) {

    interface Host {
        val items: List<Item>
        fun color(pkg: String): Int
        fun onTap(item: Item, bounds: Rect)
        fun onLongPress(item: Item)
        fun onMoved()
        fun onDrop(comp: String, x: Float, y: Float)
    }

    var editMode = false
        set(v) { field = v; dragIdx = -1; invalidate() }
    var minH = 0
    var scroller: ScrollView? = null
    var gap = 2f
    var labels = false
    var labelPx = 30f
    var whiteIcons = true

    private val dp = resources.displayMetrics.density
    private var polys = emptyList<FloatArray>()
    private var paths = emptyList<Path>()
    private var centers = emptyList<PointF>()
    private var inner = emptyList<RectF?>()    // icon square for apps, widget rect (null = too small)
    private var colors = IntArray(0)
    private val reported = HashMap<Int, Size>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; setShadowLayer(3 * dp, 0f, 0f, 0x66000000)
    }
    private val tmp = RectF()

    init { setWillNotDraw(false) }

    fun widgetView(id: Int) = (0 until childCount).map { getChildAt(it) }.firstOrNull { it.tag == id } as? AppWidgetHostView

    private fun desiredHeight(w: Int) =
        max(minH.toFloat(), ((host.items.maxOfOrNull { it.y } ?: 0f) + 0.22f) * w).toInt()

    fun refresh() { compute(); requestLayout(); invalidate() }

    private fun compute() {
        val w = width; if (w == 0) return
        val items = host.items
        polys = Geo.cells(FloatArray(items.size) { items[it].x * w }, FloatArray(items.size) { items[it].y * w },
            w.toFloat(), desiredHeight(w).toFloat(), gap)
        paths = polys.map { p ->
            Path().apply {
                if (p.size >= 6) { moveTo(p[0], p[1]); for (k in 2 until p.size step 2) lineTo(p[k], p[k + 1]); close() }
            }
        }
        centers = polys.map { Geo.centroid(it) }
        inner = items.indices.map { innerRect(it) }
        colors = IntArray(items.size) { host.color(items[it].pkg) }
        items.forEachIndexed { k, it ->
            if (it.widget) widgetView(it.widgetId)?.visibility = if (inner[k] != null) VISIBLE else GONE
        }
    }

    private fun innerRect(k: Int): RectF? {
        val p = polys[k]; val c = centers[k]
        if (p.size < 6) return null
        val item = host.items[k]
        if (!item.widget) return Geo.innerRect(p, c.x, c.y, 1f)
        val info = widgetView(item.widgetId)?.appWidgetInfo ?: return null
        fun need(min: Int, resize: Int, flag: Int) =
            max(40 * dp, (if ((info.resizeMode and flag) != 0 && resize in 1..min) resize else min).toFloat())
        val mw = need(info.minWidth, info.minResizeWidth, AppWidgetProviderInfo.RESIZE_HORIZONTAL)
        val mh = need(info.minHeight, info.minResizeHeight, AppWidgetProviderInfo.RESIZE_VERTICAL)
        return ASPECTS.map { Geo.innerRect(p, c.x, c.y, it) }
            .filter { it.width() >= mw && it.height() >= mh }
            .maxByOrNull { it.width() * it.height() }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = compute()

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        setMeasuredDimension(w, desiredHeight(w))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        host.items.forEachIndexed { k, item ->
            if (!item.widget) return@forEachIndexed
            val v = widgetView(item.widgetId) ?: return@forEachIndexed
            val rc = inner.getOrNull(k) ?: return@forEachIndexed
            val w = rc.width().toInt(); val h = rc.height().toInt()
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(rc.left.toInt(), rc.top.toInt(), rc.left.toInt() + w, rc.top.toInt() + h)
            val size = Size(w, h)
            if (dragIdx < 0 && reported[item.widgetId] != size) { // tell the widget its size (not while dragging)
                reported[item.widgetId] = size
                post { v.updateAppWidgetSize(Bundle(), listOf(SizeF(w / dp, h / dp))) }
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val items = host.items
        for (k in items.indices) {
            if (k >= polys.size || polys[k].size < 6) continue
            fill.color = colors[k]; c.drawPath(paths[k], fill)
            if (k == dragIdx) { fill.color = 0x33FFFFFF; c.drawPath(paths[k], fill) }
            val item = items[k]
            val e = Apps.get(item.comp) ?: Apps.forPkg(item.pkg) ?: continue
            val r = inner[k]
            if (!item.widget && r != null) drawIcon(c, e, centers[k], r.width(), if (labels) e.label else null)
            if (item.widget && r == null) {
                val side = Geo.innerRect(polys[k], centers[k].x, centers[k].y, 1f).width()
                drawIcon(c, e, centers[k], side, "too small for widget")
            }
        }
    }

    private fun drawIcon(c: Canvas, e: AppEntry, ctr: PointF, side: Float, label: String?) {
        text.textSize = labelPx
        val ts = if (label != null) labelPx * 1.4f else 0f
        val s = min(56 * dp, (side - ts) * 0.7f).coerceAtLeast(0f)
        val top = ctr.y - (s + ts) / 2
        tmp.set(ctr.x - s / 2, top, ctr.x + s / 2, top + s)
        c.drawBitmap(if (whiteIcons) e.white else e.original, null, tmp, bmp)
        if (label != null) c.drawText(TextUtils.ellipsize(label, text, side, TextUtils.TruncateAt.END).toString(),
            ctr.x, top + s + labelPx * 1.1f, text)
    }

    /** Core dots in edit mode are drawn above the widgets. */
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (!editMode) return
        for (it in host.items) {
            dot.color = Color.BLACK; c.drawCircle(it.x * width, it.y * width, 6 * dp, dot)
            dot.color = Color.WHITE; c.drawCircle(it.x * width, it.y * width, 4 * dp, dot)
        }
    }

    // ---- touch -------------------------------------------------------------------------------

    /** The cell under a point is simply the nearest core (that's what a Voronoi diagram is). */
    private fun cellAt(x: Float, y: Float) =
        host.items.indices.minByOrNull { hypot(host.items[it].x * width - x, host.items[it].y * width - y) }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            cellAt(e.x, e.y)?.let { k -> host.onTap(host.items[k], Rect().also { inner.getOrNull(k)?.roundOut(it) }) }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            cellAt(e.x, e.y)?.let { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); host.onLongPress(host.items[it]) }
        }
    })

    /** Swipes that start on a widget belong to the widget (so its lists etc. can scroll). */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!editMode && e.actionMasked == MotionEvent.ACTION_DOWN && (0 until childCount).map { getChildAt(it) }.any {
                it.visibility == VISIBLE && e.x >= it.left && e.x < it.right && e.y >= it.top && e.y < it.bottom })
            parent.requestDisallowInterceptTouchEvent(true)
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = editMode

    private var dragIdx = -1
    private var downIdx = -1
    private var offX = 0f; private var offY = 0f
    private var lastX = 0f; private var lastY = 0f

    /** Edit mode: a quick swipe scrolls, press-and-hold (150 ms) grabs the nearest core. */
    private val grab = Runnable {
        val item = host.items.getOrNull(downIdx) ?: return@Runnable
        dragIdx = downIdx
        offX = item.x * width - lastX; offY = item.y * width - lastY
        parent.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        postOnAnimation(autoScroll)
        invalidate()
    }

    private val autoScroll = object : Runnable {
        override fun run() {
            val sv = scroller ?: return
            if (dragIdx < 0) return
            val vy = lastY - sv.scrollY; val zone = 72 * dp; val step = (10 * dp).toInt()
            val dy = when { vy < zone -> -step; vy > sv.height - sv.paddingTop - zone -> step; else -> 0 }
            if (dy != 0) {
                val before = sv.scrollY; sv.scrollBy(0, dy)
                if (sv.scrollY != before) { lastY += sv.scrollY - before; moveDragged() }
            }
            postOnAnimation(this)
        }
    }

    private fun moveDragged() {
        val it = host.items.getOrNull(dragIdx) ?: return
        it.x = ((lastX + offX) / width).coerceIn(0.005f, 0.995f)
        it.y = ((lastY + offY) / width).coerceIn(0.005f, 20f)
        refresh()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editMode) return gestures.onTouchEvent(e)
        lastX = e.x; lastY = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downIdx = cellAt(e.x, e.y) ?: -1; postDelayed(grab, 150) }
            MotionEvent.ACTION_MOVE -> if (dragIdx >= 0) moveDragged()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(grab)
                if (dragIdx >= 0) { dragIdx = -1; refresh(); host.onMoved() }
            }
        }
        return true
    }

    /** Apps dragged in from the app grid. */
    override fun onDragEvent(e: DragEvent): Boolean {
        when (e.action) {
            DragEvent.ACTION_DRAG_STARTED -> return e.clipDescription?.label?.toString() == DRAG_LABEL
            DragEvent.ACTION_DRAG_LOCATION -> scroller?.let { sv ->
                val vy = e.y - sv.scrollY; val zone = 72 * dp
                if (vy < zone) sv.scrollBy(0, -(16 * dp).toInt())
                else if (vy > sv.height - sv.paddingTop - zone) sv.scrollBy(0, (16 * dp).toInt())
            }
            DragEvent.ACTION_DROP -> host.onDrop(e.clipData.getItemAt(0).text.toString(), e.x, e.y)
        }
        return true
    }
}
