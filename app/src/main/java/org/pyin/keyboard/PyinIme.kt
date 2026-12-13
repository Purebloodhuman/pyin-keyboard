package org.pyin.keyboard

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.util.TypedValue
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class PyinIme : InputMethodService() {
    private val composition = BurmeseComposition()
    private var burmese = true
    private var shift = false
    private var symbolPage = 0
    private val symbols get() = symbolPage != 0
    private var capsLock = false
    private var lastShiftTap = 0L
    private var manualEnglishShift = false
    private val ui = Handler(android.os.Looper.getMainLooper())
    private val preferences by lazy { getSharedPreferences("keyboard", MODE_PRIVATE) }
    private var keyPopup: PopupWindow? = null
    private var catalog: KeyboardCatalog? = null
    private var suggestionRow: LinearLayout? = null
    private var toolbarPalette: Palette? = null
    private var emojiSearch = false
    private var emojiPrefix = ""
    private val emojiComposition = BurmeseComposition()
    private var root: LinearLayout? = null
    private var navigationBackdrop: View? = null
    private var selectionStart = -1
    private var selectionEnd = -1
    private var composingEnd = -1
    private var compositionNeedsCheck = false
    private val worker = Executors.newSingleThreadExecutor()
    private var recording: OfflineSpeech.Capture? = null
    private var insertionAnchor: Anchor? = null
    private var pendingTranscript: String? = null
    private var status = " "
    private var processing = false
    private var translationWork: AtomicBoolean? = null
    private var translationReview: TranslationReview? = null
    private var translationUndo: TranslationUndo? = null

    // Bounded context is held only for the duration of a dictation request.
    private data class Anchor(val start: Int, val end: Int, val before: String, val after: String)
    private data class TranslationReview(val draft: String, val completeDraft: Boolean, val output: String)
    private data class TranslationUndo(val before: String, val after: String)

    override fun onEvaluateFullscreenMode() = false
    override fun onEvaluateInputViewShown() = true

    override fun onCreate() {
        super.onCreate()
        configureNavigationWindow()
        worker.execute {
            val data = runCatching { KeyboardCatalog(assets) }.getOrNull()
            ui.post {
                catalog = data
                refreshSuggestions()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun configureNavigationWindow() {
        val imeWindow = window?.window ?: return
        imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        imeWindow.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        if (Build.VERSION.SDK_INT >= 29) imeWindow.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 28) imeWindow.navigationBarDividerColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 35) {
            // Draw only behind the navigation controls. The editor stays visible above the IME.
            imeWindow.navigationBarColor = Color.TRANSPARENT
            val decor = imeWindow.decorView as? FrameLayout ?: return
            val backdrop = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            decor.addView(backdrop, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM))
            navigationBackdrop = backdrop
        }
    }

    @Suppress("DEPRECATION")
    private fun applyNavigationTheme(palette: Palette, dark: Boolean) {
        val imeWindow = window?.window ?: return
        val color = palette.surface.toInt()
        if (Build.VERSION.SDK_INT >= 35) {
            navigationBackdrop?.setBackgroundColor(color)
        } else {
            imeWindow.navigationBarColor = color
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val lightIconsFlag = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            imeWindow.insetsController?.setSystemBarsAppearance(if (dark) 0 else lightIconsFlag, lightIconsFlag)
        } else {
            val decor = imeWindow.decorView
            val flag = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val visibility = decor.systemUiVisibility and flag.inv()
            decor.systemUiVisibility = if (dark) visibility else visibility or flag
        }
    }

    override fun onCreateInputView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        root = this
        setPadding(dp(2), dp(4), dp(2), dp(4))
        setOnApplyWindowInsetsListener { view, insets ->
            view.post { keepKeysAboveNavigation(view) }
            insets
        }
        addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.post { keepKeysAboveNavigation(view) }
        }
        render()
    }

    @Suppress("DEPRECATION")
    private fun keepKeysAboveNavigation(view: View) {
        val display = view.display ?: return
        if (view.height == 0) return
        val displaySize = Point().also { display.getRealSize(it) }
        val location = IntArray(2).also { view.getLocationOnScreen(it) }
        val spaceBelowView = (displaySize.y - location[1] - view.height).coerceAtLeast(0)
        val insets = view.rootWindowInsets
        val bottomInset: Int
        val hasSideNavigation: Boolean
        if (Build.VERSION.SDK_INT >= 30 && insets != null) {
            val types = if (Build.VERSION.SDK_INT >= 35) {
                WindowInsets.Type.navigationBars() or WindowInsets.Type.captionBar()
            } else {
                WindowInsets.Type.navigationBars()
            }
            val bars = insets.getInsetsIgnoringVisibility(types)
            bottomInset = bars.bottom
            hasSideNavigation = bars.left > 0 || bars.right > 0
        } else {
            bottomInset = insets?.stableInsetBottom ?: 0
            hasSideNavigation = (insets?.stableInsetLeft ?: 0) > 0 || (insets?.stableInsetRight ?: 0) > 0
        }
        // Some phones draw the IME controls over a taller region than the reported inset.
        val navigationHeight = if (bottomInset > 0 || !hasSideNavigation) {
            maxOf(bottomInset, dp(56))
        } else {
            0
        }
        val bottomPadding = dp(4) + (navigationHeight - spaceBelowView).coerceAtLeast(0)
        if (view.paddingBottom != bottomPadding) view.setPadding(dp(2), dp(4), dp(2), bottomPadding)
        val backdrop = navigationBackdrop
        if (backdrop != null && backdrop.layoutParams.height != navigationHeight) {
            backdrop.layoutParams = backdrop.layoutParams.apply { height = navigationHeight }
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        clearTranslation()
        discardDictation()
        clearEmoji()
        composition.clear()
        composingEnd = -1
        compositionNeedsCheck = false
        selectionStart = attribute?.initialSelStart ?: -1
        selectionEnd = attribute?.initialSelEnd ?: -1
        shift = false
        capsLock = false
        lastShiftTap = 0
        manualEnglishShift = false
        symbolPage = if (attribute?.inputType?.and(InputType.TYPE_MASK_CLASS) in
            listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) 1 else 0
        if (!burmese && !symbols) shift = automaticEnglishShift()
        render()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        clearTranslation()
        discardDictation()
        finishComposition()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowHidden() {
        keyPopup?.dismiss()
        clearTranslation()
        discardDictation()
        super.onWindowHidden()
    }

    override fun onFinishInput() {
        clearTranslation()
        discardDictation()
        composition.clear()
        composingEnd = -1
        compositionNeedsCheck = false
        super.onFinishInput()
    }

    override fun onDestroy() {
        clearTranslation()
        discardDictation()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) insertionAnchor = null
        selectionStart = newSelStart
        selectionEnd = newSelEnd
        refreshSuggestions()
        if (composition.text.isEmpty()) return
        // Updates for earlier taps can arrive after the next composing span is in place.
        if (newSelStart != newSelEnd || candidatesEnd != newSelEnd || composingEnd != newSelEnd) {
            compositionNeedsCheck = true
        }
    }

    private fun readSelection(input: InputConnection): Pair<Int, Int>? {
        if (Build.VERSION.SDK_INT >= 31) {
            val surrounding = input.getSurroundingText(0, 0, 0)
            if (surrounding != null && surrounding.offset >= 0 &&
                surrounding.selectionStart >= 0 && surrounding.selectionEnd >= 0) {
                return (surrounding.offset + surrounding.selectionStart) to
                    (surrounding.offset + surrounding.selectionEnd)
            }
        }
        val extracted = input.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 64 }, 0)
        if (extracted == null || extracted.startOffset < 0 ||
            extracted.selectionStart < 0 || extracted.selectionEnd < 0) return null
        return (extracted.startOffset + extracted.selectionStart) to
            (extracted.startOffset + extracted.selectionEnd)
    }

    private fun verifyComposition(input: InputConnection) {
        if (!compositionNeedsCheck || composition.text.isEmpty()) return
        val (start, end) = readSelection(input) ?: (selectionStart to selectionEnd)
        val length = composition.text.length
        // Restore only the owned suffix at its original caret. Never rewrite a different position.
        if (start != end || end < length || (composingEnd >= 0 && composingEnd != end) ||
            input.getTextBeforeCursor(length, 0)?.toString() != composition.text ||
            !input.setComposingRegion(end - length, end)) {
            finishComposition()
            return
        }
        composingEnd = end
        compositionNeedsCheck = false
    }

    private fun finishComposition() {
        if (composition.text.isNotEmpty()) currentInputConnection?.finishComposingText()
        composition.clear()
        composingEnd = -1
        compositionNeedsCheck = false
    }

    private fun type(value: String) {
        if (emojiSearch) {
            typeEmojiQuery(value)
            return
        }
        val input = currentInputConnection ?: return
        insertionAnchor = null
        clearEditingMessage()
        if (!burmese || symbols || !BurmeseComposition.accepts(value)) {
            finishComposition()
            input.commitText(value, 1)
        } else {
            verifyComposition(input)
            if (composition.startsNewSegment(value)) finishComposition()
            val previousLength = composition.text.length
            val start = if (previousLength == 0) {
                readSelection(input)?.let { minOf(it.first, it.second) } ?: minOf(selectionStart, selectionEnd)
            } else if (composingEnd >= 0) {
                composingEnd - previousLength
            } else {
                -1
            }
            composition.append(value)
            if (!input.setComposingText(composition.text, 1)) {
                finishComposition()
                input.commitText(value, 1)
            } else {
                composingEnd = if (start >= 0) start + composition.text.length else -1
            }
        }
        updateShiftAfterTyping()
        refreshSuggestions()
    }

    private fun automaticEnglishShift(): Boolean {
        val mode = (currentInputEditorInfo?.inputType ?: 0) and
            (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        return mode != 0 && (currentInputConnection?.getCursorCapsMode(mode) ?: 0) and mode != 0
    }

    private fun updateShiftAfterTyping() {
        lastShiftTap = 0
        manualEnglishShift = false
        if (burmese || capsLock || symbols || emojiSearch) return
        val next = automaticEnglishShift()
        if (next != shift) {
            shift = next
            render()
        }
    }

    private fun erase() {
        if (emojiSearch) {
            if (emojiComposition.text.isNotEmpty()) emojiComposition.backspace()
            else if (emojiPrefix.isNotEmpty()) emojiPrefix = emojiPrefix.dropLast(1)
            refreshSuggestions()
            return
        }
        val input = currentInputConnection ?: return
        insertionAnchor = null
        verifyComposition(input)
        if (!input.getSelectedText(0).isNullOrEmpty()) {
            finishComposition()
            input.commitText("", 1)
        } else if (composition.text.isNotEmpty()) {
            composition.backspace()
            if (!input.setComposingText(composition.text, 1) || composition.text.isEmpty()) {
                input.finishComposingText()
                finishComposition()
            } else if (composingEnd >= 0) {
                composingEnd--
            }
        } else {
            if (!input.deleteSurroundingTextInCodePoints(1, 0)) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
        }
        refreshSuggestions()
    }

    private fun enter() {
        if (emojiSearch) {
            catalog?.emoji(emojiPrefix + emojiComposition.text)?.firstOrNull()?.let(::insertEmoji)
            return
        }
        insertionAnchor = null
        finishComposition()
        if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
    }

    private fun allowsDictation(): Boolean = allowsTextTools()

    private fun allowsTextTools(): Boolean {
        val field = currentInputEditorInfo ?: return false
        val type = field.inputType
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return type and InputType.TYPE_MASK_VARIATION !in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        ) && field.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
    }

    private fun anchor(input: InputConnection): Anchor? {
        val extracted = input.getExtractedText(ExtractedTextRequest().apply {
            hintMaxChars = 160
            hintMaxLines = 4
        }, 0) ?: return null
        if (extracted.selectionStart < 0 || extracted.selectionStart != extracted.selectionEnd) return null
        val before = input.getTextBeforeCursor(64, 0)?.toString() ?: return null
        val after = input.getTextAfterCursor(64, 0)?.toString() ?: return null
        return Anchor(extracted.startOffset + extracted.selectionStart,
            extracted.startOffset + extracted.selectionEnd, before, after)
    }

    private fun discardDictation() {
        recording?.cancel?.set(true)
        recording = null
        insertionAnchor = null
        pendingTranscript = null
        processing = false
        status = " "
        render()
    }

    private fun dictate() {
        if (!allowsDictation()) return
        recording?.let { it.stop.set(true); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, StudioActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            return
        }
        val input = currentInputConnection ?: return
        finishComposition()
        insertionAnchor = anchor(input)
        pendingTranscript = null
        val request = OfflineSpeech.Capture()
        recording = request
        status = "Listening for Burmese…"
        render()
        worker.execute {
            val result = runCatching {
                OfflineSpeech(applicationContext).recognize(request) {
                    mainExecutorCompat {
                        if (recording === request) {
                            processing = true
                            status = "Transcribing…"
                            render()
                        }
                    }
                }
            }
            mainExecutorCompat {
                if (recording === request) deliver(result)
            }
        }
    }

    private fun mainExecutorCompat(block: () -> Unit) {
        android.os.Handler(mainLooper).post { block() }
    }

    private fun deliver(result: Result<String?>) {
        recording = null
        processing = false
        val transcript = result.getOrNull()
        val input = currentInputConnection
        val original = insertionAnchor
        insertionAnchor = null
        status = when {
            result.isFailure -> "Dictation couldn’t finish. Try again."
            transcript.isNullOrBlank() -> "No speech detected. Try again."
            input != null && original != null && original == anchor(input) && input.commitText(transcript, 1) ->
                " "
            else -> {
                pendingTranscript = transcript
                "Transcript ready"
            }
        }
        render()
    }

    private fun clearTranslation() {
        translationWork?.set(true)
        translationWork = null
        translationReview = null
        translationUndo = null
    }

    private fun clearEditingMessage() {
        if (status.isBlank() || recording != null || pendingTranscript != null ||
            translationWork != null || translationReview != null) return
        status = " "
        render()
    }

    private fun fullDraft(input: InputConnection): String? {
        val limit = 4096
        val extracted = input.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = limit }, 0)
            ?: return null
        if (extracted.startOffset != 0 || extracted.partialStartOffset >= 0) return null
        val text = extracted.text?.toString() ?: return null
        if (text.length >= limit || extracted.selectionStart !in 0..text.length ||
            extracted.selectionEnd !in extracted.selectionStart..text.length) return null
        val before = input.getTextBeforeCursor(limit, 0)?.toString() ?: return null
        val after = input.getTextAfterCursor(limit, 0)?.toString() ?: return null
        val selected = input.getSelectedText(0)?.toString().orEmpty()
        return text.takeIf { before + selected + after == it && before.length == extracted.selectionStart &&
            before.length + selected.length == extracted.selectionEnd }
    }

    private fun translateDraft() {
        if (translationWork != null || recording != null) return
        val input = currentInputConnection ?: return
        val engine = OfflineTranslation(applicationContext)
        if (!engine.ready) {
            startActivity(Intent(this, StudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        finishComposition()
        val full = fullDraft(input)
        val selected = input.getSelectedText(0)?.toString().orEmpty()
        val draft = selected.ifEmpty { full.orEmpty() }
        if (draft.isBlank() || draft.length > OfflineTranslation.maxDraftChars) {
            status = "Select a short Burmese passage."
            render()
            return
        }
        translationReview = null
        val request = AtomicBoolean()
        translationWork = request
        status = "Translating…"
        render()
        worker.execute {
            val output = runCatching { engine.translate(draft, request) }.getOrNull()
            ui.post {
                if (translationWork !== request) return@post
                translationWork = null
                if (output.isNullOrBlank()) {
                    status = "Translation failed. Try a shorter passage."
                } else {
                    translationReview = TranslationReview(draft, selected.isEmpty() || selected == full, output)
                    status = "Translation ready"
                }
                render()
            }
        }
    }

    private fun showTranslation(anchor: View, palette: Palette, review: TranslationReview) {
        keyPopup?.dismiss()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.surface.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val output = TextView(this).apply {
            text = review.output
            textSize = 17f
            setTextColor(palette.ink.toInt())
        }
        val preview = ScrollView(this).apply { addView(output) }
        panel.addView(preview, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104)))
        val actions = row(panel, 48)
        key(actions, "Copy", "Copy translation", palette) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText("Translation", review.output))
            keyPopup?.dismiss()
        }
        if (review.completeDraft && currentInputConnection?.let(::fullDraft) == review.draft) {
            key(actions, "Add below", "Add translation below draft", palette, 1.4f) {
                editTranslation(review, append = true)
            }
            key(actions, "Replace", "Replace draft with translation", palette, 1.2f) {
                editTranslation(review, append = false)
            }
        }
        key(actions, "Close", "Close translation review", palette) {
            keyPopup?.dismiss()
            translationReview = null
            status = " "
            render()
        }
        val panelWidth = minOf(resources.displayMetrics.widthPixels - dp(16), dp(420))
        val popup = PopupWindow(panel, panelWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.surface.toInt()))
            elevation = dp(6).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        keyPopup = popup
        val position = IntArray(2).also(anchor::getLocationOnScreen)
        val left = (resources.displayMetrics.widthPixels - panelWidth) / 2
        popup.showAsDropDown(anchor, left - position[0], -anchor.height - dp(168), Gravity.LEFT)
    }

    private fun replaceVerifiedDraft(input: InputConnection, before: String, after: String): Boolean {
        finishComposition()
        input.beginBatchEdit()
        return try {
            fullDraft(input) == before && input.setSelection(0, before.length) &&
                input.getSelectedText(0)?.toString() == before && input.commitText(after, 1)
        } finally {
            input.endBatchEdit()
        }
    }

    private fun editTranslation(review: TranslationReview, append: Boolean) {
        keyPopup?.dismiss()
        val input = currentInputConnection ?: return
        val updated = if (append) review.draft + "\n" + review.output else review.output
        if (review.completeDraft && replaceVerifiedDraft(input, review.draft, updated)) {
            translationUndo = TranslationUndo(review.draft, updated)
            translationReview = null
            status = " "
        } else {
            status = "Draft changed. Review the translation to copy it."
        }
        render()
    }

    private fun render() {
        val surface = root ?: return
        surface.removeAllViews()
        val dark = isDark()
        val palette = currentTheme().palette(dark)
        surface.setBackgroundColor(palette.surface.toInt())
        applyNavigationTheme(palette, dark)
        renderToolbar(surface, palette)
        val numberRow = preferences.getBoolean("number_row", false)
        val rows = if (symbols) KeyboardLayout.symbols(burmese, symbolPage == 2)
            else KeyboardLayout.letters(burmese, shift, numberRow)
        if (numberRow && !symbols) {
            val numbers = row(surface, typingRowHeight())
            val digits = when {
                burmese -> KeyboardLayout.burmeseDigits
                shift && manualEnglishShift && !capsLock -> "!@#\$%^&*()".map(Char::toString)
                else -> KeyboardLayout.asciiDigits
            }
            digits.forEachIndexed { index, digit ->
                val choices = if (burmese) listOf(KeyboardLayout.asciiDigits[index]) else emptyList()
                letter(numbers, digit, palette, choices)
            }
        }
        for ((index, values) in rows.withIndex()) {
            val keys = row(surface, typingRowHeight())
            if (!burmese && !symbols && index == 1) {
                val inset = (resources.displayMetrics.widthPixels * 0.05f).toInt()
                keys.setPadding(inset, 0, inset, 0)
            }
            if (index == rows.lastIndex) {
                if (symbols) {
                    key(keys, if (symbolPage == 1) "÷×" else digitsLabel(), "Switch symbol page", palette, 1f, true) {
                        symbolPage = if (symbolPage == 1) 2 else 1
                        render()
                    }
                } else {
                    val label = if (capsLock) "Caps lock on" else if (shift) "Shift on" else "Shift off"
                    val icon = when {
                        capsLock -> R.drawable.ic_keyboard_caps_lock
                        shift -> R.drawable.ic_keyboard_shift_on
                        else -> R.drawable.ic_keyboard_shift
                    }
                    iconKey(keys, icon, label, palette, action = ::toggleShift)
                }
            }
            values.forEachIndexed { column, raw ->
                val value = if (!burmese && shift && !symbols) raw.uppercase() else raw
                val choices = if (symbols) emptyList() else KeyboardLayout.alternatives(burmese, shift, index, column)
                letter(keys, value, palette, choices)
            }
            if (index == rows.lastIndex) {
                val delete = key(keys, "⌫", "Backspace", palette, 1f, true, ::erase)
                enableRepeatDelete(delete)
            }
        }
        renderBottom(surface, palette)
    }

    private fun renderToolbar(surface: LinearLayout, palette: Palette) {
        suggestionRow = null
        toolbarPalette = palette
        val toolbar = row(surface, 44)
        if (emojiSearch) {
            key(toolbar, "‹", "Close emoji search", palette, 1f, true) {
                clearEmoji()
                render()
            }
            val holder = LinearLayout(this)
            toolbar.addView(holder, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 7f))
            suggestionRow = holder
            refreshSuggestions()
            return
        }
        toolbarIcon(toolbar, R.drawable.ic_keyboard_menu, "Keyboard menu", palette) { showMenu(it, palette) }
        val transcript = pendingTranscript
        if (transcript != null) {
            key(toolbar, "Insert", "Insert transcript", palette, 2f, true) {
                finishComposition()
                if (currentInputConnection?.commitText(transcript, 1) == true) discardDictation()
            }
            key(toolbar, "Clear", "Discard transcript", palette, 1.4f, false, ::discardDictation)
        } else {
            if (status.isBlank()) {
                val suggestions = LinearLayout(this)
                toolbar.addView(suggestions, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 4.8f))
                suggestionRow = suggestions
                refreshSuggestions()
            } else {
                key(toolbar, status, status, palette, 4.8f, false, null)
            }
            val review = translationReview
            val undo = translationUndo
            if (translationWork == null && recording == null && allowsTextTools()) {
                when {
                    review != null -> {
                        val button = key(toolbar, "Review", "Review translation", palette, 1.7f, true) {}
                        button.setOnClickListener { showTranslation(button, palette, review) }
                    }
                    undo != null -> key(toolbar, "Undo", "Undo translation edit", palette, 1.4f, true) {
                        val restored = currentInputConnection?.let {
                            replaceVerifiedDraft(it, undo.after, undo.before)
                        } == true
                        translationUndo = null
                        status = if (restored) " " else "Draft changed. Undo unavailable."
                        render()
                    }
                    else -> toolbarIcon(toolbar, R.drawable.ic_keyboard_translate, "Translate Burmese to English", palette) {
                        translateDraft()
                    }
                }
            }
            if (allowsDictation() && translationWork == null) {
                val listening = recording != null && !processing
                val icon = if (listening) R.drawable.ic_keyboard_stop else R.drawable.ic_keyboard_mic
                val description = when {
                    listening -> "Stop dictation"
                    processing -> "Transcribing speech"
                    else -> "Dictate"
                }
                toolbarIcon(toolbar, icon, description, palette, enabled = !processing) { dictate() }
            }
        }
    }

    private fun renderBottom(surface: LinearLayout, palette: Palette) {
        val bottom = row(surface, if (isLandscape()) 36 else 47)
        key(bottom, if (symbols) if (burmese) "ကခ" else "abc" else digitsLabel(),
            if (symbols) "Letters" else "Numbers and symbols", palette, 1.57f, true) {
            finishComposition()
            symbolPage = if (symbols) 0 else 1
            shift = !symbols && !burmese && automaticEnglishShift()
            capsLock = false
            manualEnglishShift = false
            lastShiftTap = 0
            render()
        }
        val comma = when {
            symbolPage == 2 -> "≤"
            burmese && !symbols -> "၊"
            else -> ","
        }
        val commaKey = key(bottom, comma, "Comma", palette) { type(comma) }
        if (!symbols && !emojiSearch) commaKey.setOnLongClickListener {
            openEmoji()
            true
        }
        key(bottom, if (burmese) "abc" else "ကခ", if (burmese) "Switch to English" else "Switch to Burmese",
            palette, 1f, true, ::switchLanguage)
        val space = key(bottom, if (emojiSearch) "Emoji search" else if (burmese) "မြန်မာ" else "English",
            "Space", palette, 4.50f) { type(" ") }
        enableSpaceGestures(space)
        val period = when {
            symbolPage == 2 -> "≥"
            burmese && !symbols -> "။"
            else -> "."
        }
        val punctuation = key(bottom, period, "Period", palette) { type(period) }
        if (!symbols) enableAlternatives(punctuation, palette, period, KeyboardLayout.periodChoices(burmese))
        iconKey(bottom, R.drawable.ic_keyboard_return, "Return", palette, 1.57f, ::enter)
    }

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun typingRowHeight() = if (isLandscape()) 36 else 45

    private fun isDark() =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun digitsLabel() = if (burmese) "?၁၂၃" else "?123"

    private fun switchLanguage() {
        finishComposition()
        flushEmojiComposition()
        burmese = !burmese
        symbolPage = 0
        shift = !burmese && !emojiSearch && automaticEnglishShift()
        capsLock = false
        manualEnglishShift = false
        lastShiftTap = 0
        render()
    }

    private fun toggleShift() {
        val now = SystemClock.uptimeMillis()
        if (!burmese) manualEnglishShift = true
        if (burmese) {
            shift = !shift
        } else if (capsLock) {
            capsLock = false
            shift = false
            lastShiftTap = 0
        } else if (lastShiftTap > 0 && now - lastShiftTap <= ViewConfiguration.getDoubleTapTimeout()) {
            capsLock = true
            shift = true
            lastShiftTap = 0
        } else {
            shift = !shift
            lastShiftTap = now
        }
        render()
    }

    private fun letter(row: LinearLayout, value: String, palette: Palette, choices: List<String>) {
        val face = if (value.first() in '\u102B'..'\u103E') "◌$value" else value
        val view = key(row, face, face, palette) { type(value) }
        if (choices.isNotEmpty()) enableAlternatives(view, palette, value, choices)
    }

    private fun showMenu(anchor: View, palette: Palette) {
        val enabled = preferences.getBoolean("number_row", false)
        val options = buildList {
            add("Emoji")
            add(if (enabled) "Hide number row" else "Show number row")
            add("Keyboard colors")
            if (allowsTextTools()) add("Translate draft")
            add("Setup")
        }
        showChoices(anchor, palette, options) { option ->
            when (option) {
                "Emoji" -> openEmoji()
                "Keyboard colors" -> showThemeChoices(anchor, palette)
                "Translate draft" -> translateDraft()
                "Setup" -> startActivity(Intent(this, StudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else -> {
                    preferences.edit().putBoolean("number_row", !enabled).apply()
                    render()
                }
            }
        }
    }

    private fun currentTheme(): KeyboardTheme =
        KeyboardTheme.entries.firstOrNull { it.name == preferences.getString("keyboard_theme", null) }
            ?: KeyboardTheme.FOREST

    private fun showThemeChoices(anchor: View, palette: Palette) {
        val active = currentTheme()
        val choices = KeyboardTheme.entries.associateBy {
            if (it == active) "${it.title} (selected)" else it.title
        }
        val previews = choices.mapValues { (_, theme) -> theme.palette(isDark()) }
        showChoices(anchor, palette, choices.keys.toList(), previews = previews) { choice ->
            preferences.edit().putString("keyboard_theme", choices.getValue(choice).name).apply()
            render()
        }
    }

    private fun refreshSuggestions() {
        val row = suggestionRow ?: return
        val palette = toolbarPalette ?: return
        row.removeAllViews()
        if (emojiSearch) {
            val query = emojiPrefix + emojiComposition.text
            key(row, query.ifBlank { "Search emoji" }, "Emoji search: $query", palette, 1.3f, false, null)
            val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            row.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f))
            val results = LinearLayout(this)
            scroll.addView(results, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val matches = catalog?.emoji(query).orEmpty()
            if (matches.isEmpty()) {
                results.addView(TextView(this).apply {
                    text = if (catalog == null) "Loading emoji…" else "No matches"
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(palette.ink.toInt())
                }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            matches.forEach { emoji ->
                val tile = key(results, emoji.glyph, emoji.label, palette) { insertEmoji(emoji) }
                tile.layoutParams = LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.MATCH_PARENT)
            }
            return
        }
        val input = currentInputConnection ?: return
        if (symbols || !allowsTextTools()) return
        val before = input.getTextBeforeCursor(48, 0)?.toString() ?: return
        val suggestions = catalog?.suggestions(before, burmese).orEmpty()
        suggestions.forEach { suggestion ->
            key(row, suggestion.value, suggestion.value, palette) {
                if (!input.getSelectedText(0).isNullOrEmpty() ||
                    input.getTextBeforeCursor(48, 0)?.toString() != before) return@key
                input.beginBatchEdit()
                try {
                    finishComposition()
                    if (suggestion.replaces.isEmpty() || input.deleteSurroundingText(suggestion.replaces.length, 0)) {
                        input.commitText(suggestion.value + if (burmese) "" else " ", 1)
                    }
                } finally { input.endBatchEdit() }
                refreshSuggestions()
            }
        }
    }

    private fun openEmoji() {
        finishComposition()
        emojiSearch = true
        symbolPage = 0
        render()
    }

    private fun clearEmoji() {
        emojiSearch = false
        emojiPrefix = ""
        emojiComposition.clear()
    }

    private fun flushEmojiComposition() {
        emojiPrefix += emojiComposition.text
        emojiComposition.clear()
    }

    private fun typeEmojiQuery(value: String) {
        if (burmese && !symbols && BurmeseComposition.accepts(value)) {
            if (emojiComposition.startsNewSegment(value)) flushEmojiComposition()
            emojiComposition.append(value)
        } else {
            flushEmojiComposition()
            emojiPrefix = (emojiPrefix + value).takeLast(128)
        }
        if (shift && !burmese && !capsLock && !symbols) {
            shift = false
            render()
        } else refreshSuggestions()
    }

    private fun insertEmoji(emoji: KeyboardCatalog.Emoji) {
        currentInputConnection?.commitText(emoji.glyph, 1)
        clearEmoji()
        render()
    }

    private fun showChoices(anchor: View, palette: Palette, choices: List<String>, focusable: Boolean = true,
        previews: Map<String, Palette> = emptyMap(),
        select: (String) -> Unit): List<TextView> {
        keyPopup?.dismiss()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.surface.toInt())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val isMenu = choices.any { it.contains(' ') }
        val columns = if (isMenu) 1 else minOf(choices.size, 5)
        val width = if (isMenu) dp(208) else dp(53 * columns + 8)
        val buttons = choices.chunked(columns).flatMap { group ->
            val line = row(content, 48)
            group.map { choice ->
                key(line, choice, choice, previews[choice] ?: palette, accent = choice in previews) {
                    keyPopup?.dismiss()
                    select(choice)
                }
            }
        }
        val popup = PopupWindow(content, width, ViewGroup.LayoutParams.WRAP_CONTENT, focusable).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.surface.toInt()))
            elevation = dp(5).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        keyPopup = popup
        val position = IntArray(2).also(anchor::getLocationOnScreen)
        val x = (position[0] + (anchor.width - width) / 2)
            .coerceIn(0, (resources.displayMetrics.widthPixels - width).coerceAtLeast(0))
        val height = dp(48 * ((choices.size + columns - 1) / columns) + 8)
        popup.showAsDropDown(anchor, x - position[0], -anchor.height - height, Gravity.LEFT)
        return buttons
    }

    private fun enableAlternatives(view: View, palette: Palette, key: String, choices: List<String>) {
        val defaultIndex = KeyboardLayout.defaultAlternateIndex(key, choices)
        view.setOnLongClickListener {
            showChoices(view, palette, choices, select = ::type)
            true
        }
        var buttons = emptyList<TextView>()
        var originX = 0f
        var originY = 0f
        var cancelled = false
        val bounds = Rect()
        val position = IntArray(2)
        val hold = Runnable {
            if (view.isAttachedToWindow && isInputViewShown) {
                buttons = showChoices(view, palette, choices, focusable = false, select = ::type)
                buttons[defaultIndex].isPressed = true
            }
        }
        fun highlight(event: MotionEvent): TextView? {
            val selected = buttons.firstOrNull { button ->
                button.getLocationOnScreen(position)
                bounds.set(position[0], position[1], position[0] + button.width, position[1] + button.height)
                bounds.contains(event.rawX.toInt(), event.rawY.toInt())
            } ?: buttons[defaultIndex].takeIf {
                event.x >= 0 && event.x < view.width && event.y >= 0 && event.y < view.height
            }
            buttons.forEach { it.isPressed = it === selected }
            return selected
        }
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    buttons = emptyList()
                    cancelled = false
                    originX = event.rawX
                    originY = event.rawY
                    target.isPressed = true
                    ui.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (buttons.isNotEmpty()) {
                        highlight(event)
                    } else if (kotlin.math.abs(event.rawX - originX) > dp(20) ||
                        kotlin.math.abs(event.rawY - originY) > dp(20)) {
                        ui.removeCallbacks(hold)
                        target.isPressed = false
                        cancelled = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(hold)
                    target.isPressed = false
                    if (buttons.isNotEmpty()) {
                        val selected = highlight(event)
                        buttons.forEach { it.isPressed = false }
                        if (selected != null) selected.performClick() else keyPopup?.dismiss()
                    } else if (!cancelled) target.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(hold)
                    target.isPressed = false
                    buttons.forEach { it.isPressed = false }
                    if (buttons.isNotEmpty()) keyPopup?.dismiss()
                }
            }
            true
        }
    }

    private fun enableRepeatDelete(view: View) {
        var repeated = false
        val repeat = object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow || !isInputViewShown) return
                repeated = true
                erase()
                ui.postDelayed(this, 85)
            }
        }
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    repeated = false
                    target.isPressed = true
                    ui.postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(repeat)
                    target.isPressed = false
                    if (!repeated && event.actionMasked == MotionEvent.ACTION_UP) target.performClick()
                }
            }
            true
        }
    }

    private fun enableSpaceGestures(view: View) {
        var x = 0f
        var y = 0f
        var down = 0L
        var steps = 0
        var dragging = false
        var startedMovingEarly = false
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = event.rawX
                    y = event.rawY
                    down = event.eventTime
                    steps = 0
                    dragging = false
                    startedMovingEarly = false
                    target.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - x
                    val dy = event.rawY - y
                    val held = event.eventTime - down >= ViewConfiguration.getLongPressTimeout()
                    if (!held && (kotlin.math.abs(dx) > dp(10) || kotlin.math.abs(dy) > dp(10))) {
                        startedMovingEarly = true
                    }
                    if (!emojiSearch && !startedMovingEarly && held &&
                        (dragging || kotlin.math.abs(dx) >= dp(10) && kotlin.math.abs(dx) > kotlin.math.abs(dy))) {
                        val current = (dx / dp(10)).toInt()
                        if (!dragging) finishComposition()
                        dragging = true
                        if (current != steps) moveCursor(current - steps)
                        steps = current
                    }
                }
                MotionEvent.ACTION_UP -> {
                    target.isPressed = false
                    val dx = event.rawX - x
                    if (!dragging && kotlin.math.abs(dx) > dp(34) && kotlin.math.abs(dx) > kotlin.math.abs(event.rawY - y)) {
                        switchLanguage()
                    } else if (!dragging && event.eventTime - down < ViewConfiguration.getLongPressTimeout()) {
                        target.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> target.isPressed = false
            }
            true
        }
    }

    private fun moveCursor(steps: Int) {
        insertionAnchor = null
        val direction = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(direction) }
    }

    private fun row(surface: LinearLayout, height: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        surface.addView(this, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height)))
    }

    private data class Palette(val surface: Long, val key: Long, val action: Long, val ink: Long)

    private fun iconKey(row: LinearLayout, icon: Int, description: String, palette: Palette,
        weight: Float = 1f, action: () -> Unit) {
        val view = iconButton(icon, description, palette).apply {
            background = keyBackground(palette, accent = true)
            setPadding(0, 0, 0, 0)
            setOnClickListener { action() }
        }
        row.addView(view, keyLayout(weight))
    }

    private fun toolbarIcon(row: LinearLayout, icon: Int, description: String, palette: Palette,
        enabled: Boolean = true, press: (View) -> Unit) {
        val view = iconButton(icon, description, palette).apply {
            tooltipText = description
            background = InsetDrawable(keyBackground(palette, accent = true), 0, dp(3), 0, dp(3))
            setPadding(0, 0, 0, 0)
            isEnabled = enabled
            if (!enabled) alpha = 0.55f
            setOnClickListener { press(it) }
        }
        row.addView(view, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(3), 0, dp(3), 0)
        })
    }

    private fun iconButton(icon: Int, description: String, palette: Palette) = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(palette.ink.toInt())
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = description
    }

    private fun keyBackground(palette: Palette, accent: Boolean): RippleDrawable {
        val tile = GradientDrawable().apply {
            cornerRadius = dp(7).toFloat()
            setColor((if (accent) palette.action else palette.key).toInt())
        }
        val ripple = 0x24000000 or (palette.ink.toInt() and 0x00ffffff)
        return RippleDrawable(ColorStateList.valueOf(ripple), tile, null)
    }

    private enum class KeyboardTheme(val title: String, private val light: Palette, private val dark: Palette) {
        FOREST("Forest",
            Palette(0xffdce9df, 0xfff8fcf8, 0xffb5d1bf, 0xff163326),
            Palette(0xff17251f, 0xff304239, 0xff486758, 0xfff4f8ed)),
        OCEAN("Ocean Blue",
            Palette(0xffdce9f7, 0xfff9fcff, 0xffb8d4ef, 0xff173550),
            Palette(0xff152234, 0xff2b3b51, 0xff405a76, 0xffeff7ff)),
        PLUM("Plum",
            Palette(0xffeadff1, 0xfffcf8ff, 0xffd9c0e6, 0xff3e234c),
            Palette(0xff291c32, 0xff422e4e, 0xff67466d, 0xfffff2ff)),
        AMBER("Amber",
            Palette(0xfff5e8d3, 0xfffffbf4, 0xffedd0a1, 0xff452d14),
            Palette(0xff2a2018, 0xff47382b, 0xff664d35, 0xfffff5e7)),
        SLATE("Slate",
            Palette(0xffe0e5ec, 0xfffafcff, 0xffc3cedc, 0xff253241),
            Palette(0xff1b2027, 0xff343c47, 0xff525e6d, 0xfff4f7fb));

        fun palette(darkMode: Boolean) = if (darkMode) dark else light
    }

    private fun key(row: LinearLayout, face: String, description: String, palette: Palette,
        weight: Float = 1f, accent: Boolean = false, action: (() -> Unit)?): TextView {
        val view = TextView(this).apply {
            text = face
            textSize = if (face.length > 4) 13f else 19f
            gravity = Gravity.CENTER
            setTextColor(palette.ink.toInt())
            maxLines = 2
            if (action != null) {
                val maximum = when {
                    face == "ဪ" -> 12
                    face.startsWith("?") -> 15
                    face.length > 4 -> 13
                    else -> 19
                }
                maxLines = 1
                setPadding(dp(2), 0, dp(2), 0)
                setAutoSizeTextTypeUniformWithConfiguration(8, maximum, 1, TypedValue.COMPLEX_UNIT_SP)
                contentDescription = description
                isFocusable = true
                background = keyBackground(palette, accent)
                setOnClickListener { action() }
            }
        }
        row.addView(view, keyLayout(weight, spaced = action != null))
        return view
    }

    private fun keyLayout(weight: Float, spaced: Boolean = true) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
            if (spaced) {
                val horizontal = if (isLandscape()) dp(1) else (resources.displayMetrics.density * 2.5f + 0.5f).toInt()
                val vertical = dp(if (isLandscape()) 2 else 3)
                setMargins(horizontal, vertical, horizontal, vertical)
            }
        }
}
