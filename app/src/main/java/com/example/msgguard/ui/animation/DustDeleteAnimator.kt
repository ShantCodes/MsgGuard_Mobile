package com.example.msgguard.ui.animation

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.random.Random

/**
 * A lightweight, original particle dissolve inspired by Telegram's dust-effect deletion.
 * The target stays hidden until the caller decides whether the underlying delete succeeded.
 */
object DustDeleteAnimator {
    fun play(target: View, onFinished: (restoreTarget: () -> Unit) -> Unit) {
        val originalVisibility = target.visibility
        val restoreTarget = {
            if (target.parent != null) target.visibility = originalVisibility
        }

        if (!target.isAttachedToWindow || target.width <= 0 || target.height <= 0) {
            onFinished(restoreTarget)
            return
        }

        val root = target.rootView as? ViewGroup
        if (root == null || root.width <= 0 || root.height <= 0) {
            onFinished(restoreTarget)
            return
        }

        val bitmap = runCatching {
            Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).also {
                target.draw(Canvas(it))
            }
        }.getOrNull()

        if (bitmap == null) {
            onFinished(restoreTarget)
            return
        }

        val targetLocation = IntArray(2)
        val rootLocation = IntArray(2)
        target.getLocationOnScreen(targetLocation)
        root.getLocationOnScreen(rootLocation)

        val particles = DustParticlesView(target.context, bitmap)
        val params = FrameLayout.LayoutParams(target.width, target.height).apply {
            leftMargin = targetLocation[0] - rootLocation[0]
            topMargin = targetLocation[1] - rootLocation[1]
        }

        runCatching {
            root.addView(particles, params)
        }.onFailure {
            bitmap.recycle()
            onFinished(restoreTarget)
            return
        }

        target.visibility = View.INVISIBLE
        particles.start {
            (particles.parent as? ViewGroup)?.removeView(particles)
            if (!bitmap.isRecycled) bitmap.recycle()
            onFinished(restoreTarget)
        }
    }

    private class DustParticlesView(
        context: Context,
        private val bitmap: Bitmap
    ) : View(context) {
        private data class Particle(
            val source: Rect,
            val centerX: Float,
            val centerY: Float,
            val width: Float,
            val height: Float,
            val driftX: Float,
            val driftY: Float,
            val rotation: Float,
            val delay: Float
        )

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val particles: List<Particle>
        private var progress = 0f
        private var animator: ValueAnimator? = null

        init {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            val columns = 12
            val rows = 16
            val random = Random(7319)
            val cellWidth = widthOr(bitmap.width, columns)
            val cellHeight = widthOr(bitmap.height, rows)
            val density = resources.displayMetrics.density
            particles = buildList {
                for (row in 0 until rows) {
                    for (column in 0 until columns) {
                        val left = column * bitmap.width / columns
                        val top = row * bitmap.height / rows
                        val right = ((column + 1) * bitmap.width / columns).coerceAtLeast(left + 1)
                        val bottom = ((row + 1) * bitmap.height / rows).coerceAtLeast(top + 1)
                        val centerX = (left + right) / 2f
                        val centerY = (top + bottom) / 2f
                        val distanceX = (centerX / bitmap.width - 0.5f) * 2f
                        add(
                            Particle(
                                source = Rect(left, top, right, bottom),
                                centerX = centerX,
                                centerY = centerY,
                                width = (right - left).toFloat(),
                                height = (bottom - top).toFloat(),
                                driftX = (distanceX * 34f + random.nextFloat() * 110f - 42f) * density,
                                driftY = (random.nextFloat() * 150f - 72f) * density,
                                rotation = random.nextFloat() * 150f - 75f,
                                delay = random.nextFloat() * 0.18f
                            )
                        )
                    }
                }
            }
        }

        private fun widthOr(value: Int, divisions: Int) = (value / divisions).coerceAtLeast(1)

        fun start(onFinished: () -> Unit) {
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 620L
                interpolator = LinearInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (animator === animation) {
                            animator = null
                            onFinished()
                        }
                    }
                })
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            particles.forEach { particle ->
                val local = ((progress - particle.delay) / (1f - particle.delay)).coerceIn(0f, 1f)
                if (local <= 0f) return@forEach

                val eased = 1f - (1f - local) * (1f - local)
                val alpha = (255f * (1f - local).let { it * it }).toInt().coerceIn(0, 255)
                if (alpha == 0) return@forEach

                val scale = 1f - 0.42f * eased
                val centerX = particle.centerX + particle.driftX * eased
                val centerY = particle.centerY + particle.driftY * eased
                val halfWidth = particle.width * scale * 0.5f
                val halfHeight = particle.height * scale * 0.5f
                val destination = RectF(
                    centerX - halfWidth,
                    centerY - halfHeight,
                    centerX + halfWidth,
                    centerY + halfHeight
                )

                paint.alpha = alpha
                canvas.save()
                canvas.rotate(particle.rotation * eased, centerX, centerY)
                canvas.drawBitmap(bitmap, particle.source, destination, paint)
                canvas.restore()
            }
            paint.alpha = 255
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }
    }
}
