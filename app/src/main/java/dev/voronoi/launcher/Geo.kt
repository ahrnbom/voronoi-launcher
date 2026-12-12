package dev.voronoi.launcher

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Tiny geometry kit. Each Voronoi cell is the bounding rect clipped by the bisector
 * half-plane of every other site: O(n²) clips, trivially fast for a home screen.
 * Polygons are FloatArrays [x0,y0, x1,y1, ...], always convex.
 */
object Geo {

    /** Cells clipped to [0,w]x[0,h]. Neighbouring cells are separated by exactly [gap] px. */
    fun cells(xs: FloatArray, ys: FloatArray, w: Float, h: Float, gap: Float): List<FloatArray> =
        xs.indices.map { i ->
            var poly = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
            for (j in xs.indices) {
                if (j == i || poly.size < 6) continue
                val dx = xs[j] - xs[i]; val dy = ys[j] - ys[i]; val len = hypot(dx, dy)
                if (len < 0.01f) { if (j < i) poly = FloatArray(0); continue } // duplicate core: first wins
                val nx = dx / len; val ny = dy / len
                // keep points closer to site i, shifted back by half the gap
                poly = clip(poly, nx, ny, ((xs[i] + xs[j]) * nx + (ys[i] + ys[j]) * ny) / 2 - gap / 2)
            }
            poly
        }

    /** Sutherland–Hodgman against one half-plane: keep points where x*nx + y*ny <= c. */
    private fun clip(p: FloatArray, nx: Float, ny: Float, c: Float): FloatArray {
        val out = FloatArray(p.size * 2 + 4); var o = 0
        for (k in p.indices step 2) {
            val ax = p[k]; val ay = p[k + 1]
            val bx = p[(k + 2) % p.size]; val by = p[(k + 3) % p.size]
            val da = ax * nx + ay * ny - c; val db = bx * nx + by * ny - c
            if (da <= 0) { out[o++] = ax; out[o++] = ay }
            if ((da <= 0) != (db <= 0)) {
                val t = da / (da - db)
                out[o++] = ax + (bx - ax) * t; out[o++] = ay + (by - ay) * t
            }
        }
        return out.copyOf(o)
    }

    /** The convex polygon shrunk inwards by [r] (each edge moved in by r); may come back empty. */
    fun inset(p: FloatArray, r: Float): FloatArray {
        if (p.size < 6) return p
        val c = centroid(p)
        var out = p
        for (k in p.indices step 2) {
            val ax = p[k]; val ay = p[k + 1]; val bx = p[(k + 2) % p.size]; val by = p[(k + 3) % p.size]
            val len = hypot(by - ay, bx - ax); if (len < 0.01f) continue
            var nx = (by - ay) / len; var ny = (ax - bx) / len
            if (nx * (c.x - ax) + ny * (c.y - ay) > 0) { nx = -nx; ny = -ny } // point outwards
            out = clip(out, nx, ny, nx * ax + ny * ay - r)
            if (out.size < 6) return FloatArray(0)
        }
        return out
    }

    /** Area centroid — where icons and widgets are placed ("actual center" of the cell). */
    fun centroid(p: FloatArray): PointF {
        var a = 0f; var cx = 0f; var cy = 0f
        for (k in p.indices step 2) {
            val x0 = p[k]; val y0 = p[k + 1]; val x1 = p[(k + 2) % p.size]; val y1 = p[(k + 3) % p.size]
            val cr = x0 * y1 - x1 * y0
            a += cr; cx += (x0 + x1) * cr; cy += (y0 + y1) * cr
        }
        if (abs(a) < 1e-3f) return PointF(p.getOrElse(0) { 0f }, p.getOrElse(1) { 0f })
        return PointF(cx / (3 * a), cy / (3 * a))
    }

    /** Point in convex polygon (our polygons keep the bounding rect's winding). */
    fun inside(p: FloatArray, x: Float, y: Float): Boolean {
        for (k in p.indices step 2) {
            val ax = p[k]; val ay = p[k + 1]; val bx = p[(k + 2) % p.size]; val by = p[(k + 3) % p.size]
            if ((bx - ax) * (y - ay) - (by - ay) * (x - ax) < -0.01f) return false
        }
        return true
    }

    /** Largest rect of the given aspect (w/h) centred on (cx,cy) that fits in the polygon. */
    fun innerRect(p: FloatArray, cx: Float, cy: Float, aspect: Float): RectF {
        val a = sqrt(aspect); var lo = 0f; var hi = 4000f
        repeat(20) {
            val s = (lo + hi) / 2; val hw = s * a; val hh = s / a
            if (inside(p, cx - hw, cy - hh) && inside(p, cx + hw, cy - hh) &&
                inside(p, cx + hw, cy + hh) && inside(p, cx - hw, cy + hh)) lo = s else hi = s
        }
        return RectF(cx - lo * a, cy - lo / a, cx + lo * a, cy + lo / a)
    }
}
