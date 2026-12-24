package com.voicetyping.dictation

/**
 * Writes spelled-out numbers in English dictation as digits: "twenty two" → "22",
 * "one hundred and five" → "105", "nineteen ninety nine" → "1999".
 *
 * Why here: whether a speech model writes "22" or "twenty two" depends on the model and
 * even the recording, and OpenRouter has no setting for it that every model honours. So
 * the transcript is tidied on the phone, the same way whichever model is chosen.
 *
 * The rules follow common writing style and stay conservative, since a wrong digit is
 * worse than a spelled-out number:
 *  - Numbers from 10 up, and any number of more than one word, become digits. One to nine
 *    on their own stay words ("one thing", "on cloud nine"), unless money, a percentage
 *    or a clock time makes digits clearly right ("five percent" → "5%").
 *  - Years ("nineteen ninety nine", "twenty twenty six"), decades ("nineteen eighties"),
 *    decimals ("three point five"), ordinals from 10th ("twenty first" → "21st") and
 *    "24/7" are recognised.
 *  - Clock times ("three thirty") only become "3:30" when "p.m."/"a.m." follows or a
 *    word like "at" or "until" comes before; otherwise "three thirty" could be a price.
 *  - Number words side by side that don't make one number ("nine eleven", "two three")
 *    are left alone: guessing would be wrong as often as right.
 *  - "second" only counts as an ordinal in dates ("the twenty second", "May twenty
 *    second"), so "a twenty second clip" becomes "a 20 second clip".
 *  - Anything inside a "Words to recognize" entry is left as typed (e.g. "Ocean's Eleven").
 *
 * Pure Kotlin with no Android dependencies, so the rules are unit tested directly.
 */
object SpokenNumbers {

    /** Only English number words are recognised; other languages are left untouched. */
    fun appliesTo(language: String?): Boolean =
        language.isNullOrBlank() || language.lowercase().startsWith("en")

    /** [text] with spelled-out numbers written as digits. [protectedTerms] are kept as is. */
    fun toDigits(text: String, protectedTerms: List<String> = emptyList()): String {
        val tokens = WORD.findAll(text).map { Token(it.value.lowercase(), it.range.first, it.range.last + 1) }.toList()
        if (tokens.none { it.word in STARTS }) return text
        val keep = protectedRanges(text, protectedTerms)
        val parser = Parser(text, tokens)
        val out = StringBuilder()
        var copied = 0
        var i = 0
        while (i < tokens.size) {
            val m = if (tokens[i].word in STARTS) parser.matchAt(i) else null
            if (m == null) {
                i++
                continue
            }
            val from = tokens[i].start
            val to = tokens[m.end - 1].end
            if (m.replacement != null && keep.none { from < it.last + 1 && it.first < to }) {
                out.append(text, copied, from).append(m.replacement)
                copied = to
            }
            i = m.end
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }

    // ------------------------------------------------------------------ parsing

    private class Token(val word: String, val start: Int, val end: Int)

    /** A match: tokens up to [end] (exclusive) become [replacement], or stay as words when null. */
    private class Match(val end: Int, val replacement: String?)

    /** A parsed part of a number: its value and the token after it. */
    private data class Part(val value: Long, val end: Int, val ordinal: Boolean = false)

    /** A whole parsed number. */
    private data class Num(
        val value: Long,
        val end: Int,
        val words: Int,
        val ordinal: Boolean = false,
        /** Digits after "point", e.g. "14" for "three point one four". */
        val decimals: String? = null,
        /** "million"/"billion"/"trillion" when the number ends on one: written "5 million". */
        val scaleWord: String? = null,
        val scale: Long = 1,
    ) {
        /** One plain word like "nineteen" or "twenty": the start of a year or a time. */
        val single get() = words == 1 && !ordinal && decimals == null
    }

    private class Parser(private val text: String, private val t: List<Token>) {

        /** Where the number being matched starts (for the "the twenty second" lookback). */
        private var start = 0

        private fun word(k: Int) = t.getOrNull(k)?.word

        /** Token [k] exists and follows token k-1 with only a space or hyphen between. */
        private fun joined(k: Int) = k in 1 until t.size && JOIN.matches(text.substring(t[k - 1].end, t[k].start))

        /** Token [k]'s word if it's joined to the token before it. */
        private fun next(k: Int) = if (joined(k)) t[k].word else null

        fun matchAt(i: Int): Match? {
            start = i
            val first = number(i) ?: return null
            val end = first.end
            val after = next(end)

            if (first.value == 24L && !first.ordinal && first.decimals == null && after == "seven" && !continues(end + 1)) {
                return Match(end + 1, "24/7")
            }
            if (first.single && first.value in 13..20 && after in DECADES) {
                return Match(end + 1, "${first.value}${DECADES.getValue(after!!)}s")
            }
            // "two hundreds", "the twenty twenties"…: unclear, leave as words.
            if (after in PLURALS) return Match(end + 1, null)
            // "twenty-something", "forty winks", "eighty-sixed": idioms, not quantities.
            if (after in IDIOM_NEXT) return Match(end + 1, null)

            if (after in FOLLOWERS) {
                // A year, unless it's a 24-hour time ("at thirteen thirty") or a price
                // ("fifteen twenty dollars"): those are left as words rather than guessed.
                if (first.single && first.value in 13..20 && word(i - 1) != "at") {
                    yearTail(end)?.let { tail ->
                        if (!continues(tail.end) && next(tail.end) !in UNIT_WORDS) {
                            return Match(tail.end, "%d%02d".format(first.value, tail.value))
                        }
                    }
                }
                if (first.single && first.value in 1..12) {
                    minutes(end)?.let { m ->
                        if (!continues(m.end) && (amPmAfter(m.end) || word(i - 1) in TIME_LEAD && joined(i))) {
                            return Match(m.end, "%d:%02d".format(first.value, m.value))
                        }
                    }
                }
                // Number words side by side that aren't one number: leave the whole run.
                var k = end
                while (next(k) in FOLLOWERS) k++
                return Match(k, null)
            }

            // One number on its own.
            if (first.ordinal) {
                if (first.value < 10 || (after == "hour" && first.value == 11L)) return Match(end, null) // "eleventh hour"
                return Match(end, first.value.toString() + suffix(first.value))
            }
            val unitFollows = after in UNIT_WORDS || amPmAfter(end) || (after == "o" && next(end + 1) == "clock")
            if (first.words == 1 && first.decimals == null && first.value < 10 && !unitFollows) return Match(end, null)

            val digits = render(first)
            return when (after) {
                "percent" -> Match(end + 1, "$digits%")
                "dollars", "dollar" -> {
                    // "twenty dollars and fifty cents" → "$20.50"
                    if (first.decimals == null && first.scaleWord == null && next(end + 1) == "and" && joined(end + 2)) {
                        val cents = below100(end + 2, ordinalOk = false)
                        if (cents != null && next(cents.end) in setOf("cents", "cent")) {
                            return Match(cents.end + 1, "$$digits.%02d".format(cents.value))
                        }
                    }
                    Match(end + 1, "$$digits")
                }
                else -> Match(end, digits)
            }
        }

        /** A complete number starting at token [k], or null if none starts there. */
        private fun number(k: Int): Num? {
            val usesA = word(k) == "a"
            var group = below1000(k, ordinalOk = true, allowA = true) ?: return null
            var total = 0L
            var lastScale = Long.MAX_VALUE
            var scaleWord: String? = null
            var endedOnScale = false
            var pos: Int
            while (true) {
                if (group.ordinal) {
                    total += group.value
                    pos = group.end
                    return Num(total, pos, pos - k, ordinal = true)
                }
                val s = next(group.end)?.let { SCALES[it] }
                if (s != null && s < lastScale) {
                    total += group.value * s
                    lastScale = s
                    scaleWord = word(group.end)
                    pos = group.end + 1
                    endedOnScale = true
                    var p = pos
                    if (next(p) == "and") p++
                    val more = if (joined(p)) below1000(p, ordinalOk = true, allowA = false) else null
                    if (more != null) {
                        group = more
                        endedOnScale = false
                        continue
                    }
                    break
                }
                total += group.value
                pos = group.end
                break
            }
            // "a hundred", "a million" on their own read better as words.
            if (usesA && pos <= k + 2) return null

            // "three point one four", "two point five million"
            var decimals: String? = null
            if (next(pos) == "point" && !endedOnScale) {
                val digits = StringBuilder()
                var p = pos + 1
                while (joined(p) && (word(p) in UNITS || word(p) == "oh")) {
                    digits.append(UNITS[word(p)] ?: 0)
                    p++
                }
                // "one point two of them" is a number of points, not 1.2.
                if (digits.isNotEmpty() && next(p) != "of") {
                    decimals = digits.toString()
                    pos = p
                    val s = next(pos)?.let { BIG_SCALES[it] }
                    if (s != null && lastScale == Long.MAX_VALUE) {
                        return Num(total, pos + 1, pos + 1 - k, decimals = decimals, scaleWord = word(pos), scale = s)
                    }
                }
            }
            val big = endedOnScale && scaleWord in BIG_SCALES
            return Num(
                total, pos, pos - k, decimals = decimals,
                scaleWord = if (big) scaleWord else null,
                scale = if (big) lastScale else 1,
            )
        }

        /** 0–999: "seven", "forty two", "nineteen hundred", "three hundred and five". */
        private fun below1000(k: Int, ordinalOk: Boolean, allowA: Boolean): Part? {
            val head = if (allowA && word(k) == "a" && (next(k + 1) == "hundred" || next(k + 1) in SCALES)) {
                Part(1, k + 1)
            } else {
                below100(k, ordinalOk) ?: return null
            }
            if (head.ordinal || next(head.end) != "hundred") return head
            val hundreds = head.value * 100
            var p = head.end + 1
            if (next(p) == "and") p++
            if (joined(p)) {
                below100(p, ordinalOk)?.let { return Part(hundreds + it.value, it.end, it.ordinal) }
            }
            return Part(hundreds, head.end + 1)
        }

        /** 0–99: "seven", "fourteen", "forty", "forty two", "twenty first". */
        private fun below100(k: Int, ordinalOk: Boolean): Part? {
            val w = word(k) ?: return null
            TENS[w]?.let { tens ->
                val n = next(k + 1)
                UNITS[n]?.takeIf { it > 0 }?.let { return Part((tens + it).toLong(), k + 2) }
                if (ordinalOk) {
                    UNIT_ORDINALS[n]?.let {
                        if (n != "second" || secondIsOrdinal(k + 2)) return Part((tens + it).toLong(), k + 2, ordinal = true)
                    }
                }
                return Part(tens.toLong(), k + 1)
            }
            TEENS[w]?.let { return Part(it.toLong(), k + 1) }
            UNITS[w]?.let { return Part(it.toLong(), k + 1) }
            if (ordinalOk) {
                TENS_ORDINALS[w]?.let { return Part(it.toLong(), k + 1, ordinal = true) }
                TEEN_ORDINALS[w]?.let { return Part(it.toLong(), k + 1, ordinal = true) }
            }
            return null
        }

        /** "twenty second" is the 22nd in a date, otherwise "20 second(s)". */
        private fun secondIsOrdinal(end: Int) =
            word(start - 1) in ORDINAL_LEAD || word(start - 1) in MONTHS || next(end) == "of" || next(end) in ORDINAL_NOUNS

        /** The second half of a year: "ninety nine", "twenty six", "oh five". */
        private fun yearTail(k: Int): Part? {
            if (!joined(k)) return null
            if (word(k) == "oh") {
                val u = next(k + 1)?.let { UNITS[it] }?.takeIf { it > 0 } ?: return null
                return Part(u.toLong(), k + 2)
            }
            return below100(k, ordinalOk = false)?.takeIf { it.value in 10..99 }
        }

        /** Minutes after an hour: "oh five", "fifteen", "forty five". */
        private fun minutes(k: Int): Part? {
            if (!joined(k)) return null
            if (word(k) == "oh") {
                val u = next(k + 1)?.let { UNITS[it] }?.takeIf { it > 0 } ?: return null
                return Part(u.toLong(), k + 2)
            }
            return below100(k, ordinalOk = false)?.takeIf { it.value in 10..59 }
        }

        /** More number words follow token k-1, so the run is longer than what was matched. */
        private fun continues(k: Int) = next(k) in FOLLOWERS

        /** "a.m." / "pm" / "P.M." right after token k-1. */
        private fun amPmAfter(k: Int): Boolean {
            val from = t.getOrNull(k - 1)?.end ?: return false
            return AM_PM.find(text.substring(from))?.range?.first == 0
        }
    }

    private fun render(n: Num): String {
        if (n.scaleWord != null) {
            val head = if (n.decimals != null) "${n.value}.${n.decimals}" else group(n.value / n.scale)
            return "$head ${n.scaleWord}"
        }
        return if (n.decimals != null) "${group(n.value)}.${n.decimals}" else group(n.value)
    }

    /** "2026", "12,500", "1,000,000": no comma in four-digit numbers, so years look right. */
    private fun group(v: Long): String =
        if (v < 10_000) v.toString() else "%,d".format(java.util.Locale.US, v)

    private fun suffix(v: Long): String = when {
        v % 100 in 11..13 -> "th"
        v % 10 == 1L -> "st"
        v % 10 == 2L -> "nd"
        v % 10 == 3L -> "rd"
        else -> "th"
    }

    /** Where [terms] that contain number words appear in [text]; those spans stay as typed. */
    private fun protectedRanges(text: String, terms: List<String>): List<IntRange> {
        // Curly and straight apostrophes count as the same ("Ocean’s Eleven" = "Ocean's Eleven");
        // the swap keeps every character's position, so the ranges still fit [text].
        val plain = text.replace('’', '\'')
        return terms.filter { term -> WORD.findAll(term).any { it.value.lowercase() in STARTS || it.value.lowercase() in FOLLOWERS } }
            .flatMap { term ->
                val t = term.trim().replace('’', '\'')
                Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(t) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                    .findAll(plain).map { it.range }.toList()
            }
    }

    // ------------------------------------------------------------------ vocabulary

    /**
     * A word: letters and digits of any script, so "twenty2" or Spanish "tenía" are one
     * word and never mistaken for "twenty" / "ten".
     */
    private val WORD = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*")
    /**
     * What may sit between two words of one number: spaces (including no-break spaces) or a
     * hyphen or dash ("twenty–two"), not punctuation or a new line.
     */
    private val JOIN = Regex("[ \\t\\u00A0\\u202F]+|[ \\t\\u00A0\\u202F]*[-\\u2010-\\u2015][ \\t\\u00A0\\u202F]*")
    private val AM_PM = Regex("^[ \\t]*[aApP]\\.?[ \\t]?[mM]\\.?(?![A-Za-z])")

    private val UNITS = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
    )
    private val TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14,
        "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )
    private val UNIT_ORDINALS = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4, "fifth" to 5,
        "sixth" to 6, "seventh" to 7, "eighth" to 8, "ninth" to 9,
    )
    private val TEEN_ORDINALS = mapOf(
        "tenth" to 10, "eleventh" to 11, "twelfth" to 12, "thirteenth" to 13, "fourteenth" to 14,
        "fifteenth" to 15, "sixteenth" to 16, "seventeenth" to 17, "eighteenth" to 18, "nineteenth" to 19,
    )
    private val TENS_ORDINALS = mapOf(
        "twentieth" to 20, "thirtieth" to 30, "fortieth" to 40, "fiftieth" to 50,
        "sixtieth" to 60, "seventieth" to 70, "eightieth" to 80, "ninetieth" to 90,
    )
    private val BIG_SCALES = mapOf("million" to 1_000_000L, "billion" to 1_000_000_000L, "trillion" to 1_000_000_000_000L)
    private val SCALES = mapOf("thousand" to 1_000L) + BIG_SCALES
    private val DECADES = mapOf(
        "twenties" to 20, "thirties" to 30, "forties" to 40, "fifties" to 50,
        "sixties" to 60, "seventies" to 70, "eighties" to 80, "nineties" to 90,
    )
    private val PLURALS = DECADES.keys + setOf("hundreds", "thousands", "millions", "billions", "trillions")

    /** Words a number can start with ("a" only as in "a hundred and five"). */
    private val STARTS = UNITS.keys + TEENS.keys + TENS.keys + TEEN_ORDINALS.keys + TENS_ORDINALS.keys + "a"
    /** Number words that, right after a number, make an unclear run of numbers. */
    private val FOLLOWERS = UNITS.keys + TEENS.keys + TENS.keys + SCALES.keys + setOf("hundred", "oh")
    /** Words after a lone 0–9 that make digits right: "5%", "$5", "5 o'clock". */
    private val UNIT_WORDS = setOf("percent", "dollars", "dollar", "cents", "cent", "o'clock", "o’clock")
    /** Words before "three thirty" that make it a clock time. */
    private val TIME_LEAD = setOf("at", "by", "until", "till", "til", "around", "from", "before", "after", "since")
    /** Words before "twenty second" that make it the 22nd: "the", "my", "our"… */
    private val ORDINAL_LEAD = setOf("the", "my", "our", "your", "his", "her", "their", "its")
    /** Words after "twenty second" that make it the 22nd: "place", "birthday"… */
    private val ORDINAL_NOUNS = setOf("place", "birthday", "anniversary", "floor", "century", "street", "avenue", "row")
    /** Words after a number that make an idiom rather than a quantity. */
    private val IDIOM_NEXT = setOf("something", "somethings", "winks", "sixed", "sixing")
    private val MONTHS = setOf(
        "january", "february", "march", "april", "may", "june", "july",
        "august", "september", "october", "november", "december",
    )
}
