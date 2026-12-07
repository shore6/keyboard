package io.github.shore6.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * キーボードの上の帯。何も入力していないときはツールバー (絵文字・記号・設定・全角/半角・テキスト編集・•••)、
 * 入力中は予測・変換候補を出す。候補は 1 行または 2 行で、行ごとに横にスクロールできる。
 */
@SuppressLint("ViewConstructor")
class SuggestionStrip(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        /** 候補 (showItems の items の位置) */
        fun onStripItem(index: Int)
        /** 右端の ••• (候補一覧を開く) / ︿ (閉じる) */
        fun onStripMore()
        /** ツールバーのボタン (TOOL_*) */
        fun onTool(tool: Int)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var theme: Theme = Theme.DARK
        set(value) {
            field = value
            invalidate()
        }

    /** 1 行の高さ */
    val rowHeight = dp(44f).toInt()
    private val moreWidth = dp(46f)
    private val itemPad = dp(14f)

    private var toolbar = true
    private var widthState = 0
    private var activeTool = -1

    private var items: List<String> = emptyList()
    private var rows = 1
    private var split = 0
    private var selected = -1
    private var accent = -1
    private var more = MORE_NORMAL
    private var minCells = 3

    private class Cell(val index: Int, var left: Float, var width: Float)
    private val cells = arrayOf(ArrayList<Cell>(), ArrayList<Cell>())
    private val scrollX = floatArrayOf(0f, 0f)
    private val contentW = floatArrayOf(0f, 0f)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val normalFace = Typeface.DEFAULT
    private val boldFace = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val textSize = dp(16f)

    /** ツールバーを出す。widthState 0: 全角/半角は使えない 1: 半角 2: 全角。activeTool は開いているパネル */
    fun showToolbar(widthState: Int, activeTool: Int = -1) {
        val wasRows = rows
        toolbar = true
        this.widthState = widthState
        this.activeTool = activeTool
        items = emptyList()
        rows = 1
        selected = -1
        if (wasRows != rows) requestLayout()
        invalidate()
    }

    /**
     * 候補を出す。
     * @param split   1 行目に置く個数 (AUTO: 1 行目に収まるだけ)。twoRows が false なら無視
     * @param accent  強調する候補 (英語の自動修正)
     * @param cells   枠の最小幅を 1 行目の何分の 1 にするか (英語は 3 等分、記号は 6 等分)
     */
    fun showItems(
        items: List<String>, twoRows: Boolean, split: Int = AUTO, selected: Int = -1, accent: Int = -1,
        more: Int = MORE_NORMAL, cells: Int = 3,
    ) {
        val newRows = if (twoRows) 2 else 1
        val changed = newRows != rows
        toolbar = false
        this.items = items
        this.rows = newRows
        this.split = split
        this.selected = selected
        this.accent = accent
        this.more = more
        this.minCells = cells
        scrollX[0] = 0f
        scrollX[1] = 0f
        scroller.forceFinished(true)
        layoutCells()
        ensureVisible(selected)
        if (changed) requestLayout()
        invalidate()
    }

    fun setSelected(index: Int) {
        selected = index
        ensureVisible(index)
        invalidate()
    }

    fun setMore(state: Int) {
        more = state
        invalidate()
    }

    val isToolbar get() = toolbar

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), rowHeight * rows)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutCells()
        ensureVisible(selected)
    }

    private fun available(row: Int) = width - if (row == 0 && more != MORE_HIDDEN) moreWidth else 0f

    /** 候補の枠: 最小幅は 1 行目の 3 分の 1 (英語は 3 等分になる)。長い候補はその分広げる */
    private fun layoutCells() {
        cells[0].clear()
        cells[1].clear()
        if (width <= 0 || toolbar) return
        val minCell = (width - moreWidth) / minCells
        textPaint.textSize = textSize
        var row = 0
        val x = floatArrayOf(0f, 0f)
        for ((i, s) in items.withIndex()) {
            val w = if (s.isEmpty()) minCell else max(minCell, min(textPaint.measureText(s) + itemPad * 2, width.toFloat()))
            if (rows == 2 && row == 0) {
                val full = if (split == AUTO) x[0] + w > available(0) && x[0] > 0f else i >= split
                if (full) row = 1
            }
            cells[row].add(Cell(i, x[row], w))
            x[row] += w
        }
        contentW[0] = x[0]
        contentW[1] = x[1]
    }

    private fun rowOf(index: Int): Int = if (cells[1].any { it.index == index }) 1 else 0

    private fun ensureVisible(index: Int) {
        if (index < 0) return
        val row = rowOf(index)
        val c = cells[row].firstOrNull { it.index == index } ?: return
        val avail = available(row)
        if (c.left < scrollX[row]) scrollX[row] = c.left
        else if (c.left + c.width > scrollX[row] + avail) scrollX[row] = c.left + c.width - avail
        scrollX[row] = scrollX[row].coerceIn(0f, maxScroll(row))
    }

    private fun maxScroll(row: Int) = max(0f, contentW[row] - available(row))

    // ---------------- 描画 ----------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.strip)
        if (toolbar) drawToolbar(canvas) else drawItems(canvas)
    }

    private fun drawToolbar(canvas: Canvas) {
        val cellW = (width - moreWidth) / 5f
        val cy = rowHeight / 2f
        val r = dp(15.5f)
        for (t in 0 until 5) {
            val cx = cellW * t + cellW / 2f
            val disabled = t == TOOL_WIDTH && widthState == 0
            fill.color = if (t == activeTool) theme.selected else theme.stripIcon
            canvas.drawCircle(cx, cy, r, fill)
            val color = when {
                t == activeTool -> theme.accent
                disabled -> theme.dim
                else -> theme.text
            }
            Icons.draw(canvas, TOOL_ICONS[t], cx, cy, r * 1.3f, color, widthState, theme.dim)
        }
        val mx = width - moreWidth / 2f
        Icons.draw(canvas, Icons.MORE, mx, cy, dp(18f), if (activeTool == TOOL_MORE) theme.accent else theme.text)
    }

    private fun drawItems(canvas: Canvas) {
        for (row in 0 until rows) {
            val top = row * rowHeight.toFloat()
            val avail = available(row)
            canvas.save()
            canvas.clipRect(0f, top, avail, top + rowHeight)
            for (c in cells[row]) {
                val left = c.left - scrollX[row]
                if (left + c.width < 0 || left > avail) continue
                val s = items[c.index]
                if (s.isEmpty()) continue
                if (c.index == selected) {
                    rect.set(left + dp(3f), top + dp(5f), left + c.width - dp(3f), top + rowHeight - dp(5f))
                    fill.color = theme.selected
                    canvas.drawRoundRect(rect, dp(8f), dp(8f), fill)
                }
                textPaint.typeface = if (c.index == accent) boldFace else normalFace
                textPaint.color = if (c.index == accent) theme.accent else theme.text
                var size = textSize
                textPaint.textSize = size
                while (textPaint.measureText(s) > c.width - dp(8f) && size > dp(9f)) {
                    size *= 0.92f
                    textPaint.textSize = size
                }
                Icons.centered(canvas, s, left + c.width / 2f, top + rowHeight / 2f, textPaint)
            }
            // 続きがあるほうの端をぼかす
            if (scrollX[row] > 0f) fade(canvas, 0f, top, fadeWidth, true)
            if (scrollX[row] < maxScroll(row) - 1f) fade(canvas, avail - fadeWidth, top, fadeWidth, false)
            canvas.restore()
        }
        if (more != MORE_HIDDEN) {
            val mx = width - moreWidth / 2f
            val cy = rowHeight / 2f
            when (more) {
                MORE_UP -> Icons.draw(canvas, Icons.UP, mx, cy, dp(22f), theme.text)
                MORE_DIM -> Icons.draw(canvas, Icons.MORE, mx, cy, dp(18f), theme.dim)
                else -> Icons.draw(canvas, Icons.MORE, mx, cy, dp(18f), theme.text)
            }
        }
    }

    private val fadeWidth = dp(28f)
    private val fadePaint = Paint()

    private fun fade(canvas: Canvas, x: Float, top: Float, w: Float, leftEdge: Boolean) {
        val solid = theme.strip
        val clear = solid and 0x00FFFFFF
        fadePaint.shader = LinearGradient(
            x, 0f, x + w, 0f,
            if (leftEdge) solid else clear, if (leftEdge) clear else solid, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(x, top, x + w, top + rowHeight, fadePaint)
    }

    // ---------------- タッチ ----------------

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var touchRow = 0
    private var flingRow = 0

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                downX = e.x
                downY = e.y
                lastX = e.x
                dragging = false
                touchRow = (e.y / rowHeight).toInt().coerceIn(0, rows - 1)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (!toolbar && !dragging && abs(e.x - downX) > touchSlop && downX < available(touchRow)) dragging = true
                if (dragging) {
                    scrollX[touchRow] = (scrollX[touchRow] + lastX - e.x).coerceIn(0f, maxScroll(touchRow))
                    invalidate()
                }
                lastX = e.x
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    velocity?.let {
                        it.addMovement(e)
                        it.computeCurrentVelocity(1000)
                        flingRow = touchRow
                        scroller.fling(scrollX[touchRow].toInt(), 0, -it.xVelocity.toInt(), 0, 0, maxScroll(touchRow).toInt(), 0, 0)
                        postInvalidateOnAnimation()
                    }
                } else {
                    tap(downX, downY)
                }
                velocity?.recycle()
                velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                velocity?.recycle()
                velocity = null
                dragging = false
            }
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX[flingRow] = scroller.currX.toFloat().coerceIn(0f, maxScroll(flingRow))
            postInvalidateOnAnimation()
        }
    }

    private fun tap(x: Float, y: Float) {
        if (toolbar) {
            if (y > rowHeight) return
            if (x >= width - moreWidth) return listener.onTool(TOOL_MORE)
            val t = (x / ((width - moreWidth) / 5f)).toInt().coerceIn(0, 4)
            if (t == TOOL_WIDTH && widthState == 0) return
            listener.onTool(t)
            return
        }
        val row = (y / rowHeight).toInt().coerceIn(0, rows - 1)
        if (row == 0 && more != MORE_HIDDEN && x >= width - moreWidth) {
            if (more != MORE_DIM) listener.onStripMore()
            return
        }
        val cx = x + scrollX[row]
        val c = cells[row].firstOrNull { cx >= it.left && cx < it.left + it.width } ?: return
        if (items[c.index].isNotEmpty()) listener.onStripItem(c.index)
    }

    companion object {
        const val AUTO = -1

        const val MORE_NORMAL = 0
        const val MORE_DIM = 1
        const val MORE_UP = 2
        const val MORE_HIDDEN = 3

        const val TOOL_EMOJI = 0
        const val TOOL_SYMBOL = 1
        const val TOOL_SETTINGS = 2
        const val TOOL_WIDTH = 3
        const val TOOL_EDIT = 4
        const val TOOL_MORE = 5

        private val TOOL_ICONS = intArrayOf(Icons.EMOJI, Icons.SYMBOL, Icons.SETTINGS, Icons.WIDTH, Icons.EDIT)
    }
}
