package io.github.ivoryprd.shoten.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.ivoryprd.shoten.OcrMode
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupResult
import io.github.ivoryprd.shoten.ocr.CharPosition
import io.github.ivoryprd.shoten.ocr.CharSuggestions
import io.github.ivoryprd.shoten.ocr.OcrModelUnavailableException
import io.github.ivoryprd.shoten.ocr.OcrModels
import io.github.ivoryprd.shoten.ocr.OcrResult
import io.github.ivoryprd.shoten.ocr.OcrScript
import io.github.ivoryprd.shoten.ocr.ScanText
import io.github.ivoryprd.shoten.render.ResultsView
import io.github.ivoryprd.shoten.reverse.English
import io.github.ivoryprd.shoten.ui.LookupController
import io.github.ivoryprd.shoten.ui.englishName
import io.github.ivoryprd.shoten.ui.ownName
import io.github.ivoryprd.shoten.ui.setMenuArrow
import io.github.ivoryprd.shoten.ui.showLanguageMenu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The screen lookup UI: a frozen screenshot with recognized text. Touching a character looks up
 * the text from there; the results appear in a card on the other half of the screen.
 */
@SuppressLint("ViewConstructor")
class ScreenLookupView(context: Context, private val host: Host) : FrameLayout(context), ScreenshotView.Listener {
    interface Host {
        fun dismiss()
        fun openApp()
        fun openAssistSettings()
    }

    private val app = ShotenApp.get(context)
    private val scope = MainScope()
    private val ui = ResultsView.Ui(context)
    private val density = resources.displayMetrics.density

    private val screenshot = ScreenshotView(context, this)
    private val resultsView = ResultsView(context)
    private val scroll = ScrollView(context)
    private val card = BoundedFrameLayout(context)
    private val cardHeader = TouchTextView(context)
    private val backButton: ImageView
    private val editButton: ImageView
    private val correctionPanel: CorrectionPanel
    private val toolbar = LinearLayout(context)
    private val languageChip = TextView(context)
    private val verticalChip = TextView(context)
    private val status = TextView(context)
    private val statusAction = Button(context, null, android.R.attr.borderlessButtonStyle)
    private val statusBox = LinearLayout(context)
    private val lookups: LookupController

    /** System bar and display cutout insets (left, top, right, bottom). */
    private val insets = Rect()
    private var ocrJob: Job? = null
    /** Recognized text by script and whether it was read as vertical text. */
    private val ocrResults = HashMap<Pair<OcrScript, Boolean>, OcrResult>()
    private var vertical = false
    private var language = Language.JAPANESE
    /** The languages the text may be in, the likeliest first; only one once it is known or chosen. */
    private var languages = listOf(Language.JAPANESE)
    private var scan: ScanText? = null
    private var scanStart: CharPosition? = null
    private var cardHiding = false
    /** In landscape, whether the card is at the start (left) side instead of the end. */
    private var cardAtStart = false
    private val selectionRect = RectF()
    private val cardBackground = GradientDrawable().apply { setColor(context.getColor(R.color.surface)) }
    private var initialOrientation = 0
    private var released = false
    private var suggestJob: Job? = null
    /** The screenshot in a bitmap whose pixels can be read (for suggestions), once needed. */
    private var readableImage: Bitmap? = null
    private val readableLock = Any()

    init {
        clipChildren = false
        addView(screenshot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Result card (its shape is set in layoutChrome).
        card.background = cardBackground
        card.elevation = 10 * density
        card.clipToOutline = true
        card.visibility = GONE
        val cardContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(4), ui.dp(4), ui.dp(12), 0)
        }
        backButton = ui.iconButton(R.drawable.ic_back, context.getString(R.string.action_back)) { lookups.back() }
        backButton.visibility = GONE
        headerRow.addView(backButton)
        cardHeader.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ui.muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(ui.dp(12), ui.dp(8), 0, ui.dp(4))
        }
        headerRow.addView(cardHeader, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // Tapping a character of the text, or the edit button, corrects it.
        cardHeader.setOnClickListener {
            val s = scan ?: return@setOnClickListener
            if (editButton.visibility != VISIBLE) return@setOnClickListener
            val offset = cardHeader.getOffsetForPosition(cardHeader.touchX, cardHeader.touchY)
            openCorrection(s.offsets.indexOfLast { it <= offset }.coerceAtLeast(0))
        }
        editButton = ui.iconButton(R.drawable.ic_edit, context.getString(R.string.action_correct_text)) {
            if (correctionPanel.visibility == VISIBLE) closeCorrection() else openCorrection(scan?.let { s -> s.offsets.indexOfFirst { it >= s.at } } ?: 0)
        }
        editButton.visibility = GONE
        headerRow.addView(editButton)
        cardContent.addView(headerRow)
        correctionPanel = CorrectionPanel(context, ui, object : CorrectionPanel.Listener {
            override fun onCharSelected(index: Int) = showCorrection(index)
            override fun onCorrect(index: Int, replacement: String?) = correct(index, replacement)
            override fun onDone() = closeCorrection()
        })
        correctionPanel.visibility = GONE
        cardContent.addView(correctionPanel)
        scroll.isFillViewport = false
        scroll.addView(resultsView)
        cardContent.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(cardContent)
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // The card grows and shrinks with its content; keep the selection clear of it.
        card.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (l != oldL || t != oldT || r != oldR || b != oldB) updatePan()
        }

        // Toolbar with language and text direction switches, copy and close.
        toolbar.orientation = LinearLayout.HORIZONTAL
        toolbar.gravity = Gravity.CENTER_VERTICAL
        languageChip.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ui.text)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
            background = pill()
            contentDescription = context.getString(R.string.action_switch_language)
            setMenuArrow()
            setOnClickListener { chooseLanguage() }
        }
        toolbar.addView(languageChip)
        verticalChip.apply {
            text = "縦"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.action_vertical_text)
            setOnClickListener { toggleVertical() }
        }
        toolbar.addView(verticalChip, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { marginStart = ui.dp(8) })
        toolbar.addView(toolbarButton(R.drawable.ic_copy, R.string.action_copy_all) { copyAll() })
        toolbar.addView(toolbarButton(R.drawable.ic_close, R.string.action_close) { host.dismiss() })
        toolbar.visibility = GONE
        addView(toolbar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))

        // Status message.
        statusBox.orientation = LinearLayout.VERTICAL
        statusBox.gravity = Gravity.CENTER_HORIZONTAL
        statusBox.background = pill()
        statusBox.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(10))
        status.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ui.text)
            gravity = Gravity.CENTER
        }
        statusBox.addView(status)
        statusAction.apply {
            setTextColor(ui.accent)
            isAllCaps = false
            visibility = GONE
        }
        statusBox.addView(statusAction)
        statusBox.visibility = GONE
        addView(statusBox, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM))

        lookups = LookupController(context, scope, resultsView, object : LookupController.Listener {
            override fun onResult(result: LookupResult, nested: Boolean) = onLookupResult(result, nested)
            override fun onLeaving() = host.dismiss()
            override fun onReverseLookup() {
                scanStart?.let { lookUp(it) }
            }
        })

        setOnApplyWindowInsetsListener { _, windowInsets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val i = windowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                insets.set(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                insets.set(
                    windowInsets.systemWindowInsetLeft, windowInsets.systemWindowInsetTop,
                    windowInsets.systemWindowInsetRight, windowInsets.systemWindowInsetBottom,
                )
            }
            layoutChrome()
            windowInsets
        }
    }

    private fun pill() = GradientDrawable().apply {
        setColor(context.getColor(R.color.surface))
        cornerRadius = 100 * density
    }

    private fun toolbarButton(icon: Int, label: Int, onClick: () -> Unit) =
        ui.iconButton(icon, context.getString(label), onClick).apply {
            background = pill()
            setColorFilter(ui.text)
            layoutParams = LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { marginStart = ui.dp(8) }
        }

    // --- Public API -----------------------------------------------------------------------

    /** The window is being shown: the screen edge starts glowing until the screenshot arrives. */
    fun onShown() {
        if (!released) screenshot.startGlow()
    }

    /** Shows [bitmap] and starts recognizing text in it. */
    fun showImage(bitmap: Bitmap, mode: ScreenshotView.Mode) {
        if (released) return
        initialOrientation = resources.configuration.orientation
        screenshot.showBoxes = app.prefs.showTextBoxes
        screenshot.setImage(bitmap, mode)
        toolbar.fadeIn(-ui.dp(8).toFloat())
        hideCard()
        synchronized(readableLock) { readableImage = null }
        ocrResults.clear()
        languages = app.screenLanguages
        language = languages.first()
        vertical = app.prefs.verticalText
        updateVerticalChip()
        runOcr()
    }

    /** Shows an error instead of a screenshot (e.g. screenshots are disabled). */
    fun showError(message: CharSequence, actionLabel: CharSequence?, action: (() -> Unit)?) {
        if (released) return
        screenshot.stopScanning()
        setBackgroundColor(Color.argb(140, 0, 0, 0))
        toolbar.fadeIn(-ui.dp(8).toFloat())
        languageChip.visibility = GONE
        verticalChip.visibility = GONE
        showStatus(message, actionLabel, action = action)
    }

    /** Returns true if the back press was handled. */
    fun onBackPressed(): Boolean {
        if (lookups.back()) return true
        if (isCardShown) {
            hideCard()
            return true
        }
        return false
    }

    fun release() {
        released = true
        removeCallbacks(ocrTimeout)
        modelStall?.let { removeCallbacks(it) }
        lookups.cancel()
        ocrJob?.cancel()
        scope.cancel()
        synchronized(readableLock) { readableImage = null }
        screenshot.setImage(null, ScreenshotView.Mode.SCREEN)
    }

    // --- OCR --------------------------------------------------------------------------------

    private fun runOcr() {
        val bitmap = screenshot.bitmap ?: return
        updateLanguageChip()
        val scripts = languages.map { OcrScript.of(it) }
        val columns = vertical
        if (scripts.size == 1) {
            ocrResults[scripts[0] to columns]?.let {
                onOcrResult(it)
                return
            }
        }
        showStatus(context.getString(R.string.status_reading))
        screenshot.startScanning()
        ocrJob?.cancel()
        removeCallbacks(ocrTimeout)
        postDelayed(ocrTimeout, OCR_TIMEOUT)
        ocrJob = scope.launch {
            val recognized = try {
                withContext(Dispatchers.Default) { app.ocr.recognize(bitmap, scripts, columns) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OcrModelUnavailableException) {
                removeCallbacks(ocrTimeout)
                onModelMissing(e.script)
                return@launch
            } catch (e: Exception) {
                removeCallbacks(ocrTimeout)
                screenshot.stopScanning()
                showStatus(context.getString(R.string.status_ocr_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            removeCallbacks(ocrTimeout)
            ocrResults[recognized.script to columns] = recognized.result
            if (languages.size > 1) {
                language = recognized.script.language
                languages = listOf(language)
                updateLanguageChip()
                if (!recognized.result.isEmpty) app.prefs.lastScreenLanguage = language
            }
            onOcrResult(recognized.result)
        }
    }

    /** Recognition taking far longer than it should: say so rather than glow on and on. */
    private val ocrTimeout = Runnable {
        Log.w(TAG, "Text recognition is taking too long")
        showStatus(context.getString(R.string.status_ocr_slow), context.getString(R.string.action_try_again)) {
            ocrJob?.cancel()
            runOcr()
        }
    }

    /** Downloads of the model asked for in this session; reset when text is recognized. */
    private var modelAttempts = 0
    private var modelStall: Runnable? = null

    private fun onModelMissing(script: OcrScript) {
        if (!OcrModels.DOWNLOADED_BY_PLAY_SERVICES) {
            screenshot.stopScanning()
            showStatus(context.getString(R.string.status_ocr_failed, "model unavailable"))
            return
        }
        // Play services can say the model is installed while the recognizer still can't load it:
        // asking again and again would say "Downloading" forever.
        if (++modelAttempts > MAX_MODEL_ATTEMPTS) {
            screenshot.stopScanning()
            showStatus(context.getString(R.string.status_model_unusable), context.getString(R.string.action_try_again)) {
                modelAttempts = 0
                runOcr()
            }
            return
        }
        showStatus(context.getString(R.string.status_downloading_model, ""))
        // Play services may hold the download back (waiting for Wi-Fi, or for its own update)
        // without a word: say so after a while, but keep waiting for it.
        fun watchStall() {
            modelStall?.let { removeCallbacks(it) }
            modelStall = Runnable {
                if (!released) showStatus(context.getString(R.string.status_model_waiting), context.getString(R.string.action_try_again)) {
                    modelAttempts = 0
                    app.ocr.forget(script)
                    runOcr()
                }
            }.also { postDelayed(it, MODEL_STALL) }
        }
        watchStall()
        var lastPercent = -2
        OcrModels.install(context, app.ocr.recognizer(script), { percent ->
            if (!released && percent != lastPercent) {
                lastPercent = percent
                watchStall()
                showStatus(context.getString(R.string.status_downloading_model, if (percent >= 0) "$percent%" else ""))
            }
        }) { ok, error ->
            modelStall?.let { removeCallbacks(it) }
            if (released) return@install
            if (ok) {
                // A new recognizer, given Play services a moment to load the model the first time it didn't.
                app.ocr.forget(script)
                postDelayed({ if (!released) runOcr() }, (modelAttempts - 1) * 2000L)
            } else {
                screenshot.stopScanning()
                showStatus(context.getString(R.string.status_model_failed, error ?: ""), context.getString(R.string.action_try_again)) {
                    modelAttempts = 0
                    runOcr()
                }
            }
        }
    }

    private fun onOcrResult(result: OcrResult) {
        modelAttempts = 0
        screenshot.showResult(result)
        when {
            result.isEmpty -> showStatus(context.getString(R.string.status_no_text), context.getString(R.string.action_switch_language)) { chooseLanguage() }
            !app.dictionaries.hasDictionaries(language) -> showStatus(
                context.getString(R.string.no_dictionary, context.getString(language.englishName)),
                context.getString(R.string.action_open_app),
            ) { host.openApp() }
            else -> showStatus(context.getString(R.string.status_tap_text), autoHide = true)
        }
    }

    private fun chooseLanguage() = showLanguageMenu(languageChip, language, ::switchLanguage)

    /** Reads the text in [to], and the next time too if the language isn't found out automatically. */
    private fun switchLanguage(to: Language) {
        if (to == language && languages.size == 1) return
        language = to
        languages = listOf(to)
        if (app.prefs.ocrMode != OcrMode.AUTO) app.prefs.ocrMode = OcrMode.of(to)
        app.prefs.lastScreenLanguage = to
        hideCard()
        screenshot.setSelection(emptyList())
        runOcr()
    }

    /** Switches between reading text as it comes and reading it as vertical text (and remembers it). */
    private fun toggleVertical() {
        vertical = !vertical
        app.prefs.verticalText = vertical
        updateVerticalChip()
        hideCard()
        screenshot.setSelection(emptyList())
        runOcr()
    }

    private fun updateVerticalChip() {
        verticalChip.visibility = VISIBLE
        verticalChip.isSelected = vertical
        verticalChip.setTextColor(if (vertical) ui.accent else ui.muted)
        verticalChip.background = pill().apply { if (vertical) setStroke(ui.dp(2), ui.accent) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            verticalChip.stateDescription = context.getString(if (vertical) R.string.state_on else R.string.state_off)
        }
    }

    private fun updateLanguageChip() {
        languageChip.visibility = VISIBLE
        languageChip.setText(language.ownName)
    }

    private fun copyAll() {
        val text = ocrResults[OcrScript.of(language) to vertical]?.fullText ?: return
        if (text.isBlank()) return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Shoten", text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, R.string.copied_all, Toast.LENGTH_SHORT).show()
        }
    }

    // --- Lookup -----------------------------------------------------------------------------

    override fun onCharTouched(position: CharPosition, x: Float, y: Float, initial: Boolean) {
        val result = screenshot.ocr ?: return
        // In landscape the card goes to the other half of the screen.
        if (initial && width > height) cardAtStart = x > width / 2f
        if (scanText(result, position).text.isBlank()) return
        closeCorrection()
        screenshot.setSelection(listOf(position))
        hideStatus()
        lookUp(position)
    }

    /** Looks up the text at [start] or, if that is English and reverse lookup is on, what means the same. Returns null if there is none. */
    private fun lookUp(start: CharPosition): ScanText? {
        val result = screenshot.ocr ?: return null
        if (app.prefs.reverseLookup) {
            val text = result.scanText(start, MAX_SCAN_CHARS, words = true)
            val english = English.wordAt(text.text, text.at)
            if (english != null) {
                scan = text
                scanStart = start
                lookups.lookupMeaning(text.text, language, english)
                return text
            }
        }
        val text = scanText(result, start)
        if (text.text.isBlank()) return null
        scan = text
        scanStart = start
        lookups.lookup(text.text, language, text.at)
        return text
    }

    /** The text to look up for the character at [position]: from there on or, in Korean, from the start of its word. */
    private fun scanText(result: OcrResult, position: CharPosition) =
        result.scanText(position, MAX_SCAN_CHARS, words = language == Language.KOREAN)

    override fun onEmptyTap() {
        if (isCardShown) {
            hideCard()
        } else if (ocrJob?.isActive != true) {
            // (A tap while the text is still being read is meant for a word.)
            host.dismiss()
        }
    }

    private fun onLookupResult(result: LookupResult, nested: Boolean) {
        backButton.visibility = if (lookups.canGoBack) VISIBLE else GONE
        // Only the text read from the screen can be corrected, not a link's.
        editButton.visibility = if (nested) GONE else VISIBLE
        if (nested) closeCorrection()
        val header = SpannableStringBuilder()
        if (nested) {
            header.append(result.text)
        } else {
            val s = scan
            val start = result.matchStart
            val length = result.matchLength
            if (s != null) {
                screenshot.setSelection(if (length > 0) s.positionsCovering(length, start) else listOfNotNull(scanStart))
                header.append(
                    when {
                        // English words don't go on in the next line; for Korean ones, the lookup finds that out.
                        result.meaning != null -> s.text.replace('\n', ' ')
                        result.text.length == s.text.length && language == Language.KOREAN -> result.text
                        else -> s.text
                    },
                )
                val end = (start + length).coerceAtMost(header.length)
                header.setSpan(StyleSpan(Typeface.BOLD), start.coerceAtMost(end), end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                header.setSpan(ForegroundColorSpan(ui.text), start.coerceAtMost(end), end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        cardHeader.text = header
        showCard()
        updatePan()
    }

    /**
     * Moves the screenshot so that the selected text isn't covered by the card, like Circle to
     * Search does: in portrait the card is at the bottom and the screenshot slides up, in
     * landscape the card is at one side and the screenshot slides sideways. The screenshot moves
     * as little as possible, and never so far that the space it uncovers shows beside the card.
     */
    private fun updatePan() {
        if (!isCardShown || card.width == 0 || !screenshot.selectionBounds(selectionRect)) {
            screenshot.panTo(0f, 0f)
            return
        }
        val margin = ui.dp(16).toFloat()
        if (width > height) {
            val pan = if (cardAtStart) {
                fit(selectionRect.left, selectionRect.right, card.right + margin, width - insets.right - margin, screenshot.panTargetX)
                    .coerceIn(0f, card.right.toFloat())
            } else {
                fit(selectionRect.left, selectionRect.right, insets.left + margin, card.left - margin, screenshot.panTargetX)
                    .coerceIn(-(width - card.left).toFloat(), 0f)
            }
            screenshot.panTo(pan, 0f)
        } else {
            val top = maxOf(insets.top + margin, toolbar.bottom + margin / 2)
            val pan = fit(selectionRect.top, selectionRect.bottom, top, card.top - margin, screenshot.panTargetY)
                .coerceIn(-(height - card.top).toFloat(), 0f)
            screenshot.panTo(0f, pan)
        }
    }

    private val isCardShown get() = card.visibility == VISIBLE && !cardHiding

    private fun showCard() {
        scroll.scrollTo(0, 0)
        val appearing = !isCardShown
        card.visibility = VISIBLE
        layoutChrome()
        if (!appearing) return
        // Slide in from the edge of the screen the card is placed at.
        card.animate().cancel()
        cardHiding = false
        if (!ValueAnimator.areAnimatorsEnabled()) {
            resetCardTransform()
            return
        }
        val offset = cardOffset()
        if (card.alpha == 1f) {
            card.alpha = 0f
            card.translationX = offset[0]
            card.translationY = offset[1]
            card.scaleX = 0.96f
            card.scaleY = 0.96f
        }
        card.animate().alpha(1f).translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(450).setInterpolator(EMPHASIZED_DECELERATE).start()
    }

    private fun hideCard() {
        lookups.cancel()
        closeCorrection()
        screenshot.setSelection(emptyList())
        screenshot.panTo(0f, 0f)
        if (!isCardShown) return
        card.animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            card.visibility = GONE
            return
        }
        cardHiding = true
        val offset = cardOffset()
        card.animate().alpha(0f).translationX(offset[0] / 2).translationY(offset[1] / 2).scaleX(0.98f).scaleY(0.98f)
            .setDuration(200).setInterpolator(EMPHASIZED_ACCELERATE)
            .withEndAction {
                cardHiding = false
                card.visibility = GONE
                resetCardTransform()
            }
            .start()
    }

    /** The direction the card comes from: the screen edge it is placed at. */
    private fun cardOffset(): FloatArray {
        val distance = ui.dp(48).toFloat()
        return if (width > height) {
            floatArrayOf(if (cardAtStart) -distance else distance, 0f)
        } else {
            floatArrayOf(0f, distance)
        }
    }

    private fun resetCardTransform() {
        card.alpha = 1f
        card.translationX = 0f
        card.translationY = 0f
        card.scaleX = 1f
        card.scaleY = 1f
    }

    // --- Correction -------------------------------------------------------------------------

    /** Opens the correction panel with the character at [index] of the scanned text selected. */
    private fun openCorrection(index: Int) {
        if (scan == null) return
        correctionPanel.visibility = VISIBLE
        showCorrection(index)
    }

    private fun closeCorrection() {
        suggestJob?.cancel()
        correctionPanel.visibility = GONE
    }

    /** Shows the scanned text in the panel, the character at [index] selected, and what it may be. */
    private fun showCorrection(index: Int) {
        val s = scan ?: return closeCorrection()
        val result = screenshot.ocr ?: return closeCorrection()
        val count = min(s.positions.size, CORRECTION_CHARS)
        if (count == 0) return closeCorrection()
        val selected = index.coerceIn(0, count - 1)
        correctionPanel.setText((0 until count).map { result.charAt(s.positions[it])?.text.orEmpty() }, selected)
        val char = result.charAt(s.positions[selected]) ?: return
        val language = language
        suggestJob?.cancel()
        suggestJob = scope.launch {
            // The known look-alikes at once, then what looks like the character on the screen
            // (the first time, every character is drawn, which takes a moment).
            val near = withContext(Dispatchers.Default) { app.charSuggestions.suggest(char.text, null, language) }
            if (near.isNotEmpty()) correctionPanel.setSuggestions(withContext(app.lookupDispatcher) { byWords(s, selected, char.text, near, language) }, final = false)
            val start = System.nanoTime()
            val vertical = result.lineAt(s.positions[selected])?.vertical == true
            val suggestions = withContext(Dispatchers.Default) {
                val cell = char.box?.let { box -> readable()?.let { CharSuggestions.cellOf(it, box) } }
                app.charSuggestions.suggest(char.text, cell, language, vertical)
            }
            Log.d(TAG, "Suggestions for ${char.text} in ${(System.nanoTime() - start) / 1_000_000} ms")
            correctionPanel.setSuggestions(withContext(app.lookupDispatcher) { byWords(s, selected, char.text, suggestions, language) })
        }
    }

    /**
     * [suggestions] for the character at [index] of [s], those that make the text read as a
     * longer dictionary word through it first (末来 corrected to 未来, say).
     */
    private fun byWords(s: ScanText, index: Int, old: String, suggestions: List<String>, language: Language): List<CorrectionPanel.Suggestion> {
        val offset = s.offsets[index]
        if (offset + old.length > s.text.length) return suggestions.map { CorrectionPanel.Suggestion(it, false) }
        // How long the word is that is found in the text and goes through the character.
        fun wordThrough(text: String): Int {
            val r = app.lookupEngine.lookup(text, language, maxGroups = 1, at = if (language == Language.KOREAN) offset else 0)
            return if (offset in r.matchStart until r.matchStart + r.matchLength) r.matchLength else 0
        }
        val before = wordThrough(s.text)
        return suggestions.mapIndexed { i, c ->
            val makesWord = i < WORD_CHECKS && wordThrough(s.text.substring(0, offset) + c + s.text.substring(offset + old.length)).let { it > before && it > c.length }
            CorrectionPanel.Suggestion(c, makesWord)
        }.sortedBy { !it.makesWord }
    }

    /** Puts [replacement] in place of the character at [index] of the scanned text (null deletes it), and looks it up again. */
    private fun correct(index: Int, replacement: String?) {
        val s = scan ?: return
        var start = scanStart ?: return
        val position = s.positions.getOrNull(index) ?: return
        val result = screenshot.ocr ?: return
        val corrected = result.withChar(position, replacement)
        ocrResults[OcrScript.of(language) to vertical] = corrected
        screenshot.updateResult(corrected)
        // Without a character before the one tapped, that is one further left; without the tapped
        // one itself, the word goes by the one before it, if there is one.
        val sameLine = position.block == start.block && position.line == start.line
        if (replacement == null && sameLine && (position.char < start.char || position == start && s.at > 0 && start.char > 0)) {
            start = start.copy(char = start.char - 1)
        }
        val text = lookUp(start) ?: return hideCard()
        showCorrection(if (replacement == null) min(index, text.positions.size - 1) else index)
    }

    /**
     * The screenshot in a bitmap whose pixels can be read (hardware bitmaps' can't), made once.
     * Copies aren't recycled: suggestions may still be reading one; they go when unused.
     */
    private fun readable(): Bitmap? = synchronized(readableLock) {
        readableImage ?: screenshot.bitmap?.let { bitmap ->
            (if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap).also { readableImage = it }
        }
    }

    // --- Layout -----------------------------------------------------------------------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 && screenshot.mode == ScreenshotView.Mode.SCREEN && resources.configuration.orientation != initialOrientation &&
            initialOrientation != Configuration.ORIENTATION_UNDEFINED && initialOrientation != 0
        ) {
            // The screenshot no longer matches the screen.
            post { host.dismiss() }
            return
        }
        post { layoutChrome() }
    }

    private fun layoutChrome() {
        if (width == 0) return
        val margin = ui.dp(12)
        val landscape = width > height
        (toolbar.layoutParams as LayoutParams).apply {
            topMargin = insets.top + margin
            marginEnd = insets.right + margin
            toolbar.layoutParams = this
        }
        (statusBox.layoutParams as LayoutParams).apply {
            bottomMargin = insets.bottom + ui.dp(28)
            leftMargin = insets.left + margin
            rightMargin = insets.right + margin
            statusBox.layoutParams = this
        }
        val lp = card.layoutParams as LayoutParams
        val toolbarSpace = ui.dp(44) + margin
        if (landscape) {
            val cardWidth = (width * 0.46f).roundToInt().coerceAtMost(ui.dp(520))
            lp.width = cardWidth
            lp.height = LayoutParams.WRAP_CONTENT
            lp.gravity = (if (cardAtStart) Gravity.START else Gravity.END) or Gravity.TOP
            lp.topMargin = insets.top + margin + if (cardAtStart) 0 else toolbarSpace
            lp.bottomMargin = insets.bottom + margin
            lp.leftMargin = insets.left + margin
            lp.rightMargin = insets.right + margin
            card.maxHeight = height - lp.topMargin - lp.bottomMargin
        } else {
            // A sheet along the bottom edge (on phones as wide as the screen), which also hides the
            // space uncovered when the screenshot moves up.
            lp.width = width.coerceAtMost(ui.dp(600))
            lp.height = LayoutParams.WRAP_CONTENT
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lp.topMargin = insets.top + margin + toolbarSpace
            lp.bottomMargin = 0
            lp.leftMargin = 0
            lp.rightMargin = 0
            card.maxHeight = (height * 0.5f).roundToInt() + insets.bottom
        }
        card.layoutParams = lp
        // The sheet's content stays clear of the navigation bar.
        card.setPadding(0, 0, 0, if (landscape) 0 else insets.bottom)
        val corner = 24 * density
        cardBackground.cornerRadii = if (landscape) {
            FloatArray(8) { corner }
        } else {
            floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
        }
    }

    private val hideStatusRunnable = Runnable { hideStatus() }

    private fun showStatus(
        message: CharSequence,
        actionLabel: CharSequence? = null,
        autoHide: Boolean = false,
        action: (() -> Unit)? = null,
    ) {
        removeCallbacks(hideStatusRunnable)
        status.text = message
        if (actionLabel != null && action != null) {
            statusAction.text = actionLabel
            statusAction.setOnClickListener { action() }
            statusAction.visibility = VISIBLE
        } else {
            statusAction.visibility = GONE
        }
        statusBox.fadeIn(ui.dp(8).toFloat())
        if (autoHide) postDelayed(hideStatusRunnable, 2500)
    }

    private fun hideStatus() {
        removeCallbacks(hideStatusRunnable)
        statusBox.fadeOut()
    }

    /** Shows the view, fading it in and moving it by [fromY] into place. */
    private fun View.fadeIn(fromY: Float) {
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = fromY
            visibility = VISIBLE
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            alpha = 1f
            translationY = 0f
            return
        }
        animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(STANDARD).start()
    }

    private fun View.fadeOut() {
        if (visibility != VISIBLE) return
        animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            visibility = GONE
            return
        }
        animate().alpha(0f).setDuration(200).setInterpolator(STANDARD).withEndAction { visibility = GONE }.start()
    }

    /** A TextView that remembers where it was last touched, to tell which character was tapped. */
    private class TouchTextView(context: Context) : TextView(context) {
        var touchX = 0f
            private set
        var touchY = 0f
            private set

        @SuppressLint("ClickableViewAccessibility") // performClick is called by TextView's onTouchEvent.
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                touchX = event.x
                touchY = event.y
            }
            return super.onTouchEvent(event)
        }
    }

    /** A FrameLayout whose height is limited to [maxHeight]. */
    private class BoundedFrameLayout(context: Context) : FrameLayout(context) {
        var maxHeight = Int.MAX_VALUE
            set(value) {
                if (field != value) {
                    field = value
                    requestLayout()
                }
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            var hSpec = heightMeasureSpec
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            if (maxHeight in 1 until Int.MAX_VALUE) {
                hSpec = when (mode) {
                    MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
                    else -> MeasureSpec.makeMeasureSpec(minOf(size, maxHeight), mode)
                }
            }
            super.onMeasure(widthMeasureSpec, hSpec)
        }
    }

    companion object {
        private const val TAG = "ScreenLookup"
        private const val MAX_SCAN_CHARS = 24

        /** How long recognition may take before the user is told (it takes a few seconds at most). */
        private const val OCR_TIMEOUT = 40_000L
        private const val MAX_MODEL_ATTEMPTS = 3
        private const val MODEL_STALL = 45_000L

        /** How many characters of the scanned text can be corrected. */
        private const val CORRECTION_CHARS = 12

        /** How many suggestions are checked for making a word. */
        private const val WORD_CHECKS = 12

        /**
         * The offset closest to [current] that puts the range [start, end] within [min, max]. If
         * the range doesn't fit, its start is shown.
         */
        internal fun fit(start: Float, end: Float, min: Float, max: Float, current: Float): Float {
            var offset = current
            if (end + offset > max) offset = max - end
            if (start + offset < min) offset = min - start
            return offset
        }

        // Material motion curves.
        private val STANDARD: Interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        private val EMPHASIZED_DECELERATE: Interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        private val EMPHASIZED_ACCELERATE: Interpolator = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
