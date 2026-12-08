package org.cprime.xlsviewer

import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class XlsViewerSettingsTest {

    @Test
    fun `diff defaults are collapsed with context one`() {
        val state = XlsViewerSettings.State()

        assertTrue(state.onlyDiffs, "only-changes mode should be enabled by default")
        assertEquals(1, state.diffContext, "default context should be one row/column")
        assertFalse(state.showEmptyChanges, "empty changes should be hidden by default")
    }

    @Test
    fun `closing a tab saves the workbook by default`() {
        assertEquals(CloseAction.SAVE, XlsViewerSettings.State().closeAction)
    }

    @Test
    fun `rich text on the clipboard is opt-in`() {
        assertFalse(XlsViewerSettings.State().rtfClipboard, "RTF costs number formats, so it is off by default")
    }

    @Test
    fun `the rtf clipboard flag survives serialization`() {
        val state = XlsViewerSettings.State().apply { rtfClipboard = true }

        val restored = XmlSerializer.deserialize(
            XmlSerializer.serialize(state),
            XlsViewerSettings.State::class.java,
        )

        assertTrue(restored.rtfClipboard)
    }

    @Test
    fun `close action survives serialization`() {
        val state = XlsViewerSettings.State().apply { closeAction = CloseAction.DISCARD }

        val restored = XmlSerializer.deserialize(
            XmlSerializer.serialize(state),
            XlsViewerSettings.State::class.java,
        )

        assertEquals(CloseAction.DISCARD, restored.closeAction)
    }
}
