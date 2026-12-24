package stapel.search.internal

import stapel.search.model.SearchArea
import stapel.search.model.SearchCursor
import stapel.search.model.SearchQuery
import stapel.search.model.SearchRange
import stapel.search.model.SearchSorts
import kotlin.math.abs

private const val FILTER = "f."
private const val RANGE = "r."
private const val RANGE_SEPARATOR = ".."

/** A number as an address writes it: a whole one without its `.0`, on every target. */
internal fun addressNumber(value: Double): String =
    if (value % 1.0 == 0.0 && abs(value) < 1e15) value.toLong().toString() else value.toString()

/** The first [max] characters, one less where that would split a character written as two (an emoji). */
internal fun String.cutTo(max: Int): String = if (length > max && this[max - 1].isHighSurrogate()) take(max - 1) else take(max)

/** `from..to`, ends the right way round. */
internal fun SearchRange.wire(): String = ordered().let { "${it.from.orEmpty()}$RANGE_SEPARATOR${it.to.orEmpty()}" }

/** `minLat,minLon,maxLat,maxLon`. */
internal fun SearchArea.Box.wire(): String = listOf(minLat, minLon, maxLat, maxLon).joinToString(",", transform = ::addressNumber)

/** Empty values are left out: they would read back as no value at all. */
internal fun addressParams(query: SearchQuery): List<Pair<String, String>> = allParams(query).filter { it.second.isNotEmpty() }

private fun allParams(query: SearchQuery): List<Pair<String, String>> = buildList {
    if (query.type != SearchQuery.LISTING) add("type" to query.type)
    add("q" to query.text)
    query.language?.let { add("lang" to it) }
    query.category?.let { add("category" to it) }
    query.owner?.let { add("owner" to it) }
    // Sorted, so equal searches have one address.
    for (slug in query.filters.keys.sorted()) query.filters.getValue(slug).forEach { add(FILTER + slug to it) }
    for (slug in query.ranges.keys.sorted()) query.ranges.getValue(slug).wire().takeUnless { it == RANGE_SEPARATOR }?.let { add(RANGE + slug to it) }
    when (val area = query.area) {
        is SearchArea.Box -> add("bbox" to area.wire())
        is SearchArea.Around -> {
            add("lat" to addressNumber(area.lat))
            add("lon" to addressNumber(area.lon))
            area.radiusKm?.let { add("radius_km" to addressNumber(it)) }
        }
        null -> Unit
    }
    query.sort?.let { add("sort" to it) }
    query.cursor?.let {
        add("anchor" to it.anchor)
        if (it.backwards) add("direction" to "prev")
    }
}

internal fun queryFromParams(params: List<Pair<String, String>>): SearchQuery {
    fun one(name: String) = params.firstOrNull { it.first == name }?.second?.takeIf { it.isNotEmpty() }
    val filters = LinkedHashMap<String, List<String>>()
    val ranges = LinkedHashMap<String, SearchRange>()
    for ((name, value) in params) {
        when {
            name.startsWith(FILTER) && name.length > FILTER.length && value.isNotEmpty() -> {
                val slug = name.substring(FILTER.length)
                filters[slug] = (filters[slug].orEmpty() + value).distinct()
            }
            name.startsWith(RANGE) && name.length > RANGE.length -> readRange(value)?.let { ranges[name.substring(RANGE.length)] = it }
        }
    }
    val area = readArea(one("bbox"), one("lat"), one("lon"), one("radius_km"))
    return SearchQuery(
        type = one("type") ?: SearchQuery.LISTING,
        text = one("q").orEmpty().cutTo(SearchQuery.MAX_TEXT),
        category = one("category"),
        filters = filters,
        ranges = ranges,
        sort = one("sort").takeUnless { it == SearchSorts.DISTANCE && area !is SearchArea.Around },
        area = area,
        owner = one("owner"),
        language = one("lang"),
        cursor = one("anchor")?.let { SearchCursor(it, backwards = one("direction") == "prev") },
    )
}

private fun readRange(value: String): SearchRange? {
    val at = value.indexOf(RANGE_SEPARATOR)
    if (at < 0) return null
    val from = value.substring(0, at).takeIf { it.isNotEmpty() }
    val to = value.substring(at + RANGE_SEPARATOR.length).takeIf { it.isNotEmpty() }
    return SearchRange(from, to).ordered().takeUnless { it.isEmpty }
}

/** A box wins over a point, as on the server; half a point, or a radius with nothing to measure from, is no place. */
private fun readArea(bbox: String?, lat: String?, lon: String?, radius: String?): SearchArea? {
    fun number(text: String?) = text?.toDoubleOrNull()?.takeIf { it.isFinite() }
    if (bbox != null) {
        val edges = bbox.split(',').map { number(it) ?: return null }
        return if (edges.size == 4) SearchArea.Box(edges[0], edges[1], edges[2], edges[3]) else null
    }
    return SearchArea.Around(number(lat) ?: return null, number(lon) ?: return null, number(radius)?.takeIf { it > 0 })
}

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
private const val HEX = "0123456789ABCDEF"

internal fun encodeQueryString(params: List<Pair<String, String>>): String = params.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }

/** Reads `%XX` and `+` (a space, as browsers write forms); a broken escape is kept as it is. */
internal fun decodeQueryString(text: String): List<Pair<String, String>> = text.removePrefix("?").split('&').filter { it.isNotEmpty() }.map { pair ->
    decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
}

private fun encode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        if (code < 0x80 && code.toChar() in UNRESERVED) append(code.toChar()) else append('%').append(HEX[code shr 4]).append(HEX[code and 0xF])
    }
}

private fun decode(text: String): String {
    if ('%' !in text && '+' !in text) return text
    val source = text.encodeToByteArray()
    val out = ByteArray(source.size)
    var length = 0
    var at = 0
    while (at < source.size) {
        val char = source[at].toInt().toChar()
        val high = if (char == '%' && at + 2 < source.size) source[at + 1].toInt().toChar().digitToIntOrNull(16) else null
        val low = if (high != null) source[at + 2].toInt().toChar().digitToIntOrNull(16) else null
        if (high != null && low != null) {
            out[length++] = (high * 16 + low).toByte()
            at += 3
        } else {
            out[length++] = if (char == '+') ' '.code.toByte() else source[at]
            at++
        }
    }
    return out.decodeToString(0, length)
}
