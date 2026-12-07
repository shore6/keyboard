package io.github.shore6.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserDataTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun waitForFile(name: String) {
        val f = tmp.root.resolve(name)
        val deadline = System.currentTimeMillis() + 10_000
        while (!f.exists() && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    @Test
    fun saveAndLoad() {
        val a = UserData(tmp.root)
        a.learn("きしゃ", "貴社", 10, 20)
        a.learn("きしゃ", "貴社")
        a.learn("きしゃ", "記者")
        a.follow("ja", "おはよう", "ございます", "ございます")
        a.learnEnglish("Shore6")
        assertTrue(a.addUserWord("シ ョア".replace(" ", ""), "Shore6"))
        a.flush()
        waitForFile(UserData.USER_DICT_FILE)
        Thread.sleep(200)

        val b = UserData(tmp.root)
        val learned = b.learnedFor("きしゃ")
        assertEquals(listOf("記者", "貴社"), learned.map { it.text })
        assertEquals(2, learned[1].count)
        assertEquals(10, learned[1].lid)
        assertEquals("ございます", b.followsFor("ja", "おはよう", 3).single().text)
        assertEquals(1, b.englishCount("shore6"))
        // 読みはひらがなに揃える
        assertEquals(listOf("Shore6"), b.userWordsFor("しょあ"))
        assertEquals(3, b.maxReadingLength)
    }

    @Test
    fun prefixAndClear() {
        val u = UserData(null)
        u.learn("ありがとう", "ありがとう")
        u.learn("ありがとうございます", "有難うございます")
        assertEquals(listOf("有難うございます", "ありがとう"), u.learnedPrefix("ありが", 5).map { it.text })
        u.addUserWord("めーる", "foo@example.com")
        u.clearLearning()
        assertTrue(u.learnedFor("ありがとう").isEmpty())
        assertEquals(listOf("foo@example.com"), u.userWordsFor("めーる"))
    }

    @Test
    fun evictsOldEntries() {
        val u = UserData(null)
        for (i in 0 until 3500) u.learn("よみ$i", "単語$i")
        assertTrue(u.learnedFor("よみ0").isEmpty())
        assertEquals(1, u.learnedFor("よみ3499").size)
        assertTrue(u.learnedCount() <= 3000)
    }
}
