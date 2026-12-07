package io.github.shore6.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** 絵文字・顔文字・記号のパレットの分類 */
class PaletteGroup(val tab: String, val items: List<String>, val icon: Int = -1)

/**
 * キーボードの代わりに出すパネル。
 * - パレット: 上に分類のタブ、中に一覧 (縦にスクロール)、下に「戻る・絵文字・顔文字・記号・⌫」
 * - 候補一覧: 候補バーの ••• で開く、すべての候補の一覧
 */
@SuppressLint("ViewConstructor")
class PanelView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        fun onPanelItem(kind: Int, text: String)
        fun onPanelCandidate(index: Int)
        fun onPanelBackspace()
        fun onPanelClose()
        fun onPanelKind(kind: Int)
        fun onPanelGroup(kind: Int, group: Int) {}
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var theme: Theme = Theme.DARK
        set(value) {
            field = value
            invalidate()
        }

    var panelHeight: Int = dp(258f).toInt()
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    var vibrate = true

    private var candidateMode = false
    private var kind = KIND_EMOJI
    private var groups: List<PaletteGroup> = emptyList()
    private var group = 0
    private var backLabel = "あいう"
    private var candidates: List<String> = emptyList()
    private var selected = -1

    private val tabH = dp(40f)
    private val bottomH = dp(46f)

    private class Cell(val index: Int, val x: Float, val y: Float, val w: Float)
    private val cells = ArrayList<Cell>()
    private var contentH = 0f
    private var scrollY = 0f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint().apply { strokeWidth = 1f }
    private val rect = RectF()

    fun showPalette(kind: Int, groups: List<PaletteGroup>, group: Int, backLabel: String) {
        candidateMode = false
        this.kind = kind
        this.groups = groups
        this.group = group.coerceIn(0, max(0, groups.size - 1))
        this.backLabel = backLabel
        resetScroll()
    }

    fun showCandidates(items: List<String>, selected: Int) {
        candidateMode = true
        candidates = items
        this.selected = selected
        resetScroll()
        if (selected >= 0) {
            cells.firstOrNull { it.index == selected }?.let { c ->
                scrollY = (c.y - gridHeight() / 2f).coerceIn(0f, maxScroll())
            }
        }
    }

    /** パレットの中身だけ入れ替える (最近使ったものの更新など) */
    fun updateGroups(groups: List<PaletteGroup>) {
        this.groups = groups
        layoutCells()
        scrollY = scrollY.coerceIn(0f, maxScroll())
        invalidate()
    }

    val currentKind get() = if (candidateMode) -1 else kind
    val currentGroup get() = group

    private fun resetScroll() {
        scroller.forceFinished(true)
        scrollY = 0f
        layoutCells()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), panelHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutCells()
    }

    private fun items(): List<String> = if (candidateMode) candidates else groups.getOrNull(group)?.items.orEmpty()
    private fun gridTop() = if (candidateMode) 0f else tabH
    private fun gridHeight() = height - gridTop() - if (candidateMode) 0f else bottomH
    private fun maxScroll() = max(0f, contentH - gridHeight())

    private fun columns() = when {
        candidateMode -> 4
        kind == KIND_KAOMOJI -> 3
        else -> 8
    }

    private fun cellHeight() = when {
        candidateMode -> dp(50f)
        kind == KIND_EMOJI -> dp(46f)
        else -> dp(44f)
    }

    private fun itemTextSize() = when {
        candidateMode -> dp(17f)
        kind == KIND_EMOJI -> dp(25f)
        kind == KIND_KAOMOJI -> dp(15f)
        else -> dp(20f)
    }

    /** 長いものは枠を何個分か使って並べる */
    private fun layoutCells() {
        cells.clear()
        contentH = 0f
        if (width <= 0) return
        val cols = columns()
        val unit = width / cols.toFloat()
        val ch = cellHeight()
        textPaint.textSize = itemTextSize()
        val pad = dp(10f)
        var x = 0f
        var y = 0f
        for ((i, s) in items().withIndex()) {
            val span = if (kind == KIND_EMOJI && !candidateMode) 1
            else ceil((textPaint.measureText(s) + pad * 2) / unit).toInt().coerceIn(1, cols)
            if (x > 0f && x + span * unit > width + 0.5f) {
                x = 0f
                y += ch
            }
            cells.add(Cell(i, x, y, span * unit))
            x += span * unit
        }
        if (cells.isNotEmpty()) contentH = y + ch
    }

    // ---------------- 描画 ----------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.background)
        if (!candidateMode) drawTabs(canvas)
        drawGrid(canvas)
        if (!candidateMode) drawBottom(canvas)
    }

    private fun drawTabs(canvas: Canvas) {
        fill.color = theme.strip
        canvas.drawRect(0f, 0f, width.toFloat(), tabH, fill)
        if (groups.isEmpty()) return
        val w = width / groups.size.toFloat()
        for ((i, g) in groups.withIndex()) {
            val cx = w * i + w / 2f
            val color = if (i == group) theme.accent else theme.hint
            if (g.icon >= 0) {
                Icons.draw(canvas, g.icon, cx, tabH / 2f, dp(20f), color)
            } else {
                textPaint.color = color
                textPaint.textSize = if (kind == KIND_EMOJI) dp(19f) else dp(13f)
                fitText(g.tab, w - dp(4f))
                Icons.centered(canvas, g.tab, cx, tabH / 2f, textPaint)
            }
            if (i == group) {
                fill.color = theme.accent
                canvas.drawRect(cx - w * 0.3f, tabH - dp(2.5f), cx + w * 0.3f, tabH, fill)
            }
        }
    }

    private fun fitText(s: String, maxW: Float) {
        var size = textPaint.textSize
        while (textPaint.measureText(s) > maxW && size > dp(8f)) {
            size *= 0.9f
            textPaint.textSize = size
        }
    }

    private fun drawGrid(canvas: Canvas) {
        val top = gridTop()
        val bottom = top + gridHeight()
        val ch = cellHeight()
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), bottom)
        val list = items()
        if (list.isEmpty()) {
            textPaint.color = theme.hint
            textPaint.textSize = dp(14f)
            val msg = if (candidateMode) "候補はありません" else "最近使ったものはありません"
            Icons.centered(canvas, msg, width / 2f, (top + bottom) / 2f, textPaint)
        }
        line.color = theme.divider
        for (c in cells) {
            val y = top + c.y - scrollY
            if (y + ch < top) continue
            if (y > bottom) break
            if (c.index == pressed || (candidateMode && c.index == selected)) {
                rect.set(c.x + dp(3f), y + dp(3f), c.x + c.w - dp(3f), y + ch - dp(3f))
                fill.color = if (c.index == pressed) theme.keyPressed else theme.selected
                canvas.drawRoundRect(rect, dp(6f), dp(6f), fill)
            }
            val s = list[c.index]
            textPaint.color = theme.text
            textPaint.textSize = itemTextSize()
            fitText(s, c.w - dp(6f))
            Icons.centered(canvas, s, c.x + c.w / 2f, y + ch / 2f, textPaint)
            if (candidateMode) {
                canvas.drawLine(c.x, y + ch, c.x + c.w, y + ch, line)
                if (c.x + c.w < width - 1f) canvas.drawLine(c.x + c.w, y + dp(10f), c.x + c.w, y + ch - dp(10f), line)
            }
        }
        canvas.restore()
    }

    /** 下の段: 戻る / 絵文字 / 顔文字 / 記号 / ⌫ */
    private fun bottomButtons(): FloatArray {
        // 各ボタンの右端 (幅の比 1.5 : 1 : 1 : 1 : 1.5)
        val unit = width / 6f
        return floatArrayOf(unit * 1.5f, unit * 2.5f, unit * 3.5f, unit * 4.5f, width.toFloat())
    }

    private fun drawBottom(canvas: Canvas) {
        val top = height - bottomH
        fill.color = theme.background
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), fill)
        val edges = bottomButtons()
        var left = 0f
        for (b in 0 until 5) {
            val right = edges[b]
            rect.set(left + dp(3f), top + dp(4f), right - dp(3f), height - dp(5f))
            val active = b in 1..3 && b - 1 == kind
            fill.color = when {
                pressedButton == b -> theme.funcPressed
                active -> theme.selected
                else -> theme.func
            }
            canvas.drawRoundRect(rect, dp(4.5f), dp(4.5f), fill)
            val cx = rect.centerX()
            val cy = rect.centerY()
            val color = if (active) theme.accent else theme.text
            when (b) {
                0 -> {
                    textPaint.color = color
                    textPaint.textSize = dp(15f)
                    fitText(backLabel, rect.width() - dp(6f))
                    Icons.centered(canvas, backLabel, cx, cy, textPaint)
                }
                1 -> Icons.draw(canvas, Icons.EMOJI, cx, cy, dp(22f), color)
                2 -> Icons.draw(canvas, Icons.KAOMOJI, cx, cy, dp(26f), color)
                3 -> Icons.draw(canvas, Icons.SYMBOL, cx, cy, dp(22f), color)
                4 -> drawBackspace(canvas, cx, cy, dp(30f), color)
            }
            left = right
        }
    }

    private fun drawBackspace(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val s = size * 0.2f
        line.color = color
        line.strokeWidth = dp(1.8f)
        line.style = Paint.Style.STROKE
        line.isAntiAlias = true
        val p = android.graphics.Path().apply {
            moveTo(cx - s * 1.5f, cy)
            lineTo(cx - s * 0.75f, cy - s)
            lineTo(cx + s * 1.35f, cy - s)
            lineTo(cx + s * 1.35f, cy + s)
            lineTo(cx - s * 0.75f, cy + s)
            close()
        }
        canvas.drawPath(p, line)
        val x0 = cx + s * 0.32f
        canvas.drawLine(x0 - s * 0.42f, cy - s * 0.42f, x0 + s * 0.42f, cy + s * 0.42f, line)
        canvas.drawLine(x0 - s * 0.42f, cy + s * 0.42f, x0 + s * 0.42f, cy - s * 0.42f, line)
        line.strokeWidth = 1f
        line.style = Paint.Style.FILL
    }

    // ---------------- タッチ ----------------

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val scroller = OverScroller(context)
    private val handler = Handler(Looper.getMainLooper())
    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var pressed = -1
    private var pressedButton = -1
    private var area = AREA_GRID

    private val repeatBackspace = object : Runnable {
        override fun run() {
            if (pressedButton != 4) return
            listener.onPanelBackspace()
            handler.postDelayed(this, 50)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                downX = e.x
                downY = e.y
                lastY = e.y
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(e) }
                area = when {
                    !candidateMode && e.y < tabH -> AREA_TABS
                    !candidateMode && e.y >= height - bottomH -> AREA_BOTTOM
                    else -> AREA_GRID
                }
                if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                when (area) {
                    AREA_GRID -> pressed = cellAt(e.x, e.y)?.index ?: -1
                    AREA_BOTTOM -> {
                        pressedButton = bottomButtons().indexOfFirst { e.x < it }.coerceAtLeast(0)
                        if (pressedButton == 4) {
                            listener.onPanelBackspace()
                            handler.postDelayed(repeatBackspace, 400)
                        }
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (area == AREA_GRID) {
                    if (!dragging && abs(e.y - downY) > touchSlop) {
                        dragging = true
                        pressed = -1
                    }
                    if (dragging) {
                        scrollY = (scrollY + lastY - e.y).coerceIn(0f, maxScroll())
                        invalidate()
                    }
                }
                lastY = e.y
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(repeatBackspace)
                when (area) {
                    AREA_GRID -> if (dragging) {
                        velocity?.let {
                            it.addMovement(e)
                            it.computeCurrentVelocity(1000)
                            scroller.fling(0, scrollY.toInt(), 0, -it.yVelocity.toInt(), 0, 0, 0, maxScroll().toInt())
                            postInvalidateOnAnimation()
                        }
                    } else {
                        val c = cellAt(e.x, e.y)
                        if (c != null && c.index == pressed) {
                            if (candidateMode) listener.onPanelCandidate(c.index)
                            else items().getOrNull(c.index)?.let { listener.onPanelItem(kind, it) }
                        }
                    }
                    AREA_TABS -> if (groups.isNotEmpty()) {
                        val g = (e.x / (width / groups.size.toFloat())).toInt().coerceIn(0, groups.size - 1)
                        if (g != group) {
                            group = g
                            listener.onPanelGroup(kind, g)
                            resetScroll()
                        }
                    }
                    AREA_BOTTOM -> {
                        val b = bottomButtons().indexOfFirst { e.x < it }.coerceAtLeast(0)
                        if (b == pressedButton) when (b) {
                            0 -> listener.onPanelClose()
                            1, 2, 3 -> if (b - 1 != kind) listener.onPanelKind(b - 1)
                        }
                    }
                }
                pressed = -1
                pressedButton = -1
                velocity?.recycle()
                velocity = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeatBackspace)
                pressed = -1
                pressedButton = -1
                dragging = false
                velocity?.recycle()
                velocity = null
                invalidate()
            }
        }
        return true
    }

    private fun cellAt(x: Float, y: Float): Cell? {
        val gy = y - gridTop() + scrollY
        val ch = cellHeight()
        return cells.firstOrNull { gy >= it.y && gy < it.y + ch && x >= it.x && x < it.x + it.w }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll())
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        const val KIND_EMOJI = 0
        const val KIND_KAOMOJI = 1
        const val KIND_SYMBOL = 2

        private const val AREA_GRID = 0
        private const val AREA_TABS = 1
        private const val AREA_BOTTOM = 2
    }
}
