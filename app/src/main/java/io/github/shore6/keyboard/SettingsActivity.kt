package io.github.shore6.keyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 設定画面: 有効化の手順、見た目・入力・変換の設定、使い方、ライセンス */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private val pad by lazy { dp(16) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        build()
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
    }

    private fun build() {
        val ime = getString(R.string.ime_name)
        root.addView(text(getString(R.string.app_name), 26f, bold = true))

        section("キーボードを使う")
        root.addView(text("1. 「$ime」をオンにします。"))
        root.addView(button("入力方法の設定を開く") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) })
        root.addView(text("2. キーボードを「$ime」に切り替えます。"))
        root.addView(button("キーボードを切り替える") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        })
        root.addView(text("3. ここで試し打ちできます。"))
        root.addView(EditText(this).apply { hint = "テスト入力" })

        section("見た目")
        choice(
            "テーマ", Prefs.THEME, prefs.theme,
            listOf("dark" to "ダーク", "light" to "ライト", "system" to "端末の設定に合わせる"),
        )
        seek("キーの高さ", Prefs.KEY_HEIGHT, prefs.keyHeight, 70, 140, 5) { "$it%" }

        section("入力")
        switch("キーを押したときに振動", Prefs.VIBRATE, prefs.vibrate)
        switch("キーを押したときに音を鳴らす", Prefs.SOUND, prefs.sound)
        switch(
            "フリックのガイドを表示", Prefs.FLICK_GUIDE, prefs.flickGuide,
            "オンにすると、かなキーを押したときに上下左右の文字を十字に表示します。オフのときは押しているキーの中にフリック先の文字を表示します。",
        )
        switch(
            "トグル入力", Prefs.TOGGLE_INPUT, prefs.toggleInput,
            "同じかなキーを続けて押すと「あ→い→う」と文字が変わります。オフにするとフリック入力だけになります。",
        )
        seek("長押しと判定するまでの時間", Prefs.LONG_PRESS_MS, prefs.longPressMs, 200, 1000, 50) { "${it}ms" }
        seek("フリックと判定する距離", Prefs.FLICK_DISTANCE, prefs.flickDistance, 10, 50, 2) { "${it}dp" }

        section("日本語")
        switch(
            "変換候補を 2 行で表示", Prefs.TWO_ROWS, prefs.twoRows,
            "1 行目に入力全体の変換、2 行目に先頭の文節の候補を表示します。",
        )
        switch(
            "入力を学習する", Prefs.LEARNING, prefs.learning,
            "選んだ変換候補・よく続けて入力する語・英単語を覚えて、次から上に表示します。パスワード欄やシークレットモードでは学習しません。",
        )
        root.addView(button("学習した内容を消去") {
            AlertDialog.Builder(this)
                .setTitle("学習した内容を消去")
                .setMessage("変換・予測の学習をすべて消去します。ユーザー辞書は消えません。")
                .setPositiveButton("消去") { _, _ ->
                    Store.user(this).clearLearning()
                    Toast.makeText(this, "消去しました", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("キャンセル", null)
                .show()
        })
        root.addView(button("ユーザー辞書") { startActivity(Intent(this, UserDictionaryActivity::class.java)) })

        section("English")
        switch("予測候補を表示", Prefs.EN_SUGGEST, prefs.enSuggest)
        switch(
            "自動修正", Prefs.EN_AUTOCORRECT, prefs.enAutoCorrect,
            "スペースや句読点を入力したときに、つづりの誤りを直します (teh → the)。直後に ⌫ を押すと元に戻ります。",
        )
        switch("文頭を自動で大文字にする", Prefs.EN_AUTOCAPS, prefs.enAutoCaps)

        section("使い方")
        root.addView(
            text(
                "・地球儀キー: 日本語 ⇔ 英語 (長押しで別のキーボードへ切り替え)\n" +
                    "・日本語: タップでトグル入力、上下左右にフリック。長押しで右上の数字\n" +
                    "・入力中は候補バーから選ぶか、「候補」「変換」で順に選んで「OK」で確定\n" +
                    "・入力中の ‹ ›: 先頭の文節の区切りを縮める・伸ばす (文節の区切り直し)\n" +
                    "・↺: トグルを 1 つ戻す / 候補を 1 つ戻す / 直前の確定を取り消して読みに戻す\n" +
                    "・候補バーの •••: 候補の一覧。何も入力していないときは絵文字・記号・設定・全角/半角・テキスト編集\n" +
                    "・英語: 長押しまたは上フリックで右上の記号。自動修正の直後の ⌫ で元の語に戻す。スペース 2 回でピリオド",
                14f,
            )
        )

        section("ライセンス")
        val license = try {
            assets.open("licenses.txt").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            "(読み込めませんでした)"
        }
        root.addView(
            text(
                "かな漢字変換には Mozc のオープンソース辞書 (IPAdic ほか)、英語の予測には AOSP LatinIME の単語リスト、" +
                    "絵文字の分類には Unicode のデータを使用しています。\n\n$license",
                11f,
            )
        )
    }

    // ---------------- 部品 ----------------

    private fun text(s: String, sp: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, pad / 3, 0, pad / 3)
    }

    private fun section(title: String) {
        root.addView(View(this).apply { minimumHeight = pad })
        root.addView(text(title, 18f, bold = true).apply {
            setTextColor(0xFF5BA4DE.toInt())
            setPadding(0, pad, 0, pad / 3)
        })
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun summary(s: String) = text(s, 12.5f).apply {
        alpha = 0.7f
        setPadding(0, 0, 0, pad / 2)
    }

    private fun switch(label: String, key: String, value: Boolean, note: String? = null) {
        root.addView(Switch(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isChecked = value
            setPadding(0, pad / 2, 0, pad / 2)
            setOnCheckedChangeListener { _, checked -> prefs.sp.edit().putBoolean(key, checked).apply() }
        })
        note?.let { root.addView(summary(it)) }
    }

    private fun seek(label: String, key: String, value: Int, min: Int, max: Int, step: Int, format: (Int) -> String) {
        val title = text("$label: ${format(value)}")
        root.addView(title)
        root.addView(SeekBar(this).apply {
            this.max = (max - min) / step
            progress = (value - min) / step
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p * step
                    title.text = "$label: ${format(v)}"
                    if (fromUser) prefs.sp.edit().putInt(key, v).apply()
                }

                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        })
    }

    private fun choice(label: String, key: String, value: String, options: List<Pair<String, String>>) {
        root.addView(text(label))
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for ((v, name) in options) {
            val rb = RadioButton(this).apply {
                text = name
                id = View.generateViewId()
                gravity = Gravity.CENTER_VERTICAL
            }
            group.addView(rb)
            if (v == value) rb.isChecked = true
            rb.setOnCheckedChangeListener { _, checked -> if (checked) prefs.sp.edit().putString(key, v).apply() }
        }
        root.addView(group)
    }
}
