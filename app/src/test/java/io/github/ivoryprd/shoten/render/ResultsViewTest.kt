package io.github.ivoryprd.shoten.render

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import io.github.ivoryprd.shoten.lookup.Language
import io.github.ivoryprd.shoten.lookup.LookupResult
import io.github.ivoryprd.shoten.reverse.MeaningQuery
import io.github.ivoryprd.shoten.testing.idle
import io.github.ivoryprd.shoten.testing.shownIn
import io.github.ivoryprd.shoten.testing.visibleTexts
import io.github.ivoryprd.shoten.testing.visibleViews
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

    private fun texts(of: View = view): List<TextView> = visibleTexts(of)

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

    @Test
    fun wordsAreListedAndOpenWhenTapped() {
        val opened = ArrayList<String>()
        val words = (1..30).map { i ->
            val gist = RenderedEntry("Jitendex", null, listOf(GlossBlock.Text("meaning $i")))
            RenderedGroup("語$i", null, "語$i", null, null, listOf(gist), Locale.JAPANESE) { opened.add("語$i") }
        }
        val result = LookupResult("meaning", Language.JAPANESE, emptyList(), emptyList(), meaning = MeaningQuery("meaning"))
        view.bind(RenderedResult(result, words, emptyList()))
        assertEquals(listOf("語1", "meaning 1", "語2", "meaning 2"), shownIn(view).take(4))
        assertFalse(view.showsAll)
        assertEquals("Show 18 more", shownIn(view).last())
        visibleViews(view).first { it.hasOnClickListeners() }.performClick()
        assertEquals(listOf("語1"), opened)
        texts().last().performClick()
        idle()
        assertTrue(view.showsAll)
        assertEquals(60, shownIn(view).size)
        // Back in the list, all of them are there again.
        view.bind(RenderedResult(result, words, emptyList()), all = true)
        assertEquals(60, shownIn(view).size)
    }

    @Test
    fun messagesCanHaveAButton() {
        var pressed = 0
        view.showMessage("Nothing.", "Do something") { pressed++ }
        assertEquals(listOf("Nothing.", "Do something"), shownIn(view))
        texts().last().performClick()
        assertEquals(1, pressed)
        view.showMessage("Nothing.")
        assertEquals(listOf("Nothing."), shownIn(view))
    }
}
