package dev.voronoi.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Full-screen layer above the launcher. At progress 0 it draws nothing; as progress goes to 1
 * everything else fades to black while the chosen cell grows (scaled about its centroid) until
 * it covers the screen in the cell's color. The icon stays where it was.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class LaunchOverlay(ctx: Context) : View(ctx) {
    private val cell = Path()
    private val shown = Path()
    private val scaler = Matrix()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE } // alpha-only icons draw in this color
    private val iconBox = RectF()
    private var icon: Bitmap? = null
    private var cx = 0f
    private var cy = 0f
    private var maxScale = 1f
    private var anim: ValueAnimator? = null

    var progress = 0f
        set(v) { field = v; invalidate() }

    val busy get() = progress > 0f

    /** [poly] and the icon box are in VoronoiView coordinates; (dx, dy) moves them into ours. */
    fun setCell(poly: FloatArray, centerX: Float, centerY: Float, dx: Float, dy: Float, color: Int, bitmap: Bitmap?, box: RectF?) {
        cell.reset()
        cell.moveTo(poly[0] + dx, poly[1] + dy)
        for (k in 2 until poly.size step 2) cell.lineTo(poly[k] + dx, poly[k + 1] + dy)
        cell.close()
        cx = centerX + dx; cy = centerY + dy
        fill.color = color
        icon = bitmap
        if (box != null) iconBox.set(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy) else icon = null
        maxScale = coverScale(poly, dx, dy)
    }

    /**
     * Smallest scale about the centroid at which the (convex) cell covers all four screen corners.
     * For each edge with outward normal n and n·x <= d inside: a corner q is covered when
     * s >= n·(q - c) / (d - n·c).
     */
    private fun coverScale(p: FloatArray, dx: Float, dy: Float): Float {
        var s = 1f
        val qx = floatArrayOf(0f, width.toFloat(), width.toFloat(), 0f)
        val qy = floatArrayOf(0f, 0f, height.toFloat(), height.toFloat())
        for (k in p.indices step 2) {
            val ax = p[k] + dx; val ay = p[k + 1] + dy
            val bx = p[(k + 2) % p.size] + dx; val by = p[(k + 3) % p.size] + dy
            var nx = by - ay; var ny = ax - bx
            if (nx * (cx - ax) + ny * (cy - ay) > 0) { nx = -nx; ny = -ny } // point outwards
            val slack = (nx * ax + ny * ay) - (nx * cx + ny * cy)
            if (slack <= 1e-3f) continue
            for (i in 0..3) s = max(s, (nx * (qx[i] - cx) + ny * (qy[i] - cy)) / slack)
        }
        return min(s * 1.02f, 1e4f)
    }

    /** Animate to [target] (1 = covered, 0 = gone), then run [done]. */
    fun animateTo(target: Float, durationMs: Long, done: () -> Unit = {}) {
        anim?.cancel()
        if (durationMs <= 0 || !ValueAnimator.areAnimatorsEnabled()) { progress = target; done(); return }
        anim = ValueAnimator.ofFloat(progress, target).apply {
            duration = (durationMs * kotlin.math.abs(target - progress)).toLong().coerceAtLeast(1)
            interpolator = LinearInterpolator() // easing is applied per property in onDraw
            addUpdateListener { progress = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) { if (!cancelled) done() }
            })
            start()
        }
    }

    fun clear() { anim?.cancel(); progress = 0f }

    override fun onDraw(c: Canvas) {
        val t = progress
        if (t <= 0f) return
        c.drawARGB((255 * min(1f, t * 1.6f)).toInt(), 0, 0, 0)          // others fade to black
        val e = t * t * (3 - 2 * t)                                       // smoothstep
        val s = maxScale.pow(e)                                           // geometric growth reads as steady zoom
        scaler.setScale(s, s, cx, cy)
        cell.transform(scaler, shown)
        c.drawPath(shown, fill)
        icon?.let { c.drawBitmap(it, null, iconBox, bmp) }
    }

    /** Swallow touches while the animation is showing. */
    override fun onTouchEvent(e: MotionEvent) = busy
}
