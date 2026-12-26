package com.vlogcam.app

import android.app.Activity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * While filming the navigation bar is hidden, so one accidental swipe up only shows the bar.
 * Leaving the app then takes a second swipe.
 */
fun Activity.guardSwipe(on: Boolean) {
    val bars = WindowCompat.getInsetsController(window, window.decorView)
    if (on) {
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.navigationBars())
    } else bars.show(WindowInsetsCompat.Type.navigationBars())
}
