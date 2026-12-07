package io.github.shore6.keyboard

/** 候補を構成する単語 (学習に使う)。lid/rid が -1 なら品詞なし */
data class Part(val reading: String, val text: String, val lid: Int = -1, val rid: Int = -1)

/**
 * 変換候補。length は入力 (読み) の先頭から何文字ぶんを置き換えるか。
 * parts は候補を構成する単語 (記号・ひらがな候補などは空)。
 */
data class Candidate(val text: String, val length: Int, val parts: List<Part> = emptyList())

/**
 * Mozc の辞書と連接コストを使った簡易かな漢字変換。
 * ラティスを作り、後ろ向きの Viterbi で「各位置から文末までの最小コスト」を求める。
 * 先頭から始まる単語ごとに「その単語 + 残りの最良変換」が得られるので、
 * 文全体の候補 (こんにちは世界 / 今日は世界) と先頭の文節の候補 (こんにちは / 今日は) を同じ計算から作る。
 *
 * 学習 (UserData) があれば、学習した (読み, 表記) のコストを下げ、ユーザー辞書の単語と
 * 学習した文をラティスに加える。extra は読み → 記号・絵文字・顔文字。
 */
class Converter(
    private val dict: Dictionary,
    private val extra: Map<String, List<String>> = emptyMap(),
    private val user: UserData? = null,
) {
    /** 記号・絵文字を表示できるか (端末のフォントで調べる。テストでは常に true) */
    var canShow: (String) -> Boolean = { true }

    private class Node(
        val start: Int,
        val end: Int,
        val lid: Int,
        val rid: Int,
        val cost: Int,
        val text: String,
        val reading: String,
    ) {
        /** この単語の後ろから文末までの最小コスト (この単語の右 ID からの連接を含む) */
        var back = INF
        var next: Node? = null
        /** 文頭からこの単語を通る最良の総コスト (先頭の単語のみ) */
        var total = INF
    }

    private class Scored(val text: String, val length: Int, val score: Int, val parts: List<Part>)

    private inner class Lattice(val input: String) {
        val n = input.length
        val byStart = Array(n + 1) { ArrayList<Node>() }
        /** 先頭から始まる単語 (候補一覧用に多めに取る)。総コスト順 */
        val heads = ArrayList<Node>()

        init {
            build()
            for (pos in n - 1 downTo 0) for (node in byStart[pos]) computeBack(node)
            for (h in heads) {
                if (h.back == INF && h.next == null) computeBack(h)
                h.total = if (h.back >= INF) INF else dict.connection(0, h.lid) + h.cost + h.back
            }
            heads.sortBy { it.total }
        }

        private fun add(node: Node, inLattice: Boolean) {
            if (inLattice) byStart[node.start].add(node)
            if (node.start == 0) heads.add(node)
        }

        private fun build() {
            val u = user
            for (i in 0 until n) {
                val seen = HashSet<String>()
                dict.commonPrefixSearch(input, i, MAX_READING) { len, entries ->
                    val reading = input.substring(i, i + len)
                    val learned = u?.learnedFor(reading).orEmpty()
                    val limit = if (i == 0) HEAD_LIMIT else LATTICE_LIMIT
                    var count = 0
                    dict.forEachEntry(entries, reading, limit) { lid, rid, cost, word ->
                        add(Node(i, i + len, lid, rid, cost - bonus(learned, word), word, reading), count < LATTICE_LIMIT)
                        seen.add("${i + len}\u0000$word")
                        count++
                    }
                }
                // ユーザー辞書の単語と、辞書に無い学習済みの表記 (文全体など)
                if (u != null) {
                    for (len in 1..minOf(n - i, u.maxReadingLength)) {
                        val reading = input.substring(i, i + len)
                        for (w in u.userWordsFor(reading)) {
                            if (seen.add("${i + len}\u0000$w")) {
                                add(Node(i, i + len, dict.unknownId, dict.unknownId, USER_WORD_COST, w, reading), true)
                            }
                        }
                        val learned = u.learnedFor(reading)
                        for (e in learned) {
                            if (!seen.add("${i + len}\u0000${e.text}")) continue
                            val lid = if (e.lid in 0 until dict.idCount) e.lid else dict.unknownId
                            val rid = if (e.rid in 0 until dict.idCount) e.rid else dict.unknownId
                            add(Node(i, i + len, lid, rid, LEARNED_COST - bonus(learned, e.text), e.text, reading), true)
                        }
                    }
                }
                // 未知語: ひらがなは 1 文字、それ以外は同じ文字種の連続をひとまとまりに
                val c = input[i]
                if (Kana.isHiragana(c)) {
                    add(Node(i, i + 1, dict.unknownId, dict.unknownId, UNK_HIRAGANA_COST, c.toString(), c.toString()), true)
                } else if (i == 0 || charClass(input[i - 1]) != charClass(c) || charClass(c) == 0) {
                    var j = i + 1
                    if (charClass(c) != 0) while (j < n && charClass(input[j]) == charClass(c)) j++
                    val s = input.substring(i, j)
                    add(Node(i, j, dict.unknownId, dict.unknownId, UNK_OTHER_COST, s, s), true)
                }
            }
        }

        private fun computeBack(node: Node) {
            if (node.end == n) {
                node.back = dict.connection(node.rid, 0)
                node.next = null
                return
            }
            var best = INF
            var bn: Node? = null
            for (q in byStart[node.end]) {
                if (q.back >= INF) continue
                val t = dict.connection(node.rid, q.lid) + q.cost + q.back
                if (t < best) {
                    best = t
                    bn = q
                }
            }
            node.back = best
            node.next = bn
        }

        /** 先頭の単語 h から始まる最良の変換 (文全体) */
        fun path(h: Node): List<Node> {
            val list = ArrayList<Node>()
            var cur: Node? = h
            while (cur != null) {
                list.add(cur)
                cur = cur.next
            }
            return list
        }

        /** 先頭の単語 h と、その後ろに付く助詞・助動詞など (= 先頭の文節) */
        fun bunsetsu(h: Node): List<Node> {
            val list = arrayListOf(h)
            var cur = h
            while (true) {
                val nx = cur.next ?: break
                val attach = dict.posFlags(nx.lid) and Dictionary.POS_ATTACH != 0 ||
                    dict.posFlags(cur.rid) and Dictionary.POS_PREFIX != 0
                if (!attach) break
                list.add(nx)
                cur = nx
            }
            return list
        }
    }

    /** 学習した表記ならコストを下げる (回数が多いほど、最後に選んだものほど大きく) */
    private fun bonus(learned: List<UserData.Learned>, word: String): Int {
        if (learned.isEmpty()) return 0
        val idx = learned.indexOfFirst { it.text == word }
        if (idx < 0) return 0
        return LEARN_BONUS + LEARN_STEP * minOf(learned[idx].count - 1, 5) + (if (idx == 0) LEARN_RECENT else 0)
    }

    private fun text(nodes: List<Node>) = nodes.joinToString("") { it.text }
    private fun parts(nodes: List<Node>) = nodes.map { Part(it.reading, it.text, it.lid, it.rid) }

    private inner class Builder {
        val list = ArrayList<Candidate>()
        private val seen = HashSet<String>()
        val size get() = list.size

        fun push(text: String, length: Int, parts: List<Part> = emptyList()): Boolean {
            if (text.isEmpty() || !seen.add("$length\u0000$text")) return false
            list.add(Candidate(text, length, parts))
            return true
        }

        fun pushExtras(reading: String, length: Int, limit: Int) {
            val l = extra[reading] ?: return
            var c = 0
            for (s in l) {
                if (c >= limit) break
                if (canShow(s) && push(s, length)) c++
            }
        }

        /** ひらがな・カタカナ・半角カナ・全角/半角英数 */
        fun pushKana(reading: String, length: Int) {
            push(reading, length)
            push(Kana.toKatakana(reading), length)
            push(Kana.toHalfKatakana(reading), length)
            if (reading.any { it in '!'..'~' }) push(Kana.toFullWidth(reading), length)
            if (reading.any { it in '！'..'～' || it == '　' }) push(Kana.toHalfWidth(reading), length)
        }
    }

    /** 入力全体の候補一覧 (先頭は文全体の最良変換) */
    fun convert(input: String): List<Candidate> {
        if (input.isEmpty()) return emptyList()
        val n = input.length
        val lat = Lattice(input)
        val out = Builder()
        val heads = lat.heads.filter { it.total < INF }

        // 1. 学習した表記 (読み全体が一致) と最良の変換
        user?.learnedFor(input)?.forEach { out.push(it.text, n, listOf(Part(input, it.text, it.lid, it.rid))) }
        heads.firstOrNull()?.let { lat.path(it).let { p -> out.push(text(p), n, parts(p)) } }
        // 2. 学習からの予測 (入力より長い読み)
        user?.learnedPrefix(input, HISTORY_PREDICT)?.forEach { out.push(it.text, n, listOf(Part(it.reading, it.text, it.lid, it.rid))) }
        // 3. 先頭の単語を替えた文全体の候補
        val bestTotal = heads.firstOrNull()?.total ?: INF
        var alt = 0
        for (h in heads) {
            if (alt >= FULL_ALTERNATIVES || h.total > bestTotal + FULL_MARGIN) break
            val p = lat.path(h)
            if (out.push(text(p), n, parts(p))) alt++
        }
        // 4. 読み全体に対する記号・絵文字・顔文字
        out.pushExtras(input, n, 12)

        // 5. 先頭の文節・単語の候補と予測をコスト順に
        val scored = ArrayList<Scored>()
        for (h in heads) {
            if (h.end >= n) continue
            val b = lat.bunsetsu(h)
            val end = b.last().end
            if (end < n) scored.add(Scored(text(b), end, h.total, parts(b)))
            if (b.size > 1) scored.add(Scored(h.text, h.end, h.total + WORD_ONLY_PENALTY, parts(listOf(h))))
        }
        scored.addAll(predict(input))
        user?.userWordsPrefix(input, 5)?.forEach { scored.add(Scored(it.word, n, bestTotal, listOf(Part(it.reading, it.word)))) }
        scored.sortBy { it.score }
        var pushed = 0
        for (s in scored) {
            if (out.size >= MAX_CANDIDATES) break
            if (out.push(s.text, s.length, s.parts)) pushed++
            // 先頭の文節の候補を少し出したら、読みの一部に対する記号・顔文字を挟む
            if (pushed == PARTIAL_BEFORE_EXTRA) for (len in n - 1 downTo 2) out.pushExtras(input.substring(0, len), len, 3)
        }
        if (pushed < PARTIAL_BEFORE_EXTRA) for (len in n - 1 downTo 2) out.pushExtras(input.substring(0, len), len, 3)

        // 6. ひらがな・カタカナなど
        out.pushKana(input, n)
        return out.list
    }

    /** 先頭 length 文字だけを 1 つの区切りとして変換した候補 (文節の区切り直し用。すべて長さ length) */
    fun convertSegment(input: String, length: Int): List<Candidate> {
        val len = length.coerceIn(1, input.length)
        val sub = input.substring(0, len)
        val lat = Lattice(sub)
        val out = Builder()
        user?.learnedFor(sub)?.forEach { out.push(it.text, len, listOf(Part(sub, it.text, it.lid, it.rid))) }
        for (h in lat.heads) {
            if (h.total >= INF || out.size >= MAX_CANDIDATES) break
            val p = lat.path(h)
            out.push(text(p), len, parts(p))
        }
        out.pushExtras(sub, len, 12)
        out.pushKana(sub, len)
        return out.list
    }

    /** 最良の変換での先頭の文節の長さ (読みの文字数) */
    fun firstSegmentLength(input: String): Int {
        if (input.isEmpty()) return 0
        val lat = Lattice(input)
        val best = lat.heads.firstOrNull { it.total < INF } ?: return input.length
        return lat.bunsetsu(best).last().end
    }

    /** 入力で始まる、より長い読みの単語 (入力全体を置き換える) */
    private fun predict(input: String): List<Scored> {
        if (input.length < 2) return emptyList()
        val out = ArrayList<Scored>()
        dict.predictiveSearch(input, PREDICT_SCAN) { reading, entries ->
            dict.forEachEntry(entries, reading, 2) { lid, rid, cost, word ->
                val score = dict.connection(0, lid) + cost + dict.connection(rid, 0) +
                    PREDICT_PENALTY + (reading.length - input.length) * 300
                out.add(Scored(word, input.length, score, listOf(Part(reading, word, lid, rid))))
            }
        }
        out.sortBy { it.score }
        return if (out.size > PREDICT_MAX) out.subList(0, PREDICT_MAX) else out
    }

    private fun charClass(c: Char): Int = when {
        c in 'ァ'..'ヺ' || c == 'ー' -> 1
        c in '0'..'9' || c in '０'..'９' -> 2
        c in 'a'..'z' || c in 'A'..'Z' || c in 'ａ'..'ｚ' || c in 'Ａ'..'Ｚ' -> 3
        else -> 0
    }

    companion object {
        private const val INF = Int.MAX_VALUE / 4
        private const val MAX_READING = 24
        private const val LATTICE_LIMIT = 24
        private const val HEAD_LIMIT = 120
        private const val MAX_CANDIDATES = 80
        private const val UNK_HIRAGANA_COST = 14000
        private const val UNK_OTHER_COST = 4000
        private const val PREDICT_SCAN = 3000
        private const val PREDICT_MAX = 20
        private const val PREDICT_PENALTY = 2500
        private const val FULL_ALTERNATIVES = 3
        private const val FULL_MARGIN = 3500
        private const val WORD_ONLY_PENALTY = 1500
        private const val PARTIAL_BEFORE_EXTRA = 3
        private const val HISTORY_PREDICT = 3
        private const val USER_WORD_COST = 2000
        private const val LEARNED_COST = 3000
        private const val LEARN_BONUS = 2500
        private const val LEARN_STEP = 300
        private const val LEARN_RECENT = 1000
    }
}
