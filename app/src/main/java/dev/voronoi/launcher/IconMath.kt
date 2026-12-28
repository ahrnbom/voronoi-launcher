package dev.voronoi.launcher

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pixel math for white icons. Works on square ARGB pixel arrays and returns alpha masks
 * (0..255 per pixel); only android.graphics.Color is used, so it's easy to test off-device.
 */
object IconMath {

    class Peeled(val alpha: FloatArray?, val note: String)

    /**
     * Peel "plates": while the region's outline is a big square/circle/squircle of one color,
     * keep only what differs from that color inside it (up to three nested plates).
     */
    fun peel(px: IntArray, size: Int): Peeled {
        val n = size * size
        var region = BooleanArray(n) { Color.alpha(px[it]) > 128 }
        var out: FloatArray? = null
        var plates = 0
        var why = ""
        val rim = max(4, size / 20) // anti-aliasing, shadows and darker borders live in this band
        for (step in 0 until 3) {
            val depth = edgeDepth(region, size, rim + 1)
            // A plate is big and fills its bounding box (a circle fills 78.5 %).
            var x0 = size; var y0 = size; var x1 = -1; var y1 = -1; var count = 0
            for (i in 0 until n) if (region[i]) {
                val x = i % size; val y = i / size; count++
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (count == 0 || bw < 0.7f * size || bh < 0.7f * size || count < 0.72f * bw * bh) {
                why = "not plate-shaped (${pct(bw, size)}×${pct(bh, size)} of the icon, fills ${pct(count, max(1, bw * bh))})"
                break
            }

            // Plate color: per-channel median of a ring just inside the rim band.
            val ring = (0 until n).filter { region[it] && depth[it] in (rim - 2)..rim }
            if (ring.size < 8) { why = "plate rim too thin"; break }
            val plate = medianColor(ring.map { px[it] })
            val ringDist = FloatArray(ring.size) { dist(px[ring[it]], plate) }
            val uniform = ringDist.count { it < 40f }
            if (uniform < 0.6f * ring.size) { why = "outline isn't one color (${pct(uniform, ring.size)} matches)"; break }
            // Threshold from the ring pixels that match (so a shadow can't push it up).
            val matching = ringDist.filter { it < 40f }.sorted()
            val thr = max(45f, matching[(matching.size * 9) / 10] * 1.5f)

            // Inside the plate (minus its rim), keep what differs from the plate color.
            val inner = BooleanArray(n) { region[it] && depth[it] >= rim }
            val dists = FloatArray(n) { if (inner[it]) dist(px[it], plate) else 0f }
            val kept = BooleanArray(n) { inner[it] && dists[it] > thr }
            val keptCount = kept.count { it }
            if (keptCount < 0.015f * n) { why = "nothing stands out on the plate (${Store.hex(plate)})"; break }
            // A plate is largely its own color (>= 31 % in tests); an outline drawn around a logo
            // isn't (about 11 %), and peeling it would turn the logo inside out.
            val innerCount = inner.count { it }
            if (innerCount - keptCount < 0.2f * innerCount) {
                if (plates == 0) why = "outline is part of the logo, not a plate"
                break
            }
            out = FloatArray(n) {
                if (inner[it]) ((dists[it] - thr * 0.6f) / (thr * 0.8f)).coerceIn(0f, 1f) * Color.alpha(px[it]) else 0f
            }
            plates++
            region = fillHoles(kept, size) // the logo may sit on a further plate
        }
        return Peeled(out, if (plates > 0) "$plates plate(s) peeled" else why)
    }

    /** Pixels that differ from the median brightness; null for flat icons. */
    fun brightness(px: IntArray): FloatArray? {
        val opaque = px.count { Color.alpha(it) > 128 }
        if (opaque == 0) return null
        val hist = IntArray(256); px.forEach { if (Color.alpha(it) > 128) hist[lum(it)]++ }
        var acc = 0; var bg = 0
        while (bg < 255 && acc + hist[bg] < opaque / 2) { acc += hist[bg]; bg++ }
        val out = FloatArray(px.size) {
            ((abs(lum(px[it]) - bg) - 30) / 40f).coerceIn(0f, 1f) * Color.alpha(px[it])
        }
        return if (out.count { it > 128 } < px.size * 0.02f) null else out
    }

    /**
     * The shape in white with whatever differs from its main color cut out as holes, e.g. the
     * barcode on a card. Null when nothing inside stands out.
     */
    fun cutout(px: IntArray): FloatArray? {
        val shape = px.indices.filter { Color.alpha(px[it]) > 128 }
        if (shape.size < 0.01f * px.size) return null
        val main = medianColor(shape.map { px[it] })
        var cut = 0
        val out = FloatArray(px.size) {
            val a = Color.alpha(px[it])
            val keep = 1f - ((dist(px[it], main) - 30f) / 40f).coerceIn(0f, 1f)
            if (a > 128 && keep < 0.5f) cut++
            a * keep
        }
        return if (cut < 0.02f * shape.size) null else out
    }

    /**
     * Strongly contrasting details inside a shape, without the shape itself: the eyes and mouth of
     * 🙂, not its face. Gentle shading (gradients, highlights) doesn't count. With [outline], a clean
     * outline of the shape is added, about 1/20 of the icon thick.
     */
    fun details(px: IntArray, size: Int, outline: Boolean): FloatArray? {
        val n = px.size
        val region = BooleanArray(n) { Color.alpha(px[it]) > 128 }
        if (region.count { it } < 0.01f * n) return null
        val rim = max(3, size / 24)        // anti-aliased (often darker) edge of the shape
        val line = max(2, size / 20)       // outline thickness
        val depth = edgeDepth(region, size, max(rim, line) + 1)
        val inside = (0 until n).filter { region[it] && depth[it] > rim }
        if (inside.isEmpty()) return null
        val hist = IntArray(256); inside.forEach { hist[lum(px[it])]++ }
        var acc = 0; var m = 0
        while (m < 255 && acc + hist[m] <= inside.size / 2) { acc += hist[m]; m++ }   // median brightness
        val out = FloatArray(n) {
            if (!region[it] || depth[it] <= rim) 0f
            else ((abs(lum(px[it]) - m) - 70) / 40f).coerceIn(0f, 1f) * Color.alpha(px[it])
        }
        if (out.count { it > 128 } < 0.005f * n) return null
        if (outline) for (i in 0 until n) if (region[i] && depth[i] <= line) out[i] = max(out[i], Color.alpha(px[i]).toFloat())
        return out
    }

    /** True if a mask is a filled box-like shape (rectangle, rounded rectangle): a blank card. */
    fun isBoxy(alpha: FloatArray, size: Int): Boolean {
        var x0 = size; var y0 = size; var x1 = -1; var y1 = -1; var count = 0
        for (i in alpha.indices) if (alpha[i] > 128) {
            val x = i % size; val y = i / size; count++
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        return count > 0 && count >= 0.85f * (x1 - x0 + 1) * (y1 - y0 + 1)
    }

    /** Alpha mask of the pixels' shape. */
    fun silhouette(px: IntArray) = FloatArray(px.size) { Color.alpha(px[it]).toFloat() }

    /** True if a mask is just a big solid shape (square, squircle, circle): useless as a glyph. */
    fun isBlob(alpha: FloatArray, size: Int): Boolean {
        var x0 = size; var y0 = size; var x1 = -1; var y1 = -1; var count = 0
        for (i in alpha.indices) if (alpha[i] > 128) {
            val x = i % size; val y = i / size; count++
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (count == 0) return true
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        return bw >= 0.7f * size && bh >= 0.7f * size && count >= 0.75f * bw * bh
    }

    fun opaqueFraction(px: IntArray) = px.count { Color.alpha(it) > 128 } / px.size.toFloat()

    fun pct(a: Int, b: Int) = "${(100f * a / b).toInt()}%"

    private fun lum(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).toInt()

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
        return Color.rgb(median { Color.red(it) }, median { Color.green(it) }, median { Color.blue(it) })
    }

    /** 4-neighbour distance from outside [r] (the image edge counts as outside), capped at [cap]. */
    private fun edgeDepth(r: BooleanArray, s: Int, cap: Int): IntArray {
        val d = IntArray(s * s) { cap }
        val q = IntArray(s * s); var head = 0; var tail = 0
        for (i in r.indices) if (!r[i]) { d[i] = 0; q[tail++] = i }
        for (i in r.indices) {
            val x = i % s; val y = i / s
            if (r[i] && (x == 0 || y == 0 || x == s - 1 || y == s - 1)) { d[i] = 1; q[tail++] = i }
        }
        while (head < tail) {
            val i = q[head++]; val x = i % s; val y = i / s; val nd = d[i] + 1
            if (nd >= cap) continue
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
}
