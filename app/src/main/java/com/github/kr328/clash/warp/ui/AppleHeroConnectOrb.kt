package com.github.kr328.clash.warp.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.github.kr328.clash.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

enum class VpnVisualState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/**
 * Interactive Apple Liquid Glass central VPN connect orb:
 * - Grows under the finger with spring physics (`millkivey/apple-buttons`)
 * - Tracks finger position with a soft radial glass specular highlight
 * - Leans smoothly with touch drag and bounces back elastically
 * - Displays restrained Apple semantic state colors (gray / blue / green / red)
 */
class AppleHeroConnectOrb @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    var visualState: VpnVisualState = VpnVisualState.DISCONNECTED
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchLightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val scaleXSpring = AppleGlassPhysics.Spring1D(1f, 1f, stiffness = 360f, damping = 22f)
    private val scaleYSpring = AppleGlassPhysics.Spring1D(1f, 1f, stiffness = 360f, damping = 22f)
    private val transXSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 320f, damping = 22f)
    private val transYSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 320f, damping = 22f)
    private val glowSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 280f, damping = 24f)

    private var touchX = 0f
    private var touchY = 0f
    private var downX = 0f
    private var downY = 0f
    private var animRunning = false
    private var lastFrameNs = 0L

    private val choreographer = Choreographer.getInstance()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNs: Long) {
            val dt = if (lastFrameNs == 0L) 0.016f else (frameTimeNs - lastFrameNs) / 1_000_000_000f
            lastFrameNs = frameTimeNs

            val a1 = scaleXSpring.step(dt)
            val a2 = scaleYSpring.step(dt)
            val a3 = transXSpring.step(dt)
            val a4 = transYSpring.step(dt)
            val a5 = glowSpring.step(dt)

            scaleX = scaleXSpring.value
            scaleY = scaleYSpring.value
            translationX = transXSpring.value
            translationY = transYSpring.value
            invalidate()

            if (a1 || a2 || a3 || a4 || a5) {
                choreographer.postFrameCallback(this)
            } else {
                animRunning = false
                lastFrameNs = 0L
            }
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
    }

    private fun ensureAnim() {
        if (!animRunning) {
            animRunning = true
            lastFrameNs = 0L
            choreographer.postFrameCallback(frameCallback)
        }
    }

    fun stateAccentColor(): Int = when (visualState) {
        VpnVisualState.CONNECTED -> ContextCompat.getColor(context, R.color.apple_state_connected)
        VpnVisualState.CONNECTING -> ContextCompat.getColor(context, R.color.apple_state_connecting)
        VpnVisualState.ERROR -> ContextCompat.getColor(context, R.color.apple_state_error)
        VpnVisualState.DISCONNECTED -> ContextCompat.getColor(context, R.color.apple_state_disconnected)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        val reduced = AppleGlassPhysics.isReducedMotion(context)
        val leanPx = 10f * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.x
                touchY = event.y
                downX = event.x
                downY = event.y
                glowSpring.target = 1f
                if (!reduced) {
                    // Grows smoothly under finger (+7%)
                    scaleXSpring.target = 1.07f
                    scaleYSpring.target = 1.07f
                }
                ensureAnim()
            }
            MotionEvent.ACTION_MOVE -> {
                touchX = event.x
                touchY = event.y
                if (!reduced) {
                    val dx = (event.x - downX).coerceIn(-leanPx * 4f, leanPx * 4f)
                    val dy = (event.y - downY).coerceIn(-leanPx * 4f, leanPx * 4f)
                    val tx = (dx / (leanPx * 4f)) * leanPx
                    val ty = (dy / (leanPx * 4f)) * leanPx
                    transXSpring.target = tx
                    transYSpring.target = ty
                    val pull = (hypot(tx, ty) / leanPx).coerceIn(0f, 1f) * 0.03f
                    scaleXSpring.target = 1.07f + if (abs(tx) >= abs(ty)) pull else -pull * 0.5f
                    scaleYSpring.target = 1.07f + if (abs(ty) > abs(tx)) pull else -pull * 0.5f
                }
                ensureAnim()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                glowSpring.target = 0f
                scaleXSpring.target = 1f
                scaleYSpring.target = 1f
                transXSpring.target = 0f
                transYSpring.target = 0f
                ensureAnim()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - 2f * density
        if (r <= 0f) return

        val isDark = AppleGlassPhysics.isNightMode(context)
        val accent = stateAccentColor()

        // 1. Multi-layer frosted glass base tinted subtly by VPN state
        val tintAlpha = when (visualState) {
            VpnVisualState.CONNECTED -> if (isDark) 52 else 36
            VpnVisualState.CONNECTING -> if (isDark) 52 else 36
            VpnVisualState.ERROR -> if (isDark) 48 else 32
            VpnVisualState.DISCONNECTED -> if (isDark) 24 else 16
        }
        val baseColor = ContextCompat.getColor(context, R.color.apple_glass_fill_accent)
        fillPaint.shader = RadialGradient(
            cx,
            cy - r * 0.25f,
            r * 1.15f,
            intArrayOf(
                Color.argb(tintAlpha, Color.red(accent), Color.green(accent), Color.blue(accent)),
                baseColor,
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r, fillPaint)

        // 2. Top optical specular highlight
        sheenPaint.shader = LinearGradient(
            cx,
            cy - r,
            cx,
            cy + r * 0.25f,
            Color.argb(if (isDark) 56 else 160, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r - 1f * density, sheenPaint)

        // 3. Dynamic finger-point light
        val glow = glowSpring.value.coerceIn(0f, 1f)
        if (glow > 0.01f) {
            touchLightPaint.shader = RadialGradient(
                touchX,
                touchY,
                r * 1.15f,
                intArrayOf(
                    Color.argb((glow * 96).toInt(), 255, 255, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy, r, touchLightPaint)
        }

        // 4. Subtle inner optical ring
        innerRingPaint.strokeWidth = 1f * density
        innerRingPaint.color = Color.argb(
            if (visualState == VpnVisualState.DISCONNECTED) 30 else 110,
            Color.red(accent),
            Color.green(accent),
            Color.blue(accent),
        )
        canvas.drawCircle(cx, cy, r - 6f * density, innerRingPaint)

        // 5. Outer glass specular rim
        rimPaint.strokeWidth = 1.5f * density
        rimPaint.shader = LinearGradient(
            cx,
            cy - r,
            cx,
            cy + r,
            if (visualState == VpnVisualState.DISCONNECTED) {
                ContextCompat.getColor(context, R.color.apple_glass_stroke_accent)
            } else {
                Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent))
            },
            ContextCompat.getColor(context, R.color.apple_glass_stroke),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r, rimPaint)
    }
}
