package io.github.shore6.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/** キーボード本体。キーの描画とタップ・フリック・長押しの判定を行う */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        fun onKey(key: Key, dir: Int)
        /** 長押しを処理したら true */
        fun onLongPress(key: Key): Boolean
        /** 状態によって変わるラベル (null ならキーのラベル) */
        fun dynamicLabel(key: Key): String?
        fun shiftState(): Int // 0: off, 1: on, 2: lock
        /** オンになっているキー (テキスト編集の「選択」など) */
        fun isActive(key: Key): Boolean = false
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var theme: Theme = Theme.DARK
        set(value) {
            field = value
            invalidate()
        }

    /** フリックの十字ガイドを出すか (オフのときは押しているキーの中にフリック先の文字を出す) */
    var flickGuide = false
    var longPressMs = 400L
    var flickThreshold = dp(22f)
    var vibrate = true
    var sound = false

    var layout: KeyboardLayout = Layouts.english
        set(value) {
            field = value
            presses.clear()
            computeRects()
            invalidate()
        }

    var keyboardHeight: Int = dp(250f).toInt()
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    private class KeyRect(val key: Key, val rect: RectF)
    private var rects = listOf<KeyRect>()

    private class Press(val kr: KeyRect, val downX: Float, val downY: Float) {
        var dir = Dir.CENTER
        var consumed = false
        var moved = false
    }

    private val presses = LinkedHashMap<Int, Press>()
    private val handler = Handler(Looper.getMainLooper())
    private val audio by lazy { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val keyRect = RectF()
    private val path = Path()

    private val gapX = dp(3f)
    private val radius = dp(4.5f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), keyboardHeight + dp(8f).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = computeRects()

    private fun computeRects() {
        val w = width.toFloat()
        if (w <= 0f) return
        val top = dp(5f)
        val rowH = keyboardHeight.toFloat() / layout.rows.size
        val list = ArrayList<KeyRect>()
        layout.rows.forEachIndexed { r, row ->
            val total = row.sumOf { it.weight.toDouble() }.toFloat()
            val unit = (w - dp(6f)) / total
            var x = dp(3f)
            val y = top + r * rowH
            for (key in row) {
                val kw = unit * key.weight
                list.add(KeyRect(key, RectF(x, y, x + kw, y + rowH)))
                x += kw
            }
        }
        rects = list
    }

    // ---------------- 描画 ----------------

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.background)
        // 段が多いレイアウト (英字) はキーの上下の隙間を広めに
        val gapY = if (layout.rows.size >= 5) dp(5f) else dp(3.5f)
        for (kr in rects) {
            val press = presses.values.lastOrNull { it.kr === kr }
            drawKey(canvas, kr, press, gapY)
        }
        if (flickGuide) {
            presses.values.lastOrNull()?.let {
                val k = it.kr.key
                if (k.flick != null && (k.code == Code.KANA || k.sub != null)) drawFlickGuide(canvas, it, gapY)
            }
        }
    }

    private fun drawKey(canvas: Canvas, kr: KeyRect, press: Press?, gapY: Float) {
        val key = kr.key
        if (key.code == Code.SPACER && key.weight < 1f) return
        val r = keyRect
        r.set(kr.rect.left + gapX, kr.rect.top + gapY, kr.rect.right - gapX, kr.rect.bottom - gapY)
        val normal = key.style == KeyStyle.NORMAL
        fill.color = when {
            press != null -> if (normal) theme.keyPressed else theme.funcPressed
            normal -> theme.key
            else -> theme.func
        }
        canvas.drawRoundRect(r, radius, radius, fill)
        if (key.code == Code.SPACER) return

        val w = r.width()
        val h = r.height()
        val cx = r.centerX()
        val cy = r.centerY()
        val active = listener.isActive(key)
        val fg = if (active) theme.accent else theme.text
        iconPaint.color = fg
        iconPaint.strokeWidth = dp(1.8f)

        val iconSize = min(h * 0.62f, w * 0.62f)
        when (key.code) {
            Code.BACKSPACE -> return drawBackspace(canvas, cx, cy, min(h * 0.95f, w * 0.85f))
            Code.SHIFT -> return drawShift(canvas, cx, cy, min(h, w), listener.shiftState())
            Code.GLOBE -> return drawGlobe(canvas, cx, cy, min(h, w * 1.3f))
            Code.UNDO -> return Icons.draw(canvas, Icons.UNDO, cx, cy, iconSize, fg)
            Code.LEFT -> return Icons.draw(canvas, Icons.LEFT, cx, cy, iconSize, fg)
            Code.RIGHT -> return Icons.draw(canvas, Icons.RIGHT, cx, cy, iconSize, fg)
            Code.EDIT -> {
                val icon = when (key.text) {
                    "left" -> Icons.LEFT
                    "right" -> Icons.RIGHT
                    "up" -> Icons.UP
                    "down" -> Icons.DOWN
                    else -> -1
                }
                if (icon >= 0) return Icons.draw(canvas, icon, cx, cy, min(h * 0.6f, w * 0.5f), fg)
            }
            else -> {}
        }

        // フリック中はキーの中にフリック先の文字を出す
        val flickChar = if (press != null && press.dir != Dir.CENTER && !flickGuide) key.flick?.getOrNull(press.dir) else null
        var label = flickChar ?: listener.dynamicLabel(key) ?: key.label
        if (key.code == Code.TEXT && flickChar == null && listener.shiftState() > 0 && label.length == 1 && label[0].isLowerCase()) {
            label = label.uppercase()
        }
        textPaint.color = when {
            flickChar != null -> theme.accent
            key.style == KeyStyle.ENTER -> theme.accent
            else -> fg
        }

        if (key.icon >= 0) {
            // ツール: アイコンと名前
            val s = min(h * 0.42f, w * 0.4f)
            Icons.draw(canvas, key.icon, cx, r.top + h * 0.4f, s, fg)
            fit(label, min(h * 0.17f, dp(13f)), w * 0.9f)
            drawText(canvas, label, cx, r.top + h * 0.78f, textPaint)
            return
        }

        if (key.code == Code.SPACE && key.style != KeyStyle.NORMAL) {
            // 日本語のスペース: 小さいラベルと ␣ の形
            fit(label, min(h * 0.2f, dp(12f)), w * 0.86f)
            drawText(canvas, label, cx, r.top + h * 0.38f, textPaint)
            val bw = w * 0.29f
            val y0 = r.top + h * 0.6f
            val y1 = r.top + h * 0.68f
            path.reset()
            path.moveTo(cx - bw, y0)
            path.lineTo(cx - bw, y1)
            path.lineTo(cx + bw, y1)
            path.lineTo(cx + bw, y0)
            iconPaint.strokeWidth = dp(1.5f)
            canvas.drawPath(path, iconPaint)
            return
        }

        if (key.sub != null && flickChar == null) {
            // 数字キー: 上に大きく数字、下に小さくフリック文字
            fit(label, min(h * 0.4f, dp(24f)), w * 0.86f)
            drawText(canvas, label, cx, r.top + h * 0.4f, textPaint)
            hintPaint.color = theme.hint
            hintPaint.textSize = min(h * 0.26f, dp(14f))
            drawText(canvas, key.sub, cx, r.top + h * 0.74f, hintPaint)
            return
        }

        val size = when {
            flickChar != null -> min(h * 0.46f, w * 0.7f)
            key.code == Code.TEXT && label.length == 1 -> min(h * 0.56f, w * 0.72f).coerceAtMost(dp(26f))
            key.code == Code.KANA || key.code == Code.DAKUTEN -> min(h * 0.42f, dp(24f))
            key.style == KeyStyle.ENTER -> min(h * 0.42f, dp(22f))
            key.code == Code.SPACE -> min(h * 0.3f, dp(15f))
            else -> min(h * 0.36f, dp(20f))
        }
        fit(label, size, w * if (key.style == KeyStyle.ENTER) 0.8f else 0.86f)
        drawText(canvas, label, cx, cy, textPaint)
        if (flickChar == null) key.hint?.let {
            hintPaint.color = theme.hint
            hintPaint.textSize = if (key.code == Code.KANA) min(h * 0.26f, dp(13f)) else minOf(h * 0.24f, w * 0.36f, dp(11f))
            drawText(canvas, it, r.right - w * 0.15f, r.top + h * 0.2f, hintPaint)
        }
    }

    /** 文字の大きさを決め、幅に収まらなければ縮める */
    private fun fit(label: String, size: Float, maxW: Float) {
        var s = size
        textPaint.textSize = s
        while (textPaint.measureText(label) > maxW && s > dp(8f)) {
            s *= 0.9f
            textPaint.textSize = s
        }
    }

    private fun drawText(canvas: Canvas, s: String, cx: Float, cy: Float, p: Paint) = Icons.centered(canvas, s, cx, cy, p)

    private fun drawFlickGuide(canvas: Canvas, press: Press, gapY: Float) {
        val key = press.kr.key
        val flick = key.flick ?: return
        val r = press.kr.rect
        val w = r.width()
        val h = r.height() * 0.85f
        val cells = arrayOf(
            RectF(r.left, r.top, r.right, r.bottom),
            RectF(r.left - w, r.centerY() - h / 2, r.left, r.centerY() + h / 2),
            RectF(r.left, r.top - h, r.right, r.top),
            RectF(r.right, r.centerY() - h / 2, r.right + w, r.centerY() + h / 2),
            RectF(r.left, r.bottom, r.right, r.bottom + h),
        )
        for (d in 0..4) {
            val s = flick.getOrNull(d) ?: continue
            val c = cells[d]
            val cr = RectF(c.left + gapX, c.top + gapY, c.right - gapX, c.bottom - gapY)
            fill.color = if (d == press.dir) theme.accent else theme.keyPressed
            canvas.drawRoundRect(cr, radius, radius, fill)
            textPaint.color = if (d == press.dir) theme.background else theme.text
            textPaint.textSize = min(cr.height(), cr.width()) * 0.45f
            drawText(canvas, s, cr.centerX(), cr.centerY(), textPaint)
        }
    }

    private fun drawBackspace(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val s = size * 0.2f
        path.reset()
        path.moveTo(cx - s * 1.5f, cy)
        path.lineTo(cx - s * 0.75f, cy - s)
        path.lineTo(cx + s * 1.35f, cy - s)
        path.lineTo(cx + s * 1.35f, cy + s)
        path.lineTo(cx - s * 0.75f, cy + s)
        path.close()
        canvas.drawPath(path, iconPaint)
        val x0 = cx + s * 0.32f
        canvas.drawLine(x0 - s * 0.42f, cy - s * 0.42f, x0 + s * 0.42f, cy + s * 0.42f, iconPaint)
        canvas.drawLine(x0 - s * 0.42f, cy + s * 0.42f, x0 + s * 0.42f, cy - s * 0.42f, iconPaint)
    }

    private fun drawShift(canvas: Canvas, cx: Float, cy: Float, size: Float, state: Int) {
        val s = size * 0.22f
        path.reset()
        path.moveTo(cx, cy - s * 1.2f)
        path.lineTo(cx + s * 1.1f, cy)
        path.lineTo(cx + s * 0.5f, cy)
        path.lineTo(cx + s * 0.5f, cy + s * 0.9f)
        path.lineTo(cx - s * 0.5f, cy + s * 0.9f)
        path.lineTo(cx - s * 0.5f, cy)
        path.lineTo(cx - s * 1.1f, cy)
        path.close()
        if (state > 0) {
            iconPaint.color = theme.accent
            fill.color = theme.accent
            canvas.drawPath(path, fill)
        }
        canvas.drawPath(path, iconPaint)
        if (state == 2) canvas.drawLine(cx - s * 0.5f, cy + s * 1.35f, cx + s * 0.5f, cy + s * 1.35f, iconPaint)
    }

    private fun drawGlobe(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val rad = size * 0.21f
        canvas.drawCircle(cx, cy, rad, iconPaint)
        canvas.drawOval(RectF(cx - rad * 0.45f, cy - rad, cx + rad * 0.45f, cy + rad), iconPaint)
        canvas.drawLine(cx - rad, cy, cx + rad, cy, iconPaint)
        canvas.drawLine(cx - rad * 0.87f, cy - rad * 0.5f, cx + rad * 0.87f, cy - rad * 0.5f, iconPaint)
        canvas.drawLine(cx - rad * 0.87f, cy + rad * 0.5f, cx + rad * 0.87f, cy + rad * 0.5f, iconPaint)
    }

    // ---------------- タッチ ----------------

    private fun keyAt(x: Float, y: Float): KeyRect? {
        val candidates = rects.filter { !(it.key.code == Code.SPACER && it.key.weight < 1f) }
        candidates.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        // 端の隙間は最も近いキーへ
        return candidates.minByOrNull {
            val dx = maxOf(it.rect.left - x, 0f, x - it.rect.right)
            val dy = maxOf(it.rect.top - y, 0f, y - it.rect.bottom)
            dx * dx + dy * dy
        }
    }

    private fun feedback(key: Key) {
        if (vibrate) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (sound) {
            val fx = when (key.code) {
                Code.BACKSPACE -> AudioManager.FX_KEYPRESS_DELETE
                Code.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                Code.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
            audio.playSoundEffect(fx, -1f)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // 前のキーを押したまま次を押したら、前のキーを確定させる
                for (id in presses.keys.toList()) release(id)
                val i = e.actionIndex
                val kr = keyAt(e.getX(i), e.getY(i)) ?: return true
                if (kr.key.code == Code.SPACER) return true
                val press = Press(kr, e.getX(i), e.getY(i))
                presses[e.getPointerId(i)] = press
                feedback(kr.key)
                if (kr.key.repeatable) {
                    listener.onKey(kr.key, Dir.CENTER)
                    press.consumed = true
                    scheduleRepeat(press, REPEAT_START)
                } else {
                    handler.postDelayed({
                        if (presses.containsValue(press) && !press.moved && !press.consumed) {
                            if (listener.onLongPress(kr.key)) {
                                press.consumed = true
                                if (vibrate) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                presses.values.remove(press)
                                invalidate()
                            }
                        }
                    }, longPressMs)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val press = presses[e.getPointerId(i)] ?: continue
                    val dx = e.getX(i) - press.downX
                    val dy = e.getY(i) - press.downY
                    val newDir = if (abs(dx) < flickThreshold && abs(dy) < flickThreshold) Dir.CENTER
                    else if (abs(dx) > abs(dy)) (if (dx < 0) Dir.LEFT else Dir.RIGHT)
                    else (if (dy < 0) Dir.UP else Dir.DOWN)
                    if (newDir != Dir.CENTER) press.moved = true
                    if (newDir != press.dir) {
                        press.dir = newDir
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                release(e.getPointerId(e.actionIndex))
            }
            MotionEvent.ACTION_CANCEL -> {
                presses.clear()
                handler.removeCallbacksAndMessages(null)
                invalidate()
            }
        }
        return true
    }

    private fun release(pointerId: Int) {
        val press = presses.remove(pointerId) ?: return
        if (!press.consumed) {
            val key = press.kr.key
            var dir = press.dir
            // 割当のない方向は中央扱い
            if (dir != Dir.CENTER && key.flick?.getOrNull(dir) == null) dir = Dir.CENTER
            listener.onKey(key, dir)
        }
        invalidate()
    }

    /** レイアウトの切り替えなどで、押しているキーを捨てる */
    fun cancelPresses() {
        presses.clear()
        handler.removeCallbacksAndMessages(null)
        invalidate()
    }

    private fun scheduleRepeat(press: Press, delay: Long) {
        handler.postDelayed({
            if (presses.containsValue(press)) {
                listener.onKey(press.kr.key, Dir.CENTER)
                scheduleRepeat(press, REPEAT_INTERVAL)
            }
        }, delay)
    }

    companion object {
        private const val REPEAT_START = 400L
        private const val REPEAT_INTERVAL = 50L
    }
}
