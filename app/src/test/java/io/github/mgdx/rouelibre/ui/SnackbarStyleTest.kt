package io.github.mgdx.rouelibre.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A snackbar's message is justified and hyphenated like all running text
 * (SPEC §7), and runs to six lines.
 *
 * The theme justifies every text view through `android:textViewStyle`, but a
 * snackbar's message does not get it from there: Material's layout quotes the
 * snackbar style explicitly, and that style's framework parent
 * `android:Widget.TextView` turns hyphenation off (checked on API 35 to 37).
 * So the house snackbar style sets both itself, with the values of the
 * running text. Both themes are read, because the dark one is declared apart
 * rather than inherited and could lose the line on its own.
 *
 * Written as `JourneyFieldEdgeTest` is written: the resources are read from the
 * files the build ships, with no Android runtime (SPEC §14). The instrumented
 * `SnackbarAlignmentTest` checks the snackbar built on a telephone.
 */
class SnackbarStyleTest {

    @Test
    fun `both themes dress a snackbar's message with the house style`() {
        THEMES.forEach { path ->
            val theme = styles(path).getValue("Theme.RoueLibre")
            assertEquals(
                "$path: the snackbar's message is not dressed by the house style.",
                "@style/$SNACKBAR_STYLE",
                theme.item("snackbarTextViewStyle"),
            )
        }
    }

    @Test
    fun `the snackbar style justifies and hyphenates as running text does`() {
        val style = checkNotNull(styles("values/type.xml")[SNACKBAR_STYLE]) {
            "No $SNACKBAR_STYLE in values/type.xml."
        }
        val text = checkNotNull(styles("values/type.xml")[TEXT_STYLE]) {
            "No $TEXT_STYLE in values/type.xml."
        }
        SHARED_WITH_TEXT.forEach { name ->
            assertNotNull("the snackbar style leaves $name to its parents.", style.item(name))
            assertEquals(
                "the snackbar style sets $name apart from the running text.",
                text.item(name),
                style.item(name),
            )
        }
    }

    @Test
    fun `the running text is justified and hyphenated`() {
        THEMES.forEach { path ->
            assertEquals(
                "$path: running text is no longer dressed by the house style.",
                "@style/$TEXT_STYLE",
                styles(path).getValue("Theme.RoueLibre").item("android:textViewStyle"),
            )
        }
        val text = checkNotNull(styles("values/type.xml")[TEXT_STYLE]) {
            "No $TEXT_STYLE in values/type.xml."
        }
        assertEquals("inter_word", text.item("android:justificationMode"))
        assertEquals("normal", text.item("android:hyphenationFrequency"))
    }

    /**
     * Material holds a message to two lines, and an action button beside it
     * takes its width out of them: the French refusal of location, with its
     * "Settings", stopped at "Tu peux l'autoriser da…". Set on the style, so
     * that every snackbar of the application has the room, whoever raises it.
     */
    @Test
    fun `the snackbar style lets a message run to six lines`() {
        val style = checkNotNull(styles("values/type.xml")[SNACKBAR_STYLE]) {
            "No $SNACKBAR_STYLE in values/type.xml."
        }
        assertEquals(
            "the snackbar's message is not let run to $MESSAGE_LINES lines.",
            MESSAGE_LINES.toString(),
            style.item("android:maxLines"),
        )
    }

    private fun styles(path: String): Map<String, Element> = root(resource(path)).children()
        .filter { it.tagName == "style" }
        .associateBy { it.getAttribute("name") }

    private fun Element.item(name: String): String? = children()
        .firstOrNull { it.tagName == "item" && it.getAttribute("name") == name }
        ?.textContent
        ?.trim()

    private fun root(file: File): Element = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(file)
        .documentElement

    private fun Element.children(): List<Element> = (0 until childNodes.length)
        .map { childNodes.item(it) }
        .filterIsInstance<Element>()

    private fun resource(path: String): File = File(
        checkNotNull(System.getProperty("rouelibre.locales")) {
            "The resource directory was not handed to the test."
        },
        path,
    )

    private companion object {
        const val SNACKBAR_STYLE = "Widget.RoueLibre.Snackbar.TextView"

        /** The theme's running text, whose settings a snackbar's message copies. */
        const val TEXT_STYLE = "Widget.RoueLibre.Text"

        /** What the snackbar style sets as the theme's running text sets it. */
        val SHARED_WITH_TEXT = listOf("android:justificationMode", "android:hyphenationFrequency")

        /** As `SnackbarAlignmentTest` asserts it on a telephone. */
        const val MESSAGE_LINES = 6

        /** The two declarations of the application's theme. */
        val THEMES = listOf("values/themes.xml", "values-night/themes.xml")
    }
}
