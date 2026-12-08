package com.espad32.controller

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View

/**
 * Shared look for the redesigned screens: deep navy surfaces, cyan accent,
 * big rounded "pill" controls with generous touch targets. Colours match
 * the launcher icon and the main screen's cyan. Amber is reserved for
 * warnings (strapping/boot pins) only.
 */
object UiStyle {
    val BG = Color.parseColor("#07131C")
    val SURFACE = Color.parseColor("#0E2230")
    val SURFACE_HI = Color.parseColor("#123B4C")
    val SELECTED = Color.parseColor("#003850")
    val BORDER = Color.parseColor("#1E4A5C")
    val BORDER_HI = Color.parseColor("#2A6070")
    val ACCENT = Color.parseColor("#00E5FF")
    val ON_ACCENT = Color.parseColor("#04202B")
    val TEXT = Color.parseColor("#E6F4F8")
    val MUTED = Color.parseColor("#8FB3C0")
    val LABEL = Color.parseColor("#7FD6E6")
    val WARN = Color.parseColor("#E3A458")
    val WARN_BG = Color.parseColor("#3A2A12")
    val LOG_BG = Color.parseColor("#050E15")

    /**
     * Keeps an activity's content clear of the status and navigation bars.
     * Targeting Android 15 draws apps edge to edge, so without this the top
     * of the screen sits under the clock and notification icons.
     */
    fun fitSystemBars(activity: android.app.Activity) {
        val content = activity.findViewById<View>(android.R.id.content)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun shape(ctx: Context, fill: Int, strokeColor: Int? = null, strokeDp: Float = 1f, radiusDp: Float = 20f, dashed: Boolean = false): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(fill)
            if (strokeColor != null) {
                if (dashed) setStroke(dp(ctx, strokeDp), strokeColor, dp(ctx, 6f).toFloat(), dp(ctx, 4f).toFloat())
                else setStroke(dp(ctx, strokeDp), strokeColor)
            }
        }

    /** Fully rounded pill; set [selected] for the cyan-outlined active state. */
    fun pill(view: View, selected: Boolean = false, filled: Boolean = false, warn: Boolean = false, dashed: Boolean = false) {
        val ctx = view.context
        view.background = when {
            filled -> shape(ctx, ACCENT, null, 0f, 40f)
            warn -> shape(ctx, WARN_BG, WARN, 1.5f, 40f)
            selected -> shape(ctx, SELECTED, ACCENT, 2f, 40f)
            dashed -> shape(ctx, Color.TRANSPARENT, ACCENT, 2f, 40f, dashed = true)
            else -> shape(ctx, SURFACE, BORDER, 1f, 40f)
        }
    }

    fun card(view: View, radiusDp: Float = 20f, fill: Int = SURFACE) {
        view.background = shape(view.context, fill, BORDER, 1f, radiusDp)
    }

    /** Rounded background for a view; filled-accent gets no border. Replaces flat setBackgroundColor. */
    fun roundBg(view: View, color: Int, radiusDp: Float = 22f) {
        val stroke = when (color) { ACCENT, Color.TRANSPARENT -> null else -> BORDER }
        view.background = shape(view.context, color, stroke, 1f, radiusDp)
    }
}

fun View.roundedBg(color: Int, radiusDp: Float = 22f) = UiStyle.roundBg(this, color, radiusDp)
