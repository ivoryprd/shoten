package io.github.ivoryprd.shoten.render

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ResultsViewTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val view = ResultsView(activity).also { activity.setContentView(it) }
    private var rendered = 0
    private val fold = GlossBlock.Fold("\uFFFCExamples 2", 0, isOpen = false) {
        rendered++
        listOf(GlossBlock.Text("first example"), GlossBlock.Text("second example"))
    }

    private fun bind() {
        val group = RenderedGroup("열리다", null, "열리다", null, null, listOf(RenderedEntry("KRDICT", null, listOf(GlossBlock.Text("open"), fold))), Locale.KOREAN)
        view.bind(RenderedResult(LookupResult.empty("열리다", Language.KOREAN), listOf(group), emptyList()))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun texts(of: View = view): List<TextView> = when {
        of.visibility != View.VISIBLE -> emptyList()
        of is ViewGroup -> (0 until of.childCount).flatMap { texts(of.getChildAt(it)) }
        else -> listOfNotNull(of as? TextView)
    }

    private fun shown() = texts().map { it.text.toString() }.filter { "example" in it }

    private fun tap() {
        texts().single { "Examples" in it.text }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun foldedSectionsOpenAndClose() {
        bind()
        assertEquals(emptyList<String>(), shown())
        // Not even rendered before they are asked for, and only once.
        assertEquals(0, rendered)
        tap()
        assertTrue(fold.isOpen)
        assertEquals(listOf("first example", "second example"), shown())
        tap()
        assertFalse(fold.isOpen)
        assertEquals(emptyList<String>(), shown())
        tap()
        assertEquals(2, shown().size)
        assertEquals(1, rendered)
        // Shown again, it is as it was left.
        bind()
        assertEquals(2, shown().size)
        // Screen readers don't read the arrow.
        assertEquals("Examples 2", texts().single { "Examples" in it.text }.contentDescription.toString())
    }
}
