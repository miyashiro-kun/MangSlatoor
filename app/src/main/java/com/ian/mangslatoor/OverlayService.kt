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
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import kotlin.math.abs

class OverlayService : Service() {
    private class Patch(val view: View, val lp: WindowManager.LayoutParams)

    private lateinit var host: A11y
    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("frames")
    private lateinit var frames: Handler
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val ocr = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    private val translators = mutableMapOf<String, Translator>()
    private lateinit var pill: Pill
    private lateinit var pillLp: WindowManager.LayoutParams
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private lateinit var reader: ImageReader
    private val controls = mutableListOf<View>()
    private val patches = mutableListOf<Patch>()
    @Volatile private var masks = listOf<Rect>()
    @Volatile private var busy = false
    @Volatile private var auto = true
    @Volatile private var dirty = true
    private var scrolled = 0
    private var held: Image? = null
    private var previous: IntArray? = null
    private var lastMove = 0L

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

        add(Border(), params(-1, -1, 0, 0, false))
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        pillLp = params(-2, -2, dp(16), s.height() - dp(160), true)
        pill = Pill(host, prefs.getString("mode", "id")!!,
            onMode = { prefs.edit().putString("mode", it).apply(); clear(); dirty = true },
            onPause = { auto = !auto; if (auto) dirty = true else clear(); auto },
            onClose = { stopSelf() },
            onDrag = { dx, dy ->
                pillLp.x = (pillLp.x + dx).coerceIn(0, maxOf(0, s.width() - pill.width))
                pillLp.y = (pillLp.y + dy).coerceIn(0, maxOf(0, s.height() - pill.height))
                wm.updateViewLayout(pill, pillLp)
                updateMasks()
            })
        add(pill, pillLp)
        pill.post { updateMasks() }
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
            track(img, now)
        }
        val frame = held
        if (auto && dirty && !busy && frame != null && now - lastMove > 350) {
            dirty = false
            busy = true
            val plane = frame.planes[0]
            plane.buffer.rewind()
            val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, frame.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = Bitmap.createBitmap(full, 0, 0, frame.width, frame.height)
            ui.post { translate(bmp) }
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
            } else wm.updateViewLayout(it.view, it.lp)
        }
        updateMasks()
    }

    private fun pillRect() = Rect(pillLp.x, pillLp.y, pillLp.x + pill.width, pillLp.y + pill.height)

    private fun updateMasks() {
        // Balon tidak boleh menutupi pill
        patches.forEach {
            val r = Rect(it.lp.x, it.lp.y, it.lp.x + it.lp.width, it.lp.y + it.lp.height)
            it.view.visibility = if (Rect.intersects(r, pillRect())) View.INVISIBLE else View.VISIBLE
        }
        masks = patches.map { Rect(it.lp.x, it.lp.y - 80, it.lp.x + it.lp.width, it.lp.y + it.lp.height + 80) } +
            Rect(pillLp.x, pillLp.y, pillLp.x + pill.width, pillLp.y + pill.height)
    }

    private fun translate(bmp: Bitmap) {
        val start = scrolled
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        val mode = prefs.getString("mode", "id")!!
        val romaji = mode == "romaji"
        val translator = translators.getOrPut(mode) {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.JAPANESE)
                .setTargetLanguage(if (mode == "en") TranslateLanguage.ENGLISH else TranslateLanguage.INDONESIAN)
                .build())
        }
        val ready = if (romaji) Tasks.forResult<Void>(null) else translator.downloadModelIfNeeded()
        ready.onSuccessTask { ocr.process(InputImage.fromBitmap(bmp, 0)) }
            .onSuccessTask { result ->
                val moved = scrolled - start
                val jobs = readBubbles(result).filter { b ->
                    val now = Rect(b.box).apply { offset(0, moved) }
                    b.box.top > 8 && !Rect.intersects(b.box, pillRect()) && !Rect.intersects(now, pillRect()) && b.box.bottom < bmp.height - 8 && patches.none {
                        Rect.intersects(now, Rect(it.lp.x, it.lp.y, it.lp.x + it.lp.width, it.lp.y + it.lp.height))
                    }
                }.map { b ->
                    val out = if (romaji) Tasks.call(worker) { romanize(b.text) } else translator.translate(b.text)
                    out.continueWith { b.box to it.result }
                }
                Tasks.whenAllSuccess<Pair<Rect, String>>(jobs)
            }
            .addOnSuccessListener { list ->
                if (projection != null && auto && mode == prefs.getString("mode", "id")) list.forEach { (box, text) -> place(bmp, box, text, scrolled - start) }
            }
            .addOnCompleteListener { busy = false; if (mode != prefs.getString("mode", "id")) dirty = true }
    }

    private fun place(bmp: Bitmap, box: Rect, text: String, moved: Int) {
        val e = redraw(bmp, box, text, resources.displayMetrics.density) ?: return
        val v = ImageView(host)
        v.setImageBitmap(e.image)
        val lp = params(e.rect.width(), e.rect.height(), e.rect.left, e.rect.top + moved, false)
        wm.addView(v, lp)
        patches.add(Patch(v, lp))
        updateMasks()
    }

    private fun clear() {
        patches.forEach { wm.removeView(it.view) }
        patches.clear()
        updateMasks()
    }

    override fun onDestroy() {
        val p = projection
        projection = null
        if (p != null) {
            clear()
            controls.forEach { wm.removeView(it) }
            display?.release()
            frames.post { held?.close(); reader.close(); thread.quitSafely() }
            p.stop()
        }
        worker.shutdown()
        ocr.close()
        translators.values.forEach { it.close() }
    }

    private inner class Border : View(host) {
        private val paint = Paint().apply { style = Paint.Style.STROKE; color = Color.rgb(103, 80, 164) }
        override fun onDraw(c: Canvas) {
            paint.strokeWidth = dp(4).toFloat()
            paint.isAntiAlias = true
            val i = dp(2).toFloat()
            val r = maxOf(0f, cornerRadius(host) * resources.displayMetrics.density - i)
            c.drawRoundRect(i, i, width - i, height - i, r, r, paint)
        }
    }
}
