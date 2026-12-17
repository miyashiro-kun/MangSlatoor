package com.ian.mangslatoor

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Pill mengambang: bisa digeser dari bagian mana pun, tombol tetap bisa diketuk. */
class Pill(
    context: Context,
    selected: String,
    onMode: (String) -> Unit,
    onPause: () -> Boolean,
    onLine: () -> Boolean,
    onClose: () -> Unit,
    private val onDrag: (Int, Int) -> Unit
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val dynamic = Build.VERSION.SDK_INT >= 31
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES

    private fun tone(id: () -> Int, light: Long, night: Long) =
        if (dynamic) context.getColor(id()) else (if (dark) night else light).toInt()

    // Warna Material 3: surface container, secondary container, dan on-surface
    private val surface = tone({ if (dark) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_50 }, 0xFFF3EDF7, 0xFF211F26)
    private val selectedBg = tone({ if (dark) android.R.color.system_accent2_700 else android.R.color.system_accent2_100 }, 0xFFE8DEF8, 0xFF4A4458)
    private val content = tone({ if (dark) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900 }, 0xFF1D1B20, 0xFFE6E0E9)
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var lineButton: ImageView? = null

    /** Sorot tombol garis selama mode menggaris aktif. */
    fun setLineActive(on: Boolean) { lineButton?.background = if (on) shape(selectedBg) else null }

    private fun dp(v: Int) = (v * d).toInt()
    private fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = 100 * d }

    private fun chip(label: String, click: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        setTextColor(content)
        minWidth = dp(40)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { click() }
        this@Pill.addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)))
    }

    private fun icon(res: Int, label: String, width: Int, click: (ImageView) -> Unit) = ImageView(context).apply {
        setImageResource(res)
        setColorFilter(content)
        contentDescription = label
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(4), dp(10), dp(4), dp(10))
        setOnClickListener { click(this) }
        this@Pill.addView(this, LayoutParams(dp(width), dp(40)))
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = shape(surface).apply { setStroke(dp(1), selectedBg) }
        setPadding(dp(6), dp(4), dp(6), dp(4))
        icon(R.drawable.ic_drag, "Geser", 28) {}
        val chips = mutableMapOf<String, TextView>()
        fun mark(mode: String) = chips.forEach { (key, chip) ->
            chip.background = if (key == mode) shape(selectedBg) else null
        }
        listOf("id" to "ID", "en" to "EN", "romaji" to "Romaji").forEach { (mode, label) ->
            chips[mode] = chip(label) { mark(mode); onMode(mode) }
        }
        mark(selected)
        lineButton = icon(R.drawable.ic_line, "Garis arah baca", 40) { setLineActive(onLine()) }
        icon(R.drawable.ic_pause, "Jeda atau lanjutkan", 40) {
            it.setImageResource(if (onPause()) R.drawable.ic_pause else R.drawable.ic_play)
        }
        icon(R.drawable.ic_close, "Tutup", 40) { onClose() }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            lastX = e.rawX; lastY = e.rawY; dragging = false
        } else if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            val slop = ViewConfiguration.get(context).scaledTouchSlop
            if (abs(e.rawX - lastX) > slop || abs(e.rawY - lastY) > slop) dragging = true
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            onDrag((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt())
            lastX = e.rawX
            lastY = e.rawY
        }
        return true
    }
}
