package io.github.shore6.keyboard

import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

class KeyboardIME : InputMethodService(), KeyboardView.Listener, SuggestionStrip.Listener, PanelView.Listener {

    private enum class Mode { EN, SYM1, SYM2, JA, JA_NUM }

    /** キーボードの代わりに出しているもの */
    private enum class Panel { NONE, CANDIDATES, PALETTE, EDIT, TOOLS }

    private lateinit var root: LinearLayout
    private lateinit var strip: SuggestionStrip
    private lateinit var keyboardView: KeyboardView
    private lateinit var panelView: PanelView
    private var converter: Converter? = null
    private lateinit var english: EnglishPredictor
    private lateinit var prefs: Prefs
    private lateinit var user: UserData
    private var theme = Theme.DARK

    private var mode = Mode.JA
    private var panel = Panel.NONE
    private var paletteKind = PanelView.KIND_EMOJI
    private var shift = 0 // 0: off, 1: 次の 1 文字, 2: ロック
    private var lastShiftTap = 0L

    /** 学習しない入力欄 (パスワード・シークレットモードなど) */
    private var noLearning = false
    /** 英語の予測・自動修正をしない入力欄 (パスワード・URL・メールアドレスなど) */
    private var noSuggest = false

    // ---- 日本語 ----
    private val composing = StringBuilder()
    private var toggleKey: Key? = null
    private var toggleIndex = 0
    /** 表示順の候補 (2 行表示では文全体の候補が先、先頭の文節の候補が後) */
    private var candidates = listOf<Candidate>()
    private var split = SuggestionStrip.AUTO
    private var selected = -1
    /** 文節の区切り直し中の先頭の区切りの長さ (0: していない) */
    private var segLen = 0
    /** 直前に確定した語 (つながりの学習と予測に使う) */
    private var lastJa: String? = null
    /** ↺ で確定を取り消すための (表記, 読み) */
    private var undoCommit: Pair<String, String>? = null
    private var follows = listOf<UserData.Follow>()

    // ---- 英語 ----
    private val word = StringBuilder()
    private var enResult: EnglishPredictor.Result? = null
    private var enItems = listOf<String>()
    private var enAccent = -1
    /** 一覧 (•••) に出す候補 */
    private var enAll = listOf<String>()
    /** 自動修正を取り消した語 (もう直さない) */
    private var noCorrect = false
    /** 直前の自動修正 (元の語, 直した語, 区切り)。すぐ ⌫ を押すと元に戻す */
    private var lastCorrection: Triple<String, String, String>? = null
    private var prevWord = ""
    private var nextWords = listOf<String>()
    private var lastKeyWasSpace = false

    /** テキスト編集の「選択」 */
    private var selecting = false
    private var lastEditTime = 0L

    private val paletteCache = HashMap<Int, List<PaletteGroup>>()

    private val isJapanese get() = mode == Mode.JA || mode == Mode.JA_NUM

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        user = Store.user(this)
        val extra = try {
            Assets.parseExtra(assets.open("extra.tsv").bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            Log.e(TAG, "記号・絵文字の候補を読み込めません", e)
            emptyMap()
        }
        converter = try {
            Converter(Dictionary(mapAsset("dict.bin"), mapAsset("conn.bin")), extra, user).also { it.canShow = Glyphs::canShow }
        } catch (e: Exception) {
            Log.e(TAG, "辞書の読み込みに失敗", e)
            null
        }
        val en = try {
            EnglishDictionary(mapAsset("en.bin"))
        } catch (e: Exception) {
            Log.e(TAG, "英語の辞書の読み込みに失敗", e)
            null
        }
        english = EnglishPredictor(en, user)
        mode = if (prefs.lang == "en") Mode.EN else Mode.JA
    }

    /** 辞書を APK から直接 mmap する (圧縮されていて開けないときはメモリに読み込む) */
    private fun mapAsset(name: String): ByteBuffer = try {
        assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { ch ->
                ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
            }
        }
    } catch (e: IOException) {
        val bytes = assets.open(name).use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
    }

    override fun onCreateInputView(): View {
        strip = SuggestionStrip(this, this)
        keyboardView = KeyboardView(this, this)
        panelView = PanelView(this, this).apply { visibility = View.GONE }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Android 15 以降 (targetSdk 35) は IME ウィンドウもナビゲーションバーの下まで広がるので、
            // その分だけ下に余白を入れてキーが戻る・ホームボタンと重ならないようにする
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                v.setPadding(0, 0, 0, bottom)
                insets
            }
            val match = LinearLayout.LayoutParams.MATCH_PARENT
            val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
            addView(strip, LinearLayout.LayoutParams(match, wrap))
            addView(keyboardView, LinearLayout.LayoutParams(match, wrap))
            addView(panelView, LinearLayout.LayoutParams(match, wrap))
        }
        panel = Panel.NONE
        applySettings()
        applyLayout()
        refreshStrip()
        return root
    }

    private val viewsReady get() = ::root.isInitialized

    /** 設定画面の変更を反映する */
    private fun applySettings() {
        if (!viewsReady) return
        theme = Theme.of(this, prefs)
        root.setBackgroundColor(theme.background)
        strip.theme = theme
        keyboardView.theme = theme
        panelView.theme = theme
        val density = resources.displayMetrics.density
        keyboardView.flickGuide = prefs.flickGuide
        keyboardView.longPressMs = prefs.longPressMs.toLong()
        keyboardView.flickThreshold = prefs.flickDistance * density
        keyboardView.vibrate = prefs.vibrate
        keyboardView.sound = prefs.sound
        panelView.vibrate = prefs.vibrate
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val base = if (landscape) 170 else 240
        val h = (base * prefs.keyHeight / 100f * density).toInt()
        keyboardView.keyboardHeight = h
        panelView.panelHeight = h + (8 * density).toInt()
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        resetComposing()
        closePanel(refresh = false)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val password = cls == InputType.TYPE_CLASS_TEXT && variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        ) || cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val address = cls == InputType.TYPE_CLASS_TEXT && variation in listOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )
        mode = when {
            cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME -> Mode.SYM1
            password || address -> Mode.EN
            else -> if (prefs.lang == "en") Mode.EN else Mode.JA
        }
        noLearning = password || !prefs.learning ||
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        noSuggest = password || address || cls != InputType.TYPE_CLASS_TEXT ||
            info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        shift = 0
        lastJa = null
        prevWord = ""
        follows = emptyList()
        nextWords = emptyList()
        applySettings()
        applyLayout()
        updateAutoShift()
        refreshStrip()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        resetComposing()
        closePanel(refresh = false)
        user.flush()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        composing.clear()
        word.clear()
        toggleKey = null
        candidates = emptyList()
        selected = -1
        segLen = 0
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val movedAway = candidatesEnd < 0 || newSelStart != candidatesEnd || newSelEnd != candidatesEnd
        // 入力中にカーソルが外から動かされたら、変換をやめてそのまま確定する
        if ((composing.isNotEmpty() || word.isNotEmpty()) && movedAway) {
            resetComposing()
            refreshStrip()
        } else if (SystemClock.uptimeMillis() - lastEditTime > EXTERNAL_MOVE_MS && composing.isEmpty() && word.isEmpty()) {
            // 自分の入力によらないカーソル移動: 次の語の予測をやめる
            if (follows.isNotEmpty() || nextWords.isNotEmpty() || lastJa != null || prevWord.isNotEmpty()) {
                follows = emptyList()
                nextWords = emptyList()
                lastJa = null
                prevWord = ""
                lastCorrection = null
                undoCommit = null
                refreshStrip()
            }
        }
        if (mode == Mode.EN && shift != 2) updateAutoShift()
    }

    private fun applyLayout() {
        if (!viewsReady) return
        keyboardView.layout = when (panel) {
            Panel.EDIT -> Layouts.edit
            Panel.TOOLS -> Layouts.tools
            else -> when (mode) {
                Mode.EN -> Layouts.english
                Mode.SYM1 -> Layouts.symbols1
                Mode.SYM2 -> Layouts.symbols2
                Mode.JA -> Layouts.japanese
                Mode.JA_NUM -> Layouts.japaneseNumber
            }
        }
    }

    /** 入力の変更をまとめてエディタに伝える */
    private inline fun batch(f: () -> Unit) {
        val ic = currentInputConnection
        lastEditTime = SystemClock.uptimeMillis()
        ic?.beginBatchEdit()
        try {
            f()
        } finally {
            ic?.endBatchEdit()
            lastEditTime = SystemClock.uptimeMillis()
        }
        if (viewsReady) keyboardView.invalidate()
    }

    // ---------------- KeyboardView.Listener ----------------

    override fun shiftState() = if (mode == Mode.EN && panel == Panel.NONE) shift else 0

    override fun isActive(key: Key) = key.code == Code.EDIT && key.text == "select" && selecting

    override fun dynamicLabel(key: Key): String? = when (key.code) {
        Code.ENTER -> if (composing.isNotEmpty()) "OK" else enterLabel()
        Code.SPACE -> when (mode) {
            Mode.JA, Mode.JA_NUM -> if (composing.isNotEmpty()) "候補" else "日本語"
            else -> null
        }
        Code.JA_NUMBER -> if (composing.isNotEmpty()) "変換" else null
        else -> null
    }

    private fun enterLabel(): String {
        val opts = currentInputEditorInfo?.imeOptions ?: 0
        if (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "改行"
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "移動"
            EditorInfo.IME_ACTION_SEARCH -> "検索"
            EditorInfo.IME_ACTION_SEND -> "送信"
            EditorInfo.IME_ACTION_NEXT -> "次へ"
            EditorInfo.IME_ACTION_DONE -> "完了"
            EditorInfo.IME_ACTION_PREVIOUS -> "前へ"
            else -> "改行"
        }
    }

    override fun onLongPress(key: Key): Boolean {
        when (key.code) {
            Code.GLOBE -> {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
                return true
            }
            Code.TEXT -> {
                if (key.hint == null) return false
                onKey(key, Dir.UP)
                return true
            }
            Code.KANA -> {
                val digit = key.hint ?: return false
                batch {
                    commitSelection()
                    toggleKey = null
                    composing.append(digit)
                    updateComposing()
                }
                return true
            }
            else -> return false
        }
    }

    override fun onKey(key: Key, dir: Int) {
        batch {
            when (key.code) {
                Code.EDIT -> editAction(key.text ?: "")
                Code.TOOL -> toolAction(key.text ?: "")
                Code.CLOSE -> closePanel()
                else -> if (panel == Panel.EDIT || panel == Panel.TOOLS) {
                    if (key.code == Code.BACKSPACE) deleteBackward()
                } else if (isJapanese) {
                    onKeyJapanese(key, dir)
                } else {
                    onKeyEnglish(key, dir)
                }
            }
        }
    }

    // ---------------- 英語 ----------------

    private val englishOn get() = !noSuggest && (prefs.enSuggest || prefs.enAutoCorrect) && !prefs.fullWidth

    private fun onKeyEnglish(key: Key, dir: Int) {
        val wasSpace = lastKeyWasSpace
        lastKeyWasSpace = false
        when (key.code) {
            Code.TEXT -> {
                var t = (if (dir != Dir.CENTER) key.flick?.getOrNull(dir) else null) ?: key.text ?: return
                if (shift > 0 && mode == Mode.EN && t.length == 1) t = t.uppercase()
                typeEnglish(t)
                if (shift == 1) shift = 0
            }
            Code.SPACE -> {
                space(wasSpace)
                lastKeyWasSpace = true
            }
            Code.BACKSPACE -> backspaceEnglish()
            Code.ENTER -> {
                commitWord(false, "")
                prevWord = ""
                nextWords = emptyList()
                performEnter()
                refreshStrip()
            }
            Code.SHIFT -> {
                val now = System.currentTimeMillis()
                shift = when {
                    shift == 2 -> 0
                    shift == 1 && now - lastShiftTap < 350 -> 2
                    shift == 1 -> 0
                    else -> 1
                }
                lastShiftTap = now
            }
            Code.SYMBOL -> setMode(Mode.SYM1)
            Code.ABC -> setMode(Mode.EN)
            Code.SYMBOL_PAGE -> setMode(if (mode == Mode.SYM1) Mode.SYM2 else Mode.SYM1)
            Code.GLOBE -> {
                commitWord(false, "")
                setMode(Mode.JA)
                prefs.lang = "ja"
            }
            else -> {}
        }
    }

    /** 文字を打つ。単語の一部なら入力中の語に足し、それ以外 (記号など) は語を確定してから入れる */
    private fun typeEnglish(t: String) {
        val ic = currentInputConnection ?: return
        if (prefs.fullWidth) {
            commitWord(false, "")
            ic.commitText(Kana.toFullWidth(t), 1)
            afterSymbol(t)
            return
        }
        val c = t.singleOrNull()
        val inWord = c != null && mode == Mode.EN && englishOn &&
            (c.isLetterOrDigit() || (c == '\'' || c == '’') && word.isNotEmpty())
        if (inWord) {
            word.append(c)
            noCorrect = false
            lastCorrection = null
            showWord()
            return
        }
        // 句読点の前では自動修正する
        val correct = c != null && c in ".,!?;:)\""
        val sentenceEnd = c != null && c in ".!?"
        commitWord(correct, t)
        if (sentenceEnd) prevWord = ""
        afterSymbol(t)
    }

    private fun afterSymbol(t: String) {
        if (mode == Mode.SYM1 || mode == Mode.SYM2) {
            if (t.none { it.isLetterOrDigit() }) prefs.addRecent(RECENT_SYMBOL_BAR, t, 12)
        }
        nextWords = emptyList()
        refreshStrip()
    }

    private fun space(wasSpace: Boolean) {
        val ic = currentInputConnection ?: return
        if (word.isEmpty() && wasSpace && !prefs.fullWidth) {
            // スペース 2 回でピリオド
            val before = ic.getTextBeforeCursor(2, 0)
            if (before != null && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                prevWord = ""
                nextWords = emptyList()
                refreshStrip()
                return
            }
        }
        if (prefs.fullWidth) {
            commitWord(false, "")
            ic.commitText("　", 1)
            return
        }
        commitWord(true, " ")
    }

    /** 入力中の語を確定し、続けて sep を入れる。correct なら自動修正する */
    private fun commitWord(correct: Boolean, sep: String) {
        val ic = currentInputConnection ?: return
        if (word.isEmpty()) {
            if (sep.isNotEmpty()) ic.commitText(sep, 1)
            if (sep.isNotEmpty() && sep != " ") prevWord = ""
            return
        }
        val typed = word.toString()
        var out = typed
        val auto = enResult?.autoCorrect
        if (correct && !noCorrect && prefs.enAutoCorrect && auto != null) out = auto
        ic.commitText(out + sep, 1)
        lastCorrection = if (out != typed) Triple(typed, out, sep) else null
        val valid = enResult?.valid ?: false
        if (!noLearning && (valid || out != typed || noCorrect)) learnEnglish(out)
        word.clear()
        enResult = null
        noCorrect = false
        if (sep == " ") {
            prevWord = out
            nextWords = if (prefs.enSuggest && !noLearning) english.next(out) else emptyList()
        } else {
            prevWord = ""
            nextWords = emptyList()
        }
        refreshStrip()
    }

    private fun learnEnglish(w: String) {
        if (noLearning) return
        user.learnEnglish(w)
        if (prevWord.isNotEmpty()) user.follow(EnglishPredictor.LANG, prevWord.lowercase(), w)
    }

    private fun backspaceEnglish() {
        val ic = currentInputConnection ?: return
        if (word.isNotEmpty()) {
            word.deleteCharAt(word.length - 1)
            noCorrect = false
            showWord()
            return
        }
        val lc = lastCorrection
        lastCorrection = null
        if (lc != null) {
            val (orig, corrected, sep) = lc
            val before = ic.getTextBeforeCursor(corrected.length + sep.length, 0)?.toString()
            if (before == corrected + sep) {
                // 直前の自動修正を取り消す (元の語に戻し、次からは直さない)
                ic.deleteSurroundingText(corrected.length + sep.length, 0)
                word.append(orig)
                noCorrect = true
                if (!noLearning) user.learnEnglish(orig)
                showWord()
                return
            }
        }
        deleteBackward()
        nextWords = emptyList()
        refreshStrip()
    }

    private fun showWord() {
        val ic = currentInputConnection ?: return
        if (word.isEmpty()) {
            ic.setComposingText("", 1)
            ic.finishComposingText()
            enResult = null
        } else {
            ic.setComposingText(word, 1)
            enResult = if (englishOn) english.suggest(word.toString()) else null
        }
        refreshStrip()
    }

    /** 英語の候補を 3 つの枠に並べる (真ん中が一番の候補。自動修正があれば左に入力どおりの語) */
    private fun buildEnglishItems() {
        val r = enResult
        val typed = word.toString()
        enAccent = -1
        if (r == null) {
            enItems = listOf("", typed, "")
            enAll = listOf(typed)
            return
        }
        val auto = if (prefs.enAutoCorrect && !noCorrect) r.autoCorrect else null
        val s = r.suggestions
        if (auto != null) {
            enItems = listOf(typed, auto, s.firstOrNull { it != auto } ?: "")
            enAccent = 1
        } else {
            enItems = listOf(s.getOrElse(1) { "" }, s.getOrElse(0) { typed }, s.getOrElse(2) { "" })
        }
        enAll = (listOf(typed) + s).distinct()
    }

    private fun pickEnglish(w: String, explicit: Boolean) {
        val ic = currentInputConnection ?: return
        ic.commitText("$w ", 1)
        if (!noLearning) {
            if (explicit || english.suggest(w).valid) user.learnEnglish(w)
            if (prevWord.isNotEmpty()) user.follow(EnglishPredictor.LANG, prevWord.lowercase(), w)
        }
        word.clear()
        enResult = null
        noCorrect = false
        lastCorrection = null
        lastKeyWasSpace = false
        prevWord = w
        nextWords = if (prefs.enSuggest && !noLearning) english.next(w) else emptyList()
        if (shift == 1) shift = 0
        refreshStrip()
    }

    private fun updateAutoShift() {
        if (mode != Mode.EN || shift == 2) return
        val info = currentInputEditorInfo ?: return
        val ic = currentInputConnection ?: return
        val caps = info.inputType and (InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val newShift = if (prefs.enAutoCaps && caps != 0 && word.isEmpty() && ic.getCursorCapsMode(info.inputType) != 0) 1 else 0
        if (newShift != shift) {
            shift = newShift
            if (viewsReady) keyboardView.invalidate()
        }
    }

    // ---------------- 日本語 ----------------

    private fun onKeyJapanese(key: Key, dir: Int) {
        val ic = currentInputConnection ?: return
        when (key.code) {
            Code.KANA -> {
                val cycle = key.cycle ?: return
                if (dir == Dir.CENTER) {
                    if (prefs.toggleInput && toggleKey === key && selected < 0 && composing.isNotEmpty()) {
                        toggleIndex = (toggleIndex + 1) % cycle.length
                        composing.setCharAt(composing.length - 1, cycle[toggleIndex])
                    } else {
                        commitSelection()
                        composing.append(cycle[0])
                        toggleKey = key
                        toggleIndex = 0
                    }
                } else {
                    commitSelection()
                    composing.append(key.flick?.getOrNull(dir) ?: return)
                    toggleKey = null
                }
                updateComposing()
            }
            Code.TEXT -> {
                var t = (if (dir != Dir.CENTER) key.flick?.getOrNull(dir) else null) ?: key.text ?: return
                if (prefs.fullWidth) t = Kana.toFullWidth(t)
                commitSelection()
                composing.append(t)
                toggleKey = null
                updateComposing()
            }
            Code.DAKUTEN -> {
                if (selected >= 0 || composing.isEmpty()) return
                val next = Kana.nextVariant(composing[composing.length - 1]) ?: return
                composing.setCharAt(composing.length - 1, next)
                toggleKey = null
                updateComposing()
            }
            Code.UNDO -> {
                val k = toggleKey
                when {
                    k != null && selected < 0 && composing.isNotEmpty() -> {
                        val cycle = k.cycle ?: return
                        toggleIndex = (toggleIndex - 1 + cycle.length) % cycle.length
                        composing.setCharAt(composing.length - 1, cycle[toggleIndex])
                        updateComposing()
                    }
                    selected > 0 -> moveSelection(-1)
                    composing.isEmpty() -> undoLastCommit()
                }
            }
            Code.BACKSPACE -> when {
                selected >= 0 || segLen > 0 -> {
                    // 変換をやめて読みに戻す
                    selected = -1
                    segLen = 0
                    updateCandidates()
                    showComposing()
                    refreshStrip()
                }
                composing.isNotEmpty() -> {
                    composing.deleteCharAt(composing.length - 1)
                    toggleKey = null
                    updateComposing()
                }
                else -> {
                    deleteBackward()
                    follows = emptyList()
                    lastJa = null
                    undoCommit = null
                    refreshStrip()
                }
            }
            Code.SPACE, Code.JA_NUMBER -> when {
                composing.isNotEmpty() -> moveSelection(1)
                key.code == Code.JA_NUMBER -> setMode(Mode.JA_NUM)
                else -> {
                    ic.commitText(if (prefs.fullWidth && mode == Mode.JA_NUM) "　" else " ", 1)
                    afterJapaneseSeparator()
                }
            }
            Code.ENTER -> {
                if (composing.isNotEmpty()) {
                    if (selected >= 0) pickCandidate(selected) else commitComposing()
                } else {
                    performEnter()
                    afterJapaneseSeparator()
                }
            }
            Code.LEFT -> when {
                composing.isEmpty() -> moveCursor(KeyEvent.KEYCODE_DPAD_LEFT)
                else -> resegment(-1)
            }
            Code.RIGHT -> when {
                composing.isEmpty() -> moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT)
                toggleKey != null && selected < 0 -> toggleKey = null // 同じキーで次の文字を入れられるようにする
                else -> resegment(1)
            }
            Code.JA_KANA -> setMode(Mode.JA)
            Code.GLOBE -> {
                commitComposing()
                setMode(Mode.EN)
                prefs.lang = "en"
            }
            else -> {}
        }
    }

    private fun afterJapaneseSeparator() {
        lastJa = null
        follows = emptyList()
        undoCommit = null
        refreshStrip()
    }

    /** 入力中の読みが変わった: 変換をやめて候補を作り直す */
    private fun updateComposing() {
        selected = -1
        segLen = 0
        if (composing.isNotEmpty()) {
            follows = emptyList()
            undoCommit = null
        }
        updateCandidates()
        showComposing()
        refreshStrip()
    }

    private fun updateCandidates() {
        val input = composing.toString()
        var list = if (input.isEmpty()) emptyList() else try {
            val conv = converter
            when {
                conv == null -> listOf(Candidate(input, input.length))
                segLen > 0 -> conv.convertSegment(input, segLen)
                else -> conv.convert(input)
            }
        } catch (e: Exception) {
            Log.e(TAG, "変換に失敗", e)
            listOf(Candidate(input, input.length))
        }
        split = SuggestionStrip.AUTO
        if (segLen == 0 && prefs.twoRows) {
            // 1 行目は読み全体の候補、2 行目は先頭の文節の候補
            val whole = list.filter { it.length >= input.length }
            val part = list.filter { it.length < input.length }
            if (whole.isNotEmpty() && part.isNotEmpty()) {
                list = whole + part
                split = whole.size
            }
        }
        candidates = list
    }

    /** 入力中の文字列をエディタに出す。選んでいる候補 (区切り直し中は先頭の区切り) は背景色を付ける */
    private fun showComposing() {
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) {
            ic.setComposingText("", 1)
            ic.finishComposingText()
            return
        }
        val c = candidates.getOrNull(selected)
        if (c == null) {
            ic.setComposingText(composing, 1)
            return
        }
        val head = c.text
        val rest = composing.substring(minOf(c.length, composing.length))
        val sb = SpannableStringBuilder(head).append(rest)
        sb.setSpan(BackgroundColorSpan(COMPOSING_HIGHLIGHT), 0, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(UnderlineSpan(), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ic.setComposingText(sb, 1)
    }

    /** 候補を順に選ぶ (候補・変換キー、↺) */
    private fun moveSelection(delta: Int) {
        if (candidates.isEmpty()) return
        selected = if (selected < 0) 0 else (selected + delta + candidates.size) % candidates.size
        toggleKey = null
        showComposing()
        if (panel == Panel.CANDIDATES) panelView.showCandidates(candidates.map { it.text }, selected)
        if (viewsReady) strip.setSelected(selected)
    }

    /** ‹ › で先頭の区切りを縮める・伸ばす (文節の区切り直し) */
    private fun resegment(delta: Int) {
        val conv = converter ?: return
        val input = composing.toString()
        val n = input.length
        if (n == 0) return
        toggleKey = null
        var len = if (segLen == 0) {
            val first = conv.firstSegmentLength(input)
            if (first >= n) (if (delta < 0) n - 1 else n) else first
        } else {
            segLen + delta
        }
        if (len < 1) len = 1
        segLen = if (len >= n) 0 else len
        updateCandidates()
        selected = if (candidates.isEmpty()) -1 else 0
        showComposing()
        refreshStrip()
    }

    /** 候補を確定し、残りの読みは入力中のまま残す */
    private fun pickCandidate(index: Int) {
        val c = candidates.getOrNull(index) ?: return
        val len = minOf(c.length, composing.length)
        val reading = composing.substring(0, len)
        val rest = composing.substring(len)
        commitJapanese(c.text, reading, c)
        composing.clear()
        toggleKey = null
        selected = -1
        segLen = 0
        if (rest.isNotEmpty()) composing.append(rest)
        updateCandidates()
        showComposing()
        if (composing.isEmpty()) showFollows()
        refreshStrip()
    }

    /** 確定して学習する */
    private fun commitJapanese(text: String, reading: String, c: Candidate?) {
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        if (!noLearning) {
            if (c != null) learn(c, reading)
            lastJa?.let { user.follow(JA, it, text, reading) }
        }
        lastJa = text
        undoCommit = text to reading
    }

    private fun learn(c: Candidate, reading: String) {
        val parts = c.parts
        if (parts.size <= 1) {
            val p = parts.firstOrNull()
            if (p != null) user.learn(p.reading, p.text, p.lid, p.rid) else user.learn(reading, c.text)
            return
        }
        user.learn(reading, c.text, parts.first().lid, parts.last().rid)
        // 文の中の単語も個別に覚える (助詞などのひらがなは除く)
        for (p in parts) if (p.reading.length >= 2 && p.text != p.reading) user.learn(p.reading, p.text, p.lid, p.rid)
    }

    private fun showFollows() {
        val prev = lastJa
        follows = if (prev != null && !noLearning) user.followsFor(JA, prev, 8) else emptyList()
    }

    /** 候補を選んでいる最中に文字を打ったら、その候補を確定する */
    private fun commitSelection() {
        if (selected >= 0) pickCandidate(selected)
    }

    /** 入力中の読みを確定する (候補を選んでいればその候補) */
    private fun commitComposing() {
        if (composing.isEmpty()) return
        if (selected >= 0) {
            pickCandidate(selected)
            if (composing.isEmpty()) return
        }
        val text = composing.toString()
        commitJapanese(text, text, null)
        composing.clear()
        toggleKey = null
        segLen = 0
        updateCandidates()
        showFollows()
        refreshStrip()
    }

    /** ↺: 直前の確定を取り消して読みに戻す */
    private fun undoLastCommit() {
        val (text, reading) = undoCommit ?: return
        val ic = currentInputConnection ?: return
        undoCommit = null
        if (ic.getTextBeforeCursor(text.length, 0)?.toString() != text) return
        ic.deleteSurroundingText(text.length, 0)
        lastJa = null
        composing.setLength(0)
        composing.append(reading)
        updateComposing()
    }

    private fun resetComposing() {
        val ic = currentInputConnection
        if (composing.isNotEmpty() || word.isNotEmpty()) ic?.finishComposingText()
        composing.clear()
        word.clear()
        enResult = null
        toggleKey = null
        selected = -1
        segLen = 0
        candidates = emptyList()
        noCorrect = false
    }

    /** 日本語・英語の入力中の文字をすべて確定する (パネルを開くときなど) */
    private fun commitAll() {
        if (composing.isNotEmpty()) commitComposing()
        if (word.isNotEmpty()) commitWord(false, "")
    }

    // ---------------- 候補バー ----------------

    private fun widthState() = if (mode == Mode.JA) 0 else if (prefs.fullWidth) 2 else 1

    private fun refreshStrip() {
        if (!viewsReady) return
        val more = if (panel == Panel.CANDIDATES) SuggestionStrip.MORE_UP else SuggestionStrip.MORE_NORMAL
        when {
            panel == Panel.PALETTE -> strip.showToolbar(
                widthState(), if (paletteKind == PanelView.KIND_EMOJI) SuggestionStrip.TOOL_EMOJI else SuggestionStrip.TOOL_SYMBOL,
            )
            panel == Panel.EDIT -> strip.showToolbar(widthState(), SuggestionStrip.TOOL_EDIT)
            panel == Panel.TOOLS -> strip.showToolbar(widthState(), SuggestionStrip.TOOL_MORE)
            composing.isNotEmpty() -> strip.showItems(
                candidates.map { it.text }, prefs.twoRows, split, selected, -1, more,
            )
            word.isNotEmpty() && englishOn && prefs.enSuggest -> {
                buildEnglishItems()
                strip.showItems(enItems, false, SuggestionStrip.AUTO, -1, enAccent, more)
            }
            isJapanese && follows.isNotEmpty() -> strip.showItems(
                follows.map { it.text }, false, SuggestionStrip.AUTO, -1, -1, SuggestionStrip.MORE_HIDDEN,
            )
            mode == Mode.EN && nextWords.isNotEmpty() && word.isEmpty() -> strip.showItems(
                listOf(nextWords.getOrElse(1) { "" }, nextWords[0], nextWords.getOrElse(2) { "" }),
                false, SuggestionStrip.AUTO, -1, -1, SuggestionStrip.MORE_HIDDEN,
            )
            (mode == Mode.SYM1 || mode == Mode.SYM2) && word.isEmpty() && prefs.recent(RECENT_SYMBOL_BAR).isNotEmpty() ->
                strip.showItems(prefs.recent(RECENT_SYMBOL_BAR), false, SuggestionStrip.AUTO, -1, -1, SuggestionStrip.MORE_DIM, cells = 6)
            else -> strip.showToolbar(widthState())
        }
    }

    override fun onStripItem(index: Int) {
        batch {
            when {
                composing.isNotEmpty() -> {
                    if (panel == Panel.CANDIDATES) closePanel(refresh = false)
                    pickCandidate(index)
                }
                word.isNotEmpty() -> {
                    val w = enItems.getOrNull(index) ?: return@batch
                    if (w.isEmpty()) return@batch
                    pickEnglish(w, explicit = enAccent >= 0 && index == 0 || w == word.toString())
                }
                isJapanese && follows.isNotEmpty() -> {
                    val f = follows.getOrNull(index) ?: return@batch
                    commitJapanese(f.text, f.reading, null)
                    showFollows()
                    refreshStrip()
                }
                mode == Mode.EN && nextWords.isNotEmpty() -> {
                    val items = listOf(nextWords.getOrElse(1) { "" }, nextWords[0], nextWords.getOrElse(2) { "" })
                    val w = items.getOrNull(index) ?: return@batch
                    if (w.isNotEmpty()) pickEnglish(w, explicit = true)
                }
                mode == Mode.SYM1 || mode == Mode.SYM2 -> {
                    val s = prefs.recent(RECENT_SYMBOL_BAR).getOrNull(index) ?: return@batch
                    typeEnglish(s)
                }
            }
        }
    }

    override fun onStripMore() {
        if (panel == Panel.CANDIDATES) {
            closePanel()
            return
        }
        val items = when {
            composing.isNotEmpty() -> candidates.map { it.text }
            word.isNotEmpty() -> enAll
            else -> return
        }
        showPanel(Panel.CANDIDATES)
        panelView.showCandidates(items, if (composing.isNotEmpty()) selected else -1)
        refreshStrip()
    }

    override fun onTool(tool: Int) {
        batch {
            when (tool) {
                SuggestionStrip.TOOL_EMOJI ->
                    if (panel == Panel.PALETTE && paletteKind == PanelView.KIND_EMOJI) closePanel() else openPalette(PanelView.KIND_EMOJI)
                SuggestionStrip.TOOL_SYMBOL ->
                    if (panel == Panel.PALETTE && paletteKind != PanelView.KIND_EMOJI) closePanel() else openPalette(PanelView.KIND_SYMBOL)
                SuggestionStrip.TOOL_SETTINGS -> openActivity(SettingsActivity::class.java)
                SuggestionStrip.TOOL_WIDTH -> {
                    commitAll()
                    prefs.fullWidth = !prefs.fullWidth
                    refreshStrip()
                }
                SuggestionStrip.TOOL_EDIT -> if (panel == Panel.EDIT) closePanel() else openEdit()
                SuggestionStrip.TOOL_MORE -> if (panel == Panel.TOOLS) closePanel() else {
                    commitAll()
                    showPanel(Panel.TOOLS)
                }
            }
        }
    }

    // ---------------- パネル ----------------

    private fun showPanel(p: Panel) {
        panel = p
        if (!viewsReady) return
        keyboardView.cancelPresses()
        val usesPanelView = p == Panel.CANDIDATES || p == Panel.PALETTE
        panelView.visibility = if (usesPanelView) View.VISIBLE else View.GONE
        keyboardView.visibility = if (usesPanelView) View.GONE else View.VISIBLE
        applyLayout()
        refreshStrip()
    }

    private fun closePanel(refresh: Boolean = true) {
        val was = panel
        panel = Panel.NONE
        selecting = false
        if (!viewsReady) return
        panelView.visibility = View.GONE
        keyboardView.visibility = View.VISIBLE
        if (was == Panel.EDIT || was == Panel.TOOLS) applyLayout()
        if (refresh) refreshStrip()
    }

    private fun openPalette(kind: Int) {
        commitAll()
        paletteKind = kind
        showPanel(Panel.PALETTE)
        val groups = paletteGroups(kind)
        val start = if (groups.firstOrNull()?.items.isNullOrEmpty()) 1 else 0
        panelView.showPalette(kind, groups, start, if (isJapanese) "あいう" else "ABC")
        refreshStrip()
    }

    private fun paletteGroups(kind: Int): List<PaletteGroup> {
        val base = paletteCache.getOrPut(kind) {
            val file = when (kind) {
                PanelView.KIND_EMOJI -> "emoji.tsv"
                PanelView.KIND_KAOMOJI -> "kaomoji.tsv"
                else -> "symbols.tsv"
            }
            val parsed = try {
                Assets.parsePalette(assets.open(file).bufferedReader().use { it.readText() })
            } catch (e: Exception) {
                Log.e(TAG, "$file を読み込めません", e)
                emptyList()
            }
            parsed.map { (name, items) ->
                val shown = if (kind == PanelView.KIND_EMOJI) items.filter { Glyphs.canShow(it) } else items
                PaletteGroup(tabLabel(kind, name, shown), shown)
            }.filter { it.items.isNotEmpty() }
        }
        val recent = prefs.recent(recentKey(kind))
        return listOf(PaletteGroup("最近", recent, Icons.CLOCK)) + base
    }

    private fun tabLabel(kind: Int, name: String, items: List<String>): String = when (kind) {
        PanelView.KIND_EMOJI -> EMOJI_TABS[name] ?: items.firstOrNull() ?: name
        PanelView.KIND_KAOMOJI -> KAOMOJI_TABS[name] ?: name
        else -> SYMBOL_TABS[name] ?: name
    }

    private fun recentKey(kind: Int) = when (kind) {
        PanelView.KIND_EMOJI -> "emoji"
        PanelView.KIND_KAOMOJI -> "kaomoji"
        else -> "symbol"
    }

    override fun onPanelItem(kind: Int, text: String) {
        batch {
            currentInputConnection?.commitText(text, 1)
            prefs.addRecent(recentKey(kind), text)
            lastJa = null
            prevWord = ""
            undoCommit = null
            lastCorrection = null
        }
    }

    override fun onPanelCandidate(index: Int) {
        batch {
            closePanel(refresh = false)
            when {
                composing.isNotEmpty() -> pickCandidate(index)
                word.isNotEmpty() -> enAll.getOrNull(index)?.let { pickEnglish(it, explicit = true) }
            }
            refreshStrip()
        }
    }

    override fun onPanelBackspace() {
        batch { deleteBackward() }
    }

    override fun onPanelClose() {
        closePanel()
    }

    override fun onPanelKind(kind: Int) {
        openPalette(kind)
    }

    private fun openEdit() {
        commitAll()
        selecting = false
        showPanel(Panel.EDIT)
    }

    private fun editAction(action: String) {
        val ic = currentInputConnection ?: return
        val meta = if (selecting) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        when (action) {
            "left" -> sendKey(KeyEvent.KEYCODE_DPAD_LEFT, meta)
            "right" -> sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, meta)
            "up" -> sendKey(KeyEvent.KEYCODE_DPAD_UP, meta)
            "down" -> sendKey(KeyEvent.KEYCODE_DPAD_DOWN, meta)
            "home" -> sendKey(KeyEvent.KEYCODE_MOVE_HOME, meta)
            "end" -> sendKey(KeyEvent.KEYCODE_MOVE_END, meta)
            "top" -> sendKey(KeyEvent.KEYCODE_MOVE_HOME, meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            "bottom" -> sendKey(KeyEvent.KEYCODE_MOVE_END, meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
            "select" -> selecting = !selecting
            "all" -> {
                ic.performContextMenuAction(android.R.id.selectAll)
                selecting = true
            }
            "copy" -> {
                ic.performContextMenuAction(android.R.id.copy)
                selecting = false
            }
            "cut" -> {
                ic.performContextMenuAction(android.R.id.cut)
                selecting = false
            }
            "paste" -> {
                ic.performContextMenuAction(android.R.id.paste)
                selecting = false
            }
        }
    }

    private fun sendKey(code: Int, meta: Int) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun toolAction(action: String) {
        when (action) {
            "emoji" -> openPalette(PanelView.KIND_EMOJI)
            "kaomoji" -> openPalette(PanelView.KIND_KAOMOJI)
            "symbol" -> openPalette(PanelView.KIND_SYMBOL)
            "edit" -> openEdit()
            "register" -> {
                val selectedText = currentInputConnection?.getSelectedText(0)?.toString()?.trim().orEmpty()
                openActivity(UserDictionaryActivity::class.java) {
                    if (selectedText.isNotEmpty() && selectedText.length <= 64) putExtra(UserDictionaryActivity.EXTRA_WORD, selectedText)
                }
            }
            "dict" -> openActivity(UserDictionaryActivity::class.java)
            "settings" -> openActivity(SettingsActivity::class.java)
            "switch" -> {
                closePanel()
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
        }
    }

    private fun openActivity(cls: Class<*>, extras: Intent.() -> Unit = {}) {
        commitAll()
        closePanel()
        try {
            startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(extras))
            requestHideSelf(0)
        } catch (e: Exception) {
            Log.e(TAG, "画面を開けません", e)
        }
    }

    // ---------------- 共通 ----------------

    private fun setMode(m: Mode) {
        if (m == mode) return
        if (isJapanese && m != Mode.JA && m != Mode.JA_NUM) commitComposing()
        if (!isJapanese && (m == Mode.JA || m == Mode.JA_NUM)) commitWord(false, "")
        mode = m
        if (m != Mode.EN) shift = 0
        applyLayout()
        updateAutoShift()
        refreshStrip()
    }

    private fun moveCursor(code: Int) {
        sendDownUpKeyEvents(code)
        follows = emptyList()
        nextWords = emptyList()
        lastJa = null
        prevWord = ""
        refreshStrip()
    }

    private fun deleteBackward() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (sel.isNullOrEmpty()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        } else {
            ic.commitText("", 1)
        }
    }

    private fun performEnter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val opts = info?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        if (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    companion object {
        private const val TAG = "S6Keyboard"
        private const val JA = "ja"
        /** これより後のカーソル移動は自分の入力によらないものとみなす */
        private const val EXTERNAL_MOVE_MS = 500L
        private const val COMPOSING_HIGHLIGHT = 0x664A90E2
        /** 記号キーボードの候補バーに出す最近の記号 */
        private const val RECENT_SYMBOL_BAR = "symbar"

        private val EMOJI_TABS = mapOf(
            "Smileys & Emotion" to "😀",
            "People & Body" to "👋",
            "Animals & Nature" to "🐻",
            "Food & Drink" to "🍔",
            "Travel & Places" to "🚗",
            "Activities" to "⚽",
            "Objects" to "💡",
            "Symbols" to "🔣",
            "Flags" to "🏳",
        )
        private val KAOMOJI_TABS = mapOf(
            "SMILE" to "笑顔",
            "SADNESS" to "悲しい",
            "SWEAT" to "汗",
            "DISPLEASURE" to "怒り",
            "SURPRISE" to "驚き",
            "OTHER" to "その他",
        )
        private val SYMBOL_TABS = mapOf(
            "GENERAL" to "一般",
            "ARROW" to "矢印",
            "MATH" to "数学",
            "PARENTHESIS" to "括弧",
            "HALF" to "半角",
        )
    }
}
