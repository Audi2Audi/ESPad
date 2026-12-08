package com.espad32.controller.pinmapper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.caverock.androidsvg.SVG
import com.espad32.controller.UiStyle
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws a manufacturer's board artwork (SVG, see [BoardDiagram]) on the app
 * background with the same numbered pin dots and function menus as
 * [PinoutView], placed on the real pads. Tap a pin's row to choose its
 * function.
 *
 * The artwork is drawn at a size where rows are about 44dp apart so they
 * stay tappable. On a wide screen the function pills sit outside the board
 * like the drawn diagram; on a narrow one the board fills the width and the
 * pills sit on the board, facing inward.
 */
class SvgPinoutView(context: Context) : View(context) {

    var board: BoardDef? = null
    /** gpio -> function label for pins currently assigned. */
    var assigned: Map<Int, String> = emptyMap()
    /** When true, free pins are drawn as tap targets (a function is waiting for a pin). */
    var selecting: Boolean = false
    var onPinTap: ((BoardPin) -> Unit)? = null

    private var svg: SVG? = null
    private var bitmap: Bitmap? = null
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val rowDp = 44f
    private val dotR = 15f * d
    private val padTop = 6f * d
    private var s = 1f            // pixels per SVG unit
    private var artLeft = 0f      // left edge of the artwork, px
    private var outside = false   // pills outside the board (wide screens)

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

    private fun computeLayout(w: Int) {
        val dg = board?.diagram ?: return
        val sFull = rowDp * d / dg.pitch
        outside = w >= dg.width * sFull + 2f * 150f * d
        s = if (outside) sFull else min(w / dg.width, sFull)
        artLeft = (w - dg.width * s) / 2f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        computeLayout(w)
        val dg = board?.diagram
        val h = if (dg == null) 0 else (dg.height * s + 2f * padTop).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeLayout(w)
        bitmap = null
        val sv = svg ?: return
        val dg = board?.diagram ?: return
        try {
            val bw = (dg.width * s).roundToInt().coerceIn(1, 2400)
            val bh = (dg.height * s).roundToInt().coerceIn(1, 4000)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            sv.setDocumentWidth(bw.toFloat())
            sv.setDocumentHeight(bh.toFloat())
            sv.renderToCanvas(Canvas(bmp))
            bitmap = bmp
        } catch (e: Exception) {
            bitmap = null
        }
    }

    // Same colour language as PinoutView: returns stroke, fill, text.
    private fun colorsFor(pin: BoardPin, inUse: Boolean): Triple<Int, Int, Int> {
        fun c(x: String) = Color.parseColor(x)
        return when {
            inUse -> Triple(UiStyle.ACCENT, c("#04384A"), UiStyle.ACCENT)
            pin.gpio == null -> {
                if (pin.silkLabel.contains("GND")) Triple(c("#5F6A73"), c("#101820"), c("#8FA3AD"))
                else Triple(c("#C96A6A"), c("#2A1416"), c("#E7A3A3"))
            }
            pin.status == PinStatus.STRAPPING -> Triple(UiStyle.WARN, UiStyle.WARN_BG, UiStyle.WARN)
            pin.status == PinStatus.INPUT_ONLY -> Triple(c("#5F7F8C"), c("#0A1B27"), UiStyle.MUTED)
            pin.status == PinStatus.UART -> Triple(c("#B58CFF"), c("#1E1530"), c("#CDB3FF"))
            pin.status == PinStatus.RESERVED -> Triple(c("#5F6A73"), c("#101820"), c("#8FA3AD"))
            else -> Triple(c("#3FBF7F"), c("#0E2A20"), c("#8FE0B4"))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val dg = board?.diagram ?: return
        val b = board ?: return
        bitmap?.let {
            canvas.drawBitmap(
                it, null,
                RectF(artLeft, padTop, artLeft + dg.width * s, padTop + dg.height * s),
                bmpPaint
            )
        }
        val rows = maxOf(b.leftHeader.size, b.rightHeader.size)
        val leftX = artLeft + dg.leftX * s
        val rightX = artLeft + dg.rightX * s
        for (i in 0 until rows) {
            val cy = padTop + (dg.firstY + dg.pitch * i) * s
            b.leftHeader.getOrNull(i)?.let { drawPin(canvas, it, leftX, rightX, cy, true) }
            b.rightHeader.getOrNull(i)?.let { drawPin(canvas, it, leftX, rightX, cy, false) }
        }
    }

    private fun fit(text: String, avail: Float): String {
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 11.5f * d
        if (paint.measureText(text) <= avail) return text
        var t = text
        while (t.length > 1 && paint.measureText("$t…") > avail) t = t.dropLast(1)
        return "$t…"
    }

    private fun drawPin(canvas: Canvas, pin: BoardPin, leftX: Float, rightX: Float, cy: Float, left: Boolean) {
        val dotX = if (left) leftX else rightX
        val role = pin.gpio?.let { assigned[it] }
        val (stroke, fill, text) = colorsFor(pin, role != null)

        // Numbered dot sitting on the pad
        paint.style = Paint.Style.FILL
        paint.color = fill
        canvas.drawCircle(dotX, cy, dotR, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * d
        paint.color = if (selecting && pin.gpio != null && pin.status != PinStatus.INPUT_ONLY && role == null)
            UiStyle.ACCENT else stroke
        canvas.drawCircle(dotX, cy, dotR, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = (if (pin.silkLabel.length > 2) 9f else 11f) * d
        paint.color = text
        canvas.drawText(pin.silkLabel, dotX, cy + 4f * d, paint)

        // Menu pill: assigned = solid with the function name; free GPIO = dashed chevron
        val canAssign = pin.gpio != null && pin.status != PinStatus.INPUT_ONLY
        if (role == null && !canAssign) return

        // Which way the pill grows from the dot, and how much room it has
        val growRight = if (outside) !left else left
        val edge = if (growRight) dotX + dotR + 6f * d else dotX - dotR - 6f * d
        val maxW = when {
            outside && left -> edge - 4f * d
            outside -> width - 4f * d - edge
            else -> (rightX - leftX) / 2f - dotR - 9f * d
        }
        val pillH = 30f * d
        val label = if (role != null) fit(role, maxW - 30f * d) else ""
        val pw = if (role != null) min(maxW, paint.measureText(label) + 36f * d) else 34f * d
        val l = if (growRight) edge else edge - pw
        val rect = RectF(l, cy - pillH / 2, l + pw, cy + pillH / 2)

        paint.style = Paint.Style.FILL
        paint.color = if (role != null) Color.parseColor("#003850") else Color.parseColor("#B007131C")
        canvas.drawRoundRect(rect, pillH / 2, pillH / 2, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (if (role != null) 2f else 1.5f) * d
        paint.color = if (role != null) UiStyle.ACCENT else if (selecting) UiStyle.ACCENT else stroke
        paint.pathEffect = if (role == null) DashPathEffect(floatArrayOf(4f * d, 3f * d), 0f) else null
        canvas.drawRoundRect(rect, pillH / 2, pillH / 2, paint)
        paint.pathEffect = null

        if (role != null) {
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.LEFT
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = 11.5f * d
            paint.color = UiStyle.TEXT
            canvas.drawText(label, l + 12f * d, cy + 4f * d, paint)
        }
        val cx = if (role != null) l + pw - 14f * d else l + pw / 2
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (role != null) UiStyle.ACCENT else stroke
        val chevron = Path().apply {
            moveTo(cx - 4f * d, cy - 1.5f * d); lineTo(cx, cy + 2.5f * d); lineTo(cx + 4f * d, cy - 1.5f * d)
        }
        canvas.drawPath(chevron, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun pinAt(x: Float, y: Float): BoardPin? {
        val dg = board?.diagram ?: return null
        val b = board ?: return null
        val rowPx = dg.pitch * s
        val row = ((y - padTop - dg.firstY * s) / rowPx).roundToInt()
        val list = if (x < width / 2f) b.leftHeader else b.rightHeader
        if (row !in list.indices) return null
        if (abs(y - (padTop + (dg.firstY + dg.pitch * row) * s)) > rowPx * 0.5f) return null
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
