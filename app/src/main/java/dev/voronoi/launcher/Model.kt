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
import kotlin.math.max
import kotlin.math.sqrt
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

    /** White rim on cells of apps with notifications (needs notification access). */
    var notifRims: Boolean
        get() = prefs.getBoolean("notifs", false)
        set(v) = prefs.edit().putBoolean("notifs", v).apply()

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

    private val boolKeys = listOf("labels", "white", "pullDown", "notifs")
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
     * 1. the themed (monochrome) layer if the app ships one;
     * 2. otherwise peel "plates": while the icon's outline is a big square/circle/squircle of one
     *    color, keep only what differs from that color inside it (up to three nested plates);
     * 3. nothing peeled and mostly transparent: the shape itself is the glyph (silhouette);
     * 4. nothing peeled and opaque (photos, gradients): split by brightness.
     */
    private fun whiteIcon(d: Drawable, size: Int): Bitmap {
        val ad = d as? AdaptiveIconDrawable
        ad?.monochrome?.let { return tint(render(it, size, 1.5f)) }
        val src = ad?.foreground?.let { render(it, size, 1.5f) } ?: render(d, size)
        val n = size * size
        val px = IntArray(n).also { src.getPixels(it, 0, size, 0, 0, size, size) }

        var region = BooleanArray(n) { Color.alpha(px[it]) > 128 }
        var out: FloatArray? = null
        for (step in 0 until 3) {
            val depth = edgeDepth(region, size)
            // A plate is big and fills its bounding box (a circle fills 78.5 %).
            var x0 = size; var y0 = size; var x1 = -1; var y1 = -1; var count = 0
            for (i in 0 until n) if (region[i]) {
                val x = i % size; val y = i / size; count++
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (bw < 0.75f * size || bh < 0.75f * size || count < 0.75f * bw * bh) break

            // Plate color: per-channel median of a ring just inside the anti-aliased rim.
            val ring = (0 until n).filter { region[it] && depth[it] in 2..3 }
            if (ring.size < 8) break
            val plate = medianColor(ring.map { px[it] })
            val ringDist = FloatArray(ring.size) { dist(px[ring[it]], plate) }
            if (ringDist.count { it < 40f } < 0.7f * ring.size) break // outline isn't one color: it's the glyph
            ringDist.sort()
            val thr = max(45f, ringDist[(ringDist.size * 9) / 10] * 1.5f)

            // Inside the plate (minus its rim), keep what differs from the plate color.
            val inner = BooleanArray(n) { region[it] && depth[it] >= 4 }
            val dists = FloatArray(n) { if (inner[it]) dist(px[it], plate) else 0f }
            val kept = BooleanArray(n) { inner[it] && dists[it] > thr }
            if (kept.count { it } < 0.015f * n) break // peeling would erase everything
            out = FloatArray(n) {
                if (inner[it]) ((dists[it] - thr * 0.6f) / (thr * 0.8f)).coerceIn(0f, 1f) * Color.alpha(px[it]) else 0f
            }
            region = fillHoles(kept, size) // the logo may sit on a further plate
        }

        val result = out
        if (result == null) {
            val opaque = px.count { Color.alpha(it) > 128 }
            return if (opaque < n * 0.6f) tint(src) else byBrightness(px, src)
        }
        for (i in 0 until n) px[i] = Color.argb(result[i].toInt(), 255, 255, 255)
        src.setPixels(px, 0, size, 0, 0, size, size)
        return src
    }

    /** Fallback for opaque, plate-less icons: pixels that differ from the median brightness. */
    private fun byBrightness(px: IntArray, src: Bitmap): Bitmap {
        val size = src.width
        val opaque = px.count { Color.alpha(it) > 128 }
        val hist = IntArray(256); px.forEach { if (Color.alpha(it) > 128) hist[lum(it)]++ }
        var acc = 0; var bg = 0
        while (bg < 255 && acc + hist[bg] < opaque / 2) { acc += hist[bg]; bg++ } // median brightness
        var covered = 0
        val out = IntArray(px.size)
        for (i in px.indices) {
            val t = ((abs(lum(px[i]) - bg) - 30) / 40f).coerceIn(0f, 1f)
            val a = (Color.alpha(px[i]) * t).toInt()
            if (a > 128) covered++
            out[i] = Color.argb(a, 255, 255, 255)
        }
        if (covered < px.size * 0.02f) return tint(src) // flat icon: fall back to silhouette
        src.setPixels(out, 0, size, 0, 0, size, size)
        return src
    }

    /** Perceptually weighted RGB distance, roughly 0..255. */
    private fun dist(c: Int, p: Int): Float {
        val dr = Color.red(c) - Color.red(p); val dg = Color.green(c) - Color.green(p); val db = Color.blue(c) - Color.blue(p)
        return sqrt((2f * dr * dr + 4f * dg * dg + 3f * db * db) / 9f)
    }

    private fun medianColor(cs: List<Int>): Int {
        fun median(ch: (Int) -> Int): Int {
            val h = IntArray(256); cs.forEach { h[ch(it)]++ }
            var acc = 0; var v = 0
            while (v < 255 && acc + h[v] <= cs.size / 2) { acc += h[v]; v++ }
            return v
        }
        return Color.rgb(median(Color::red), median(Color::green), median(Color::blue))
    }

    /** 4-neighbour distance from outside [r] (the image edge counts as outside), capped at 6. */
    private fun edgeDepth(r: BooleanArray, s: Int): IntArray {
        val d = IntArray(s * s) { 6 }
        val q = IntArray(s * s); var head = 0; var tail = 0
        for (i in r.indices) if (!r[i]) { d[i] = 0; q[tail++] = i }
        for (i in r.indices) {
            val x = i % s; val y = i / s
            if (r[i] && (x == 0 || y == 0 || x == s - 1 || y == s - 1)) { d[i] = 1; q[tail++] = i }
        }
        while (head < tail) {
            val i = q[head++]; val x = i % s; val y = i / s; val nd = d[i] + 1
            if (nd >= 6) continue
            if (x > 0 && d[i - 1] > nd) { d[i - 1] = nd; q[tail++] = i - 1 }
            if (x < s - 1 && d[i + 1] > nd) { d[i + 1] = nd; q[tail++] = i + 1 }
            if (y > 0 && d[i - s] > nd) { d[i - s] = nd; q[tail++] = i - s }
            if (y < s - 1 && d[i + s] > nd) { d[i + s] = nd; q[tail++] = i + s }
        }
        return d
    }

    /** [m] plus every pixel that can't reach the image edge without crossing [m]. */
    private fun fillHoles(m: BooleanArray, s: Int): BooleanArray {
        val outside = BooleanArray(s * s)
        val q = IntArray(s * s); var head = 0; var tail = 0
        for (i in m.indices) {
            val x = i % s; val y = i / s
            if (!m[i] && (x == 0 || y == 0 || x == s - 1 || y == s - 1)) { outside[i] = true; q[tail++] = i }
        }
        while (head < tail) {
            val i = q[head++]; val x = i % s; val y = i / s
            if (x > 0 && !m[i - 1] && !outside[i - 1]) { outside[i - 1] = true; q[tail++] = i - 1 }
            if (x < s - 1 && !m[i + 1] && !outside[i + 1]) { outside[i + 1] = true; q[tail++] = i + 1 }
            if (y > 0 && !m[i - s] && !outside[i - s]) { outside[i - s] = true; q[tail++] = i - s }
            if (y < s - 1 && !m[i + s] && !outside[i + s]) { outside[i + s] = true; q[tail++] = i + s }
        }
        return BooleanArray(s * s) { !outside[it] }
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
