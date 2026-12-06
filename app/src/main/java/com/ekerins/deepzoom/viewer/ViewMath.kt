package com.ekerins.deepzoom.viewer

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** u = a*x + b*y + c, v = d*x + e*y + f */
data class Affine(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun mapX(x: Float, y: Float) = a * x + b * y + c
    fun mapY(x: Float, y: Float) = d * x + e * y + f

    fun inverse(): Affine {
        val det = a * e - b * d
        val ia = e / det
        val ib = -b / det
        val id = -d / det
        val ie = a / det
        return Affine(ia, ib, -(ia * c + ib * f), id, ie, -(id * c + ie * f))
    }

    companion object {
        /**
         * Maps image pixels to display pixels for an EXIF orientation (1-8), so the
         * picture appears the right way up. w, h are the stored image size.
         */
        fun forOrientation(orientation: Int, w: Int, h: Int): Affine {
            val W = w.toFloat()
            val H = h.toFloat()
            return when (orientation) {
                2 -> Affine(-1f, 0f, W, 0f, 1f, 0f)   // mirrored left-right
                3 -> Affine(-1f, 0f, W, 0f, -1f, H)   // rotated 180
                4 -> Affine(1f, 0f, 0f, 0f, -1f, H)   // mirrored top-bottom
                5 -> Affine(0f, 1f, 0f, 1f, 0f, 0f)   // transposed
                6 -> Affine(0f, -1f, H, 1f, 0f, 0f)   // rotated 90 clockwise
                7 -> Affine(0f, -1f, H, -1f, 0f, W)   // transversed
                8 -> Affine(0f, 1f, 0f, -1f, 0f, W)   // rotated 90 anticlockwise
                else -> Affine(1f, 0f, 0f, 0f, 1f, 0f)
            }
        }

        fun swapsAxes(orientation: Int) = orientation in 5..8
    }
}

/** screen = display * scale + (tx, ty) */
data class ViewTransform(val scale: Float, val tx: Float, val ty: Float) {
    fun toDisplayX(sx: Float) = (sx - tx) / scale
    fun toDisplayY(sy: Float) = (sy - ty) / scale
}

data class TileRef(val level: Int, val tx: Int, val ty: Int)

object ViewMath {
    /** Whole image centred in the view. */
    fun fit(dispW: Int, dispH: Int, viewW: Float, viewH: Float): ViewTransform {
        val s = min(viewW / dispW, viewH / dispH)
        return ViewTransform(s, (viewW - dispW * s) / 2f, (viewH - dispH * s) / 2f)
    }

    fun minScale(dispW: Int, dispH: Int, viewW: Float, viewH: Float): Float =
        min(1f, fit(dispW, dispH, viewW, viewH).scale) * 0.75f

    fun maxScale(dispW: Int, dispH: Int, viewW: Float, viewH: Float): Float =
        max(8f, fit(dispW, dispH, viewW, viewH).scale * 2f)

    /** Zoom by factor keeping the display point under (fx, fy) fixed, then clamp. */
    fun zoomAround(
        t: ViewTransform, fx: Float, fy: Float, factor: Float,
        dispW: Int, dispH: Int, viewW: Float, viewH: Float,
    ): ViewTransform {
        val s = (t.scale * factor).coerceIn(minScale(dispW, dispH, viewW, viewH), maxScale(dispW, dispH, viewW, viewH))
        val ux = t.toDisplayX(fx)
        val uy = t.toDisplayY(fy)
        return clamp(ViewTransform(s, fx - ux * s, fy - uy * s), dispW, dispH, viewW, viewH)
    }

    /** Keep the image filling the view, or centred along an axis where it's smaller than the view. */
    fun clamp(t: ViewTransform, dispW: Int, dispH: Int, viewW: Float, viewH: Float): ViewTransform {
        val w = dispW * t.scale
        val h = dispH * t.scale
        val tx = if (w <= viewW) (viewW - w) / 2f else t.tx.coerceIn(viewW - w, 0f)
        val ty = if (h <= viewH) (viewH - h) / 2f else t.ty.coerceIn(viewH - h, 0f)
        return ViewTransform(t.scale, tx, ty)
    }

    /**
     * Pyramid level to draw at a given scale (screen px per image px): the
     * coarsest level whose pixels are still at least as fine as the screen's.
     */
    fun chooseLevel(scale: Float, levels: Int): Int {
        if (scale >= 1f) return 0
        val l = floor(ln(1.0 / scale) / ln(2.0) + 1e-6).toInt()
        return l.coerceIn(0, levels - 1)
    }

    /** Image-pixel rectangle (left, top, right, bottom) visible in the view, clipped to the image. */
    fun visibleImageRect(
        t: ViewTransform, orient: Affine, imgW: Int, imgH: Int, viewW: Float, viewH: Float,
    ): FloatArray? {
        val inv = orient.inverse()
        var l = Float.MAX_VALUE
        var tp = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for ((sx, sy) in listOf(0f to 0f, viewW to 0f, 0f to viewH, viewW to viewH)) {
            val u = t.toDisplayX(sx)
            val v = t.toDisplayY(sy)
            val x = inv.mapX(u, v)
            val y = inv.mapY(u, v)
            l = min(l, x); r = max(r, x); tp = min(tp, y); b = max(b, y)
        }
        l = max(l, 0f); tp = max(tp, 0f); r = min(r, imgW.toFloat()); b = min(b, imgH.toFloat())
        return if (r <= l || b <= tp) null else floatArrayOf(l, tp, r, b)
    }

    /**
     * Tiles of a level that cover an image-pixel rectangle, nearest the
     * rectangle's centre first (so the middle of the screen sharpens first).
     */
    fun tilesFor(rect: FloatArray, level: Int, lv: LevelInfo, tileSize: Int): List<TileRef> {
        val span = tileSize.toFloat() * (1 shl level)  // image pixels per tile
        val x0 = floor(rect[0] / span).toInt().coerceIn(0, lv.tilesX - 1)
        val x1 = floor((rect[2] - 1e-3f) / span).toInt().coerceIn(0, lv.tilesX - 1)
        val y0 = floor(rect[1] / span).toInt().coerceIn(0, lv.tilesY - 1)
        val y1 = floor((rect[3] - 1e-3f) / span).toInt().coerceIn(0, lv.tilesY - 1)
        val cx = (rect[0] + rect[2]) / 2f / span - 0.5f
        val cy = (rect[1] + rect[3]) / 2f / span - 0.5f
        val out = ArrayList<TileRef>((x1 - x0 + 1) * (y1 - y0 + 1))
        for (ty in y0..y1) for (tx in x0..x1) out.add(TileRef(level, tx, ty))
        out.sortBy { abs(it.tx - cx) + abs(it.ty - cy) }
        return out
    }

    /** Zoom as a percentage of full resolution, rounded sensibly for display. */
    fun zoomLabel(scale: Float): String {
        val pct = scale * 100f
        return when {
            pct >= 100f -> "${pct.toInt()}%"
            pct >= 10f -> "${pct.toInt()}%"
            pct >= 1f -> "%.1f%%".format(pct)
            else -> "%.2f%%".format(pct)
        }
    }
}
