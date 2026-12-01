package com.adri.asistente

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Esfera con visualizador de audio. */
class OrbView(c: Context) : View(c) {
    enum class S { PAUSED, LISTENING, THINKING, SPEAKING, LOADING }
    var state = S.LOADING
    var level = 0f
    private var smooth = 0f
    private var phase = 0f
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private fun colors(): Pair<Int, Int> = when (state) {
        S.LISTENING -> Pair(Color.rgb(120, 230, 255), Color.rgb(40, 90, 255))
        S.THINKING -> Pair(Color.rgb(220, 160, 255), Color.rgb(110, 40, 200))
        S.SPEAKING -> Pair(Color.rgb(150, 255, 190), Color.rgb(20, 150, 90))
        S.LOADING -> Pair(Color.rgb(255, 220, 140), Color.rgb(200, 110, 20))
        S.PAUSED -> Pair(Color.rgb(170, 170, 180), Color.rgb(70, 70, 85))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val cx = w / 2; val cy = height / 2f
        val target = when (state) {
            S.SPEAKING -> 0.35f + 0.3f * abs(sin(phase * 3f)) + 0.2f * abs(sin(phase * 7.3f))
            S.THINKING -> 0.2f + 0.15f * sin(phase * 4f)
            S.LOADING -> 0.15f + 0.1f * sin(phase * 2f)
            S.PAUSED -> 0.02f
            else -> level
        }
        smooth += (target - smooth) * 0.25f
        phase += 0.05f
        val (a, b) = colors()
        val r0 = w * 0.25f * (1f + smooth * 0.25f)
        core.shader = RadialGradient(cx - r0 * 0.3f, cy - r0 * 0.3f, r0 * 1.4f, a, b, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r0, core)
        bar.color = a; bar.strokeWidth = w * 0.022f
        val n = 40
        for (i in 0 until n) {
            val ang = (2 * PI * i / n).toFloat()
            val wob = 0.5f + 0.5f * sin(phase * 3f + i * 0.9f)
            val len = w * (0.02f + 0.16f * smooth.coerceIn(0f, 1f) * wob)
            val s = r0 * 1.18f; val e = s + len
            canvas.drawLine(cx + cos(ang) * s, cy + sin(ang) * s, cx + cos(ang) * e, cy + sin(ang) * e, bar)
        }
        postInvalidateOnAnimation()
    }
}
