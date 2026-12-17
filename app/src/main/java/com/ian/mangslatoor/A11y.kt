package com.ian.mangslatoor

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** Hanya menjadi "pemilik" overlay, tidak membaca isi aplikasi lain. */
class A11y : AccessibilityService() {
    companion object { @Volatile var instance: A11y? = null }
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
}
