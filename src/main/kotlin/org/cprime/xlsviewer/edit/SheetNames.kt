package org.cprime.xlsviewer.edit

import org.cprime.xlsviewer.XlsViewerBundle

/**
 * Excel's rules for worksheet names, shared by the editor UI, the journal validation and
 * [WorkbookWriter]: a name is at most 31 characters long, cannot contain `[]:*?/\` or control
 * characters, cannot start or end with an apostrophe, cannot be blank, is unique without regard
 * to case and cannot be the reserved name `History`.
 */
object SheetNames {

    /** Excel's limit, also the point where POI silently truncates a name. */
    const val MAX_LENGTH = 31

    private const val FORBIDDEN = "[]:*?/\\"
    private const val RESERVED = "History"

    /**
     * Localized reason why [name] cannot be used for a worksheet, or null when it can.
     * [others] are the names already taken (the sheet being renamed is excluded by the caller).
     */
    fun problem(name: String, others: Collection<String>): String? = when {
        name.isBlank() -> XlsViewerBundle.message("sheet.name.empty")
        name.length > MAX_LENGTH -> XlsViewerBundle.message("sheet.name.tooLong", MAX_LENGTH)
        name.startsWith("'") || name.endsWith("'") -> XlsViewerBundle.message("sheet.name.quotes")
        name.any { it in FORBIDDEN || it.code < 0x20 } -> XlsViewerBundle.message("sheet.name.invalid", FORBIDDEN)
        name.equals(RESERVED, ignoreCase = true) -> XlsViewerBundle.message("sheet.name.reserved")
        others.any { it.equals(name, ignoreCase = true) } -> XlsViewerBundle.message("sheet.name.duplicate", name)
        else -> null
    }

    /** Lowest free `base` + number, for example `Sheet1`, `Sheet2`… */
    fun uniqueName(base: String, existing: Collection<String>): String {
        var index = 1
        while (true) {
            val candidate = base + index
            if (existing.none { it.equals(candidate, ignoreCase = true) }) return candidate
            index++
        }
    }
}
