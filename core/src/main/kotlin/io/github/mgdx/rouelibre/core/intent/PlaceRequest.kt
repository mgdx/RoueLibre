package io.github.mgdx.rouelibre.core.intent

import io.github.mgdx.rouelibre.core.geo.Coordinates

/**
 * A place received from another application (SPEC §7.8).
 *
 * Two forms only, because they call for two different follow-ups: a point is
 * already located, a search still has to be resolved by the address index — on
 * the device, without a single request going out.
 */
public sealed interface PlaceRequest {

    /** The label received, if there was one. */
    public val label: String?

    /**
     * A point designated by its coordinates.
     *
     * @property coordinates the place aimed at.
     * @property label what the sender said about it, to be shown rather than
     *   raw coordinates.
     */
    public data class Point(
        public val coordinates: Coordinates,
        override val label: String? = null,
    ) : PlaceRequest

    /**
     * A place described in words, to be looked up in the index.
     *
     * The text is **finished**: it comes whole from another application, and
     * nobody is going to add a letter to it. The index is therefore searched
     * for the words themselves — see `WordMatching.WholeWords` — failing which
     * a sentence naming no address at all would still be fitted to the street
     * it happens to begin like.
     *
     * **And the text is usually more than an address.** "Meet me here: 12 rue
     * Nationale, Lille" is what a share really looks like; asked for whole, it
     * matched nothing, one word of the phrase being enough to rule out the
     * street the rest of it names. So where the finished text answers nothing,
     * the sentence is read through a second time —
     * `WordMatching.WholeWordsInSentence` — and what that finds is **offered**:
     * the words around the address were not read, so the street they surround
     * is a guess, and a guess is put to the user rather than followed
     * (SPEC §7.8).
     *
     * @property text what the sender wrote.
     */
    public data class Search(public val text: String) : PlaceRequest {
        override val label: String? get() = text
    }
}

/**
 * Parses a `geo:` or `google.navigation:` URI (SPEC §7.8).
 *
 * Every form met in practice is accepted, because none of them is rare:
 *
 * ```
 * geo:50.6371,3.0630
 * geo:50.6371,3.0630?z=17
 * geo:50.6371,3.0630,20;crs=wgs84;u=35
 * geo:0,0?q=50.6371,3.0630
 * geo:0,0?q=50.6371,3.0630(Grand-Place)
 * geo:0,0?q=12+rue+Nationale+Lille
 * google.navigation:q=50.6371,3.0630
 * ```
 *
 * The leading `geo:0,0` is an established convention: it means "the point is in
 * the query, not here". Taking it literally would send the user out into the
 * Gulf of Guinea.
 *
 * @param uri the URI received, as it came.
 * @return the place requested, or `null` if the URI describes nothing usable.
 */
public fun parsePlaceUri(uri: String): PlaceRequest? {
    val trimmed = uri.trim()
    val scheme = trimmed.substringBefore(':', missingDelimiterValue = "").lowercase()
    val body = trimmed.substringAfter(':', missingDelimiterValue = "")
    if (body.isEmpty()) return null

    return when (scheme) {
        "geo" -> parseGeoBody(body)
        "google.navigation" -> parseQuery(parametersOf(body)["q"])
        "http", "https" -> parseWebMapLink(trimmed)
        else -> null
    }
}

/**
 * Extracts a place from a web map link (SPEC §7.8).
 *
 * These links cannot be verified automatically: the domains involved do not
 * belong to the project, and since Android 12 they only reach the application
 * if the user allows it in the system settings. The procedure is explained in
 * the "about" screen and in the `README.md`, failing which the behaviour would
 * look like a defect.
 *
 * Three spellings cover most of what circulates:
 *
 * ```
 * https://www.google.com/maps/@50.6371,3.0630,17z
 * https://www.google.com/maps?q=50.6371,3.0630
 * https://www.openstreetmap.org/#map=17/50.6371/3.0630
 * ```
 *
 * Nothing is downloaded to resolve them: a shortened link, whose place only
 * appears after a redirect, is therefore not recognised. Following the redirect
 * would send a request to a third party — and tell it where the user is going,
 * which constraint C3 forbids.
 */
private fun parseWebMapLink(uri: String): PlaceRequest? {
    AT_COORDINATES.find(uri)?.let { match ->
        parseCoordinates("${match.groupValues[1]},${match.groupValues[2]}")
            ?.let { return PlaceRequest.Point(it) }
    }
    OSM_HASH_COORDINATES.find(uri)?.let { match ->
        parseCoordinates("${match.groupValues[1]},${match.groupValues[2]}")
            ?.let { return PlaceRequest.Point(it) }
    }
    // A web link's "q=" sometimes carries coordinates, sometimes an address;
    // both resolve as they do elsewhere.
    return parseQuery(parametersOf(uri.substringAfter("://"))["q"])
}

/** "/@50.6371,3.0630" — the Google Maps spelling. */
private val AT_COORDINATES = Regex("""@(-?\d{1,3}\.\d+),(-?\d{1,3}\.\d+)""")

/** "#map=17/50.6371/3.0630" — the OpenStreetMap one. */
private val OSM_HASH_COORDINATES =
    Regex("""#map=[\d.]+/(-?\d{1,3}\.\d+)/(-?\d{1,3}\.\d+)""")

/**
 * Reads the body of a `geo:` URI, as RFC 5870 writes it.
 *
 * Its path may carry an altitude after the two coordinates
 * (`geo:50.6371,3.0630,20`) and parameters after a semicolon
 * (`geo:50.6371,3.0630;u=35`, `geo:50.6371,3.0630;crs=wgs84`). Neither says
 * where to go any more than the pair does: the altitude, the uncertainty and
 * any other `;` parameter are ignored. A reference system other than WGS 84 —
 * or a `crs` given without a value — is refused, though, and the whole link
 * with it, query included (`geo:0,0;crs=x?q=12+rue+Nationale` reads as
 * nothing): the same numbers would name another place, and a sender writing in
 * another system is not one whose query can be trusted to be in this one.
 * The name and value of a parameter are percent-decoded and trimmed before
 * they are compared, so `;crs=wgs%384` is WGS 84 and `; cr%73 =epsg2154` is
 * not.
 *
 * Only what follows a `?` is a query: a `&q=` written in the path is part of a
 * parameter, not a destination.
 */
private fun parseGeoBody(body: String): PlaceRequest? {
    val path = body.substringBefore('?')
    val coordinates = path.substringBefore(';')
    if (namesForeignSystem(path)) return null
    val parameters = if ('?' in body) parametersOf(body) else emptyMap()

    // The query wins over the path: when both are present, the path only
    // carries the conventional "0,0".
    parseQuery(parameters["q"])?.let { return it }
    return parseCoordinates(coordinates, allowAltitude = true)?.let { PlaceRequest.Point(it) }
}

/**
 * Whether the path of a `geo:` URI names a reference system other than WGS 84,
 * or a `crs` without a value.
 *
 * Every `crs` is checked, not the last one: a link naming two systems names one
 * that is not WGS 84, whatever their order.
 */
private fun namesForeignSystem(path: String): Boolean = path.split(';').drop(1).any { parameter ->
    val name = decodeUriComponent(parameter.substringBefore('='), plusIsSpace = false).trim()
    val value = decodeUriComponent(
        parameter.substringAfter('=', missingDelimiterValue = ""),
        plusIsSpace = false,
    ).trim()
    name.equals("crs", ignoreCase = true) && !value.equals("wgs84", ignoreCase = true)
}

/** Whether [uri] is a `geo:` URI refused for its reference system. */
private fun isGeoUnderForeignSystem(uri: String): Boolean =
    uri.substringBefore(':', missingDelimiterValue = "").equals("geo", ignoreCase = true) &&
        namesForeignSystem(uri.substringAfter(':').substringBefore('?'))

/**
 * Parses the value of a `q` parameter.
 *
 * It carries either coordinates, possibly followed by a label in parentheses,
 * or an address in words.
 */
private fun parseQuery(rawQuery: String?): PlaceRequest? {
    val query = rawQuery?.let(::decodeUriComponent)?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null

    val label = query.substringAfter('(', missingDelimiterValue = "")
        .substringBeforeLast(')')
        .trim()
        .takeIf { it.isNotEmpty() }
    val beforeLabel = query.substringBefore('(').trim()

    parseCoordinates(beforeLabel)?.let { return PlaceRequest.Point(it, label) }
    return PlaceRequest.Search(query)
}

/**
 * Reads a "latitude,longitude" pair.
 *
 * @param allowAltitude whether a third number, the altitude, may follow the
 *   pair. Only the path of a `geo:` URI writes one (RFC 5870); a `q=`
 *   holding three numbers is not a point.
 * @return the coordinates, or `null` if the text is not a plausible pair. A
 *   value outside the earth's bounds is refused rather than clamped: it betrays
 *   another convention, not a position.
 */
private fun parseCoordinates(text: String, allowAltitude: Boolean = false): Coordinates? {
    val parts = text.split(',')
    when (parts.size) {
        2 -> Unit
        3 -> if (!allowAltitude || parts[2].trim().toDoubleOrNull() == null) return null
        else -> return null
    }
    val latitude = parts[0].trim().toDoubleOrNull() ?: return null
    val longitude = parts[1].trim().toDoubleOrNull() ?: return null
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
    // "geo:0,0" is the conventional header of a URI whose place is in the
    // query; it is not a destination in the middle of the Atlantic.
    if (latitude == 0.0 && longitude == 0.0) return null
    return Coordinates(latitude, longitude)
}

private fun parametersOf(body: String): Map<String, String> {
    // "geo:" separates its parameters with a question mark, but
    // "google.navigation:" puts them straight in the body: both forms occur,
    // and the second has no separator to look for.
    val query = if ('?' in body) body.substringAfter('?') else body
    if (query.isEmpty()) return emptyMap()
    return query.split('&').mapNotNull { parameter ->
        val name = parameter.substringBefore('=', missingDelimiterValue = "")
        val value = parameter.substringAfter('=', missingDelimiterValue = "")
        if (name.isEmpty() || value.isEmpty()) null else name.lowercase() to value
    }.toMap()
}

/**
 * Decodes URI escapes, without depending on Android.
 *
 * The business module does not know `Uri.decode`; it must stay compilable and
 * testable on the JVM (SPEC §14). A `+` means a space, as in an HTTP query —
 * that is how mapping applications write their addresses. The `;` parameters of
 * a `geo:` path are not a query: RFC 5870 keeps their `+` literal, hence
 * [plusIsSpace].
 *
 * **An escape carries a byte, not a character.** A run of them is gathered and
 * decoded as UTF-8 in one go, since that is the encoding a URI escapes in: "é"
 * travels as `%C3%A9`, two escapes for one letter. Reading each of them as a
 * character of its own turned "Église" into "Ãglise" — which is what "rue de
 * l'Hôpital" arrived as, from an application sharing an accented address, and
 * from this one handing a station's name over to a navigation application
 * (SPEC §7.4).
 */
private fun decodeUriComponent(value: String, plusIsSpace: Boolean = true): String {
    val decoded = StringBuilder(value.length)
    val escaped = mutableListOf<Byte>()

    fun flushEscapes() {
        if (escaped.isEmpty()) return
        decoded.append(escaped.toByteArray().toString(Charsets.UTF_8))
        escaped.clear()
    }

    var index = 0
    while (index < value.length) {
        val character = value[index]
        val code = if (character == '%' && index + 2 < value.length) {
            // Two hexadecimal digits and nothing else: toIntOrNull alone would
            // take "%-1" or "%+1" for an escape, a sign being a number to it.
            value.substring(index + 1, index + 3)
                .takeIf { digits -> digits.all { it in HEX_DIGITS } }
                ?.toInt(radix = 16)
        } else {
            null
        }
        when {
            code != null -> {
                escaped.add(code.toByte())
                index += 3
            }

            else -> {
                flushEscapes()
                decoded.append(if (character == '+' && plusIsSpace) ' ' else character)
                index++
            }
        }
    }
    flushEscapes()
    return decoded.toString()
}

private const val HEX_DIGITS = "0123456789abcdefABCDEF"

/**
 * Looks for a place inside shared text (SPEC §7.8).
 *
 * This is the commonest case in practice: an address received over a messaging
 * application, then shared into this one. A coordinate pair and a pasted `geo:`
 * URI are picked out of the middle of a sentence; anything else is handed on as
 * it came, for the index to answer or not.
 *
 * The punctuation a sentence closes a URI with — `geo:50.6371,3.0630.`,
 * `(geo:…)`, `<geo:…>` — is not part of it, and is left out before it is read;
 * a bracket the link opened itself, `q=Gare+(Lille)`, is kept.
 *
 * A `geo:` URI refused **for its reference system** — a `crs` other than
 * `wgs84`, or one without a value — is taken out of the text before the rest
 * is read: neither its numbers nor its query are a place given in WGS 84. That
 * case alone: any other URI that cannot be read stays in the text, which is
 * read around it as above. What the text says beside the URI taken out is still
 * read too. Where taking them out leaves neither a letter nor a digit — a text
 * holding nothing else, or nothing but punctuation besides — the text is handed
 * on as a search, the links' queries left out, which is expected to find
 * nothing and say so, with the text in the search field (SPEC §7.8).
 *
 * Nothing here decides whether the text holds an address, nor cuts the sentence
 * down to one: the index alone knows the streets, and it is asked the question
 * in the terms of a finished text, then of a sentence (see
 * [PlaceRequest.Search]). A text naming no address comes back empty from both,
 * which is what the screen has to say.
 *
 * @param text the shared text, as it came.
 * @return the place recognised, or `null` if the text is empty.
 */
public fun findPlaceInText(text: String): PlaceRequest? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null

    // A URI pasted into the text is still a URI: recognising it avoids looking
    // up "geo:50.6371,3.0630" in the address index.
    val found = URI_IN_TEXT.findAll(trimmed).toList()
    found.forEach { match ->
        parsePlaceUri(withoutClosingPunctuation(match.value))?.let { return it }
    }

    // A link refused for its reference system is set aside whole, as it was
    // found, punctuation included: its numbers, read again as a bare pair,
    // would be taken for WGS 84 when the link said otherwise (SPEC §7.8).
    // Spaces left doubled are made single again; line breaks are kept.
    val foreign = found.filter { isGeoUnderForeignSystem(withoutClosingPunctuation(it.value)) }
    val rest = if (foreign.isEmpty()) {
        trimmed
    } else {
        trimmed.replacing(foreign) { "" }
            .replace(DOUBLED_SPACES, " ")
            .trim()
    }
    // Nothing left but such links: the text is handed on to the search, for it
    // to say it finds nothing — never to have their numbers read. Their query
    // is left out, so that the words of an address it held, in another system,
    // are not offered either. Punctuation left behind, the "(" of
    // "(geo:…)", is nothing left.
    if (rest.none { it.isLetterOrDigit() }) {
        return PlaceRequest.Search(trimmed.replacing(foreign) { it.substringBefore('?') })
    }

    COORDINATES_IN_TEXT.find(rest)?.let { match ->
        val latitude = match.groupValues[1].toDoubleOrNull()
        val longitude = match.groupValues[2].toDoubleOrNull()
        if (latitude != null &&
            longitude != null &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0
        ) {
            return PlaceRequest.Point(Coordinates(latitude, longitude))
        }
    }

    return PlaceRequest.Search(rest)
}

/**
 * This text with each of [matches] replaced by what [replacement] makes of it.
 *
 * Each is replaced where it was found, from the last to the first so that the
 * positions still hold: replacing by value would also hit a longer link that
 * begins the same way.
 */
private fun String.replacing(matches: List<MatchResult>, replacement: (String) -> String): String {
    val text = StringBuilder(this)
    matches.sortedByDescending { it.range.first }.forEach { match ->
        text.replace(match.range.first, match.range.last + 1, replacement(match.value))
    }
    return text.toString()
}

/** A `geo:` or `google.navigation:` URI sitting in the middle of a text. */
private val URI_IN_TEXT = Regex("""(?:geo|google\.navigation):\S+""", RegexOption.IGNORE_CASE)

/**
 * [uri] without the punctuation a sentence closed it with.
 *
 * A closing bracket is taken off only while the link holds more of them than of
 * the matching opening one, as automatic linking does: the parenthesis of
 * `(geo:…)` belongs to the sentence, the one of `q=Gare+(Lille)` to the link.
 */
private fun withoutClosingPunctuation(uri: String): String {
    var end = uri.length
    while (end > 0) {
        val last = uri[end - 1]
        val opening = BRACKETS[last]
        val strayed = when {
            opening != null -> {
                val kept = uri.substring(0, end)
                kept.count { it == last } > kept.count { it == opening }
            }

            else -> last in CLOSING_PUNCTUATION
        }
        if (!strayed) break
        end--
    }
    return uri.substring(0, end)
}

/** What a sentence closes a URI with, brackets apart. */
private const val CLOSING_PUNCTUATION = ".,;:!?\"'’"

/** Each closing bracket or quotation mark, with the opening one it closes. */
private val BRACKETS = mapOf(
    ')' to '(',
    ']' to '[',
    '}' to '{',
    '>' to '<',
    '»' to '«',
    '”' to '“',
    '›' to '‹',
)

/** A run of spaces or tabs, line breaks left out. */
private val DOUBLED_SPACES = Regex("""[ \t]{2,}""")

/**
 * A pair of decimal coordinates inside a text.
 *
 * The separator accepts a comma alone or followed by spaces: both are written,
 * and a messaging application readily adds the space. The French decimal-comma
 * notation — "50,6371" — is not recognised: it is indistinguishable from a pair
 * of two integers.
 */
private val COORDINATES_IN_TEXT = Regex("""(-?\d{1,3}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})""")
