import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.URI
import java.text.Normalizer
import java.util.zip.GZIPInputStream

/**
 * キーボードが使うデータをダウンロードし、アプリから直接読める形式に変換する。
 *
 * 入力
 *  - Mozc (固定コミット): かな漢字変換辞書 (dictionary_oss)、品詞連接コスト、品詞定義、
 *    絵文字・顔文字・記号の読み
 *  - AOSP LatinIME (LineageOS のミラー): 英単語と頻度
 *  - Unicode emoji-test.txt: 絵文字パレットの分類と並び順
 *
 * 出力 (assets)
 *  - dict.bin    : 読み → 単語 (下記)
 *  - conn.bin    : 品詞連接コスト (行ごとの既定値 + ビットマップの疎行列) と品詞フラグ
 *  - en.bin      : 英単語 (前方圧縮)
 *  - extra.tsv   : 読み → 記号・絵文字・顔文字の候補
 *  - emoji.tsv / kaomoji.tsv / symbols.tsv : パレットの分類ごとの一覧
 *  - licenses.txt: 使用データのライセンス表記
 *
 * dict.bin (ビッグエンディアン)
 *   int magic 'MZD2', nReadings, nBlocks, blockSize, nPairs, poolChars, nChars, recordBytes
 *   char charTable[nChars]        読みの文字 (文字コード順)。読みは 1 文字 1 バイトのこの番号で持つ
 *   int  blockOff[nBlocks + 1]    records 内のバイト位置
 *   short pairs[nPairs][2]        (左ID, 右ID)
 *   char pool[poolChars]          単語の語幹 (UTF-16)
 *   byte records[recordBytes]
 * レコード (読みの辞書順、blockSize 個ごとに先頭は省略なし)
 *   u8 shared (直前の読みと共通の先頭文字数), u8 suffixLen, u8 suffix[suffixLen], u8 count, entry[count]
 * エントリ (コスト順)
 *   u16 type(2bit) | pair(14bit), u16 cost
 *   type 0 のみ続けて u32 = shared(4bit) | stemLen(6bit) | stemOff(22bit)
 *     単語 = pool[stemOff, stemOff + stemLen) + 読みの末尾 shared 文字
 *   type 1: 単語 = 読み (ひらがな) / type 2: 単語 = 読みのカタカナ
 *
 * conn.bin
 *   int magic 'MZC2', n, words64, nValues, unknownId, symbolId
 *   byte  posFlags[n]             1: 前の文節に付く (助詞・助動詞・接尾など) / 2: 接頭詞
 *   short defaults[n]             行 (前の単語の右ID) ごとの最頻値
 *   int   rowBase[n]
 *   long  bits[n][words64]        既定値でない列のビット
 *   short rank[n][words64]        その 64 ビット語より前の立っているビット数 (行内)
 *   short values[nValues]
 *
 * en.bin
 *   int magic 'ENW1', nWords, nBlocks, blockSize, recordBytes
 *   int blockOff[nBlocks + 1]
 *   レコード (キーの辞書順): u8 shared, u8 suffixLen, key 文字, u8 freq, u8 flags,
 *     [flags & 1] u8 len + 表記 (UTF-8)   キーと表記が異なるとき
 *     [flags & 4] u8 len + 置換先 (UTF-8) 自動修正で必ず置き換える語 (dont → don't など)
 *   flags & 2: 候補に出さない (誤綴り・不適切語) / flags & 8: 単語ではない (誤綴り)
 *   キーは小文字化してアクセント・記号を除いたもの (don't → dont, café → cafe)
 */
abstract class BuildDictionaryTask : DefaultTask() {
    @get:Input
    abstract val mozcCommit: Property<String>

    @get:Input
    abstract val latinImeRef: Property<String>

    @get:Input
    abstract val emojiVersion: Property<String>

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private class Entry(val lid: Int, val rid: Int, val cost: Int, val word: String)

    /** ダウンロード元 1 つぶん。取得したファイルは cacheDir に保存して使い回す */
    private inner class Source(private val base: String, private val dir: File) {
        fun file(path: String): File {
            dir.mkdirs()
            val name = if (path.startsWith(DICT_DIR)) path.substringAfterLast('/') else path.replace('/', '_')
            val f = dir.resolve(name)
            if (f.exists() && f.length() > 0L) return f
            val tmp = File(dir, "$name.part")
            var last: Exception? = null
            for (attempt in 1..3) {
                try {
                    logger.lifecycle("Downloading $path")
                    URI(base + path).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    tmp.renameTo(f)
                    return f
                } catch (e: Exception) {
                    last = e
                    Thread.sleep(2000L * attempt)
                }
            }
            throw IllegalStateException("$base$path を取得できませんでした", last)
        }
    }

    @TaskAction
    fun run() {
        val cache = cacheDir.get().asFile
        val commit = mozcCommit.get()
        val mozc = Source("https://raw.githubusercontent.com/google/mozc/$commit/", cache.resolve(commit))
        val latin = Source(
            "https://raw.githubusercontent.com/LineageOS/android_packages_inputmethods_LatinIME/${latinImeRef.get()}/",
            cache.resolve("latinime-${latinImeRef.get()}"),
        )
        val unicode = Source("https://raw.githubusercontent.com/unicode-org/unicodetools/main/", cache.resolve("unicode-${emojiVersion.get()}"))
        val out = outputDir.get().asFile.apply { mkdirs() }
        out.listFiles()?.forEach { it.delete() }

        val pos = readPos(mozc.file("$DICT_DIR/id.def"))
        buildJapanese(mozc, out)
        buildConnection(mozc.file("$DICT_DIR/connection_single_column.txt"), pos, out)
        buildEnglish(latin.file("dictionaries/en_US_wordlist.combined.gz"), out)
        buildPalettes(mozc, unicode.file("unicodetools/data/emoji/${emojiVersion.get()}/emoji-test.txt"), out)
        buildExtra(mozc, out)

        out.resolve("licenses.txt").writeText(
            buildString {
                append("■ かな漢字変換辞書 (Mozc dictionary_oss)\n\n")
                append(mozc.file("$DICT_DIR/README.txt").readText())
                append("\n\n■ Mozc (絵文字・顔文字・記号の読み、品詞連接コスト)\n\n")
                append(mozc.file("LICENSE").readText())
                append("\n\n■ 英単語リスト (AOSP LatinIME)\n\n")
                append(latin.file("NOTICE").readText())
                append("\n\n■ 絵文字の分類 (Unicode emoji-test.txt)\n\n")
                append(unicode.file("LICENSE").readText())
            }
        )
    }

    // ---------------------------------------------------------------- 品詞

    private class Pos(val flags: ByteArray, val unknownId: Int, val symbolId: Int)

    private fun readPos(idDef: File): Pos {
        val names = HashMap<Int, String>()
        idDef.forEachLine(Charsets.UTF_8) { line ->
            val sp = line.indexOf(' ')
            if (sp > 0) names[line.substring(0, sp).toInt()] = line.substring(sp + 1)
        }
        val n = names.keys.max() + 1
        val flags = ByteArray(n)
        val attach = listOf(
            "助詞,", "助動詞,", "動詞,非自立", "動詞,接尾", "形容詞,非自立", "形容詞,接尾",
            "名詞,非自立", "名詞,接尾", "記号,句点", "記号,読点", "記号,括弧閉",
        )
        for ((id, name) in names) {
            if (attach.any { name.startsWith(it) }) flags[id] = 1
            else if (name.startsWith("接頭詞")) flags[id] = 2
        }
        fun idOf(prefix: String) = names.entries.filter { it.value.startsWith(prefix) }.minOf { it.key }
        return Pos(flags, idOf("名詞,一般,*,*,*,*,*"), idOf("記号,一般,*,*,*,*,*"))
    }

    // ---------------------------------------------------------------- かな漢字辞書

    private fun buildJapanese(mozc: Source, out: File) {
        val map = HashMap<String, MutableList<Entry>>(1 shl 20)
        for (i in 0..9) {
            mozc.file("$DICT_DIR/dictionary0$i.txt").forEachLine(Charsets.UTF_8) { line ->
                val p = line.split('\t')
                if (p.size >= 5 && p[0].isNotEmpty() && p[4].isNotEmpty()) {
                    map.getOrPut(p[0]) { ArrayList(2) }
                        .add(Entry(p[1].toInt(), p[2].toInt(), p[3].toInt().coerceIn(0, Short.MAX_VALUE.toInt()), p[4]))
                }
            }
        }

        // 読みの文字を 1 バイトに収める (足りなければ出現の少ない文字を含む読みを捨てる)
        val charFreq = HashMap<Char, Int>()
        for (r in map.keys) for (c in r) charFreq.merge(c, 1, Int::plus)
        val chars = charFreq.entries.sortedByDescending { it.value }.take(256).map { it.key }.sorted()
        val code = HashMap<Char, Int>().apply { chars.forEachIndexed { i, c -> put(c, i) } }
        val readings = map.keys.filter { r -> r.length <= 255 && r.all { it in code } }.sorted()

        val pairIndex = LinkedHashMap<Long, Int>()
        val pool = StringBuilder()
        val stemIndex = HashMap<String, Int>()
        val records = ByteArrayOutputStream(24 shl 20)
        val rec = DataOutputStream(records)
        val blockOff = ArrayList<Int>()
        var nEntries = 0
        var dropped = 0
        var prev = ""
        readings.forEachIndexed { idx, r ->
            if (idx % BLOCK == 0) blockOff.add(records.size())
            val shared = if (idx % BLOCK == 0) 0 else commonPrefix(prev, r).coerceAtMost(255)
            rec.writeByte(shared)
            rec.writeByte(r.length - shared)
            for (k in shared until r.length) rec.writeByte(code[r[k]]!!)
            prev = r

            // 同じ (単語, 左ID, 右ID) は最小コストのみ残し、コスト順に並べる
            val kata = toKatakana(r)
            val list = map[r]!!
                .groupBy { Triple(it.word, it.lid, it.rid) }
                .map { (_, v) -> v.minBy { it.cost } }
                .sortedBy { it.cost }
                .filter { e ->
                    // 語幹が長すぎるものは入らない (実際にはほぼ無い)
                    e.word == r || e.word == kata || e.word.length - sharedSuffix(e.word, r) < 64
                }
            val kept = list.take(255)
            dropped += list.size - kept.size
            rec.writeByte(kept.size)
            for (e in kept) {
                val pair = pairIndex.getOrPut((e.lid.toLong() shl 16) or e.rid.toLong()) { pairIndex.size }
                require(pair < (1 shl 14)) { "品詞の組が多すぎます" }
                val type = when (e.word) {
                    r -> 1
                    kata -> 2
                    else -> 0
                }
                rec.writeShort((type shl 14) or pair)
                rec.writeShort(e.cost)
                if (type == 0) {
                    val s = sharedSuffix(e.word, r)
                    val stem = e.word.substring(0, e.word.length - s)
                    val off = stemIndex.getOrPut(stem) { pool.length.also { pool.append(stem) } }
                    require(off < (1 shl 22)) { "語幹の領域が足りません" }
                    rec.writeInt((s shl 28) or (stem.length shl 22) or off)
                }
                nEntries++
            }
        }
        blockOff.add(records.size())
        rec.flush()

        out.resolve("dict.bin").outputStream().buffered(1 shl 16).use { os ->
            val o = DataOutputStream(os)
            o.writeInt(0x4D5A4432) // MZD2
            o.writeInt(readings.size)
            o.writeInt(blockOff.size - 1)
            o.writeInt(BLOCK)
            o.writeInt(pairIndex.size)
            o.writeInt(pool.length)
            o.writeInt(chars.size)
            o.writeInt(records.size())
            for (c in chars) o.writeChar(c.code)
            for (b in blockOff) o.writeInt(b)
            for (key in pairIndex.keys) {
                o.writeShort((key ushr 16).toInt())
                o.writeShort((key and 0xFFFF).toInt())
            }
            o.writeChars(pool.toString())
            records.writeTo(o)
            o.flush()
        }
        logger.lifecycle(
            "dict.bin: ${readings.size} readings, $nEntries entries, ${pairIndex.size} POS pairs, " +
                "${pool.length} stem chars, $dropped dropped, ${out.resolve("dict.bin").length() / 1024} KiB"
        )
    }

    /** 単語の末尾が読みの末尾と一致する文字数 (単語全体は除く、最大 15) */
    private fun sharedSuffix(word: String, reading: String): Int {
        var s = 0
        while (s < word.length - 1 && s < reading.length && s < 15 && word[word.length - 1 - s] == reading[reading.length - 1 - s]) s++
        return s
    }

    private fun commonPrefix(a: String, b: String): Int {
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return i
    }

    // ---------------------------------------------------------------- 連接コスト

    private fun buildConnection(file: File, pos: Pos, out: File) {
        file.bufferedReader().use { br ->
            val n = br.readLine().trim().toInt()
            require(n <= pos.flags.size || pos.flags.size == 0)
            val words64 = (n + 63) / 64
            val defaults = ShortArray(n)
            val rowBase = IntArray(n)
            val bits = LongArray(n * words64)
            val rank = ShortArray(n * words64)
            val values = ArrayList<Short>(1 shl 20)
            val row = IntArray(n)
            for (r in 0 until n) {
                for (c in 0 until n) row[c] = br.readLine().trim().toInt().coerceAtMost(Short.MAX_VALUE.toInt())
                val counts = HashMap<Int, Int>()
                for (v in row) counts.merge(v, 1, Int::plus)
                val def = counts.maxBy { it.value }.key
                defaults[r] = def.toShort()
                rowBase[r] = values.size
                var count = 0
                for (w in 0 until words64) {
                    rank[r * words64 + w] = count.toShort()
                    for (b in 0 until 64) {
                        val c = w * 64 + b
                        if (c < n && row[c] != def) {
                            bits[r * words64 + w] = bits[r * words64 + w] or (1L shl b)
                            values.add(row[c].toShort())
                            count++
                        }
                    }
                }
            }
            out.resolve("conn.bin").outputStream().buffered(1 shl 16).use { os ->
                val o = DataOutputStream(os)
                o.writeInt(0x4D5A4332) // MZC2
                o.writeInt(n)
                o.writeInt(words64)
                o.writeInt(values.size)
                o.writeInt(pos.unknownId)
                o.writeInt(pos.symbolId)
                for (i in 0 until n) o.writeByte(pos.flags.getOrElse(i) { 0 }.toInt())
                for (v in defaults) o.writeShort(v.toInt())
                for (v in rowBase) o.writeInt(v)
                for (v in bits) o.writeLong(v)
                for (v in rank) o.writeShort(v.toInt())
                for (v in values) o.writeShort(v.toInt())
                o.flush()
            }
            logger.lifecycle("conn.bin: $n ids, ${values.size} non-default costs, ${out.resolve("conn.bin").length() / 1024} KiB")
        }
    }

    // ---------------------------------------------------------------- 英単語

    private class EnWord(
        val key: String,
        val word: String,
        val freq: Int,
        val hidden: Boolean,
        val notAWord: Boolean,
        var target: String? = null,
    )

    private fun buildEnglish(gz: File, out: File) {
        val words = ArrayList<EnWord>()
        var last: EnWord? = null
        var lastNotAWord = false
        GZIPInputStream(gz.inputStream()).bufferedReader().forEachLine { line ->
            if (line.startsWith(" word=")) {
                val attrs = parseAttrs(line.trim())
                val word = attrs["word"] ?: return@forEachLine
                val freq = attrs["f"]?.toIntOrNull() ?: 0
                val notAWord = attrs["not_a_word"] == "true"
                val hidden = notAWord || attrs["possibly_offensive"] == "true"
                val key = foldKey(word)
                last = if (key != null && key.length <= 48 && word.all { it.isLetterOrDigit() || it in "'-." }) {
                    EnWord(key, word, freq, hidden, notAWord).also { words.add(it) }
                } else null
                lastNotAWord = notAWord
            } else if (line.startsWith("  shortcut=")) {
                val attrs = parseAttrs(line.trim())
                val target = attrs["shortcut"] ?: return@forEachLine
                val w = last ?: return@forEachLine
                // 実在する語を別の語に変える置換 (hid → his など) は使わない
                if (attrs["f"] == "whitelist" && (lastNotAWord || (w.freq <= 70 && target.contains('\'')))) {
                    w.target = target
                }
            }
        }
        words.sortWith(compareBy<EnWord> { it.key }.thenByDescending { it.freq })

        val records = ByteArrayOutputStream(4 shl 20)
        val rec = DataOutputStream(records)
        val blockOff = ArrayList<Int>()
        var prev = ""
        words.forEachIndexed { idx, w ->
            if (idx % BLOCK == 0) blockOff.add(records.size())
            val shared = if (idx % BLOCK == 0) 0 else commonPrefix(prev, w.key)
            rec.writeByte(shared)
            rec.writeByte(w.key.length - shared)
            for (k in shared until w.key.length) rec.writeByte(w.key[k].code)
            prev = w.key
            rec.writeByte(w.freq.coerceIn(0, 255))
            val display = if (w.word != w.key) w.word.toByteArray() else null
            val target = w.target?.toByteArray()
            rec.writeByte(
                (if (display != null) 1 else 0) or (if (w.hidden) 2 else 0) or
                    (if (target != null) 4 else 0) or (if (w.notAWord) 8 else 0)
            )
            if (display != null) { rec.writeByte(display.size); rec.write(display) }
            if (target != null) { rec.writeByte(target.size); rec.write(target) }
        }
        blockOff.add(records.size())
        rec.flush()
        out.resolve("en.bin").outputStream().buffered(1 shl 16).use { os ->
            val o = DataOutputStream(os)
            o.writeInt(0x454E5731) // ENW1
            o.writeInt(words.size)
            o.writeInt(blockOff.size - 1)
            o.writeInt(BLOCK)
            o.writeInt(records.size())
            for (b in blockOff) o.writeInt(b)
            records.writeTo(o)
            o.flush()
        }
        logger.lifecycle("en.bin: ${words.size} words, ${words.count { it.target != null }} auto-corrections, ${out.resolve("en.bin").length() / 1024} KiB")
    }

    private fun parseAttrs(s: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (part in s.split(',')) {
            val eq = part.indexOf('=')
            if (eq > 0) m[part.substring(0, eq)] = part.substring(eq + 1)
        }
        return m
    }

    /** 英単語の検索キー: 小文字にしてアクセントと ' - . を除く。英数字以外が残れば null */
    private fun foldKey(word: String): String? {
        val d = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD)
        val sb = StringBuilder()
        for (c in d) {
            when {
                c in 'a'..'z' || c in '0'..'9' -> sb.append(c)
                c == '\'' || c == '-' || c == '.' || Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> {}
                else -> return null
            }
        }
        return sb.toString().ifEmpty { null }
    }

    // ---------------------------------------------------------------- パレット

    private fun buildPalettes(mozc: Source, emojiTest: File, out: File) {
        // 絵文字: Unicode の分類順。肌の色違いと部品 (Component) は除く
        val groups = LinkedHashMap<String, MutableList<String>>()
        var group = ""
        emojiTest.forEachLine(Charsets.UTF_8) { line ->
            if (line.startsWith("# group:")) group = line.substringAfter(":").trim()
            if (line.startsWith("#") || !line.contains("; fully-qualified") || group == "Component") return@forEachLine
            val cps = line.substringBefore(';').trim().split(' ').map { it.toInt(16) }
            if (cps.any { it in 0x1F3FB..0x1F3FF }) return@forEachLine
            groups.getOrPut(group) { ArrayList() }.add(cps.joinToString("") { String(Character.toChars(it)) })
        }
        out.resolve("emoji.tsv").writeText(groups.entries.joinToString("") { (g, list) -> g + "\t" + list.joinToString("\t") + "\n" })

        // 顔文字: Mozc の読み付き一覧と分類済み一覧
        val kaomoji = LinkedHashMap<String, LinkedHashSet<String>>()
        for (c in listOf("SMILE", "SADNESS", "SWEAT", "DISPLEASURE", "SURPRISE", "OTHER")) kaomoji[c] = LinkedHashSet()
        fun addKaomoji(value: String, categories: String) {
            if (value.isBlank()) return
            val cat = categories.split(' ').firstOrNull { it in kaomoji } ?: "OTHER"
            if (kaomoji.values.none { value in it }) kaomoji[cat]!!.add(value)
        }
        mozc.file("src/data/emoticon/emoticon.tsv").readLines().drop(1).forEach { line ->
            val p = line.split('\t')
            if (p.size >= 3) addKaomoji(p[0], p[2])
        }
        mozc.file("src/data/emoticon/categorized.tsv").readLines().forEach { line ->
            val p = line.split('\t')
            if (!line.startsWith("#") && p.size >= 2) addKaomoji(p[0], p[1])
        }
        out.resolve("kaomoji.tsv").writeText(kaomoji.entries.joinToString("") { (c, set) -> c + "\t" + set.joinToString("\t") + "\n" })

        // 記号: Mozc の分類済み一覧
        val symbols = LinkedHashMap<String, LinkedHashSet<String>>()
        for (c in listOf("GENERAL", "ARROW", "MATH", "PARENTHESIS", "HALF")) symbols[c] = LinkedHashSet()
        mozc.file("src/data/symbol/categorized.tsv").readLines().forEach { line ->
            val p = line.split('\t')
            if (line.startsWith("#") || p.size < 2 || p[0].isBlank()) return@forEach
            val cat = p[1].split(' ').firstOrNull { it in symbols } ?: "GENERAL"
            symbols[cat]!!.add(p[0])
        }
        out.resolve("symbols.tsv").writeText(symbols.entries.joinToString("") { (c, set) -> c + "\t" + set.joinToString("\t") + "\n" })
    }

    // ---------------------------------------------------------------- 読み → 記号・絵文字・顔文字

    private fun buildExtra(mozc: Source, out: File) {
        val symbols = LinkedHashMap<String, LinkedHashSet<String>>()
        val emoji = LinkedHashMap<String, LinkedHashSet<String>>()
        val kaomoji = LinkedHashMap<String, LinkedHashSet<String>>()
        fun add(map: MutableMap<String, LinkedHashSet<String>>, readings: String, value: String) {
            if (value.isBlank()) return
            for (r in readings.split(' ')) {
                if (r.length >= 2 && r.all { it in 'ぁ'..'ゖ' || it == 'ー' }) map.getOrPut(r) { LinkedHashSet() }.add(value)
            }
        }
        mozc.file("src/data/symbol/symbol.tsv").readLines().drop(1).forEach { line ->
            val p = line.split('\t')
            if (p.size >= 3) add(symbols, p[2], p[1])
        }
        mozc.file("src/data/emoji/emoji_data.tsv").readLines().forEach { line ->
            val p = line.split('\t')
            if (!line.startsWith("#") && p.size >= 3) add(emoji, p[2], p[1])
        }
        mozc.file("src/data/emoticon/emoticon.tsv").readLines().drop(1).forEach { line ->
            val p = line.split('\t')
            if (p.size >= 2) add(kaomoji, p[1], p[0])
        }
        mozc.file("src/data/emoticon/categorized.tsv").readLines().forEach { line ->
            val p = line.split('\t')
            if (!line.startsWith("#") && p.size >= 3) add(kaomoji, p[2], p[0])
        }
        val readings = (symbols.keys + emoji.keys + kaomoji.keys).toSortedSet()
        out.resolve("extra.tsv").writeText(
            buildString {
                for (r in readings) {
                    // 1 つの読みにつき 記号 → 絵文字 → 顔文字 の順で最大 16 個
                    val list = LinkedHashSet<String>()
                    symbols[r]?.take(6)?.let(list::addAll)
                    emoji[r]?.take(8)?.let(list::addAll)
                    kaomoji[r]?.take(6)?.let(list::addAll)
                    append(r)
                    for (v in list.take(16)) append('\t').append(v.replace('\t', ' '))
                    append('\n')
                }
            }
        )
        logger.lifecycle("extra.tsv: ${readings.size} readings")
    }

    private fun toKatakana(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(if (c in 'ぁ'..'ゖ') c + 0x60 else c)
        return sb.toString()
    }

    companion object {
        private const val DICT_DIR = "src/data/dictionary_oss"
        private const val BLOCK = 16
    }
}
