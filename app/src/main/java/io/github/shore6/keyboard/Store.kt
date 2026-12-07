package io.github.shore6.keyboard

import android.content.Context
import android.graphics.Paint

/** キーボードと設定画面で共有するもの (同じプロセスで動く) */
object Store {
    @Volatile
    private var user: UserData? = null

    /** 学習データとユーザー辞書 */
    fun user(context: Context): UserData = user ?: synchronized(this) {
        user ?: UserData(context.applicationContext.filesDir).also { user = it }
    }
}

/** 端末のフォントで表示できる文字か (絵文字の新しいものは古い端末で表示できない) */
object Glyphs {
    private val paint = Paint()
    private val cache = HashMap<String, Boolean>()
    private val iterator by lazy { android.icu.text.BreakIterator.getCharacterInstance() }

    @Synchronized
    fun canShow(s: String): Boolean = cache.getOrPut(s) {
        when {
            s.isEmpty() -> false
            // 顔文字のように複数の文字からなるものは文字ごとの確認はしない
            !singleCluster(s) -> true
            else -> try {
                paint.hasGlyph(s)
            } catch (e: Exception) {
                true
            }
        }
    }

    private fun singleCluster(s: String): Boolean {
        val it = iterator
        it.setText(s)
        it.first()
        return it.next() == s.length
    }
}
