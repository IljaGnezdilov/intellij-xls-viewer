package org.cprime.xlsviewer

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

/**
 * What closing a tab or a project does with a workbook that has unsaved changes. Background saves
 * of the IDE never write a workbook, whatever is selected here.
 */
enum class CloseAction {
    /** Write the workbook to disk. */
    SAVE,

    /** Drop the changes; the file on disk stays as it is. */
    DISCARD,
}

/**
 * Application level settings: view options, clipboard behavior and the last viewed position per
 * file.
 */
@State(name = "XlsViewerSettings", storages = [Storage("xlsViewer.xml")])
class XlsViewerSettings : PersistentStateComponent<XlsViewerSettings.State> {

    class State {
        var originalColors: Boolean = false
        var showGridlines: Boolean = true
        var onlyDiffs: Boolean = true
        var diffContext: Int = 1
        var showEmptyChanges: Boolean = false
        /** Set after the user has acknowledged that saving rewrites the workbook with POI. */
        var warnedAboutRewrite: Boolean = false
        /** Applied when a tab or a project with unsaved changes is closed. */
        var closeAction: CloseAction = CloseAction.SAVE
        /**
         * Also publish Rich Text Format on the clipboard. LibreOffice and Excel put RTF before
         * HTML in their paste priority, so it is the only way to transfer cell borders and exact
         * font sizes there - at the price of number formats, which RTF cannot describe: those
         * applications guess them from the displayed text (a currency like `1 234,50 EUR` paste
         * as text). Off by default.
         */
        var rtfClipboard: Boolean = false
        /**
         * Whether .xls/.xlsx conflicts are offered the workbook merge tool. When off they open in
         * the binary viewer and the Merge Workbooks action is disabled. Defaults to on; older
         * config files without the flag read back as true.
         */
        var mergeToolEnabled: Boolean = true
        var files: MutableList<FileState> = mutableListOf()
    }

    class FileState {
        var path: String = ""
        var sheet: Int = 0
        var row: Int = 0
        var col: Int = 0
        var zoom: Float = 1f
    }

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
        myState.diffContext = myState.diffContext.coerceIn(0, 3)
    }

    fun fileState(path: String): FileState? = myState.files.firstOrNull { it.path == path }

    fun updateFile(path: String, sheet: Int, row: Int, col: Int, zoom: Float) {
        val existing = myState.files.firstOrNull { it.path == path }
        if (existing != null) {
            existing.sheet = sheet
            existing.row = row
            existing.col = col
            existing.zoom = zoom
            return
        }
        myState.files += FileState().apply {
            this.path = path
            this.sheet = sheet
            this.row = row
            this.col = col
            this.zoom = zoom
        }
        while (myState.files.size > MAX_TRACKED_FILES) {
            myState.files.removeAt(0)
        }
    }

    companion object {
        private const val MAX_TRACKED_FILES = 200

        fun getInstance(): XlsViewerSettings = service()
    }
}
