package org.cprime.xlsviewer.edit

import org.apache.poi.hssf.usermodel.HSSFCellStyle
import org.apache.poi.hssf.usermodel.HSSFFont
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hssf.util.HSSFColor
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.Color
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.Font
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.VerticalAlignment
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFCellStyle
import org.apache.poi.xssf.usermodel.XSSFColor
import org.apache.poi.xssf.usermodel.XSSFFont
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.cprime.xlsviewer.model.BorderKind
import org.cprime.xlsviewer.model.BorderSide
import org.cprime.xlsviewer.model.Borders
import org.cprime.xlsviewer.model.CellStyleModel
import org.cprime.xlsviewer.model.FontModel
import org.cprime.xlsviewer.model.HAlign
import org.cprime.xlsviewer.model.VAlign
import kotlin.math.roundToInt

/**
 * Turns the portable style description of a pasted cell into a real cell style (and font) of the
 * workbook being written.
 *
 * One instance belongs to one rendered workbook: it caches the styles and fonts it created, so
 * pasting one appearance into a thousand cells adds a single XF record. The description only
 * covers what the viewer models - a solid fill, four borders, alignment and the number format.
 * Patterns, protection and diagonal borders are preserved only inside one workbook, where the
 * source XF record is reused by [WorkbookEdit.SetCellFormat] instead.
 */
internal class PortableStyles(private val workbook: Workbook) {

    private val styles = HashMap<CellStyleModel, CellStyle>()
    private val fonts = HashMap<FontModel, Font?>()
    private val formats = HashMap<String, Short>()

    /** Cell style for [style], or the workbook default when it cannot be created. */
    fun cellStyle(style: CellStyleModel): CellStyle {
        val key = style.copy(index = 0)
        styles[key]?.let { return it }
        val created = runCatching { create(key) }.getOrDefault(workbook.getCellStyleAt(0))
        styles[key] = created
        return created
    }

    private fun create(style: CellStyleModel): CellStyle {
        val cellStyle = workbook.createCellStyle()
        font(style.font)?.let { cellStyle.setFont(it) }
        fill(cellStyle, style.fillColor)
        borders(cellStyle, style.borders)
        cellStyle.setAlignment(alignment(style.hAlign))
        cellStyle.setVerticalAlignment(verticalAlignment(style.vAlign))
        if (style.indent > 0) cellStyle.setIndention(style.indent.toShort())
        cellStyle.setWrapText(style.wrap)
        cellStyle.setShrinkToFit(style.shrinkToFit)
        if (style.rotation > 0) cellStyle.setRotation(style.rotation.toShort())
        numberFormat(cellStyle, style.dataFormat)
        return cellStyle
    }

    // ------------------------------------------------------------------ font

    private fun font(model: FontModel): Font? {
        if (fonts.containsKey(model)) return fonts[model]
        val created = runCatching { createFont(model) }.getOrNull()
        fonts[model] = created
        return created
    }

    private fun createFont(model: FontModel): Font {
        val font = workbook.createFont()
        font.setFontName(model.name)
        font.setFontHeightInPoints(model.sizePt.roundToInt().coerceIn(1, 409).toShort())
        font.setBold(model.bold)
        font.setItalic(model.italic)
        font.setUnderline(if (model.underline) Font.U_SINGLE else Font.U_NONE)
        font.setStrikeout(model.strikeout)
        val color = model.color
        if (color != null) {
            when (font) {
                is HSSFFont -> indexedColor(color)?.let { font.setColor(it) }
                is XSSFFont -> xssfColor(color)?.let { font.setColor(it) }
            }
        }
        return font
    }

    // ------------------------------------------------------------------ fill, borders, layout

    private fun fill(cellStyle: CellStyle, argb: Int?) {
        if (argb == null) return
        val color: Color = when (workbook) {
            is HSSFWorkbook -> paletteColor(argb)
            is XSSFWorkbook -> xssfColor(argb)
            else -> null
        } ?: return
        cellStyle.setFillForegroundColor(color)
        cellStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND)
    }

    private fun borders(cellStyle: CellStyle, borders: Borders) {
        cellStyle.setBorderLeft(borderStyle(borders.left.kind))
        cellStyle.setBorderRight(borderStyle(borders.right.kind))
        cellStyle.setBorderTop(borderStyle(borders.top.kind))
        cellStyle.setBorderBottom(borderStyle(borders.bottom.kind))
        borderColor(cellStyle, Side.LEFT, borders.left)
        borderColor(cellStyle, Side.RIGHT, borders.right)
        borderColor(cellStyle, Side.TOP, borders.top)
        borderColor(cellStyle, Side.BOTTOM, borders.bottom)
    }

    /** [BorderSide.color] is `0` when the cell relies on the default border color. */
    private fun borderColor(cellStyle: CellStyle, side: Side, border: BorderSide) {
        if (!border.visible || border.color == 0) return
        when (workbook) {
            is HSSFWorkbook -> {
                val index = indexedColor(border.color) ?: return
                val hssf = cellStyle as? HSSFCellStyle ?: return
                when (side) {
                    Side.LEFT -> hssf.setLeftBorderColor(index)
                    Side.RIGHT -> hssf.setRightBorderColor(index)
                    Side.TOP -> hssf.setTopBorderColor(index)
                    Side.BOTTOM -> hssf.setBottomBorderColor(index)
                }
            }

            is XSSFWorkbook -> {
                val color = xssfColor(border.color) ?: return
                val xssf = cellStyle as? XSSFCellStyle ?: return
                when (side) {
                    Side.LEFT -> xssf.setLeftBorderColor(color)
                    Side.RIGHT -> xssf.setRightBorderColor(color)
                    Side.TOP -> xssf.setTopBorderColor(color)
                    Side.BOTTOM -> xssf.setBottomBorderColor(color)
                }
            }

            else -> Unit
        }
    }

    private fun numberFormat(cellStyle: CellStyle, format: String) {
        if (format.isEmpty() || format == "General") return
        val index = formats.getOrPut(format) {
            runCatching { workbook.createDataFormat().getFormat(format) }.getOrDefault(0)
        }
        if (index.toInt() != 0) cellStyle.setDataFormat(index)
    }

    // ------------------------------------------------------------------ colors

    /** Nearest palette color of [argb]; BIFF8 stores colors by index. */
    private fun paletteColor(argb: Int): HSSFColor? {
        val book = workbook as? HSSFWorkbook ?: return null
        return runCatching {
            book.customPalette.findSimilarColor(red(argb), green(argb), blue(argb))
        }.getOrNull()
    }

    private fun indexedColor(argb: Int): Short? = paletteColor(argb)?.index

    /** OOXML stores the RGB value itself, so no palette is involved. */
    private fun xssfColor(argb: Int): XSSFColor? {
        if (workbook !is XSSFWorkbook) return null
        return runCatching {
            XSSFColor(
                byteArrayOf(red(argb).toByte(), green(argb).toByte(), blue(argb).toByte()),
                null,
            )
        }.getOrNull()
    }

    private fun red(argb: Int): Int = (argb shr 16) and 0xFF

    private fun green(argb: Int): Int = (argb shr 8) and 0xFF

    private fun blue(argb: Int): Int = argb and 0xFF

    // ------------------------------------------------------------------ POI enums

    private fun borderStyle(kind: BorderKind): BorderStyle = when (kind) {
        BorderKind.NONE -> BorderStyle.NONE
        BorderKind.HAIR -> BorderStyle.HAIR
        BorderKind.THIN -> BorderStyle.THIN
        BorderKind.MEDIUM -> BorderStyle.MEDIUM
        BorderKind.THICK -> BorderStyle.THICK
        BorderKind.DASHED -> BorderStyle.DASHED
        BorderKind.DOTTED -> BorderStyle.DOTTED
        BorderKind.DOUBLE -> BorderStyle.DOUBLE
    }

    private fun alignment(align: HAlign): HorizontalAlignment = when (align) {
        HAlign.GENERAL -> HorizontalAlignment.GENERAL
        HAlign.LEFT -> HorizontalAlignment.LEFT
        HAlign.CENTER -> HorizontalAlignment.CENTER
        HAlign.RIGHT -> HorizontalAlignment.RIGHT
        HAlign.FILL -> HorizontalAlignment.FILL
        HAlign.JUSTIFY -> HorizontalAlignment.JUSTIFY
        HAlign.CENTER_ACROSS -> HorizontalAlignment.CENTER_SELECTION
        HAlign.DISTRIBUTED -> HorizontalAlignment.DISTRIBUTED
    }

    private fun verticalAlignment(align: VAlign): VerticalAlignment = when (align) {
        VAlign.TOP -> VerticalAlignment.TOP
        VAlign.CENTER -> VerticalAlignment.CENTER
        VAlign.BOTTOM -> VerticalAlignment.BOTTOM
        VAlign.JUSTIFY -> VerticalAlignment.JUSTIFY
        VAlign.DISTRIBUTED -> VerticalAlignment.DISTRIBUTED
    }

    private enum class Side { LEFT, RIGHT, TOP, BOTTOM }
}
