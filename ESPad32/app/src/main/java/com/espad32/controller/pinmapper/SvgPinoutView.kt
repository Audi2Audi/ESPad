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
 * Each dot shows the pin's physical number; the menu pill beside it, outside
 * the board, shows the GPIO name and the assigned function. The artwork is
 * scaled down far enough to leave room for the pills, but no larger than a
 * size giving ~44dp rows.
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
    private val pillRoom = 80f * d      // minimum room for a menu pill beside each pin
    private val padTop = 6f * d
    private var s = 1f            // pixels per SVG unit
    private var artLeft = 0f      // left edge of the artwork, px
    private var dotR = 11f * d
    private var pillH = 20f * d
    private var textPx = 10f * d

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
        // Pad centre sits leftX units in from the art's left edge, which is
        // (w - width*s)/2 from the view edge. Leave room outside it for the
        // dot, a gap and a pill.
        val two = dg.innerLeftX != null
        val sFull = rowDp * d * (if (two) 1.6f else 1f) / dg.pitch   // two-row: ~35dp per pill, so the board is less stretched
        val outer = 11f * d + 5f * d + pillRoom + 4f * d
        val sFit = (w / 2f - outer) / (dg.width / 2f - dg.leftX)
        s = min(sFull, sFit).coerceAtLeast(0.01f)
        artLeft = (w - dg.width * s) / 2f
        val pitchPx = dg.pitch * s
        val menuPitchPx = if (two) pitchPx / 2f else pitchPx   // two pills per art row on two-row boards
        dotR = if (two) (pitchPx * 0.2f).coerceIn(5f * d, 10f * d)
               else (pitchPx * 0.42f).coerceIn(5f * d, 15f * d)
        pillH = (menuPitchPx * 0.86f).coerceIn(15f * d, 30f * d)
        textPx = (pillH * 0.5f).coerceAtLeast(9f * d)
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
        val (leftList, rightList) = sides()
        val rows = maxOf(leftList.size, rightList.size, b.leftInner.size, b.rightInner.size)
        val leftX = artLeft + dg.leftX * s
        val rightX = artLeft + dg.rightX * s
        if (dg.innerLeftX != null && dg.innerRightX != null) {
            // Two pad rows per side: outer pill above, inner pill below, each
            // with a branch line from its pad.
            val innerLX = artLeft + dg.innerLeftX * s
            val innerRX = artLeft + dg.innerRightX * s
            val off = dg.pitch * s / 4f
            for (i in 0 until rows) {
                val rowY = padTop + (dg.firstY + dg.pitch * i) * s
                b.leftHeader.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, rowY - off, true, leftX, rowY, leftX) }
                b.leftInner.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, rowY + off, true, innerLX, rowY, leftX) }
                b.rightHeader.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, rowY - off, false, rightX, rowY, rightX) }
                b.rightInner.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, rowY + off, false, innerRX, rowY, rightX) }
            }
            return
        }
        for (i in 0 until rows) {
            val cy = padTop + (dg.firstY + dg.pitch * i) * s
            leftList.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, cy, true) }
            rightList.getOrNull(i)?.let { drawPin(canvas, it, i, leftX, rightX, cy, false) }
        }
    }

    private fun fit(text: String, avail: Float): String {
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = textPx
        if (paint.measureText(text) <= avail) return text
        var t = text
        while (t.length > 1 && paint.measureText("$t…") > avail) t = t.dropLast(1)
        return "$t…"
    }

    private val abbreviations = listOf(
        "direction" to "dir", "Direction" to "Dir", "forward" to "fwd", "Forward" to "Fwd",
        "reverse" to "rev", "Reverse" to "Rev", "brightness" to "bright", "Brightness" to "Bright",
        "position" to "pos", "Position" to "Pos", "standby" to "stby", "Standby" to "Stby",
        "channel" to "ch", "Channel" to "Ch", "enable" to "en", "Enable" to "En"
    )

    /**
     * "gpio · function" label that fits [avail]. Shortens only when needed:
     * first drop a trailing "(...)", then abbreviate common words, then both,
     * and only then cut with an ellipsis, so neighbouring names stay distinct.
     */
    private fun fitRole(gpName: String, role: String, avail: Float): String {
        fun withPrefix(r: String) = if (gpName.isNotEmpty()) "$gpName · $r" else r
        val noParens = role.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "").ifBlank { role }
        var abbr = role
        abbreviations.forEach { (long, short) -> abbr = abbr.replace(long, short) }
        var abbrNoParens = noParens
        abbreviations.forEach { (long, short) -> abbrNoParens = abbrNoParens.replace(long, short) }
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = textPx
        for (r in listOf(role, noParens, abbr, abbrNoParens)) {
            val text = withPrefix(r)
            if (paint.measureText(text) <= avail) return text
        }
        return fit(withPrefix(abbrNoParens), avail)
    }

    /** The pins in the art's left and right columns, top to bottom. */
    private fun sides(): Pair<List<BoardPin>, List<BoardPin>> {
        val b = board ?: return emptyList<BoardPin>() to emptyList()
        return if (b.diagram?.flipped == true) b.rightHeader.reversed() to b.leftHeader.reversed()
        else b.leftHeader to b.rightHeader
    }

    /**
     * Physical pin number (1..N, down the board's own left list then up its
     * right list), if the board uses them. Found from the pin itself so it
     * stays right when the art is flipped.
     */
    private fun numberOf(pin: BoardPin): String {
        val b = board
        if (b == null || b.diagram?.physicalNumbers != true) return pin.silkLabel
        val li = b.leftHeader.indexOfFirst { it === pin }
        if (li >= 0) return (li + 1).toString()
        val ri = b.rightHeader.indexOfFirst { it === pin }
        val total = b.leftHeader.size + b.rightHeader.size
        return if (ri >= 0) (total - ri).toString() else pin.silkLabel
    }

    /**
     * [cy] is the menu pill's centre; the dot sits at ([dotX], [dotY]) on the
     * pad. On single-row boards they coincide. On two-row boards the pill is
     * offset from its pad and a branch line joins them; [anchorX] is the outer
     * pad column the pills line up beside.
     */
    private fun drawPin(
        canvas: Canvas, pin: BoardPin, row: Int, leftX: Float, rightX: Float, cy: Float, left: Boolean,
        dotX: Float = if (left) leftX else rightX, dotY: Float = cy, anchorX: Float = dotX
    ) {
        val role = pin.gpio?.let { assigned[it] }
        val (stroke, fill, text) = colorsFor(pin, role != null)
        val numbered = board?.diagram?.physicalNumbers == true

        // Dot on the pad, showing the physical pin number
        paint.style = Paint.Style.FILL
        paint.color = fill
        canvas.drawCircle(dotX, dotY, dotR, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = if (selecting && pin.gpio != null && pin.status != PinStatus.INPUT_ONLY && role == null)
            UiStyle.ACCENT else stroke
        canvas.drawCircle(dotX, dotY, dotR, paint)
        // Numbered boards show the physical pin number in the dot; the rest
        // leave it plain (their names are in the pill, which has more room).
        val num = if (numbered) numberOf(pin) else ""
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = (if (num.length > 2) 0.62f else 0.9f) * dotR
        paint.color = text
        if (num.isNotEmpty()) canvas.drawText(num, dotX, dotY + paint.textSize * 0.35f, paint)

        // Outside the board, right next to the pin
        val edge = if (left) anchorX - dotR - 5f * d else anchorX + dotR + 5f * d
        val room = if (left) edge - 4f * d else width - 4f * d - edge

        if (dotY != cy || anchorX != dotX) {
            // Branch line from the pad out to its pill, passing between the
            // outer pads for an inner-row pin.
            val dir = if (left) -1f else 1f
            val branch = Path().apply {
                moveTo(dotX + dir * dotR, dotY)
                if (anchorX != dotX) lineTo((dotX + anchorX) / 2f, cy)
                lineTo(edge, cy)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f * d
            paint.color = stroke
            canvas.drawPath(branch, paint)
        }

        val canAssign = pin.gpio != null && pin.status != PinStatus.INPUT_ONLY
        if (!canAssign && role == null) {
            // Power, ground, reset and input-only pins: plain name, no menu
            val name = fit(pin.silkLabel, room)
            paint.style = Paint.Style.FILL
            paint.textSize = textPx
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.color = text
            paint.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT
            canvas.drawText(name, edge, cy + textPx * 0.35f, paint)
            return
        }

        // Menu pill: GPIO name, plus the assigned function if there is one
        val gpName = pin.silkLabel
        val label = when {
            role != null -> fitRole(gpName, role, room - 24f * d)
            else -> gpName
        }
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = textPx
        val chevronW = 18f * d
        val pw = min(room, paint.measureText(label) + chevronW + 14f * d)
        val l = if (left) edge - pw else edge
        val rect = RectF(l, cy - pillH / 2, l + pw, cy + pillH / 2)

        paint.style = Paint.Style.FILL
        paint.color = if (role != null) Color.parseColor("#003850") else Color.TRANSPARENT
        canvas.drawRoundRect(rect, pillH / 2, pillH / 2, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (if (role != null) 1.8f else 1.4f) * d
        paint.color = if (role != null) UiStyle.ACCENT else if (selecting) UiStyle.ACCENT else stroke
        paint.pathEffect = if (role == null) DashPathEffect(floatArrayOf(4f * d, 3f * d), 0f) else null
        canvas.drawRoundRect(rect, pillH / 2, pillH / 2, paint)
        paint.pathEffect = null

        if (label.isNotEmpty()) {
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.LEFT
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = textPx
            paint.color = if (role != null) UiStyle.TEXT else text
            canvas.drawText(label, l + 9f * d, cy + textPx * 0.35f, paint)
        }
        val cx = l + pw - 10f * d
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f * d
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (role != null) UiStyle.ACCENT else stroke
        val chevron = Path().apply {
            moveTo(cx - 3.5f * d, cy - 1.2f * d); lineTo(cx, cy + 2.3f * d); lineTo(cx + 3.5f * d, cy - 1.2f * d)
        }
        canvas.drawPath(chevron, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun pinAt(x: Float, y: Float): BoardPin? {
        val dg = board?.diagram ?: return null
        val b = board ?: return null
        if (dg.innerLeftX != null) {
            val halfPx = dg.pitch * s / 2f
            val k = ((y - padTop - dg.firstY * s) / halfPx + 0.5f).roundToInt()
            if (k < 0) return null
            val toLeft = x < width / 2f
            val list = when {
                toLeft && k % 2 == 0 -> b.leftHeader
                toLeft -> b.leftInner
                k % 2 == 0 -> b.rightHeader
                else -> b.rightInner
            }
            return list.getOrNull(k / 2)
        }
        val rowPx = dg.pitch * s
        val row = ((y - padTop - dg.firstY * s) / rowPx).roundToInt()
        val (leftList, rightList) = sides()
        val list = if (x < width / 2f) leftList else rightList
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
