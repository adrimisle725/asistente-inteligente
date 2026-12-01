package com.adri.asistente

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.tasks.Tasks
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class AssistantService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var orb: OrbView
    private lateinit var caption: TextView
    private lateinit var root: LinearLayout
    private lateinit var lp: WindowManager.LayoutParams
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var llm: LlmInference? = null
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val capThread = HandlerThread("cap").also { it.start() }
    private val capHandler = Handler(capThread.looper)
    @Volatile private var latest: Bitmap? = null
    private var lastFrame = 0L
    private var paused = false
    private var busy = false
    private var preferOffline = true
    private var errors = 0
    private var started = false
    private var lastQ = ""; private var lastA = ""

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        if (i?.action == "STOP") { shutdown(); return START_NOT_STICKY }
        if (started) return START_NOT_STICKY
        started = true
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("asist", "Asistente", NotificationManager.IMPORTANCE_LOW))
        val stop = android.app.PendingIntent.getService(this, 1, Intent(this, AssistantService::class.java).setAction("STOP"), android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "asist").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Asistente Inteligente").setContentText("Activo · toca para detener").setContentIntent(stop).build()
        startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        buildOverlay()
        val code = i?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data = i?.getParcelableExtra<Intent>("data")
        if (data != null) try { startCapture(code, data) } catch (e: Exception) { say("No pude capturar la pantalla") }
        val model = i?.getStringExtra("model") ?: ""
        tts = TextToSpeech(this) { st -> if (st == TextToSpeech.SUCCESS) { tts?.language = Locale.getDefault(); ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { main.post { orb.state = OrbView.S.SPEAKING } }
                override fun onDone(id: String?) { main.post { busy = false; listen() } }
                @Deprecated("x") override fun onError(id: String?) { main.post { busy = false; listen() } }
            }) } }
        Thread {
            try {
                llm = LlmInference.createFromOptions(this, LlmInference.LlmInferenceOptions.builder().setModelPath(model).setMaxTokens(1280).build())
                main.post { say("Listo. Puedes hablarme."); listen() }
            } catch (e: Exception) { main.post { caption.text = "Error al cargar el modelo"; orb.state = OrbView.S.PAUSED } }
        }.start()
        return START_NOT_STICKY
    }

    // ---------- Esfera flotante ----------
    private fun buildOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        orb = OrbView(this)
        caption = TextView(this).apply { textSize = 11f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER; maxLines = 3; setShadowLayer(4f, 0f, 0f, 0xFF000000.toInt()); text = "Cargando modelo…" }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(orb, LinearLayout.LayoutParams((130 * d).toInt(), (130 * d).toInt()))
        root.addView(caption, LinearLayout.LayoutParams((130 * d).toInt(), -2))
        lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = 20; y = 300 }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        root.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> { val dx = (e.rawX - sx).toInt(); val dy = (e.rawY - sy).toInt(); if (Math.abs(dx) + Math.abs(dy) > 12) moved = true; if (moved) { lp.x = ox + dx; lp.y = oy + dy; wm.updateViewLayout(root, lp) } }
                MotionEvent.ACTION_UP -> if (!moved) togglePause()
            }
            true
        }
        wm.addView(root, lp)
    }

    private fun togglePause() {
        paused = !paused
        if (paused) { recognizer?.cancel(); tts?.stop(); busy = false; orb.state = OrbView.S.PAUSED; caption.text = "En pausa · toca para hablar" }
        else { caption.text = ""; listen() }
    }

    private fun say(t: String) { caption.text = t }

    // ---------- Voz ----------
    private fun listen() {
        if (paused || busy || llm == null) return
        main.post {
            try {
                recognizer?.destroy()
                recognizer = SpeechRecognizer.createSpeechRecognizer(this)
                recognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) { orb.state = OrbView.S.LISTENING }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rms: Float) { orb.level = ((rms + 2f) / 12f).coerceIn(0f, 1f) }
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() { orb.level = 0f }
                    override fun onError(err: Int) {
                        errors++
                        if (err == 12 || err == 13 || errors > 3) preferOffline = false
                        if (err == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { caption.text = "Falta el permiso de micrófono"; return }
                        main.postDelayed({ listen() }, if (err == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200 else 500)
                    }
                    override fun onResults(r: Bundle?) {
                        errors = 0
                        val t = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (t.isNullOrBlank()) { listen(); return }
                        handle(t)
                    }
                    override fun onPartialResults(p: Bundle?) {}
                    override fun onEvent(t: Int, p: Bundle?) {}
                })
                val it = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag()).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
                recognizer?.startListening(it)
            } catch (e: Exception) { main.postDelayed({ listen() }, 2000) }
        }
    }

    // ---------- Cerebro ----------
    private fun handle(q: String) {
        busy = true; orb.state = OrbView.S.THINKING; caption.text = q
        Thread {
            val screen = try { screenText() } catch (e: Exception) { "" }
            val acc = AssistantAccessibility.instance != null
            val sys = "Eres Asistente Inteligente, un asistente que habla en español con respuestas muy breves (máximo 3 frases), pensadas para decirse en voz alta, sin listas ni emojis." +
                (if (acc) " Si el usuario te pide tocar o abrir algo de la pantalla, escribe al final una línea exacta: ACCION: TOCAR <texto del botón>, o ACCION: ATRAS, o ACCION: INICIO." else "") +
                (if (screen.isNotEmpty()) "\nTexto visible ahora en la pantalla del usuario: $screen" else "")
            val hist = if (lastQ.isNotEmpty()) "<|im_start|>user\n$lastQ<|im_end|>\n<|im_start|>assistant\n$lastA<|im_end|>\n" else ""
            val prompt = "<|im_start|>system\n$sys<|im_end|>\n$hist<|im_start|>user\n$q<|im_end|>\n<|im_start|>assistant\n"
            var out = try { llm?.generateResponse(prompt) ?: "" } catch (e: Exception) { "Hubo un error al pensar la respuesta." }
            out = out.replace("<|im_end|>", "").trim()
            lastQ = q.take(200); lastA = out.take(300)
            var spoken = out
            val m = Regex("ACCION:\\s*(TOCAR|ATRAS|ATRÁS|INICIO)\\s*(.*)", RegexOption.IGNORE_CASE).find(out)
            if (m != null) {
                spoken = out.replace(m.value, "").trim()
                val a = AssistantAccessibility.instance
                val kind = m.groupValues[1].uppercase()
                main.post { when { a == null -> {} kind.startsWith("TOCAR") -> if (!a.clickText(m.groupValues[2].trim())) say("No encontré ese botón") ; kind.startsWith("ATR") -> a.back(); else -> a.home() } }
                if (spoken.isBlank()) spoken = "Hecho."
            }
            main.post { speak(spoken.ifBlank { "No supe qué responder." }) }
        }.start()
    }

    private fun speak(t: String) {
        caption.text = t.take(120)
        if (!ttsReady) { busy = false; listen(); return }
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u" + System.currentTimeMillis())
    }

    // ---------- Pantalla ----------
    private fun startCapture(code: Int, data: Intent) {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val pr = mpm.getMediaProjection(code, data); projection = pr
        pr.registerCallback(object : MediaProjection.Callback() { override fun onStop() { main.post { caption.text = "Captura detenida" } } }, capHandler)
        val dm = resources.displayMetrics
        val w = (dm.widthPixels / 2) and 1.inv(); val h = (dm.heightPixels / 2) and 1.inv()
        val rd = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2); reader = rd
        rd.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrame > 700) {
                    lastFrame = now
                    val pl = img.planes[0]; val rw = pl.rowStride / pl.pixelStride
                    val bm = Bitmap.createBitmap(rw, h, Bitmap.Config.ARGB_8888); bm.copyPixelsFromBuffer(pl.buffer)
                    latest = if (rw != w) Bitmap.createBitmap(bm, 0, 0, w, h) else bm
                }
            } catch (e: Exception) {} finally { img.close() }
        }, capHandler)
        vd = pr.createVirtualDisplay("asistente", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rd.surface, null, capHandler)
    }

    private fun screenText(): String {
        AssistantAccessibility.instance?.let { val t = it.screenText(700); if (t.isNotEmpty()) return t }
        val bm = latest ?: return ""
        val res = Tasks.await(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bm, 0)))
        return res.text.replace("\n", " | ").take(700)
    }

    private fun shutdown() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        try { vd?.release(); reader?.close(); projection?.stop() } catch (_: Exception) {}
        try { wm.removeView(root) } catch (_: Exception) {}
        try { llm?.close() } catch (_: Exception) {}
        capThread.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onDestroy() { super.onDestroy(); if (started) try { wm.removeView(root) } catch (_: Exception) {} }
}
