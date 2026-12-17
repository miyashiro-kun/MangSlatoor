package com.ian.mangslatoor

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.widget.ImageView
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import kotlin.math.abs
import kotlin.math.hypot

class OverlayService : Service() {
    private class Patch(val view: ImageView, val lp: WindowManager.LayoutParams, val e: Erased, val text: String, var scale: Float, val vertical: Boolean)
    private class Reading(val box: Rect, val text: String, val siblings: List<Rect>, val vertical: Boolean)

    private lateinit var host: A11y
    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("frames")
    private lateinit var frames: Handler
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val net = java.util.concurrent.Executors.newFixedThreadPool(4)
    private val cache = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 300
    })
    private val ocr = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    private val translators = mutableMapOf<String, Translator>()
    private lateinit var fab: Fab
    private lateinit var fabLp: WindowManager.LayoutParams
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private lateinit var reader: ImageReader
    private val controls = mutableListOf<View>()
    private val patches = mutableListOf<Patch>()
    @Volatile private var masks = listOf<Rect>()
    @Volatile private var busy = false
    @Volatile private var auto = true
    @Volatile private var dirty = true
    @Volatile private var penDown = false
    @Volatile private var selected: Patch? = null
    // Selama jari menggambar atau ada terjemahan yang dipilih, jangan baca layar (ada garis/bingkai di atasnya)
    private val drawing: Boolean get() = penDown || selected != null
    private val scales = HashMap<String, Float>()
    private lateinit var border: Border
    @Volatile private var generation = 0
    private val hints = java.util.concurrent.CopyOnWriteArrayList<Hint>()
    private var layer: PenLayer? = null
    private var scrolled = 0
    private var held: Image? = null
    private var previous: IntArray? = null
    @Volatile private var lastMove = 0L

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) return START_NOT_STICKY
        val data = intent?.getParcelableExtra<Intent>("data")
        val a = A11y.instance
        if (data == null || a == null) { stopSelf(); return START_NOT_STICKY }
        host = a
        wm = a.getSystemService(WindowManager::class.java)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("o", "Overlay", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "o").setSmallIcon(R.drawable.ic_fg)
            .setContentTitle("Layer penerjemah aktif").build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)!!
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, ui)
        val s = wm.maximumWindowMetrics.bounds
        reader = ImageReader.newInstance(s.width(), s.height(), PixelFormat.RGBA_8888, 3)
        display = p.createVirtualDisplay("tl", s.width(), s.height(), resources.displayMetrics.densityDpi,
            0, reader.surface, null, null)

        border = Border()
        add(border, params(-1, -1, 0, 0, false))
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        fabLp = params(dp(Fab.WINDOW_DP), dp(Fab.WINDOW_DP), dp(16), s.height() - dp(160), true)
        fab = Fab(host, wm, fabLp, { w, h, x, y -> params(w, h, x, y, true) }, prefs.getString("mode", "id")!!,
            onMode = { prefs.edit().putString("mode", it).apply(); clear(); dirty = true },
            onPause = { auto = !auto; if (auto) dirty = true else { exitPen(); clear() }; auto },
            onLine = ::togglePen,
            onClose = { stopSelf() },
            onDrag = { dx, dy ->
                fabLp.x = (fabLp.x + dx).coerceIn(0, maxOf(0, s.width() - fabLp.width))
                fabLp.y = (fabLp.y + dy).coerceIn(0, maxOf(0, s.height() - fabLp.height))
                wm.updateViewLayout(fab, fabLp)
                updateMasks()
            },
            onChanged = { updateMasks() })
        add(fab, fabLp)
        fab.post { updateMasks() }
        thread.start()
        frames = Handler(thread.looper)
        frames.post(::tick)
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun params(w: Int, h: Int, x: Int, y: Int, touch: Boolean) = WindowManager.LayoutParams(w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT).also {
        it.gravity = Gravity.TOP or Gravity.LEFT
        it.x = x
        it.y = y
        it.fitInsetsTypes = 0
        it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        if (Build.VERSION.SDK_INT >= 34) it.setCanPlayMoveAnimation(false)
    }

    private fun add(v: View, lp: WindowManager.LayoutParams) { wm.addView(v, lp); controls.add(v) }

    // Berjalan di thread terpisah, sekitar 30 kali per detik
    private fun tick() {
        if (projection == null) return
        val img = reader.acquireLatestImage()
        val now = SystemClock.uptimeMillis()
        if (img != null) {
            held?.close()
            held = img
            if (!drawing) track(img, now)
        }
        if (drawing) previous = null // layar berubah karena lapisan garis, jangan dianggap scroll
        val frame = held
        if (auto && !drawing && dirty && !busy && frame != null && now - lastMove > 350) {
            dirty = false
            busy = true
            val plane = frame.planes[0]
            plane.buffer.rewind()
            val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, frame.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = Bitmap.createBitmap(full, 0, 0, frame.width, frame.height)
            val gen = generation
            ui.post { translate(bmp, gen) }
        }
        frames.postDelayed(::tick, 33)
    }

    /** Perkirakan geser vertikal antar frame, abaikan area overlay kita sendiri. */
    private fun track(img: Image, now: Long) {
        val plane = img.planes[0]
        val cols = img.width / 16
        val rows = img.height / 2
        val m = masks
        val cur = IntArray(cols * rows) { i ->
            val x = (i % cols) * 16 + 8
            val y = (i / cols) * 2
            if (m.any { it.contains(x, y) }) -1
            else plane.buffer.get(y * plane.rowStride + x * plane.pixelStride + 1).toInt() and 0xFF
        }
        val old = previous
        previous = cur
        if (old == null || old.size != cur.size) return
        val from = rows * 12 / 100
        val to = rows * 88 / 100
        fun cost(d: Int): Float {
            var sum = 0
            var n = 0
            for (y in from until to step 3) {
                val oy = y - d
                if (oy < 0 || oy >= rows) continue
                for (x in 0 until cols) {
                    val a = cur[y * cols + x]
                    val b = old[oy * cols + x]
                    if (a >= 0 && b >= 0) { sum += abs(a - b); n++ }
                }
            }
            return if (n < 200) 999f else sum.toFloat() / n
        }
        val still = cost(0)
        if (still < 2f) return
        lastMove = now
        dirty = true
        var best = 0
        var low = still
        for (d in -250..250) { val c = cost(d); if (c < low) { low = c; best = d } }
        if (low < still * 0.6f) ui.post { shift(best * 2) }
        else if (still > 30f) ui.post { clear() } // ganti halaman
    }

    private fun shift(dy: Int) {
        scrolled += dy
        val height = wm.maximumWindowMetrics.bounds.height()
        patches.toList().forEach {
            it.lp.y += dy
            if (it.lp.y + it.lp.height < 0 || it.lp.y > height) {
                wm.removeView(it.view)
                patches.remove(it)
                if (selected === it) selected = null
            } else wm.updateViewLayout(it.view, it.lp)
        }
        updateMasks()
    }

    private fun fabRect() = fab.screenRect()

    private fun updateMasks() {
        // Balon tidak boleh menutupi FAB
        patches.forEach {
            val r = Rect(it.lp.x, it.lp.y, it.lp.x + it.lp.width, it.lp.y + it.lp.height)
            it.view.visibility = if (Rect.intersects(r, fabRect())) View.INVISIBLE else View.VISIBLE
        }
        masks = patches.map { Rect(it.lp.x, it.lp.y - 80, it.lp.x + it.lp.width, it.lp.y + it.lp.height + 80) } +
            fabRect()
    }

    private fun translate(bmp: Bitmap, gen: Int) {
        // Tangkapan layar ini diambil sebelum pengguna menggaris: buang, ambil ulang
        if (gen != generation) { busy = false; dirty = true; return }
        val start = scrolled
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        val mode = prefs.getString("mode", "id")!!
        val romaji = mode == "romaji"
        val translator = translators.getOrPut(mode) {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.JAPANESE)
                .setTargetLanguage(if (mode == "en") TranslateLanguage.ENGLISH else TranslateLanguage.INDONESIAN)
                .build())
        }
        val found = hints.toList()
        hints.clear()
        ocr.process(InputImage.fromBitmap(bmp, 0))
            .onSuccessTask { result ->
                val moved = scrolled - start
                val jobs = readBubbles(result, found).filter { b ->
                    val now = Rect(b.box).apply { offset(0, moved) }
                    b.box.top > 8 && !Rect.intersects(b.box, fabRect()) && !Rect.intersects(now, fabRect()) && b.box.bottom < bmp.height - 8 && patches.none {
                        Rect.intersects(now, Rect(it.lp.x, it.lp.y, it.lp.x + it.lp.width, it.lp.y + it.lp.height))
                    }
                }.map { b ->
                    val out: Task<String> = if (romaji) Tasks.call(worker) { romanize(b.text) } else translateText(b.text, mode, translator)
                    out.continueWith { Reading(b.box, it.result, b.siblings, b.vertical) }
                }
                Tasks.whenAllSuccess<Reading>(jobs)
            }
            .addOnSuccessListener { list ->
                if (projection != null && auto && gen == generation && mode == prefs.getString("mode", "id")) list.forEach { place(bmp, it, scrolled - start) }
            }
            .addOnCompleteListener { busy = false; if (gen != generation || mode != prefs.getString("mode", "id")) dirty = true }
    }

    /** Google Translate online lebih dulu; kalau gagal (offline/dibatasi) pakai model ML Kit di HP. */
    private fun translateText(text: String, mode: String, translator: Translator): Task<String> {
        val key = "$mode|$text"
        cache[key]?.let { return Tasks.forResult(it) }
        val target = if (mode == "en") "en" else "id"
        return Tasks.call(net) { GoogleTranslate.translate(text, target) }
            .continueWithTask<String> { t ->
                val r = if (t.isSuccessful) t.result else null
                if (!r.isNullOrBlank()) Tasks.forResult(r)
                else translator.downloadModelIfNeeded().continueWithTask<String> { translator.translate(text) }
            }
            .addOnSuccessListener { cache[key] = it }
    }

    /** Mode gambar: lapisan sentuh menutupi layar (scroll terkunci). Garis = arah baca, lingkaran = pilih terjemahan. */
    private fun togglePen(): Boolean {
        if (layer != null) { exitPen(); return false }
        if (!auto) return false
        val v = PenLayer()
        layer = v
        border.pen = true
        wm.addView(v, params(-1, -1, 0, 0, true))
        // FAB harus tetap di atas lapisan supaya bisa dipakai keluar dari mode
        ui.post { if (layer != null) { wm.removeView(fab); wm.addView(fab, fabLp); updateMasks() } }
        return true
    }

    private fun exitPen() {
        layer?.let { wm.removeView(it) }
        layer = null
        penDown = false
        selected = null
        border.pen = false
        lastMove = SystemClock.uptimeMillis()
        fab.setLineActive(false)
    }

    private fun select(p: Patch?) {
        selected = p
        lastMove = SystemClock.uptimeMillis()
        layer?.invalidate()
    }

    private fun patchRect(p: Patch) = Rect(p.lp.x, p.lp.y, p.lp.x + p.lp.width, p.lp.y + p.lp.height)

    private val panelLabels = listOf("A\u2212", "A+", "\u2195 Vertikal", "\u2194 Horizontal", "Selesai")
    private val panelWeights = listOf(1f, 1f, 2.1f, 2.4f, 1.8f)

    /** Panel: A− / A+ / Vertikal / Horizontal / Selesai, di bawah terjemahan yang dipilih (atau di atasnya kalau tidak muat). */
    private fun panelRect(p: Patch): Rect {
        val s = wm.maximumWindowMetrics.bounds
        val w = minOf(dp(340), s.width() - dp(16))
        val h = dp(44)
        val left = (p.lp.x + p.lp.width / 2 - w / 2).coerceIn(dp(8), maxOf(dp(8), s.width() - w - dp(8)))
        var top = p.lp.y + p.lp.height + dp(10)
        if (top + h > s.height() - dp(24)) top = p.lp.y - h - dp(10)
        top = top.coerceIn(dp(8), maxOf(dp(8), s.height() - h - dp(8)))
        return Rect(left, top, left + w, top + h)
    }

    /** Batas kiri tiap sel panel (indeks terakhir = tepi kanan). */
    private fun panelEdges(r: Rect): List<Float> {
        val total = panelWeights.sum()
        var x = r.left.toFloat()
        return listOf(x) + panelWeights.map { x += r.width() * it / total; x }
    }

    /** Ubah ukuran huruf terjemahan yang dipilih. Tetap di dalam balon: paling besar = ukuran yang masih muat. */
    private fun resize(f: Float) {
        val p = selected ?: return
        val s = (p.scale * f).coerceIn(MIN_SCALE, 1f)
        if (abs(s - p.scale) < 0.005f) return
        p.scale = s
        scales[p.text] = s
        p.view.setImageBitmap(render(p.e, p.text, s, resources.displayMetrics.density))
        layer?.invalidate()
    }

    private fun tap(x: Float, y: Float) {
        val sel = selected
        if (sel != null) {
            val r = panelRect(sel)
            if (r.contains(x.toInt(), y.toInt())) {
                val edges = panelEdges(r)
                when (edges.indexOfLast { it <= x }.coerceIn(0, panelLabels.size - 1)) {
                    0 -> resize(0.9f)
                    1 -> resize(1.1f)
                    2 -> reread(true)
                    3 -> reread(false)
                    else -> select(null)
                }
                return
            }
        }
        select(patches.lastOrNull { patchRect(it).contains(x.toInt(), y.toInt()) })
    }

    /** Lingkaran: pilih terjemahan yang paling banyak berada di dalamnya. */
    private fun lasso(geo: Path) {
        val s = wm.maximumWindowMetrics.bounds
        val region = Region()
        region.setPath(geo, Region(0, 0, s.width(), s.height()))
        var best: Patch? = null
        var bestN = 0
        for (p in patches) {
            var n = 0
            for (i in 0..4) for (j in 0..4) {
                val x = p.lp.x + p.lp.width * (2 * i + 1) / 10
                val y = p.lp.y + p.lp.height * (2 * j + 1) / 10
                if (region.contains(x, y)) n++
            }
            if (n > bestN) { best = p; bestN = n }
        }
        select(best)
    }

    /** Baca ulang terjemahan yang dipilih dengan arah tulisan yang dipaksa (vertikal = kolom, horizontal = baris). */
    private fun reread(vertical: Boolean) {
        val p = selected ?: return
        hints.add(Hint(Rect(patchRect(p)), vertical))
        generation++
        wm.removeView(p.view)
        patches.remove(p)
        selected = null
        lastMove = SystemClock.uptimeMillis()
        updateMasks()
        dirty = true
        layer?.invalidate()
    }

    private fun onPenUp(sx: Float, sy: Float, ex: Float, ey: Float, len: Float, box: RectF, geo: Path) {
        val dx = abs(ex - sx)
        val dy = abs(ey - sy)
        val closed = len > dp(80) && minOf(box.width(), box.height()) > dp(28) && hypot(dx, dy) < len * 0.3f
        when {
            closed -> { geo.close(); lasso(geo) }
            len < dp(16) -> tap(ex, ey)
        }
    }

    private fun place(bmp: Bitmap, r: Reading, moved: Int) {
        val d = resources.displayMetrics.density
        val e = redraw(bmp, r.box, d, r.siblings) ?: return
        val scale = scales[r.text] ?: 1f
        val v = ImageView(host)
        v.setImageBitmap(render(e, r.text, scale, d))
        val lp = params(e.rect.width(), e.rect.height(), e.rect.left, e.rect.top + moved, false)
        wm.addView(v, lp)
        patches.add(Patch(v, lp, e, r.text, scale, r.vertical))
        updateMasks()
    }

    private fun clear() {
        patches.forEach { wm.removeView(it.view) }
        patches.clear()
        selected = null
        updateMasks()
    }

    override fun onDestroy() {
        val p = projection
        projection = null
        if (p != null) {
            layer?.let { wm.removeView(it) }
            layer = null
            clear()
            controls.forEach { wm.removeView(it) }
            display?.release()
            frames.post { held?.close(); reader.close(); thread.quitSafely() }
            p.stop()
        }
        worker.shutdown()
        net.shutdown()
        ocr.close()
        translators.values.forEach { it.close() }
    }

    private inner class PenLayer : View(host) {
        private val path = Path()   // untuk digambar (koordinat view)
        private val geo = Path()    // untuk dihitung (koordinat layar)
        private val box = RectF()
        private var sx = 0f
        private var sy = 0f
        private var lx = 0f
        private var ly = 0f
        private var len = 0f
        private var multi = false
        private val amber = Color.rgb(255, 193, 7)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = amber
            strokeWidth = dp(4).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = amber
            strokeWidth = dp(2).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(8).toFloat(), dp(6).toFloat()), 0f)
        }
        private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 32, 33, 36) }
        private val active = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 193, 7) }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(13).toFloat()
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val pinch = ScaleGestureDetector(host, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { resize(d.scaleFactor); return true }
        }).apply { isQuickScaleEnabled = false }

        override fun onDraw(c: Canvas) {
            c.drawPath(path, line)
            val p = selected ?: return
            c.drawRect(RectF(patchRect(p)), frame)
            val r = panelRect(p)
            c.drawRoundRect(RectF(r), dp(22).toFloat(), dp(22).toFloat(), panel)
            val edges = panelEdges(r)
            val y = r.exactCenterY() - (label.descent() + label.ascent()) / 2
            // Sorot arah baca yang sedang dipakai
            val on = if (p.vertical) 2 else 3
            c.drawRoundRect(RectF(edges[on] + dp(3), r.top + dp(4).toFloat(), edges[on + 1] - dp(3), r.bottom - dp(4).toFloat()),
                dp(18).toFloat(), dp(18).toFloat(), active)
            panelLabels.forEachIndexed { i, t -> c.drawText(t, (edges[i] + edges[i + 1]) / 2, y, label) }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    multi = false
                    penDown = true
                    path.reset(); geo.reset()
                    path.moveTo(e.x, e.y); geo.moveTo(e.rawX, e.rawY)
                    sx = e.rawX; sy = e.rawY; lx = sx; ly = sy; len = 0f
                    box.set(sx, sy, sx, sy)
                }
                MotionEvent.ACTION_POINTER_DOWN -> { multi = true; path.reset(); geo.reset() }
                MotionEvent.ACTION_MOVE -> if (!multi) {
                    path.lineTo(e.x, e.y); geo.lineTo(e.rawX, e.rawY)
                    len += hypot(e.rawX - lx, e.rawY - ly)
                    lx = e.rawX; ly = e.rawY
                    box.union(lx, ly)
                }
                MotionEvent.ACTION_UP -> {
                    penDown = false
                    lastMove = SystemClock.uptimeMillis()
                    path.reset()
                    if (!multi) {
                        len += hypot(e.rawX - lx, e.rawY - ly)
                        box.union(e.rawX, e.rawY)
                        onPenUp(sx, sy, e.rawX, e.rawY, len, box, geo)
                    }
                }
                MotionEvent.ACTION_CANCEL -> { penDown = false; lastMove = SystemClock.uptimeMillis(); path.reset() }
            }
            invalidate()
            return true
        }
    }

    private inner class Border : View(host) {
        private val paint = Paint().apply { style = Paint.Style.STROKE; color = Color.rgb(103, 80, 164) }
        /** Garis tepi berubah jadi oranye selama mode gambar aktif. */
        var pen = false
            set(v) { field = v; paint.color = if (v) Color.rgb(255, 160, 0) else Color.rgb(103, 80, 164); invalidate() }
        override fun onDraw(c: Canvas) {
            paint.strokeWidth = dp(4).toFloat()
            paint.isAntiAlias = true
            val i = dp(2).toFloat()
            val r = maxOf(0f, cornerRadius(host) * resources.displayMetrics.density - i)
            c.drawRoundRect(i, i, width - i, height - i, r, r, paint)
        }
    }
}
