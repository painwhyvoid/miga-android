package com.github.kr328.clash.warp.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.github.kr328.clash.R
import kotlin.math.roundToInt

/**
 * Floating iOS Liquid Glass Tab Bar inspired by `millkivey/liquid-glass` (`data-glass="tabs"`):
 * - Frosted multi-layer glass capsule with specular top hairline
 * - Sliding liquid glass droplet indicator with spring physics
 * - Supports both tap switching and dragging the droplet across tabs
 */
class AppleLiquidTabBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    data class TabItem(
        val id: Int,
        val title: String,
        val iconRes: Int,
    )

    private val density = resources.displayMetrics.density
    private val tabs = mutableListOf<TabItem>()
    private val tabIcons = mutableListOf<ImageView>()
    private val tabLabels = mutableListOf<TextView>()

    private var selectedIndex = 0
    private var onTabSelected: ((Int) -> Unit)? = null

    private val dropSpring = AppleGlassPhysics.Spring1D(0f, 0f, stiffness = 340f, damping = 26f)
    private val dropScaleSpring = AppleGlassPhysics.Spring1D(1f, 1f, stiffness = 380f, damping = 24f)
    private var animRunning = false
    private var lastFrameNs = 0L
    private var dragging = false

    private val capsuleRect = RectF()
    private val dropRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dropFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dropStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val choreographer = Choreographer.getInstance()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNs: Long) {
            val dt = if (lastFrameNs == 0L) 0.016f else (frameTimeNs - lastFrameNs) / 1_000_000_000f
            lastFrameNs = frameTimeNs

            val a1 = dropSpring.step(dt)
            val a2 = dropScaleSpring.step(dt)
            invalidate()

            if (a1 || a2) {
                choreographer.postFrameCallback(this)
            } else {
                animRunning = false
                lastFrameNs = 0L
            }
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        val pad = (6 * density).toInt()
        setPadding(pad, pad, pad, pad)
    }

    fun setTabs(items: List<TabItem>, initialIndex: Int = 0, listener: (Int) -> Unit) {
        tabs.clear()
        tabIcons.clear()
        tabLabels.clear()
        removeAllViews()

        tabs.addAll(items)
        onTabSelected = listener
        selectedIndex = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        dropSpring.snapTo(selectedIndex.toFloat())

        for ((index, item) in items.withIndex()) {
            val cell = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                setPadding((2 * density).toInt(), (4 * density).toInt(), (2 * density).toInt(), (4 * density).toInt())
                contentDescription = item.title
            }
            val icon = ImageView(context).apply {
                setImageResource(item.iconRes)
                val size = (21 * density).toInt()
                layoutParams = LayoutParams(size, size)
            }
            val label = TextView(context).apply {
                text = item.title
                textSize = 10.5f
                maxLines = 1
                isSingleLine = true
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            cell.addView(icon)
            cell.addView(label)
            addView(cell)
            tabIcons.add(icon)
            tabLabels.add(label)
        }
        updateItemColors()
        invalidate()
    }

    fun selectIndex(index: Int, notify: Boolean = false) {
        if (tabs.isEmpty()) return
        val clamped = index.coerceIn(0, tabs.lastIndex)
        val changed = clamped != selectedIndex
        selectedIndex = clamped
        if (AppleGlassPhysics.isReducedMotion(context)) {
            dropSpring.snapTo(clamped.toFloat())
            dropScaleSpring.snapTo(1f)
            invalidate()
        } else {
            dropSpring.target = clamped.toFloat()
            ensureAnim()
        }
        updateItemColors()
        if (notify && changed) {
            onTabSelected?.invoke(tabs[clamped].id)
        }
    }

    private fun updateItemColors() {
        val activeColor = ContextCompat.getColor(context, R.color.apple_accent_blue)
        val inactiveColor = ContextCompat.getColor(context, R.color.apple_text_secondary)
        for (i in tabs.indices) {
            val c = if (i == selectedIndex) activeColor else inactiveColor
            tabIcons[i].setColorFilter(c)
            tabLabels[i].setTextColor(c)
        }
    }

    private fun ensureAnim() {
        if (!animRunning) {
            animRunning = true
            lastFrameNs = 0L
            choreographer.postFrameCallback(frameCallback)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabs.isEmpty() || width <= 0) return false
        val innerW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val tabW = innerW / tabs.size
        val localX = (event.x - paddingLeft).coerceIn(0f, innerW - 1f)
        val floatIdx = (localX / tabW).coerceIn(0f, (tabs.size - 1).toFloat())
        val reduced = AppleGlassPhysics.isReducedMotion(context)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                if (!reduced) {
                    dropScaleSpring.target = 1.06f
                    dropSpring.target = floatIdx
                    ensureAnim()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging && !reduced) {
                    dropSpring.target = floatIdx
                    ensureAnim()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                dropScaleSpring.target = 1f
                val targetIdx = floatIdx.roundToInt().coerceIn(0, tabs.lastIndex)
                selectIndex(targetIdx, notify = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val isDark = AppleGlassPhysics.isNightMode(context)
        val radius = h / 2f

        // 1. Floating glass capsule
        capsuleRect.set(0.5f * density, 0.5f * density, w - 0.5f * density, h - 0.5f * density)
        bgPaint.color = ContextCompat.getColor(context, R.color.apple_glass_fill_pill)
        canvas.drawRoundRect(capsuleRect, radius, radius, bgPaint)

        // 2. Top specular rim reflection
        topSheenPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            h * 0.5f,
            Color.argb(if (isDark) 42 else 150, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(capsuleRect, radius, radius, topSheenPaint)

        // 3. Capsule border
        strokePaint.strokeWidth = 1f * density
        strokePaint.color = ContextCompat.getColor(context, R.color.apple_glass_stroke)
        canvas.drawRoundRect(capsuleRect, radius, radius, strokePaint)

        // 4. Sliding Liquid Glass Droplet Pill behind active tab
        if (tabs.isNotEmpty()) {
            val innerLeft = paddingLeft.toFloat()
            val innerW = (w - paddingLeft - paddingRight).coerceAtLeast(1f)
            val tabW = innerW / tabs.size
            val pos = dropSpring.value.coerceIn(0f, (tabs.size - 1).toFloat())
            val scale = dropScaleSpring.value

            val dropCenterX = innerLeft + (pos + 0.5f) * tabW
            val halfW = (tabW * 0.48f) * scale
            val halfH = ((h - paddingTop - paddingBottom) * 0.48f) * scale
            val cy = h / 2f

            dropRect.set(dropCenterX - halfW, cy - halfH, dropCenterX + halfW, cy + halfH)
            val dropRadius = halfH

            val accent = ContextCompat.getColor(context, R.color.apple_accent_blue)
            dropFillPaint.shader = LinearGradient(
                dropRect.left,
                dropRect.top,
                dropRect.left,
                dropRect.bottom,
                if (isDark) Color.argb(66, 255, 255, 255) else Color.argb(230, 255, 255, 255),
                Color.argb(if (isDark) 34 else 26, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(dropRect, dropRadius, dropRadius, dropFillPaint)

            dropStrokePaint.strokeWidth = 1f * density
            dropStrokePaint.color = if (isDark) Color.argb(80, 255, 255, 255) else Color.argb(55, 0, 122, 255)
            canvas.drawRoundRect(dropRect, dropRadius, dropRadius, dropStrokePaint)
        }
    }
}
