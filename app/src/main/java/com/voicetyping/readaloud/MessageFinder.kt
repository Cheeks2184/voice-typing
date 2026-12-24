package com.voicetyping.readaloud

/**
 * Works out which message the person tapped and what text it holds, from the screen's
 * accessibility tree (the same structure screen readers use, which is why this works in
 * Discord, ChatGPT, Messages and most other apps without per-app code).
 *
 * The idea, in three steps:
 *  1. Follow the tree down to the deepest item under the finger.
 *  2. Widen to the whole message: chat apps put each message in a scrolling list, so the
 *     tapped item's ancestor that sits directly inside the scrolling list is "one
 *     message" (a Discord row, a ChatGPT reply, an SMS bubble). Only a tall list counts
 *     ([MIN_LIST_HEIGHT] of the window): small scrolling areas inside a message, like a
 *     code block or an image carousel, aren't the message list. With no list around it,
 *     just the tapped item is read.
 *  3. Collect that message's text in reading order, skipping short control labels
 *     (Copy, Like, reaction counts) and any text box being typed in.
 *  4. Keep the body, not the header: when the message has real sentences, the short
 *     bits before them (author name, badges like "APP", who it replies to) and any
 *     timestamps are dropped, the way a reply's own speaker button reads just the reply.
 *
 * Apps build these trees very differently, so the collecting is deliberately forgiving.
 * Discord, for example, showed that message text can sit inside nodes Android labels as
 * buttons (tappable messages), under a node that has its own (header) text, or in views
 * hidden from screen readers (read_aloud_service.xml asks Android to include those).
 *
 * Written against the small [Node] interface rather than AccessibilityNodeInfo so the
 * rules can be unit-tested with plain fake trees (MessageFinderTest).
 */
object MessageFinder {

    /** A screen rectangle (left/top inclusive, right/bottom exclusive). Plain Kotlin so tests run on the JVM. */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
        val height: Int get() = bottom - top
    }

    /** The parts of an accessibility node these rules need. */
    interface Node {
        val bounds: Box
        val text: CharSequence?
        val contentDescription: CharSequence?
        val className: CharSequence?
        val isEditable: Boolean
        val isVisible: Boolean
        /** A scrolling container or list (where each child is usually one message). */
        val isList: Boolean
        val children: List<Node>
    }

    data class Found(
        /** What to speak (not yet cleaned for speech). */
        val text: String,
        /** Screen area of the message, for the highlight. */
        val bounds: Box,
        /**
         * The message's tree shape for the log: class names, text and label lengths,
         * flags. Never any text, so it's safe to log (see [outline]).
         */
        val outline: String = "",
    )

    /** Text longer than this in one "message" means we widened to a whole page by mistake. */
    private const val MAX_MESSAGE_CHARS = SpeechText.MAX_TOTAL_CHARS

    /** Share of the window's height a scrolling area needs to count as the message list. */
    const val MIN_LIST_HEIGHT = 0.35

    /** Controls whose labels are never part of a message. */
    private val CONTROL_CLASSES = setOf(
        "android.widget.Button", "android.widget.ImageButton", "android.widget.ImageView",
        "android.widget.CheckBox", "android.widget.Switch", "android.widget.RadioButton",
        "android.widget.ToggleButton", "android.widget.SeekBar", "android.widget.ProgressBar",
        "android.widget.EditText",
    )

    /** Finds the message at screen point ([x], [y]) inside [root], or null if there's nothing to read. */
    fun find(root: Node, x: Int, y: Int): Found? {
        val path = pathAt(root, x, y)
        if (path.isEmpty()) return null

        // The innermost item on the path that says something.
        val tappedIndex = path.indices.reversed().firstOrNull { readableSelf(path[it]) != null }
            ?: return null
        val tapped = path[tappedIndex]

        // The message: the child of the nearest tall scrolling list above the tapped item.
        val minListHeight = root.bounds.height * MIN_LIST_HEIGHT
        val listIndex = (tappedIndex - 1 downTo 0).firstOrNull { path[it].isList && path[it].bounds.height >= minListHeight }
        val message = if (listIndex != null) path[listIndex + 1] else tapped

        val text = collect(message, tapped).trim()
        val shape = outline(message)
        return when {
            text.isNotEmpty() && text.length <= MAX_MESSAGE_CHARS -> Found(text, message.bounds, shape)
            // Widening went wrong (no text, or a whole page): fall back to what was tapped.
            else -> readableSelf(tapped)?.let { Found(it, tapped.bounds, shape) }
        }
    }

    /**
     * Root → deepest node containing the point. Where siblings overlap, the later one is
     * drawn on top, so it wins.
     */
    private fun pathAt(root: Node, x: Int, y: Int): List<Node> {
        if (!root.bounds.contains(x, y)) return emptyList()
        val path = mutableListOf(root)
        var node = root
        while (true) {
            val next = node.children.lastOrNull { it.isVisible && it.bounds.contains(x, y) } ?: break
            path += next
            node = next
        }
        return path
    }

    /** The text a single node shows by itself, or null. Controls and text boxes count as nothing. */
    private fun readableSelf(node: Node): String? {
        if (isControl(node)) return null
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        return node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.trim()
    }

    private fun isControl(node: Node): Boolean =
        node.isEditable || node.className?.toString() in CONTROL_CLASSES

    /**
     * The message's text in reading order, then trimmed to its body ([bodyOf]).
     *
     *  - Every node is visited, including the children of a node that has text of its own
     *    (in some apps that's a header, with the message below it). A child whose text the
     *    parent already said is skipped, so a parent that repeats its children isn't read
     *    twice; so is a line repeated straight after itself (a preview and the full text).
     *  - Inside controls (buttons, switches...) only sentence-like text counts, so "Copy"
     *    or a reaction count is skipped while a message that's tappable as a whole is still
     *    read. The text the person actually tapped always counts, so a short tappable
     *    message ("lol") isn't lost.
     *  - Text boxes are never read.
     *  - A label (content description) is used only where nothing below it has text, e.g. a
     *    bubble that describes itself. Labels of controls never count.
     *  - Nodes scrolled off screen are included on purpose: a long reply that's only partly
     *    visible should still be read in full.
     */
    private fun collect(node: Node, tapped: Node?): String {
        val parts = mutableListOf<String>()
        fun add(t: String) {
            if (parts.lastOrNull() != t) parts += t
        }
        /** [said]: the nearest ancestor's own text, which its children may just repeat. */
        fun walk(n: Node, inControl: Boolean, said: String?) {
            if (n.isEditable) return
            val control = inControl || isControl(n)
            val before = parts.size
            val own = n.text?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() && (!control || n === tapped || isProse(it)) }
                ?.takeUnless { said != null && said.contains(it) }
            own?.let(::add)
            n.children.forEach { walk(it, control, own ?: said) }
            if (parts.size == before && !control) {
                n.contentDescription?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() && (said == null || !said.contains(it)) }
                    ?.let(::add)
            }
        }
        walk(node, inControl = false, said = null)
        return bodyOf(parts).joinToString("\n")
    }

    /**
     * Keeps the message itself, the way a reply's own speaker button reads just the reply:
     *  1. Timestamps ("12:01 AM", "Today at 3:41 PM", "(edited)") go, wherever they are, and
     *     so do delivery statuses at the end ("Delivered", "Read 9:05").
     *  2. The run of header-like pieces at the start goes: author name, badges ("APP"),
     *     "replying to …", a "name, time" line ([isHeaderLike]). The run stops at the first
     *     piece that isn't one, so everything from there on is read, short list items included.
     *  3. If every piece is short (a short message, a few short lines), there's no telling
     *     the author from the text, so only unmistakable header pieces go ("replying to",
     *     "name, time", badges like "APP"). A short message may then be read with its
     *     author's name, which beats losing lines of the message.
     */
    internal fun bodyOf(parts: List<String>): List<String> {
        val kept = parts.filterNot { TIMESTAMP.matches(it) }.toMutableList()
        while (kept.isNotEmpty() && STATUS.matches(kept.last())) kept.removeAt(kept.lastIndex)
        val bodyStart = kept.indexOfFirst { !isHeaderLike(it) }
        if (bodyStart != -1) return kept.drop(bodyStart)
        val plain = kept.filterNot(::isSurelyHeader)
        return plain.ifEmpty { listOfNotNull(kept.lastOrNull()) }
    }

    /** Header pieces that are never message text: "replying to …", "Kiyori, 12:01 AM", "APP". */
    private fun isSurelyHeader(p: String): Boolean {
        val endsSentence = endsLikeSentence(p)
        return (!endsSentence && REPLY_HEADER.containsMatchIn(p) && wordCount(p) <= 8) ||
            (!endsSentence && CLOCK.containsMatchIn(p) && SEPARATOR.containsMatchIn(p)) ||
            BADGE.matches(p)
    }

    /**
     * Looks like a message header rather than message text: a "replying to" line, a line
     * with a time and separators ("Kiyori, 12:01 AM"), or a short label (three words or
     * fewer and at most [MAX_HEADER_CHARS] characters, no sentence ending, not a list item,
     * not a long run of unspaced script like Japanese).
     */
    internal fun isHeaderLike(p: String): Boolean {
        val endsSentence = endsLikeSentence(p)
        if (!endsSentence && REPLY_HEADER.containsMatchIn(p) && wordCount(p) <= 8) return true
        if (LIST_MARKER.containsMatchIn(p)) return false
        if (!endsSentence && CLOCK.containsMatchIn(p) && SEPARATOR.containsMatchIn(p)) return true
        return !endsSentence && wordCount(p) <= 3 && p.length <= MAX_HEADER_CHARS && !isLongUnspaced(p)
    }

    /** Reads like a sentence rather than a label: four or more words, a short sentence with an ending, or unspaced script. */
    internal fun isProse(t: String): Boolean {
        val words = wordCount(t)
        return words >= 4 || (words >= 2 && endsLikeSentence(t)) || isLongUnspaced(t)
    }

    private fun wordCount(t: String) = t.split(WHITESPACE).count { w -> w.any { it.isLetterOrDigit() } }

    /** Ends in sentence punctuation, ignoring trailing emoji, quotes and brackets ("Thanks! 🙏"). */
    private fun endsLikeSentence(t: String): Boolean =
        t.trimEnd { !it.isLetterOrDigit() && it !in SENTENCE_ENDS }.lastOrNull() in SENTENCE_ENDS

    /** Japanese, Chinese and similar text has no spaces between words: judge it by length instead. */
    private fun isLongUnspaced(t: String): Boolean = !t.trim().contains(' ') && t.count { it.isLetter() } >= 8 &&
        t.any { Character.UnicodeScript.of(it.code) in UNSPACED_SCRIPTS }

    private val UNSPACED_SCRIPTS = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
    )
    private val WHITESPACE = Regex("\\s+")
    private val SENTENCE_ENDS = setOf('.', '!', '?', '…', ':', '。', '！', '？')

    private const val TIME = "\\d{1,2}:\\d{2}(?:\\s?[ap]\\.?m\\.?)?"
    private const val DATE = "\\d{1,2}/\\d{1,2}/\\d{2,4}"

    /** A piece that's only a time or date: "12:01 AM", "Today at 3:41 PM", "12/23/2026, 9:05", "edited 12:01 PM", "(edited)". */
    private val TIMESTAMP = Regex(
        "(?i)(?:\\(?edited\\)?\\s*)?(?:(?:today|yesterday)(?:,|\\s+at)?\\s+)?(?:$DATE,?\\s+)?$TIME(?:\\s*\\(?edited\\)?)?" +
            "|\\(?edited\\)?|$DATE",
    )

    /** A delivery status line: "Delivered", "Read", "Seen 9:05", "Sent · 12:01 PM". */
    private val STATUS = Regex("(?i)(?:delivered|read|seen|sent|sending(?:…|\\.\\.\\.)?|not delivered|failed to send)(?:\\s*[·•,]?\\s*$TIME)?")

    private val REPLY_HEADER = Regex("(?i)\\b(?:replying|replied|in reply) to\\b")
    private val LIST_MARKER = Regex("^\\s*(?:\\d{1,3}[.)]|[-•*·])\\s")
    private val CLOCK = Regex("\\b\\d{1,2}:\\d{2}\\b")
    private val SEPARATOR = Regex("[,·•|]")
    /** Longer than this is never a header piece (a name with a title, a badge), whatever its word count. */
    private const val MAX_HEADER_CHARS = 40
    /** A short all-capitals tag next to a name: "APP", "BOT", "MOD", "OP". */
    private val BADGE = Regex("[A-Z]{2,4}")

    /**
     * The tree under [node] as one log line per node: depth, class, whether it has text or a
     * label and how long, and flags. Text itself is never included. Lets a log show where an
     * app keeps its message text without recording what anyone wrote.
     */
    fun outline(node: Node, maxNodes: Int = 60): String {
        val lines = mutableListOf<String>()
        fun walk(n: Node, depth: Int) {
            if (lines.size >= maxNodes) return
            val flags = buildList {
                if (n.isList) add("list")
                if (n.isEditable) add("editable")
                if (!n.isVisible) add("offscreen")
            }.joinToString(",")
            lines += "  ".repeat(depth) + (n.className?.toString()?.substringAfterLast('.') ?: "?") +
                " text=${n.text?.length ?: 0} label=${n.contentDescription?.length ?: 0}" +
                (if (flags.isNotEmpty()) " [$flags]" else "")
            n.children.forEach { walk(it, depth + 1) }
        }
        walk(node, 0)
        return lines.joinToString("\n")
    }
}
