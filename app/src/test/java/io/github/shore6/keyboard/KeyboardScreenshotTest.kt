package io.github.shore6.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 候補バーを含むキーボード全体をいろいろな状態で PNG に描画する (build/screenshots/) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class KeyboardScreenshotTest {
    private fun render(name: String, h: ImeHarness) {
        val view = h.view
        val w = 1080
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, w, view.measuredHeight)
        // 候補バーの枠の計算などは大きさが決まってから行われるので、もう一度
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, w, view.measuredHeight)
        val bmp = Bitmap.createBitmap(w, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun harness(lang: String = "ja", theme: String = "dark"): ImeHarness {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        Prefs(ctx).sp.edit().putString(Prefs.LANG, lang).putString(Prefs.THEME, theme).commit()
        return ImeHarness()
    }

    @Test
    fun english() {
        render("0_en", harness("en").apply { typeEnglish("Code") })
        render("0_en_autocorrect", harness("en").apply { typeEnglish("Teh") })
        render("1_sym1", harness("en").apply {
            press(key(Layouts.english, Code.SYMBOL))
            for (s in listOf(":", "'", "[", "*", "(", ")")) press(key(Layouts.symbols1, s))
            text.clear()
        })
        render("2_sym2", harness("en").apply {
            press(key(Layouts.english, Code.SYMBOL))
            press(key(Layouts.symbols1, Code.SYMBOL_PAGE))
        })
    }

    @Test
    fun japanese() {
        render("3_ja", harness())
        render("4_ja_num", harness().apply { press(key(Layouts.japanese, Code.JA_NUMBER)) })
        render("5_ja_conv", harness().apply { typeKana("こんにちはせかい") })
        render("6_ja_selected", harness().apply {
            typeKana("きょうはいいてんきです")
            press(key(Layouts.japanese, Code.SPACE))
            press(key(Layouts.japanese, Code.SPACE))
        })
        render("7_ja_segment", harness().apply {
            typeKana("きょうはいいてんきです")
            press(key(Layouts.japanese, Code.LEFT))
        })
        render("8_ja_light", harness(theme = "light").apply { typeKana("こんにちはせかい") })
    }

    /** な を押して上にフリックしている途中 (十字のガイドは出さず、キーの中にフリック先の文字を出す) */
    @Test
    fun flick() {
        for ((name, guide) in listOf("15_flick" to false, "16_flick_guide" to true)) {
            val ctx = org.robolectric.RuntimeEnvironment.getApplication()
            Prefs(ctx).sp.edit().putBoolean(Prefs.FLICK_GUIDE, guide).commit()
            val h = harness()
            val kv = (h.view as android.view.ViewGroup).getChildAt(1) as KeyboardView
            render("tmp", h)
            val x = kv.width / 2f
            val y = kv.keyboardHeight / 4f * 1.5f
            val t = android.os.SystemClock.uptimeMillis()
            kv.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
            kv.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 50, android.view.MotionEvent.ACTION_MOVE, x, y - 120f, 0))
            render(name, h)
            kv.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 100, android.view.MotionEvent.ACTION_UP, x, y - 120f, 0))
            org.junit.Assert.assertEquals("ぬ", h.composing)
        }
        File("build/screenshots/tmp.png").delete()
    }

    @Test
    fun panels() {
        render("9_candidates", harness().apply {
            typeKana("かんじ")
            ime.onStripMore()
        })
        render("10_emoji", harness().apply { ime.onTool(SuggestionStrip.TOOL_EMOJI) })
        render("11_kaomoji", harness().apply {
            ime.onTool(SuggestionStrip.TOOL_SYMBOL)
            ime.onPanelKind(PanelView.KIND_KAOMOJI)
        })
        render("12_symbols", harness().apply { ime.onTool(SuggestionStrip.TOOL_SYMBOL) })
        render("13_edit", harness().apply { ime.onTool(SuggestionStrip.TOOL_EDIT) })
        render("14_tools", harness().apply { ime.onTool(SuggestionStrip.TOOL_MORE) })
    }
}
