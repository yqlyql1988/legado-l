package io.legado.app.ui.widget.recycler.scroller

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.ScrollView
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.lib.theme.accentColor
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.getCompatColor
import kotlin.math.max

/** A bounded, draggable vertical scrollbar for a list embedded in a page. */
class FastScrollScrollView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ScrollView(context, attrs) {

    private val density = resources.displayMetrics.density
    private val trackWidth = 2f * density
    private val handleWidth = 8f * density
    private val handleMinHeight = 40f * density
    private val edgeTouchWidth = 32f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleRect = RectF()
    private var draggingHandle = false
    private var handleTouchOffset = 0f

    init {
        isVerticalScrollBarEnabled = false
        setWillNotDraw(false)
    }

    /**
     * A detail list is measured inside a page-level RecyclerView with an
     * unspecified height. Let short lists keep their natural height, while
     * long lists occupy the available screen and scroll inside their own
     * bounded area. This keeps the detail handle and scrollbar beside the
     * list instead of turning them into a page-level scrollbar.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            val viewport = rootView.height.takeIf { it > 0 }
                ?: resources.displayMetrics.heightPixels
            val maxHeight = (viewport - 96f * density).toInt()
                .coerceAtLeast((160f * density).toInt())
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private val scrollRange: Int
        get() = ((getChildAt(0)?.height ?: 0) - height).coerceAtLeast(0)

    private fun handleHeight(): Float {
        val range = scrollRange
        if (range <= 0) return 0f
        return max(handleMinHeight, height * height.toFloat() / (height + range))
            .coerceAtMost(height.toFloat())
    }

    private fun handleTop(): Float {
        val range = scrollRange
        val travel = (height - handleHeight()).coerceAtLeast(0f)
        return if (range <= 0) 0f else travel * scrollY / range
    }

    private fun isHandleArea(x: Float) = x >= width - edgeTouchWidth && scrollRange > 0

    private fun updateFromTouch(y: Float) {
        val handleHeight = handleHeight()
        val travel = (height - handleHeight).coerceAtLeast(0f)
        if (travel <= 0f) return
        val target = (y - handleTouchOffset - handleHeight / 2f).coerceIn(0f, travel)
        scrollTo(0, (target / travel * scrollRange).toInt())
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isHandleArea(event.x)) {
            val top = handleTop()
            val handleHeight = handleHeight()
            if (event.y in top..(top + handleHeight)) {
                draggingHandle = true
                handleTouchOffset = event.y - top
            } else {
                draggingHandle = true
                handleTouchOffset = handleHeight / 2f
                updateFromTouch(event.y)
            }
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (draggingHandle) return true
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (draggingHandle) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> updateFromTouch(event.y)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    draggingHandle = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            invalidate()
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val range = scrollRange
        if (range <= 0 || !isVisible) return
        val handleHeight = handleHeight()
        val centerX = width - 10f * density
        paint.color = ColorUtils.blendColors(context.backgroundColor, context.getCompatColor(R.color.primaryText), .28f)
        paint.strokeWidth = trackWidth
        canvas.drawLine(centerX, 8f * density, centerX, height - 8f * density, paint)
        paint.color = context.accentColor
        handleRect.set(
            centerX - handleWidth / 2f,
            handleTop(),
            centerX + handleWidth / 2f,
            handleTop() + handleHeight,
        )
        canvas.drawRoundRect(handleRect, handleWidth / 2f, handleWidth / 2f, paint)
    }
}
