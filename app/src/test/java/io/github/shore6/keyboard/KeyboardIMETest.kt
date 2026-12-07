package io.github.shore6.keyboard

import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** キー操作から入力欄の文字列までの動作 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardIMETest {
    private val ja = Layouts.japanese

    private fun ImeHarness.strip() = (view as ViewGroup).getChildAt(0) as SuggestionStrip
    private fun ImeHarness.keyboard() = (view as ViewGroup).getChildAt(1) as KeyboardView
    private fun ImeHarness.panel() = (view as ViewGroup).getChildAt(2) as PanelView

    @Test
    fun convertsAndCommits() {
        val h = ImeHarness()
        h.typeKana("きょうはいいてんきです")
        assertEquals("きょうはいいてんきです", h.composing)
        assertFalse(h.strip().isToolbar)
        // 候補キーで最初の候補を選び、OK で確定
        h.press(h.key(ja, Code.SPACE))
        assertEquals("今日はいい天気です", h.composing)
        h.press(h.key(ja, Code.ENTER))
        assertEquals("今日はいい天気です", h.committed)
        assertEquals("", h.composing)
    }

    @Test
    fun okWithoutConversionCommitsKana() {
        val h = ImeHarness()
        h.typeKana("てすと")
        h.press(h.key(ja, Code.ENTER))
        assertEquals("てすと", h.text.toString())
    }

    @Test
    fun candidateTapKeepsRest() {
        val h = ImeHarness()
        h.typeKana("こんにちはせかい")
        // 2 行表示: 1 行目は読み全体の候補、2 行目は先頭の文節の候補。先頭の文節を選ぶと残りは入力中のまま
        h.ime.onStripItem(0)
        assertEquals("こんにちは世界", h.committed)
        assertEquals("", h.composing)
    }

    @Test
    fun resegmentsWithArrows() {
        val h = ImeHarness()
        h.typeKana("きょうはいいてんきです")
        // ‹: 先頭の文節 (きょうは) だけを変換
        h.press(h.key(ja, Code.LEFT))
        assertEquals("今日はいいてんきです", h.composing)
        // ‹ もう一度: きょう だけ
        h.press(h.key(ja, Code.LEFT))
        assertEquals("今日はいいてんきです", h.composing)
        assertTrue(h.composing.startsWith("今日"))
        // OK で先頭だけ確定し、残りは入力中のまま
        h.press(h.key(ja, Code.ENTER))
        assertEquals("今日", h.committed)
        assertEquals("はいいてんきです", h.composing)
        // ⌫ で変換をやめずに読みを消せる
        h.press(h.key(ja, Code.BACKSPACE))
        assertEquals("はいいてんきで", h.composing)
    }

    @Test
    fun undoRestoresReading() {
        val h = ImeHarness()
        h.typeKana("きしゃ")
        h.press(h.key(ja, Code.SPACE))
        val chosen = h.composing
        h.press(h.key(ja, Code.ENTER))
        assertEquals(chosen, h.committed)
        // ↺: 直前の確定を取り消して読みに戻す
        h.press(h.key(ja, Code.UNDO))
        assertEquals("", h.committed)
        assertEquals("きしゃ", h.composing)
    }

    @Test
    fun learnsAndPredictsNextWord() {
        val h = ImeHarness()
        h.typeKana("きしゃ")
        // 2 番目の候補を選んで確定すると、次からは先頭に出る
        h.press(h.key(ja, Code.SPACE))
        h.press(h.key(ja, Code.SPACE))
        val second = h.composing
        h.press(h.key(ja, Code.ENTER))
        h.press(h.key(ja, Code.ENTER)) // 改行 (つながりを切る)
        h.typeKana("きしゃ")
        h.press(h.key(ja, Code.SPACE))
        assertEquals(second, h.composing)
        h.press(h.key(ja, Code.ENTER))

        // おはよう → ございます と続けて入力すると、次に おはよう を確定したとき ございます を予測する
        h.text.clear()
        h.typeKana("おはよう")
        h.press(h.key(ja, Code.ENTER))
        h.typeKana("ございます")
        h.press(h.key(ja, Code.ENTER))
        h.press(h.key(ja, Code.ENTER))
        h.typeKana("おはよう")
        h.press(h.key(ja, Code.ENTER))
        assertFalse(h.strip().isToolbar)
        h.ime.onStripItem(0)
        assertTrue(h.text.toString(), h.text.endsWith("おはようございます"))
    }

    @Test
    fun englishAutoCorrectAndRevert() {
        val h = ImeHarness()
        h.press(h.key(ja, Code.GLOBE))
        h.typeEnglish("Teh ")
        assertEquals("The ", h.text.toString())
        // 直後の ⌫ で元に戻し、もう直さない
        h.press(h.key(Layouts.english, Code.BACKSPACE))
        assertEquals("Teh", h.text.toString())
        h.press(h.key(Layouts.english, Code.SPACE))
        assertEquals("Teh ", h.text.toString())
        // スペース 2 回でピリオド
        h.typeEnglish("go  ")
        assertEquals("Teh go. ", h.text.toString())
    }

    @Test
    fun englishSuggestionsAndFullWidth() {
        val h = ImeHarness()
        h.press(h.key(ja, Code.GLOBE))
        h.typeEnglish("tomo")
        assertEquals("tomo", h.composing)
        assertFalse(h.strip().isToolbar)
        // ••• で一覧を開いて選ぶ
        h.ime.onStripMore()
        assertEquals(View.VISIBLE, h.panel().visibility)
        // 一覧は入力どおりの語 + 候補
        val all = (listOf("tomo") + EnglishPredictor(EnglishDictionary(ConverterTest.map("en.bin")), null).suggest("tomo").suggestions).distinct()
        h.ime.onPanelCandidate(all.indexOf("tomorrow"))
        assertEquals(View.GONE, h.panel().visibility)
        assertEquals("tomorrow ", h.text.toString())
        // 全角
        h.text.clear()
        h.ime.onTool(SuggestionStrip.TOOL_WIDTH)
        h.typeEnglish("ab1")
        assertEquals("ａｂ１", h.text.toString())
        h.ime.onTool(SuggestionStrip.TOOL_WIDTH)
    }

    @Test
    fun palettesAndPanels() {
        val h = ImeHarness()
        h.ime.onTool(SuggestionStrip.TOOL_EMOJI)
        assertEquals(View.VISIBLE, h.panel().visibility)
        assertEquals(View.GONE, h.keyboard().visibility)
        h.ime.onPanelItem(PanelView.KIND_EMOJI, "😀")
        assertEquals("😀", h.text.toString())
        h.ime.onPanelKind(PanelView.KIND_KAOMOJI)
        h.ime.onPanelItem(PanelView.KIND_KAOMOJI, "(^^)")
        h.ime.onPanelBackspace()
        h.ime.onPanelClose()
        assertEquals(View.VISIBLE, h.keyboard().visibility)
        assertEquals(View.GONE, h.panel().visibility)
        // 最近使ったものは次に開いたときの先頭のタブに入る
        assertEquals(listOf("😀"), Prefs(h.ime).recent("emoji"))

        // テキスト編集
        h.ime.onTool(SuggestionStrip.TOOL_EDIT)
        assertTrue(h.keyboard().layout === Layouts.edit)
        h.press(Layouts.edit.rows.flatten().first { it.text == "left" })
        h.press(h.key(Layouts.edit, Code.CLOSE))
        assertTrue(h.keyboard().layout === Layouts.japanese)

        // ツール
        h.ime.onTool(SuggestionStrip.TOOL_MORE)
        assertTrue(h.keyboard().layout === Layouts.tools)
        h.press(Layouts.tools.rows.flatten().first { it.text == "symbol" })
        assertEquals(View.VISIBLE, h.panel().visibility)
        h.ime.onPanelClose()
        assertTrue(h.keyboard().layout === Layouts.japanese)
    }

    @Test
    fun userDictionaryWord() {
        val h = ImeHarness()
        Store.user(h.ime).addUserWord("しょあ", "Shore6")
        h.typeKana("しょあ")
        h.press(h.key(ja, Code.SPACE))
        assertEquals("Shore6", h.composing)
    }
}
