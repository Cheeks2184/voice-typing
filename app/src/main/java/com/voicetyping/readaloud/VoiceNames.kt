package com.voicetyping.readaloud

/**
 * Friendly names for voice IDs, which each provider spells its own way:
 *   "sarah" → "Sarah", "en-US-Harper:MAI-Voice-2.1-Flash" → "Harper (en-US)",
 *   "af_heart" → "Heart", "en_paul_neutral" → "Paul Neutral".
 * When shortening would make two voices in the same list look identical, the longer
 * form is kept for those. Pure functions, unit-tested in VoiceNamesTest.
 */
object VoiceNames {

    private val LOCALE_NAME = Regex("""^([a-z]{2,3}-[A-Z]{2})-([A-Za-z]+)$""")
    private val SHORT_PREFIX = Regex("""^[a-z]{2}_(.+)$""")

    /** Display names for [ids], in the same order. */
    fun displayNames(ids: List<String>): List<String> {
        val short = ids.map { shortName(it) }
        val counts = short.groupingBy { it.lowercase() }.eachCount()
        return ids.mapIndexed { i, id -> if (counts.getValue(short[i].lowercase()) > 1) longName(id) else short[i] }
    }

    fun displayName(id: String): String = shortName(id)

    private fun shortName(id: String): String {
        val base = id.substringBefore(':')
        LOCALE_NAME.matchEntire(base)?.let { m -> return "${m.groupValues[2]} (${m.groupValues[1]})" }
        SHORT_PREFIX.matchEntire(base)?.let { m -> return words(m.groupValues[1]) }
        return words(base)
    }

    private fun longName(id: String): String = words(id.substringBefore(':'))

    private fun words(s: String): String =
        s.split('_', '-', ' ').filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
            .ifEmpty { s }
}
