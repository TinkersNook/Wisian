package tinkersnook.wisian

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Marching squares over an elevation grid. */
object Contours {
    /** Receives one line segment: contour level in metres, then (row, column) of both ends in grid units. */
    fun interface Sink {
        fun segment(level: Int, i1: Float, j1: Float, i2: Float, j2: Float)
    }

    /**
     * Emits contour segments for the cells in rows [i0, i1) and columns [j0, j1), stepping [stride] samples per
     * cell, at every multiple of [interval] metres. Cells with missing corners are skipped.
     */
    fun run(g: HgtGrid, i0: Int, i1: Int, j0: Int, j1: Int, stride: Int, interval: Int, out: Sink) {
        val n = g.n
        val h = g.h
        var i = max(0, i0)
        while (i + stride <= min(i1 + stride, n - 1)) {
            var j = max(0, j0)
            while (j + stride <= min(j1 + stride, n - 1)) {
                cell(h, n, i, j, stride, interval, out)
                j += stride
            }
            i += stride
        }
    }

    private fun t(level: Float, from: Float, to: Float) = (level - from) / (to - from)

    private fun cell(h: FloatArray, n: Int, i: Int, j: Int, s: Int, interval: Int, out: Sink) {
        val a = h[i * n + j]
        val b = h[i * n + j + s]
        val c = h[(i + s) * n + j + s]
        val d = h[(i + s) * n + j]
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) return
        val lo = min(min(a, b), min(c, d))
        val hi = max(max(a, b), max(c, d))
        var lv = (floor(lo / interval).toInt() + 1) * interval
        val last = floor(hi / interval).toInt() * interval
        if (lv > last) return
        val centre = (a + b + c + d) / 4
        val fi = i.toFloat()
        val fj = j.toFloat()
        val fs = s.toFloat()
        while (lv <= last) {
            val l = lv.toFloat()
            val idx = (if (a >= l) 1 else 0) or (if (b >= l) 2 else 0) or (if (c >= l) 4 else 0) or (if (d >= l) 8 else 0)
            // Edge crossings: top (a-b), right (b-c), bottom (d-c), left (a-d).
            val tj = fj + fs * t(l, a, b)
            val ri = fi + fs * t(l, b, c)
            val bj = fj + fs * t(l, d, c)
            val li = fi + fs * t(l, a, d)
            when (idx) {
                1, 14 -> out.segment(lv, li, fj, fi, tj)                   // left-top
                2, 13 -> out.segment(lv, fi, tj, ri, fj + fs)              // top-right
                3, 12 -> out.segment(lv, li, fj, ri, fj + fs)              // left-right
                4, 11 -> out.segment(lv, ri, fj + fs, fi + fs, bj)         // right-bottom
                6, 9 -> out.segment(lv, fi, tj, fi + fs, bj)               // top-bottom
                7, 8 -> out.segment(lv, li, fj, fi + fs, bj)               // left-bottom
                5 -> if (centre >= l) {
                    out.segment(lv, fi, tj, ri, fj + fs); out.segment(lv, li, fj, fi + fs, bj)
                } else {
                    out.segment(lv, li, fj, fi, tj); out.segment(lv, ri, fj + fs, fi + fs, bj)
                }
                10 -> if (centre >= l) {
                    out.segment(lv, li, fj, fi, tj); out.segment(lv, ri, fj + fs, fi + fs, bj)
                } else {
                    out.segment(lv, fi, tj, ri, fj + fs); out.segment(lv, li, fj, fi + fs, bj)
                }
            }
            lv += interval
        }
    }

    /** Cells per screen-pixel stride: sample every few pixels so dense zoomed-out views stay cheap. */
    fun strideFor(pixelsPerSample: Double, minPixels: Double = 5.0): Int =
        max(1, ceil(minPixels / pixelsPerSample).toInt())
}
