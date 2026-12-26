package io.github.ivoryprd.shoten.testing

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** The views that can be seen in [of], from the top. */
fun visibleViews(of: View): List<View> = when {
    of.visibility != View.VISIBLE -> emptyList()
    of is ViewGroup -> listOf<View>(of) + (0 until of.childCount).flatMap { visibleViews(of.getChildAt(it)) }
    else -> listOf(of)
}

fun visibleTexts(of: View): List<TextView> = visibleViews(of).filterIsInstance<TextView>()

/** What the texts that can be seen in [of] say. */
fun shownIn(of: View): List<String> = visibleTexts(of).map { it.text.toString() }.filter { it.isNotEmpty() }

/** Lets everything that was posted to the main thread happen, and what is to within [millis]. */
fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
