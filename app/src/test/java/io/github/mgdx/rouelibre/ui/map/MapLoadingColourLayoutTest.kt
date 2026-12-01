package io.github.mgdx.rouelibre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every map view in the application loads on the land of our own style, never
 * on MapLibre's light cream (SPEC §7.0).
 *
 * MapLibre lays a plain colour over its view until the style has loaded and
 * three frames have been rendered, and left to itself that colour is #F0E9E1
 * in every theme: on a cold start in the dark theme it stood for a second and
 * a half between the opening's green and the dark map. The colour is read from
 * the layout when the view is built, so it is the layouts that are held to it —
 * all of them, so that a map added to a new screen cannot bring the flash back.
 *
 * Written as `JourneyFieldEdgeTest` is written: the layouts are read from the
 * files the build ships, with no Android runtime (SPEC §14). The instrumented
 * `MapLoadingColourTest` checks the inflated view on a telephone.
 */
class MapLoadingColourLayoutTest {

    @Test
    fun `every map view loads on the land of the style`() {
        val maps = layouts().flatMap { file ->
            root(file).descendantsAndSelf()
                .filter { it.tagName.endsWith("MapView") }
                .map { file.relativeTo(resources()).path to it }
        }
        // Were the map views ever renamed, an empty list would pass in silence.
        assertTrue("No map view found in the layouts.", maps.isNotEmpty())
        maps.forEach { (layout, map) ->
            assertEquals(
                "$layout: the map view loads on MapLibre's own colour.",
                "@color/map_land",
                map.getAttribute("app:maplibre_foregroundLoadColor"),
            )
        }
    }

    private fun layouts(): List<File> = resources()
        .listFiles { directory -> directory.isDirectory && directory.name.startsWith("layout") }
        .orEmpty()
        .flatMap { directory ->
            directory.listFiles { file -> file.extension == "xml" }.orEmpty().toList()
        }

    private fun root(file: File): Element = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(file)
        .documentElement

    private fun Element.children(): List<Element> = (0 until childNodes.length)
        .map { childNodes.item(it) }
        .filterIsInstance<Element>()

    private fun Element.descendantsAndSelf(): List<Element> =
        listOf(this) + children().flatMap { it.descendantsAndSelf() }

    private fun resources(): File = File(
        checkNotNull(System.getProperty("rouelibre.locales")) {
            "The resource directory was not handed to the test."
        },
    )
}
