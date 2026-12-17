package com.ian.mangslatoor

import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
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
        if (Build.VERSION.SDK_INT >= 33) notif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            val c = LocalContext.current
            val dark = isSystemInDarkTheme()
            val colors = if (Build.VERSION.SDK_INT >= 31) {
                if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
            } else if (dark) darkColorScheme() else lightColorScheme()
            MaterialTheme(colors) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().padding(24.dp), Arrangement.spacedBy(16.dp)) {
                        Text("Manga Translator", style = MaterialTheme.typography.headlineMedium)
                        val prefs = c.getSharedPreferences("s", MODE_PRIVATE)
                        var romaji by remember { mutableStateOf(prefs.getBoolean("romaji", false)) }
                        Card(Modifier.fillMaxWidth()) {
                            listOf(false to "Terjemahkan ke Indonesia", true to "Romanisasi (romaji)")
                                .forEach { (value, label) ->
                                    ListItem(
                                        modifier = Modifier.selectable(romaji == value) {
                                            romaji = value
                                            prefs.edit().putBoolean("romaji", value).apply()
                                        },
                                        headlineContent = { Text(label) },
                                        leadingContent = { RadioButton(romaji == value, null) })
                                }
                        }
                        Button(::start, Modifier.fillMaxWidth()) { Text("Mulai baca") }
                        OutlinedButton(
                            { stopService(Intent(c, OverlayService::class.java)) },
                            Modifier.fillMaxWidth()
                        ) { Text("Hentikan") }
                    }
                }
            }
        }
    }
}
