package org.cprime.xlsviewer.ui

import com.intellij.openapi.ide.CopyPasteManager
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.ClipboardBlockCodec
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException

/**
 * Bridge between the grid and the IDE clipboard.
 *
 * A copied block is stored under a custom flavor next to the plain-text TSV, so a paste back
 * into the plugin can restore formatting, while Excel and LibreOffice see ordinary text.
 */
object XlsClipboard {

    private val blockFlavor = DataFlavor(
        "application/x-xlsviewer-cells;class=java.lang.String",
        "XLS Viewer cells",
    )

    /** Plain text for other applications; `stringFlavor` alone is only understood by Java. */
    private val textFlavor = DataFlavor("text/plain;charset=utf-8;class=java.lang.String")

    fun copy(block: ClipboardBlock, text: String) {
        CopyPasteManager.getInstance().setContents(BlockTransferable(ClipboardBlockCodec.encode(block), text))
    }

    /** True when the clipboard holds something that can be pasted as a block or as text. */
    fun hasContent(): Boolean {
        val contents = CopyPasteManager.getInstance().contents ?: return false
        return contents.isDataFlavorSupported(blockFlavor) ||
            contents.isDataFlavorSupported(DataFlavor.stringFlavor) ||
            contents.isDataFlavorSupported(textFlavor)
    }

    fun readBlock(): ClipboardBlock? {
        val contents = CopyPasteManager.getInstance().contents ?: return null
        if (!contents.isDataFlavorSupported(blockFlavor)) return null
        val encoded = runCatching { contents.getTransferData(blockFlavor) as? String }.getOrNull() ?: return null
        return ClipboardBlockCodec.decode(encoded)
    }

    fun readText(): String? {
        val contents = CopyPasteManager.getInstance().contents ?: return null
        val flavor = when {
            contents.isDataFlavorSupported(DataFlavor.stringFlavor) -> DataFlavor.stringFlavor
            contents.isDataFlavorSupported(textFlavor) -> textFlavor
            else -> return null
        }
        return runCatching { contents.getTransferData(flavor) as? String }.getOrNull()
    }

    private class BlockTransferable(
        private val encoded: String,
        private val text: String,
    ) : Transferable {

        private val flavors = arrayOf(blockFlavor, DataFlavor.stringFlavor, textFlavor)

        override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.any { it == flavor }

        override fun getTransferData(flavor: DataFlavor): Any = when {
            flavor == blockFlavor -> encoded
            flavor == DataFlavor.stringFlavor || flavor == textFlavor -> text
            else -> throw UnsupportedFlavorException(flavor)
        }
    }
}
