package io.github.ivoryprd.shoten.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import io.github.ivoryprd.shoten.R
import io.github.ivoryprd.shoten.dict.ImportService
import io.github.ivoryprd.shoten.dict.ImportState
import io.github.ivoryprd.shoten.render.ResultsView

/**
 * A row of a list in a card: a [name], a line about it and, at its [end], what can be done with it.
 * While a job of the [ImportService] is about it, the row shows how far that is and has a button
 * to cancel it.
 */
@SuppressLint("ViewConstructor")
class ListRow(context: Context, name: CharSequence = "") : FrameLayout(context) {
    private val ui = ResultsView.Ui(context)
    private val nameView = ui.text(name, 16f, ui.text)
    private val line = ui.text("", 14f, ui.muted)
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val close = ui.iconButton(R.drawable.ic_close, context.getString(R.string.action_cancel)) { onClose() }
    private var onClose = {}

    /** The background, seen only while the row is lifted: otherwise it is that of the card. */
    private val surface = ColorDrawable(context.getColor(R.color.surface)).apply { alpha = 0 }

    /** The [name] and the line about it. More can be added below. */
    val texts = LinearLayout(context)

    /** What is at the end, unless there is something to cancel. */
    val end = LinearLayout(context)

    var name: CharSequence
        get() = nameView.text
        set(value) = nameView.showText(value)

    /** Whether the texts look as if they were switched off. */
    var isDimmed = false
        set(value) {
            if (value == field) return
            field = value
            val alpha = if (value) 0.5f else 1f
            if (isLaidOut) texts.animate().alpha(alpha).setDuration(200).start() else texts.alpha = alpha
        }

    init {
        val highlight = TypedValue().also { context.theme.resolveAttribute(android.R.attr.colorControlHighlight, it, true) }
        background = RippleDrawable(
            if (highlight.resourceId != 0) context.getColorStateList(highlight.resourceId) else ColorStateList.valueOf(highlight.data),
            surface,
            ColorDrawable(Color.WHITE),
        )
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(nameView)
        texts.addView(line)
        end.gravity = Gravity.CENTER_VERTICAL
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(64)
            setPadding(ui.dp(16), ui.dp(8), ui.dp(6), ui.dp(8))
            addView(texts, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(end)
            addView(close)
        }
        addView(row)
        bar.max = MAX_PROGRESS
        // It lies on the lower edge (the bar itself is in the middle of a higher view).
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(16), Gravity.BOTTOM).apply {
            setMargins(ui.dp(16), 0, ui.dp(16), -ui.dp(6))
        })
        close.visibility = View.GONE
        bar.visibility = View.INVISIBLE
    }

    /** Shows [icon] at the end, for what a tap on the row does ([action], as screen readers tell it). */
    fun setAction(icon: Int, action: String, onClick: () -> Unit) {
        end.addView(ui.iconButton(icon, "") {}.apply {
            background = null
            isClickable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        setOnClickListener { onClick() }
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (isClickable) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, action))
            }
        }
    }

    /**
     * Shows what [job] is at while it is under way, or why it failed (which [onDismiss] puts away,
     * if given), or else [text].
     */
    fun show(text: CharSequence, job: String, status: ImportState.Status, onDismiss: (() -> Unit)? = null) {
        val pending = status.isPending(job)
        val running = status.isRunning(job)
        val failure = if (pending) null else status.failures[job]
        line.showText(if (pending) status.describe(context, job) else failure ?: text)
        line.setTextColor(if (failure != null) ui.error else ui.muted)
        bar.visibility = if (running) View.VISIBLE else View.INVISIBLE
        if (running) {
            bar.isIndeterminate = status.fraction < 0
            val progress = (status.fraction * MAX_PROGRESS).toInt()
            if (progress >= 0) bar.setProgress(progress, progress > bar.progress)
        }
        val dismissible = failure != null && onDismiss != null
        close.visibility = when {
            running && status.step == ImportState.Step.CANCELLING -> View.INVISIBLE
            pending || dismissible -> View.VISIBLE
            else -> View.GONE
        }
        close.contentDescription = context.getString(if (dismissible) R.string.action_dismiss else R.string.action_cancel)
        onClose = if (dismissible) onDismiss!! else ({ ImportService.cancel(context, job) })
        end.visibility = if (close.visibility == View.GONE) View.VISIBLE else View.GONE
        if (hasOnClickListeners()) isClickable = !pending
    }

    /** Lifts the row above the others for the [time] (in ms) that it moves past them. */
    fun lift(time: Long) {
        surface.alpha = 255
        translationZ = ui.dp(6).toFloat()
        animate().translationZ(0f).setStartDelay(time).setDuration(time / 2).withEndAction { surface.alpha = 0 }.start()
    }

    companion object {
        private const val MAX_PROGRESS = 1000
    }
}
