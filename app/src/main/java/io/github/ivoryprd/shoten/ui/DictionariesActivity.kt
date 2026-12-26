package io.github.ivoryprd.shoten.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.transition.TransitionValues
import android.transition.Visibility
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.ShotenApp
import io.github.ivoryprd.shoten.dict.DictionaryUpdates
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.dict.InstalledDictionary
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.render.ResultsView
import java.text.NumberFormat

/** Lists the installed dictionaries and those that can be downloaded, and imports others. */
class DictionariesActivity : Activity() {
    private val app by lazy { ShotenApp.get(this) }
    private val ui by lazy { ResultsView.Ui(this) }

    private lateinit var content: LinearLayout
    private lateinit var installedSection: View
    private lateinit var installedCard: LinearLayout
    private lateinit var updatesButton: Button
    private lateinit var downloadSection: View
    private lateinit var downloadCard: LinearLayout
    private lateinit var fileRow: ListRow

    /** Tells how the dictionaries are being prepared for reverse lookup. */
    private lateinit var reverseRow: ListRow

    /** The rows of the installed dictionaries, by their ids, and of those to download. */
    private val installedRows = LinkedHashMap<String, InstalledRow>()
    private val downloadRows = LinkedHashMap<KnownDictionary, ListRow>()

    /** What is in the lists, and how high it is. When that changes, it does so animated. */
    private var layout: Any? = null

    /** Whether the user asked for updates and is to be told if that fails. */
    private var checkingForUser = false

    private val listener: () -> Unit = { update() }
    private val importListener: (ImportState.Status) -> Unit = { update() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val scroll = ScrollView(this).apply { clipToPadding = false }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(24))
        }
        scroll.addView(content)
        setContentView(scroll)
        scroll.applySystemBarPadding()

        content.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(56)
            addView(ui.iconButton(R.drawable.ic_back, getString(R.string.action_back)) { finish() })
            addView(ui.text(getString(R.string.dictionaries_title), 22f, ui.text).apply {
                typeface = Typeface.DEFAULT_BOLD
                setPadding(ui.dp(8), 0, 0, 0)
            })
        })

        updatesButton = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(ui.dp(8), 0, ui.dp(8), 0)
        }
        installedSection = section(R.string.dictionaries_installed, updatesButton)
        content.addView(installedSection)
        installedCard = card()
        content.addView(installedCard)
        reverseRow = ListRow(this, getString(R.string.reverse_lookup))

        downloadSection = section(R.string.dictionaries_download)
        content.addView(downloadSection)
        downloadCard = card()
        content.addView(downloadCard)

        val others = card()
        fileRow = ListRow(this, getString(R.string.import_file)).apply { setAction(R.drawable.ic_folder, getString(R.string.import_file)) { pickFile() } }
        others.addView(fileRow)
        others.addView(ListRow(this, getString(R.string.more_dictionaries)).apply {
            show(getString(R.string.more_dictionaries_summary), "", ImportState.Status())
            setAction(R.drawable.ic_open, getString(R.string.action_open)) { openUrl(KnownDictionary.OTHERS_URL) }
        })
        content.addView(others, (others.layoutParams as LinearLayout.LayoutParams).apply { topMargin = ui.dp(16) })
    }

    override fun onStart() {
        super.onStart()
        app.imports.addListener(importListener)
        app.dictionaries.addListener(listener)
        app.updates.addListener(listener)
        // Jitendex is updated about monthly, CC-CEDICT daily: once a day is often enough.
        app.updates.check(maxAge = 24 * 60 * 60 * 1000L)
        ImportService.prepareReverseLookup(this)
        update()
    }

    override fun onStop() {
        app.imports.removeListener(importListener)
        app.dictionaries.removeListener(listener)
        app.updates.removeListener(listener)
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FILE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        askToNotify()
        ImportService.import(this, uri)
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/zip", "application/x-zip-compressed", "application/gzip", "application/x-gzip", "text/plain", "application/octet-stream"),
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_FILE)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
        }
    }

    // --- What is shown ------------------------------------------------------------------------

    /** Shows how things are now. Rows glide to where they belong; new ones fade in, and others slide away. */
    private fun update() {
        val installed = app.dictionaries.installed
        val missing = KnownDictionary.entries.filter { !it.isIn(installed) }
        val status = app.imports.status
        val updates = app.updates.available.associateBy { it.dictionary.id }.filterKeys { !status.isPending(it) }
        val reverse = status.isPending(ImportService.INDEX) || ImportService.INDEX in status.failures

        val newLayout = listOf(installed.map { it.id }, updates.keys, missing, reverse)
        if (newLayout != layout) {
            if (content.isLaidOut) TransitionManager.beginDelayedTransition(content, glide())
            layout = newLayout
        }

        // A dictionary that was updated has another id, but it is still the same row.
        val ids = installed.map { it.id }
        val gone = installedRows.keys - ids.toSet()
        for ((old, new) in installedRows.keys.toList().zip(ids)) {
            if (old in gone && new !in installedRows) installedRows[new] = installedRows.remove(old)!!
        }
        installedRows.keys.retainAll(ids.toSet())
        installed.forEachIndexed { i, d -> installedRows.getOrPut(d.id) { InstalledRow(d) }.show(d, i, installed.size, updates[d.id], status) }
        // (In the order they are listed in, for the next time.)
        val rows = ids.associateWith { installedRows.getValue(it) }
        installedRows.clear()
        installedRows.putAll(rows)
        installedCard.setRows(rows.values.map { it.view } + listOfNotNull(reverseRow.takeIf { reverse }))
        reverseRow.show("", ImportService.INDEX, status) { app.imports.update { it.copy(failures = it.failures - ImportService.INDEX) } }
        installedSection.visibility = if (installedCard.childCount == 0) View.GONE else View.VISIBLE
        installedCard.visibility = installedSection.visibility

        downloadCard.setRows(missing.map { known ->
            val row = downloadRows.getOrPut(known) {
                ListRow(this, known.title).apply {
                    setAction(R.drawable.ic_download, getString(R.string.action_download)) {
                        askToNotify()
                        known.download(context)
                    }
                }
            }
            row.show(getString(known.summary), known.url, status)
            row
        })
        downloadSection.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
        downloadCard.visibility = downloadSection.visibility

        fileRow.show(getString(R.string.import_file_summary), ImportService.FILE, status)
        showUpdates(updates.values.toList(), app.updates.available.any { status.isPending(it.dictionary.id) })
    }

    /** Shows the button for all updates: those [available], unless there are none left because it [isUpdating]. */
    private fun showUpdates(available: List<DictionaryUpdates.Update>, isUpdating: Boolean) {
        val updates = app.updates
        val busy = updates.checking || isUpdating && available.isEmpty()
        val current = updates.lastCheck != 0L && !updates.lastCheckFailed && available.isEmpty()
        updatesButton.showText(
            getString(
                when {
                    updates.checking -> R.string.updates_checking
                    busy -> R.string.updates_running
                    available.size > 1 -> R.string.action_update_all
                    current -> R.string.updates_none
                    else -> R.string.action_check_updates
                },
            ),
        )
        updatesButton.setTextColor(if (busy || current) ui.muted else ui.accent)
        updatesButton.isEnabled = !busy
        updatesButton.visibility = if (updates.hasUpdatable) View.VISIBLE else View.GONE
        updatesButton.setOnClickListener {
            if (available.size > 1) {
                askToNotify()
                available.forEach { it.install(this) }
            } else {
                checkingForUser = true
                updates.check()
            }
        }
        if (checkingForUser && !updates.checking) {
            checkingForUser = false
            if (updates.lastCheckFailed) Toast.makeText(this, R.string.updates_failed, Toast.LENGTH_LONG).show()
        }
    }

    /** The row of an installed dictionary: with a switch and a menu, and a button for its update if there is one. */
    private inner class InstalledRow(private var dictionary: InstalledDictionary) {
        val view = ListRow(this@DictionariesActivity)
        private var index = 0
        private var count = 0
        private var update: DictionaryUpdates.Update? = null

        @Suppress("DEPRECATION")
        private val toggle = Switch(this@DictionariesActivity).apply {
            isChecked = dictionary.enabled
            setOnCheckedChangeListener { _, checked -> if (checked != dictionary.enabled) app.dictionaries.setEnabled(dictionary.id, checked) }
        }
        private val more = ui.iconButton(R.drawable.ic_more, getString(R.string.action_more)) { showMenu() }
        private val updateButton = ui.text(getString(R.string.action_update), 13f, ui.chipText).apply {
            setBackgroundResource(R.drawable.bg_chip_button)
            setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5))
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                askToNotify()
                update?.install(context)
            }
        }

        init {
            view.setOnClickListener { showInfo(dictionary) }
            view.end.addView(toggle)
            view.end.addView(more)
            view.texts.addView(updateButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ui.dp(6)
                bottomMargin = ui.dp(4)
            })
        }

        fun show(d: InstalledDictionary, index: Int, count: Int, update: DictionaryUpdates.Update?, status: ImportState.Status) {
            dictionary = d
            this.index = index
            this.count = count
            this.update = update
            view.name = d.name
            val number = NumberFormat.getIntegerInstance()
            val language = getString(d.language.englishName)
            view.show(
                when {
                    d.terms > 0 -> getString(R.string.dictionary_details, language, number.format(d.terms))
                    d.kanji > 0 -> getString(R.string.dictionary_details_kanji, language, number.format(d.kanji))
                    else -> getString(R.string.dictionary_details_meta, language, number.format(d.termMeta))
                },
                d.id, status,
            )
            view.isDimmed = !d.enabled
            toggle.contentDescription = d.name
            if (toggle.isChecked != d.enabled) toggle.isChecked = d.enabled
            updateButton.visibility = if (update == null) View.GONE else View.VISIBLE
        }

        private fun move(delta: Int) {
            app.dictionaries.move(dictionary.id, delta)
            view.lift(MOVE_TIME)
        }

        private fun showMenu() {
            val d = dictionary
            val menu = PopupMenu(this@DictionariesActivity, more)
            fun add(title: Int, action: () -> Unit) = menu.menu.add(title).setOnMenuItemClickListener { action(); true }
            add(R.string.action_info) { showInfo(d) }
            if (index > 0) add(R.string.action_move_up) { move(-1) }
            if (index < count - 1) add(R.string.action_move_down) { move(1) }
            val languages = menu.menu.addSubMenu(getString(R.string.action_language, getString(d.language.englishName)))
            for (language in listOf(Language.JAPANESE, Language.CHINESE, Language.KOREAN, Language.OTHER)) {
                languages.add(1, 0, 0, language.englishName).setChecked(language == d.language).setOnMenuItemClickListener {
                    app.dictionaries.setLanguage(d.id, language)
                    true
                }
            }
            languages.setGroupCheckable(1, true, true)
            add(R.string.action_delete) { confirmDelete(d) }
            menu.show()
        }
    }

    private fun showInfo(d: InstalledDictionary) {
        val text = listOfNotNull(
            d.revision.takeIf { it.isNotBlank() },
            d.description,
            d.attribution,
            d.url,
        ).joinToString("\n\n")
        val message = ui.text(text, 14f, ui.text).apply {
            setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(4))
            setTextIsSelectable(true)
            Linkify.addLinks(this, Linkify.WEB_URLS)
            movementMethod = LinkMovementMethod.getInstance()
        }
        AlertDialog.Builder(this)
            .setTitle(d.name)
            .setView(ScrollView(this).apply { addView(message) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmDelete(d: InstalledDictionary) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.delete_confirm, d.name))
            .setPositiveButton(R.string.action_delete) { _, _ -> app.dictionaries.delete(d.id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- Views --------------------------------------------------------------------------------

    /** The heading of a card, with a [button] beside it. */
    private fun section(title: Int, button: View? = null) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ui.dp(48)
        setPadding(ui.dp(16), 0, ui.dp(8), 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) }
        addView(ui.text(getString(title), 14f, ui.muted).apply { typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (button != null) addView(button)
    }

    /** A card for rows, with lines between them. */
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        clipToOutline = true
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerPadding = ui.dp(16)
        dividerDrawable = GradientDrawable().apply {
            setColor(ui.divider)
            setSize(0, 1)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Makes the [rows] the only ones, in that order. */
    private fun LinearLayout.setRows(rows: List<View>) {
        if (childCount == rows.size && rows.indices.all { getChildAt(it) === rows[it] }) return
        removeAllViews()
        for (row in rows) {
            // (It may still be on its way out.)
            (row.parent as ViewGroup?)?.removeView(row)
            addView(row)
        }
    }

    private fun glide() = TransitionSet().apply {
        addTransition(ChangeBounds())
        addTransition(Fade(Fade.IN))
        addTransition(SlideAway())
        duration = MOVE_TIME
        interpolator = DecelerateInterpolator(1.5f)
    }

    /** Lets what goes fade away to the side. */
    private class SlideAway : Visibility() {
        init {
            mode = MODE_OUT
        }

        override fun onDisappear(sceneRoot: ViewGroup, view: View, startValues: TransitionValues, endValues: TransitionValues?): Animator =
            ObjectAnimator.ofPropertyValuesHolder(
                view,
                PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0f),
                PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, view.width * 0.3f),
            ).apply {
                // It may be shown again.
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.alpha = 1f
                        view.translationX = 0f
                    }
                })
            }
    }

    companion object {
        private const val REQUEST_FILE = 10
        private const val MOVE_TIME = 300L
    }
}
