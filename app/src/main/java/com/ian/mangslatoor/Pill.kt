package com.ian.mangslatoor

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Pill mengambang: bisa digeser dari bagian mana pun, tombol tetap bisa diketuk. */
class Pill(
    context: Context,
    selected: String,
    onMode: (String) -> Unit,
    onPause: () -> Boolean,
    onClose: () -> Unit,
    private val onDrag: (Int, Int) -> Unit
) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val dynamic = Build.VERSION.SDK_INT >= 31
    private val surface = if (dynamic) context.getColor(android.R.color.system_accent1_100) else Color.rgb(234, 221, 255)
    private val strong = if (dynamic) context.getColor(android.R.color.system_accent1_700) else Color.rgb(79, 55, 139)
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private fun shape(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = 100 * d }

    private fun item(label: String, click: (TextView) -> Unit) = TextView(context).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(strong)
        minWidth = (44 * d).toInt()
        minHeight = (44 * d).toInt()
        setPadding((8 * d).toInt(), 0, (8 * d).toInt(), 0)
        setOnClickListener { click(this) }
        this@Pill.addView(this)
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = shape(surface)
        setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        item("⠿") {}
        val chips = mutableMapOf<String, TextView>()
        fun mark(mode: String) = chips.forEach { (key, chip) ->
            chip.background = if (key == mode) shape(strong) else null
            chip.setTextColor(if (key == mode) surface else strong)
        }
        listOf("id" to "ID", "en" to "EN", "romaji" to "Romaji").forEach { (mode, label) ->
            chips[mode] = item(label) { mark(mode); onMode(mode) }
        }
        mark(selected)
        item("⏸") { it.text = if (onPause()) "⏸" else "▶" }
        item("✕") { onClose() }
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
