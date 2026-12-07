package io.github.shore6.keyboard

/** BuildDictionaryTask が生成したテキスト形式のデータを読む (Android 非依存) */
object Assets {
    /** extra.tsv: 読み \t 候補 \t 候補 ... */
    fun parseExtra(text: String): Map<String, List<String>> {
        val m = HashMap<String, List<String>>(8192)
        for (line in text.lineSequence()) {
            val p = line.split('\t')
            if (p.size >= 2 && p[0].isNotEmpty()) m[p[0]] = p.subList(1, p.size).filter { it.isNotEmpty() }
        }
        return m
    }

    /** emoji.tsv / kaomoji.tsv / symbols.tsv: 分類 \t 項目 \t 項目 ... (分類の順を保つ) */
    fun parsePalette(text: String): List<Pair<String, List<String>>> =
        text.lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size >= 2 && p[0].isNotEmpty()) p[0] to p.subList(1, p.size).filter { it.isNotBlank() } else null
        }.toList()
}
