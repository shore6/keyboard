package io.github.shore6.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.sin

/** 候補バーやキーのアイコンを線で描く (画像リソースを使わない) */
object Icons {
    const val EMOJI = 0
    const val SYMBOL = 1
    const val SETTINGS = 2
    const val WIDTH = 3
    const val EDIT = 4
    const val MORE = 5
    const val KAOMOJI = 6
    const val DICT = 7
    const val KEYBOARD = 8
    const val DOWN = 9
    const val UP = 10
    const val UNDO = 11
    const val LEFT = 12
    const val RIGHT = 13
    const val ADD = 14
    const val CLOCK = 15

    private val path = Path()
    private val oval = RectF()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    /**
     * @param s     アイコンの大きさ (px)
     * @param state WIDTH のとき 0: 無効 1: 半角 2: 全角
     * @param dim   WIDTH の選ばれていない側の色
     */
    fun draw(canvas: Canvas, icon: Int, cx: Float, cy: Float, s: Float, color: Int, state: Int = 0, dim: Int = color) {
        stroke.color = color
        stroke.strokeWidth = s * 0.075f
        fill.color = color
        text.color = color
        when (icon) {
            EMOJI -> {
                canvas.drawCircle(cx, cy, s * 0.42f, stroke)
                canvas.drawCircle(cx - s * 0.15f, cy - s * 0.1f, s * 0.05f, fill)
                canvas.drawCircle(cx + s * 0.15f, cy - s * 0.1f, s * 0.05f, fill)
                oval.set(cx - s * 0.21f, cy - s * 0.1f, cx + s * 0.21f, cy + s * 0.24f)
                canvas.drawArc(oval, 25f, 130f, false, stroke)
            }
            SYMBOL -> {
                stroke.strokeWidth = s * 0.06f
                oval.set(cx - s * 0.42f, cy - s * 0.42f, cx + s * 0.42f, cy + s * 0.42f)
                canvas.drawRoundRect(oval, s * 0.12f, s * 0.12f, stroke)
                text.textSize = s * 0.34f
                centered(canvas, "!?#", cx, cy, text)
            }
            SETTINGS -> {
                path.reset()
                val r0 = s * 0.34f
                val r1 = s * 0.45f
                for (k in 0 until 8) {
                    val a = k * 45.0
                    val p = listOf(r0 to a - 15, r1 to a - 9, r1 to a + 9, r0 to a + 15)
                    for ((i, pr) in p.withIndex()) {
                        val x = cx + pr.first * cos(Math.toRadians(pr.second)).toFloat()
                        val y = cy + pr.first * sin(Math.toRadians(pr.second)).toFloat()
                        if (k == 0 && i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                }
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawCircle(cx, cy, s * 0.14f, stroke)
            }
            WIDTH -> {
                text.textSize = s * 0.27f
                text.color = if (state == 2) color else dim
                centered(canvas, "Full", cx, cy - s * 0.27f, text)
                text.color = if (state == 1) color else dim
                centered(canvas, "Half", cx, cy + s * 0.29f, text)
                stroke.color = if (state == 0) dim else color
                stroke.strokeWidth = s * 0.05f
                val w = s * 0.2f
                val y1 = cy - s * 0.045f
                val y2 = cy + s * 0.045f
                canvas.drawLine(cx - w, y1, cx + w, y1, stroke)
                canvas.drawLine(cx + w, y1, cx + w - s * 0.07f, y1 - s * 0.05f, stroke)
                canvas.drawLine(cx - w, y2, cx + w, y2, stroke)
                canvas.drawLine(cx - w, y2, cx - w + s * 0.07f, y2 + s * 0.05f, stroke)
            }
            EDIT -> {
                val h = s * 0.34f
                canvas.drawLine(cx, cy - h, cx, cy + h, stroke)
                canvas.drawLine(cx - s * 0.1f, cy - h, cx + s * 0.1f, cy - h, stroke)
                canvas.drawLine(cx - s * 0.1f, cy + h, cx + s * 0.1f, cy + h, stroke)
                chevron(canvas, cx - s * 0.3f, cy, s * 0.4f, left = true)
                chevron(canvas, cx + s * 0.3f, cy, s * 0.4f, left = false)
            }
            MORE -> for (i in -1..1) canvas.drawCircle(cx + i * s * 0.26f, cy, s * 0.065f, fill)
            KAOMOJI -> {
                text.textSize = s * 0.44f
                centered(canvas, "(^^)", cx, cy, text)
            }
            DICT -> {
                stroke.strokeWidth = s * 0.06f
                oval.set(cx - s * 0.32f, cy - s * 0.4f, cx + s * 0.32f, cy + s * 0.4f)
                canvas.drawRoundRect(oval, s * 0.06f, s * 0.06f, stroke)
                canvas.drawLine(cx - s * 0.18f, cy - s * 0.4f, cx - s * 0.18f, cy + s * 0.4f, stroke)
                canvas.drawLine(cx - s * 0.04f, cy - s * 0.15f, cx + s * 0.18f, cy - s * 0.15f, stroke)
                canvas.drawLine(cx - s * 0.04f, cy + s * 0.02f, cx + s * 0.18f, cy + s * 0.02f, stroke)
            }
            KEYBOARD -> {
                stroke.strokeWidth = s * 0.06f
                oval.set(cx - s * 0.45f, cy - s * 0.3f, cx + s * 0.45f, cy + s * 0.3f)
                canvas.drawRoundRect(oval, s * 0.08f, s * 0.08f, stroke)
                for (r in 0..1) for (c in -2..2) {
                    canvas.drawCircle(cx + c * s * 0.15f, cy - s * 0.14f + r * s * 0.13f, s * 0.035f, fill)
                }
                canvas.drawLine(cx - s * 0.2f, cy + s * 0.15f, cx + s * 0.2f, cy + s * 0.15f, stroke)
            }
            DOWN, UP -> {
                val d = if (icon == DOWN) 1f else -1f
                path.reset()
                path.moveTo(cx - s * 0.26f, cy - d * s * 0.12f)
                path.lineTo(cx, cy + d * s * 0.14f)
                path.lineTo(cx + s * 0.26f, cy - d * s * 0.12f)
                canvas.drawPath(path, stroke)
            }
            UNDO -> {
                // 上が少し開いた円と、12 時半の位置で左上を向く矢印 (参考画像の ↺)
                val r = s * 0.36f
                oval.set(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(oval, 287f, 329f, false, stroke)
                val a = Math.toRadians(287.0)
                val tx = cx + r * cos(a).toFloat()
                val ty = cy + r * sin(a).toFloat()
                val b = r * 0.6f
                path.reset()
                path.moveTo(tx + b, ty)
                path.lineTo(tx, ty)
                path.lineTo(tx, ty + b)
                canvas.drawPath(path, stroke)
            }
            LEFT -> chevron(canvas, cx, cy, s, left = true)
            RIGHT -> chevron(canvas, cx, cy, s, left = false)
            ADD -> {
                canvas.drawLine(cx - s * 0.3f, cy, cx + s * 0.3f, cy, stroke)
                canvas.drawLine(cx, cy - s * 0.3f, cx, cy + s * 0.3f, stroke)
            }
            CLOCK -> {
                canvas.drawCircle(cx, cy, s * 0.4f, stroke)
                canvas.drawLine(cx, cy, cx, cy - s * 0.24f, stroke)
                canvas.drawLine(cx, cy, cx + s * 0.17f, cy + s * 0.1f, stroke)
            }
        }
    }

    private fun chevron(canvas: Canvas, cx: Float, cy: Float, s: Float, left: Boolean) {
        val d = if (left) 1f else -1f
        path.reset()
        path.moveTo(cx + d * s * 0.13f, cy - s * 0.27f)
        path.lineTo(cx - d * s * 0.13f, cy)
        path.lineTo(cx + d * s * 0.13f, cy + s * 0.27f)
        canvas.drawPath(path, stroke)
    }

    fun centered(canvas: Canvas, s: String, cx: Float, cy: Float, p: Paint) {
        val fm = p.fontMetrics
        canvas.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, p)
    }
}
