# Test plan on a device

Scenarios the JVM tests cannot reach, to be run on a phone before a release.
Each one names its set-up, what to do and what must be seen. The instrumented
tests uninstall the application with its city data (see `AGENTS.md`): run
these before them, not after.

## A received place whose city is not installed (SPEC §7.8)

**Set-up.** Lille installed and in service, Paris not installed. Move the map
by hand onto a street, away from the user's position, and note the framing.
The place sent is Paris: `geo:48.8566,2.3522`.

### Back from the storage screen

1. Send the link. The map shows the place outside, without moving, and asks
   "This place is in another city".
2. Press "Install its data". The storage screen opens on Paris and announces
   the weight.
3. Press Back before any download — then again, starting a download and
   pressing Back half-way.

Expected, both times:

- Lille is in service again; no map says its base map is missing.
- The map is exactly where it was left in the set-up: same street, same zoom,
  not the user's position.
- The place's pill is on the map, with the sentence saying it lies outside.
- No button of Paris's network shows on Lille's map, not even for a moment
  ("All bikes", the bike kind filter).
- Back from there leaves the application rather than uncovering a map of
  Paris.

The same with the toolbar's arrow instead of the Back gesture.

### Rotation on the storage screen

1. Send the link and press "Install its data".
2. Turn the phone, before the download and during it.
3. Let the download end.

Expected: the screen stays Paris's storage screen across each turn, and the
download is not given up. Once every set is in, the map opens on Paris and the
journey — or the search screen, with no known position — opens for the place.

Repeat with "Don't keep activities" on in the developer options and the
application sent to the background, so that the process dies: on its return the
storage screen still awaits the place, and Back still goes back to Lille.

### A new link while the storage screen is up

1. Send the link and press "Install its data".
2. Without leaving the storage screen, send a second link **into Paris**:
   `geo:48.8606,2.3376`.

Expected: the storage screen stays, the download goes on, and once Paris is
complete the journey opens for the **second** place.

3. Start again, and this time send a second link **into Lille**:
   `geo:50.6366,3.0635`.

Expected: Lille is in service again and the second link opens its journey in
Lille; the first place is not shown over it.

4. Start again, and send a link **into no city** (`geo:47.2,4.0`).

Expected: Lille is in service again, and the place is shown outside it with
the sentence saying so.

### The task closed from the recent applications

1. Send the link, press "Install its data", start the download.
2. Close the task from the recent applications.
3. Open the application from the launcher.

Expected, as SPEC §7.8 settles it: Paris, installed in part, is still the city
in service, and the application says what it lacks and offers the rest of the
download, as for any city installed in part. Nothing remembered the city left,
by design.

## The journey of a link that changed city (SPEC §7.8)

**Set-up.** Lille and Roquebike both installed, Lille in service.

1. Send `geo:36.7640,-2.6150`, with a known position in Roquetas, the
   application open, then again with it closed.

Expected: the application switches to Roquebike and the journey is computed
— never "No station known". On a slow connection the computation gives up
after fifteen seconds at most. Offline, the screen says at once that no
station is known.

## A link is not replayed from the recent applications (SPEC §7.8)

**Set-up.** No Roue Libre task open: close every card of it in the recent
applications (`adb shell am force-stop io.github.mgdx.rouelibre.debug` stops
the process but may leave the card in place). Lille installed and in service,
no welcome or what's-new screen pending.

1. Send a link:

   ```
   adb shell am start -f 0x10000000 -a android.intent.action.VIEW -d "'geo:0,0?q=50.6372,3.0633(Gare)'" -n io.github.mgdx.rouelibre.debug/io.github.mgdx.rouelibre.ui.MainActivity
   ```

   The journey to "Gare" opens.
2. Back (the map), Back (the application closes).
3. Open the recent applications and touch Roue Libre's card.
4. Close Roue Libre's card in the recent applications, then repeat steps
   1–3 with an unreadable link:

   ```
   adb shell am start -f 0x10000000 -a android.intent.action.VIEW -d geo:999,999 -n io.github.mgdx.rouelibre.debug/io.github.mgdx.rouelibre.ui.MainActivity
   ```

   The application says the link cannot be read. No journey opens this
   time, so at step 2 press Back until the application closes.

Expected: the application opens on its first screen, as from its icon — no
journey to "Gare", no sentence about an unreadable link. A link sent again
afterwards still opens its journey.

Variant, for the city proposal (SPEC §15.1): location allowed, the device
standing in another served city, with a size announced in the catalogue, whose
network is not in service (a mock position will do), and that proposal never
declined before (a refusal is remembered, see
`AppContainer.rememberCityProposal` and the KDoc of
`MainActivity.proposeCityHere`). Start from the set-up — every card closed and
the process stopped (`adb shell am force-stop
io.github.mgdx.rouelibre.debug`), so that no earlier run has already made the
proposal — then follow steps 1–3, pressing Back at step 2 until the
application closes, without launching from the icon or pressing "locate me" in
between: reopening from the recent applications puts that proposal as any
launch from the icon does — the old link no longer holds it back.
