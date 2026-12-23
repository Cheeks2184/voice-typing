package com.voicetyping.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for the recording timer's text format. [PanelView.formatDuration] lives in the
 * companion object, so it is reachable on the JVM without constructing a view.
 */
class PanelViewFormatDurationTest {

    @Test
    fun `zero is 0 colon 00`() {
        assertEquals("0:00", PanelView.formatDuration(0))
    }

    @Test
    fun `sub-second and just-under-a-second values round to whole seconds`() {
        assertEquals("0:00", PanelView.formatDuration(400))
        assertEquals("0:01", PanelView.formatDuration(600))
    }

    @Test
    fun `seconds are zero-padded to two digits`() {
        assertEquals("0:09", PanelView.formatDuration(9_000))
        assertEquals("0:59", PanelView.formatDuration(59_400))
    }

    @Test
    fun `one minute and beyond`() {
        assertEquals("1:00", PanelView.formatDuration(60_000))
        assertEquals("1:05", PanelView.formatDuration(65_000))
        assertEquals("10:00", PanelView.formatDuration(600_000))
        assertEquals("60:00", PanelView.formatDuration(3_600_000))
    }

    @Test
    fun `negative input is clamped to zero`() {
        assertEquals("0:00", PanelView.formatDuration(-5_000))
    }
}
