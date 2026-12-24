package com.github.kr328.clash.warp.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.content.ContextCompat
import com.github.kr328.clash.R

/**
 * Restrained abstract ambient glass backdrop that reacts subtly to VPN state:
 * - DISCONNECTED: calm neutral slate
 * - CONNECTING: soft breathing Apple Blue
 * - CONNECTED: calm Apple Green aura
 * - ERROR: muted Apple Red
 * Respects system reduced-motion setting and stops animation when detached.
 */
class AppleAmbientBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var visualState: VpnVisualState = VpnVisualState.DISCONNECTED
        set(value) {
            if (field != value) {
                field = value
                updateAnimationState()
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pulseFactor = 0f
    private var animator: ValueAnimator? = null

    private fun updateAnimationState() {
        animator?.cancel()
        animator = null
        if (AppleGlassPhysics.isReducedMotion(context)) {
            pulseFactor = 0f
            return
        }
        if (visualState == VpnVisualState.CONNECTING || visualState == VpnVisualState.CONNECTED) {
            val dur = if (visualState == VpnVisualState.CONNECTING) 1400L else 3600L
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dur
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    pulseFactor = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            pulseFactor = 0f
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val isDark = AppleGlassPhysics.isNightMode(context)
        val accent = when (visualState) {
            VpnVisualState.CONNECTED -> ContextCompat.getColor(context, R.color.apple_state_connected)
            VpnVisualState.CONNECTING -> ContextCompat.getColor(context, R.color.apple_state_connecting)
            VpnVisualState.ERROR -> ContextCompat.getColor(context, R.color.apple_state_error)
            VpnVisualState.DISCONNECTED -> ContextCompat.getColor(context, R.color.apple_state_disconnected)
        }

        val cx = w * 0.5f
        val cy = h * 0.5f
        val baseRadius = minOf(w, h) * 0.56f
        val radius = baseRadius * (1f + pulseFactor * 0.08f)

        val alpha = when (visualState) {
            VpnVisualState.DISCONNECTED -> if (isDark) 28 else 18
            VpnVisualState.CONNECTING -> if (isDark) (54 + (pulseFactor * 26).toInt()) else (34 + (pulseFactor * 18).toInt())
            VpnVisualState.CONNECTED -> if (isDark) (46 + (pulseFactor * 16).toInt()) else (28 + (pulseFactor * 12).toInt())
            VpnVisualState.ERROR -> if (isDark) 48 else 28
        }

        paint.shader = RadialGradient(
            cx,
            cy,
            radius.coerceAtLeast(1f),
            intArrayOf(
                Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, paint)
    }
}
