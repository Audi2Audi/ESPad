package com.espad32.controller.pinmapper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.espad32.controller.UiStyle

/**
 * Top-view pinout diagram for any BoardDef: a board body in the middle
 * (USB at the top) with the left header on the left and the right header
 * on the right. Each pin is a colour-coded dot with its printed label;
 * pins in use also show the assigned function's name. Colour legend is
 * drawn by the caller (see PinMapperActivity.buildLegend).
 *
 * Colour coding: cyan = in use, amber = strapping/boot pin, green = free
 * GPIO, grey = input only, purple = USB serial, red = power / reset.
 */
class PinoutView(context: Context) : View(context) {

    var board: BoardDef? = null
    /** gpio -> function label for pins currently assigned. */
    var assigned: Map<Int, String> = emptyMap()
    /** When true, free pins are drawn as tap targets (a function is waiting for a pin). */
    var selecting: Boolean = false
    var onPinTap: ((BoardPin) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val rowH = 34f * d
    private val topPad = 64f * d
    private val dotR = 9f * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hits = mutableListOf<Pair<RectF, BoardPin>>()

    private fun colorsFor(pin: BoardPin, inUse: Boolean): Triple<Int, Int, Int> {
        // returns stroke, fill, text
        fun c(s: String) = android.graphics.Color.parseColor(s)
        return when {
            inUse -> Triple(UiStyle.ACCENT, c("#04384A"), UiStyle.ACCENT)
            pin.gpio == null -> {
                if (pin.silkLabel.startsWith("GND")) Triple(c("#5F6A73"), c("#101820"), c("#8FA3AD"))
                else Triple(c("#C96A6A"), c("#2A1416"), c("#E7A3A3"))
            }
            pin.status == PinStatus.STRAPPING -> Triple(UiStyle.WARN, UiStyle.WARN_BG, UiStyle.WARN)
            pin.status == PinStatus.INPUT_ONLY -> Triple(c("#5F7F8C"), c("#0A1B27"), UiStyle.MUTED)
            pin.status == PinStatus.UART -> Triple(c("#B58CFF"), c("#1E1530"), c("#CDB3FF"))
            pin.status == PinStatus.RESERVED -> Triple(c("#5F6A73"), c("#101820"), c("#8FA3AD"))
            else -> Triple(c("#3FBF7F"), c("#0E2A20"), c("#8FE0B4"))
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val b = board
        val rows = if (b == null) 0 else maxOf(b.leftHeader.size, b.rightHeader.size)
        val h = (topPad + rows * rowH + 12f * d).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    override fun onDraw(canvas: Canvas) {
        val b = board ?: return
        hits.clear()
        val w = width.toFloat()
        val rows = maxOf(b.leftHeader.size, b.rightHeader.size)
        val bodyW = 64f * d
        val bodyL = (w - bodyW) / 2f
        val bodyR = bodyL + bodyW
        val leftDotX = bodyL - 14f * d
        val rightDotX = bodyR + 14f * d

        // Board body
        paint.style = Paint.Style.FILL
        paint.color = android.graphics.Color.parseColor("#0A2A3A")
        val body = RectF(bodyL, 22f * d, bodyR, topPad + rows * rowH + 4f * d)
        canvas.drawRoundRect(body, 12f * d, 12f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = UiStyle.BORDER_HI
        canvas.drawRoundRect(body, 12f * d, 12f * d, paint)

        // USB connector
        val usb = RectF(w / 2 - 16f * d, 8f * d, w / 2 + 16f * d, 34f * d)
        paint.style = Paint.Style.FILL
        paint.color = UiStyle.SURFACE_HI
        canvas.drawRoundRect(usb, 6f * d, 6f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.color = UiStyle.ACCENT
        canvas.drawRoundRect(usb, 6f * d, 6f * d, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 9f * d
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.color = UiStyle.ACCENT
        canvas.drawText("USB", w / 2, 25f * d, paint)

        // Chip
        val chip = RectF(w / 2 - 17f * d, topPad, w / 2 + 17f * d, topPad + 34f * d)
        paint.style = Paint.Style.FILL
        paint.color = UiStyle.SURFACE_HI
        canvas.drawRoundRect(chip, 4f * d, 4f * d, paint)
        paint.color = UiStyle.MUTED
        paint.textSize = 9f * d
        paint.typeface = Typeface.DEFAULT
        canvas.drawText("ESP32", w / 2, topPad + 21f * d, paint)

        drawColumn(canvas, b.leftHeader, leftDotX, bodyL, left = true)
        drawColumn(canvas, b.rightHeader, rightDotX, bodyR, left = false)
    }

    private fun drawColumn(canvas: Canvas, pins: List<BoardPin>, dotX: Float, bodyEdge: Float, left: Boolean) {
        pins.forEachIndexed { i, pin ->
            val cy = topPad + i * rowH + rowH / 2f
            val role = pin.gpio?.let { assigned[it] }
            val (stroke, fill, text) = colorsFor(pin, role != null)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.color = stroke
            paint.alpha = 150
            canvas.drawLine(dotX, cy, bodyEdge, cy, paint)
            paint.alpha = 255

            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawCircle(dotX, cy, dotR, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * d
            paint.color = if (selecting && pin.gpio != null && pin.status != PinStatus.INPUT_ONLY && role == null) UiStyle.ACCENT else stroke
            canvas.drawCircle(dotX, cy, dotR, paint)

            paint.style = Paint.Style.FILL
            paint.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT
            val tx = if (left) dotX - dotR - 8f * d else dotX + dotR + 8f * d
            paint.color = text
            if (role != null) {
                paint.typeface = Typeface.DEFAULT_BOLD
                paint.textSize = 13f * d
                canvas.drawText(pin.silkLabel, tx, cy - 1f * d, paint)
                paint.typeface = Typeface.DEFAULT
                paint.textSize = 10.5f * d
                paint.color = UiStyle.TEXT
                canvas.drawText(ellipsize(role, tx, left), tx, cy + 12f * d, paint)
            } else {
                paint.typeface = Typeface.DEFAULT_BOLD
                paint.textSize = 13f * d
                canvas.drawText(pin.silkLabel, tx, cy + 4.5f * d, paint)
            }

            // Touch target spans the whole row on this side.
            val r = if (left) RectF(0f, cy - rowH / 2, dotX + dotR + 8f * d, cy + rowH / 2)
                    else RectF(dotX - dotR - 8f * d, cy - rowH / 2, width.toFloat(), cy + rowH / 2)
            hits.add(r to pin)
        }
    }

    private fun ellipsize(s: String, tx: Float, left: Boolean): String {
        val avail = if (left) tx else width - tx
        if (paint.measureText(s) <= avail) return s
        var t = s
        while (t.length > 1 && paint.measureText("$t…") > avail) t = t.dropLast(1)
        return "$t…"
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            hits.firstOrNull { it.first.contains(e.x, e.y) }?.let { onPinTap?.invoke(it.second) }
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
