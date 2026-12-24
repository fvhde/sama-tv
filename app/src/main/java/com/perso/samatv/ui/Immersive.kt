package com.perso.samatv.ui

import android.app.Activity
import android.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Full screen like a TV app: on phones, hides the status and navigation bars (swipe to show them).
 * With [statusBar], the status bar stays; the screens then keep below it with its inset.
 */
fun Activity.goImmersive(statusBar: Boolean = false) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (statusBar) {
            // White icons over the app's dark background.
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            isAppearanceLightStatusBars = false
            hide(WindowInsetsCompat.Type.navigationBars())
            show(WindowInsetsCompat.Type.statusBars())
        } else {
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
