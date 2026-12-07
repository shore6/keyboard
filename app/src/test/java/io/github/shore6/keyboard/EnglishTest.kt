package io.github.shore6.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class EnglishTest {
    companion object {
        private lateinit var dict: EnglishDictionary
        private lateinit var predictor: EnglishPredictor

        @BeforeClass
        @JvmStatic
        fun setUp() {
            dict = EnglishDictionary(ConverterTest.map("en.bin"))
            predictor = EnglishPredictor(dict, null)
        }
    }

    @Test
    fun dictionary() {
        assertTrue(dict.wordCount > 100_000)
        assertTrue(dict.exact("the").any { it.word == "the" })
        assertTrue(dict.exact("dont").any { it.word == "don't" })
        assertTrue(dict.exact("cafe").any { it.word == "café" })
        assertEquals("the", dict.completions("th", 3).first().word)
    }

    @Test
    fun autoCorrect() {
        for ((typed, expected) in listOf(
            "teh" to "the", "occured" to "occurred", "dont" to "don't", "im" to "I'm", "i" to "I",
            "cant" to "can't", "recieve" to "receive", "becuase" to "because", "Teh" to "The",
            "thw" to "the", "wierd" to "weird", "alot" to "a lot", "tommorow" to "tomorrow",
        )) {
            val r = predictor.suggest(typed)
            assertEquals("$typed -> ${r.suggestions.take(5)}", expected, r.autoCorrect)
        }
    }

    @Test
    fun validWordsAreKept() {
        for (w in listOf("the", "hello", "code", "London", "ill", "lets", "I")) {
            val r = predictor.suggest(w)
            assertTrue(w, r.valid)
            assertNull("$w -> ${r.autoCorrect}", r.autoCorrect)
        }
    }

    @Test
    fun suggestions() {
        val code = predictor.suggest("code").suggestions
        println("code -> ${code.take(6)}")
        assertFalse(code.contains("code"))
        assertTrue(code.take(6).contains("coded") || code.take(6).contains("codes"))
        assertTrue(predictor.suggest("tomo").suggestions.take(3).contains("tomorrow"))
        assertTrue(predictor.suggest("Tomo").suggestions.take(3).contains("Tomorrow"))
        assertTrue(predictor.suggest("london").suggestions.contains("London"))
        assertTrue(predictor.suggest("HELO").suggestions.contains("HELLO"))
        assertTrue(predictor.suggest("helo").suggestions.take(3).contains("hello"))
    }

    @Test
    fun learning() {
        val user = UserData(null)
        val p = EnglishPredictor(dict, user)
        assertTrue(p.suggest("shorekbd").autoCorrect == null || !p.suggest("shorekbd").valid)
        user.learnEnglish("shorekbd")
        user.learnEnglish("shorekbd")
        val r = p.suggest("shorekbd")
        assertTrue(r.valid)
        assertNull(r.autoCorrect)
        assertTrue(p.suggest("shorek").suggestions.take(3).contains("shorekbd"))
        user.follow(EnglishPredictor.LANG, "good", "morning")
        assertEquals(listOf("morning"), p.next("Good"))
        user.addUserWord("brb", "be right back")
        assertEquals("be right back", p.suggest("brb").autoCorrect)
        // 数字を含む語は直さない
        assertNull(p.suggest("abc1").autoCorrect)
    }

    @Test
    fun speed() {
        val words = listOf("t", "th", "teh", "helo", "recieve", "programing", "a", "s", "keyboard", "qwertyuiop")
        for (w in words) predictor.suggest(w)
        val start = System.nanoTime()
        repeat(5) { for (w in words) predictor.suggest(w) }
        val avg = (System.nanoTime() - start) / 1000 / (5 * words.size)
        println("suggest avg ${avg}us")
        assertTrue("too slow: ${avg}us", avg < 30_000)
    }
}
