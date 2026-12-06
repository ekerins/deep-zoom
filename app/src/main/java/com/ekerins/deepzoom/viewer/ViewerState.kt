package com.ekerins.deepzoom.viewer

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

/** Pan and zoom state of the viewer, in display pixels (image after EXIF rotation). */
class ViewerState(val imgW: Int, val imgH: Int, val orientation: Int, private val scope: CoroutineScope) {
    val orient = Affine.forOrientation(orientation, imgW, imgH)
    val dispW = if (Affine.swapsAxes(orientation)) imgH else imgW
    val dispH = if (Affine.swapsAxes(orientation)) imgW else imgH

    var viewW by mutableStateOf(0f)
        private set
    var viewH by mutableStateOf(0f)
        private set
    var t by mutableStateOf(ViewTransform(1f, 0f, 0f))
        private set

    private var animJob: Job? = null
    private var sized = false

    val fitScale get() = ViewMath.fit(dispW, dispH, viewW, viewH).scale
    val maxScale get() = ViewMath.maxScale(dispW, dispH, viewW, viewH)

    fun onSize(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        if (!sized) {
            viewW = w
            viewH = h
            t = ViewMath.fit(dispW, dispH, w, h)
            sized = true
            return
        }
        if (w == viewW && h == viewH) return
        // Keep the same point in the middle of the screen (e.g. on rotation).
        val wasFit = t.scale <= fitScale * 1.001f
        val cu = t.toDisplayX(viewW / 2f)
        val cv = t.toDisplayY(viewH / 2f)
        viewW = w
        viewH = h
        t = if (wasFit) ViewMath.fit(dispW, dispH, w, h)
        else ViewMath.clamp(ViewTransform(t.scale, w / 2f - cu * t.scale, h / 2f - cv * t.scale), dispW, dispH, w, h)
    }

    fun stopAnimation() {
        animJob?.cancel()
        animJob = null
    }

    fun panBy(dx: Float, dy: Float) {
        t = ViewMath.clamp(ViewTransform(t.scale, t.tx + dx, t.ty + dy), dispW, dispH, viewW, viewH)
    }

    fun zoomBy(fx: Float, fy: Float, factor: Float) {
        t = ViewMath.zoomAround(t, fx, fy, factor, dispW, dispH, viewW, viewH)
    }

    /** Centre the view on a display point (used by the overview map). */
    fun centreOn(u: Float, v: Float) {
        stopAnimation()
        t = ViewMath.clamp(ViewTransform(t.scale, viewW / 2f - u * t.scale, viewH / 2f - v * t.scale), dispW, dispH, viewW, viewH)
    }

    fun fling(v: Velocity) {
        val speed = hypot(v.x, v.y)
        if (speed < 50f) return
        val k = if (speed > MAX_FLING) MAX_FLING / speed else 1f
        animJob?.cancel()
        animJob = scope.launch {
            var last = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, Offset(v.x * k, v.y * k))
                .animateDecay(exponentialDecay(frictionMultiplier = 1.6f)) {
                    val d = value - last
                    last = value
                    val before = t
                    panBy(d.x, d.y)
                    if (t == before) cancelAnimation()
                }
        }
    }

    /** Animated zoom to a scale, keeping the display point under (fx, fy) fixed. */
    fun animateZoomTo(target: Float, fx: Float, fy: Float) {
        animJob?.cancel()
        val s0 = t.scale
        val s1 = target.coerceIn(ViewMath.minScale(dispW, dispH, viewW, viewH), maxScale)
        val ux = t.toDisplayX(fx)
        val uy = t.toDisplayY(fy)
        animJob = scope.launch {
            AnimationState(0f).animateTo(1f, tween(280, easing = FastOutSlowInEasing)) {
                // Set the scale directly each frame (not by ratios), so it lands exactly on target.
                val s = if (value >= 1f) s1 else exp(ln(s0) + (ln(s1) - ln(s0)) * value)
                t = ViewMath.clamp(ViewTransform(s, fx - ux * s, fy - uy * s), dispW, dispH, viewW, viewH)
            }
        }
    }

    /** Animated move to fit the whole picture. */
    fun animateFit() {
        animJob?.cancel()
        val a = t
        val b = ViewMath.fit(dispW, dispH, viewW, viewH)
        animJob = scope.launch {
            AnimationState(0f).animateTo(1f, tween(300, easing = FastOutSlowInEasing)) {
                val s = exp(ln(a.scale) + (ln(b.scale) - ln(a.scale)) * value)
                // Interpolate the screen-centre display point, then rebuild the transform.
                val cu = a.toDisplayX(viewW / 2) + (b.toDisplayX(viewW / 2) - a.toDisplayX(viewW / 2)) * value
                val cv = a.toDisplayY(viewH / 2) + (b.toDisplayY(viewH / 2) - a.toDisplayY(viewH / 2)) * value
                t = ViewTransform(s, viewW / 2 - cu * s, viewH / 2 - cv * s)
            }
            t = b
        }
    }

    fun doubleTap(p: Offset) {
        if (t.scale >= maxScale * 0.98f) animateFit() else animateZoomTo(t.scale * 2.5f, p.x, p.y)
    }

    companion object {
        const val MAX_FLING = 9000f
    }
}
