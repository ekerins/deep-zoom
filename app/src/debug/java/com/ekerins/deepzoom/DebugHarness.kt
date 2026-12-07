package com.ekerins.deepzoom

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.PixelCopy
import android.opengl.EGL14
import android.opengl.EGLConfig
import com.ekerins.deepzoom.viewer.Adjustments
import com.ekerins.deepzoom.viewer.DebugHooks
import com.ekerins.deepzoom.viewer.FrameParams
import com.ekerins.deepzoom.viewer.TileRenderer
import com.ekerins.deepzoom.viewer.TileStore
import java.io.File

/**
 * Debug builds only (app/src/debug): lets emulator tests take in-app screenshots
 * and replay gestures, because the test emulator's own screen capture is blank.
 *   adb shell am broadcast -a com.ekerins.deepzoom.DEBUG --es cmd snap --es name x
 *   adb shell am broadcast -a com.ekerins.deepzoom.DEBUG --es cmd doubletap --ef x 540 --ef y 1000
 *   adb shell am broadcast -a com.ekerins.deepzoom.DEBUG --es cmd drag --ef x 800 --ef y 1000 --ef dx -500 --ef dy 0
 *   adb shell am broadcast -a com.ekerins.deepzoom.DEBUG --es cmd pinch --ef x 540 --ef y 1000 --ef f 3
 * Screenshots go to /sdcard/Android/data/com.ekerins.deepzoom/files/<name>.png
 */
class DebugHarness : ContentProvider() {
    private var current: Activity? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(): Boolean {
        val app = context!!.applicationContext as Application
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { current = a }
            override fun onActivityPaused(a: Activity) { if (current == a) current = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Log.i("DZHarness", "cmd=${i.getStringExtra("cmd")} activity=$current")
                val a = current ?: return
                val x = i.getFloatExtra("x", 540f)
                val y = i.getFloatExtra("y", 1000f)
                when (i.getStringExtra("cmd")) {
                    "snap" -> snap(a, i.getStringExtra("name") ?: "snap")
                    "glsnap" -> glSnap(a, i.getStringExtra("name") ?: "glsnap", i.getBooleanExtra("async", false))
                    "glstats" -> DebugHooks.viewer?.renderer?.let {
                        Log.i("DZHarness", "on-screen renderer: frames=${it.framesDrawn} textures=${it.textureCount} pending=${it.pendingCount}")
                    }
                    "adjust" -> DebugHooks.viewer?.setAdjustments?.invoke(
                        Adjustments(
                            brightness = i.getFloatExtra("b", 0f), contrast = i.getFloatExtra("c", 1f),
                            gamma = i.getFloatExtra("g", 1f), black = i.getFloatExtra("k", 0f),
                            white = i.getFloatExtra("w", 1f),
                        ),
                    )
                    "doubletap" -> { tap(a, x, y, 0); tap(a, x, y, 120) }
                    "tap" -> tap(a, x, y, 0)
                    "drag" -> drag(a, x, y, i.getFloatExtra("dx", 0f), i.getFloatExtra("dy", 0f))
                    "pinch" -> pinch(a, x, y, i.getFloatExtra("f", 2f))
                    "flick" -> flick(a, x, y, i.getFloatExtra("dx", 0f))
                    "hold" -> hold(a, x, y, i.getFloatExtra("dx", 0f))
                    "lift" -> lift(a)
                    "longdrag" -> longDrag(a, x, y, i.getFloatExtra("dx", 0f), i.getFloatExtra("dy", 0f), i.getLongExtra("hold", 0L))
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(receiver, IntentFilter(ACTION))
        }
        return true
    }

    private fun snap(a: Activity, name: String) {
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(a.window, bmp, { result ->
            Log.i("DZHarness", "PixelCopy result=$result size=${v.width}x${v.height}")
            if (result != PixelCopy.SUCCESS) {
                // The test emulator doesn't composite the screen: draw the views in software instead.
                bmp.eraseColor(android.graphics.Color.BLACK)
                v.draw(android.graphics.Canvas(bmp))
            }
            val f = File(a.getExternalFilesDir(null), "$name.png")
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Log.i("DZHarness", "saved $f")
        }, main)
    }

    /**
     * The viewer draws with OpenGL, which the test emulator never puts on screen, so render the
     * current view off-screen with the same renderer (all tiles loaded), save it as <name>_gl.png,
     * and save <name>.png with the app's other views drawn on top.
     */
    private fun glSnap(a: Activity, name: String, async: Boolean = false) {
        val v = DebugHooks.viewer ?: run { Log.i("DZHarness", "no viewer"); return }
        val p = v.params() ?: return
        val w = p.viewW.toInt()
        val h = p.viewH.toInt()
        Thread {
            val gl = renderOffscreen(v.store, p, w, h, async) { early ->
                File(a.getExternalFilesDir(null), "${name}_early_gl.png").outputStream().use { early.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            if (gl == null) { Log.i("DZHarness", "offscreen render failed"); return@Thread }
            File(a.getExternalFilesDir(null), "${name}_gl.png").outputStream().use { gl.compress(Bitmap.CompressFormat.PNG, 100, it) }
            main.post {
                val dv = a.window.decorView
                val ui = Bitmap.createBitmap(dv.width, dv.height, Bitmap.Config.ARGB_8888)
                ui.eraseColor(android.graphics.Color.BLACK)
                dv.draw(android.graphics.Canvas(ui))
                // Where the window shows plain black (the GL view's area), show the GL picture.
                val loc = IntArray(2)
                val n = dv.width * dv.height
                val up = IntArray(n)
                ui.getPixels(up, 0, dv.width, 0, 0, dv.width, dv.height)
                val gp = IntArray(gl.width * gl.height)
                gl.getPixels(gp, 0, gl.width, 0, 0, gl.width, gl.height)
                for (y in 0 until minOf(dv.height, gl.height)) for (x in 0 until minOf(dv.width, gl.width)) {
                    val i = y * dv.width + x
                    if (up[i] == -0x1000000 || (up[i] ushr 24) == 0) up[i] = gp[y * gl.width + x]
                }
                ui.setPixels(up, 0, dv.width, 0, 0, dv.width, dv.height)
                File(a.getExternalFilesDir(null), "$name.png").outputStream().use { ui.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Log.i("DZHarness", "saved $name.png and ${name}_gl.png ${loc.size}")
            }
        }.start()
    }

    /**
     * async = false: every tile is decoded during the frame. async = true: tiles arrive from the
     * loader threads as on the device (the first frame goes to [early]), and frames are drawn until
     * nothing is left to load.
     */
    private fun renderOffscreen(store: TileStore, p: FrameParams, w: Int, h: Int, async: Boolean, early: (Bitmap) -> Unit): Bitmap? {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return null
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(dpy, attribs, 0, cfgs, 0, 1, num, 0) || num[0] == 0) return null
        val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return null
        var out: Bitmap? = null
        try {
            val r = TileRenderer(store, 512L shl 20, blockingLoads = !async)
            val oldListener = store.listener
            if (async) store.listener = r::onTileLoaded
            r.update(p)
            r.onSurfaceCreated(null, null)
            r.onSurfaceChanged(null, w, h)
            if (async) {
                r.capture(early)
                r.onDrawFrame(null)
                val t0 = System.currentTimeMillis()
                var frames = 1
                while (System.currentTimeMillis() - t0 < 15000) {
                    Thread.sleep(40)
                    r.onDrawFrame(null)
                    frames++
                    if (frames > 4 && r.pendingCount == 0 && store.isIdle()) break
                }
                Log.i("DZHarness", "async render: $frames frames, ${r.textureCount} textures, ${System.currentTimeMillis() - t0} ms")
            }
            r.capture { out = it }
            r.onDrawFrame(null)
            if (async) store.listener = oldListener
        } catch (e: Exception) {
            Log.e("DZHarness", "render failed", e)
        } finally {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, surf)
            EGL14.eglDestroyContext(dpy, ctx)
        }
        return out
    }

    private fun send(a: Activity, action: Int, t0: Long, t: Long, pts: List<Pair<Float, Float>>) {
        val props = Array(pts.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pts.size) { MotionEvent.PointerCoords().apply { x = pts[it].first; y = pts[it].second; pressure = 1f; size = 1f } }
        val e = MotionEvent.obtain(t0, t, action, pts.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        a.window.decorView.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(a: Activity, x: Float, y: Float, delay: Long) {
        main.postDelayed({
            val t0 = SystemClock.uptimeMillis()
            send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf(x to y))
            main.postDelayed({ send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), listOf(x to y)) }, 40)
        }, delay)
    }

    private fun drag(a: Activity, x: Float, y: Float, dx: Float, dy: Float) {
        val t0 = SystemClock.uptimeMillis()
        val steps = 12
        send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf(x to y))
        for (k in 1..steps) {
            main.postDelayed({
                send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), listOf((x + dx * k / steps) to (y + dy * k / steps)))
                if (k == steps) {
                    // Hold still before lifting, so it pans without a fling.
                    main.postDelayed({
                        send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), listOf((x + dx) to (y + dy)))
                        main.postDelayed({ send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), listOf((x + dx) to (y + dy))) }, 150)
                    }, 150)
                }
            }, 30L * k)
        }
    }

    /** A quick sideways flick: short, fast, lifted while still moving. */
    private fun flick(a: Activity, x: Float, y: Float, dx: Float) {
        val t0 = SystemClock.uptimeMillis()
        val steps = 6
        send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf(x to y))
        for (k in 1..steps) {
            main.postDelayed({
                val p = listOf((x + dx * k / steps) to y)
                send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), p)
                if (k == steps) send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), p)
            }, 12L * k)
        }
    }

    /** Long press, then drag by (dx, dy) and lift; with dx = dy = 0 it's a plain long press. Holds for `hold` ms at the end. */
    private fun longDrag(a: Activity, x: Float, y: Float, dx: Float, dy: Float, hold: Long) {
        val t0 = SystemClock.uptimeMillis()
        val steps = 20
        send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf(x to y))
        for (k in 1..steps) {
            main.postDelayed({
                send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), listOf((x + dx * k / steps) to (y + dy * k / steps)))
                if (k == steps) main.postDelayed({
                    send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), listOf((x + dx) to (y + dy)))
                }, 200 + hold)
            }, 900L + 40L * k)
        }
    }

    private var held: Triple<Long, Float, Float>? = null

    /** Drag sideways and keep the finger down (for a screenshot mid-swipe); "lift" ends it. */
    private fun hold(a: Activity, x: Float, y: Float, dx: Float) {
        val t0 = SystemClock.uptimeMillis()
        val steps = 10
        send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf(x to y))
        for (k in 1..steps) {
            main.postDelayed({
                send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), listOf((x + dx * k / steps) to y))
            }, 30L * k)
        }
        held = Triple(t0, x + dx, y)
    }

    private fun lift(a: Activity) {
        val (t0, x, y) = held ?: return
        held = null
        // Hold still first, so the release is slow.
        send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), listOf(x to y))
        main.postDelayed({ send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), listOf(x to y)) }, 150)
    }

    private fun pinch(a: Activity, x: Float, y: Float, f: Float) {
        val t0 = SystemClock.uptimeMillis()
        val r0 = 100f
        val steps = 12
        fun pts(r: Float) = listOf((x - r) to y, (x + r) to y)
        send(a, MotionEvent.ACTION_DOWN, t0, t0, listOf((x - r0) to y))
        send(a, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, t0, pts(r0))
        for (k in 1..steps) {
            main.postDelayed({
                val r = r0 * Math.pow(f.toDouble(), k.toDouble() / steps).toFloat()
                send(a, MotionEvent.ACTION_MOVE, t0, SystemClock.uptimeMillis(), pts(r))
                if (k == steps) {
                    send(a, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, SystemClock.uptimeMillis(), pts(r))
                    send(a, MotionEvent.ACTION_UP, t0, SystemClock.uptimeMillis(), listOf((x - r) to y))
                }
            }, 30L * k)
        }
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        const val ACTION = "com.ekerins.deepzoom.DEBUG"
    }
}
