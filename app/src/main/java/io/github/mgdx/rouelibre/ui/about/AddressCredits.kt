package io.github.mgdx.rouelibre.ui.about

import io.github.mgdx.rouelibre.core.config.ActiveCity
import io.github.mgdx.rouelibre.core.config.AddressSource

/**
 * The producers the "about" screen credits for the addresses (SPEC §4.5).
 *
 * The city served names its own, from its configuration: France's Base
 * Adresse Nationale, or the OpenStreetMap extract every other country's
 * addresses are read from (SPEC §4.3). The screen credited the first whatever
 * the city, which was false for Roquetas de Mar, for Schleswig, and for most of
 * the catalogue.
 *
 * **With no city served, both are credited.** That is the first launch, before
 * any city is chosen, and a city the application no longer serves, withdrawn
 * from the catalogue or absent from this version — whose address index may
 * still sit on the device, and whose source is then not read. A credit is
 * owed, not offered, so it is never
 * dropped on a guess: both sources the application reads addresses from are
 * named, which is what the screen says of the application as a whole. A served
 * city whose configuration names no source this version knows is the same
 * case, and answered the same way.
 */
fun addressCredits(city: ActiveCity): Set<AddressSource> {
    val source = (city as? ActiveCity.Served)?.configuration?.addressSource
    return if (source == null) AddressSource.entries.toSet() else setOf(source)
}
