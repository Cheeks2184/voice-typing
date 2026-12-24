package com.voicetyping.readaloud

/**
 * Turns on-screen message text into what gets spoken, and splits it into pieces that can
 * be voiced one after another.
 *
 * Why pieces: a voice model only starts returning audio once it has the whole request,
 * so a long reply (a ChatGPT answer can be thousands of characters) would mean a long
 * silent wait. Instead the first piece is kept short so speech starts quickly, and later
 * pieces are bigger (fewer joins) and are fetched while the earlier ones play.
 *
 * Pure functions: no Android types, unit-tested in SpeechTextTest.
 */
object SpeechText {

    /** Characters a single read-aloud will voice at most; keeps a stray tap on a huge page cheap. */
    const val MAX_TOTAL_CHARS = 12_000

    /** First piece: short so the voice starts within a second or two. */
    const val FIRST_PIECE_CHARS = 240

    /** Later pieces. Also capped by the model's own limit (see [chunks]). */
    const val PIECE_CHARS = 1_200

    /** A link, minus any bracket, quote or sentence punctuation right after it. */
    private val URL = Regex("""(?:https?://|www\.)[^\s)\]>"'”’]*[^\s)\]>"'”’.,!?;:]""")
    private val MARKDOWN_EMPHASIS = Regex("""(\*{1,3}|_{2,3}|~~|`{1,3})""")
    private val MARKDOWN_HEADING = Regex("""(?m)^\s{0,3}#{1,6}\s+""")
    private val MARKDOWN_BULLET = Regex("""(?m)^\s*[-*•]\s+""")
    private val SPACES = Regex("""[ \t\u00A0]+""")
    private val BLANK_LINES = Regex("""\n\s*\n+""")
    /** The space after a sentence end, which may be followed by a closing quote or bracket (kept). */
    private val SENTENCE_END = Regex("""(?<=[.!?…]["'”’)\]]{0,2})\s+""")

    /**
     * Makes text pleasant to listen to: drops markdown symbols that would be read out
     * ("asterisk asterisk"), shortens links to the word "link", and tidies whitespace.
     * Line breaks are kept as sentence-like pauses.
     */
    fun clean(raw: String): String {
        var t = raw.replace("\r\n", "\n").replace('\r', '\n')
        t = URL.replace(t, "link")
        t = MARKDOWN_HEADING.replace(t, "")
        t = MARKDOWN_BULLET.replace(t, "")
        t = MARKDOWN_EMPHASIS.replace(t, "")
        t = t.lines().joinToString("\n") { SPACES.replace(it, " ").trim() }
        t = BLANK_LINES.replace(t, "\n\n")
        return t.trim().take(MAX_TOTAL_CHARS)
    }

    /**
     * Splits [text] into pieces for speaking: the first at most [firstLimit] characters,
     * the rest at most [limit] (and never more than [modelLimit], when the model has one).
     * Breaks at paragraph ends, then sentence ends, then spaces, so no word is ever cut
     * unless a single "word" is longer than the limit.
     */
    fun chunks(
        text: String,
        firstLimit: Int = FIRST_PIECE_CHARS,
        limit: Int = PIECE_CHARS,
        modelLimit: Int? = null,
    ): List<String> {
        val cap = { n: Int -> if (modelLimit != null && modelLimit > 0) minOf(n, modelLimit) else n }
        val first = cap(firstLimit).coerceAtLeast(1)
        val rest = cap(limit).coerceAtLeast(1)

        // Smallest units we'd like to keep whole: sentences, within paragraphs.
        val units = text.split("\n").filter { it.isNotBlank() }.flatMap { para ->
            val sentences = para.split(SENTENCE_END).filter { it.isNotBlank() }
            // Mark the paragraph's last sentence so the join can keep the pause.
            sentences.mapIndexed { i, s -> if (i == sentences.lastIndex) s.trim() + "\n" else s.trim() + " " }
        }

        val out = mutableListOf<String>()
        val current = StringBuilder()
        fun budget() = if (out.isEmpty()) first else rest
        fun flush() {
            val piece = current.toString().trim()
            if (piece.isNotEmpty()) out += piece
            current.clear()
        }

        for (unit in units) {
            if (current.length + unit.length <= budget()) {
                current.append(unit)
                continue
            }
            flush()
            if (unit.length <= budget()) {
                current.append(unit)
            } else {
                // A single sentence longer than the budget: break it at spaces.
                for (word in unit.trim().split(' ').filter { it.isNotEmpty() }) {
                    val piece = if (current.isEmpty()) word else " $word"
                    if (current.length + piece.length > budget()) {
                        flush()
                        // A lone word longer than the budget is hard-split as a last resort.
                        var w = word
                        while (w.length > budget()) {
                            out += w.take(budget())
                            w = w.drop(budget())
                        }
                        current.append(w)
                    } else {
                        current.append(piece)
                    }
                }
                current.append(if (unit.endsWith("\n")) "\n" else " ")
            }
        }
        flush()
        return out
    }
}
