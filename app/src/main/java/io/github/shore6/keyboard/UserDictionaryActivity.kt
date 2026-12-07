package io.github.shore6.keyboard

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** ユーザー辞書の登録・削除 */
class UserDictionaryActivity : Activity() {
    private lateinit var user: UserData
    private lateinit var list: LinearLayout
    private lateinit var count: TextView
    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "ユーザー辞書"
        user = Store.user(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        root.addView(text("ユーザー辞書", 24f, bold = true))
        root.addView(
            text(
                "登録した単語は、読みを入力したときの変換候補に出ます。読みはひらがな (カタカナ・英数字も可) で入力します。" +
                    "英字の読み (例: brb → be right back) は英語入力で自動修正・候補に使われます。",
                13f,
            ).apply { alpha = 0.75f }
        )
        val reading = EditText(this).apply {
            hint = "読み (例: しょあ)"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val word = EditText(this).apply {
            hint = "単語 (例: Shore6)"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
            intent.getStringExtra(EXTRA_WORD)?.let { setText(it) }
        }
        root.addView(word)
        root.addView(reading)
        root.addView(Button(this).apply {
            text = "登録"
            isAllCaps = false
            setOnClickListener {
                val r = reading.text.toString()
                val w = word.text.toString()
                when {
                    r.isBlank() || w.isBlank() -> toast("読みと単語を入力してください")
                    r.any { it == '\t' || it == '\n' } -> toast("読みに使えない文字があります")
                    user.addUserWord(r, w) -> {
                        toast("登録しました")
                        reading.setText("")
                        word.setText("")
                        refresh()
                    }
                    else -> toast("登録済みか、長すぎます")
                }
            }
        })
        count = text("", 13f).apply { setPadding(0, pad, 0, pad / 3) }
        root.addView(count)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
        if (word.text.isNotEmpty()) reading.requestFocus()
    }

    private fun refresh() {
        list.removeAllViews()
        val words = user.userDictionary().sortedWith(compareBy({ it.reading }, { it.word }))
        count.text = if (words.isEmpty()) "登録した単語はありません" else "登録した単語 (${words.size})"
        for (uw in words) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val label = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            label.addView(text(uw.word, 16f))
            label.addView(text(uw.reading, 12f).apply { alpha = 0.7f; setPadding(0, 0, 0, pad / 3) })
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = "削除"
                isAllCaps = false
                setOnClickListener {
                    AlertDialog.Builder(this@UserDictionaryActivity)
                        .setMessage("「${uw.word}」(${uw.reading}) を削除しますか?")
                        .setPositiveButton("削除") { _, _ ->
                            user.removeUserWord(uw)
                            refresh()
                        }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            })
            list.addView(row)
        }
    }

    override fun onPause() {
        super.onPause()
        user.flush()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun text(s: String, sp: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, pad / 4, 0, pad / 4)
    }

    companion object {
        const val EXTRA_WORD = "word"
    }
}
