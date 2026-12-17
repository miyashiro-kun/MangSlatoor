package com.ian.mangslatoor

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.RoundedCorner

/** Radius sudut (dp): pilihan pengguna, kalau belum ada pakai data dari HP. */
fun cornerRadius(c: Context): Float {
    val saved = c.getSharedPreferences("s", Context.MODE_PRIVATE).getFloat("radius", -1f)
    if (saved >= 0f) return saved
    if (Build.VERSION.SDK_INT >= 31) {
        val corner = c.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY).getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
        if (corner != null) return corner.radius / c.resources.displayMetrics.density
    }
    return 24f
}
