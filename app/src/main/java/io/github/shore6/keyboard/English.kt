package io.github.shore6.keyboard

import java.nio.ByteBuffer

/** BuildDictionaryTask が生成した en.bin を読む (Android 非依存) */
class EnglishDictionary(private val buf: ByteBuffer) {

    class Word(val key: String, val word: String, val freq: Int, val flags: Int, val target: String?) {
        /** 候補に出さない (誤綴り・不適切語) */
        val hidden get() = flags and HIDDEN != 0
        /** 単語ではない (よくある誤綴り) */
        val notAWord get() = flags and NOT_A_WORD != 0
    }

    val wordCount: Int
    private val blockCount: Int
    private val blockSize: Int
    private val blockOffPos = 20
    private val recordsPos: Int

    init {
        require(buf.getInt(0) == 0x454E5731) { "bad en.bin" }
        wordCount = buf.getInt(4)
        blockCount = buf.getInt(8)
        blockSize = buf.getInt(12)
        recordsPos = blockOffPos + (blockCount + 1) * 4
    }

    private fun blockOff(b: Int) = recordsPos + buf.getInt(blockOffPos + b * 4)

    /** レコードを順に読むカーソル。key/len に現在のキー、lcp に直前のキーとの共通部分の長さ */
    private inner class Cursor {
        val key = ByteArray(256)
        var len = 0
        var lcp = 0
        var index = -1
        var freq = 0
        var flags = 0
        private var dispPos = -1
        private var dispLen = 0
        private var targetPos = -1
        private var targetLen = 0
        private var next = 0

        val valid get() = index in 0 until wordCount

        fun seekBlock(b: Int) {
            index = b * blockSize
            len = 0
            read(blockOff(b))
        }

        fun advance(): Boolean {
            if (index + 1 >= wordCount) {
                index = wordCount
                return false
            }
            index++
            read(next)
            return true
        }

        private fun read(pos: Int) {
            var p = pos
            val shared = buf.get(p++).toInt() and 0xFF
            val suffix = buf.get(p++).toInt() and 0xFF
            // 共通部分の長さ (ブロックの先頭では shared = 0 なので前のキーと直接比べる)
            var l = shared
            for (k in 0 until suffix) {
                val b = buf.get(p + k)
                if (l == shared + k && shared + k < len && key[shared + k] == b) l++
                key[shared + k] = b
            }
            lcp = minOf(l, shared + suffix)
            len = shared + suffix
            p += suffix
            freq = buf.get(p++).toInt() and 0xFF
            flags = buf.get(p++).toInt() and 0xFF
            if (flags and HAS_DISPLAY != 0) {
                dispLen = buf.get(p++).toInt() and 0xFF
                dispPos = p
                p += dispLen
            } else {
                dispPos = -1
            }
            if (flags and HAS_TARGET != 0) {
                targetLen = buf.get(p++).toInt() and 0xFF
                targetPos = p
                p += targetLen
            } else {
                targetPos = -1
            }
            next = p
        }

        fun compare(k: ByteArray, klen: Int): Int {
            val m = minOf(len, klen)
            for (i in 0 until m) {
                val a = key[i].toInt() and 0xFF
                val b = k[i].toInt() and 0xFF
                if (a != b) return a - b
            }
            return len - klen
        }

        fun startsWith(k: ByteArray, klen: Int): Boolean {
            if (len < klen) return false
            for (i in 0 until klen) if (key[i] != k[i]) return false
            return true
        }

        private fun utf8(pos: Int, n: Int): String {
            val b = ByteArray(n)
            for (i in 0 until n) b[i] = buf.get(pos + i)
            return String(b, Charsets.UTF_8)
        }

        fun word(): Word {
            val k = String(key, 0, len, Charsets.ISO_8859_1)
            val display = if (dispPos >= 0) utf8(dispPos, dispLen) else k
            val target = if (targetPos >= 0) utf8(targetPos, targetLen) else null
            return Word(k, display, freq, flags, target)
        }
    }

    private fun compareHead(b: Int, k: ByteArray, klen: Int): Int {
        var p = blockOff(b) + 1
        val hlen = buf.get(p++).toInt() and 0xFF
        val m = minOf(hlen, klen)
        for (i in 0 until m) {
            val a = buf.get(p + i).toInt() and 0xFF
            val c = k[i].toInt() and 0xFF
            if (a != c) return a - c
        }
        return hlen - klen
    }

    private fun lowerBound(k: ByteArray, klen: Int): Cursor {
        var lo = 0
        var hi = blockCount - 1
        var block = 0
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            if (compareHead(m, k, klen) <= 0) {
                block = m
                lo = m + 1
            } else {
                hi = m - 1
            }
        }
        val cur = Cursor()
        cur.seekBlock(block)
        while (cur.compare(k, klen) < 0) if (!cur.advance()) break
        return cur
    }

    /** キーが完全に一致する単語 (同じキーで表記違いのものを含む) */
    fun exact(key: String): List<Word> {
        val k = key.toByteArray(Charsets.ISO_8859_1)
        if (k.isEmpty()) return emptyList()
        val cur = lowerBound(k, k.size)
        val out = ArrayList<Word>()
        while (cur.valid && cur.compare(k, k.size) == 0) {
            out.add(cur.word())
            if (!cur.advance()) break
        }
        return out
    }

    /** prefix で始まりそれより長いキーの単語のうち頻度の高いもの最大 k 個 (候補に出さない語は除く) */
    fun completions(prefix: String, k: Int, maxScan: Int = 40000): List<Word> {
        val p = prefix.toByteArray(Charsets.ISO_8859_1)
        if (p.isEmpty()) return emptyList()
        val cur = lowerBound(p, p.size)
        // (頻度 * 64 - 余分な長さ) が大きい順に k 個を保つ
        val scores = IntArray(k)
        val words = arrayOfNulls<Word>(k)
        var count = 0
        var scanned = 0
        while (cur.valid && cur.startsWith(p, p.size) && scanned < maxScan) {
            if (cur.len > p.size && cur.flags and HIDDEN == 0) {
                val score = cur.freq * 64 - (cur.len - p.size)
                if (count < k || score > scores[count - 1]) {
                    var i = if (count < k) count++ else k - 1
                    while (i > 0 && scores[i - 1] < score) {
                        scores[i] = scores[i - 1]
                        words[i] = words[i - 1]
                        i--
                    }
                    scores[i] = score
                    words[i] = cur.word()
                }
            }
            scanned++
            if (!cur.advance()) break
        }
        return (0 until count).map { words[it]!! }
    }

    /**
     * typed (キー) から編集コスト maxCost 以内の単語を探す。
     * コストは同じ文字の重複・抜け 1、隣のキーとの打ち間違い 2、入れ替え 3、ほかの置換・挿入・削除 4。
     * 辞書順で隣り合うキーは先頭が共通なので、共通部分の DP 行を使い回し、見込みのない接頭辞はまとめて飛ばす。
     * onMatch(単語, 単語全体のコスト)
     */
    fun corrections(typed: String, maxCost: Int, onMatch: (Word, Int) -> Unit) {
        val m = typed.length
        if (m == 0) return
        val t = typed.toByteArray(Charsets.ISO_8859_1)
        val rows = Array(MAX_DEPTH + 1) { IntArray(m + 1) }
        for (j in 1..m) rows[0][j] = rows[0][j - 1] + (if (j >= 2 && t[j - 1] == t[j - 2]) 1 else 4)
        // 1 文字目は同じ文字・隣のキー・2 文字目 (入れ替え) だけを調べる
        val firsts = sortedSetOf(typed[0])
        NEIGHBORS[typed[0]]?.forEach { firsts.add(it) }
        if (m >= 2) firsts.add(typed[1])
        for (fc in firsts) {
            val first = byteArrayOf(fc.code.toByte())
            val cur = lowerBound(first, 1)
            var validDepth = 0
            var skip = Int.MAX_VALUE
            var started = false
            while (cur.valid && cur.len > 0 && cur.key[0] == first[0]) {
                val lcp = if (started) cur.lcp else 0
                started = true
                if (lcp >= skip) {
                    if (!cur.advance()) break
                    continue
                }
                skip = Int.MAX_VALUE
                if (validDepth > lcp) validDepth = lcp
                val len = cur.len
                if (len > MAX_DEPTH) {
                    validDepth = minOf(validDepth, MAX_DEPTH)
                    if (!cur.advance()) break
                    continue
                }
                var pruned = false
                var d = validDepth + 1
                while (d <= len) {
                    if (fillRow(rows, d, cur.key, t, m) > maxCost) {
                        skip = d
                        pruned = true
                        break
                    }
                    d++
                }
                validDepth = if (pruned) skip - 1 else len
                if (!pruned && rows[len][m] <= maxCost && cur.flags and HIDDEN == 0) onMatch(cur.word(), rows[len][m])
                if (!cur.advance()) break
            }
        }
    }

    /** DP の d 行目 (候補の d 文字目まで) を計算し、その行の最小値を返す */
    private fun fillRow(rows: Array<IntArray>, d: Int, cand: ByteArray, t: ByteArray, m: Int): Int {
        val c = cand[d - 1]
        val row = rows[d]
        val prev = rows[d - 1]
        val del = if (d >= 2 && cand[d - 2] == c) 1 else 4
        row[0] = prev[0] + del
        var min = row[0]
        for (j in 1..m) {
            val tj = t[j - 1]
            var v = prev[j - 1] + substitution(c, tj)
            val a = prev[j] + del
            if (a < v) v = a
            val ins = row[j - 1] + (if (j >= 2 && t[j - 2] == tj) 1 else 4)
            if (ins < v) v = ins
            if (d >= 2 && j >= 2 && c == t[j - 2] && cand[d - 2] == tj) {
                val tr = rows[d - 2][j - 2] + 3
                if (tr < v) v = tr
            }
            row[j] = v
            if (v < min) min = v
        }
        return min
    }

    private fun substitution(a: Byte, b: Byte): Int = when {
        a == b -> 0
        ADJACENT[(a.toInt() and 0x7F) * 128 + (b.toInt() and 0x7F)] -> 2
        else -> 4
    }

    companion object {
        private const val HAS_DISPLAY = 1
        const val HIDDEN = 2
        private const val HAS_TARGET = 4
        const val NOT_A_WORD = 8
        private const val MAX_DEPTH = 32

        /** QWERTY で隣り合うキー */
        val NEIGHBORS: Map<Char, String> = mapOf(
            'q' to "wa", 'w' to "qeas", 'e' to "wrsd", 'r' to "etdf", 't' to "ryfg", 'y' to "tugh",
            'u' to "yihj", 'i' to "uojk", 'o' to "ipkl", 'p' to "ol",
            'a' to "qwsz", 's' to "weadzx", 'd' to "ersfxc", 'f' to "rtdgcv", 'g' to "tyfhvb",
            'h' to "yugjbn", 'j' to "uihknm", 'k' to "iojlm", 'l' to "opk",
            'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn", 'n' to "bhjm", 'm' to "njk",
        )
        private val ADJACENT = BooleanArray(128 * 128).also { a ->
            for ((k, v) in NEIGHBORS) for (c in v) {
                a[k.code * 128 + c.code] = true
                a[c.code * 128 + k.code] = true
            }
        }

        /** 入力した語の検索キー (小文字、アクセントと ' - . を除く)。英数字以外を含めば null */
        fun foldKey(word: String): String? {
            val d = java.text.Normalizer.normalize(word.lowercase(), java.text.Normalizer.Form.NFD)
            val sb = StringBuilder(d.length)
            for (c in d) {
                when {
                    c in 'a'..'z' || c in '0'..'9' -> sb.append(c)
                    c == '\'' || c == '-' || c == '.' || Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> {}
                    else -> return null
                }
            }
            return sb.toString().ifEmpty { null }
        }
    }
}

/** 英語の予測・修正候補と自動修正の判定 */
class EnglishPredictor(private val dict: EnglishDictionary?, private val user: UserData?) {

    /**
     * @param suggestions 候補 (よい順)。入力した語そのものは含まない
     * @param autoCorrect 区切りを打ったときに置き換える語 (無ければ null)
     * @param valid 入力した語が辞書・学習にあるか
     */
    class Result(val suggestions: List<String>, val autoCorrect: String?, val valid: Boolean)

    private class Cand(val word: String, var score: Int, var correction: Boolean)

    fun suggest(typed: String): Result {
        if (typed.isEmpty()) return Result(emptyList(), null, true)
        val key = EnglishDictionary.foldKey(typed) ?: return Result(emptyList(), null, true)
        val m = key.length
        val cands = LinkedHashMap<String, Cand>()
        fun add(word: String, score: Int, correction: Boolean = false) {
            val c = cands[word]
            if (c == null) {
                cands[word] = Cand(word, score, correction)
            } else if (score > c.score) {
                c.score = score
                c.correction = correction
            }
        }
        fun learnedBonus(word: String) = minOf(user?.englishCount(word) ?: 0, 5) * 12

        val typedLearned = (user?.englishCount(typed) ?: 0) >= 2
        var valid = typedLearned
        var whitelist: String? = null
        var variant: String? = null
        var variantScore = Int.MIN_VALUE
        val d = dict
        if (d != null) {
            for (w in d.exact(key)) {
                if (w.target != null && whitelist == null) whitelist = w.target
                if (w.notAWord) continue
                if (w.word.equals(typed, ignoreCase = true)) {
                    valid = true
                    // 大文字小文字だけ違う (london → London)
                    if (w.word != typed && !w.hidden) add(w.word, w.freq + 20 + learnedBonus(w.word))
                } else if (!w.hidden) {
                    // 同じキーで表記の違う語 (dont → don't, i → I, cafe → café)
                    val s = w.freq + 40 + learnedBonus(w.word)
                    add(w.word, s)
                    if (s > variantScore) {
                        variantScore = s
                        variant = w.word
                    }
                }
            }
            for (w in d.completions(key, 8)) add(w.word, w.freq - 8 - 2 * (w.key.length - m) + learnedBonus(w.word))
            if (m >= 2) {
                d.corrections(key, maxCost(m)) { w, cost ->
                    if (cost > 0 && !w.notAWord) add(w.word, w.freq - 15 * cost + learnedBonus(w.word), correction = true)
                }
            }
        }
        // 学習した語・ユーザー辞書 (英字の読み)
        user?.englishPrefix(typed, 5)?.forEach {
            if (!it.word.equals(typed, ignoreCase = true)) add(it.word, 140 + 12 * minOf(it.count, 5))
        }
        val shortcut = user?.userWordsFor(typed.lowercase())?.firstOrNull()
        user?.userWordsFor(typed.lowercase())?.forEach { add(it, 260) }
        user?.userWordsPrefix(typed.lowercase(), 3)?.forEach { add(it.word, 200) }

        val sorted = cands.values.sortedByDescending { it.score }

        // 自動修正: 決まった置換 (cant → can't) は学習していない限り、それ以外は辞書に無い語のときだけ
        // 数字や途中の大文字を含む語 (iPhone など) は直さない
        val plain = typed.none { it.isDigit() } && typed.drop(1).let { r -> r.none { it.isUpperCase() } || r.all { !it.isLetter() || it.isUpperCase() } }
        val auto: String? = when {
            shortcut != null && !typedLearned -> shortcut
            whitelist != null && !typedLearned -> whitelist
            valid || !plain -> null
            else -> variant ?: sorted.firstOrNull { it.correction && it.score >= AUTO_MIN_SCORE }?.word
        }?.let { matchCase(it, typed) }
        val list = LinkedHashSet<String>()
        auto?.let { list.add(it) }
        for (c in sorted) list.add(matchCase(c.word, typed))
        list.remove(typed)
        return Result(list.take(MAX_SUGGESTIONS), auto?.takeIf { it != typed }, valid)
    }

    /** prev の次によく入力した語 */
    fun next(prev: String, limit: Int = 3): List<String> =
        user?.followsFor(LANG, prev.lowercase(), limit)?.map { it.text } ?: emptyList()

    private fun maxCost(len: Int) = when {
        len <= 2 -> 2
        len <= 4 -> 4
        len <= 7 -> 6
        else -> 8
    }

    companion object {
        const val LANG = "en"
        private const val MAX_SUGGESTIONS = 12
        private const val AUTO_MIN_SCORE = 40

        /** 入力した語の大文字小文字に合わせる (先頭だけ大文字 / すべて大文字) */
        fun matchCase(word: String, typed: String): String {
            if (typed.isEmpty() || word.isEmpty()) return word
            val letters = typed.filter { it.isLetter() }
            return when {
                letters.length >= 2 && letters.all { it.isUpperCase() } -> word.uppercase()
                typed[0].isUpperCase() && word[0].isLowerCase() -> word.replaceFirstChar { it.uppercase() }
                else -> word
            }
        }
    }
}
