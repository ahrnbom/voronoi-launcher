package dev.voronoi.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.SizeF
import android.util.SparseLongArray
import android.view.DragEvent
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.AdapterViewAnimator
import android.widget.ScrollView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

const val DRAG_LABEL = "voronoi-app"
private val ASPECTS = floatArrayOf(0.4f, 0.6f, 0.8f, 1f, 1.3f, 1.7f, 2.2f, 3f)

/**
 * The home surface. Geometry, icon boxes and captions are only recomputed in [refresh]
 * (items moved/added/removed, settings changed); layout and drawing allocate nothing.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class VoronoiView(ctx: Context, private val host: Host) : ViewGroup(ctx) {

    interface Host {
        val items: List<Item>
        fun color(pkg: String): Int
        fun onTap(index: Int)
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
    /** True while the current gesture started on a widget. */
    var touchOnWidget = false; private set
    /** Packages with active notifications; their cells get a white rim. */
    var notified: Set<String> = emptySet()
        set(v) { if (v != field) { field = v; invalidate() } }

    private val dp = resources.displayMetrics.density
    private var polys = emptyList<FloatArray>()
    private var paths = emptyList<Path>()
    private var centers = emptyList<PointF>()
    private var inner = emptyList<RectF?>()        // widget rect (null = too small), icon square for apps
    private var icons = arrayOfNulls<RectF>(0)     // where the icon is drawn, null = no icon
    private var captions = arrayOfNulls<String>(0)
    private var captionY = FloatArray(0)
    private var colors = IntArray(0)
    private var entries = arrayOfNulls<AppEntry>(0)          // icon + label per cell, looked up in compute()
    private var folderPkgs = arrayOfNulls<Set<String>>(0)    // packages inside each folder (for rims)
    private var dropTarget = -1                               // folder an app is being dragged onto
    private var rims = emptyList<Path>()           // white inner rim (notifications, new-widget pulse)
    private val reported = SparseLongArray()       // widget id -> last size sent (w << 32 | h)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE } // alpha-only icons draw in this color
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; setShadowLayer(3 * dp, 0f, 0f, 0x66000000)
    }

    init { setWillNotDraw(false) }

    fun widgetView(id: Int): AppWidgetHostView? {
        for (i in 0 until childCount) if (getChildAt(i).tag == id) return getChildAt(i) as? AppWidgetHostView
        return null
    }

    // Geometry of one cell, for the launch animation.
    fun polygon(k: Int) = polys.getOrNull(k)
    fun center(k: Int) = centers.getOrNull(k)
    fun iconBox(k: Int) = icons.getOrNull(k)
    fun cellColor(k: Int) = colors.getOrElse(k) { Color.BLACK }
    fun iconBitmap(k: Int): Bitmap? = entries.getOrNull(k)?.let { if (whiteIcons) it.white else it.original }

    private fun entry(item: Item) = if (item.folder) Apps.folderEntry(item) else Apps.get(item.comp) ?: Apps.forPkg(item.pkg)

    private fun desiredHeight(w: Int) =
        max(minH.toFloat(), ((host.items.maxOfOrNull { it.y } ?: 0f) + 0.22f) * w).toInt()

    fun refresh() { compute(); requestLayout(); invalidate() }

    private fun compute() {
        val w = width; if (w == 0) return
        val items = host.items; val n = items.size
        polys = Geo.cells(FloatArray(n) { items[it].x * w }, FloatArray(n) { items[it].y * w },
            w.toFloat(), desiredHeight(w).toFloat(), gap)
        paths = polys.map { polyPath(it) }
        centers = polys.map { Geo.centroid(it) }
        rims = polys.map { p ->
            Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addPath(polyPath(p)); addPath(polyPath(Geo.inset(p, 3 * dp)))
            }
        }
        inner = items.indices.map { innerRect(it) }
        colors = IntArray(n) { host.color(items[it].pkg) }
        entries = Array(n) { entry(items[it]) }
        folderPkgs = Array(n) { k -> if (items[k].folder) items[k].apps.map { it.substringBefore('/') }.toSet() else null }
        icons = arrayOfNulls<RectF>(n); captions = arrayOfNulls<String>(n); captionY = FloatArray(n)
        text.textSize = labelPx
        for (k in 0 until n) layoutIcon(k)
        items.forEachIndexed { k, it ->
            if (it.widget) widgetView(it.widgetId)?.visibility = if (inner[k] != null) VISIBLE else GONE
        }
    }

    private fun polyPath(p: FloatArray) = Path().apply {
        if (p.size >= 6) { moveTo(p[0], p[1]); for (k in 2 until p.size step 2) lineTo(p[k], p[k + 1]); close() }
    }

    /** Icon square (+ optional caption) centred on the cell's centroid. */
    private fun layoutIcon(k: Int) {
        val item = host.items[k]; val p = polys[k]; val ctr = centers[k]
        if (p.size < 6) return
        val e = entries[k]
        val (side, label) = when {
            !item.widget -> (inner[k]?.width() ?: return) to (if (labels) e?.label else null)
            inner[k] == null -> Geo.innerRect(p, ctr.x, ctr.y, 1f).width() to "too small for widget"
            else -> return
        }
        val ts = if (label != null) labelPx * 1.4f else 0f
        val s = min(56 * dp, (side - ts) * 0.7f).coerceAtLeast(0f)
        val top = ctr.y - (s + ts) / 2
        icons[k] = RectF(ctr.x - s / 2, top, ctr.x + s / 2, top + s)
        if (label != null) {
            captions[k] = TextUtils.ellipsize(label, text, side, TextUtils.TruncateAt.END).toString()
            captionY[k] = top + s + labelPx * 1.1f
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
        val items = host.items
        for (k in items.indices) {
            val item = items[k]
            if (!item.widget) continue
            val v = widgetView(item.widgetId) ?: continue
            val rc = inner.getOrNull(k) ?: continue
            val w = rc.width().toInt(); val h = rc.height().toInt()
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(rc.left.toInt(), rc.top.toInt(), rc.left.toInt() + w, rc.top.toInt() + h)
            if (dragIdx < 0) reportSize(v, item.widgetId, w, h) // not while dragging
        }
    }

    /** Tells a widget its size, only when it actually changed (the only allocation, and rare). */
    private fun reportSize(v: AppWidgetHostView, id: Int, w: Int, h: Int) {
        val packed = (w.toLong() shl 32) or h.toLong()
        if (reported.get(id, -1L) == packed) return
        reported.put(id, packed)
        post { v.updateAppWidgetSize(Bundle(), listOf(SizeF(w / dp, h / dp))) }
    }

    override fun onDraw(c: Canvas) {
        val items = host.items
        for (k in items.indices) {
            if (k >= polys.size || polys[k].size < 6) continue
            fill.color = colors[k]; c.drawPath(paths[k], fill)
            if (k == dragIdx) { fill.color = 0x33FFFFFF; c.drawPath(paths[k], fill) }
            val inside = folderPkgs[k]
            val lit = if (inside == null) items[k].pkg in notified else inside.any { it in notified }
            if (lit) { rimPaint.alpha = 255; c.drawPath(rims[k], rimPaint) }
            val box = icons[k] ?: continue
            val e = entries[k] ?: continue
            c.drawBitmap(if (whiteIcons) e.white else e.original, null, box, bmp)
            captions[k]?.let { c.drawText(it, box.centerX(), captionY[k], text) }
        }
    }

    /** Core markers in edit mode, drawn above the widgets: black ring, white disc, cell-colored center. */
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val items = host.items
        val hk = flashItem?.let { items.indexOf(it) } ?: -1
        if (dropTarget in rims.indices) {
            fill.color = 0x40FFFFFF; c.drawPath(paths[dropTarget], fill)
            rimPaint.alpha = 255; c.drawPath(rims[dropTarget], rimPaint)
        }
        if (hk >= 0 && hk < rims.size) {
            val a = sin(flash * 3 * PI.toFloat()).let { it * it }   // three pulses
            fill.color = Color.argb((70 * a).toInt(), 255, 255, 255); c.drawPath(paths[hk], fill)
            rimPaint.alpha = (255 * a).toInt(); c.drawPath(rims[hk], rimPaint)
        }
        if (!editMode) return
        for (k in items.indices) {
            val x = items[k].x * width; val y = items[k].y * width
            val s = if (k == dragIdx) 1.35f else 1f
            dot.color = Color.BLACK; c.drawCircle(x, y, 12 * dp * s, dot)
            dot.color = Color.WHITE; c.drawCircle(x, y, 9.5f * dp * s, dot)
            dot.color = colors.getOrElse(k) { Color.BLACK }; c.drawCircle(x, y, 5 * dp * s, dot)
        }
    }

    private var flashItem: Item? = null
    private var flash = 0f

    private fun setDropTarget(k: Int) { if (k != dropTarget) { dropTarget = k; invalidate() } }

    /** Pulses a cell (e.g. a newly added widget) so it's easy to spot. */
    fun highlight(item: Item) {
        flashItem = item
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2400
            addUpdateListener { flash = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { flashItem = null; invalidate() }
            })
            start()
        }
    }

    // ---- touch -------------------------------------------------------------------------------

    /** The cell under a point is simply the nearest core (that's what a Voronoi diagram is). */
    fun cellAt(x: Float, y: Float) =
        host.items.indices.minByOrNull { hypot(host.items[it].x * width - x, host.items[it].y * width - y) }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            cellAt(e.x, e.y)?.let { host.onTap(it) }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            cellAt(e.x, e.y)?.let { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); host.onLongPress(host.items[it]) }
        }
    })

    private var downWidget: View? = null
    private var downX = 0f
    private var downY = 0f

    /**
     * A swipe that starts on a widget goes to the widget at first. Once it's clearly vertical, we
     * check whether anything in the widget under the finger can scroll that way (or flips, like a
     * stack). If not, the widget would ignore it, so the home surface scrolls instead.
     */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downWidget = null
                for (i in 0 until childCount) {
                    val v = getChildAt(i)
                    if (v.visibility == VISIBLE && e.x >= v.left && e.x < v.right && e.y >= v.top && e.y < v.bottom) downWidget = v
                }
                touchOnWidget = downWidget != null
                downX = e.x; downY = e.y
                if (!editMode && touchOnWidget) parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val w = downWidget
                val dy = e.y - downY
                if (w != null && !editMode && abs(dy) > touchSlop && abs(dy) > abs(e.x - downX)) {
                    downWidget = null // decide once per gesture
                    // Finger moving up scrolls content down (direction 1), and vice versa.
                    if (!scrollsVertically(w, downX - w.left, downY - w.top, if (dy < 0) 1 else -1))
                        parent.requestDisallowInterceptTouchEvent(false) // the ScrollView takes over on the next move
                }
            }
        }
        return super.dispatchTouchEvent(e)
    }

    /** Whether [v] or a descendant under (x, y) can scroll vertically in [dir] (or is a stack/flipper). */
    private fun scrollsVertically(v: View, x: Float, y: Float, dir: Int): Boolean {
        if (v.canScrollVertically(dir) || v is AdapterViewAnimator) return true
        if (v !is ViewGroup) return false
        for (i in v.childCount - 1 downTo 0) {
            val ch = v.getChildAt(i)
            if (ch.visibility != VISIBLE) continue
            val cx = x + v.scrollX - ch.left; val cy = y + v.scrollY - ch.top
            if (cx >= 0 && cy >= 0 && cx < ch.width && cy < ch.height && scrollsVertically(ch, cx, cy, dir)) return true
        }
        return false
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

    private var relayoutPending = false
    private val relayout = Runnable { relayoutPending = false; refresh() }

    /** Touch events can come 2-4x per frame; the cells are recomputed at most once per frame. */
    private fun moveDragged() {
        val it = host.items.getOrNull(dragIdx) ?: return
        it.x = ((lastX + offX) / width).coerceIn(0.005f, 0.995f)
        it.y = ((lastY + offY) / width).coerceIn(0.005f, 20f)
        if (!relayoutPending) { relayoutPending = true; postOnAnimation(relayout) }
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
                setDropTarget(cellAt(e.x, e.y)?.takeIf { host.items[it].folder } ?: -1)
                val vy = e.y - sv.scrollY; val zone = 72 * dp
                if (vy < zone) sv.scrollBy(0, -(16 * dp).toInt())
                else if (vy > sv.height - sv.paddingTop - zone) sv.scrollBy(0, (16 * dp).toInt())
            }
            DragEvent.ACTION_DROP -> { setDropTarget(-1); host.onDrop(e.clipData.getItemAt(0).text.toString(), e.x, e.y) }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> setDropTarget(-1)
        }
        return true
    }
}
