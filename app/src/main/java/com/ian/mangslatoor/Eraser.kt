package com.ian.mangslatoor

import android.graphics.*
import android.text.*
import kotlin.math.*

/** Balon yang sudah dihapus teks aslinya. [base] masih kosong, teks terjemahan digambar lewat [render]. */
class Erased(val rect: Rect, val base: Bitmap, val area: Rect, val light: Boolean)

/** Skala teks terkecil yang boleh dipilih pengguna (1.0 = ukuran terbesar yang masih muat). */
const val MIN_SCALE = 0.4f

private fun lum(c: Int) = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10

/**
 * Hapus teks asli di dalam balon. Terjemahan ditulis kemudian oleh [render].
 * [siblings]: kotak huruf bagian lain dari balon bertingkat yang sama. Kalau ada, area tulis hanya
 * dipetak sebesar kotak milik huruf ini (tidak menembus sudut atau garis balon, tidak menimpa saudaranya).
 */
fun redraw(src: Bitmap, raw: Rect, density: Float, siblings: List<Rect> = emptyList()): Erased? {
    val box = Rect(raw)
    if (!box.intersect(0, 0, src.width, src.height)) return null
    // Warna kertas = piksel terang yang umum di area teks
    val samples = mutableListOf<Int>()
    for (y in box.top until box.bottom step 3)
        for (x in box.left until box.right step 3) samples.add(src.getPixel(x, y))
    if (samples.isEmpty()) return null
    val paper = samples.sortedBy { lum(it) }[samples.size * 3 / 4]

    val pad = max(max(box.width(), box.height()), 40)
    val win = Rect(box).apply { inset(-pad, -pad); intersect(0, 0, src.width, src.height) }
    val w = win.width()
    val h = win.height()
    val px = IntArray(w * h)
    src.getPixels(px, 0, w, win.left, win.top, w, h)
    val inner = Rect(box).apply { offset(-win.left, -win.top) }

    val white = BooleanArray(w * h) { abs(lum(px[it]) - lum(paper)) < 45 }
    val r = 2
    // "Padat" = tidak menempel garis, agar isian tidak lolos lewat celah kecil di garis balon
    fun solid(i: Int): Boolean {
        val x = i % w
        val y = i / w
        return x >= r && x < w - r && y >= r && y < h - r &&
            white[i] && white[i - r] && white[i + r] && white[i - r * w] && white[i + r * w]
    }
    fun around(i: Int, f: (Int) -> Unit) {
        if (i % w > 0) f(i - 1)
        if (i % w < w - 1) f(i + 1)
        if (i >= w) f(i - w)
        if (i < w * (h - 1)) f(i + w)
    }
    val seen = BooleanArray(w * h)
    val queue = IntArray(w * h)
    var tail = 0
    fun add(i: Int) { seen[i] = true; queue[tail++] = i }
    for (y in inner.top until inner.bottom) for (x in inner.left until inner.right) {
        val i = y * w + x
        if (solid(i)) add(i)
    }
    var head = 0
    while (head < tail) around(queue[head++]) { if (!seen[it] && solid(it)) add(it) }
    // Kembalikan tepi yang tadi dikikis
    var from = 0
    repeat(r + 1) {
        val to = tail
        for (k in from until to) around(queue[k]) { if (!seen[it] && white[it]) add(it) }
        from = to
    }

    val left = IntArray(h) { w }
    val right = IntArray(h) { -1 }
    val top = IntArray(w) { h }
    val bottom = IntArray(w) { -1 }
    var edge = 0
    val bounds = Rect(inner)
    for (k in 0 until tail) {
        val x = queue[k] % w
        val y = queue[k] / w
        left[y] = min(left[y], x); right[y] = max(right[y], x)
        top[x] = min(top[x], y); bottom[x] = max(bottom[x], y)
        bounds.union(x, y, x + 1, y + 1)
        if (x <= r || y <= r || x >= w - 1 - r || y >= h - 1 - r) edge++
    }
    val leaked = tail == 0 || edge > (w + h) / 10
    val area: Rect
    if (leaked) {
        val extra = max(0, (40 * density).toInt() - inner.width()) / 2 + 2
        area = Rect(inner).apply { inset(-extra, -2); intersect(0, 0, w, h) }
        bounds.set(area)
    } else {
        area = Rect(bounds).apply { inset((width() * 0.12f).toInt(), (height() * 0.12f).toInt()) }
    }

    // Yang bisa dicapai dari tepi jendela berarti di luar balon. Sisanya isi balon dan huruf.
    val outside = BooleanArray(w * h)
    val stack = IntArray(w * h)
    var n = 0
    fun mark(i: Int) { if (!seen[i] && !outside[i]) { outside[i] = true; stack[n++] = i } }
    for (x in 0 until w) { mark(x); mark((h - 1) * w + x) }
    for (y in 0 until h) { mark(y * w); mark(y * w + w - 1) }
    while (n > 0) around(stack[--n]) { mark(it) }

    // Balon bertingkat: perbesar persegi dari kotak huruf sampai mentok garis balon atau kotak saudara
    var cell: Rect? = null
    if (!leaked && siblings.isNotEmpty()) {
        val gap = max(4, min(inner.width(), inner.height()) / 8)
        val blocked = siblings.map { Rect(it).apply { offset(-win.left, -win.top); inset(-gap, -gap) } }
        fun free(r: Rect): Boolean {
            if (r.left < 0 || r.top < 0 || r.right > w || r.bottom > h) return false
            if (blocked.any { Rect.intersects(it, r) }) return false
            for (y in r.top until r.bottom) for (x in r.left until r.right) if (outside[y * w + x]) return false
            return true
        }
        val g = Rect(inner)
        val step = 2
        var moved = true
        while (moved) {
            moved = false
            if (free(Rect(g.left - step, g.top, g.left, g.bottom))) { g.left -= step; moved = true }
            if (free(Rect(g.right, g.top, g.right + step, g.bottom))) { g.right += step; moved = true }
            if (free(Rect(g.left, g.top - step, g.right, g.top))) { g.top -= step; moved = true }
            if (free(Rect(g.left, g.bottom, g.right, g.bottom + step))) { g.bottom += step; moved = true }
        }
        cell = g
        bounds.set(g)
        area.set(g)
        area.inset(max(3, (g.width() * 0.08f).toInt()), max(3, (g.height() * 0.08f).toInt()))
    }

    val out = IntArray(w * h)
    val fill = paper or (0xFF shl 24)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        val paint = if (cell != null) cell.contains(x, y)
            else if (leaked) area.contains(x, y)
            else !outside[i] || (inner.contains(x, y) && x in left[y]..right[y] && y in top[x]..bottom[x])
        if (paint) out[i] = fill
    }
    val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    image.setPixels(out, 0, w, 0, 0, w, h)

    val used = Bitmap.createBitmap(image, bounds.left, bounds.top, bounds.width(), bounds.height())
    val local = Rect(area).apply { offset(-bounds.left, -bounds.top) }
    return Erased(Rect(bounds).apply { offset(win.left, win.top) }, used, local, lum(paper) > 128)
}

private fun textPaint(light: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = if (light) Color.BLACK else Color.WHITE
    typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
}

private fun layoutOf(text: String, tp: TextPaint, width: Int) =
    StaticLayout.Builder.obtain(text, 0, text.length, tp, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setLineSpacing(0f, 0.92f)
        .build()

private fun fits(text: String, tp: TextPaint, size: Float, area: Rect): Boolean {
    tp.textSize = size
    val width = max(area.width(), 1)
    if (text.split(" ").any { tp.measureText(it) > width }) return false
    return layoutOf(text, tp, width).height <= area.height()
}

/** Ukuran huruf terbesar yang masih muat di area (dicari dengan bagi dua). */
private fun fitSize(text: String, tp: TextPaint, area: Rect, density: Float): Float {
    var lo = 4 * density
    var hi = 18 * density
    if (fits(text, tp, hi, area)) return hi
    if (!fits(text, tp, lo, area)) return lo
    repeat(8) {
        val mid = (lo + hi) / 2
        if (fits(text, tp, mid, area)) lo = mid else hi = mid
    }
    return lo
}

/** Gambar terjemahan di atas balon kosong. [scale] 1.0 = terbesar yang muat, lebih kecil = huruf diperkecil. */
fun render(e: Erased, text: String, scale: Float, density: Float): Bitmap {
    val out = e.base.copy(Bitmap.Config.ARGB_8888, true)
    val tp = textPaint(e.light)
    tp.textSize = fitSize(text, tp, e.area, density) * scale.coerceIn(MIN_SCALE, 1f)
    val layout = layoutOf(text, tp, max(e.area.width(), 1))
    Canvas(out).apply {
        translate(e.area.left.toFloat(), e.area.exactCenterY() - layout.height / 2f)
        layout.draw(this)
    }
    return out
}
