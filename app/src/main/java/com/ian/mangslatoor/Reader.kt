package com.ian.mangslatoor

import android.graphics.Rect
import android.icu.text.Transliterator
import com.atilika.kuromoji.ipadic.Tokenizer
import com.google.mlkit.vision.text.Text
import kotlin.math.*

/** [siblings]: kotak huruf bagian lain dari balon yang sama (balon bertingkat dipecah jadi beberapa terjemahan). */
class Bubble(val box: Rect, val text: String, val vertical: Boolean, var siblings: List<Rect> = emptyList())

/** Koreksi dari pengguna: huruf di area ini dibaca vertikal (kolom) atau horizontal (baris). */
class Hint(val area: Rect, val vertical: Boolean)

private class Glyph(val t: String, val r: Rect) {
    val size = max(r.width(), r.height())
}

private val japanese = Regex("[\\u3040-\\u30ff\\u3400-\\u9fff]")
private val kana = Regex("[\\u3040-\\u30ff]+")

fun readBubbles(result: Text, hints: List<Hint> = emptyList()): List<Bubble> {
    val all = result.textBlocks.flatMap { it.lines }.flatMap { it.elements }.flatMap { it.symbols }
        .mapNotNull { s -> s.boundingBox?.let { Glyph(s.text, it) } }
    // Furigana: kana kecil di sisi kanan huruf yang jauh lebih besar
    val ruby = all.filter { g ->
        kana.matches(g.t) && all.any { b ->
            g.size < b.size * 0.65f && g.r.centerX() > b.r.right &&
                g.r.left - b.r.right < b.size / 2 && g.r.centerY() in b.r.top..b.r.bottom
        }
    }.toSet()

    // Huruf yang berdekatan dianggap satu balon
    var groups = listOf<List<Glyph>>()
    for (g in all.filter { it !in ruby }) {
        val pad = (g.size * 0.8f).toInt()
        val reach = Rect(g.r).apply { inset(-pad, -pad) }
        val (near, far) = groups.partition { gr -> gr.any { Rect.intersects(reach, it.r) } }
        groups = far.plusElement(near.flatten() + g)
    }

    val out = mutableListOf<Bubble>()
    for (group in groups) {
        // Koreksi pengguna hanya berlaku untuk huruf di dalam areanya
        var parts = listOf(Part(group, null))
        for (h in hints) parts = parts.flatMap { part ->
            if (part.forced != null) listOf(part) else {
                val (inside, rest) = part.glyphs.partition { h.area.contains(it.r.centerX(), it.r.centerY()) }
                listOfNotNull(
                    inside.takeIf { it.isNotEmpty() }?.let { Part(it, h.vertical) },
                    rest.takeIf { it.isNotEmpty() }?.let { Part(it, null) }
                )
            }
        }
        val made = parts.flatMap { segments(it.glyphs, it.forced, ruby) }
        made.forEach { b -> b.siblings = made.filter { it !== b }.map { Rect(it.box) } }
        out.addAll(made)
    }
    return out
}

private class Part(val glyphs: List<Glyph>, val forced: Boolean?)

/**
 * Satu kelompok huruf jadi satu atau lebih terjemahan. Balon bertingkat (dua kotak yang bergeser)
 * dikenali dari kolom/baris yang tidak bertumpuk dengan sebelumnya, lalu dipecah per kotak.
 */
private fun segments(gr: List<Glyph>, forced: Boolean?, ruby: Set<Glyph>): List<Bubble> {
    val size = gr.maxOf { it.size }
    // Vertikal jika tetangga terdekat kebanyakan ada di atas/bawah
    val votes = gr.count { a ->
        val n = gr.filter { it !== a }.minByOrNull {
            hypot((it.r.centerX() - a.r.centerX()).toFloat(), (it.r.centerY() - a.r.centerY()).toFloat())
        }
        n != null && abs(n.r.centerY() - a.r.centerY()) > abs(n.r.centerX() - a.r.centerX())
    }
    val vertical = forced ?: (votes * 2 >= gr.size)
    // Kolom dibaca dari kanan ke kiri
    fun across(g: Glyph) = if (vertical) -g.r.centerX() else g.r.centerY()
    fun from(g: Glyph) = if (vertical) g.r.top else g.r.left
    fun to(g: Glyph) = if (vertical) g.r.bottom else g.r.right
    val lines = mutableListOf<MutableList<Glyph>>()
    for (g in gr.sortedBy { across(it) }) {
        val last = lines.lastOrNull()
        // Satu baris/kolom: sejajar dan menyambung (tidak ada celah besar searah tulisan)
        val sameLine = last != null && across(g) - across(last.first()) <= size * 0.6f &&
            max(from(g) - last.maxOf { to(it) }, last.minOf { from(it) } - to(g)) <= size * 1.5f
        if (sameLine) last!!.add(g) else lines.add(mutableListOf(g))
    }

    // Pecah kalau kolom/baris berikutnya hampir tidak bertumpuk dengan yang sebelumnya
    val segs = mutableListOf<MutableList<List<Glyph>>>()
    var lo = 0
    var hi = 0
    for (line in lines) {
        val a = line.minOf { from(it) }
        val b = line.maxOf { to(it) }
        if (segs.isEmpty() || min(b, hi) - max(a, lo) < 0.25f * min(b - a, hi - lo)) {
            segs.add(mutableListOf(line)); lo = a; hi = b
        } else {
            segs.last().add(line); lo = min(lo, a); hi = max(hi, b)
        }
    }

    return segs.mapNotNull { seg ->
        val glyphs = seg.flatten()
        val box = Rect(glyphs[0].r)
        glyphs.forEach { box.union(it.r) }
        val text = seg.joinToString("") { line ->
            line.sortedBy { if (vertical) it.r.top else it.r.left }.joinToString("") { it.t }
        }
        val reach = Rect(box).apply { inset(-size / 2, -size / 4) }
        ruby.filter { Rect.intersects(reach, it.r) }.forEach { box.union(it.r) }
        if (japanese.containsMatchIn(text)) Bubble(box, text, vertical) else null
    }
}

private val tokenizer by lazy { Tokenizer() }

fun romanize(s: String): String {
    val latin = Transliterator.getInstance("Hiragana-Katakana; Katakana-Latin")
    return tokenizer.tokenize(s).joinToString(" ") { t ->
        latin.transliterate(t.pronunciation.takeIf { it != "*" } ?: t.surface)
    }
}
