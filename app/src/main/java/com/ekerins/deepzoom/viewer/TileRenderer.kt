package com.ekerins.deepzoom.viewer

import android.graphics.Bitmap
import android.opengl.GLES20.GL_CLAMP_TO_EDGE
import android.opengl.GLES20.GL_COLOR_BUFFER_BIT
import android.opengl.GLES20.GL_COMPILE_STATUS
import android.opengl.GLES20.GL_FLOAT
import android.opengl.GLES20.GL_FRAGMENT_SHADER
import android.opengl.GLES20.GL_LINEAR
import android.opengl.GLES20.GL_LINK_STATUS
import android.opengl.GLES20.GL_NEAREST
import android.opengl.GLES20.GL_RGBA
import android.opengl.GLES20.GL_TEXTURE0
import android.opengl.GLES20.GL_TEXTURE_2D
import android.opengl.GLES20.GL_TEXTURE_MAG_FILTER
import android.opengl.GLES20.GL_TEXTURE_MIN_FILTER
import android.opengl.GLES20.GL_TEXTURE_WRAP_S
import android.opengl.GLES20.GL_TEXTURE_WRAP_T
import android.opengl.GLES20.GL_TRIANGLE_STRIP
import android.opengl.GLES20.GL_UNSIGNED_BYTE
import android.opengl.GLES20.GL_VERTEX_SHADER
import android.opengl.GLES20.glActiveTexture
import android.opengl.GLES20.glAttachShader
import android.opengl.GLES20.glBindTexture
import android.opengl.GLES20.glClear
import android.opengl.GLES20.glClearColor
import android.opengl.GLES20.glCompileShader
import android.opengl.GLES20.glCreateProgram
import android.opengl.GLES20.glCreateShader
import android.opengl.GLES20.glDeleteShader
import android.opengl.GLES20.glDeleteTextures
import android.opengl.GLES20.glDisable
import android.opengl.GLES20.glDrawArrays
import android.opengl.GLES20.glEnableVertexAttribArray
import android.opengl.GLES20.glGenTextures
import android.opengl.GLES20.glGetAttribLocation
import android.opengl.GLES20.glGetProgramInfoLog
import android.opengl.GLES20.glGetProgramiv
import android.opengl.GLES20.glGetShaderInfoLog
import android.opengl.GLES20.glGetShaderiv
import android.opengl.GLES20.glGetUniformLocation
import android.opengl.GLES20.glLinkProgram
import android.opengl.GLES20.glReadPixels
import android.opengl.GLES20.glShaderSource
import android.opengl.GLES20.glTexParameteri
import android.opengl.GLES20.glUniform1f
import android.opengl.GLES20.glUniform1i
import android.opengl.GLES20.glUniform3f
import android.opengl.GLES20.glUseProgram
import android.opengl.GLES20.glVertexAttribPointer
import android.opengl.GLES20.glViewport
import android.opengl.GLES20.GL_BLEND
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min

/** What to draw: set from the UI thread, read on the GL thread. */
data class FrameParams(
    val t: ViewTransform,
    val orient: Affine,
    val viewW: Float,
    val viewH: Float,
    val adj: Adjustments,
)

/**
 * Draws the visible tiles with OpenGL ES 2. Tiles are kept as textures (up to a
 * memory budget); a tile that isn't loaded yet is covered by the best coarser
 * tile available, and the coarsest level is always drawn first, so there are
 * never holes. A fragment shader applies the display [Adjustments] to every
 * pixel, so changing them costs nothing but a redraw.
 *
 * [blockingLoads] decodes missing tiles during the frame instead of in the
 * background: used for off-screen renders in tests.
 */
class TileRenderer(
    private val store: TileStore,
    private val textureBudget: Long,
    private val blockingLoads: Boolean = false,
) : GLSurfaceView.Renderer {
    @Volatile private var params: FrameParams? = null
    @Volatile var requestRender: () -> Unit = {}

    private val pending = ConcurrentLinkedQueue<Pair<Long, Bitmap>>()
    private val pendingKeys = ConcurrentHashMap.newKeySet<Long>()

    private class Tex(val id: Int, val w: Int, val h: Int, val pinned: Boolean, var lastUsed: Long) {
        val bytes get() = w.toLong() * h * 4
    }

    // GL-thread state.
    private val textures = HashMap<Long, Tex>()
    private var textureBytes = 0L
    private var frameNo = 0L
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uRow0 = 0
    private var uRow1 = 0
    private var uBlack = 0
    private var uScale = 0
    private var uInvGamma = 0
    private var uContrast = 0
    private var uBrightness = 0
    private var uTex = 0
    private var surfaceW = 0
    private var surfaceH = 0
    private val quad: FloatBuffer =
        ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    @Volatile private var captureCallback: ((Bitmap) -> Unit)? = null

    /** For tests: frames drawn, textures held, tiles waiting for upload. */
    @Volatile var framesDrawn = 0L
        private set
    @Volatile var textureCount = 0
        private set

    /** Called (on the GL thread) once the first real frame, with the coarse levels, has been drawn. */
    @Volatile var onFirstFrame: (() -> Unit)? = null
    val pendingCount: Int get() = pending.size

    fun update(p: FrameParams) {
        params = p
    }

    /** From the tile loader's threads. */
    fun onTileLoaded(key: Long, bmp: Bitmap) {
        pendingKeys.add(key)
        pending.add(key to bmp)
        requestRender()
    }

    /** Debug/testing: deliver the next frame as a bitmap. */
    fun capture(cb: (Bitmap) -> Unit) {
        captureCallback = cb
        requestRender()
    }

    /** Free bitmaps still waiting for upload (the GL context frees the textures). */
    fun release() {
        while (true) {
            val (_, b) = pending.poll() ?: break
            b.recycle()
        }
        pendingKeys.clear()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: any old texture ids are gone.
        textures.clear()
        textureBytes = 0
        program = buildProgram()
        aPos = glGetAttribLocation(program, "aPos")
        aTex = glGetAttribLocation(program, "aTex")
        uRow0 = glGetUniformLocation(program, "uRow0")
        uRow1 = glGetUniformLocation(program, "uRow1")
        uBlack = glGetUniformLocation(program, "uBlack")
        uScale = glGetUniformLocation(program, "uScale")
        uInvGamma = glGetUniformLocation(program, "uInvGamma")
        uContrast = glGetUniformLocation(program, "uContrast")
        uBrightness = glGetUniformLocation(program, "uBrightness")
        uTex = glGetUniformLocation(program, "uTex")
        glDisable(GL_BLEND)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceW = width
        surfaceH = height
        glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        frameNo++
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        val p = params
        val idx = store.index
        if (p == null || p.viewW <= 0f || surfaceW <= 0) {
            deliverCapture()
            return
        }

        // 1. Upload tiles that have arrived (a few per frame keeps panning smooth).
        for ((k, b) in store.pinnedTiles) if (!textures.containsKey(k)) upload(k, b, pinned = true)
        var uploads = 0
        while (uploads < MAX_UPLOADS_PER_FRAME) {
            val (k, b) = pending.poll() ?: break
            pendingKeys.remove(k)
            if (!textures.containsKey(k)) upload(k, b, pinned = false)
            b.recycle()
            uploads++
        }

        // 2. Which tiles are wanted: the level matching the zoom, then the next coarser one.
        val t = p.t
        val levels = idx.levels.size
        val level = ViewMath.chooseLevel(t.scale, levels)
        val rect = ViewMath.visibleImageRect(t, p.orient, idx.width, idx.height, p.viewW, p.viewH)
        val wanted = ArrayList<TileRef>()
        if (rect != null) {
            wanted += ViewMath.tilesFor(rect, level, idx.levels[level], idx.tileSize)
            if (level + 1 < levels) wanted += ViewMath.tilesFor(rect, level + 1, idx.levels[level + 1], idx.tileSize)
        }
        if (blockingLoads) {
            for (ref in wanted) {
                val k = TileStore.key(ref.level, ref.tx, ref.ty)
                if (!textures.containsKey(k)) store.decodeNow(k)?.let { b ->
                    upload(k, b, pinned = false)
                    if (!store.pinnedTiles.containsKey(k)) b.recycle()
                }
            }
        } else {
            store.request(wanted) { k -> textures.containsKey(k) || pendingKeys.contains(k) }
        }

        // 3. Draw.
        glUseProgram(program)
        setUniforms(p)
        val nearest = t.scale >= 2f  // crisp pixels when zoomed right in
        val top = levels - 1
        val topLv = idx.levels[top]
        for (ty in 0 until topLv.tilesY) for (tx in 0 until topLv.tilesX) {
            textures[TileStore.key(top, tx, ty)]?.let { drawTile(top, tx, ty, it, 0, 0, it.w, it.h, nearest) }
        }
        if (level < top) {
            val T = idx.tileSize
            for (ref in wanted) {
                if (ref.level != level) continue
                val tex = textures[TileStore.key(level, ref.tx, ref.ty)]
                if (tex != null) {
                    drawTile(level, ref.tx, ref.ty, tex, 0, 0, tex.w, tex.h, nearest)
                    continue
                }
                for (d in 1..min(8, top - level - 1)) {
                    val ax = ref.tx shr d
                    val ay = ref.ty shr d
                    val anc = textures[TileStore.key(level + d, ax, ay)] ?: continue
                    val part = T shr d
                    val l = (ref.tx - (ax shl d)) * part
                    val tp = (ref.ty - (ay shl d)) * part
                    val r = min(l + part, anc.w)
                    val b = min(tp + part, anc.h)
                    if (r > l && b > tp) drawTile(level + d, ax, ay, anc, l, tp, r, b, nearest)
                    break
                }
            }
        }

        deliverCapture()

        // 4. Stay within the texture budget: drop the least recently drawn tiles.
        if (textureBytes > textureBudget) evict()

        framesDrawn++
        textureCount = textures.size
        onFirstFrame?.let { onFirstFrame = null; it() }

        // 5. More tiles waiting? Draw again.
        if (pending.isNotEmpty()) requestRender()
    }

    private fun setUniforms(p: FrameParams) {
        val o = p.orient
        val s = p.t.scale
        val w = p.viewW
        val h = p.viewH
        // image -> display (orientation) -> screen (scale, translate) -> clip space.
        glUniform3f(uRow0, 2f * s * o.a / w, 2f * s * o.b / w, 2f * (s * o.c + p.t.tx) / w - 1f)
        glUniform3f(uRow1, -2f * s * o.d / h, -2f * s * o.e / h, 1f - 2f * (s * o.f + p.t.ty) / h)
        val a = p.adj
        glUniform1f(uBlack, a.black)
        glUniform1f(uScale, a.levelScale)
        glUniform1f(uInvGamma, 1f / a.gamma)
        glUniform1f(uContrast, a.contrast)
        glUniform1f(uBrightness, a.brightness)
        glUniform1i(uTex, 0)
    }

    /** Draw part (l, tp, r, b in tile pixels) of a tile, clipped to the image. */
    private fun drawTile(lv: Int, tx: Int, ty: Int, tex: Tex, l: Int, tp: Int, r: Int, b: Int, nearest: Boolean) {
        val idx = store.index
        val f = (1 shl lv).toFloat()
        val T = idx.tileSize
        var x0 = (tx * T + l) * f
        var y0 = (ty * T + tp) * f
        var x1 = (tx * T + r) * f
        var y1 = (ty * T + b) * f
        var u0 = l.toFloat() / tex.w
        var v0 = tp.toFloat() / tex.h
        var u1 = r.toFloat() / tex.w
        var v1 = b.toFloat() / tex.h
        // The last pixel of a coarse level can reach past the image edge.
        val W = idx.width.toFloat()
        val H = idx.height.toFloat()
        if (x1 > W) { u1 = u0 + (u1 - u0) * (W - x0) / (x1 - x0); x1 = W }
        if (y1 > H) { v1 = v0 + (v1 - v0) * (H - y0) / (y1 - y0); y1 = H }
        if (x1 <= x0 || y1 <= y0) return
        tex.lastUsed = frameNo
        quad.clear()
        quad.put(floatArrayOf(x0, y0, u0, v0, x1, y0, u1, v0, x0, y1, u0, v1, x1, y1, u1, v1))
        quad.position(0)
        glVertexAttribPointer(aPos, 2, GL_FLOAT, false, 16, quad)
        glEnableVertexAttribArray(aPos)
        quad.position(2)
        glVertexAttribPointer(aTex, 2, GL_FLOAT, false, 16, quad)
        glEnableVertexAttribArray(aTex)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, tex.id)
        val filter = if (nearest) GL_NEAREST else GL_LINEAR
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun upload(k: Long, b: Bitmap, pinned: Boolean) {
        if (b.isRecycled) return
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(GL_TEXTURE_2D, ids[0])
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)
        val tex = Tex(ids[0], b.width, b.height, pinned, frameNo)
        textures[k] = tex
        textureBytes += tex.bytes
    }

    private fun evict() {
        val victims = textures.entries.filter { !it.value.pinned && it.value.lastUsed < frameNo }
            .sortedBy { it.value.lastUsed }
        for ((k, tex) in victims) {
            if (textureBytes <= textureBudget * 9 / 10) break
            glDeleteTextures(1, intArrayOf(tex.id), 0)
            textures.remove(k)
            textureBytes -= tex.bytes
        }
    }

    private fun deliverCapture() {
        val cb = captureCallback ?: return
        captureCallback = null
        val w = surfaceW
        val h = surfaceH
        if (w <= 0 || h <= 0) return
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        // GL rows run bottom to top.
        val m = android.graphics.Matrix().apply { preScale(1f, -1f) }
        cb(Bitmap.createBitmap(bmp, 0, 0, w, h, m, false))
        bmp.recycle()
    }

    private fun buildProgram(): Int {
        val vs = compile(GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = glCreateProgram()
        glAttachShader(prog, vs)
        glAttachShader(prog, fs)
        glLinkProgram(prog)
        val ok = IntArray(1)
        glGetProgramiv(prog, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader link failed: " + glGetProgramInfoLog(prog) }
        glDeleteShader(vs)
        glDeleteShader(fs)
        return prog
    }

    private fun compile(type: Int, src: String): Int {
        val sh = glCreateShader(type)
        glShaderSource(sh, src)
        glCompileShader(sh)
        val ok = IntArray(1)
        glGetShaderiv(sh, GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader compile failed: " + glGetShaderInfoLog(sh) }
        return sh
    }

    companion object {
        const val MAX_UPLOADS_PER_FRAME = 8

        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform vec3 uRow0;
            uniform vec3 uRow1;
            varying vec2 vTex;
            void main() {
                vec3 p = vec3(aPos, 1.0);
                gl_Position = vec4(dot(uRow0, p), dot(uRow1, p), 0.0, 1.0);
                vTex = aTex;
            }
        """

        // Same steps as Adjustments.apply(), on un-premultiplied colour; the result is
        // composited over black (transparent areas show as black, as before).
        private const val FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D uTex;
            uniform float uBlack;
            uniform float uScale;
            uniform float uInvGamma;
            uniform float uContrast;
            uniform float uBrightness;
            varying vec2 vTex;
            void main() {
                vec4 c = texture2D(uTex, vTex);
                vec3 rgb = c.a > 0.0 ? c.rgb / c.a : vec3(0.0);
                rgb = clamp((rgb - uBlack) * uScale, 0.0, 1.0);
                rgb = pow(rgb, vec3(uInvGamma));
                rgb = clamp((rgb - 0.5) * uContrast + 0.5 + uBrightness, 0.0, 1.0);
                gl_FragColor = vec4(rgb * c.a, 1.0);
            }
        """
    }
}
