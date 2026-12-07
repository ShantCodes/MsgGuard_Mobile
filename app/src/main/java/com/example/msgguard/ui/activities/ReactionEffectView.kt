package com.example.msgguard.ui.activities

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Small, self-contained reaction burst. Each currently supported MsgGuard
 * reaction gets its own motion and particle treatment without adding assets
 * or changing the reaction picker.
 */
internal class ReactionEffectView(
    context: Context,
    private val emoji: String,
    private val onFinished: (ReactionEffectView) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private var progress = 0f
    private var animator: ValueAnimator? = null

    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
        textSize = 52f * density
    }
    private val effectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f * density
    }

    private data class Particle(val angle: Double, val distance: Float, val size: Float, val glyph: String)
    private val particles = when (emoji) {
        "❤️" -> makeParticles("❤", 9, 34f, 68f)
        "😂" -> makeParticles("💧", 8, 30f, 66f)
        "‼️" -> makeParticles("!", 9, 38f, 72f)
        "❓" -> makeParticles("?", 7, 34f, 62f)
        "👎" -> makeParticles("✦", 7, 32f, 62f)
        else -> makeParticles("✦", 8, 34f, 68f) // 👍
    }

    private fun makeParticles(glyph: String, count: Int, minDistance: Float, maxDistance: Float): List<Particle> =
        List(count) { index ->
            val angle = (2.0 * PI * index / count) - PI / 2.0
            val distance = minDistance + ((index * 17) % (maxDistance - minDistance).toInt()).toFloat()
            Particle(angle, distance, (5 + index % 4).toFloat(), glyph)
        }

    fun start() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 980L
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onFinished(this@ReactionEffectView)
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val save = canvas.save()
        val cx = width / 2f
        val cy = height / 2f
        canvas.translate(cx, cy)

        drawParticles(canvas)
        drawReactionRing(canvas)

        val scale = when (emoji) {
            "❤️" -> when {
                progress < 0.22f -> 0.45f + progress / 0.22f * 0.9f
                progress < 0.42f -> 1.35f - (progress - 0.22f) / 0.20f * 0.22f
                progress < 0.58f -> 1.13f + sin((progress - 0.42f) * PI / 0.16f).toFloat() * 0.13f
                else -> 1.13f - ((progress - 0.58f) / 0.42f) * 0.13f
            }
            "😂" -> 0.55f + (if (progress < 0.72f) progress / 0.72f else 1f) * 0.48f
            "‼️" -> 0.45f + (1f - (1f - progress).let { it * it }) * 0.58f
            "❓" -> 0.55f + minOf(progress / 0.28f, 1f) * 0.48f
            else -> 0.45f + minOf(progress / 0.24f, 1f) * 0.58f
        }
        val rotation = when (emoji) {
            "😂" -> sin(progress * 7.0 * PI).toFloat() * 9f * (1f - progress)
            "❓" -> sin(progress * 2.0 * PI).toFloat() * 13f * (1f - progress)
            "👎" -> -8f * (1f - progress)
            "‼️" -> sin(progress * 4.0 * PI).toFloat() * 5f * (1f - progress)
            else -> 0f
        }

        canvas.rotate(rotation)
        canvas.scale(scale, scale)
        emojiPaint.alpha = ((1f - (progress * progress * 0.72f)).coerceIn(0f, 1f) * 255).toInt()
        canvas.drawText(emoji, 0f, -((emojiPaint.ascent() + emojiPaint.descent()) / 2f), emojiPaint)
        canvas.restoreToCount(save)
    }

    private fun drawParticles(canvas: Canvas) {
        val travel = (progress * (1.15f - progress * 0.15f)).coerceAtLeast(0f)
        val fade = ((1f - progress) * 255).toInt().coerceIn(0, 255)
        particles.forEachIndexed { index, particle ->
            val distance = particle.distance * density * travel
            val x = cos(particle.angle).toFloat() * distance
            val y = sin(particle.angle).toFloat() * distance
            val size = particle.size * density * (0.7f + (1f - progress) * 0.45f)
            when (emoji) {
                "❤️" -> {
                    effectPaint.color = Color.rgb(244, 63, 94)
                    effectPaint.alpha = fade
                    effectPaint.textSize = size * 2.2f
                    effectPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText(particle.glyph, x, y, effectPaint)
                }
                "😂" -> {
                    effectPaint.color = Color.rgb(77, 190, 255)
                    effectPaint.alpha = fade
                    canvas.drawOval(x - size * 0.42f, y - size, x + size * 0.42f, y + size, effectPaint)
                    effectPaint.color = Color.WHITE
                    effectPaint.alpha = (fade * 0.8f).toInt()
                    canvas.drawCircle(x - size * 0.12f, y - size * 0.3f, size * 0.12f, effectPaint)
                }
                "‼️" -> {
                    strokePaint.color = Color.rgb(255, 105, 75)
                    strokePaint.alpha = fade
                    val length = size * 1.8f
                    canvas.drawLine(x, y, x + cos(particle.angle).toFloat() * length, y + sin(particle.angle).toFloat() * length, strokePaint)
                }
                "❓" -> {
                    effectPaint.color = Color.rgb(91, 155, 255)
                    effectPaint.alpha = fade
                    effectPaint.textSize = size * 2.1f
                    effectPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText("?", x, y, effectPaint)
                }
                else -> {
                    effectPaint.color = if (emoji == "👎") Color.rgb(111, 170, 255) else Color.rgb(255, 205, 70)
                    effectPaint.alpha = fade
                    drawSparkle(canvas, x, y, size * 0.8f)
                }
            }
        }
    }

    private fun drawReactionRing(canvas: Canvas) {
        if (emoji != "❤️" && emoji != "‼️") return
        val radius = (22f + progress * 42f) * density
        strokePaint.color = if (emoji == "❤️") Color.rgb(244, 63, 94) else Color.rgb(255, 130, 90)
        strokePaint.alpha = ((1f - progress) * 125).toInt().coerceIn(0, 125)
        strokePaint.strokeWidth = 2f * density
        canvas.drawCircle(0f, 0f, radius, strokePaint)
    }

    private fun drawSparkle(canvas: Canvas, x: Float, y: Float, radius: Float) {
        val path = android.graphics.Path().apply {
            moveTo(x, y - radius)
            lineTo(x + radius * 0.25f, y - radius * 0.25f)
            lineTo(x + radius, y)
            lineTo(x + radius * 0.25f, y + radius * 0.25f)
            lineTo(x, y + radius)
            lineTo(x - radius * 0.25f, y + radius * 0.25f)
            lineTo(x - radius, y)
            lineTo(x - radius * 0.25f, y - radius * 0.25f)
            close()
        }
        canvas.drawPath(path, effectPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
