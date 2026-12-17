package com.ian.mangslatoor

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Terjemahan online ala aplikasi Google Translate (hasil lebih natural daripada model offline). */
object GoogleTranslate {
    fun translate(text: String, target: String): String {
        val q = URLEncoder.encode(text.take(1500), "UTF-8")
        val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=ja&tl=$target&dt=t&q=$q")
        val c = url.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4000
            c.readTimeout = 6000
            c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val body = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            // Bentuk jawaban: [[["terjemahan","asli",...], ...], ...]
            val parts = JSONArray(body).getJSONArray(0)
            val out = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.optJSONArray(i) ?: continue
                if (!p.isNull(0)) out.append(p.getString(0))
            }
            return out.toString().trim()
        } finally {
            c.disconnect()
        }
    }
}
