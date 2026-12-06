package com.ekerins.deepzoom.viewer

/**
 * Lets the debug-build test harness (app/src/debug) reach the open viewer: render it
 * off-screen and change its adjustments. Unused in release builds.
 */
object DebugHooks {
    class Viewer(
        val store: TileStore,
        val renderer: TileRenderer,
        val params: () -> FrameParams?,
        val setAdjustments: (Adjustments) -> Unit,
    )

    @Volatile var viewer: Viewer? = null
}
