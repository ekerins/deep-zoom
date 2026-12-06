package com.ekerins.deepzoom.viewer

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Display adjustments applied to the whole picture, per colour channel, in this order:
 *   1. black and white points: input `black` shows as black, input `white` as white;
 *   2. gamma: out = in^(1/gamma), so gamma above 1 brightens the mid-tones;
 *   3. contrast: scaled about mid-grey;
 *   4. brightness: added.
 * Values are fractions of full scale (0..1). The same formula runs in the GPU shader.
 */
@Serializable
data class Adjustments(
    val brightness: Float = 0f,  // -0.5..0.5
    val contrast: Float = 1f,    // 0.25..4
    val gamma: Float = 1f,       // 0.2..5
    val black: Float = 0f,       // 0..1
    val white: Float = 1f,       // 0..1, always above black
) {
    val isIdentity: Boolean
        get() = abs(brightness) < 1e-4f && abs(contrast - 1f) < 1e-4f && abs(gamma - 1f) < 1e-4f &&
            black < 1e-4f && white > 1f - 1e-4f

    /** 1 / (white - black), as used by the shader. */
    val levelScale: Float get() = 1f / max(white - black, MIN_RANGE)

    fun apply(v: Float): Float {
        var x = ((v - black) * levelScale).coerceIn(0f, 1f)
        x = x.pow(1f / gamma)
        return ((x - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f)
    }

    /** 8-bit lookup table of [apply], for adjusting small bitmaps on the CPU. */
    fun lut(): IntArray = IntArray(256) { (apply(it / 255f) * 255f).roundToInt().coerceIn(0, 255) }

    companion object {
        const val MIN_RANGE = 1f / 255f
    }
}

/** The five controls, with how each maps to a slider running from -1 to 1 or 0 to 1. */
enum class AdjustControl(val label: String) {
    BRIGHTNESS("Brightness"),
    CONTRAST("Contrast"),
    GAMMA("Gamma"),
    BLACK("Black point"),
    WHITE("White point");

    val sliderRange: ClosedFloatingPointRange<Float>
        get() = when (this) {
            BLACK, WHITE -> 0f..1f
            else -> -1f..1f
        }

    /** Slider position for the current value. Contrast and gamma use a log scale (centre = 1). */
    fun position(a: Adjustments): Float = when (this) {
        BRIGHTNESS -> a.brightness * 2f
        CONTRAST -> (ln(a.contrast) / ln(4f))
        GAMMA -> (ln(a.gamma) / ln(5f))
        BLACK -> a.black
        WHITE -> a.white
    }.coerceIn(sliderRange)

    /** New adjustments with this control set from a slider position (black stays below white). */
    fun set(a: Adjustments, pos: Float): Adjustments {
        val p = pos.coerceIn(sliderRange)
        return when (this) {
            BRIGHTNESS -> a.copy(brightness = p / 2f)
            CONTRAST -> a.copy(contrast = 4f.pow(p))
            GAMMA -> a.copy(gamma = 5f.pow(p))
            BLACK -> a.copy(black = p.coerceAtMost(a.white - Adjustments.MIN_RANGE).coerceAtLeast(0f))
            WHITE -> a.copy(white = p.coerceAtLeast(a.black + Adjustments.MIN_RANGE).coerceAtMost(1f))
        }
    }

    fun reset(a: Adjustments): Adjustments {
        val d = Adjustments()
        return when (this) {
            BRIGHTNESS -> a.copy(brightness = d.brightness)
            CONTRAST -> a.copy(contrast = d.contrast)
            GAMMA -> a.copy(gamma = d.gamma)
            BLACK -> a.copy(black = d.black)
            WHITE -> a.copy(white = d.white)
        }
    }

    fun isDefault(a: Adjustments): Boolean = abs(position(a) - position(Adjustments())) < 1e-3f

    /** Value as shown next to the slider. Black and white points use the familiar 0–255 levels scale. */
    fun valueText(a: Adjustments): String = when (this) {
        BRIGHTNESS -> (a.brightness * 200f).roundToInt().let { if (it > 0) "+$it" else "$it" }
        CONTRAST -> "×%.2f".format(a.contrast)
        GAMMA -> "%.2f".format(a.gamma)
        BLACK -> (a.black * 255f).roundToInt().toString()
        WHITE -> (a.white * 255f).roundToInt().toString()
    }
}
