package com.ian.mangslatoor

import android.graphics.Rect
import android.icu.text.Transliterator
import com.atilika.kuromoji.ipadic.Tokenizer
import com.google.mlkit.vision.text.Text
import kotlin.math.*

class Bubble(val box: Rect, val text: String)

/** Koreksi dari pengguna: teks di area ini dibaca vertikal (kolom) atau horizontal (baris). */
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

    return groups.mapNotNull { gr ->
        val size = gr.maxOf { it.size }
        val box = Rect(gr[0].r)
        gr.forEach { box.union(it.r) }
        val forced = hints.lastOrNull { Rect.intersects(it.area, box) }
        // Vertikal jika tetangga terdekat kebanyakan ada di atas/bawah
        val votes = gr.count { a ->
            val n = gr.filter { it !== a }.minByOrNull {
                hypot((it.r.centerX() - a.r.centerX()).toFloat(), (it.r.centerY() - a.r.centerY()).toFloat())
            }
            n != null && abs(n.r.centerY() - a.r.centerY()) > abs(n.r.centerX() - a.r.centerX())
        }
        // Garis dari pengguna selalu menang atas tebakan otomatis
        val vertical = forced?.vertical ?: (votes * 2 >= gr.size)
        // Kolom dibaca dari kanan ke kiri
        fun across(g: Glyph) = if (vertical) -g.r.centerX() else g.r.centerY()
        val lines = mutableListOf<MutableList<Glyph>>()
        for (g in gr.sortedBy { across(it) }) {
            if (lines.isEmpty() || across(g) - across(lines.last().first()) > size * 0.6f)
                lines.add(mutableListOf(g))
            else lines.last().add(g)
        }
        val text = lines.joinToString("") { line ->
            line.sortedBy { if (vertical) it.r.top else it.r.left }.joinToString("") { it.t }
        }
        val reach = Rect(box).apply { inset(-size / 2, -size / 4) }
        ruby.filter { Rect.intersects(reach, it.r) }.forEach { box.union(it.r) }
        if (japanese.containsMatchIn(text)) Bubble(box, text) else null
    }
}

private val tokenizer by lazy { Tokenizer() }

fun romanize(s: String): String {
    val latin = Transliterator.getInstance("Hiragana-Katakana; Katakana-Latin")
    return tokenizer.tokenize(s).joinToString(" ") { t ->
        latin.transliterate(t.pronunciation.takeIf { it != "*" } ?: t.surface)
    }
}
