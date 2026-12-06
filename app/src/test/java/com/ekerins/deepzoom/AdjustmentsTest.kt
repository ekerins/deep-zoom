package com.ekerins.deepzoom

import com.ekerins.deepzoom.viewer.AdjustControl
import com.ekerins.deepzoom.viewer.Adjustments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class AdjustmentsTest {
    private val eps = 1e-4f

    @Test
    fun defaultsChangeNothing() {
        val a = Adjustments()
        assertTrue(a.isIdentity)
        for (i in 0..255) assertEquals(i / 255f, a.apply(i / 255f), eps)
        assertEquals((0..255).toList(), a.lut().toList())
    }

    @Test
    fun blackAndWhitePointsStretch() {
        val a = Adjustments(black = 0.2f, white = 0.6f)
        assertEquals(0f, a.apply(0.1f), eps)   // below black clips to black
        assertEquals(0f, a.apply(0.2f), eps)
        assertEquals(0.5f, a.apply(0.4f), eps) // midway maps to mid-grey
        assertEquals(1f, a.apply(0.6f), eps)
        assertEquals(1f, a.apply(0.9f), eps)   // above white clips to white
    }

    @Test
    fun gammaAboveOneBrightensMidtones() {
        val a = Adjustments(gamma = 2f)
        assertEquals(0.5f.pow(0.5f), a.apply(0.5f), eps)
        assertEquals(0f, a.apply(0f), eps)
        assertEquals(1f, a.apply(1f), eps)
        assertTrue(Adjustments(gamma = 0.5f).apply(0.5f) < 0.5f)
    }

    @Test
    fun contrastAndBrightness() {
        assertEquals(0.5f, Adjustments(contrast = 3f).apply(0.5f), eps)  // pivots on mid-grey
        assertEquals(0.8f, Adjustments(contrast = 2f).apply(0.65f), eps)
        assertEquals(0.75f, Adjustments(brightness = 0.25f).apply(0.5f), eps)
        assertEquals(1f, Adjustments(brightness = 0.5f).apply(0.9f), eps)  // clipped
    }

    @Test
    fun orderOfOperations() {
        // levels, then gamma, then contrast, then brightness
        val a = Adjustments(black = 0.1f, white = 0.9f, gamma = 2f, contrast = 1.5f, brightness = 0.1f)
        val v = 0.3f
        val x = ((v - 0.1f) / 0.8f).pow(0.5f)
        assertEquals(((x - 0.5f) * 1.5f + 0.5f + 0.1f).coerceIn(0f, 1f), a.apply(v), eps)
    }

    @Test
    fun slidersRoundTripAndKeepBlackBelowWhite() {
        val base = Adjustments(brightness = 0.1f, contrast = 2f, gamma = 0.5f, black = 0.1f, white = 0.8f)
        for (c in AdjustControl.entries) {
            val p = c.position(base)
            val back = c.set(base, p)
            assertEquals(c.name, c.position(base), c.position(back), 1e-4f)
            assertFalse(c.name, c.isDefault(base))
            assertTrue(c.name, c.isDefault(c.reset(base)))
        }
        // Centre of the log sliders is 1.
        assertEquals(1f, AdjustControl.CONTRAST.set(base, 0f).contrast, eps)
        assertEquals(1f, AdjustControl.GAMMA.set(base, 0f).gamma, eps)
        assertEquals(4f, AdjustControl.CONTRAST.set(base, 1f).contrast, 1e-3f)
        assertEquals(0.2f, AdjustControl.GAMMA.set(base, -1f).gamma, 1e-3f)
        // Black can't pass white and vice versa.
        val b = AdjustControl.BLACK.set(base, 0.95f)
        assertTrue(b.black < b.white)
        val w = AdjustControl.WHITE.set(base, 0.0f)
        assertTrue(w.white > w.black)
    }

    @Test
    fun valueTexts() {
        assertEquals("0", AdjustControl.BRIGHTNESS.valueText(Adjustments()))
        assertEquals("+50", AdjustControl.BRIGHTNESS.valueText(Adjustments(brightness = 0.25f)))
        assertEquals("×1.00", AdjustControl.CONTRAST.valueText(Adjustments()))
        assertEquals("2.20", AdjustControl.GAMMA.valueText(Adjustments(gamma = 2.2f)))
        assertEquals("26", AdjustControl.BLACK.valueText(Adjustments(black = 0.1f)))
        assertEquals("255", AdjustControl.WHITE.valueText(Adjustments()))
    }
}
