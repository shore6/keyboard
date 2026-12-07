package io.github.shore6.keyboard

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Switch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 設定画面とユーザー辞書の画面 (build/screenshots/ に全体を描画する) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ActivityTest {
    private fun <T : View> find(v: View, cls: Class<T>): List<T> {
        val out = ArrayList<T>()
        if (cls.isInstance(v)) out.add(cls.cast(v)!!)
        if (v is ViewGroup) for (i in 0 until v.childCount) out.addAll(find(v.getChildAt(i), cls))
        return out
    }

    private fun content(a: Activity): View =
        (a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ScrollView).getChildAt(0)

    private fun capture(name: String, a: Activity) {
        val v = content(a)
        val w = 1080
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        val bmp = Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        v.draw(c)
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun settingsSaveToPrefs() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        capture("20_settings", a)
        val prefs = Prefs(a)
        assertFalse(prefs.flickGuide)
        val guide = find(content(a), Switch::class.java).first { it.text.toString().startsWith("フリックのガイド") }
        guide.performClick()
        assertTrue(prefs.flickGuide)
        guide.performClick()
        assertFalse(prefs.flickGuide)
    }

    @Test
    fun userDictionary() {
        val app = RuntimeEnvironment.getApplication()
        val user = Store.user(app)
        user.userDictionary().forEach(user::removeUserWord)
        user.addUserWord("おせわ", "お世話になっております")
        val intent = Intent(app, UserDictionaryActivity::class.java).putExtra(UserDictionaryActivity.EXTRA_WORD, "Shore6")
        val a = Robolectric.buildActivity(UserDictionaryActivity::class.java, intent).setup().get()
        val fields = find(content(a), EditText::class.java)
        assertEquals("Shore6", fields[0].text.toString())
        fields[1].setText("ショア")
        find(content(a), Button::class.java).first { it.text == "登録" }.performClick()
        assertEquals(listOf("Shore6"), user.userWordsFor("しょあ"))
        capture("21_user_dictionary", a)
        user.userDictionary().forEach(user::removeUserWord)
    }
}
