package com.ian.mangslatoor

import android.graphics.*
import android.text.*
import kotlin.math.*

class Erased(val rect: Rect, val image: Bitmap)

private fun lum(c: Int) = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10

/** Hapus teks asli di dalam balon, lalu tulis terjemahannya di bitmap yang sama. */
fun redraw(src: Bitmap, raw: Rect, text: String, density: Float): Erased? {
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
        area = Rect(bounds).apply { inset((width() * 0.16f).toInt(), (height() * 0.14f).toInt()) }
    }

    // Yang bisa dicapai dari tepi jendela berarti di luar balon. Sisanya isi balon dan huruf.
    val outside = BooleanArray(w * h)
    val stack = IntArray(w * h)
    var n = 0
    fun mark(i: Int) { if (!seen[i] && !outside[i]) { outside[i] = true; stack[n++] = i } }
    for (x in 0 until w) { mark(x); mark((h - 1) * w + x) }
    for (y in 0 until h) { mark(y * w); mark(y * w + w - 1) }
    while (n > 0) around(stack[--n]) { mark(it) }

    val out = IntArray(w * h)
    val fill = paper or (0xFF shl 24)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        val paint = if (leaked) area.contains(x, y)
            else !outside[i] || (inner.contains(x, y) && x in left[y]..right[y] && y in top[x]..bottom[x])
        if (paint) out[i] = fill
    }
    val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    image.setPixels(out, 0, w, 0, 0, w, h)

    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    tp.color = if (lum(paper) > 128) Color.BLACK else Color.WHITE
    tp.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val width = max(area.width(), 1)
    var size = 18 * density
    var layout: StaticLayout
    do {
        tp.textSize = size
        layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        size -= 1f
        val tooWide = text.split(" ").any { tp.measureText(it) > width }
    } while ((layout.height > area.height() || tooWide) && size > 7 * density)
    Canvas(image).apply {
        translate(area.left.toFloat(), area.exactCenterY() - layout.height / 2f)
        layout.draw(this)
    }
    val used = Bitmap.createBitmap(image, bounds.left, bounds.top, bounds.width(), bounds.height())
    return Erased(Rect(bounds).apply { offset(win.left, win.top) }, used)
}
