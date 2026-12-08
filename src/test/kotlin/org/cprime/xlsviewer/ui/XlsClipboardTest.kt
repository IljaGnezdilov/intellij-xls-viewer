package org.cprime.xlsviewer.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream

/**
 * Reading the HTML payload of a foreign transferable. The platform clipboard offers several
 * `text/html` flavors and any of them may fail on its own, so the reader has to try them in order
 * instead of giving up on the best one.
 */
class XlsClipboardTest {

    private val wholeDocument = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")
    private val fragment = DataFlavor("text/html;class=java.lang.String")
    private val stream = DataFlavor("text/html;class=java.io.InputStream")

    private class HtmlTransferable(
        private val flavors: Array<DataFlavor>,
        private val data: Map<DataFlavor, () -> Any>,
    ) : Transferable {

        override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.contains(flavor)

        override fun getTransferData(flavor: DataFlavor): Any =
            data[flavor]?.invoke() ?: throw UnsupportedFlavorException(flavor)
    }

    @Test
    fun `falls back to the next html flavor when the preferred one fails`() {
        val table = "<table><tr><td>x</td></tr></table>"
        val contents = HtmlTransferable(
            arrayOf(wholeDocument, fragment),
            mapOf(wholeDocument to { throw IllegalStateException("clipboard is busy") }, fragment to { table }),
        )

        assertEquals(table, XlsClipboard.payloadOf(contents))
    }

    @Test
    fun `prefers the whole document over the fragment`() {
        val contents = HtmlTransferable(
            arrayOf(fragment, wholeDocument),
            mapOf(fragment to { "<table><tr><td>fragment</td></tr></table>" }, wholeDocument to { "<table><tr><td>document</td></tr></table>" }),
        )

        assertEquals("<table><tr><td>document</td></tr></table>", XlsClipboard.payloadOf(contents))
    }

    @Test
    fun `reads a byte stream flavor with its charset`() {
        val contents = HtmlTransferable(
            arrayOf(stream),
            mapOf(stream to { ByteArrayInputStream("<table><tr><td>привет</td></tr></table>".toByteArray(Charsets.UTF_8)) }),
        )

        assertEquals("<table><tr><td>привет</td></tr></table>", XlsClipboard.payloadOf(contents))
    }

    @Test
    fun `prefers the richer payload of the same clipboard`() {
        val bare = "<table><tr><td>42</td></tr></table>"
        val styled = "<table><tr><td bgcolor=\"#FFFF00\" style=\"font-weight:700\">42</td></tr></table>"
        val contents = HtmlTransferable(
            arrayOf(wholeDocument, fragment),
            mapOf(wholeDocument to { bare }, fragment to { styled }),
        )

        assertEquals(styled, XlsClipboard.payloadOf(contents))
    }

    @Test
    fun `returns null when the transferable carries no html`() {
        val contents = HtmlTransferable(arrayOf(DataFlavor.stringFlavor), mapOf(DataFlavor.stringFlavor to { "text" }))

        assertNull(XlsClipboard.payloadOf(contents))
    }

    @Test
    fun `returns null when every html flavor fails`() {
        val contents = HtmlTransferable(
            arrayOf(wholeDocument, fragment),
            mapOf(
                wholeDocument to { throw IllegalStateException("busy") },
                fragment to { throw UnsupportedFlavorException(fragment) },
            ),
        )

        assertNull(XlsClipboard.payloadOf(contents))
    }
}
