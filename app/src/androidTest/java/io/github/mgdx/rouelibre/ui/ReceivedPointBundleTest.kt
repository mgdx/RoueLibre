package io.github.mgdx.rouelibre.ui

import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.mgdx.rouelibre.core.geo.Coordinates
import io.github.mgdx.rouelibre.core.intent.PlaceRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A received point survives the bundle it waits in for its city's data
 * (SPEC §7.8): the storage screen's arguments, which the system writes out
 * when the process dies, and the answer of the question offering the city.
 *
 * Run on the device because [Bundle] is Android's own; the bundle is put
 * through a [Parcel], which is what the death of the process does to it.
 */
@RunWith(AndroidJUnit4::class)
class ReceivedPointBundleTest {

    @Test
    fun aPointWithALabelComesBackWhole() {
        val point = PlaceRequest.Point(Coordinates(48.8566, 2.3522), label = "Hôtel de Ville")

        assertEquals(point, roundTrip(point))
    }

    @Test
    fun aPointWithoutALabelComesBackWithout() {
        val point = PlaceRequest.Point(Coordinates(50.6366, 3.0635), label = null)

        val back = roundTrip(point)

        assertEquals(point, back)
        // Not an empty label: a point that came without one is named from the
        // index of its city, and "" would stand in the way.
        assertNull(back?.label)
    }

    @Test
    fun aBundleHoldingNoPointReadsAsNone() {
        assertNull(Bundle().readReceivedPoint())
    }

    private fun roundTrip(point: PlaceRequest.Point): PlaceRequest.Point? {
        val written = Bundle().apply { point.writeTo(this) }
        val parcel = Parcel.obtain()
        try {
            written.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val read = Bundle.CREATOR.createFromParcel(parcel)
            return read.readReceivedPoint()
        } finally {
            parcel.recycle()
        }
    }
}
