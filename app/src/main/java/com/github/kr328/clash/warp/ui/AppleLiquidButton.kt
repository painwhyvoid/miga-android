package com.github.kr328.clash.warp.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import com.github.kr328.clash.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Native Android implementation of `millkivey/apple-buttons`:
 * - Variants: DEFAULT, TINTED, GRAY, GLASS, SMALL, ROUND
 * - Grows under the finger with interruptible spring physics
 * - Draws a dynamic radial specular glow at the exact touch point
 * - Leans subtly with drag and bounces back on release
 * - Respects system reduced-motion setting
 */
class AppleLiquidButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AppCompatTextView(context, attrs, defStyleAttr) {

    enum class Variant {
        DEFAULT,
        TINTED,
        GRAY,
        GLASS,
        SMALL,
        ROUND,
    }

    var variant: Variant = Variant.GLASS
        set(value) {
            field = value
            applyVariantStyle()
            invalidate()
        }

    var tintColor: Int = ContextCompat.getColor(context, R.color.apple_accent_blue)
        set(value) {
            field = value
            applyVariantStyle()
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val topSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchLightPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val scaleXSpring = AppleGlassPhysics.Spring1D(1f, 1f, stiffness = 420f, damping = 25f)
    private val scaleYSpring = AppleGlassPhysics.Spring1D(1f, 1f, stiffness = 420f, damping = 25f)
    private val transXSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 360f, damping = 24f)
    private val transYSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 360f, damping = 24f)
    private val glowSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 300f, damping = 26f)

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
        isClickable = true
        isFocusable = true
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        applyVariantStyle()
    }

    private fun applyVariantStyle() {
        val isDark = AppleGlassPhysics.isNightMode(context)
        val padH = when (variant) {
            Variant.SMALL -> (12 * density).toInt()
            Variant.ROUND -> (10 * density).toInt()
            else -> (16 * density).toInt()
        }
        val padV = when (variant) {
            Variant.SMALL -> (7 * density).toInt()
            Variant.ROUND -> (10 * density).toInt()
            else -> (10 * density).toInt()
        }
        setPadding(padH, padV, padH, padV)

        textSize = if (variant == Variant.SMALL) 12f else 13.5f
        setTextColor(
            when (variant) {
                Variant.DEFAULT -> Color.WHITE
                Variant.TINTED -> tintColor
                Variant.GRAY -> ContextCompat.getColor(context, R.color.apple_text_primary)
                Variant.GLASS, Variant.SMALL, Variant.ROUND ->
                    if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
            }
        )
    }

    private fun ensureAnim() {
        if (!animRunning) {
            animRunning = true
            lastFrameNs = 0L
            choreographer.postFrameCallback(frameCallback)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        val reduced = AppleGlassPhysics.isReducedMotion(context)
        val growPx = (if (variant == Variant.SMALL) 4f else 6f) * density
        val leanPx = (if (variant == Variant.SMALL) 3f else 6f) * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.x
                touchY = event.y
                downX = event.x
                downY = event.y
                glowSpring.target = 1f
                if (!reduced) {
                    val w = width.coerceAtLeast(1).toFloat()
                    val h = height.coerceAtLeast(1).toFloat()
                    scaleXSpring.target = ((w + growPx * 2f) / w).coerceIn(1.03f, 1.12f)
                    scaleYSpring.target = ((h + growPx * 2f) / h).coerceIn(1.03f, 1.12f)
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
                    val w = width.coerceAtLeast(1).toFloat()
                    val h = height.coerceAtLeast(1).toFloat()
                    val baseSx = ((w + growPx * 2f) / w).coerceIn(1.03f, 1.12f)
                    val baseSy = ((h + growPx * 2f) / h).coerceIn(1.03f, 1.12f)
                    val stretch = (hypot(tx, ty) / leanPx).coerceIn(0f, 1f) * 0.03f
                    scaleXSpring.target = baseSx + if (abs(tx) >= abs(ty)) stretch else -stretch * 0.5f
                    scaleYSpring.target = baseSy + if (abs(ty) > abs(tx)) stretch else -stretch * 0.5f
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
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            super.onDraw(canvas)
            return
        }
        val radius = if (variant == Variant.ROUND) minOf(w, h) / 2f else h / 2f
        val isDark = AppleGlassPhysics.isNightMode(context)

        rect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)

        // 1. Base fill
        bgPaint.color = when (variant) {
            Variant.DEFAULT -> tintColor
            Variant.TINTED -> Color.argb(
                if (isDark) 48 else 32,
                Color.red(tintColor),
                Color.green(tintColor),
                Color.blue(tintColor),
            )
            Variant.GRAY -> if (isDark) Color.argb(110, 58, 58, 62) else Color.argb(180, 229, 229, 234)
            Variant.GLASS, Variant.SMALL, Variant.ROUND ->
                ContextCompat.getColor(context, R.color.apple_glass_fill_pill)
        }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // 2. Top specular hairline sheen
        topSheenPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            h * 0.55f,
            Color.argb(if (isDark) 44 else 110, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(rect, radius, radius, topSheenPaint)

        // 3. Dynamic touch-point specular highlight
        val glow = glowSpring.value.coerceIn(0f, 1f)
        if (glow > 0.01f) {
            val lightRadius = max(w, h) * 0.72f
            touchLightPaint.shader = RadialGradient(
                touchX,
                touchY,
                lightRadius.coerceAtLeast(1f),
                intArrayOf(
                    Color.argb((glow * (if (variant == Variant.DEFAULT) 92 else 72)).toInt(), 255, 255, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(rect, radius, radius, touchLightPaint)
        }

        // 4. Outer crisp hairline rim
        rimPaint.strokeWidth = 1f * density
        rimPaint.color = when (variant) {
            Variant.DEFAULT -> Color.argb(64, 255, 255, 255)
            Variant.TINTED -> Color.argb(90, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
            else -> ContextCompat.getColor(context, R.color.apple_glass_stroke)
        }
        canvas.drawRoundRect(rect, radius, radius, rimPaint)

        super.onDraw(canvas)
    }
}
