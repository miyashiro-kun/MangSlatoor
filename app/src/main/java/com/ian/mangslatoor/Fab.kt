package com.ian.mangslatoor

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * FAB fluid. Satu tombol bulat yang bisa digeser. Saat diketuk, tombol-tombol aksi "menetes"
 * keluar membentuk busur melingkar dan tersambung ke FAB lewat leher cairan (metaball).
 * Busur selalu menghadap ke tengah layar, jadi tidak ada tombol yang keluar dari layar.
 *
 * Jendela FAB tidak pernah berubah ukuran atau posisi (perubahan jendela dianimasikan sistem dan
 * membuat FAB melompat). Saat menu terbuka, jendela kedua dipasang di atasnya dan dilepas lagi saat tertutup.
 */
class Fab(
    context: Context,
    private val wm: WindowManager,
    private val lp: WindowManager.LayoutParams,
    private val makeLp: (Int, Int, Int, Int) -> WindowManager.LayoutParams,
    selected: String,
    private val onMode: (String) -> Unit,
    private val onPause: () -> Boolean,
    private val onLine: () -> Boolean,
    private val onClose: () -> Unit,
    private val onDrag: (Int, Int) -> Unit,
    private val onChanged: () -> Unit
) : View(context) {
    companion object {
        /** Ukuran jendela saat menu tertutup (dp). */
        const val WINDOW_DP = 64
        private const val STAGGER = 0.35f
        private const val HANDLE = 2.4f
        private val PI_F = Math.PI.toFloat()
    }

    private class Item(val label: String?, var icon: Int) {
        var active = false
        var textSize = 0f
        var angle = 0.0
        var x = 0f
        var y = 0f
        var r = 0f
        var p = 0f
        var tap: () -> Unit = {}
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val dynamic = Build.VERSION.SDK_INT >= 31
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES

    private fun tone(id: () -> Int, light: Long, night: Long) =
        if (dynamic) context.getColor(id()) else (if (dark) night else light).toInt()

    // Selalu hitam dengan ikon putih; aksen terang untuk status aktif
    private val fillColor = 0xFF000000.toInt()
    private val onFill = 0xFFFFFFFF.toInt()
    private val accent = if (dynamic) context.getColor(android.R.color.system_accent1_200) else 0xFFD0BCFF.toInt()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor; style = Paint.Style.FILL }
    // Garis tepi tipis di sekeliling gabungan bentuk, supaya tetap kelihatan di atas halaman gelap
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        alpha = 90
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = dp(3f)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2f) }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val rMain = dp(28f)
    private val rSat = dp(22f)
    private val baseRadius = dp(88f)
    private val reach = dp(64f)

    private val items = mutableListOf<Item>()
    private val modeItems = mutableMapOf<String, Item>()
    private lateinit var lineItem: Item
    private lateinit var pauseItem: Item
    private var paused = false

    private var expanded = false
    private var closing = false
    private var t = 0f
    private var anim: ValueAnimator? = null
    private var radius = baseRadius
    private val extent = RectF()
    private var menu: Menu? = null
    private var menuLp: WindowManager.LayoutParams? = null
    private var pivotX = 0f
    private var pivotY = 0f

    private val overshoot = OvershootInterpolator(1.7f)
    private val decel = DecelerateInterpolator()
    private val neck = Path()
    private val drawables = HashMap<Int, Drawable>()

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    init {
        contentDescription = "Menu penerjemah"

        listOf("id" to "ID", "en" to "EN", "romaji" to "Romaji").forEach { (key, label) ->
            val item = Item(label, 0)
            item.textSize = fitText(label)
            item.active = key == selected
            item.tap = {
                modeItems.forEach { (k, v) -> v.active = k == key }
                onMode(key)
                collapse()
            }
            modeItems[key] = item
            items.add(item)
        }
        lineItem = Item(null, R.drawable.ic_line).also {
            it.tap = { it.active = onLine(); collapse() }
            items.add(it)
        }
        pauseItem = Item(null, R.drawable.ic_pause).also {
            it.tap = {
                val running = onPause()
                paused = !running
                it.icon = if (running) R.drawable.ic_pause else R.drawable.ic_play
                collapse()
            }
            items.add(it)
        }
        Item(null, R.drawable.ic_power).also {
            it.tap = { onClose() }
            items.add(it)
        }
    }

    /** Sorot tombol garis selama mode menggaris aktif. */
    fun setLineActive(on: Boolean) { lineItem.active = on; invalidate() }

    /** Area layar yang sedang dipakai FAB (termasuk tombol aksi saat menu terbuka). */
    fun screenRect(): Rect {
        val m = menuLp
        if (!expanded || m == null) return Rect(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height)
        val cx = m.x + pivotX
        val cy = m.y + pivotY
        return Rect(
            (cx + extent.left).toInt(), (cy + extent.top).toInt(),
            ceil(cx + extent.right).toInt(), ceil(cy + extent.bottom).toInt()
        )
    }

    private fun fitText(label: String): Float {
        var s = dp(14f)
        text.textSize = s
        while (text.measureText(label) > rSat * 1.7f && s > dp(8f)) { s -= dp(0.5f); text.textSize = s }
        return s
    }

    // ---- Tata letak busur ----

    private fun layoutArc() {
        val s = wm.maximumWindowMetrics.bounds
        val cx = lp.x + lp.width / 2f
        val cy = lp.y + lp.height / 2f
        val m = rSat + dp(10f)
        val area = RectF(m, m + dp(24f), s.width() - m, s.height() - m - dp(16f))
        val toward = atan2(s.height() / 2f - cy, s.width() / 2f - cx).toDouble()
        val n = items.size
        val minChord = 2 * rSat + dp(8f)

        fun stepFor(r: Float) = 2 * asin((minChord / (2 * r)).toDouble().coerceAtMost(1.0))
        fun fits(r: Float, start: Double, step: Double) = (0 until n).all { i ->
            val a = start + step * i
            val x = cx + r * cos(a).toFloat()
            val y = cy + r * sin(a).toFloat()
            x >= area.left && x <= area.right && y >= area.top && y <= area.bottom
        }

        var chosenR = baseRadius
        var chosenStart = toward - stepFor(baseRadius) * (n - 1) / 2
        var chosenStep = stepFor(baseRadius)
        search@ for (k in floatArrayOf(1f, 1.2f, 1.45f, 1.75f, 2.1f)) {
            val r = baseRadius * k
            val step = stepFor(r)
            val span = step * (n - 1)
            var off = 0.0
            while (off <= Math.PI) {
                for (sign in intArrayOf(1, -1)) {
                    if (off == 0.0 && sign == -1) continue
                    val start = toward - span / 2 + sign * off
                    if (fits(r, start, step)) {
                        chosenR = r; chosenStart = start; chosenStep = step
                        break@search
                    }
                }
                off += Math.toRadians(4.0)
            }
        }

        radius = chosenR
        extent.set(-rMain, -rMain, rMain, rMain)
        items.forEachIndexed { i, item ->
            item.angle = chosenStart + chosenStep * i
            val x = radius * cos(item.angle).toFloat()
            val y = radius * sin(item.angle).toFloat()
            extent.union(x - rSat, y - rSat, x + rSat, y + rSat)
        }
    }

    // ---- Buka / tutup ----

    private fun animate(ms: Long, done: () -> Unit) {
        anim?.cancel()
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = ms
        a.interpolator = LinearInterpolator()
        a.addUpdateListener { t = it.animatedValue as Float; menu?.invalidate() }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) { if (!cancelled) done() }
        })
        anim = a
        a.start()
    }

    private fun expand() {
        if (expanded && !closing) return
        if (menu == null) {
            layoutArc()
            val screen = wm.maximumWindowMetrics.bounds
            val cx = lp.x + lp.width / 2
            val cy = lp.y + lp.height / 2
            val size = min((2 * (radius * 1.14f + rSat + dp(8f))).toInt(), min(screen.width(), screen.height()))
            // Jendela menu selalu di dalam layar; pusat FAB dihitung ulang di dalamnya
            val wx = (cx - size / 2).coerceIn(0, max(0, screen.width() - size))
            val wy = (cy - size / 2).coerceIn(0, max(0, screen.height() - size))
            pivotX = (cx - wx).toFloat()
            pivotY = (cy - wy).toFloat()
            val mlp = makeLp(size, size, wx, wy)
            // Sentuhan di luar jendela menu menutup menu
            mlp.flags = mlp.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            val m = Menu()
            menu = m
            menuLp = mlp
            wm.addView(m, mlp)
        }
        expanded = true
        closing = false
        t = 0f
        animate(520L) { t = 1f; menu?.invalidate() }
        invalidate()
        onChanged()
    }

    private fun collapse() {
        if (!expanded || closing) return
        closing = true
        t = 0f
        animate(320L) {
            expanded = false
            closing = false
            t = 0f
            removeMenu()
            invalidate()
            onChanged()
        }
    }

    private fun removeMenu() {
        val m = menu ?: return
        menu = null
        menuLp = null
        try { wm.removeView(m) } catch (_: IllegalArgumentException) {}
    }

    override fun onDetachedFromWindow() {
        // Dilepas (mis. dipasang ulang di atas lapisan gambar): tutup menu seketika
        anim?.cancel()
        anim = null
        expanded = false
        closing = false
        t = 0f
        val m = menu
        menu = null
        menuLp = null
        if (m != null) Handler(Looper.getMainLooper()).post {
            try { wm.removeView(m) } catch (_: IllegalArgumentException) {}
        }
        super.onDetachedFromWindow()
    }

    // ---- Sentuhan ----

    private fun menuTap(x: Float, y: Float) {
        if (closing) return
        val hit = items.firstOrNull { it.p > 0.6f && hypot(x - it.x, y - it.y) <= max(it.r, dp(24f)) }
        if (hit != null) hit.tap() else collapse()
    }

    /** Jendela menu: tombol aksi dan leher cairan. */
    private inner class Menu : View(this@Fab.context) {
        override fun onDraw(c: Canvas) = render(c, pivotX, pivotY, true)

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_UP -> menuTap(e.x, e.y)
                MotionEvent.ACTION_OUTSIDE -> { collapse(); return false }
            }
            return true
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                lastX = downX; lastY = downY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && !expanded && (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop)) dragging = true
                if (dragging) {
                    onDrag((e.rawX - lastX).toInt(), (e.rawY - lastY).toInt())
                    lastX = e.rawX; lastY = e.rawY
                }
            }
            MotionEvent.ACTION_UP -> if (!dragging) expand()
        }
        return true
    }

    // ---- Gambar ----

    private fun pose(mx: Float, my: Float) {
        val n = items.size
        items.forEachIndexed { i, item ->
            val p = when {
                !expanded -> 0f
                !closing -> overshoot.getInterpolation(((t - STAGGER * i / (n - 1)) / (1 - STAGGER)).coerceIn(0f, 1f))
                else -> {
                    val l = ((t - STAGGER * (n - 1 - i) / (n - 1)) / (1 - STAGGER)).coerceIn(0f, 1f)
                    1f - l * l * (3 - 2 * l)
                }
            }
            item.p = p
            item.x = mx + radius * p * cos(item.angle).toFloat()
            item.y = my + radius * p * sin(item.angle).toFloat()
            item.r = rSat * (0.55f + 0.45f * p.coerceIn(0f, 1f))
        }
    }

    private fun openness() = when {
        !expanded -> 0f
        !closing -> decel.getInterpolation(t)
        else -> 1f - decel.getInterpolation(t)
    }

    /**
     * Leher cairan antara dua lingkaran (metaball). Selama jarak masih dalam jangkauan, kedua
     * lingkaran tersambung; makin jauh makin tipis sampai putus.
     */
    private fun joint(c: Canvas, ax: Float, ay: Float, ar: Float, bx: Float, by: Float, br: Float, paint: Paint) {
        val dx = bx - ax
        val dy = by - ay
        val dist = hypot(dx, dy)
        if (dist <= abs(ar - br) + 0.5f) return
        val sum = ar + br
        val fall = if (dist <= sum) 1f else (1f - (dist - sum) / reach).coerceIn(0f, 1f)
        if (fall <= 0f) return
        val v = 0.5f * fall
        val u1: Float
        val u2: Float
        if (dist < sum) {
            u1 = acos(((ar * ar + dist * dist - br * br) / (2 * ar * dist)).coerceIn(-1f, 1f))
            u2 = acos(((br * br + dist * dist - ar * ar) / (2 * br * dist)).coerceIn(-1f, 1f))
        } else { u1 = 0f; u2 = 0f }
        val base = atan2(dy, dx)
        val spread = acos(((ar - br) / dist).coerceIn(-1f, 1f))
        val a1 = base + u1 + (spread - u1) * v
        val a2 = base - u1 - (spread - u1) * v
        val a3 = base + PI_F - u2 - (PI_F - u2 - spread) * v
        val a4 = base - PI_F + u2 + (PI_F - u2 - spread) * v
        val p1ax = ax + ar * cos(a1); val p1ay = ay + ar * sin(a1)
        val p1bx = ax + ar * cos(a2); val p1by = ay + ar * sin(a2)
        val p2ax = bx + br * cos(a3); val p2ay = by + br * sin(a3)
        val p2bx = bx + br * cos(a4); val p2by = by + br * sin(a4)
        var h = min(v * HANDLE, hypot(p1ax - p2ax, p1ay - p2ay) / sum)
        h *= min(1f, dist * 2 / sum)
        val r1 = ar * h
        val r2 = br * h
        val q = PI_F / 2
        neck.rewind()
        neck.moveTo(p1ax, p1ay)
        neck.cubicTo(
            p1ax + r1 * cos(a1 - q), p1ay + r1 * sin(a1 - q),
            p2ax + r2 * cos(a3 + q), p2ay + r2 * sin(a3 + q),
            p2ax, p2ay
        )
        neck.lineTo(p2bx, p2by)
        neck.cubicTo(
            p2bx + r2 * cos(a4 - q), p2by + r2 * sin(a4 - q),
            p1bx + r1 * cos(a2 + q), p1by + r1 * sin(a2 + q),
            p1bx, p1by
        )
        neck.close()
        c.drawPath(neck, paint)
    }

    private fun glyph(c: Canvas, res: Int, x: Float, y: Float, size: Float, color: Int, alpha: Int) {
        val dr = drawables.getOrPut(res) { context.getDrawable(res)!!.mutate() }
        dr.setTint(color)
        dr.alpha = alpha
        val h = (size / 2).toInt()
        dr.setBounds((x - h).toInt(), (y - h).toInt(), (x + h).toInt(), (y + h).toInt())
        dr.draw(c)
    }

    override fun onDraw(c: Canvas) = render(c, width / 2f, height / 2f, false)

    /** [full] = gambar lengkap (jendela menu); kalau tidak, hanya FAB-nya (jendela FAB, selalu dalam keadaan tertutup). */
    private fun render(c: Canvas, mx: Float, my: Float, full: Boolean) {
        if (full) pose(mx, my)

        // Lapis pertama: garis tepi. Lapis kedua: isi. Hasilnya garis tepi hanya di sisi luar gabungan bentuk.
        for (pass in 0..1) {
            val paint = if (pass == 0) outline else fill
            c.drawCircle(mx, my, rMain, paint)
            if (full) items.forEach {
                if (it.p > 0f) {
                    c.drawCircle(it.x, it.y, it.r, paint)
                    joint(c, mx, my, rMain, it.x, it.y, it.r, paint)
                }
            }
        }

        // Ikon FAB: "+" berputar jadi "×" saat menu terbuka
        val open = if (full) openness() else 0f
        c.save()
        c.rotate(45f * open, mx, my)
        glyph(c, R.drawable.ic_add, mx, my, dp(26f), onFill, 255)
        c.restore()

        // Lencana jeda di pojok FAB
        if (paused && open < 1f && (full || !expanded)) {
            val a = ((1f - open) * 255).toInt()
            val bx = mx + rMain * 0.72f
            val by = my - rMain * 0.72f
            badge.color = fillColor; badge.alpha = a
            c.drawCircle(bx, by, dp(10.5f), badge)
            badge.color = accent; badge.alpha = a
            c.drawCircle(bx, by, dp(9f), badge)
            glyph(c, R.drawable.ic_pause, bx, by, dp(12f), fillColor, a)
        }

        if (!full) return
        items.forEach { item ->
            if (item.p <= 0.55f) return@forEach
            val alpha = (((item.p - 0.55f) / 0.45f).coerceIn(0f, 1f) * 255).toInt()
            val tint = if (item.active) accent else onFill
            if (item.active) {
                ring.color = accent
                ring.alpha = alpha
                c.drawCircle(item.x, item.y, item.r - dp(4f), ring)
            }
            val label = item.label
            if (label != null) {
                text.textSize = item.textSize
                text.color = tint
                text.alpha = alpha
                c.drawText(label, item.x, item.y - (text.descent() + text.ascent()) / 2, text)
            } else glyph(c, item.icon, item.x, item.y, dp(22f), tint, alpha)
        }
    }
}
