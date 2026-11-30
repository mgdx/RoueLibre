package io.github.mgdx.rouelibre.ui.map

import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * A value that belongs to one loaded map style, released as soon as it is
 * replaced or cleared.
 *
 * What a style hands out — its sources, and the displays drawing into them —
 * dies with it: a frame drawn into the sources of a replaced style reaches
 * freed native memory. Releasing at the assignment itself, rather than at each
 * place a style is swapped or a view destroyed, leaves no swap that forgets to.
 *
 * @param release stops whatever the old value would still do to its style.
 */
internal class PerStyle<T : Any>(private val release: (T) -> Unit) : ReadWriteProperty<Any?, T?> {

    private var current: T? = null

    override fun getValue(thisRef: Any?, property: KProperty<*>): T? = current

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T?) {
        val old = current
        current = value
        if (old != null && old !== value) release(old)
    }
}
