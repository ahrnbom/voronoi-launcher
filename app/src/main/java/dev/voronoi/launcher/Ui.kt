package dev.voronoi.launcher

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.GridLayout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** Superellipse-cornered shape (|x|⁴+|y|⁴ = 1 corners). [corner] = radius / shorter side. */
class Squircle(
    private val fill: Int = 0,
    private val stroke: Int = 0,
    private val strokeWidth: Float = 0f,
    private val corner: Float = 0.5f,
) : Drawable() {
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(b: Rect) {
        path.reset()
        val i = strokeWidth / 2
        val l = b.left + i; val t = b.top + i; val r = b.right - i; val bt = b.bottom - i
        val rad = min(r - l, bt - t) * corner
        val cs = arrayOf(PointF(r - rad, t + rad), PointF(r - rad, bt - rad), PointF(l + rad, bt - rad), PointF(l + rad, t + rad))
        for (q in 0..3) for (k in 0..12) {
            val a = (q - 1 + k / 12f) * PI.toFloat() / 2
            val x = cs[q].x + rad * sign(cos(a)) * sqrt(abs(cos(a)))
            val y = cs[q].y + rad * sign(sin(a)) * sqrt(abs(sin(a)))
            if (q == 0 && k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun draw(c: Canvas) {
        if (fill != 0) { paint.style = Paint.Style.FILL; paint.color = fill; c.drawPath(path, paint) }
        if (strokeWidth > 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = strokeWidth; paint.color = stroke; c.drawPath(path, paint) }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private val PALETTE = listOf(
    "FFA65F", "FF8A65", "FFC857", "FDB45A", "E56B6F", "FF6F69",
    "C0505A", "9B1B30", "B04A5A", "7B2D4B", "5B2245", "3A1838",
    "2B1B35", "1B1B2F", "1D2E7A", "2A4D9B", "3D7EA6", "14967F",
    "1E7A2A", "5C8D3A", "6E6262", "424242", "8D6E63", "6A4C93",
).map { Color.parseColor("#$it") }

/** Pick a custom cell color for a package, or go back to automatic. */
fun colorDialog(ctx: Context, store: Store, pkg: String, done: () -> Unit) {
    val dp = ctx.resources.displayMetrics.density
    val m = (4 * dp).toInt()
    lateinit var dialog: AlertDialog
    val grid = GridLayout(ctx).apply { columnCount = 6 }
    for (c in PALETTE) grid.addView(View(ctx).apply {
        background = Squircle(c)
        setOnClickListener { store.setCustomColor(pkg, c); dialog.dismiss(); done() }
    }, GridLayout.LayoutParams().apply { width = (40 * dp).toInt(); height = width; setMargins(m, m, m, m) })
    val frame = FrameLayout(ctx).apply {
        setPadding(0, 4 * m, 0, 0)
        addView(grid, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
    }
    dialog = AlertDialog.Builder(ctx).setTitle("Cell color").setView(frame)
        .setNeutralButton("Automatic") { _, _ -> store.setCustomColor(pkg, null); done() }
        .setNegativeButton("Cancel", null)
        .show()
}
