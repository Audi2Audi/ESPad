package com.espad32.controller.pinmapper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.caverock.androidsvg.SVG
import com.espad32.controller.UiStyle
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shows a manufacturer's SVG pinout (see [BoardDiagram]) with the same tap
 * behaviour as [PinoutView]: tap a pin's row to choose its function. Pins
 * in use get a ring on the pad and a pill with the assigned function's
 * name laid over the board body. The SVG is drawn on a light card because
 * the vendor artwork is designed for a white background.
 */
class SvgPinoutView(context: Context) : View(context) {

    var board: BoardDef? = null
    /** gpio -> function label for pins currently assigned. */
    var assigned: Map<Int, String> = emptyMap()
    /** When true, free pins get a ring (a function is waiting for a pin). */
    var selecting: Boolean = false
    var onPinTap: ((BoardPin) -> Unit)? = null

    private var svg: SVG? = null
    private var bitmap: Bitmap? = null
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Parses the SVG. Returns false if the board has none or it can't be read. */
    fun load(): Boolean {
        val diagram = board?.diagram ?: return false
        return try {
            svg = SVG.getFromAsset(context.assets, diagram.asset)
            true
        } catch (e: Exception) {
            svg = null
            false
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val dg = board?.diagram
        val h = if (dg == null) 0 else (w * dg.height / dg.width).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        bitmap = null
        val s = svg ?: return
        if (w <= 0 || h <= 0) return
        try {
            val bw = min(w, 2400)
            val bh = (bw.toFloat() * h / w).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            s.setDocumentWidth(bw.toFloat())
            s.setDocumentHeight(bh.toFloat())
            s.renderToCanvas(Canvas(bmp))
            bitmap = bmp
        } catch (e: Exception) {
            bitmap = null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val dg = board?.diagram ?: return
        val b = board ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        val s = w / dg.width

        // Light card behind the vendor artwork
        paint.style = Paint.Style.FILL
        paint.color = 0xFFF3F7F9.toInt()
        canvas.drawRoundRect(RectF(0f, 0f, w, h), 20f * d, 20f * d, paint)
        bitmap?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, w, h), bmpPaint) }

        val rows = maxOf(b.leftHeader.size, b.rightHeader.size)
        for (i in 0 until rows) {
            val cy = (dg.firstY + dg.pitch * i) * s
            drawPad(canvas, b.leftHeader.getOrNull(i), dg.leftX * s, cy, true, s, dg)
            drawPad(canvas, b.rightHeader.getOrNull(i), dg.rightX * s, cy, false, s, dg)
        }
    }

    private fun drawPad(canvas: Canvas, pin: BoardPin?, cx: Float, cy: Float, left: Boolean, s: Float, dg: BoardDiagram) {
        if (pin == null) return
        val gpio = pin.gpio ?: return
        val label = assigned[gpio]
        val r = 6.2f * s
        if (label != null) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.6f * d
            paint.color = UiStyle.ACCENT
            canvas.drawCircle(cx, cy, r, paint)

            // Function pill over the board body, growing inward from the pad
            val ph = dg.pitch * s * 0.78f
            val pillMax = 66f * s
            paint.style = Paint.Style.FILL
            paint.textSize = ph * 0.62f
            paint.typeface = Typeface.DEFAULT_BOLD
            val text = TextUtils.ellipsize(label, android.text.TextPaint(paint), pillMax - 12f * d, TextUtils.TruncateAt.END).toString()
            val pw = min(pillMax, paint.measureText(text) + 14f * d)
            val x0 = if (left) cx + r + 3f * d else cx - r - 3f * d - pw
            val rect = RectF(x0, cy - ph / 2, x0 + pw, cy + ph / 2)
            paint.color = UiStyle.ACCENT
            canvas.drawRoundRect(rect, ph / 2, ph / 2, paint)
            paint.color = UiStyle.ON_ACCENT
            canvas.drawText(text, rect.left + 7f * d, cy + paint.textSize * 0.35f, paint)
        } else if (selecting && pin.status != PinStatus.INPUT_ONLY) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f * d
            paint.color = 0xFF3FBF7F.toInt()
            canvas.drawCircle(cx, cy, r, paint)
        }
    }

    private fun pinAt(x: Float, y: Float): BoardPin? {
        val dg = board?.diagram ?: return null
        val b = board ?: return null
        val s = width / dg.width
        val ux = x / s
        val uy = y / s
        val left = ux < (dg.leftX + dg.rightX) / 2
        if (left && ux < dg.leftX - dg.labelSpan) return null
        if (!left && ux > dg.rightX + dg.labelSpan) return null
        val row = ((uy - dg.firstY) / dg.pitch).roundToInt()
        val list = if (left) b.leftHeader else b.rightHeader
        if (row !in list.indices) return null
        if (abs(uy - (dg.firstY + row * dg.pitch)) > dg.pitch * 0.5f) return null
        return list[row]
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            pinAt(e.x, e.y)?.let { onPinTap?.invoke(it) }
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
