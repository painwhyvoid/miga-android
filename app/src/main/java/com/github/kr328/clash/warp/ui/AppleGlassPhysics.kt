package com.github.kr328.clash.warp.ui

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Interruptible damped-harmonic spring physics & touch attachment
 * faithfully reproducing `millkivey/apple-buttons` on native Android (no WebView):
 * - Grows under the finger (does not shrink)
 * - Leans toward finger movement with subtle squash-and-stretch
 * - Interruptible spring bounce-back on release
 * - Respects system reduced-motion setting (`ANIMATOR_DURATION_SCALE == 0`)
 */
object AppleGlassPhysics {

    class Spring1D(
        var value: Float = 0f,
        var target: Float = 0f,
        private val stiffness: Float = 380f,
        private val damping: Float = 24f,
    ) {
        var velocity: Float = 0f

        fun step(dtSec: Float): Boolean {
            val dt = dtSec.coerceIn(0.001f, 0.032f)
            val force = (target - value) * stiffness
            val damper = velocity * damping
            val accel = force - damper
            velocity += accel * dt
            value += velocity * dt
            val settled = abs(target - value) < 0.0008f && abs(velocity) < 0.002f
            if (settled) {
                value = target
                velocity = 0f
            }
            return !settled
        }

        fun snapTo(v: Float) {
            value = v
            target = v
            velocity = 0f
        }
    }

    fun isReducedMotion(context: Context): Boolean {
        return runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    fun isNightMode(context: Context): Boolean {
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Attaches Apple Buttons spring growth + subtle lean physics to any existing View
     * without interfering with its OnClickListener or accessibility semantics.
     */
    fun attach(
        view: View,
        growDp: Float = 4.5f,
        leanDp: Float = 5f,
    ) {
        val density = view.resources.displayMetrics.density
        val growPx = growDp * density
        val leanPx = leanDp * density

        val scaleXSpring = Spring1D(value = 1f, target = 1f, stiffness = 420f, damping = 26f)
        val scaleYSpring = Spring1D(value = 1f, target = 1f, stiffness = 420f, damping = 26f)
        val transXSpring = Spring1D(value = 0f, target = 0f, stiffness = 360f, damping = 24f)
        val transYSpring = Spring1D(value = 0f, target = 0f, stiffness = 360f, damping = 24f)

        var running = false
        var lastFrameNs = 0L
        var downX = 0f
        var downY = 0f

        val choreographer = Choreographer.getInstance()
        lateinit var frameCallback: Choreographer.FrameCallback
        frameCallback = Choreographer.FrameCallback { frameTimeNs ->
            val dt = if (lastFrameNs == 0L) 0.016f else (frameTimeNs - lastFrameNs) / 1_000_000_000f
            lastFrameNs = frameTimeNs

            val a1 = scaleXSpring.step(dt)
            val a2 = scaleYSpring.step(dt)
            val a3 = transXSpring.step(dt)
            val a4 = transYSpring.step(dt)

            view.scaleX = scaleXSpring.value
            view.scaleY = scaleYSpring.value
            view.translationX = transXSpring.value
            view.translationY = transYSpring.value

            if (a1 || a2 || a3 || a4) {
                choreographer.postFrameCallback(frameCallback)
            } else {
                running = false
                lastFrameNs = 0L
            }
        }

        fun ensureRunning() {
            if (!running) {
                running = true
                lastFrameNs = 0L
                choreographer.postFrameCallback(frameCallback)
            }
        }

        view.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            val reduced = isReducedMotion(v.context)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    if (!reduced) {
                        val w = v.width.coerceAtLeast(1).toFloat()
                        val h = v.height.coerceAtLeast(1).toFloat()
                        val sx = ((w + growPx * 2f) / w).coerceIn(1.015f, 1.07f)
                        val sy = ((h + growPx * 2f) / h).coerceIn(1.015f, 1.07f)
                        scaleXSpring.target = sx
                        scaleYSpring.target = sy
                        ensureRunning()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!reduced && leanPx > 0f) {
                        val dx = (event.x - downX).coerceIn(-leanPx * 4f, leanPx * 4f)
                        val dy = (event.y - downY).coerceIn(-leanPx * 4f, leanPx * 4f)
                        val tx = (dx / (leanPx * 4f)) * leanPx
                        val ty = (dy / (leanPx * 4f)) * leanPx
                        transXSpring.target = tx
                        transYSpring.target = ty

                        val w = v.width.coerceAtLeast(1).toFloat()
                        val h = v.height.coerceAtLeast(1).toFloat()
                        val baseSx = ((w + growPx * 2f) / w).coerceIn(1.015f, 1.07f)
                        val baseSy = ((h + growPx * 2f) / h).coerceIn(1.015f, 1.07f)
                        val pull = (hypot(tx, ty) / leanPx).coerceIn(0f, 1f) * 0.02f
                        scaleXSpring.target = baseSx + if (abs(tx) >= abs(ty)) pull else -pull * 0.6f
                        scaleYSpring.target = baseSy + if (abs(ty) > abs(tx)) pull else -pull * 0.6f
                        ensureRunning()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scaleXSpring.target = 1f
                    scaleYSpring.target = 1f
                    transXSpring.target = 0f
                    transYSpring.target = 0f
                    ensureRunning()
                }
            }
            // Return false so normal click / ripple / accessibility keeps working
            false
        }
    }
}
