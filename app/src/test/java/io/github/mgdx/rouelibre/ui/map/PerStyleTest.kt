package io.github.mgdx.rouelibre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Tests the holder that releases what a replaced map style handed out.
 *
 * The defect it exists for: reloading the style replaced the layers without
 * stopping the old position display, whose pending greying then drew into the
 * sources of a style already gone.
 */
class PerStyleTest {

    private class Display {
        var cancelled = 0
        fun cancel() {
            cancelled++
        }
    }

    private class Holder {
        var display: Display? by PerStyle { it.cancel() }
    }

    @Test
    fun `replacing the value releases the old one, and only it`() {
        val holder = Holder()
        val old = Display()
        val new = Display()
        holder.display = old

        holder.display = new

        assertEquals(1, old.cancelled)
        assertEquals(0, new.cancelled)
        assertSame(new, holder.display)
    }

    @Test
    fun `clearing the value releases it`() {
        val holder = Holder()
        val old = Display()
        holder.display = old

        holder.display = null

        assertEquals(1, old.cancelled)
        assertEquals(null, holder.display)
    }

    @Test
    fun `clearing twice, or setting the same value again, releases nothing more`() {
        val holder = Holder()
        val kept = Display()
        holder.display = kept
        holder.display = kept
        assertEquals(0, kept.cancelled)

        holder.display = null
        holder.display = null
        assertEquals(1, kept.cancelled)
    }
}
