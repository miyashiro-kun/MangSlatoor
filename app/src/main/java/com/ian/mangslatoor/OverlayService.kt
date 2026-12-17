package com.ian.mangslatoor

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.text.*
import android.view.*
import android.widget.Button
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions

class Patch(val box: Rect, val text: String, val bg: Int)

class OverlayService : Service() {
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val ui = Handler(Looper.getMainLooper())
    private val ocr = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    private val translator = Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.JAPANESE)
            .setTargetLanguage(TranslateLanguage.INDONESIAN).build())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val views = mutableListOf<View>()
    private lateinit var layer: Layer
    private lateinit var action: Button
    private var busy = false
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) return START_NOT_STICKY
        val data = intent?.getParcelableExtra<Intent>("data") ?: run { stopSelf(); return START_NOT_STICKY }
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
        val r = ImageReader.newInstance(s.width(), s.height(), PixelFormat.RGBA_8888, 2)
        reader = r
        display = p.createVirtualDisplay("tl", s.width(), s.height(), resources.displayMetrics.densityDpi,
            0, r.surface, null, null)

        // Layer penuh: sentuhan tembus. Alpha 0.8 adalah batas Android 12+.
        layer = Layer()
        add(layer, -1, -1, Gravity.TOP or Gravity.LEFT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, 0.8f)
        add(Button(this).apply { text = "✕"; setOnClickListener { stopSelf() } },
            dp(48), dp(48), Gravity.TOP or Gravity.RIGHT)
        action = Button(this).apply { text = "訳"; setOnClickListener { toggle() } }
        add(action, dp(56), dp(56), Gravity.BOTTOM or Gravity.RIGHT)
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun add(v: View, w: Int, h: Int, g: Int, extra: Int = 0, a: Float = 1f) {
        val lp = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
            PixelFormat.TRANSLUCENT)
        lp.gravity = g
        lp.alpha = a
        lp.fitInsetsTypes = 0
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        if (g and Gravity.TOP == Gravity.TOP && w > 0) lp.y = dp(36)
        if (g and Gravity.BOTTOM == Gravity.BOTTOM && w > 0) lp.y = dp(96)
        wm.addView(v, lp)
        views.add(v)
    }

    private fun toggle() {
        if (busy) return
        if (layer.patches.isNotEmpty()) { layer.show(emptyList()); action.text = "訳"; return }
        busy = true
        views.forEach { it.visibility = View.INVISIBLE }
        reader?.acquireLatestImage()?.close()
        ui.postDelayed({ grab() }, 300)
    }

    private fun grab() {
        if (projection == null) return
        val img = reader?.acquireLatestImage()
        views.forEach { it.visibility = View.VISIBLE }
        if (img == null) return done("Gagal menangkap layar, coba lagi")
        val plane = img.planes[0]
        val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(plane.buffer)
        val bmp = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
        img.close()
        action.text = "…"
        val romaji = getSharedPreferences("s", MODE_PRIVATE).getBoolean("romaji", false)
        val ready = if (romaji) Tasks.forResult<Void>(null) else translator.downloadModelIfNeeded()
        ready.onSuccessTask { ocr.process(InputImage.fromBitmap(bmp, 0)) }
            .addOnSuccessListener { result ->
                val jobs = readBubbles(result).map { b ->
                    val bg = bmp.getPixel((b.box.left - 4).coerceIn(0, bmp.width - 1),
                        (b.box.top - 4).coerceIn(0, bmp.height - 1))
                    val out = if (romaji) Tasks.call(worker) { romanize(b.text) }
                        else translator.translate(b.text)
                    out.continueWith { Patch(b.box, it.result, bg) }
                }
                Tasks.whenAllSuccess<Patch>(jobs)
                    .addOnSuccessListener {
                        if (projection == null) return@addOnSuccessListener
                        layer.show(it)
                        done(if (it.isEmpty()) "Teks Jepang tidak ditemukan" else null)
                    }
                    .addOnFailureListener { done("Gagal menerjemahkan") }
            }
            .addOnFailureListener { done("Gagal. Periksa internet untuk unduhan model") }
    }

    private fun done(msg: String?) {
        busy = false
        action.text = if (layer.patches.isEmpty()) "訳" else "↺"
        msg?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        views.forEach { wm.removeView(it) }
        views.clear()
        display?.release()
        reader?.close()
        projection?.let { projection = null; it.stop() }
        worker.shutdown()
        ocr.close()
        translator.close()
    }

    inner class Layer : View(this@OverlayService) {
        var patches = emptyList<Patch>()
            private set
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun show(list: List<Patch>) { patches = list; invalidate() }

        override fun onDraw(c: Canvas) {
            for (p in patches) {
                // Lebarkan sedikit, karena balon Jepang sering sempit (teks vertikal)
                val w = maxOf(p.box.width(), dp(72))
                val area = RectF(p.box).apply { inset((p.box.width() - w) / 2f - dp(4), -dp(4).toFloat()) }
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
                tp.color = if (Color.luminance(p.bg) > 0.5f) Color.BLACK else Color.WHITE
                var size = dp(16).toFloat()
                var text: StaticLayout
                do {
                    tp.textSize = size
                    text = StaticLayout.Builder.obtain(p.text, 0, p.text.length, tp, w)
                        .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
                    size -= 1f
                } while (text.height > area.height() && size > dp(9))
                area.bottom = maxOf(area.bottom, area.top + text.height)
                paint.style = Paint.Style.FILL
                paint.color = p.bg
                c.drawRoundRect(area, 12f, 12f, paint)
                c.save()
                c.translate(area.centerX() - w / 2f, area.centerY() - text.height / 2f)
                text.draw(c)
                c.restore()
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(4).toFloat()
            paint.color = Color.rgb(103, 80, 164)
            c.drawRect(dp(2).toFloat(), dp(2).toFloat(), width - dp(2).toFloat(), height - dp(2).toFloat(), paint)
        }
    }
}
