package dev.voronoi.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread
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
    // strong
    "E53935", "D81B60", "F50057", "C2185B", "8E24AA", "5E35B1",
    "3949AB", "1E88E5", "039BE5", "00ACC1", "00897B", "43A047",
    "7CB342", "C0CA33", "FDD835", "FFB300", "FB8C00", "F4511E",
    // warm, like the defaults
    "FF7043", "FFA65F", "FFC857", "FDB45A", "E56B6F", "FF6F69",
    // deep and muted
    "C0505A", "9B1B30", "7B2D4B", "3A1838", "1D2E7A", "14967F",
    "1E7A2A", "6D4C41", "6E6262", "455A64", "263238", "1B1B2F",
).map { Color.parseColor("#$it") }

private val HEX = Regex("#?[0-9a-fA-F]{6}")

/** Pick a custom cell color for a package (swatch or any hex), or go back to automatic. */
fun colorDialog(ctx: Context, store: Store, pkg: String, done: () -> Unit) =
    colorPicker(ctx, "Cell color", Apps.ownColor(store, pkg), "Automatic") { c -> store.setCustomColor(pkg, c); done() }

/** Swatches plus any hex color; [noneLabel] picks null (automatic, no theme, …). */
fun colorPicker(ctx: Context, title: String, current: Int, noneLabel: String, onPick: (Int?) -> Unit) {
    val dp = ctx.resources.displayMetrics.density
    val m = (4 * dp).toInt()
    lateinit var dialog: AlertDialog
    fun pick(c: Int) { dialog.dismiss(); onPick(c) }

    val grid = GridLayout(ctx).apply { columnCount = 6 }
    for (c in PALETTE) grid.addView(View(ctx).apply {
        background = Squircle(c)
        setOnClickListener { pick(c) }
    }, GridLayout.LayoutParams().apply { width = (40 * dp).toInt(); height = width; setMargins(m, m, m, m) })

    val preview = View(ctx).apply { background = Squircle(current) }
    val use = Button(ctx).apply { text = "Use" }
    val field = EditText(ctx).apply {
        setText(Store.hex(current))
        hint = "#RRGGBB"
        isSingleLine = true
        typeface = Typeface.MONOSPACE
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        imeOptions = EditorInfo.IME_ACTION_DONE
        doAfterTextChanged { t ->
            val ok = HEX.matches(t.trim())
            use.isEnabled = ok
            if (ok) preview.background = Squircle(Color.parseColor("#" + t.trim().removePrefix("#")))
        }
    }
    fun useField() { val t = field.text.trim(); if (HEX.matches(t)) pick(Color.parseColor("#" + t.removePrefix("#"))) }
    use.setOnClickListener { useField() }
    field.setOnEditorActionListener { _, _, _ -> useField(); true }

    val hexRow = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(m, 3 * m, m, 0)
        addView(preview, (32 * dp).toInt(), (32 * dp).toInt())
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = 3 * m })
        addView(use)
    }
    val column = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(4 * m, 4 * m, 4 * m, 0)
        addView(grid, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(hexRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    dialog = AlertDialog.Builder(ctx).setTitle(title).setView(ScrollView(ctx).apply { addView(column) })
        .setNeutralButton(noneLabel) { _, _ -> onPick(null) }
        .setNegativeButton("Cancel", null)
        .show()
}

/**
 * Shows an app icon: alpha-only (white) icons get a white tint, since an alpha-only bitmap is
 * drawn in the paint's color, which is black by default.
 */
fun ImageView.setIcon(b: Bitmap?) {
    setImageBitmap(b)
    imageTintList = if (b?.config == Bitmap.Config.ALPHA_8) ColorStateList.valueOf(Color.WHITE) else null
}

/** Minimal stand-in for androidx's doAfterTextChanged. */
fun EditText.doAfterTextChanged(f: (CharSequence) -> Unit) = addTextChangedListener(object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun afterTextChanged(s: Editable?) { f(s ?: "") }
})

/**
 * Per-app icon style: every style rendered on the cell color, plus a line explaining what the
 * icon contains and why "Automatic" picks what it does (selectable, so it can be copied).
 */
fun iconDialog(activity: Activity, store: Store, pkg: String, icon: () -> Drawable?, done: () -> Unit) {
    thread {
        val d = icon() ?: return@thread
        val size = Apps.iconSize(activity)
        val previews = IconStyle.entries.map { it to Apps.styled(d, size, it) }
        val info = Apps.describe(d, size)
        activity.runOnUiThread { if (!activity.isDestroyed) showIconDialog(activity, store, pkg, previews, info, done) }
    }
}

private fun showIconDialog(ctx: Activity, store: Store, pkg: String, previews: List<Pair<IconStyle, Bitmap?>>,
                           info: String, done: () -> Unit) {
    val dp = ctx.resources.displayMetrics.density
    val px = { v: Float -> (v * dp).toInt() }
    val color = Apps.color(store, pkg)
    val current = store.iconStyle(pkg)
    lateinit var dialog: AlertDialog

    val grid = GridLayout(ctx).apply { columnCount = 3 }
    for ((style, bmp) in previews) {
        val tile = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(4f), px(6f), px(4f), px(6f))
            val image = ImageView(ctx).apply {
                val p = px(12f); setPadding(p, p, p, p)
                background = if (style == current) Squircle(color, Color.WHITE, 2.5f * dp) else Squircle(color)
                if (bmp != null) setIcon(bmp)
            }
            addView(image, px(64f), px(64f))
            addView(TextView(ctx).apply {
                text = if (bmp != null) style.label else "${style.label}\n(not available)"
                textSize = 12f; gravity = Gravity.CENTER
                setPadding(0, px(4f), 0, 0)
                if (bmp == null) alpha = 0.5f
            }, px(92f), WRAP_CONTENT)
            if (bmp != null) setOnClickListener { store.setIconStyle(pkg, style); dialog.dismiss(); done() }
        }
        grid.addView(tile)
    }
    val column = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16f), px(12f), px(16f), 0)
        addView(grid, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(TextView(ctx).apply {
            text = info; textSize = 12f; alpha = 0.7f
            setTextIsSelectable(true)
            setPadding(0, px(12f), 0, px(4f))
        })
    }
    dialog = AlertDialog.Builder(ctx).setTitle("Icon style").setView(ScrollView(ctx).apply { addView(column) })
        .setNegativeButton("Cancel", null)
        .show()
}
