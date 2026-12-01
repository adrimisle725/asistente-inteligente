package com.adri.asistente

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.io.File

const val MODEL_URL = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"

class MainActivity : Activity() {
    companion object { var projCode = 0; var projData: Intent? = null; var downloading = false }
    private lateinit var bMic: Button; private lateinit var bScreen: Button; private lateinit var bOverlay: Button
    private lateinit var bModel: Button; private lateinit var bStart: Button; private lateinit var bAcc: Button; private lateinit var bStop: Button
    private lateinit var bar: ProgressBar; private lateinit var info: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var dl: Downloader? = null

    private fun modelFile() = File(getExternalFilesDir(null) ?: filesDir, "modelo.task")
    private fun micOk() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun overlayOk() = Settings.canDrawOverlays(this)
    private fun screenOk() = projData != null
    private fun modelOk() = modelFile().let { it.exists() && it.length() > 1_000_000L }
    private fun accOk() = AssistantAccessibility.instance != null

    private fun txt(t: String, s: Float, c: Long) = TextView(this).apply { text = t; textSize = s; setTextColor(c.toInt()); setPadding(0, 10, 0, 6) }
    private fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 40, 28, 40); setBackgroundColor(0xFF0E1020.toInt()) }
        p.addView(txt("Asistente Inteligente", 27f, 0xFFFFFFFF))
        p.addView(txt("Paso 1 · Permisos", 17f, 0xFF8C9EFF))
        bMic = btn("Micrófono") { requestPermissions(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
        bScreen = btn("Pantalla (ver lo que hay en pantalla)") { startActivityForResult((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent(), 2) }
        bOverlay = btn("Mostrar sobre otras aplicaciones") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        p.addView(bMic); p.addView(bScreen); p.addView(bOverlay)
        p.addView(txt("Paso 2 · Modelo de inteligencia artificial (se usa sin internet)", 17f, 0xFF8C9EFF))
        bModel = btn("Descargar modelo") { startDownload() }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        info = txt("", 14f, 0xFFD0D5E8)
        p.addView(bModel); p.addView(bar); p.addView(info)
        p.addView(txt("Paso 3 · Empezar", 17f, 0xFF8C9EFF))
        bStart = btn("Comenzar a usar") { start() }
        bStop = btn("Detener asistente") { startService(Intent(this, AssistantService::class.java).setAction("STOP")) }
        p.addView(bStart); p.addView(bStop)
        p.addView(txt("Opcional · Más avanzado", 17f, 0xFF8C9EFF))
        p.addView(txt("Con el permiso de accesibilidad el asistente lee mejor la pantalla y puede tocar botones por ti.", 13f, 0xFFB0B8D0))
        bAcc = btn("Activar accesibilidad") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        p.addView(bAcc)
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF0E1020.toInt()); addView(p) })
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(c, p, r); refresh() }
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 2) { if (res == RESULT_OK && data != null) { projCode = res; projData = data } else Toast.makeText(this, "Sin este permiso no puedo ver tu pantalla", Toast.LENGTH_LONG).show() }
        if (req == 3) { if (res == RESULT_OK && data != null) { projCode = res; projData = data; launch() } }
        refresh()
    }

    private fun mark(b: Button, ok: Boolean, label: String) { b.text = (if (ok) "✓ " else "") + label; b.isEnabled = !ok }

    private fun refresh() {
        mark(bMic, micOk(), "Micrófono"); mark(bScreen, screenOk(), "Pantalla (ver lo que hay en pantalla)"); mark(bOverlay, overlayOk(), "Mostrar sobre otras aplicaciones")
        if (modelOk()) { bModel.text = "✓ Modelo descargado"; bModel.isEnabled = false; bar.progress = 1000; info.text = "Listo: funciona sin internet." }
        else if (!downloading) { bModel.isEnabled = true; bModel.text = "Descargar modelo (1.6 GB)"; info.text = "Se descarga en 8 partes a la vez. Si se corta, continúa donde quedó." }
        bStart.isEnabled = micOk() && overlayOk() && modelOk()
        bAcc.text = if (accOk()) "✓ Accesibilidad activa" else "Activar accesibilidad"
    }

    private fun startDownload() {
        if (downloading) return
        downloading = true; bModel.isEnabled = false; bModel.text = "Descargando…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = Downloader(MODEL_URL, modelFile()); dl = d
        val prefs = getSharedPreferences("dl", MODE_PRIVATE)
        Thread {
            val ok = try { d.run(prefs) } catch (e: Exception) { false }
            ui.post { downloading = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); if (!ok) { bModel.text = "Reintentar descarga"; bModel.isEnabled = true; info.text = "La descarga se interrumpió. Toca para continuar." } else refresh() }
        }.start()
        val tick = object : Runnable { override fun run() {
            if (!downloading) return
            val t = d.total; val n = d.done.get()
            if (t > 0) { bar.progress = (n * 1000 / t).toInt(); info.text = "${n / 1048576} MB de ${t / 1048576} MB" }
            ui.postDelayed(this, 500) } }
        ui.post(tick)
    }

    private fun start() {
        if (projData == null) { startActivityForResult((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent(), 3); return }
        launch()
    }
    private fun launch() {
        val i = Intent(this, AssistantService::class.java).putExtra("code", projCode).putExtra("data", projData).putExtra("model", modelFile().absolutePath)
        startForegroundService(i)
        projData = null
        Toast.makeText(this, "Asistente en marcha: busca la esfera en pantalla", Toast.LENGTH_LONG).show()
        moveTaskToBack(true)
    }
}
