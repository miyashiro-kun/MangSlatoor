package com.ian.mangslatoor

import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val capture = registerForActivityResult(StartActivityForResult()) {
        val data = it.data
        if (it.resultCode == RESULT_OK && data != null) {
            startForegroundService(Intent(this, OverlayService::class.java).putExtra("data", data))
            moveTaskToBack(true)
        }
    }
    private val notif = registerForActivityResult(RequestPermission()) {}

    private fun start() {
        if (A11y.instance == null) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        val m = getSystemService(MediaProjectionManager::class.java)
        capture.launch(
            if (Build.VERSION.SDK_INT >= 34)
                m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else m.createScreenCaptureIntent()
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            val c = LocalContext.current
            val dark = isSystemInDarkTheme()
            val colors = if (Build.VERSION.SDK_INT >= 31) {
                if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
            } else if (dark) darkColorScheme() else lightColorScheme()
            MaterialTheme(colors) {
                Surface(Modifier.fillMaxSize()) {
                    var radius by remember { mutableFloatStateOf(cornerRadius(c)) }
                    val border = MaterialTheme.colorScheme.primary
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        Arrangement.spacedBy(16.dp)) {
                        Text("MangSlatoor", style = MaterialTheme.typography.headlineMedium)
                        val prefs = c.getSharedPreferences("s", MODE_PRIVATE)
                        var mode by remember { mutableStateOf(prefs.getString("mode", "id")) }
                        Card(Modifier.fillMaxWidth()) {
                            listOf("id" to "Terjemahkan ke Indonesia", "en" to "Terjemahkan ke Inggris", "romaji" to "Romanisasi (romaji)")
                                .forEach { (value, label) ->
                                    ListItem(
                                        modifier = Modifier.selectable(mode == value) {
                                            mode = value
                                            prefs.edit().putString("mode", value).apply()
                                        },
                                        headlineContent = { Text(label) },
                                        leadingContent = { RadioButton(mode == value, null) })
                                }
                        }
                        Text("Terjemahan memakai Google Translate (butuh internet). Kalau gagal, otomatis pakai model offline.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Ketuk FAB, lalu pilih tombol garis = mode gambar (scroll terkunci selama aktif, garis tepi jadi oranye). " +
                            "Garis searah tulisan: mendatar (\u2192) dibaca per baris, menurun (\u2193) dibaca per kolom. " +
                            "Lingkari atau ketuk satu terjemahan untuk memilihnya, lalu cubit dua jari atau pakai A\u2212 / A+ untuk ukuran teks.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Sudut layar: ${radius.toInt()} dp", style = MaterialTheme.typography.titleMedium)
                        Text("Geser sampai garis tepi pas dengan lengkungan layar HP.")
                        Slider(radius, {
                            radius = it
                            c.getSharedPreferences("s", MODE_PRIVATE).edit().putFloat("radius", it).apply()
                        }, valueRange = 0f..64f)
                        Button(::start, Modifier.fillMaxWidth()) { Text("Mulai baca") }
                        OutlinedButton(
                            { stopService(Intent(c, OverlayService::class.java)) },
                            Modifier.fillMaxWidth()
                        ) { Text("Hentikan") }
                    }
                    Canvas(Modifier.fillMaxSize()) {
                        val w = 4.dp.toPx()
                        val r = maxOf(0f, radius.dp.toPx() - w / 2)
                        drawRoundRect(border, Offset(w / 2, w / 2), Size(size.width - w, size.height - w),
                            CornerRadius(r), Stroke(w))
                    }
                }
            }
        }
    }
}
