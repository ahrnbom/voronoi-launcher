package dev.voronoi.launcher

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.random.Random

/** One cell on the home surface. Core position (x, y) is in units of screen width. */
class Item(val widget: Boolean, val comp: String, var widgetId: Int, var x: Float, var y: Float) {
    val pkg get() = comp.substringBefore('/')
}

class Store(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("voronoi", Context.MODE_PRIVATE)

    var showLabels: Boolean
        get() = prefs.getBoolean("labels", false)
        set(v) = prefs.edit().putBoolean("labels", v).apply()
    var labelSp: Int
        get() = prefs.getInt("labelSp", 12)
        set(v) = prefs.edit().putInt("labelSp", v).apply()
    var gapPx: Int
        get() = prefs.getInt("gap", 2)
        set(v) = prefs.edit().putInt("gap", v).apply()
    var whiteIcons: Boolean
        get() = prefs.getBoolean("white", true)
        set(v) = prefs.edit().putBoolean("white", v).apply()

    /** Launch/return animation length; 0 = off. */
    var animMs: Int
        get() = prefs.getInt("anim", 300)
        set(v) = prefs.edit().putInt("anim", v).apply()
    /** Swipe down while at the top of the surface opens the notification shade. */
    var pullDown: Boolean
        get() = prefs.getBoolean("pullDown", true)
        set(v) = prefs.edit().putBoolean("pullDown", v).apply()

    fun customColor(pkg: String): Int? = if (prefs.contains("c:$pkg")) prefs.getInt("c:$pkg", 0) else null
    fun setCustomColor(pkg: String, c: Int?) {
        val e = prefs.edit(); if (c == null) e.remove("c:$pkg") else e.putInt("c:$pkg", c); e.apply()
    }

    val firstRun get() = !prefs.contains("items")

    fun items(): MutableList<Item> {
        val a = JSONArray(prefs.getString("items", "[]"))
        return MutableList(a.length()) {
            a.getJSONObject(it).run {
                Item(getBoolean("w"), getString("c"), optInt("id", -1), getDouble("x").toFloat(), getDouble("y").toFloat())
            }
        }
    }

    fun save(items: List<Item>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("w", it.widget).put("c", it.comp).put("id", it.widgetId)
                .put("x", it.x.toDouble()).put("y", it.y.toDouble()))
        }
        prefs.edit().putString("items", a.toString()).apply()
    }

    // ---- layout files ----------------------------------------------------------------------

    private val boolKeys = listOf("labels", "white", "pullDown")
    private val intKeys = listOf("labelSp", "gap", "anim")

    /** Cells, custom colors and settings as human-readable JSON. */
    fun exportJson(): String {
        val colors = JSONObject()
        prefs.all.forEach { (k, v) -> if (k.startsWith("c:") && v is Int) colors.put(k.drop(2), hex(v)) }
        val settings = JSONObject()
        boolKeys.forEach { if (prefs.contains(it)) settings.put(it, prefs.getBoolean(it, false)) }
        intKeys.forEach { if (prefs.contains(it)) settings.put(it, prefs.getInt(it, 0)) }
        return JSONObject()
            .put("format", FORMAT).put("version", 1)
            .put("items", JSONArray(prefs.getString("items", "[]")))
            .put("colors", colors).put("settings", settings)
            .toString(2)
    }

    /** Replaces the layout. Throws on anything that isn't a valid layout file; then nothing changes. */
    fun importJson(json: String) {
        val o = JSONObject(json)
        require(o.optString("format") == FORMAT) { "not a layout file" }
        val items = o.getJSONArray("items")
        for (i in 0 until items.length()) items.getJSONObject(i).run { getBoolean("w"); getString("c"); getDouble("x"); getDouble("y") }
        val colors = o.optJSONObject("colors") ?: JSONObject()
        val parsed = colors.keys().asSequence().associateWith { Color.parseColor(colors.getString(it)) }
        val settings = o.optJSONObject("settings") ?: JSONObject()

        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("c:") }.forEach { e.remove(it) }
        parsed.forEach { (pkg, c) -> e.putInt("c:$pkg", c) }
        boolKeys.forEach { if (settings.has(it)) e.putBoolean(it, settings.getBoolean(it)) }
        intKeys.forEach { if (settings.has(it)) e.putInt(it, settings.getInt(it)) }
        e.putString("items", items.toString())
        e.putLong(IMPORTED, System.currentTimeMillis()) // MainActivity listens for this key
        e.apply()
    }

    companion object {
        const val FORMAT = "voronoi-launcher-layout"
        const val IMPORTED = "imported"
        fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)
    }
}

class AppEntry(val comp: String, val label: String, val white: Bitmap, val original: Bitmap, val autoColor: Int?) {
    val pkg get() = comp.substringBefore('/')
}

/** Installed apps, with icons pre-processed once (on a background thread). */
object Apps {
    @Volatile var list = emptyList<AppEntry>(); private set
    @Volatile private var byComp = emptyMap<String, AppEntry>()
    @Volatile private var byPkg = emptyMap<String, AppEntry>()

    fun get(comp: String) = byComp[comp]
    fun forPkg(pkg: String) = byPkg[pkg]

    /** Priority: custom color → color derived from the icon → stable random (not too bright). */
    fun color(store: Store, pkg: String): Int = store.customColor(pkg) ?: byPkg[pkg]?.autoColor ?: randomColor(pkg)

    private fun randomColor(pkg: String): Int {
        val r = Random(pkg.hashCode())
        return Color.HSVToColor(floatArrayOf(r.nextFloat() * 360, 0.45f + r.nextFloat() * 0.3f, 0.35f + r.nextFloat() * 0.25f))
    }

    fun load(ctx: Context) {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val size = (ctx.resources.displayMetrics.density * 64).toInt()
        val l = la.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != ctx.packageName }
            .map { info ->
                val d = info.getIcon(0)
                val orig = render(d, size)
                AppEntry(info.componentName.flattenToString(), info.label.toString(), whiteIcon(d, size), orig, primaryColor(orig))
            }
            .sortedBy { it.label.lowercase() }
        byComp = l.associateBy { it.comp }
        byPkg = l.associateBy { it.pkg }
        list = l
    }

    /** Draws a drawable into a square bitmap; scale > 1 zooms in (adaptive layers have a 1/6 bleed). */
    private fun render(d: Drawable, size: Int, scale: Float = 1f): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val o = ((scale - 1f) * size / 2).toInt()
        d.setBounds(-o, -o, size + o, size + o)
        d.draw(Canvas(b))
        return b
    }

    private fun tint(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) })
        return out
    }

    private fun lum(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).toInt()

    /**
     * White-on-transparent glyph:
     * 1. themed (monochrome) layer if the app ships one,
     * 2. else the adaptive foreground (or legacy icon) as a silhouette if it's mostly transparent,
     * 3. else pixels that differ in brightness from the dominant background brightness.
     */
    private fun whiteIcon(d: Drawable, size: Int): Bitmap {
        val ad = d as? AdaptiveIconDrawable
        ad?.monochrome?.let { return tint(render(it, size, 1.5f)) }
        val src = ad?.foreground?.let { render(it, size, 1.5f) } ?: render(d, size)
        val px = IntArray(size * size).also { src.getPixels(it, 0, size, 0, 0, size, size) }
        val opaque = px.count { Color.alpha(it) > 128 }
        if (opaque < px.size * 0.6f) return tint(src)

        val hist = IntArray(256); px.forEach { if (Color.alpha(it) > 128) hist[lum(it)]++ }
        var acc = 0; var bg = 0
        while (bg < 255 && acc + hist[bg] < opaque / 2) { acc += hist[bg]; bg++ } // median brightness
        var covered = 0
        for (i in px.indices) {
            val t = ((abs(lum(px[i]) - bg) - 30) / 40f).coerceIn(0f, 1f)
            val a = (Color.alpha(px[i]) * t).toInt()
            if (a > 128) covered++
            px[i] = Color.argb(a, 255, 255, 255)
        }
        if (covered < px.size * 0.02f) return tint(src) // flat icon: fall back to silhouette
        src.setPixels(px, 0, size, 0, 0, size, size)
        return src
    }

    /** Dominant saturated hue of the full icon, or null for greyscale icons. */
    private fun primaryColor(b: Bitmap): Int? {
        val small = Bitmap.createScaledBitmap(b, 32, 32, true)
        val px = IntArray(32 * 32).also { small.getPixels(it, 0, 32, 0, 0, 32, 32) }
        val w = FloatArray(12); val r = FloatArray(12); val g = FloatArray(12); val bl = FloatArray(12)
        val hsv = FloatArray(3); var n = 0
        for (c in px) {
            if (Color.alpha(c) < 128) continue
            n++
            Color.colorToHSV(c, hsv)
            val k = hsv[1] * hsv[2]
            if (k < 0.15f) continue
            val i = (hsv[0] / 30).toInt() % 12
            w[i] += k; r[i] += Color.red(c) * k; g[i] += Color.green(c) * k; bl[i] += Color.blue(c) * k
        }
        val i = w.indices.maxBy { w[it] }
        if (n == 0 || w[i] < n * 0.08f) return null
        return Color.rgb((r[i] / w[i]).toInt(), (g[i] / w[i]).toInt(), (bl[i] / w[i]).toInt())
    }
}
