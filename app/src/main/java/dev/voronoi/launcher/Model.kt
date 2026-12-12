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

    fun iconStyle(pkg: String): IconStyle =
        prefs.getString("i:$pkg", null)?.let { n -> IconStyle.entries.firstOrNull { it.name == n } } ?: IconStyle.AUTO
    fun setIconStyle(pkg: String, s: IconStyle) {
        val e = prefs.edit(); if (s == IconStyle.AUTO) e.remove("i:$pkg") else e.putString("i:$pkg", s.name); e.apply()
    }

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
        val icons = JSONObject()
        prefs.all.forEach { (k, v) -> if (k.startsWith("i:") && v is String) icons.put(k.drop(2), v) }
        val settings = JSONObject()
        boolKeys.forEach { if (prefs.contains(it)) settings.put(it, prefs.getBoolean(it, false)) }
        intKeys.forEach { if (prefs.contains(it)) settings.put(it, prefs.getInt(it, 0)) }
        return JSONObject()
            .put("format", FORMAT).put("version", 1)
            .put("items", JSONArray(prefs.getString("items", "[]")))
            .put("colors", colors).put("icons", icons).put("settings", settings)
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
        prefs.all.keys.filter { it.startsWith("c:") || it.startsWith("i:") }.forEach { e.remove(it) }
        parsed.forEach { (pkg, c) -> e.putInt("c:$pkg", c) }
        o.optJSONObject("icons")?.let { ic ->
            ic.keys().forEach { pkg -> ic.optString(pkg).takeIf { n -> IconStyle.entries.any { it.name == n } }?.let { e.putString("i:$pkg", it) } }
        }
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

/** How an app's icon becomes a white glyph; chosen per app from the long-press menu. */
enum class IconStyle(val label: String) {
    AUTO("Automatic"),
    THEMED("Themed icon"),
    PEEL("Logo on a plate"),
    PEEL_FULL("Logo on the background"),
    SILHOUETTE("Silhouette"),
    CUTOUT("Cut-out details"),
    BRIGHTNESS("Light/dark split"),
    ORIGINAL("Original colors"),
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

    fun iconSize(ctx: Context) = (ctx.resources.displayMetrics.density * 64).toInt()

    fun load(ctx: Context, store: Store) {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val size = iconSize(ctx)
        val l = la.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != ctx.packageName }
            .map { info ->
                val d = info.getIcon(0)
                val orig = render(d, size)
                val pkg = info.componentName.packageName
                val white = styled(d, size, store.iconStyle(pkg)) ?: auto(d, size).first
                AppEntry(info.componentName.flattenToString(), info.label.toString(), white, orig, primaryColor(orig))
            }
            .sortedBy { it.label.lowercase() }
        byComp = l.associateBy { it.comp }
        byPkg = l.associateBy { it.pkg }
        list = l
    }

    /** The launcher icon of [comp] (or of its package's first activity). */
    fun icon(ctx: Context, comp: String): Drawable? {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val acts = la.getActivityList(comp.substringBefore('/'), Process.myUserHandle())
        return (acts.firstOrNull { it.componentName.flattenToString() == comp } ?: acts.firstOrNull())?.getIcon(0)
    }

    /** One style's white icon, or null when that style doesn't apply to this icon. */
    fun styled(d: Drawable, size: Int, style: IconStyle): Bitmap? = when (style) {
        IconStyle.AUTO -> auto(d, size).first
        IconStyle.THEMED -> (d as? AdaptiveIconDrawable)?.monochrome?.let { tint(render(it, size, 1.5f)) }
        IconStyle.PEEL -> IconMath.peel(pixels(layer(d, size)), size).alpha?.let { white(it, size) }
        IconStyle.PEEL_FULL -> IconMath.peel(pixels(full(d, size)), size).alpha?.let { white(it, size) }
        IconStyle.SILHOUETTE -> tint(layer(d, size))
        IconStyle.CUTOUT -> IconMath.cutout(pixels(layer(d, size)))?.let { white(it, size) }
        IconStyle.BRIGHTNESS -> IconMath.brightness(pixels(full(d, size)))?.let { white(it, size) }
        IconStyle.ORIGINAL -> render(d, size)
    }

    /**
     * Automatic choice, with a short explanation of why (shown in the icon style picker):
     * 1. themed (monochrome) layer, unless it's just a solid shape;
     * 2. peel plates in the foreground (adaptive) or the whole icon (legacy);
     * 3. silhouette of a mostly transparent foreground, unless it's just a solid shape
     *    (a box-like silhouette with details inside gets those details cut out);
     * 4. peel the full icon, background layer included;
     * 5. split by brightness.
     */
    fun auto(d: Drawable, size: Int): Pair<Bitmap, String> {
        val ad = d as? AdaptiveIconDrawable
        val notes = mutableListOf<String>()
        ad?.monochrome?.let { m ->
            val b = tint(render(m, size, 1.5f))
            if (!IconMath.isBlob(IconMath.silhouette(pixels(b)), size)) return b to "themed icon"
            notes += "themed layer is a solid shape"
        }
        val layerPx = pixels(layer(d, size))
        val fg = if (ad != null) "foreground" else "icon"
        val peeled = IconMath.peel(layerPx, size)
        peeled.alpha?.let { return white(it, size) to "logo on a plate: ${peeled.note}" }
        notes += "$fg: ${peeled.note}"
        val sil = IconMath.silhouette(layerPx)
        if (IconMath.opaqueFraction(layerPx) < 0.6f && !IconMath.isBlob(sil, size)) {
            // A blank box (like a card) usually has its meaning drawn inside it: cut that out.
            if (IconMath.isBoxy(sil, size)) IconMath.cutout(layerPx)?.let { return white(it, size) to "box-like shape with details cut out" }
            return white(sil, size) to "silhouette"
        }
        notes += "$fg silhouette is a solid shape"
        val fullPx = if (ad != null) pixels(full(d, size)) else layerPx
        if (ad != null) {
            val p = IconMath.peel(fullPx, size)
            p.alpha?.let { return white(it, size) to "logo on the background: ${p.note}" }
            notes += "with background: ${p.note}"
        }
        IconMath.brightness(fullPx)?.let { return white(it, size) to "light/dark split (" + notes.joinToString("; ") + ")" }
        return white(sil, size) to "silhouette, nothing else worked (" + notes.joinToString("; ") + ")"
    }

    /** What the picker shows under the previews, to help tell why an icon comes out wrong. */
    fun describe(d: Drawable, size: Int): String {
        val ad = d as? AdaptiveIconDrawable
        val kind = if (ad != null) "Adaptive icon" else "Legacy icon (${d.javaClass.simpleName})"
        val themed = if (ad?.monochrome != null) "has a themed layer" else "no themed layer"
        val opaque = IconMath.pct((IconMath.opaqueFraction(pixels(layer(d, size))) * 100).toInt(), 100)
        val what = if (ad != null) "foreground" else "icon"
        return "$kind, $themed, $what $opaque opaque.\nAutomatic: ${auto(d, size).second}"
    }

    /** Draws a drawable into a square bitmap; scale > 1 zooms in (adaptive layers have a 1/6 bleed). */
    private fun render(d: Drawable, size: Int, scale: Float = 1f, into: Bitmap? = null): Bitmap {
        val b = into ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val o = ((scale - 1f) * size / 2).toInt()
        d.setBounds(-o, -o, size + o, size + o)
        d.draw(Canvas(b))
        return b
    }

    /** The adaptive foreground (zoomed to the visible area), or the whole legacy icon. */
    private fun layer(d: Drawable, size: Int): Bitmap =
        (d as? AdaptiveIconDrawable)?.foreground?.let { render(it, size, 1.5f) } ?: render(d, size)

    /** Background + foreground without the mask (adaptive), or the whole legacy icon. */
    private fun full(d: Drawable, size: Int): Bitmap {
        val ad = d as? AdaptiveIconDrawable ?: return render(d, size)
        val b = ad.background?.let { render(it, size, 1.5f) } ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        ad.foreground?.let { render(it, size, 1.5f, b) }
        return b
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun white(alpha: FloatArray, size: Int): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        b.setPixels(IntArray(alpha.size) { Color.argb(alpha[it].toInt().coerceIn(0, 255), 255, 255, 255) }, 0, size, 0, 0, size, size)
        return b
    }

    private fun tint(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) })
        return out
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
