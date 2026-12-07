package io.github.shore6.keyboard

object Kana {
    private val cycles: Map<Char, String>

    init {
        val list = mutableListOf<String>()
        // 濁点のみ
        for (c in "かきくけこさしすせそたちてと") list.add("$c${c + 1}")
        list.add("つっづ")
        // 濁点・半濁点
        for (c in "はひふへほ") list.add("$c${c + 1}${c + 2}")
        // 小書き
        list.add("あぁ"); list.add("いぃ"); list.add("うぅゔ"); list.add("えぇ"); list.add("おぉ")
        list.add("やゃ"); list.add("ゆゅ"); list.add("よょ"); list.add("わゎ")
        val m = HashMap<Char, String>()
        for (s in list) for (c in s) m[c] = s
        cycles = m
    }

    /** ゛゜小 キー: 次の形に変える (変えられなければ null) */
    fun nextVariant(c: Char): Char? {
        val s = cycles[c] ?: return null
        return s[(s.indexOf(c) + 1) % s.length]
    }

    fun isHiragana(c: Char) = c in 'ぁ'..'ゖ' || c == 'ー'

    fun toKatakana(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in 'ぁ'..'ゖ') c + 0x60 else c)
        return sb.toString()
    }

    fun toHiragana(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in 'ァ'..'ヶ') c - 0x60 else c)
        return sb.toString()
    }

    // 全角カタカナ → 半角カタカナ (U+FF61..FF9D と同じ並び)
    private const val FULL_KANA = "。「」、・ヲァィゥェォャュョッーアイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワン"
    private val halfKana: Map<Char, String> = HashMap<Char, String>().apply {
        FULL_KANA.forEachIndexed { i, c -> put(c, (0xFF61 + i).toChar().toString()) }
        for (c in "ガギグゲゴザジズゼゾダヂヅデドバビブベボ") put(c, get(c - 1) + "ﾞ")
        for (c in "パピプペポ") put(c, get(c - 2) + "ﾟ")
        put('ヴ', "ｳﾞ")
        put('゛', "ﾞ")
        put('゜', "ﾟ")
    }

    /** ひらがな・カタカナを半角カタカナに (変換できない文字はそのまま) */
    fun toHalfKatakana(s: CharSequence): String {
        val sb = StringBuilder(s.length + 4)
        for (c in toKatakana(s)) sb.append(halfKana[c] ?: c.toString())
        return sb.toString()
    }

    /** 半角英数記号を全角に */
    fun toFullWidth(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(toFullWidth(c))
        return sb.toString()
    }

    fun toFullWidth(c: Char): Char = when (c) {
        in '!'..'~' -> c + 0xFEE0
        ' ' -> '　'
        else -> c
    }

    /** 全角英数記号を半角に */
    fun toHalfWidth(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(
            when (c) {
                in '！'..'～' -> c - 0xFEE0
                '　' -> ' '
                else -> c
            }
        )
        return sb.toString()
    }
}
