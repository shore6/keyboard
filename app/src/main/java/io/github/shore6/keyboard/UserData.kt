package io.github.shore6.keyboard

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 学習データとユーザー辞書 (Android 非依存)。
 *
 *  - 変換の学習: 確定した (読み, 表記)。よく使う・最近使った候補を上に出し、予測にも使う
 *  - つながり: 直前に確定した語 → 次に確定した語 (日本語・英語)
 *  - 英単語の学習: 辞書に無くても入力した語を候補に出し、自動修正しない
 *  - ユーザー辞書: 設定画面で登録した (読み, 単語)
 *
 * dir が null ならファイルに保存しない (テスト用)。メソッドはどのスレッドから呼んでもよい。
 */
class UserData(private val dir: File?) {

    class Learned(val reading: String, val text: String, val lid: Int, val rid: Int, var count: Int, var time: Long)
    class Follow(val text: String, val reading: String, var count: Int, var time: Long)
    class EnWord(val word: String, var count: Int, var time: Long)
    data class UserWord(val reading: String, val word: String)

    private val learned = HashMap<String, MutableList<Learned>>()
    private var learnedSize = 0
    private val follows = HashMap<String, MutableList<Follow>>()
    private var followSize = 0
    private val enWords = HashMap<String, EnWord>()
    private val userWords = ArrayList<UserWord>()
    private val userIndex = HashMap<String, MutableList<String>>()

    /** 学習・ユーザー辞書にある読みの最大の長さ (変換のラティスで探す長さ) */
    @Volatile
    var maxReadingLength = 0
        private set

    private var clock = 0L
    private val executor by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "UserData").apply { isDaemon = true } }
    }
    private var pendingSave: ScheduledFuture<*>? = null

    init {
        load()
    }

    /** 新しいものほど大きい時刻 (同じミリ秒でも順序がつくように) */
    private fun now(): Long {
        clock = maxOf(clock + 1, System.currentTimeMillis())
        return clock
    }

    // ---------------------------------------------------------------- 変換の学習

    @Synchronized
    fun learn(reading: String, text: String, lid: Int = -1, rid: Int = -1) {
        if (reading.isEmpty() || text.isEmpty() || reading.length > MAX_TEXT || text.length > MAX_TEXT) return
        val list = learned.getOrPut(reading) { ArrayList(2) }
        val e = list.firstOrNull { it.text == text }
        if (e != null) {
            e.count++
            e.time = now()
            list.remove(e)
            list.add(0, e)
        } else {
            list.add(0, Learned(reading, text, lid, rid, 1, now()))
            learnedSize++
            maxReadingLength = maxOf(maxReadingLength, reading.length)
            if (learnedSize > MAX_LEARNED) evictLearned()
        }
        scheduleSave()
    }

    /** 読みに対して学習した表記 (新しい順) */
    @Synchronized
    fun learnedFor(reading: String): List<Learned> = learned[reading]?.toList() ?: emptyList()

    /** reading で始まり、それより長い読みの学習 (新しい順) */
    @Synchronized
    fun learnedPrefix(prefix: String, limit: Int): List<Learned> {
        if (prefix.isEmpty()) return emptyList()
        val out = ArrayList<Learned>()
        for ((r, list) in learned) {
            if (r.length > prefix.length && r.startsWith(prefix)) out.addAll(list)
        }
        out.sortByDescending { it.time }
        return if (out.size > limit) out.subList(0, limit).toList() else out
    }

    private fun evictLearned() {
        val all = learned.values.flatten().sortedBy { it.time }
        val drop = all.take(all.size - MAX_LEARNED * 9 / 10).toHashSet()
        val it = learned.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.value.removeAll { x -> x in drop }
            if (e.value.isEmpty()) it.remove()
        }
        learnedSize = learned.values.sumOf { it.size }
        recomputeMaxLength()
    }

    // ---------------------------------------------------------------- つながり (次の語の予測)

    @Synchronized
    fun follow(lang: String, prev: String, text: String, reading: String = text) {
        if (prev.isEmpty() || text.isEmpty() || prev.length > MAX_TEXT || text.length > MAX_TEXT) return
        val list = follows.getOrPut("$lang\u0001$prev") { ArrayList(2) }
        val e = list.firstOrNull { it.text == text }
        if (e != null) {
            e.count++
            e.time = now()
        } else {
            list.add(Follow(text, reading, 1, now()))
            followSize++
            if (followSize > MAX_FOLLOW) evictFollows()
        }
        scheduleSave()
    }

    /** prev の次に入力したことのある語 (回数と新しさの順) */
    @Synchronized
    fun followsFor(lang: String, prev: String, limit: Int): List<Follow> {
        val list = follows["$lang\u0001$prev"] ?: return emptyList()
        return list.sortedWith(compareByDescending<Follow> { minOf(it.count, 5) }.thenByDescending { it.time }).take(limit)
    }

    private fun evictFollows() {
        val all = follows.values.flatten().sortedBy { it.time }
        val drop = all.take(all.size - MAX_FOLLOW * 9 / 10).toHashSet()
        val it = follows.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.value.removeAll { x -> x in drop }
            if (e.value.isEmpty()) it.remove()
        }
        followSize = follows.values.sumOf { it.size }
    }

    // ---------------------------------------------------------------- 英単語

    @Synchronized
    fun learnEnglish(word: String) {
        if (word.isEmpty() || word.length > 48) return
        val key = word.lowercase()
        val e = enWords[key]
        if (e != null) {
            e.count++
            e.time = now()
        } else {
            enWords[key] = EnWord(word, 1, now())
            if (enWords.size > MAX_EN) {
                val drop = enWords.values.sortedBy { it.time }.take(enWords.size - MAX_EN * 9 / 10)
                for (d in drop) enWords.remove(d.word.lowercase())
            }
        }
        scheduleSave()
    }

    /** 学習した英単語の回数 (大文字小文字は区別しない) */
    @Synchronized
    fun englishCount(word: String): Int = enWords[word.lowercase()]?.count ?: 0

    /** 小文字で prefix から始まる学習済みの英単語 */
    @Synchronized
    fun englishPrefix(prefix: String, limit: Int): List<EnWord> {
        val p = prefix.lowercase()
        return enWords.entries.filter { it.key.startsWith(p) }.map { it.value }
            .sortedWith(compareByDescending<EnWord> { minOf(it.count, 5) }.thenByDescending { it.time }).take(limit)
    }

    @Synchronized
    fun forgetEnglish(word: String) {
        if (enWords.remove(word.lowercase()) != null) scheduleSave()
    }

    // ---------------------------------------------------------------- ユーザー辞書

    @Synchronized
    fun userWordsFor(reading: String): List<String> = userIndex[reading]?.toList() ?: emptyList()

    /** reading で始まり、それより長い読みのユーザー辞書の単語 */
    @Synchronized
    fun userWordsPrefix(prefix: String, limit: Int): List<UserWord> =
        userWords.filter { it.reading.length > prefix.length && it.reading.startsWith(prefix) }.take(limit)

    @Synchronized
    fun userDictionary(): List<UserWord> = userWords.toList()

    /** 登録 (読みはひらがなに揃える)。同じものがあれば何もしない */
    @Synchronized
    fun addUserWord(reading: String, word: String): Boolean {
        val r = normalizeReading(reading)
        val w = word.trim()
        if (r.isEmpty() || w.isEmpty() || r.length > MAX_TEXT || w.length > MAX_TEXT) return false
        val uw = UserWord(r, w)
        if (uw in userWords) return false
        userWords.add(uw)
        rebuildUserIndex()
        scheduleSave()
        return true
    }

    @Synchronized
    fun removeUserWord(word: UserWord) {
        if (userWords.remove(word)) {
            rebuildUserIndex()
            scheduleSave()
        }
    }

    private fun rebuildUserIndex() {
        userIndex.clear()
        for (u in userWords) userIndex.getOrPut(u.reading) { ArrayList(1) }.add(u.word)
        recomputeMaxLength()
    }

    private fun recomputeMaxLength() {
        maxReadingLength = maxOf(learned.keys.maxOfOrNull { it.length } ?: 0, userIndex.keys.maxOfOrNull { it.length } ?: 0)
    }

    // ---------------------------------------------------------------- 全体

    /** 学習データを消す (ユーザー辞書は残す) */
    @Synchronized
    fun clearLearning() {
        learned.clear()
        learnedSize = 0
        follows.clear()
        followSize = 0
        enWords.clear()
        recomputeMaxLength()
        scheduleSave()
    }

    @Synchronized
    fun learnedCount(): Int = learnedSize + followSize + enWords.size

    private fun load() {
        val d = dir ?: return
        try {
            d.resolve(LEARNING_FILE).takeIf { it.exists() }?.forEachLine(Charsets.UTF_8) { line ->
                val p = line.split('\t')
                when (p[0]) {
                    "L" -> if (p.size >= 7) {
                        val e = Learned(p[1], p[2], p[3].toInt(), p[4].toInt(), p[5].toInt(), p[6].toLong())
                        learned.getOrPut(e.reading) { ArrayList(2) }.add(e)
                        learnedSize++
                        clock = maxOf(clock, e.time)
                    }
                    "F" -> if (p.size >= 7) {
                        follows.getOrPut("${p[1]}\u0001${p[2]}") { ArrayList(2) }.add(Follow(p[3], p[4], p[5].toInt(), p[6].toLong()))
                        followSize++
                    }
                    "E" -> if (p.size >= 4) enWords[p[1].lowercase()] = EnWord(p[1], p[2].toInt(), p[3].toLong())
                }
            }
            for (list in learned.values) list.sortByDescending { it.time }
            d.resolve(USER_DICT_FILE).takeIf { it.exists() }?.forEachLine(Charsets.UTF_8) { line ->
                val p = line.split('\t')
                if (p.size >= 2 && p[0].isNotEmpty() && p[1].isNotEmpty()) userWords.add(UserWord(p[0], p[1]))
            }
        } catch (e: Exception) {
            // 壊れていたら読めたところまで使う
        }
        rebuildUserIndex()
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    @Synchronized
    private fun snapshot(): Pair<String, String> {
        val sb = StringBuilder()
        for (list in learned.values) for (e in list) {
            sb.append("L\t").append(clean(e.reading)).append('\t').append(clean(e.text)).append('\t')
                .append(e.lid).append('\t').append(e.rid).append('\t').append(e.count).append('\t').append(e.time).append('\n')
        }
        for ((key, list) in follows) {
            val lang = key.substringBefore('\u0001')
            val prev = key.substringAfter('\u0001')
            for (f in list) {
                sb.append("F\t").append(lang).append('\t').append(clean(prev)).append('\t').append(clean(f.text)).append('\t')
                    .append(clean(f.reading)).append('\t').append(f.count).append('\t').append(f.time).append('\n')
            }
        }
        for (e in enWords.values) sb.append("E\t").append(clean(e.word)).append('\t').append(e.count).append('\t').append(e.time).append('\n')
        val ud = StringBuilder()
        for (u in userWords) ud.append(clean(u.reading)).append('\t').append(clean(u.word)).append('\n')
        return sb.toString() to ud.toString()
    }

    @Synchronized
    private fun scheduleSave() {
        if (dir == null) return
        pendingSave?.cancel(false)
        pendingSave = executor.schedule({ saveNow() }, SAVE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    /** 保存を待たずに書き出す (キーボードを閉じたときなど) */
    fun flush() {
        if (dir == null) return
        synchronized(this) {
            pendingSave?.cancel(false) ?: return
            pendingSave = null
        }
        executor.execute { saveNow() }
    }

    private fun saveNow() {
        val d = dir ?: return
        val (learning, userDict) = snapshot()
        try {
            d.mkdirs()
            write(d.resolve(LEARNING_FILE), learning)
            write(d.resolve(USER_DICT_FILE), userDict)
        } catch (e: Exception) {
            // 保存できなくても入力は続けられる
        }
    }

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    companion object {
        const val LEARNING_FILE = "learning.tsv"
        const val USER_DICT_FILE = "user_dict.tsv"
        private const val MAX_LEARNED = 3000
        private const val MAX_FOLLOW = 3000
        private const val MAX_EN = 2000
        private const val MAX_TEXT = 64
        private const val SAVE_DELAY_MS = 3000L

        /** ユーザー辞書の読み: 前後の空白を除き、カタカナはひらがな、英字は小文字に */
        fun normalizeReading(s: String): String = Kana.toHiragana(s.trim()).lowercase()
    }
}
