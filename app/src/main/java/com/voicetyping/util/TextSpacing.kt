package com.voicetyping.util

/**
 * Decides exactly what string gets committed into the text field, so dictated
 * text joins whatever is already typed the way a person would type it.
 *
 * Pure function: no Android types, fully unit-tested (TextSpacingTest).
 */
object TextSpacing {

    /** Characters after which we never add a space (an opening bracket, a quote, a dash...). */
    private const val NO_SPACE_AFTER = "([{\"'“‘/-—–@#"

    /** If the transcript itself starts with these, it attaches directly to the previous word. */
    private const val ATTACHING_PUNCTUATION = ",.!?;:)]}…"

    /**
     * @param before the text immediately before the cursor (only the last character matters;
     *               null when the app won't tell us, which is treated like an empty field).
     * @param transcript what the speech service returned.
     * @param trailingSpace whether the user wants a space after every insertion.
     * @return the exact string to commit, or "" when there's nothing to insert.
     */
    fun compose(before: CharSequence?, transcript: String, trailingSpace: Boolean): String {
        val text = transcript.trim()
        if (text.isEmpty()) return ""

        val last = before?.lastOrNull()
        val needsLeadingSpace = last != null &&
            !last.isWhitespace() &&
            last !in NO_SPACE_AFTER &&
            text.first() !in ATTACHING_PUNCTUATION

        return buildString {
            if (needsLeadingSpace) append(' ')
            append(text)
            if (trailingSpace) append(' ')
        }
    }

    /**
     * Spacing when only the cursor *position* is known, not the text around it. Used by
     * the mic button's direct-paste route, which deliberately never reads field text.
     *
     * @param cursorAtStart true when the cursor is at the very start of the field (nothing
     *                      to join to), false when there's text before it (assumed to end
     *                      in a word, so a separating space is added), null when unknown.
     */
    fun composeAtCursor(cursorAtStart: Boolean?, transcript: String, trailingSpace: Boolean): String =
        compose(
            before = when (cursorAtStart) {
                true -> ""
                false -> ASSUMED_WORD_CHAR
                null -> null
            },
            transcript = transcript,
            trailingSpace = trailingSpace,
        )

    /** Stand-in for "some word ends just before the cursor". */
    private const val ASSUMED_WORD_CHAR = "a"
}
