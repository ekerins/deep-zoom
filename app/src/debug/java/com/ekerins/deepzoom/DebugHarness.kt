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
                    "doubletap" -> { tap(a, x, y, 0); tap(a, x, y, 120) }
                    "tap" -> tap(a, x, y, 0)
                    "drag" -> drag(a, x, y, i.getFloatExtra("dx", 0f), i.getFloatExtra("dy", 0f))
                    "pinch" -> pinch(a, x, y, i.getFloatExtra("f", 2f))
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
