package io.github.mgdx.rouelibre.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A snackbar's message is neither justified nor hyphenated (SPEC §7).
 *
 * The theme justifies every text view through `android:textViewStyle`, and
 * Material's snackbar text style says nothing of justification, so a two-line
 * message came out with its word spaces stretched bank to bank. Both themes are
 * read, because the dark one is declared apart rather than inherited and could
 * lose the line on its own.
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
    fun `the snackbar style turns justification and hyphenation off`() {
        val style = checkNotNull(styles("values/type.xml")[SNACKBAR_STYLE]) {
            "No $SNACKBAR_STYLE in values/type.xml."
        }
        assertEquals(
            "the snackbar's message is justified.",
            "none",
            style.item("android:justificationMode"),
        )
        assertEquals(
            "the snackbar's message is hyphenated.",
            "none",
            style.item("android:hyphenationFrequency"),
        )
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

        /** As `SnackbarAlignmentTest` asserts it on a telephone. */
        const val MESSAGE_LINES = 6

        /** The two declarations of the application's theme. */
        val THEMES = listOf("values/themes.xml", "values-night/themes.xml")
    }
}
