package dev.iush.cadence

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Keep controls inside the central chord. Larger type and longer pages can
 * scroll all the way into that same area, including via the watch crown. */
internal class RoundPage(context: Context, compact: Boolean = false) : ScrollView(context) {
    private val diameter = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    private val column = LinearLayout(context)
    private fun dp(d: Int) = (resources.displayMetrics.density * d).roundToInt()

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        isFocusableInTouchMode = true
        val inset = (diameter * if (compact) 0.09f else 0.16f).roundToInt()
        column.setPadding(0, inset, 0, inset)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) && event.action == MotionEvent.ACTION_SCROLL) {
            val factor = ViewConfiguration.get(context).scaledVerticalScrollFactor
            scrollBy(0, (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * factor).roundToInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun insert(view: View, fraction: Float, height: Int = WRAP_CONTENT, gap: Int = 6) {
        column.addView(view, LinearLayout.LayoutParams((fraction * diameter).roundToInt(), height).apply {
            if (column.childCount != 0) topMargin = dp(gap)
        })
    }

    fun mark() {
        insert(ImageView(context).apply {
            setImageResource(R.drawable.ic_recording)
            setColorFilter(context.getColor(R.color.coral))
            contentDescription = context.getString(R.string.watch_app_name)
        }, 0.24f, dp(26))
    }

    fun label(id: Int, size: Int = 15, color: Int = R.color.paper, bold: Boolean = false) =
        label(context.getString(id), size, color, bold)

    fun label(value: String, size: Int = 15, color: Int = R.color.paper, bold: Boolean = false) {
        insert(TextView(context).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            text = value
            textSize = size.toFloat()
            setTextColor(context.getColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }, 0.70f)
    }

    fun button(id: Int, primary: Boolean = false, narrow: Boolean = false, click: () -> Unit) {
        insert(Button(context).apply {
            setText(id)
            isAllCaps = false
            gravity = Gravity.CENTER
            filterTouchesWhenObscured = true
            typeface = Typeface.DEFAULT_BOLD
            textSize = if (primary && (id == R.string.record || id == R.string.stop)) 20f else 16f
            setTextColor(context.getColor(if (primary) R.color.ink else R.color.paper))
            val surface = GradientDrawable().apply {
                cornerRadius = dp(48).toFloat()
                setColor(context.getColor(if (primary) R.color.coral else R.color.slate))
            }
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), surface, null)
            stateListAnimator = null
            setPadding(dp(8), dp(5), dp(8), dp(5))
            minHeight = if (primary) maxOf(dp(48), (diameter * 0.29f).roundToInt()) else dp(48)
            setOnClickListener { click() }
        }, if (narrow) 0.52f else 0.71f)
    }

    fun timer(elapsedBase: Long) {
        insert(Chronometer(context).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(context.getColor(R.color.paper))
            setAutoSizeTextTypeUniformWithConfiguration(20, 38, 1, TypedValue.COMPLEX_UNIT_DIP)
            base = elapsedBase
            maxLines = 1
            start()
        }, 0.78f, dp(46), gap = 1)
    }
}
