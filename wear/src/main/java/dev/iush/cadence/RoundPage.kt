package dev.iush.cadence

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.DynamicDrawableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Shared dp measurements for the tile and the in-app controls. The lower pill
 * narrows with the circle, but keeps a full touch target on a 160dp watch. */
internal class WatchFaceLayout(diameter: Float) {
    private val unit = diameter / 192f
    val bars = listOf(6f, 16f, 22f, 13f, 26f, 18f, 6f).map { it * unit }
    val barWidth = 3.6f * unit
    val barGap = 2.4f * unit
    val waveGap = 10f * unit
    val buttonGap = 8f * unit
    val recordWidth = 144f * unit
    val recordHeight = maxOf(48f, 58f * unit)
    val pastWidth = 116f * unit
    val pastHeight = maxOf(48f, 50f * unit)
}

/** Keep controls inside the central chord. Larger type and longer pages can
 * scroll all the way into that same area, including via the watch crown. */
internal class RoundPage(context: Context, private val compact: Boolean = false) : ScrollView(context) {
    private val diameter = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    private val face = WatchFaceLayout(diameter / resources.displayMetrics.density)
    private val column = LinearLayout(context)
    private val indicator = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(2f).toFloat()
    }
    private fun dp(d: Float) = (resources.displayMetrics.density * d).roundToInt()

    init {
        setBackgroundColor(context.getColor(R.color.ink))
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        isFocusableInTouchMode = true
        // On Home a message needs the wider upper chord, but Past can sit lower.
        if (compact) inset(0.14f, 0.05f) else inset(0.16f)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun inset(top: Float, bottom: Float = top) {
        column.setPadding(0, (diameter * top).roundToInt(), 0, (diameter * bottom).roundToInt())
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER) && event.action == MotionEvent.ACTION_SCROLL) {
            val factor = ViewConfiguration.get(context).scaledVerticalScrollFactor
            scrollBy(0, (-event.getAxisValue(MotionEvent.AXIS_SCROLL) * factor).roundToInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        val range = column.height - height
        if (range <= 0) return
        // Follow the rim, outside the widest control, only on scrollable pages.
        val cx = width / 2f
        val cy = scrollY + height / 2f
        val radius = minOf(width, height) * 0.465f
        val sweep = (50f * height / column.height).coerceIn(7f, 42f)
        val start = -25f + (50f - sweep) * scrollY.coerceIn(0, range) / range
        indicator.color = context.getColor(R.color.slate)
        canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -25f, 50f, false, indicator)
        indicator.color = context.getColor(R.color.muted)
        canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, start, sweep, false, indicator)
    }

    private fun insert(view: View, width: Int, height: Int = WRAP_CONTENT, gap: Float = face.buttonGap) {
        column.addView(view, LinearLayout.LayoutParams(width, height).apply {
            if (column.childCount != 0) topMargin = dp(gap)
        })
    }

    private fun surface(color: Int, radius: Float) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(context.getColor(color))
    }

    private fun ripple(shape: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape, null)

    fun mark() {
        if (compact) inset(0.06f)
        val wave = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = context.getString(R.string.watch_app_name)
        }
        face.bars.forEachIndexed { index, height ->
            val bar = View(context).apply { background = surface(R.color.coral, face.barWidth) }
            wave.addView(bar, LinearLayout.LayoutParams(dp(face.barWidth), dp(height)).apply {
                if (index > 0) marginStart = dp(face.barGap)
            })
        }
        insert(wave, WRAP_CONTENT)
    }

    fun label(id: Int, size: Int = 15, color: Int = R.color.paper, bold: Boolean = false, heading: Boolean = false) =
        label(context.getString(id), size, color, bold, heading)

    fun label(value: String, size: Int = 15, color: Int = R.color.paper, bold: Boolean = false, heading: Boolean = false) {
        insert(TextView(context).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            isAccessibilityHeading = heading
            text = value
            textSize = size.toFloat()
            setTextColor(context.getColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }, (0.70f * diameter).roundToInt())
    }

    /** Each timestamp and its status form one reading stop. Only interrupted
     * items have a button role, an outline and pressed feedback. */
    fun historyItem(stamp: String, status: Int, color: Int, click: (() -> Unit)? = null) {
        val item: TextView = if (click == null) TextView(context) else Button(context)
        val panel = surface(R.color.slate, 22f)
        item.apply {
            isAllCaps = false
            setSingleLine(false)
            letterSpacing = 0f
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.DEFAULT
            textSize = 14f
            setTextColor(context.getColor(R.color.paper))
            text = SpannableStringBuilder().apply {
                append(stamp.substringBefore('\n'), ForegroundColorSpan(context.getColor(R.color.muted)), SPAN_EXCLUSIVE_EXCLUSIVE)
                append('\n')
                val timeStart = length
                append(stamp.substringAfter('\n'), StyleSpan(Typeface.BOLD), SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(1.32f), timeStart, length, SPAN_EXCLUSIVE_EXCLUSIVE)
                append('\n')
                append(context.getString(status), ForegroundColorSpan(context.getColor(color)), SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            stateListAnimator = null
            if (click != null) {
                panel.setStroke(dp(1f), context.getColor(color))
                background = ripple(panel)
                filterTouchesWhenObscured = true
                setOnClickListener { click() }
            } else {
                background = panel
            }
            setPadding(dp(6f), dp(9f), dp(6f), dp(9f))
        }
        insert(item, dp(face.recordWidth))
    }

    fun button(id: Int, primary: Boolean = false, narrow: Boolean = false, click: () -> Unit) {
        val transport = id == R.string.record || id == R.string.stop
        val buttonWidth = dp(if (narrow) face.pastWidth else face.recordWidth)
        val fill = when {
            id == R.string.delete_audio || id == R.string.record -> R.color.coral
            primary -> R.color.mint
            else -> R.color.slate
        }
        insert(Button(context).apply {
            isAllCaps = false
            setSingleLine(false)
            letterSpacing = 0f
            gravity = Gravity.CENTER
            filterTouchesWhenObscured = true
            typeface = Typeface.DEFAULT_BOLD
            textSize = when {
                transport -> 20f
                id == R.string.past -> 17f
                else -> 16f
            }
            setTextColor(context.getColor(if (primary) R.color.ink else R.color.paper))
            background = ripple(surface(fill, 48f))
            stateListAnimator = null
            setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            minHeight = dp(if (primary) face.recordHeight else face.pastHeight)
            val label = context.getString(id)
            // Drop the decorative glyph before sacrificing room for larger text.
            if (transport && paint.measureText(label) + dp(36f) <= buttonWidth) {
                val icon = surface(R.color.ink, if (id == R.string.stop) 2f else 6f)
                icon.setBounds(0, 0, dp(11f), dp(11f))
                text = SpannableStringBuilder()
                    .append("\uFFFC", ImageSpan(icon, DynamicDrawableSpan.ALIGN_CENTER), SPAN_EXCLUSIVE_EXCLUSIVE)
                    .append('\u2004').append(label)
                contentDescription = label
            } else {
                text = label
            }
            setOnClickListener { click() }
        }, buttonWidth, gap = if (id == R.string.record) face.waveGap else face.buttonGap)
    }

    fun timer(elapsedBase: Long) {
        if (compact) inset(0.10f)
        insert(Chronometer(context).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "'tnum'"
            setTextColor(context.getColor(R.color.paper))
            setAutoSizeTextTypeUniformWithConfiguration(20, 38, 1, TypedValue.COMPLEX_UNIT_DIP)
            base = elapsedBase
            maxLines = 1
            start()
        }, (0.78f * diameter).roundToInt(), dp(46f), gap = 1f)
    }
}
