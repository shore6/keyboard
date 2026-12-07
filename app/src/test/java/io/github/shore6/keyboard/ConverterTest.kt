package io.github.shore6.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

class ConverterTest {
    companion object {
        lateinit var dict: Dictionary
        lateinit var extra: Map<String, List<String>>
        private lateinit var converter: Converter

        private val dir = File("build/generated/assets/buildDictionary")

        fun map(name: String) = RandomAccessFile(File(dir, name), "r").use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
        }

        @BeforeClass
        @JvmStatic
        fun setUp() {
            dict = Dictionary(map("dict.bin"), map("conn.bin"))
            extra = Assets.parseExtra(File(dir, "extra.tsv").readText())
            converter = Converter(dict, extra)
        }
    }

    private fun top(s: String) = converter.convert(s).first().text

    @Test
    fun sentences() {
        for (s in listOf("こんにちは", "きょうはいいてんきです", "わたしのなまえはなかのです", "にほんごをにゅうりょくする", "かんじへんかん", "こんにちはせかい")) {
            val start = System.nanoTime()
            val list = converter.convert(s)
            println("$s -> ${list.take(10).joinToString(" | ") { "${it.text}(${it.length})" }}  ${(System.nanoTime() - start) / 1000}us")
        }
        assertEquals("今日はいい天気です", top("きょうはいいてんきです"))
        assertEquals("日本語を入力する", top("にほんごをにゅうりょくする"))
    }

    @Test
    fun dictionaryLookup() {
        val words = ArrayList<String>()
        dict.forEachEntry(dict.lookup("かんじ"), "かんじ", 50) { _, _, _, w -> words.add(w) }
        assertTrue(words.toString(), "漢字" in words && "感じ" in words && "かんじ" in words && "カンジ" in words)
        // 送り仮名を読みと共有している語
        val kaku = ArrayList<String>()
        dict.forEachEntry(dict.lookup("かく"), "かく", 50) { _, _, _, w -> kaku.add(w) }
        assertTrue(kaku.toString(), "書く" in kaku && "描く" in kaku)
        assertEquals(-1, dict.lookup("ぁぁぁぁぁ"))
    }

    @Test
    fun wholeSentenceAlternativesAndFirstSegment() {
        val list = converter.convert("こんにちはせかい")
        assertEquals("こんにちは世界", list[0].text)
        assertTrue(list.take(4).joinToString { it.text }, list.take(4).any { it.text == "今日は世界" })
        // 先頭の文節だけの候補 (残りは入力中のまま)
        assertTrue(list.any { it.text == "こんにちは" && it.length == 5 })
        assertTrue(list.any { it.text == "今日は" && it.length == 5 })
        val l2 = converter.convert("きょうはいいてんきです")
        assertTrue(l2.any { it.text == "今日は" && it.length == 4 })
    }

    @Test
    fun segments() {
        val s = "きょうはいいてんきです"
        assertEquals(4, converter.firstSegmentLength(s))
        val seg = converter.convertSegment(s, 3)
        assertTrue(seg.all { it.length == 3 })
        assertEquals("今日", seg.first().text)
        assertTrue(seg.any { it.text == "京" })
        assertTrue(seg.any { it.text == "きょう" } && seg.any { it.text == "キョウ" })
        // 接頭詞・助詞は前後の語と同じ文節
        assertEquals(4, converter.firstSegmentLength("おちゃをのむ"))
        assertEquals(6, converter.convertSegment("わたしのなまえ", 6).first().length)
    }

    @Test
    fun includesKanaFallbacks() {
        val list = converter.convert("てすと")
        assertTrue(list.any { it.text == "てすと" })
        assertTrue(list.any { it.text == "テスト" })
        assertTrue(list.any { it.text == "ﾃｽﾄ" })
        assertTrue(converter.convert("がぎぐ").any { it.text == "ｶﾞｷﾞｸﾞ" })
    }

    @Test
    fun widthVariants() {
        assertTrue(converter.convert("abc").any { it.text == "ａｂｃ" })
        assertTrue(converter.convert("１２３").any { it.text == "123" })
    }

    @Test
    fun unknownCharacters() {
        val list = converter.convert("3じ、")
        assertTrue(list.first().text.startsWith("3"))
        println(list.take(5))
    }

    @Test
    fun symbolsEmojiAndKaomoji() {
        val list = converter.convert("はーと").map { it.text }
        assertTrue(list.toString(), "♡" in list && "❤️" in list)
        assertTrue(list.indexOf("♡") < 12)
        val cat = converter.convert("ねこ").map { it.text }
        assertTrue(cat.toString(), "🐱" in cat && cat.any { it.contains("ω") || it.contains("^") })
        // 表示できないものは出さない
        val c2 = Converter(dict, extra).apply { canShow = { it != "♡" } }
        assertTrue("♡" !in c2.convert("はーと").map { it.text })
    }

    @Test
    fun userDictionary() {
        val user = UserData(null)
        user.addUserWord("しょあ", "Shore6")
        val c = Converter(dict, extra, user)
        assertEquals("Shore6", c.convert("しょあ").first().text)
        assertEquals("Shore6です", c.convert("しょあです").first().text)
        // 読みの途中まででも予測に出る
        assertTrue(c.convert("しょ").take(15).any { it.text == "Shore6" })
    }

    @Test
    fun learning() {
        val user = UserData(null)
        val c = Converter(dict, extra, user)
        val before = c.convert("きしゃ").first().text
        val other = if (before == "貴社") "汽車" else "貴社"
        user.learn("きしゃ", other)
        assertEquals(other, c.convert("きしゃ").first().text)
        assertTrue(c.convert("きしゃがきた").first().text.startsWith(other))
        // 学習した文は先頭部分からの予測にも出る
        user.learn("ありがとうございます", "ありがとうございます")
        assertTrue(c.convert("ありが").take(3).any { it.text == "ありがとうございます" })
        // 最後に選んだものが優先
        user.learn("きしゃ", before)
        assertEquals(before, c.convert("きしゃ").first().text)
    }

    @Test
    fun speed() {
        val inputs = listOf("きょうはいいてんきです", "わたしのなまえはなかのです", "かんじへんかん", "あ", "か", "こんにちはせかい")
        for (s in inputs) converter.convert(s)
        val start = System.nanoTime()
        repeat(5) { for (s in inputs) converter.convert(s) }
        val avg = (System.nanoTime() - start) / 1000 / (5 * inputs.size)
        println("convert avg ${avg}us")
        assertTrue("too slow: ${avg}us", avg < 50_000)
    }
}
