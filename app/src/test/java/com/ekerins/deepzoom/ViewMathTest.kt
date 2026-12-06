package com.ekerins.deepzoom

import com.ekerins.deepzoom.viewer.Affine
import com.ekerins.deepzoom.viewer.LevelInfo
import com.ekerins.deepzoom.viewer.PyramidIndex
import com.ekerins.deepzoom.viewer.ViewMath
import com.ekerins.deepzoom.viewer.ViewTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ViewMathTest {
    private val eps = 1e-3f

    @Test
    fun orientationsMapCornersCorrectly() {
        val w = 400; val h = 300
        // Where the image's top-left pixel corner ends up on the display, per EXIF orientation.
        val expectedTopLeft = mapOf(
            1 to (0f to 0f), 2 to (400f to 0f), 3 to (400f to 300f), 4 to (0f to 300f),
            5 to (0f to 0f), 6 to (300f to 0f), 7 to (300f to 400f), 8 to (0f to 400f),
        )
        for ((o, e) in expectedTopLeft) {
            val a = Affine.forOrientation(o, w, h)
            assertEquals("o=$o x", e.first, a.mapX(0f, 0f), eps)
            assertEquals("o=$o y", e.second, a.mapY(0f, 0f), eps)
            // The image's four corners must land on the display rectangle's corners.
            val dw = if (Affine.swapsAxes(o)) h else w
            val dh = if (Affine.swapsAxes(o)) w else h
            for ((x, y) in listOf(0f to 0f, w.toFloat() to 0f, 0f to h.toFloat(), w.toFloat() to h.toFloat())) {
                val u = a.mapX(x, y); val v = a.mapY(x, y)
                assertTrue("o=$o corner", (u == 0f || u == dw.toFloat()) && (v == 0f || v == dh.toFloat()))
            }
            // Inverse round trip.
            val inv = a.inverse()
            val u = a.mapX(123f, 45f); val v = a.mapY(123f, 45f)
            assertEquals(123f, inv.mapX(u, v), eps)
            assertEquals(45f, inv.mapY(u, v), eps)
        }
        // Rotated 90 clockwise: the image's top edge becomes the display's right edge.
        val r = Affine.forOrientation(6, w, h)
        assertEquals(300f, r.mapX(200f, 0f), eps)
        assertEquals(200f, r.mapY(200f, 0f), eps)
    }

    @Test
    fun fitCentresTheImage() {
        val t = ViewMath.fit(4000, 2000, 1000f, 2000f)
        assertEquals(0.25f, t.scale, eps)
        assertEquals(0f, t.tx, eps)
        assertEquals((2000f - 500f) / 2f, t.ty, eps)
    }

    @Test
    fun zoomKeepsFocusPointFixed() {
        val t0 = ViewTransform(0.5f, -100f, -50f)
        val t1 = ViewMath.zoomAround(t0, 300f, 400f, 2f, 10000, 10000, 1000f, 1000f)
        assertEquals(1f, t1.scale, eps)
        assertEquals(t0.toDisplayX(300f), t1.toDisplayX(300f), 1e-2f)
        assertEquals(t0.toDisplayY(400f), t1.toDisplayY(400f), 1e-2f)
    }

    @Test
    fun zoomIsLimited() {
        val t = ViewMath.zoomAround(ViewTransform(1f, 0f, 0f), 0f, 0f, 1000f, 1000, 1000, 500f, 500f)
        assertEquals(8f, t.scale, eps)
        val small = ViewMath.zoomAround(ViewTransform(1f, 0f, 0f), 0f, 0f, 1e-6f, 1000, 1000, 500f, 500f)
        assertEquals(0.5f * 0.75f, small.scale, eps)
    }

    @Test
    fun clampKeepsImageOnScreen() {
        val c = ViewMath.clamp(ViewTransform(1f, 500f, -99999f), 2000, 2000, 1000f, 1000f)
        assertEquals(0f, c.tx, eps)
        assertEquals(-1000f, c.ty, eps)
        val small = ViewMath.clamp(ViewTransform(0.1f, 0f, 0f), 2000, 1000, 1000f, 1000f)
        assertEquals((1000f - 200f) / 2f, small.tx, eps)
        assertEquals((1000f - 100f) / 2f, small.ty, eps)
    }

    @Test
    fun levelChoice() {
        assertEquals(0, ViewMath.chooseLevel(4f, 6))
        assertEquals(0, ViewMath.chooseLevel(1f, 6))
        assertEquals(0, ViewMath.chooseLevel(0.51f, 6))
        assertEquals(1, ViewMath.chooseLevel(0.5f, 6))
        assertEquals(1, ViewMath.chooseLevel(0.26f, 6))
        assertEquals(2, ViewMath.chooseLevel(0.25f, 6))
        assertEquals(5, ViewMath.chooseLevel(0.0001f, 6))
    }

    @Test
    fun visibleTilesCoverViewport() {
        val lv = LevelInfo(10000, 8000, 20, 16, LongArray(320), IntArray(320))
        val t = ViewTransform(1f, -2000f, -1000f)
        val rect = ViewMath.visibleImageRect(t, Affine.forOrientation(1, 10000, 8000), 10000, 8000, 1080f, 2340f)
        assertNotNull(rect)
        rect!!
        assertEquals(2000f, rect[0], eps); assertEquals(1000f, rect[1], eps)
        assertEquals(3080f, rect[2], eps); assertEquals(3340f, rect[3], eps)
        val tiles = ViewMath.tilesFor(rect, 0, lv, 500)
        val xs = tiles.map { it.tx }.toSet(); val ys = tiles.map { it.ty }.toSet()
        assertEquals((4..6).toSet(), xs)
        assertEquals((2..6).toSet(), ys)
        // Centre tile first.
        assertEquals(5, tiles.first().tx); assertEquals(4, tiles.first().ty)
    }

    @Test
    fun visibleRectWithRotation() {
        // 4000x3000 image rotated 90 clockwise displays as 3000x4000; top-left display corner = image's bottom-left.
        val o = Affine.forOrientation(6, 4000, 3000)
        val t = ViewTransform(1f, 0f, 0f)
        val r = ViewMath.visibleImageRect(t, o, 4000, 3000, 100f, 200f)!!
        assertEquals(0f, r[0], eps); assertEquals(200f, r[2], eps)
        assertEquals(2900f, r[1], eps); assertEquals(3000f, r[3], eps)
    }

    @Test
    fun parsesIndex() {
        val b = ByteBuffer.allocate(40 + 16 + 4 * 12 + 16 + 12).order(ByteOrder.LITTLE_ENDIAN)
        b.put("DZIX".toByteArray()); b.putInt(1); b.putInt(1000); b.putInt(700); b.putInt(512); b.putInt(2)
        b.putInt(2); b.putInt(1); b.putInt(0); b.putInt(0)
        b.putInt(1000); b.putInt(700); b.putInt(2); b.putInt(2)
        for (i in 0 until 4) { b.putLong(16L + i * 100); b.putInt(100) }
        b.putInt(500); b.putInt(350); b.putInt(1); b.putInt(1)
        b.putLong(416); b.putInt(55)
        val idx = PyramidIndex.parse(b.array())
        assertEquals(1000, idx.width); assertEquals(700, idx.height); assertEquals(2, idx.levels.size)
        assertTrue(idx.isGray); assertEquals(false, idx.hasAlpha)
        assertEquals(216L, idx.levels[0].offset(0, 1)); assertEquals(55, idx.levels[1].length(0, 0))
        assertEquals(5L, idx.tileCount)
    }

    @Test
    fun zoomLabels() {
        assertEquals("100%", ViewMath.zoomLabel(0.99999f))
        assertEquals("250%", ViewMath.zoomLabel(2.5f))
        assertEquals("36%", ViewMath.zoomLabel(0.36f))
        assertEquals("9.0%", ViewMath.zoomLabel(0.09f))
        assertEquals("0.25%", ViewMath.zoomLabel(0.0025f))
    }
}
