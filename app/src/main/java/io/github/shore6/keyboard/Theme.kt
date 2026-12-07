package io.github.shore6.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration

/** キーボードの配色 */
class Theme(
    val dark: Boolean,
    /** キーの間の背景 */
    val background: Int,
    val key: Int,
    val keyPressed: Int,
    /** 機能キー (‹ › ⌫ など) */
    val func: Int,
    val funcPressed: Int,
    val text: Int,
    /** キーの右上の小さい文字 */
    val hint: Int,
    /** 決定キーの文字・選択中の項目 */
    val accent: Int,
    /** 候補バー */
    val strip: Int,
    /** 候補バーのアイコンの丸 */
    val stripIcon: Int,
    /** 選んでいる候補の背景 */
    val selected: Int,
    /** 区切り線 */
    val divider: Int,
    /** 使えないアイコンなど */
    val dim: Int,
) {
    companion object {
        // 参考画像 (Samsung キーボードのダーク) に合わせた色
        val DARK = Theme(
            dark = true,
            background = 0xFF0B0C0D.toInt(),
            key = 0xFF25323A.toInt(),
            keyPressed = 0xFF3B4D57.toInt(),
            func = 0xFF171C20.toInt(),
            funcPressed = 0xFF2C343A.toInt(),
            text = 0xFFF5F7F9.toInt(),
            hint = 0xFF90979D.toInt(),
            accent = 0xFF9ACCED.toInt(),
            strip = 0xFF171C20.toInt(),
            stripIcon = 0xFF2D3236.toInt(),
            selected = 0xFF33404A.toInt(),
            divider = 0xFF262D33.toInt(),
            dim = 0xFF4A5055.toInt(),
        )

        val LIGHT = Theme(
            dark = false,
            background = 0xFFE4E7EA.toInt(),
            key = 0xFFFFFFFF.toInt(),
            keyPressed = 0xFFD2D8DD.toInt(),
            func = 0xFFF3F5F7.toInt(),
            funcPressed = 0xFFD9DEE2.toInt(),
            text = 0xFF1E2327.toInt(),
            hint = 0xFF7A838A.toInt(),
            accent = 0xFF1A73C8.toInt(),
            strip = 0xFFF3F5F7.toInt(),
            stripIcon = 0xFFE2E6E9.toInt(),
            selected = 0xFFD5E3F0.toInt(),
            divider = 0xFFD6DBDF.toInt(),
            dim = 0xFFB4BBC1.toInt(),
        )

        fun of(context: Context, prefs: Prefs): Theme = when (prefs.theme) {
            "light" -> LIGHT
            "system" -> {
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (night == Configuration.UI_MODE_NIGHT_NO) LIGHT else DARK
            }
            else -> DARK
        }
    }
}

/** 設定値 (設定画面とキーボードで共有する SharedPreferences "settings") */
class Prefs(val sp: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(NAME, Context.MODE_PRIVATE))

    /** "dark" / "light" / "system" */
    val theme get() = sp.getString(THEME, "dark") ?: "dark"
    /** キーの高さ (%) */
    val keyHeight get() = sp.getInt(KEY_HEIGHT, 100).coerceIn(70, 140)
    val vibrate get() = sp.getBoolean(VIBRATE, true)
    val sound get() = sp.getBoolean(SOUND, false)
    /** フリック時に十字のガイドを出すか */
    val flickGuide get() = sp.getBoolean(FLICK_GUIDE, false)
    /** 同じかなキーの連打で次の文字にするか (オフならフリック入力のみ) */
    val toggleInput get() = sp.getBoolean(TOGGLE_INPUT, true)
    val longPressMs get() = sp.getInt(LONG_PRESS_MS, 400).coerceIn(200, 1000)
    /** フリックと判定する距離 (dp) */
    val flickDistance get() = sp.getInt(FLICK_DISTANCE, 22).coerceIn(10, 50)
    /** 日本語の変換中は候補を 2 行で出す */
    val twoRows get() = sp.getBoolean(TWO_ROWS, true)
    val learning get() = sp.getBoolean(LEARNING, true)
    val enSuggest get() = sp.getBoolean(EN_SUGGEST, true)
    val enAutoCorrect get() = sp.getBoolean(EN_AUTOCORRECT, true)
    val enAutoCaps get() = sp.getBoolean(EN_AUTOCAPS, true)

    var fullWidth: Boolean
        get() = sp.getBoolean(FULL_WIDTH, false)
        set(v) = sp.edit().putBoolean(FULL_WIDTH, v).apply()

    var lang: String
        get() = sp.getString(LANG, "ja") ?: "ja"
        set(v) = sp.edit().putString(LANG, v).apply()

    /** 最近使った絵文字・記号など (新しい順) */
    fun recent(kind: String): List<String> =
        sp.getString("recent_$kind", null)?.split('\u0001')?.filter { it.isNotEmpty() } ?: emptyList()

    fun addRecent(kind: String, item: String, max: Int = 32) {
        val list = (listOf(item) + recent(kind).filter { it != item }).take(max)
        sp.edit().putString("recent_$kind", list.joinToString("\u0001")).apply()
    }

    companion object {
        const val NAME = "settings"
        const val THEME = "theme"
        const val KEY_HEIGHT = "key_height"
        const val VIBRATE = "vibrate"
        const val SOUND = "sound"
        const val FLICK_GUIDE = "flick_guide"
        const val TOGGLE_INPUT = "toggle_input"
        const val LONG_PRESS_MS = "long_press_ms"
        const val FLICK_DISTANCE = "flick_distance"
        const val TWO_ROWS = "two_rows"
        const val LEARNING = "learning"
        const val EN_SUGGEST = "en_suggest"
        const val EN_AUTOCORRECT = "en_autocorrect"
        const val EN_AUTOCAPS = "en_autocaps"
        const val FULL_WIDTH = "full_width"
        const val LANG = "lang"
    }
}
