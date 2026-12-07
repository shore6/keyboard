package io.github.shore6.keyboard

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import org.robolectric.Robolectric

/** テスト用: 文字列を編集するだけの入力欄につないだキーボード */
class ImeHarness(inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) {
    val ime: KeyboardIME = Robolectric.buildService(KeyboardIME::class.java).create().get()
    val text = SpannableStringBuilder()
    val view: View = ime.onCreateInputView()
    val info = EditorInfo().apply {
        this.inputType = inputType
        imeOptions = EditorInfo.IME_ACTION_NONE
    }

    private val ic = object : BaseInputConnection(View(ime), true) {
        override fun getEditable() = text

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN) return true
            val start = Selection.getSelectionStart(text)
            val end = Selection.getSelectionEnd(text)
            when (event.keyCode) {
                KeyEvent.KEYCODE_DEL -> when {
                    start != end -> text.delete(minOf(start, end), maxOf(start, end))
                    start > 0 -> text.delete(start - 1, start)
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> Selection.setSelection(text, maxOf(0, start - 1))
                KeyEvent.KEYCODE_DPAD_RIGHT -> Selection.setSelection(text, minOf(text.length, start + 1))
                KeyEvent.KEYCODE_ENTER -> commitText("\n", 1)
            }
            return true
        }
    }

    init {
        Selection.setSelection(text, 0)
        val f1 = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f1.isAccessible = true
        f1.set(ime, ic)
        val f2 = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
        f2.isAccessible = true
        f2.set(ime, info)
        // 学習データは同じプロセスで共有されるので、テストごとに空にする
        val user = Store.user(ime)
        user.clearLearning()
        user.userDictionary().forEach(user::removeUserWord)
        ime.onStartInputView(info, false)
    }

    /** 確定した文字だけ (入力中の部分も含めた全体は text) */
    val committed: String
        get() {
            val s = BaseInputConnection.getComposingSpanStart(text)
            val e = BaseInputConnection.getComposingSpanEnd(text)
            return if (s < 0 || e < 0) text.toString() else text.substring(0, s) + text.substring(e)
        }

    val composing: String
        get() {
            val s = BaseInputConnection.getComposingSpanStart(text)
            val e = BaseInputConnection.getComposingSpanEnd(text)
            return if (s < 0 || e < 0) "" else text.substring(s, e)
        }

    fun key(layout: KeyboardLayout, label: String): Key =
        layout.rows.flatten().firstOrNull { it.label == label } ?: error("no key $label")

    fun key(layout: KeyboardLayout, code: Code): Key =
        layout.rows.flatten().firstOrNull { it.code == code } ?: error("no key $code")

    fun press(key: Key, dir: Int = Dir.CENTER) = ime.onKey(key, dir)

    /** かなをフリックで打つ (行の先頭の文字のキーと方向を探す) */
    fun typeKana(s: String) {
        for (c in s) {
            var done = false
            loop@ for (k in Layouts.japanese.rows.flatten()) {
                if (k.code != Code.KANA) continue
                val f = k.flick ?: continue
                for (d in 0..4) if (f.getOrNull(d) == c.toString()) {
                    press(k, d)
                    // 同じキーを続けて押すとトグルになるので › で文字を確定しておく
                    if (d == Dir.CENTER) press(key(Layouts.japanese, Code.RIGHT))
                    done = true
                    break@loop
                }
            }
            if (!done) {
                // 小書き・濁点: 元の文字を打ってから ゛゜小
                val base = BASE[c] ?: error("cannot type $c")
                typeKana(base.first.toString())
                repeat(base.second) { press(key(Layouts.japanese, Code.DAKUTEN)) }
            }
        }
    }

    fun typeEnglish(s: String) {
        for (c in s) {
            when (c) {
                ' ' -> press(key(Layouts.english, Code.SPACE))
                else -> {
                    val k = Layouts.english.rows.flatten().firstOrNull { it.text == c.lowercase() }
                        ?: Layouts.symbols1.rows.flatten().firstOrNull { it.text == c.toString() }
                        ?: error("no key for $c")
                    if (c.isUpperCase() && ime.shiftState() == 0) press(key(Layouts.english, Code.SHIFT))
                    if (!c.isUpperCase() && ime.shiftState() != 0) {
                        // 自動の大文字を解除
                        while (ime.shiftState() != 0) press(key(Layouts.english, Code.SHIFT))
                    }
                    press(k)
                }
            }
        }
    }

    companion object {
        /** ゛゜小 を何回押すか */
        private val BASE: Map<Char, Pair<Char, Int>> = buildMap {
            val voiced = "かきくけこさしすせそたちてとはひふへほ"
            val v = "がぎぐげござじずぜぞだぢでどばびぶべぼ"
            for (i in voiced.indices) put(v[i], voiced[i] to 1)
            put('づ', 'つ' to 2)
            val p = "ぱぴぷぺぽ"
            for (i in p.indices) put(p[i], "はひふへほ"[i] to 2)
            val small = "ぁぃぅぇぉゃゅょゎ"
            val big = "あいうえおやゆよわ"
            for (i in small.indices) put(small[i], big[i] to 1)
            put('っ', 'つ' to 1)
        }
    }
}
