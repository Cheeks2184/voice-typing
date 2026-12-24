package com.voicetyping.readaloud

import com.voicetyping.readaloud.MessageFinder.Box
import com.voicetyping.readaloud.MessageFinder.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [MessageFinder]: which message a tap lands on and what text it holds,
 * using hand-built fake accessibility trees. Pure JVM, no Android needed.
 *
 * Layouts are in screen pixels. A "chat list" is a list node whose children are rows, the
 * way a chat app's message list looks to the accessibility tree.
 */
class MessageFinderTest {

    /** A fake accessibility node. Defaults describe an empty, visible, non-editable view. */
    private data class FakeNode(
        override val bounds: Box,
        override val text: CharSequence? = null,
        override val contentDescription: CharSequence? = null,
        override val className: CharSequence? = null,
        override val isEditable: Boolean = false,
        override val isVisible: Boolean = true,
        override val isList: Boolean = false,
        override val children: List<Node> = emptyList(),
    ) : Node

    private val textClass = "android.widget.TextView"
    private val buttonClass = "android.widget.Button"

    private fun text(box: Box, value: String): Node = FakeNode(box, text = value, className = textClass)

    private fun copyButton(box: Box): Node = FakeNode(box, text = "Copy", className = buttonClass)

    private fun row(box: Box, vararg children: Node): Node = FakeNode(box, children = children.toList())

    private fun chatList(box: Box, vararg rows: Node): Node =
        FakeNode(box, isList = true, className = "android.widget.ListView", children = rows.toList())

    private fun screen(box: Box, vararg children: Node): Node = FakeNode(box, children = children.toList())

    // --- chat rows ----------------------------------------------------------------------

    @Test
    fun `tapping a chat message reads its body without the author or the Copy button`() {
        val rowBox = Box(0, 100, 1000, 300)
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 100, 1000, 1900),
                row(
                    rowBox,
                    text(Box(20, 110, 300, 140), "Alice"),
                    text(Box(20, 150, 900, 250), "Hey, are you free later?"),
                    copyButton(Box(800, 260, 990, 290)),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 100, 200)) { "expected a message" }

        // The author's name is header, not message: a reply's own speaker button skips it too.
        assertEquals("Hey, are you free later?", found.text)
        assertEquals(rowBox, found.bounds)
    }

    @Test
    fun `tapping a later row reads only that row`() {
        val rowBox = Box(0, 300, 1000, 500)
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 100, 1000, 1900),
                row(Box(0, 100, 1000, 300), text(Box(20, 150, 900, 250), "First message")),
                row(
                    rowBox,
                    text(Box(20, 310, 900, 450), "Sure, see you at 5"),
                    copyButton(Box(800, 460, 990, 490)),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 100, 380)) { "expected a message" }

        assertEquals("Sure, see you at 5", found.text)
        assertEquals(rowBox, found.bounds)
    }

    // --- no list around the tapped text ---------------------------------------------------

    @Test
    fun `without a list only the tapped text is returned`() {
        val tappedBox = Box(10, 10, 200, 50)
        val root = screen(
            Box(0, 0, 500, 500),
            text(tappedBox, "Hello"),
            text(Box(10, 60, 200, 100), "Other line"),
        )

        val found = requireNotNull(MessageFinder.find(root, 20, 20)) { "expected a message" }

        assertEquals("Hello", found.text)
        assertEquals(tappedBox, found.bounds)
    }

    // --- text boxes and controls ----------------------------------------------------------

    @Test
    fun `tapping a text box being typed in returns nothing`() {
        val root = screen(
            Box(0, 0, 500, 500),
            FakeNode(
                Box(0, 400, 500, 500),
                text = "Draft reply",
                className = "android.widget.EditText",
                isEditable = true,
            ),
        )

        assertNull(MessageFinder.find(root, 50, 450))
    }

    @Test
    fun `a bubble with no text reads its label`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 0, 1000, 300),
                    FakeNode(
                        Box(500, 20, 980, 280),
                        contentDescription = "Photo from Sam, sent 3pm",
                        children = listOf(
                            FakeNode(
                                Box(600, 40, 700, 100),
                                className = "android.widget.ImageView",
                                contentDescription = "thumbnail",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 800, 150)) { "expected a message" }

        assertEquals("Photo from Sam, sent 3pm", found.text)
    }

    @Test
    fun `a label is ignored when the bubble has text of its own`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 0, 1000, 300),
                    FakeNode(
                        Box(500, 20, 980, 280),
                        contentDescription = "Sent by Sam",
                        children = listOf(text(Box(520, 40, 960, 120), "Hi there")),
                    ),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 700, 80)) { "expected a message" }

        assertEquals("Hi there", found.text)
    }

    // --- which list counts as the message list -------------------------------------------

    @Test
    fun `a short scrolling area inside a message does not cut the message short`() {
        // A code block is a small scrolling area inside one message. It must not be taken
        // for the message list, so tapping a line in it still reads the whole message.
        val rowBox = Box(0, 0, 1000, 1000)
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 1900),
                row(
                    rowBox,
                    text(Box(20, 20, 900, 80), "Intro"),
                    FakeNode(
                        Box(20, 300, 900, 400),
                        isList = true,
                        className = "android.widget.HorizontalScrollView",
                        children = listOf(
                            text(Box(40, 310, 400, 350), "line one"),
                            text(Box(40, 355, 400, 395), "line two"),
                        ),
                    ),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 100, 330)) { "expected a message" }

        assertEquals("Intro\nline one\nline two", found.text)
        assertEquals(rowBox, found.bounds)
    }

    // --- visibility -----------------------------------------------------------------------

    @Test
    fun `an invisible view on top does not catch the tap`() {
        val root = screen(
            Box(0, 0, 500, 500),
            text(Box(10, 10, 200, 50), "Visible"),
            FakeNode(Box(0, 0, 500, 500), text = "Hidden", className = textClass, isVisible = false),
        )

        val found = requireNotNull(MessageFinder.find(root, 20, 20)) { "expected a message" }

        assertEquals("Visible", found.text)
    }

    /**
     * Intentional: collect() includes text from views that are not visible on screen right
     * now (e.g. the off-screen part of a long, partly visible reply), so the whole message is
     * read. Hit-testing still ignores invisible views (see the test above). Views that are
     * actually hidden are not in the accessibility tree at all.
     */
    @Test
    fun `off-screen text in the same row is read with the message on purpose`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 100, 1000, 300),
                    text(Box(20, 150, 900, 250), "Visible message"),
                    FakeNode(
                        Box(20, 260, 900, 290),
                        text = "Hidden reactions",
                        className = textClass,
                        isVisible = false,
                    ),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 100, 200)) { "expected a message" }

        assertEquals("Visible message\nHidden reactions", found.text)
    }

    // --- overlap and ordering -------------------------------------------------------------

    @Test
    fun `where siblings overlap the later one wins`() {
        val root = screen(
            Box(0, 0, 500, 500),
            text(Box(0, 0, 100, 100), "Under"),
            text(Box(0, 0, 100, 100), "Over"),
        )

        val found = requireNotNull(MessageFinder.find(root, 50, 50)) { "expected a message" }

        assertEquals("Over", found.text)
    }

    @Test
    fun `a line repeated straight after itself is read once`() {
        val root = screen(
            Box(0, 0, 1000, 1000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 0, 1000, 200),
                    text(Box(10, 10, 500, 50), "Same line"),
                    text(Box(10, 60, 500, 100), "Same line"),
                    text(Box(10, 110, 500, 150), "Other"),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 20, 20)) { "expected a message" }

        assertEquals("Same line\nOther", found.text)
    }

    @Test
    fun `a line repeated later in the message is kept`() {
        val root = screen(
            Box(0, 0, 1000, 1000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 0, 1000, 200),
                    text(Box(10, 10, 500, 50), "Yes"),
                    text(Box(10, 60, 500, 100), "No"),
                    text(Box(10, 110, 500, 150), "Yes"),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 20, 20)) { "expected a message" }

        assertEquals("Yes\nNo\nYes", found.text)
    }

    // --- forgiving collection (layouts seen in Discord and similar apps) --------------------

    @Test
    fun `message text inside a node labelled as a button is still read`() {
        // A tappable message: Android reports its container as a Button.
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                row(
                    Box(0, 0, 1000, 300),
                    text(Box(100, 10, 400, 50), "Kiyori"),
                    text(Box(420, 10, 500, 50), "APP"),
                    text(Box(520, 10, 700, 50), "12:01 AM"),
                    FakeNode(
                        Box(100, 60, 990, 200), className = buttonClass,
                        children = listOf(text(Box(100, 60, 990, 200), "Going to bed looking like a freshly glazed Krispy Kreme.")),
                    ),
                    // A reaction pill: a button with a count, never read.
                    FakeNode(Box(100, 210, 200, 260), className = buttonClass, children = listOf(text(Box(140, 210, 200, 260), "3"))),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 300, 120))

        assertEquals("Going to bed looking like a freshly glazed Krispy Kreme.", found.text)
    }

    @Test
    fun `text below a node with its own header text is read`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                FakeNode(
                    Box(0, 0, 1000, 300), text = "Kiyori, 12:01 AM, replying to Skeehc",
                    children = listOf(text(Box(100, 60, 990, 200), "Going to bed now, see you all tomorrow.")),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 300, 120))

        assertEquals("Going to bed now, see you all tomorrow.", found.text)
    }

    @Test
    fun `a child that repeats its parent's text is read once`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                FakeNode(
                    Box(0, 0, 1000, 300), text = "See you at the library on the second floor.",
                    children = listOf(text(Box(100, 60, 990, 200), "See you at the library")),
                ),
            ),
        )

        assertEquals("See you at the library on the second floor.", requireNotNull(MessageFinder.find(root, 300, 120)).text)
    }

    @Test
    fun `a short message keeps its author but drops the time and badge`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                row(
                    Box(0, 0, 1000, 300),
                    text(Box(100, 10, 400, 50), "Maya"),
                    text(Box(420, 10, 500, 50), "BOT"),
                    text(Box(520, 10, 700, 50), "Today at 3:41 PM"),
                    text(Box(100, 60, 990, 200), "lol"),
                ),
            ),
        )

        // Every piece is short, so the name can't be told apart from the text: it stays.
        assertEquals("Maya\nlol", requireNotNull(MessageFinder.find(root, 300, 120)).text)
    }

    @Test
    fun `list items after the first sentence are kept`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                row(
                    Box(0, 0, 1000, 400),
                    text(Box(100, 10, 990, 50), "Here is what you need:"),
                    text(Box(100, 60, 990, 100), "Eggs"),
                    text(Box(100, 110, 990, 150), "Milk"),
                ),
            ),
        )

        assertEquals("Here is what you need:\nEggs\nMilk", requireNotNull(MessageFinder.find(root, 300, 80)).text)
    }

    @Test
    fun `a short tappable message inside a button is read when tapped`() {
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 2000),
                row(
                    Box(0, 0, 1000, 300),
                    text(Box(100, 10, 400, 50), "Kiyori"),
                    FakeNode(
                        Box(100, 60, 990, 200), className = buttonClass,
                        children = listOf(text(Box(100, 60, 400, 120), "lol")),
                    ),
                ),
            ),
        )

        assertEquals("Kiyori\nlol", requireNotNull(MessageFinder.find(root, 200, 90)).text)
    }

    @Test
    fun `body trimming keeps list-first replies and sentences with times`() {
        assertEquals(
            listOf("1. Eat well", "2. Sleep more", "3. Exercise daily", "Let me know if you want more."),
            MessageFinder.bodyOf(listOf("1. Eat well", "2. Sleep more", "3. Exercise daily", "Let me know if you want more.")),
        )
        assertEquals(
            listOf("Meeting at 3:30 PM.", "Please bring the slides."),
            MessageFinder.bodyOf(listOf("Kiyori", "Meeting at 3:30 PM.", "Please bring the slides.")),
        )
    }

    @Test
    fun `body trimming drops reply headers, timestamps and statuses`() {
        assertEquals(
            listOf("lol that was so funny"),
            MessageFinder.bodyOf(listOf("Kiyori replied to Skeehc", "lol that was so funny")),
        )
        assertEquals(
            listOf("Going to bed now, see you all tomorrow."),
            MessageFinder.bodyOf(listOf("Kiyori, 12:01 AM", "Going to bed now, see you all tomorrow.", "edited 12:03 AM", "Delivered")),
        )
        assertEquals(listOf("Maya", "Thanks 🙏"), MessageFinder.bodyOf(listOf("Maya", "APP", "Today, 3:41 PM", "Thanks 🙏")))
    }

    @Test
    fun `Japanese text counts as a sentence`() {
        assert(MessageFinder.isProse("今日は本当にありがとうございました。"))
        assertEquals(
            listOf("今日は本当にありがとうございました"),
            MessageFinder.bodyOf(listOf("ゆき", "今日は本当にありがとうございました")),
        )
    }

    @Test
    fun `sentence detection`() {
        assert(MessageFinder.isProse("Going to bed looking like a donut"))
        assert(MessageFinder.isProse("Sounds good."))
        assert(MessageFinder.isProse("See you then! 😊"))
        assert(!MessageFinder.isProse("@Skeehc (Nega Cheeks)"))
        assert(!MessageFinder.isProse("APP"))
        assert(!MessageFinder.isProse("Done."))
    }

    @Test
    fun `the layout outline never contains text`() {
        val node = row(Box(0, 0, 10, 10), text(Box(0, 0, 10, 10), "secret words here"))
        val outline = MessageFinder.outline(node)
        assert("secret" !in outline) { outline }
        assert("text=17" in outline) { outline }
    }

    // --- bounds and length limits ---------------------------------------------------------

    @Test
    fun `a tap outside the screen returns nothing`() {
        val root = screen(Box(0, 0, 500, 500), text(Box(10, 10, 200, 50), "Hello"))

        assertNull(MessageFinder.find(root, 600, 600))
    }

    @Test
    fun `a widened message over the length limit falls back to the tapped line`() {
        val tappedBox = Box(0, 400, 1000, 450)
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(
                Box(0, 0, 1000, 1000),
                row(
                    Box(0, 0, 1000, 1000),
                    text(Box(0, 0, 1000, 400), "a".repeat(7_000)),
                    text(tappedBox, "Short tapped line"),
                    text(Box(0, 450, 1000, 1000), "b".repeat(6_000)),
                ),
            ),
        )

        val found = requireNotNull(MessageFinder.find(root, 20, 420)) { "expected a message" }

        assertEquals("Short tapped line", found.text)
        assertEquals(tappedBox, found.bounds)
    }

    @Test
    fun `a message exactly at the length limit is still read whole`() {
        val limit = SpeechText.MAX_TOTAL_CHARS
        val rowBox = Box(0, 0, 1000, 1000)
        val root = screen(
            Box(0, 0, 1000, 2000),
            chatList(Box(0, 0, 1000, 1000), row(rowBox, text(rowBox, "a".repeat(limit)))),
        )

        val found = requireNotNull(MessageFinder.find(root, 10, 10)) { "expected a message" }

        assertEquals(limit, found.text.length)
        assertEquals(rowBox, found.bounds)
    }
}
