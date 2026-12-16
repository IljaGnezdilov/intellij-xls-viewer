package org.cprime.xlsviewer.editor.state

import org.cprime.xlsviewer.edit.EditSession
import org.cprime.xlsviewer.model.XlsDocument
import java.util.Locale

/**
 * Document state holder of [org.cprime.xlsviewer.editor.XlsEditorPanel]: the shown document,
 * its edit session and the flags that decide whether editing is available.
 */
internal class EditorPanelState {

    val locale: Locale = Locale.getDefault()
    var document: XlsDocument? = null
    var editSession: EditSession? = null
    var loadedStamp = -1L
    var readOnly = false
    var readOnlyBecauseOfSize = false
    var saving = false
    var busy = false
    var externalWritePending = false
    var externalChangeOnDisk = false
    var disposed = false

    val isModified: Boolean get() = editSession?.isModified == true

    fun editableNow(): Boolean = !readOnly && !busy && !saving && editSession != null
}
