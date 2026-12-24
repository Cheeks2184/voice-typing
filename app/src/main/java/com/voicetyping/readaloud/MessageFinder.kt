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
 *  3. Collect that message's text in reading order, skipping buttons and controls
 *     (Copy, Like, reactions) and any text box being typed in.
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

        val text = collect(message).trim()
        return when {
            text.isNotEmpty() && text.length <= MAX_MESSAGE_CHARS -> Found(text, message.bounds)
            // Widening went wrong (no text, or a whole page): fall back to what was tapped.
            else -> readableSelf(tapped)?.let { Found(it, tapped.bounds) }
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
     * The message's text in reading order. A node with its own text is taken whole (its
     * children, if any, repeat parts of it). Nodes scrolled off screen are included on
     * purpose: a long reply that's only partly visible should still be read in full
     * (views that are actually hidden aren't in the accessibility tree at all). A label (content description) is used only
     * where nothing below it has text, e.g. a bubble that describes itself.
     */
    private fun collect(node: Node): String {
        val parts = mutableListOf<String>()
        fun walk(n: Node) {
            if (isControl(n)) return
            val own = n.text?.toString()?.trim()
            if (!own.isNullOrEmpty()) {
                parts += own
                return
            }
            val before = parts.size
            n.children.forEach { walk(it) }
            if (parts.size == before) {
                n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
            }
        }
        walk(node)
        // Some apps repeat a line in two nodes (e.g. a preview and the full text).
        return parts.fold(mutableListOf<String>()) { acc, p -> if (acc.lastOrNull() != p) acc += p; acc }
            .joinToString("\n")
    }
}
