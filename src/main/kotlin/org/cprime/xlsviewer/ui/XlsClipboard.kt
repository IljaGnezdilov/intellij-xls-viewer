package org.cprime.xlsviewer.ui

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.ide.CopyPasteManager
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.edit.ClipboardBlock
import org.cprime.xlsviewer.edit.ClipboardBlockCodec
import org.cprime.xlsviewer.edit.HtmlClipboard
import org.cprime.xlsviewer.edit.RtfClipboard
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Bridge between the grid and the IDE clipboard.
 *
 * A copied block is stored under a custom flavor that keeps the values *and* the formatting, next
 * to plain-text TSV, an HTML table and - when the user asks for it - a Rich Text Format table. The
 * custom flavor is understood only by this plugin; HTML is what Excel, LibreOffice and Google
 * Sheets read and write; RTF is the only format LibreOffice and Excel prefer over HTML, so it is
 * what carries cell borders into them.
 */
object XlsClipboard {

    private val LOG = Logger.getInstance(XlsClipboard::class.java)

    private val blockFlavor = DataFlavor(
        "application/x-xlsviewer-cells;class=java.lang.String",
        "XLS Viewer cells",
    )

    /** Plain text for other applications; `stringFlavor` alone is only understood by Java. */
    private val textFlavor = DataFlavor("text/plain;charset=utf-8;class=java.lang.String")

    /** HTML table with inline CSS: the interchange format of the spreadsheet applications. */
    private val htmlFlavor = DataFlavor("text/html;charset=utf-8;class=java.lang.String")

    /**
     * The same table wrapped into a Windows `HTML Format` payload. The platform writes that flavor
     * to the native clipboard verbatim, so the fragment markers and offsets are the ones Excel
     * and LibreOffice produce themselves.
     */
    private val htmlDocumentFlavor = DataFlavor("text/html;document=all;class=java.lang.String;charset=unicode")

    /**
     * RTF is read from a byte stream: the Windows `Rich Text Format` flavor is mapped to
     * `text/rtf` with an input stream representation.
     */
    private val rtfFlavor = DataFlavor("text/rtf;class=java.io.InputStream")

    fun copy(block: ClipboardBlock, text: String) {
        val fragment = HtmlClipboard.table(block)
        val rtf = if (XlsViewerSettings.getInstance().state.rtfClipboard) RtfClipboard.document(block) else null
        CopyPasteManager.getInstance().setContents(
            BlockTransferable(ClipboardBlockCodec.encode(block), text, fragment, rtf),
        )
    }

    /** True when the clipboard holds something that can be pasted as a block, as HTML or as text. */
    fun hasContent(): Boolean {
        val contents = CopyPasteManager.getInstance().contents
        if (contents != null && (
                contents.isDataFlavorSupported(blockFlavor) ||
                    contents.isDataFlavorSupported(DataFlavor.stringFlavor) ||
                    contents.isDataFlavorSupported(textFlavor) ||
                    payloadOf(contents) != null
                )
        ) {
            return true
        }
        // The platform clipboard does not always expose what the system clipboard has; the grid
        // would then refuse a paste that would work.
        val system = systemClipboardContents() ?: return false
        return system.isDataFlavorSupported(DataFlavor.stringFlavor) || payloadOf(system) != null
    }

    fun readBlock(): ClipboardBlock? {
        val contents = CopyPasteManager.getInstance().contents ?: return null
        if (!contents.isDataFlavorSupported(blockFlavor)) return null
        val encoded = runCatching { contents.getTransferData(blockFlavor) as? String }.getOrNull() ?: return null
        return ClipboardBlockCodec.decode(encoded)
    }

    /**
     * The HTML table on the clipboard, exactly as the application produced it.
     *
     * Two sources are tried, because the platform clipboard does not always hand out what the
     * system clipboard has: the `CopyPasteManager` first, then the AWT clipboard directly. Within
     * one transferable every `text/html` flavor is tried in order of preference (`document=all`
     * keeps the `<style>` block Excel and LibreOffice write into the head), and the first payload
     * that actually reads wins. A payload that still has the CF_HTML header is parsed as is: the
     * parser ignores the header lines.
     */
    fun readHtml(): String? {
        val contents = CopyPasteManager.getInstance().contents
        val fromPlatform = contents?.let { payloadOf(it) }
        if (fromPlatform != null && richness(fromPlatform) >= RICH_PAYLOAD) return fromPlatform

        val system = systemClipboardContents()
        // The AWT clipboard is only a second chance for the *same* clipboard: when the platform
        // hands out different content (a plain text selection in a test, for instance), its copy
        // is the one the user copied and the system one must not win.
        val sameClipboard = contents == null || system == null || sameText(contents, system)
        val fromSystem = if (sameClipboard) system?.let { payloadOf(it) } else null
        val best = listOfNotNull(
            fromPlatform?.let { "copyManager" to it },
            fromSystem?.let { "system" to it },
        ).maxByOrNull { richness(it.second) }
        if (best != null) {
            LOG.debug("Clipboard HTML: source=${best.first} ${summary(best.second)}")
            return best.second
        }
        LOG.debug(
            "No HTML table on the clipboard: platform=${describe(contents)}, system=${describe(system)}",
        )
        return null
    }

    /**
     * Number of formatting markers in [payload]. A payload with a `<table>` but none of them
     * carries values only, which is what picking the wrong `text/html` flavor looks like.
     */
    internal fun richness(payload: String): Int {
        var score = 0
        if (payload.contains("<style", ignoreCase = true)) score += 2
        if (payload.contains("class=", ignoreCase = true)) score++
        if (payload.contains("style=", ignoreCase = true)) score++
        if (payload.contains("bgcolor", ignoreCase = true)) score++
        if (payload.contains("<font", ignoreCase = true)) score++
        if (payload.contains("mso-number-format", ignoreCase = true)) score++
        return score
    }

    private fun summary(payload: String): String =
        "len=${payload.length} richness=${richness(payload)} head=${head(payload)}"

    private fun head(payload: String): String = payload
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace('\t', ' ')
        .trim()
        .take(160)

    fun readText(): String? {
        val contents = CopyPasteManager.getInstance().contents
        if (contents != null) {
            val flavor = when {
                contents.isDataFlavorSupported(DataFlavor.stringFlavor) -> DataFlavor.stringFlavor
                contents.isDataFlavorSupported(textFlavor) -> textFlavor
                else -> null
            }
            if (flavor != null) {
                runCatching { contents.getTransferData(flavor) as? String }.getOrNull()?.let { return it }
            }
        }
        // Same second chance as for HTML: the platform clipboard may hand out less than the
        // system one, and the user would see a paste that does nothing.
        val system = systemClipboardContents() ?: return null
        return textOf(system)
    }

    /**
     * The richest readable HTML payload of [contents]. Every `text/html` flavor is tried in order
     * of preference (`document=all` keeps the `<style>` block Excel and LibreOffice write into the
     * head) and the payload with the most formatting markers wins: a flavor may hand out a bare
     * `<table>` while another one has the styles.
     */
    internal fun payloadOf(contents: Transferable): String? {
        val flavors = runCatching { contents.getTransferDataFlavors().toList() }.getOrDefault(emptyList())
            .filter { flavor -> flavor.mimeType.substringBefore(';').trim().equals("text/html", ignoreCase = true) }
            .sortedBy { rank(it) }
        var best: String? = null
        var bestScore = -1
        var reads = 0
        for (flavor in flavors) {
            if (reads++ >= MAX_FLAVOR_READS) break
            val payload = readPayload(contents, flavor) ?: continue
            if (payload.isBlank()) continue
            val score = richness(payload)
            if (score > bestScore) {
                best = payload
                bestScore = score
            }
            if (bestScore >= RICH_PAYLOAD) break
        }
        return best
    }

    private fun readPayload(contents: Transferable, flavor: DataFlavor): String? = runCatching {
        when (val raw = contents.getTransferData(flavor)) {
            is String -> raw
            is Reader -> raw.use { it.readText() }
            is CharBuffer -> raw.toString()
            is InputStream -> raw.use { it.readBytes().toString(charset(flavor)) }
            is ByteBuffer -> charset(flavor).decode(raw).toString()
            is ByteArray -> String(raw, charset(flavor))
            else -> raw?.toString()
        }
    }.getOrNull()

    /** Formatting markers that make a payload worth keeping; see [richness]. */
    private const val RICH_PAYLOAD = 2

    /** Flavors read from one transferable before the best payload is taken as is. */
    private const val MAX_FLAVOR_READS = 4

    /** True when both transferables describe the same copied text, i.e. the same clipboard. */
    private fun sameText(platform: Transferable, system: Transferable): Boolean {
        val systemText = textOf(system) ?: return false
        // A platform transferable without text cannot vouch for anything: give the system a chance.
        val platformText = textOf(platform) ?: return true
        return normalize(platformText) == normalize(systemText)
    }

    private fun textOf(contents: Transferable): String? =
        runCatching { contents.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull()

    private fun normalize(value: String): String = value
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace('\u00A0', ' ')
        .trim()

    /** The AWT clipboard directly; `null` when the environment has none (tests, headless). */
    private fun systemClipboardContents(): Transferable? = runCatching {
        Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null)
    }.getOrNull()

    private fun describe(contents: Transferable?): String {
        if (contents == null) return "none"
        val flavors = runCatching { contents.getTransferDataFlavors().toList() }.getOrDefault(emptyList())
        if (flavors.isEmpty()) return "empty"
        return flavors.joinToString(separator = ",") { flavor ->
            val mode = runCatching { flavor.getParameter("document") }.getOrNull()
            flavor.mimeType + (mode?.let { "/$it" } ?: "") + ":" + flavor.representationClass.simpleName
        }
    }

    /**
     * The `text/html` flavor the clipboard actually offers.
     *
     * Windows delivers the native `HTML Format` under many flavors that differ in representation
     * class, charset and `document` mode. The whole document (`document=all`) as a `String` is the
     * best one: it keeps the `<style>` block of the head and needs no charset guessing. The flavor
     * is taken from the transferable, because the platform decides which ones exist.
     */
    private fun rank(flavor: DataFlavor): Int {
        val wholeDocument = runCatching { flavor.getParameter("document") }.getOrNull() == "all"
        val kind = when (flavor.representationClass) {
            String::class.java -> 0
            Reader::class.java -> 1
            CharBuffer::class.java -> 2
            ByteArray::class.java -> 3
            InputStream::class.java -> 4
            ByteBuffer::class.java -> 5
            else -> 6
        }
        return (if (wholeDocument) 0 else 10) + kind
    }

    private fun charset(flavor: DataFlavor): Charset {
        val name = runCatching { flavor.getParameter("charset") }.getOrNull()
        return runCatching { name?.let { Charset.forName(it) } }.getOrNull() ?: StandardCharsets.UTF_8
    }

    private class BlockTransferable(
        private val encoded: String,
        private val text: String,
        private val fragment: String,
        private val rtf: String?,
    ) : Transferable {

        private val htmlDocument: String by lazy { HtmlClipboard.document(fragment) }

        private val rtfBytes: ByteArray by lazy { (rtf ?: "").toByteArray(StandardCharsets.UTF_8) }

        private val flavors: Array<DataFlavor> = buildList {
            add(blockFlavor)
            add(htmlDocumentFlavor)
            add(htmlFlavor)
            if (rtf != null) add(rtfFlavor)
            add(DataFlavor.stringFlavor)
            add(textFlavor)
        }.toTypedArray()

        override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavors.any { it == flavor }

        override fun getTransferData(flavor: DataFlavor): Any = when {
            flavor == blockFlavor -> encoded
            flavor == htmlDocumentFlavor -> htmlDocument
            flavor == htmlFlavor -> fragment
            flavor == rtfFlavor -> ByteArrayInputStream(rtfBytes)
            flavor == DataFlavor.stringFlavor || flavor == textFlavor -> text
            else -> throw UnsupportedFlavorException(flavor)
        }
    }
}
