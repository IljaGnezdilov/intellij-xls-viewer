# AGENTS.md

Working notes for AI coding agents. User-facing documentation lives in [README.md](README.md)
(English, canonical) and [README.ru.md](README.ru.md) (translation); this file covers how to
build, change and ship the plugin without breaking it.

## Project

IntelliJ IDEA plugin **XLS Viewer** (`org.cprime.xlsviewer`, group `org.cprime`): a viewer for
Excel workbooks - legacy `.xls` (BIFF8) and modern `.xlsx` (OOXML) - with lightweight editing of
cell values, rows/columns and worksheets, a two-workbook diff that is picked up by the
platform diff view for Git and file comparisons, and a three-way cell merge of workbooks that
serves as the VCS conflict resolver and as a standalone `Tools | Merge Workbooks…` command. One
artifact serves IntelliJ IDEA 2025.1+ (`since-build=251`), i.e. 2025.1 through 2026.3 and newer.

## Non-negotiable constraints

- **Editing is deliberately narrow**: cell values (text, number, date, boolean, error),
  freeze panes, insert/delete rows and columns, row heights and column widths,
  copy/paste of cell values
  *and* cell formatting inside one workbook and between workbooks (also through the HTML
  clipboard of Excel, LibreOffice and Google Sheets), "clear formatting" / "clear contents"
  over a selection, and worksheet management (create, rename, delete). Formatting cannot be
  *changed* (no font/fill/border editors) and formulas cannot be entered. An editable sheet
  always carries one empty **spare row and column** at the end
  (`EditSession(spareTail = true)`, `SheetModel.padded`): typing
  into it or pasting there records a plain `SetCell` and grows the model, so extending a sheet
  must never go through `InsertRows`/`InsertColumns` - that is the cheap path by design. The
  spare tail is a model artifact of the editor only: the parser, the diff and read-only views
  keep the exact extent of the file. Any further extension must go through the journal/save
  design below, not by editing `SheetModel` alone: sheet operations are journal commands
  replayed by POI and re-parsed, exactly like row and column edits.
- **Row and column resizing is a non-structural size edit of the editor only.** It works
  while `XlsGridComponent.editingEnabled` is true and `onLineResize` is set, i.e. in
  `XlsEditorPanel` alone: the diff, the merge and read-only views neither drag a border
  (`lineResizeEdgeAt` returns null) nor offer the menu items (`editableNow()` is false), and
  the spare row/column is never a target (`EditController.resizeTargets`). The model stores
  pixels at 100% zoom and every conversion goes through `parse.LineMetrics`; the editing path
  normalises through `editableRowHeightPx`/`editableColumnWidthPx`, so the model holds
  exactly what a re-parse after saving returns. A resize updates the model immediately and
  records one journal command - `WorkbookEdit.SetRowHeights(sheetIndex, rows, heightPx:
  Float?)` or `SetColumnWidths(...)`, with `null` meaning "back to the sheet default"
  (`SheetModel.defaultRowHeightPx`/`defaultColWidthPx`) - as one `AppliedEdit.LineSize` undo
  step, also when a header multi-selection resizes several lines at once. Saving stays with
  `WorkbookWriter` alone: a row reset is `Row.setHeight(-1)` (standard height, `customHeight`
  dropped), a column reset writes the sheet default width explicitly
  (`Sheet.defaultColumnWidth * 256`), because POI has no public way to drop a
  `COLINFO`/`<col>` record. HSSF `shiftRows` carries neither row heights nor `zeroHeight`
  (XSSF moves the whole `CTRow`), so `WorkbookWriter.rowLayout`/`restoreRowLayout` snapshot
  and restore them around the row shift; column widths already travel through
  `columnLayout`/`restoreColumnLayout`.
- **Freezing panes is a non-structural view edit of the editor only.** It works
  from the cell context menu ("Freeze" / "Unfreeze") while `editableNow()` is true,
  i.e. in `XlsEditorPanel` alone: view-only workbooks keep "Freeze" disabled (and
  "Unfreeze" at `A1` of a frozen sheet), while at `A1` of a sheet without a freeze
  neither item is shown, and the diff and merge panels have no freeze command
  (their menus do not come from `ContextMenus`). A click on a cell `(r, c)` freezes
  the `r` rows above it and the `c` columns to its left, so the clicked cell is the
  first unfrozen one (`EditController.freezeAt(row, col)`): `rows`/`cols` are the
  click row and column, which is POI's `createFreezePane(colSplit = cols, rowSplit = rows)`.
  A new freeze replaces the previous one; `(0, 0)` removes it, so cell `A1` offers "Unfreeze"
  only while the sheet has a freeze and shows no item otherwise, and the cell that
  already is the freeze boundary offers a disabled "Freeze". The model is updated
  immediately (`SheetModel.withFreezePanes`) and one journal command -
  `WorkbookEdit.SetFreezePanes(sheetIndex, rows, cols)` - is recorded as one
  `AppliedEdit.Freeze` undo step: no render and no re-parse are needed, so undo/redo
  go through `EditSession.applyFreezePanes`/`commitUndoFreeze`/`commitRedoFreeze`
  (the undo is refused when the journal entry is not the last one) and the panel
  refreshes with `XlsEditorPanel.refreshAfterFreeze`, which shares the
  view-preserving `refreshMetricsKeepingView` with a line resize: it calls
  `chrome.grid.updateSheetMetrics`, keeping the selection, header selection, active
  cell and scroll (never `updateCellValues`/`updateSheet`).
  Saving stays with `WorkbookWriter.setFreezePanes` alone: it calls the
  two-argument `sheet.createFreezePane(edit.cols, edit.rows)`, because the
  four-argument form keeps the old top-left unfrozen cell and would leave a
  previous freeze or split position in place; `(0, 0)` drops the pane in both
  containers (HSSF removes the `PaneRecord`, XSSF unsets the pane), and
  `adjustFreezePaneForRows`/`adjustFreezePaneForColumns` keep shifting an existing
  freeze around row and column edits. Freeze state is not merged into the diff or
  the merge: `DiffSides` only maps the source freeze for display, `MergeSides`
  builds every pane with `freezeRows = 0`/`freezeCols = 0`, and the merge journal
  carries no freeze command (the result keeps the ours workbook's pane) - do not
  add freeze items there.
  The frozen band is outlined by a boundary line "as in Google Sheets": three
  painters - `XlsGridComponent.paintFreezeBoundary` (called from `paintComponent`
  between `paintPasses` and `paintResizeGuide`) and the horizontal segment of
  `XlsRowHeader` (between `paintRows` and the separator) plus the vertical segment of
  `XlsColumnHeader` (between `paintColumns` and the separator) - keep the line
  unbroken through the cells and the headers; `XlsCorner` paints nothing. The colour
  is the theme token `XlsTheme.freezeBoundary` (`blend(sheetBackground, defaultText,
  0.42)`, `Color(0x80, 0x80, 0x80)` with "Excel colors"). The line is
  `FREEZE_BOUNDARY_WIDTH = 2` screen pixels at every zoom level (never `JBUI.scale`d)
  and covers the pixel columns/rows `[boundary-1, boundary]`, where `boundary` is
  `visible + geometry.colX[min(freezeCols, colCount)]` /
  `rowY[min(freezeRows, rowCount)]` (all three painters clamp the split to the sheet
  extent, so a transient freeze equal to `rowCount`/`colCount` stays in range), clipped
  to the visible rect; it is painted after `paintPasses`, so it sits above the cell content,
  selection tint and the selection frame (which runs along the outside of a selected block, the
  active cell's frame included) - the freeze line overwrites a selection frame it crosses - and
  below the transient resize guide, does not depend on `gridlinesVisible()`, and is omitted
  on an axis with no frozen lines. The same rule applies to a frame starting at the freeze
  boundary (a selection whose first row/column is the first unfrozen one): the frozen pass skips
  it and the body pass clip cuts its leading overshoot band at the line, so the frame starts
  without that leading side and the freeze boundary is painted in its place. The diff shows the
  boundary because `DiffSides.mapFreeze`
  maps the source freeze; `MergeSides` keeps `freezeRows = 0`/`freezeCols = 0`, so
  the merge panes never draw it. It is a plain indicator, not a drag handle - do not
  add hit testing, events or a drag to it.
- **Formatting crosses workbooks as a description, never as a style id.** A style id is an XF
  index of one workbook. Inside one workbook a paste reuses the record
  (`WorkbookEdit.SetCellFormat`), which keeps the parts the viewer does not model (patterns,
  protection, diagonal borders). A block from another workbook carries `CellStyleModel`
  descriptions in `ClipboardBlock.styles`; the target session registers them in
  `EditSession.portableStyles` under ids at or above `StyleTable.PORTABLE_BASE` (1 000 000, a
  range no parsed workbook uses), `assign()` re-applies the merged style table after every
  document replacement, and `WorkbookEdit.SetCellStyle` makes `edit.PortableStyles` build one
  cached XF/font record per distinct appearance on save. Never write a portable id through
  `SetCellFormat`, never serialize a `CellStyleModel` with Java serialization, and never apply
  the formatting to `SheetModel` only: it is still written by `edit.WorkbookWriter` alone.
  **`registerStyle` has to invalidate `mergedTable`** (`EditSession.mergedTable`): it caches the
  table merged from the styles known at that moment, so without the reset only the *first*
  cross-workbook paste of a session shows its formatting - later cells point at ids the sheets'
  table does not hold and silently fall back to the workbook default (the saved file is correct,
  because the journal carries the description; only the grid lies until the next re-parse).
- **All saves go through `edit.WorkbookWriter`**: it replays the `EditSession` journal on the
  original bytes with POI. Never write a workbook by serialising `SheetModel`, and never write
  a file directly to the `VirtualFile` outside `edit.WorkbookFileWriter.write` (write action,
  read-only check, locked-file probe, external-change check).
- **The diff grid stays non-editable.** `XlsGridComponent.editingEnabled` is false in
  `XlsDiffPanel`, and the diff sheet tabs are not editable (`XlsSheetTabs.editingEnabled`
  false: no `+` tab, no inline rename). Reverting from the diff is a separate context-menu
  command: it builds a `WorkbookEdit` journal (`diff.DiffRevert`) for the pane that was
  clicked, writes that pane's local file through `WorkbookFileWriter`, and reloads the diff.
  Cells and rows/columns transfer values and the number format only, a worksheet recreated by
  a sheet revert gets values only (no formats, widths, merges or formulas) and is refused
  above `DiffRevert.MAX_RESTORED_CELLS`; formulas are written as their cached value. There is
  no undo: the file is rewritten at once, so recovery is VCS or Local History.
- **Saving is lossy by nature**: POI rewrites the workbook. Keep the first-save warning, the
  50 MiB editable limit, formula recalculation and the "reparse after structural edit" pipeline
  intact. Any change that silently alters unrelated workbook parts is a bug.
- **The viewer and the diff never fight over the file.** Every write goes through
  `edit.WorkbookFileWriter` with the writing panel as `origin`; a successful write publishes
  `WorkbookWriteNotifier`, the editor reloads when it has no unsaved changes (and shows
  `status.modified.external` otherwise), and the diff re-reads both sides. Before a revert the
  diff refuses when `WorkbookEditors.withUnsavedChanges` is not empty - that helper searches
  **every open project**, because a diff request does not always carry one. Never write the file
  from a second path: the editor and the diff share one guard, one rollback and one notification.
  Writes made outside the IDE (a revert in Local Changes, `git checkout`, another tool) are picked
  up through `edit.FileContentWatcher`: `git4idea` rewrites the file and calls
  `RefreshQueue.refreshPaths`, which raises an ordinary `VFileContentChangeEvent` - do not filter
  out refresh events. `WorkbookFileWriter` marks the file via `WorkbookWriteNotifier.beginWrite`
  for the duration of `setBinaryContent`, because the VFS publishes that event synchronously from
  inside the write action, before `fire` runs; without the mark every neighbour would parse the
  same bytes twice (the diff would re-read both sides).
- **The merge writes through the same guarded path - and only through it.** `merge.XlsMergePanel`
  is the single merge writer, and it refuses in three cases before anything touches the file: an
  unresolved conflict (`canApply`), an open editor of the target file with unsaved changes
  (`openEditorHasUnsavedChanges` commits the pending edits of `WorkbookEditors.all(file)` and
  refuses when one stays modified or keeps a pending edit, the same test `XlsDiffPanel` makes
  before a revert), and a changed `modificationStamp` - compared before and after the render, so a
  write made outside the IDE is caught. The write itself runs confirm → `MergeWriter.render` →
  `WorkbookParser.open` validation → `WorkbookFileWriter.write` with the panel as `origin`. In the
  VCS window the panel does not hand its bytes to the platform: `XlsMergeViewer.getResolveAction`
  returns an action for `MergeResult.RESOLVED` only, and after its own write the panel calls
  `context.finishMerge(MergeResult.RESOLVED)` - `applyResult(RESOLVED)` writes nothing, while
  `applyResult(LEFT/RIGHT/CANCEL)` rewrites the output with a raw `setBinaryContent` and would
  bypass every guard, so those results have no action and stay the window's discard path. The
  standalone `Tools | Merge Workbooks…` dialog writes the merged result in place into the "ours"
  file and has no second write path either (`XlsMergeResultDialog` offers Close alone).
- **A workbook is written only on an explicit save.** Ctrl+S / the main toolbar "Save All" / File |
  Save All reach `editor.XlsSaveAllAction`, a delegating wrapper around the platform `SaveAll`
  action installed from `XlsEditorStartup`; the panel's Save button and the close prompts write
  too. Nothing else may write. The two deliberate exceptions are user commands on a diff or merge
  window - the diff revert and the merge Apply - and both go through `WorkbookFileWriter` and
  refuse while an open editor of that file holds unsaved changes.
  `FileDocumentManagerListener.beforeAllDocumentsSaving` also fires for background saves:
  `SaveAndSyncHandlerImpl` calls `saveAllDocuments(false)` when the IDE frame
  is deactivated ("Save files on frame deactivation" is on by default) and when the IDE is idle,
  and VCS operations and run configurations call it as well; `saveAllDocuments` never tells its
  listeners whether the save was explicit. Writing from that callback (the removed
  `XlsSaveListener`) silently rewrote a workbook the user had not saved.
- **Closing a tab or a project applies one setting.** `XlsViewerSettings.closeAction` (SAVE by
  default, DISCARD optional, Settings | Tools | XLS Viewer, `XlsViewerConfigurable`) is applied by
  `editor.XlsClosePolicy` from three places: `XlsFilePreCloseCheck`, the project-close veto and
  `XlsClosePrompt`. The platform asks plugins in two ways - `closeFileWithChecks` (the tab's close
  button and `Ctrl+F4`) runs `VirtualFilePreCloseCheck` and can cancel the close, while a middle
  click, `Alt+click` "close others", dragging the tab out and `closeAllFiles` go through
  `FileEditorManagerImpl.closeFile(..., runChecks = false)` and only publish `beforeFileClosed`,
  after which the tab is removed regardless of the listener. Never add a Cancel option to the
  latter: it cannot be honoured. The background-save rule above is unchanged - this setting is
  about an explicit close only.
- **No internal platform API.** `verifyPlugin` fails on `INTERNAL_API_USAGES`, and the
  Marketplace review rejects such builds. The diff tool is registered programmatically by
  `XlsDiffToolRegistrar`; do not reintroduce `com.intellij.diff.impl.DiffToolSubstitutor`
  or `ApplicationInitializedListener`.
- Do not rename the plugin id, the `org.cprime.xlsviewer` package or the vendor metadata.
- Releases must stay compatible with **build 251**: compile against the 2025.1 IDE.
- **Bytecode target is Java 21, never 25.** 2025.1–2026.1 run on JBR 21; Java 25 classes fail
  there with `UnsupportedClassVersionError` before any plugin code runs. JDK 25 is only the
  compiler (`jvmToolchain(25)` + `jvmTarget = JVM_21`). The Verifier catches this only because
  the oldest IDE (JBR 21) is in its matrix — do not drop the 2025.1 target.
- **Kotlin API level is pinned to 2.1** (`apiVersion`/`languageVersion` on `compileKotlin`):
  2025.1 bundles stdlib 2.1.10 and the stdlib is not packaged with the plugin. Raising it
  without raising the supported IDE range breaks 2025.1 at runtime with `NoSuchMethodError`.
- UI invariants that were fixed deliberately:
  - the selection frame is an outside frame: a fixed 2 screen pixel band
    (`SELECTION_FRAME_WIDTH = 2`, never scaled by zoom) occupying the pixels directly outside
    the block edge (`SELECTION_FRAME_OVERSHOOT = 2` screen pixels outward), in
    `theme.activeCellOutline`, drawn with axis-aligned `fillRect` bands (no stroke) for every
    range of `selectionRanges()` - one rectangle for a plain selection, one closed frame per
    range for a header multi-selection (never a bounding box), and the outer frame for a single
    cell too. The active cell gets the same outer frame from the same pass through the shared
    `paintRangeFrame` helper, resolved from `activeRow`/`activeCol` and `sheet.regionAt` (a
    merged region in full); when the selection is a single cell or a merged region the active
    cell frame coincides with it and is painted twice in the same colour. At every edge of the
    sheet the band moves inside the block by geometry: the left band starts at 0 (the top band
    at 0) when the block edge sits closer than `SELECTION_FRAME_OVERSHOOT` px to the component
    edge or past it (`x1 - overshoot < 0` /
    `y1 - overshoot < 0`), and the right band is placed at
    `[x2 - SELECTION_FRAME_WIDTH, x2)` (the bottom at `[y2 - SELECTION_FRAME_WIDTH, y2)`) when
    `x2 + overshoot > totalWidth` / `y2 + overshoot > totalHeight`. Hidden
    rows or columns on an edge have zero extent and therefore count as that edge too, so the
    frame closes inside the component's `preferredSize` and is never clipped.
    `paintSelectionFrames` runs from `paintPass` after `paintCells`, in the clip of each frozen
    quadrant, so the frame lies over cell fills, selection tint, diff marks and search outlines
    but stays below `paintFreezeBoundary` and `paintResizeGuide`. It receives the pass's
    row/column range and skips ranges that do not intersect it, so a frame
    ending on the last frozen row/column breaks at the freeze line: the whole overshoot band lies
    outside the quadrant clip and is dropped, the frame ends without that side at the freeze line
    (intentionally), does not leak into the neighbouring quadrant and does not flicker while
    scrolling. The former bold 3 px active-cell stroke in `paintCell` is gone, so there is no
    inner outline around the active cell; there is no fill handle. A selected header band carries
    no frame any more: the 1 px `accent` range frames were removed and the solid
    `headerSelectionBackground` fill with the inverted label is the only marker;
  - row and column headers are drawn in the plain platform label font
    (`XlsGridComponent.headerFont()` is `UIUtil.getLabelFont()`) with desktop text antialiasing
    (`GraphicsUtil.setupAntialiasing` in `XlsRowHeader`/`XlsColumnHeader.paintComponent` - the
    same call `JBTable.paint` makes; shape antialiasing stays off, so the 1px separators stay
    crisp; do not use the deprecated `UIUtil.applyRenderingHints`). Synthetic bold is
    deliberately not requested: the JBR `Inter` family has no Bold face, so
    `deriveFont(Font.BOLD)` only thickened the strokes artificially; the metrics and geometry
    (`headerHeight`, `rowHeaderWidth`) did not change. A selected header band is painted as in
    Excel: one solid fill of `theme.headerSelectionBackground` over the whole band, both for a
    `HeaderSelection` range and for the row/column span of a plain cell selection (the
    `XlsHeaders` branches are not split), with the inverted label from the file-level
    `headerLabelColor(theme, selected, spare)`: selected -> `headerSelectionForeground` (the
    spare "+" included), unselected spare -> `accent`, otherwise `headerForeground`.
    `headerSelectionBackground` is `blend(accent, Color.BLACK, 0.18)` (`HEADER_SELECTION_SHADE`,
    private) and does not depend on `originalColors`, so in the "use Excel colors" mode the blue
    stays visible on the light grey header background; `headerSelectionForeground` comes from the
    public companion `XlsTheme.headerSelectionText(background)`: white when the relative
    luminance is at most `0.55f` (`HEADER_SELECTION_TEXT_THRESHOLD`) - the standard accent - and
    black for an anomalously light accent. The old `headerSelection` token (alpha 110) is gone.
    There is no accent frame around a header range any more, and internal separators inside a
    selected band are not drawn (the existing `if (!selected) gridLine` keeps the line of the
    unselected neighbour). Diff markers (dot, gap line) and the paint order are unchanged: fill ->
    label and markers -> `paintFreezeBoundary` -> separator -> `paintResizeGuide`, so the freeze
    boundary and the resize guide stay on top of the fill. The virtual spare row/column shows a
    centered accent "+" instead of its number/letter (`rowHeaderLabel`/`columnHeaderLabel`). At
    the container limit the last row/column is real, so the number/letter comes back and the "+"
    is not drawn. Read-only views and the diff never show the marker;
  - the `▲▼◀▶` navigation pad is one 2×2 block without gaps (50×50, four 25×25 cells);
  - diff markers: yellow = changed, green = added, red = deleted;
  - mark contours are areas, not per-cell frames: 4-connected marked cells form one area with a
    single perimeter contour - a fixed 2 screen pixel band (`MARK_CONTOUR_WIDTH = 2`, never
    scaled by zoom) centred on the cell border line, one pixel inside the area and one pixel on
    the neighbour, so neighbouring cells have no gap; at the sheet edge the band is pushed
    inside the sheet and a 1 px sheet keeps a 1 px band. The geometry is `ui.MarkAreaOutline`
    (`MarkedRect`/`MarkContourRun`/`MarkContourCorner`, `MarkAreaOutline.build(colX, rowY,
    rects, sameGroup)`); a merged region is one `MarkedRect` from its anchor, while a mark on a
    non-anchor cell, in a hidden row/column or in a placeholder contributes no area. The outline
    is cached in `XlsGridComponent.markAreas` and rebuilt by `rebuildMarkAreas` only on a model
    or geometry change - `setSheet`, `updateSheet`, `updateCellValues`, `updateSheetMetrics`,
    `setZoom` (through `rebuildGeometry` or the size-unchanged mark branch of
    `updateCellValues`) - never on paint; the cache stores mark ordinals, not colours, so a theme
    change needs no rebuild. Colours stay per segment: every contour segment takes the colour of
    the mark of its cell (yellow CHANGED, green ADDED, red DELETED through `theme.markColor`; a
    1x1 corner pixel takes the token of the incident vertical side, else of the horizontal one).
    Cells inside one area stay visible through internal borders: a 1 px dashed 2/2 line
    (`MARK_DASH_STROKE`) in the colour of the left (vertical edge) / top (horizontal edge)
    cell's mark, drawn by `paintInternalMarkEdges` from `paintCell` only when the neighbour
    anchor is in the same group (an O(1) lookup against the cached anchors per neighbour; a
    neighbour outside the sheet or in another group draws nothing). A plain cell checks its one
    neighbour per edge, while a merged region checks the neighbour row by row on the right edge
    and column by column on the bottom edge (`paintInternalRightEdge`/`paintInternalBottomEdge`)
    and draws one continuous dash run per span of consecutive member lines. A merged region
    reaching past the sheet extent is clamped to it when the area is built (`markableRange`);
    the anchors stay keyed by the unclamped cells. Layer: the dashes sit over the tint, gridlines
    and cell borders and below the text; `paintMarkContours` (called from `paintPass` after
    `paintCells`) draws the contours over the cell text and the gap lines and below
    `paintSelectionFrames`, `paintFreezeBoundary` and `paintResizeGuide`. Gap lines reuse the
    same `MARK_DASH_STROKE` (same look); search outlines, diff navigation and revert are
    unchanged; added/deleted rows and columns still get hatched filler bands, not row/column
    outlines. Do not go back to per-cell inset frames (`drawRect(rect.x + 1, rect.y + 1,
    width - 3, height - 3)`): the visual gap between neighbouring cells is a bug. Do not draw
    the internal borders solid;
  - merge markers in the merge preview: an unresolved conflict is a tint plus a thick 2 px
    contour, a resolved one a thin 1 px inner-half contour without tint (`MergeMark.CONFLICT`/
    `RESOLVED` from `SheetDiffMarks.mergeCellMark`, colors `XlsTheme.mergeConflict`/
    `mergeResolved` through `mergeColor`/`mergeTint`). Both marks share one merge
    `MarkAreaOutline` with the mark ordinal as the group: CONFLICT and RESOLVED are separate
    groups and are never merged into one area; where they touch on a shared line the thick
    CONFLICT band stays on top of the thin RESOLVED contour (`paintContour` paints thin runs
    before thick ones on each axis). The thick band centres on the cell border exactly
    like a diff area; the thin contour is the inner half of that band (top/left on the line,
    bottom/right one pixel inside); adjacent cells of the same mark get the same dashed internal
    border as a diff area, in the merge colour. Merge conflict navigation (`F7`/`Shift+F7`,
    `‹`/`›`) and the Apply guards are unchanged. The marks are additive:
    `SheetDiffMarks.mergeConflicts` defaults to an empty map, so a diff or read-only sheet
    carries no merge marks and the merge contour build is skipped entirely;
  - the merge window is four grids in one vertical split: the read-only sources (Base | Ours |
    Theirs, or Ours | Theirs when the merge is two-way - no base pane is created at all) form one
    `GridLayout` row above the result, and the divider is draggable (`JSplitPane`, 0.45). The
    sources show their own side at the aligned positions with their own styles and merged regions
    and placeholders where that side has no line, but carry no merge or diff marks; the active cell
    and the scroll position are mirrored across every pane, the status bar always describes the
    result cell, and the result grid is the only interactive pane (`onPopup` is set there alone,
    there is no click-to-resolve);
  - "Only changes" is on by default with context 1 and is persisted between sessions;
  - empty changes (both cells empty: formatting-only, empty formula result, whitespace-only
    text) are hidden by default - not marked, not counted, not kept visible in "Only
    changes" - and the status bar reports how many were hidden. The "Show empty changes"
    checkbox (off by default, persisted) brings the old behaviour back. Added/deleted rows
    and columns are always shown, even when empty (`ignoreEmptyChanges` in `SheetDiffer`);
  - a right-click inside the selected block keeps the selection, so "Clear formatting",
    "Clear contents" and paste act on the whole block; only a right-click outside the block
    selects the clicked cell. Windows reports the popup trigger on *release*, so the
    right-button press in `XlsGridComponent.mousePressed` must not fall through to
    `selectRange` - `showPopup` decides on the release. A row/column header right-click still
    selects that row/column, as in Excel - unless the clicked header is already part of the
    current header selection, which is then kept (`selectRowForMenu`/`selectColumnForMenu`).
  - header selection of whole rows or columns (`model.HeaderSelection(axis, ranges)`): clicking
    a row/column header selects it, dragging extends from the pressed header, `Shift`+click
    spans from the anchor, `Ctrl`/`⌘`+click toggles one index (adjacent ranges merge; removing
    the only selected index is ignored), and a press on the corner selects every cell of the
    sheet (`selectAllCells`, which clears the header selection and leaves a plain whole-sheet
    cell block). Only one axis is selected at a time: any header operation on the other axis
    replaces the selection. `HeaderSelection` validates its ranges in `init`: non-empty, sorted,
    disjoint, non-adjacent, `first <= last`; an empty selection is not representable. While
    `grid.headerSelection != null`, `grid.selection` is only the **bounding rectangle** of the
    selected rows/columns (`syncSelectionFromHeader`), so do not use `selection` as the edited
    area in header mode: consumers go through `selectionRanges()` (one full-width row band /
    full-height column band per range), `selectedRowRanges()`/`selectedColumnRanges()` (empty
    for the other axis; a plain cell block reports its row or column span),
    `isCellInSelection(row, col)` and `rowHeaderRange`/`columnHeaderRange` (header painting).
    `hasMultiHeaderSelection` is true for a header selection that is not a single index. Any
    cell-level operation (`selectCell`, `selectRange`, `move`/`moveTo`, `selectArea`,
    `setSheet`, `updateSheet`, `updateCellValues` when the size changes) clears the header
    selection; `updateCellValues` keeps it when the sheet size is unchanged. A header press
    commits a pending cell edit first and does nothing when the edit cannot be committed. The
    headers of the selected axis are highlighted with a solid `headerSelectionBackground` fill
    and an inverted `headerSelectionForeground` label (no accent frame) - the same Excel-like
    marker the row/column span of a plain cell block gets; the grid paints each range's band as
    selected, including the spare row/column when it is part of the selection, and the headers of
    the other axis are not highlighted. When the whole sheet is selected (`selectAllCells`: no
    header selection and `selection` covers `0 until rowCount` x `0 until colCount` of the shown
    model, the spare trailing line of a padded sheet included) the corner is filled with
    `headerSelectionBackground`, as in Excel (`XlsCorner.wholeSheetSelected`) while
    `headerSelectionEnabled` is on; a 1x1 sheet is indistinguishable from a single selected
    cell, and the merge panes are not affected - the corner highlight is part of the
    header-selection contract and stays off there (`headerSelectionEnabled` false).
    `XlsEditorPanel.updateStatus` repaints `chrome.corner` and `XlsDiffPanel.updateStatus`
    repaints `leftCorner`/`rightCorner` next to the headers, because the corner can change colour
    on a selection change alone. `XlsMergePanel` sets
    `grid.headerSelectionEnabled = false` (with it off the header presses and `selectAllCells`
    are no-ops and `selectRow`/`selectColumn` leave the header selection unset): the merge
    resolves per cell and mirrors one selection across four panes, which is a separate design.
    `XlsGridComponent.copySelectionFrom(other)` mirrors the cell selection, header selection,
    active cell and anchors between the diff panes and drops the drag state.
  - buttons in the editor and diff headers are flat `XlsToolbarButton`s: transparent at rest,
    `ActionButton.hoverBackground` on hover, `ActionButton.pressedBackground` while pressed.
    They carry their own `disabledIcon`, because the flat look removes the background difference
    between enabled and disabled. Do not go back to a plain `JButton` with
    `JButton.buttonType = "toolbar"`: the LAF ignores that value and never paints hover/pressed.
  - icon-only and zoom buttons are square (`XlsToolbarButton(square = true)`): the LAF gives them
    a wide minimum width (about 86 px for a 16 px icon), so the wide rectangle has to be
    overridden, while the height stays the theme-provided one;
  - the editor and diff headers use `XlsHeaderLayout`, not `BorderLayout` with WEST/EAST groups:
    a `BorderLayout` never shrinks a side, so the actions overlapped the sheet picker as soon as
    the editor got narrow. The layout keeps one row while everything fits (actions right-aligned)
    and moves the actions below the sheet group, wrapping them, otherwise.
  - search exists in the workbook viewer only (`XlsEditorPanel`); the diff and merge grids have
    no search (`onFind` is set only by the editor panel, and the `onFind` setter binds/unbinds
    the `xls-find` stroke, so a grid without an owner leaves the find shortcut free instead of
    swallowing it with an empty action). The search marks are additive:
    `XlsGridComponent.searchMatches` defaults to an empty array and `currentSearchMatch` to
    `null`, and `setSheet`/`updateSheet`/`updateCellValues` call `clearSearchMarks()`, so the
    panel re-applies the marks of the shown sheet after every sheet switch and model update.
    Matching uses `CellModel.text` (the displayed text), never the formula source; hidden rows
    and columns are skipped, and the whole-book toggle (off by default, as is "match case") is
    the only way hidden sheets are included. The current hit's outline is drawn with the cell in
    `paintCell`, while the active cell's frame is painted after the cells of the pass, so the
    frame overlaps it only where its band moves inside the block at the sheet edge. The bar
    (`XlsSearchBar`) lays itself out with
    `XlsHeaderLayout(leftCount = 1, actionsRightAligned = false)` - the only left-aligned
    consumer: the query field (`columns = 20`) on the left, then one compact action group pinned
    to the left edge right behind it - the two flat toggles, the `‹`/`›` navigation buttons
    (flat `XlsToolbarButton(square = true)` with the platform's
    `AllIcons.Actions.PreviousOccurence`/`NextOccurence` icons, like the IDE find bar), the `m/N`
    counter (`m/N+` only when hits remain past the limit) and the close button - with the empty
    space staying on the right; when the editor gets narrow the group wraps below the field.
    The counter is a plain `JBLabel` sized to its text only: an empty status collapses it to
    zero width and the navigation buttons sit right next to each other (only the layout gap
    remains) - never fix its preferred width/height. `Up` / `Down` in the query field move to
    the previous/next match (like `Shift+Enter` / `Enter`). The editor/diff/merge headers keep
    the default right-aligned `XlsHeaderLayout`.
  - "Go to cell" exists in the workbook viewer only, like search: its `GotoCellController` is
    created by `XlsEditorPanel` alone and the grid binds no goto stroke (`GridKeyBindingsTest`
    pins that), so the diff and merge views leave the shortcut free. The field (`XlsGotoField`)
    is an overlay child of the `EditorChrome` grid card, registered outside `BorderLayout`
    (`addImpl`) and placed by `doLayout` centered horizontally over the viewport, `8 * scale`
    above the viewport's bottom edge; the grid is never squeezed, and the card overrides
    `isOptimizedDrawingEnabled() = false` so a lightweight overlay over the `scrollPane`
    repaints when the grid scrolls underneath. Opening prefills the canonical address
    (`GotoCellParser.format`, e.g. `[Sheet]B5`) with the whole text selected; opening
    again while the field is visible only returns focus and the selection and keeps the typed
    text. `Enter` parses the address: a valid target hides the field, switches the sheet
    through `onSelectSheet` (or calls `grid.selectCell` on the shown one) and returns focus to
    the grid; invalid input keeps the field open and focused and leaves the selection alone.
    A switch through `onSelectSheet` is the panel's goto wiring: it calls `sheets.selectSheet(...,
    notifySearch = false)` and then `search.onShownSheetChanged(keepSelection = true)`, so an
    open scoped search re-points its marks at the new sheet without jumping off the target (see
    the search pitfalls). `Esc` and a focus loss close the field, and `close()` hides it before
    `requestFocusInWindow`; the focus listener closes only when the focus leaves the field's
    subtree (`SwingUtilities.isDescendingFrom(oppositeComponent, gotoField)`), because opening
    the field moves focus from the grid to the field and that grid `focusLost` must not close
    it. `reset()` hides the field without touching focus and is called by `LoadController.load()`
    next to `search.reset()`, because the prefilled address belongs to the old document;
    `dispose()` clears the callbacks, removes the grid and field focus listeners and unbinds
    the strokes. The shortcut comes from the keymap action id `GotoLine`
    (`XlsKeyBindings.ACTION_GOTO_LINE`, a string: `IdeActions` has no such constant - read
    through the public `KeymapManager.getShortcuts`), falls back to `menuMask+G` (`Ctrl+G` on
    Windows and Linux, `⌘G` on macOS; the stock macOS keymap binds `⌘L`) and is filtered
    against every grid stroke, the find family and the panel's sheet navigation strokes
    (`occupiedGoto` effectively covers `occupiedFind + findNext + findPrevious` plus the sheet
    strokes, which reach it through the `reserved` collection inside `occupied`; here
    `XlsKeyBindings.sheetStrokes` is `Ctrl+PgDn`/`Ctrl+PgUp`, the same constants
    `installSheetShortcuts` binds); a collision with any of them drops the derived stroke - the
    filter lives in the `reserved` parameter of `XlsKeyBindings.forMenuMask` (default
    `sheetStrokes`), so find, find next/previous and goto cell all stay off the sheet strokes.
    Alt-based and two-stroke bindings are dropped. Unlike the search
    next/previous strokes it is installed on the panel
    (`WHEN_ANCESTOR_OF_FOCUSED_COMPONENT`) always - the whole editor, not only while a bar is
    visible - re-read on grid and field focus gains, and guarded by `!grid.isEditing`. It is
    navigation only: nothing is written to the workbook or the edit session, so it works in
    read-only views too.
  - the "go to cell" grammar (`GotoCellParser`, input trimmed first; single square brackets
    only, never doubled): an optional leading sheet block `[sheet]` followed by an optional
    bare coordinate token. The block is the only place brackets may appear and is ALWAYS a
    sheet selector - there is no coordinate fallback for an unresolved block. The block spans
    from the leading `[` to the LAST `]` of the input; its content is everything between
    (trimmed, except a quoted name kept verbatim). In the wrong layout `ъ` is typed as `]`,
    so the sheet `съесть` is entered as `[c]tcnm]` and still resolves; an empty or
    whitespace-only block (`[]`, `[ ]`) is an error. Content is interpreted as follows:
    content quoted with `"` on both sides (at least two
    characters) is always a sheet name, one pair of quotes is stripped and the inner text is
    taken verbatim (a numeric sheet name is addressed only this way, `["6"]`; an empty inner
    text is an error); content of ASCII digits only is a one-based sheet position in document
    order (hidden sheets included; `0` and positions outside 1..N are parse errors - a numeric
    block is always a sheet, never a row or a column); any other content is a sheet name
    matched case-insensitively (Cyrillic included). After the block
    only an optional bare token is allowed (spaces around the block, around its content and
    before the token are trimmed); a second block, a mixed form and a token with spaces inside
    are parse errors: `[House]C7` and `[House]7` work, while `[House][B]`, `[A][5]`, `[B][5]`,
    `[B][8]`, `[Данные][7]`, `[NoSuch]`, `[NoSuch]A1`, `B[8]`, `B8[5]` and `[[...]]` are
    errors; `[B]` is the sheet named `B` (an unresolved block when no such sheet exists - a
    parse error, not a column). A bare token is ASCII letters only (a column, the row is
    inherited), ASCII digits only (a row, the column is inherited), or letters immediately
    followed by digits (`B8`, `AB12`, letters case-insensitive); no brackets and no spaces
    inside, any other character is an error; non-ASCII letters take part only through the
    layout swap (`С5` -> `C5`, `й` -> `q`). Numbers saturate at `NUMBER_CAP` (10 000 000) so
    long inputs never overflow `Int` and still clamp; an explicit row of `0` is a parse error,
    not a clamp. Layout fallback (ЙЦУКЕН vs QWERTY): the literal reading is always tried
    first; sheet names (quoted content after unquoting) and column letters are checked once
    more after replacing characters by their counterpart on the other layout: the 26 letter
    pairs `q/й` .. `m/ь` are bidirectional, preserve the case of the input (unpaired
    characters and digits stay unchanged) and apply to sheet names and to column letters /
    bare tokens; the 14 sign-key pairs (7 keys whose case is fixed by shift - no shift is the
    lower-case Cyrillic letter, shift the upper-case one: `` ` `` -> `ё`, `~` -> `Ё`,
    `[` -> `х`, `{` -> `Х`, `]` -> `ъ`, `}` -> `Ъ`, `;` -> `ж`, `:` -> `Ж`, `'` -> `э`,
    `"` -> `Э`, `,` -> `б`, `<` -> `Б`, `.` -> `ю`, `>` -> `Ю`) are bidirectional and apply
    to sheet names only - including a quoted name after unquoting - never to column letters
    or bare tokens. Quote syntax wins over the swap: the outer quotes are stripped before the
    swap, so inside an unquoted name `"` is an ordinary character (swapped to `Э`, and `Э`
    back to `"`). A literal match (case-insensitive) always wins over a swapped one. A missing
    column or row inherits the active cell's coordinate; with at least one coordinate
    expression (explicit or inherited) the result is clamped to the target sheet, including
    an inherited coordinate on a smaller sheet. A sheet-only query (a resolved sheet block
    without a coordinate expression) is deliberately different: it keeps the active cell when
    it fits the target sheet and otherwise falls back to A1, never clamping to the last cell.
    An unknown or out-of-range sheet, an unresolved block, malformed syntax and empty input
    yield `null` (stay put). Merged regions are resolved by the grid (the parser returns raw
    coordinates; the anchor is the grid's job). `format` emits the canonical `[Name]B5`
    (one sheet block plus the merged coordinate, no spaces) and quotes the name when it is
    all ASCII digits, has leading/trailing whitespace or already starts and ends with a quote
    (`["6"]B5`).
  - the sheet strip (`XlsSheetTabs`) puts the `+` tab *after the last sheet* (it scrolls with
    the tabs) and draws it flat: `ActionButton.hoverBackground` on hover, the accent color for
    the glyph. The selected tab carries the same marker as a selected row/column header band:
    a solid `headerSelectionBackground` fill with an inverted `headerSelectionForeground` label
    and no accent strip along the top - the fill and the inversion are the only marker (the same
    header-selection tokens, independent of `originalColors`), while unselected tabs keep
    `tabBackground`/`tabForeground` and their right separator. The 3 px `.xlsx` tab-color strip
    is drawn along the bottom edge over the selected fill too, and diff dots stay on top of it.
    The labels use desktop text antialiasing (`GraphicsUtil.setupAntialiasing` in
    `paintComponent`, like the grid headers; shape antialiasing stays off, so the 1 px separators
    stay crisp). The old `XlsTheme.tabSelected` token is gone - do not reintroduce a
    tab-specific selected colour. Double-click starts an inline `JTextField` over the tab (Enter
    commits, Esc cancels, focus loss commits); the field stays open when the owner rejects the
    name, and while it is open it uses the selected-tab tokens (`headerSelectionBackground`
    background, `headerSelectionForeground` text and caret) with the 1 px `accent` border. A
    right-click selects the sheet and then opens the menu, as in Excel. The mouse wheel scrolls
    toward the later sheets when it is rotated toward the user (`unitsToScroll > 0`) and back
    when rotated away - the sign in `scrollWheel` was inverted on 2026-12 at the user's request;
    do not flip it back. The component is shared
    by the editor (`EditorChrome`), the diff and the merge, so all three views show the same
    tabs. The diff sets `editingEnabled = false`, which hides the `+` tab and disables renaming
    but keeps the callback-driven revert menu.
  - a workbook with unsaved edits marks its tab as modified (blue title) and the file in the
    Project view, without writing anything: `editor.XlsFileStatusProvider` (extension point
    `com.intellij.vcs.fileStatusProvider`) answers `FileStatus.MODIFIED` while an `XlsFileEditor`
    of that file is modified, and `XlsFileEditor` calls `FileStatusManager.fileStatusChanged` on
    every dirty-state change and after dispose. The tab color is taken from the file status, never
    from `FileEditor.isModified()` (that one only drives the legacy asterisk), so a provider is the
    only public way to mark a journal-based editor. The provider must return `null`, not
    `FileStatus.NOT_CHANGED`, for a clean workbook - `NOT_CHANGED` would hide the VCS status of
    every `.xls`/`.xlsx` file.

## Environment

- Windows, PowerShell; invoke `.\gradlew.bat`.
- JDK 25 (`jvmToolchain(25)`) compiling to Java 21 bytecode; Gradle wrapper 9.4.1;
  IntelliJ Platform Gradle Plugin 2.20.1; Kotlin 2.4.21 (language/API 2.1); Apache POI 5.5.1
  (`poi` for HSSF plus `poi-ooxml`/`xmlbeans` for XSSF).
- By default the build targets the **downloaded 2025.1** (build 251) distribution, so the
  artifact is binary compatible with every supported IDE. `-PtargetIde=local` switches to the
  locally installed IDE behind `-PidePath` (default
  `D:/Program Files/JetBrains/Toolbox2/IntelliJ IDEA Community Edition`) for the dev loop.
- IntelliJ IDEA Community is not published after 2025.2: for newer releases the build and the
  Verifier use the unified `IntelliJPlatformType.IntellijIdea` product
  (`communityAvailable(...)` in `build.gradle.kts` picks the right one).

## Commands

| Task | Command |
| --- | --- |
| Compile | `.\gradlew.bat compileKotlin` |
| All tests | `.\gradlew.bat test` |
| One test | `.\gradlew.bat test --tests "org.cprime.xlsviewer.diff.SheetDifferTest"` |
| Release build (2025.1, default) | `.\gradlew.bat clean build buildPlugin` |
| Dev build against the local IDE | `.\gradlew.bat -PtargetIde=local buildPlugin` |
| Plugin Verifier (2025.1, 2025.2, 2026.2, 2026.3) | `.\gradlew.bat verifyPlugin` |
| Metadata/structure checks | `.\gradlew.bat verifyPluginStructure verifyPluginProjectConfiguration` |
| Sandbox with a demo file | `.\gradlew.bat runIde -Psample=build/samples/formatting.xls` |
| Regenerate demo workbooks | `.\gradlew.bat generateSamples` |

Quote the `-PidePath` argument in PowerShell: the path contains spaces. The first build against
2025.1 downloads that distribution (~1.3 GB); the Verifier downloads 2025.2, 2026.2 and 2026.3
as well. Artifact: `build/distributions/xls-viewer-<version>.zip`.

## Source map

```
parse/   WorkbookParser      content sniffing: BIFF8 (HSSF) or OOXML (XSSF) -> immutable model,
                             workbook closed immediately; 5M cell budget per workbook
         StyleTableBuilder    XF/font deduplication, alignment, borders
         StyleColors          HSSF indexed palette vs. XSSF RGB/theme/tint colors, tab colors
         ColorPalette         BIFF indexed palette handling
         CellTextFormatter    DataFormatter, cached formula results, 1900/1904 dates
         WorkbookFormats      extensions claimed by the editor and the diff tool
         LfsPointer           Git LFS pointer detection for diff sides
         LineMetrics          row-height/column-width conversions between model px (100% zoom)
                              and POI units (twips 1/20 pt, 1/256 character), reading vs
                              editable clamps (1..409 pt, 8..1790 px), dialog units
model/   XlsDocument, SheetModel (row heights/widths, freezeRows/freezeCols +
         withFreezePanes, defaultRowHeightPx/defaultColWidthPx),
         CellModel, CellStyleModel, CellRange, HeaderSelection, SheetDiffMarks (internal
         changedCells/mergeConflicts/hasAnyCellMark feed the grid's mark-area cache), SheetTab
         (tab color included)
edit/    WorkbookEdit, CellValue, CellValueParser: typed journal commands (SetRowHeights/
         SetColumnWidths, SetFreezePanes included) and input parsing
         EditSession           current model, journal, undo/redo, dirty state;
                               applyRowHeights/applyColumnWidths as one LineSize undo step,
                               applyFreezePanes as one Freeze undo step
         WorkbookWriter        POI replay of the journal, row/column shifts (+ rowLayout/
                               columnLayout restore, HSSF only for row heights/hidden),
                               row heights/column widths, freeze panes (setFreezePanes),
                               sheet create/rename/delete, formula recalc
         SheetNames            Excel worksheet-name rules shared by the UI and the writer
         WorkbookFileWriter    guarded write of rendered bytes (probe, VFS rollback, 50 MiB
                               limit) + WorkbookWriteNotifier for the other open views
         FileContentWatcher    VFS content events of the workbook files that were written outside
                               the IDE (VCS revert, checkout, external tools)
         ClipboardBlock        copied cells (values, formula, XF index) + portable styles and
                               the hand-written clipboard codec (v1 payloads still decode)
         PortableStyles        CellStyleModel -> POI cell style/font, cached per appearance
         HtmlClipboard         HTML table export (inline CSS for Excel/Sheets, the tag dialect of
                               LibreOffice) and import (classes, x:num/sdval/sdnum, bgcolor, font
                               tags); CF_HTML payload with markers; the JDK writes it verbatim
         RtfClipboard          optional RTF table: borders and exact font sizes for LibreOffice
                               and Excel, off by default (Settings | Tools | XLS Viewer)
         TsvCodec              quoted TSV: plain-text clipboard flavor for Excel/LibreOffice
ui/      GridGeometry          prefix sums + binary search for hit testing
         XlsGridComponent      owner-drawn virtualized grid (merges, freeze, borders,
                               diff tint/mark-area contours and internal dashes, search tints,
                               filler hatching, selection, header multi-selection, line resize
                               drag + guide, cell editor)
         MarkAreaOutline       pure pixel geometry of the mark-area contours: 4-connected marked
                               rects -> 2 px perimeter runs centred on the cell border line plus
                               1 px corner fillers; thin 1 px inner contour for merge RESOLVED
         XlsClipboard          clipboard flavors: rich block, HTML table (CF_HTML), TSV text
         XlsHeaders            row/column headers, multi-selection drag/shift/toggle, selection
                               fill + inverted labels (`headerLabelColor`), corner whole-sheet
                               fill, border resize drag/hover cursor/guide, marker dots, tab colors
         XlsSheetTabs          sheet tabs with header-like selected tab fill, dots, inline
                               rename and the trailing "+" tab
         XlsNavPad             hand-drawn 2x2 navigation pad
         XlsToolbarButton      flat header button with hover/pressed feedback
         XlsToggleButton       flat toggle button with a selected state (search filters)
         XlsHeaderLayout       one-row header that wraps actions on narrow editors
         XlsKeyBindings        undo/redo/copy/paste/find, find next/previous and goto cell
                               strokes from the IDE keymap (plus Shift/Alt paste variants),
                               macOS-aware; goto uses the string id `GotoLine`, fallback
                               `menuMask+G`; the sheet navigation strokes (`sheetStrokes`,
                               `Ctrl+PgDn`/`Ctrl+PgUp`) are reserved by default (`reserved`
                               in `forMenuMask`) and dropped from every derived binding;
                               `XlsGridComponent.installKeyBindings` caches the undo/redo
                               strokes for `XlsUndoKeyDispatcher`
         XlsUndoKeyDispatcher  application-level `IdeEventQueue.EventDispatcher` (extension
                               point `com.intellij.ideEventQueueDispatcher`) that consumes the
                               focused grid's undo/redo strokes before the IDE keymap
                               dispatcher (`XlsGridComponent.consumeUndoRedoKey`, strokes
                               cached by `installKeyBindings`), so a pending global undo (a
                               file deleted by an IDE command) cannot turn Ctrl+Z into the
                               platform's undo-confirmation dialog; the grid is resolved by
                               `resolveUndoGrid` from the event component chain first and the
                               keyboard focus owner chain second (`dispatchWithFocusOwner` is
                               the internal seam that injects the focus owner for tests);
                               the inline cell editor, text fields and everything outside the
                               grid keep their own undo
         XlsTheme              IDE-theme colors, "Excel colors", diff colors, search colors,
                               header selection tokens (`headerSelectionBackground`/
                               `headerSelectionForeground`, `headerSelectionText`)
editor/  XlsFileEditorProvider, XlsFileEditor, XlsEditorState
         XlsEditorPanel         thin coordinator: callback wiring, refresh/status/action updates,
                                dispose order, view-preserving refreshAfterResize/
                                refreshAfterFreeze (updateSheetMetrics), delegating to the
                                zone controllers below (the *ForTests hooks stay on the
                                panel; external API is unchanged)
         XlsFileStatusProvider  modified file status for the tab and the project view (no writing)
         XlsSearchBar           query bar under the editor toolbar on XlsHeaderLayout: query
                                field, scope and match-case toggles, text-sized counter, platform
                                PreviousOccurence/NextOccurence navigation buttons,
                                Esc/Enter/Shift+Enter and Up/Down; wraps actions below the field
                                when narrow
         XlsGotoField           "go to cell" overlay field: JBTextField (`columns = 20`), Enter
                                submits, Esc cancels, setText/focusField select all, tooltip
                                and accessible name from `goto.tooltip`
         XlsSaveAllAction      Save All wrapper: saves workbooks, then delegates to the platform
         XlsClosePolicy        applies Settings | Tools | XLS Viewer on a tab or project close
         XlsClosePrompt        applies the same policy to closes that skip the pre-close check
         XlsEditorLifecycle    pre-close check and project-close veto
         WorkbookEditors       workbook editors of one file across every open project
editor/state/   EditorPanelState    shared document state: document/editSession/loadedStamp,
                                    readOnly and size-limit flags, saving/busy, external-write
                                    flags, disposed, locale, isModified, editableNow()
editor/ui/      EditorChrome        Swing chrome: grid, headers, tabs, sheet picker, toolbar,
                                    cards, search bar, goto field overlay, status, zoom;
                                    theme/settings apply, combo guard and SheetItem (contains no
                                    document logic)
editor/search/  SearchController    search state, bar callbacks, synchronous and background scan,
                                    highlights, navigation, find/Esc and find next/previous
                                    bindings; in-place editor guards and background cancel
                                    cleanup (`ActiveSearch`, generation checks)
editor/goto/    GotoCellParser      "go to cell" address parser and formatter: `[sheet]B5`
                                    grammar where the sheet block is the only bracket form
                                    and always selects the sheet (one-based number or
                                    case-insensitive name, unresolved = parse error; the
                                    block spans to the last `]` of the input, names typed
                                    in the wrong layout keep their `ъ`-as-`]` harmless),
                                    followed by an optional bare coordinate token; partial
                                    input inherits the active coordinate, clamp, sheet-only
                                    asymmetry, row 0 is an error, ЙЦУКЕН / QWERTY layout
                                    fallback for sheet names (26 letter + 14 sign-key pairs,
                                    sign case fixed by shift; literals first) and column
                                    letters (letters only)
                GotoCellController  overlay field callbacks, parse-and-navigate submit, `GotoLine`
                                    binding on the whole editor, focus-loss close, reset/dispose
editor/edit/    EditController      cell commit, clear contents/formatting, paste (clipboard/HTML),
                                    line resize/reset (resizeTargets/resizeLine/resetLine/
                                    promptLineSize), freezeAt, undo/redo, structural render,
                                    discardChanges
editor/sheets/  SheetController     sheet selection and tab/picker sync, add/rename/delete sheet,
                                    zoom, persist/capture/restore state, applyLoadedView;
                                    selectSheet(..., notifySearch) can skip the search hook
                                    (the goto path re-points the search itself, no jump)
editor/load/    LoadController      load in a background task, parse, stale-cache check and
                                    "Try to repair", LFS errors, onDocumentLoaded spare tail;
                                    resets search and the goto field on every load
editor/save/    SaveController      requestSave/saveBlocking, rewrite confirm, writability and
                                    external-change checks, writeBytes (origin = panel), write
                                    listener and file watcher, reload, applyPendingExternalWrite
editor/menu/    ContextMenus        context menus for cells, rows, columns and sheet tabs (no
                                    own state; the cell menu's Freeze/Unfreeze items call
                                    EditController.freezeAt - "Unfreeze" only at A1 of a frozen
                                    sheet, "Freeze" disabled on the current boundary; the
                                    row-height/column-width items call
                                    EditController.promptLineSize/resetLine)
                LineSizeDialog      "Row height…" / "Column width…" dialog: points for rows,
                                    characters for columns, inline validation, dot/comma/locale
                                    decimal separator
diff/    XlsDiffTool, XlsDiffToolRegistrar, XlsDiffViewer, XlsDiffPanel
         SheetDiffer           sheet pairing by name/position/similarity, row/column alignment,
                               patience diff
         DiffSides             synthetic SheetModel for each pane
         DiffRevert            revert journals for the diff context menus (values + number format,
                               multi-range cells/rows/columns plans, sheet rename/delete/restore)
         XlsDiffContents       reading diff sides, OLE2/ZIP/LFS validation
         DiffNavigation        change blocks (4-connected cells) + next/previous navigation
         XlsDiffNavigationActions  wrappers for the platform NextDiff/PreviousDiff actions
merge/   MergeEngine           three-way cell merge against a common base (two-way without one):
                               SAME / AUTO_OURS / AUTO_THEIRS / CONFLICT per cell, sheet and
                               line alignment reused from the differ; MergedSheet.baseIndex
                               anchors a sheet in the base workbook for the base pane
         MergeWriter           journal plan + POI render of the merged workbook: values and
                               number format from theirs, formatting from ours
         MergeSides            aligned preview models: build() for the result, buildSide() for a
                               source pane of MergeSide (BASE/OURS/THEIRS), one geometry for all
                               panes (geometryOf), unresolved conflict anchors
         MergeInput            panel input: [ours, base, theirs] bytes, titles, output file, stamp
         XlsMergePanel         four-pane merge view (Base | Ours | Theirs above the result):
                               synchronous selection and scroll, conflict marks, per-cell and
                               bulk resolution, conflict navigation, the single guarded Apply
         XlsMergeTool          VCS conflict resolver (`diff.merge.MergeTool`, `order="first"`)
         XlsMergeAction        `Tools | Merge Workbooks…`, the standalone entry point
         XlsMergeFilesDialog   ours/base/theirs file picker with inline validation
         XlsMergeResultDialog  dialog host for the panel (Close only; Apply is the panel's)
search/  WorkbookSearch         substring search over the displayed cell text: formatted numbers
                                and dates, booleans, cached formula results; hidden rows/columns
                                skipped, hidden sheets only in whole-book mode; MAX_MATCHES = 100 000,
                                BACKGROUND_CELL_THRESHOLD = 250 000
XlsViewerSettings, XlsViewerConfigurable (Settings | Tools | XLS Viewer), XlsViewerBundle (messages + _ru bundle)
```

The grid is owner-drawn on purpose: merged cells, frozen panes and per-side borders cannot be
expressed with `JTable` without hacks. BIFF8 is limited to 65536×256 and OOXML to
1048576×16384, so geometry is stored in arrays, each `RowModel` keeps only its own columns,
and painting only touches the visible area.

## How the diff integration works

`diff.DiffTool` has no `order` attribute, and the built-in binary viewer is registered by the
platform before plugins, so it would always win for `.xls`. `XlsDiffToolRegistrar` registers
`XlsDiffTool` at application startup with `DiffTool.EP_NAME.point.registerExtension(...,
LoadingOrder.FIRST, ...)` through the public extension API. `XlsDiffToolOrderTest` asserts our
tool precedes `BinaryDiffTool`; if it fails, the diff tool is effectively disabled — treat that
as a release blocker.

Diff flow: `XlsDiffContents` reads both sides (handling LFS pointers and OLE2 checks) →
`XlsParser` → `SheetDiffer` aligns sheets/rows/columns → `DiffSides` builds synthetic models →
`XlsDiffPanel` renders them.

The diff grids have header selection enabled, exactly like the viewer: clicking a row/column
header selects that row/column (drag, `Shift`+click, `Ctrl`/`⌘`+click and the corner work the
same way) and no longer navigates to the first change - `onRowHeaderClick`/
`onColumnHeaderClick` and `goToRow`/`goToColumn` were removed. `syncSelection` mirrors the whole
selection through `XlsGridComponent.copySelectionFrom` (cell selection, header selection, active
cell, anchors; the viewport is not scrolled and the drag state is dropped) while
`syncingSelection` is set, so the A→B→A callback loop stays broken. Change navigation stays on
the `▲▼◀▶` buttons, `Alt`+arrows and `F7`/`Shift+F7`.

Revert flow (context menu on a cell, row or column header): `XlsDiffPanel` picks the pane that
was clicked and checks that its side is a writable local file under 50 MiB, that the file has not
changed since the diff was read (`modificationStamp`) and that no `XlsFileEditor` has unsaved
edits → `DiffRevert.cellsPlan`/`rowsPlan`/`columnsPlan` maps the selected ranges (aligned
coordinates) to physical indexes and returns a `WorkbookEdit` journal →
`WorkbookWriter.render` on the file's current bytes → validation parse →
`WorkbookFileWriter.write` → both sides are re-read, the diff is recomputed and the caret moves to
the nearest remaining change. An added row/column is removed with `DeleteRows`/`DeleteColumns`, a
deleted one is restored with `InsertRows`/`InsertColumns` plus values (formatting is not
restored), and a changed row/column is all of its changed cells. The commands act on the whole
selection: a row/column menu keeps a header selection that contains the clicked line
(`selectRowForMenu`/`selectColumnForMenu`) and collapses to that single line otherwise, and the
cell menu passes `grid.selectionRanges()`. `rowsPlan`/`columnsPlan` walk the selected aligned
indexes in ascending order with an accumulated `delta` (a delete shifts subsequent indexes by -1,
an insert by +1, changed cells are written at `target + delta`), so one journal combines added,
deleted and changed lines: consecutive deleted lines share an insertion point and `delta` keeps
them in their original order. A single selected line keeps the old `ADDED_LINE`/`DELETED_LINE`/
`CHANGED_LINE` kinds and labels; a multi-line selection reports `CELLS` ("Revert change(s)")
because the menu has one label for the whole selection.

Sheet-level revert (context menu on a sheet tab): the strip is shared by both panes, so the menu
is built for every writable side (grouped in a submenu when both are writable). `DiffRevert`
offers "revert changes in this sheet" (changed values plus added/deleted rows and columns),
"revert sheet rename" as a separate item, "delete the added sheet" and "restore the deleted
sheet" (`InsertSheet` plus values, refused above `MAX_RESTORED_CELLS`). `XlsDiffPanel` runs the
whole-sheet revert in an in-memory loop — plan → `WorkbookWriter.render` → re-parse → re-compare,
up to `MAX_SHEET_REVERT_STEPS` — so coordinates never have to be shifted by hand; the file is
written once. Renamed sheets are paired by position plus content similarity in `WorkbookDiffer`,
which keeps the existing "added + deleted sheet" case apart from a real rename.

## How the merge integration works

`XlsMergeTool` is registered **declaratively** in `plugin.xml` as
`<diff.merge.MergeTool implementation="org.cprime.xlsviewer.merge.XlsMergeTool" order="first"/>`;
that is enough here, unlike the diff tool: the platform reads the XML extensions in EP order and
appends the built-in `TextMergeTool` and `BinaryMergeTool` *after* the plugins
(`DiffManagerImpl.getMergeTools`), so `order="first"` puts our tool in front of the patch merge
tool. A programmatic registrar would only add another moving part. `XlsMergeToolTest` asserts the
resulting order; a regression there disables the resolver for every `.xls`/`.xlsx` conflict, so
treat it as a release blocker.

`canShow` claims a conflict only when all of the following hold: `mergeToolEnabled` is on, the
request is a `BinaryMergeRequest`, the output side looks like a workbook (extension or content
type), there are exactly three sides, none of them is a Git LFS pointer, the output file is at
most `WorkbookFileWriter.MAX_EDITABLE_BYTES`, and at least one non-empty side parses as a
workbook. Anything else - a text conflict, an LFS stub, a huge file - falls through to the
built-in tools.

VCS flow: `MergeInput.fromRequest` turns the request into `[ours, base, theirs]` bytes (an empty
or non-workbook base turns the merge two-way), titles from the bundle and a `modificationStamp`
snapshot → `XlsMergePanel` loads in a background task, parses both sides and runs
`MergeEngine.merge(base, ours, theirs)` → `MergeSides` builds the models of one sheet at a time -
the result via `build`, one per source pane via `buildSide` → the user resolves conflicts in the
result grid (context menu per cell or block, `All ours` / `All theirs` over the whole workbook,
`‹`/`›` navigation with wrap-around) → Apply confirms the overwrite, renders the journal, validates
the bytes and writes them through `WorkbookFileWriter` →
`context.finishMerge(MergeResult.RESOLVED)`. `RESOLVED` writes nothing itself in
`BinaryMergeRequestImpl`; it only runs the VCS callback, which is why the panel's write is the only
one. `LEFT`/`RIGHT`/`CANCEL` have no resolve action for the opposite reason: their `applyResult`
rewrites the output file with a raw `setBinaryContent`.

Standalone flow (`Tools | Merge Workbooks…`): `XlsMergeAction` (DumbAware, disabled rather than
hidden while the setting is off) → `XlsMergeFilesDialog` collects ours, an optional base and
theirs, validates them in `doValidate` (each path must resolve to a readable workbook, ours must
fit the editable limit; the base may stay empty) and builds the same `MergeInput` through
`ofFiles` → `XlsMergeResultDialog` hosts `XlsMergePanel` and offers Close alone, because Apply is
the panel toolbar action. The result is written **in place into the "ours" file**, like git writes
the working copy; there is no "save as".

Merge contract: the result is based on ours. Only cell values cross over - a value taken from
theirs borrows its number format and date system through `DiffRevert.appendValue`, exactly as a
diff revert does - and every other part (fonts, fills, borders, widths, merged regions, formulas
as their cached value) stays that of the ours workbook. A worksheet that exists only in theirs is
recreated with values and number formats only, the same rule a deleted sheet follows on revert,
and is refused above `DiffRevert.MAX_RESTORED_CELLS`. Formatting is never merged. Alignment
reuses `WorkbookDiffer`; a structural difference that cannot be reconciled (a delete against an
edit, two different renames of one sheet) is resolved to ours and counted as a structural
conflict. `MergeEngine.MAX_MERGE_EDITS` caps the journal, and `MergeWriter` emits it in three
blocks - in-sheet edits and renames on the original ours indexes, dropped sheets by descending
index, inserted sheets by ascending position - so every coordinate is valid when POI replays it.
The preview is intentionally not pixel-exact: an inserted *sheet* is painted with theirs'
formatting so the addition is visible, while the writer recreates it values-only.

The preview is a four-pane view. One `GridLayout` row of read-only sources - Base | Ours | Theirs,
or Ours | Theirs when the merge is two-way and no base pane is created - sits above the result grid
in a draggable `JSplitPane` (0.45, zero minimum sizes so the divider still moves on a narrow
window). A source is `MergeSides.buildSide(sheet, side, ours, theirs, base)` for a `MergeSide`: the
aligned positions of the result, the same row/column geometry (`geometryOf`), its own style table
and merged regions, a hatched placeholder wherever that side has no line - and no merge or diff
marks, because every conflict judgement belongs to the result. The pane titles are
`MergeInput.oursTitle`/`baseTitle`/`theirsTitle` (the bundle's "Your changes" / "Common ancestor" /
"Their changes" in a VCS request) and `merge.result` for the result. Selection and scroll are
mirrored across all panes through `syncingSelection`/`syncingScroll`, so a click or one `‹`/`›`
step moves every pane, while the status bar keeps reporting the result cell. Only the result is
interactive: its context menu, `All ours`/`All theirs`, `‹`/`›` and Apply are unchanged, the
sources have no popup and no cell editing, and there is no click-to-resolve - a conflict is still
resolved by choosing a side, never by typing a value.

`mergeToolEnabled` (Settings | Tools | XLS Viewer, on by default) is the single emergency switch
for both entry points: with it off, `.xls`/`.xlsx` conflicts open in the binary viewer and the
`Merge Workbooks` action is disabled.

## Version and metadata

The `version` line in `build.gradle.kts` is the **only** place with the version. Everything
else derives from it:

- `patchPluginXml` injects `<version>`, `<description>`, `<change-notes>`, vendor and
  `since-build` into the packaged `plugin.xml`; `src/main/resources/META-INF/plugin.xml` has no
  `<version>` element on purpose;
- the artifact name comes from the Gradle project version;
- `install-plugin.ps1` picks the newest `build/distributions/xls-viewer-*.zip` when `-Zip` is
  not given;
- both READMEs use the `<version>` placeholder.

When releasing: bump the one line, update `changeNotes` in `build.gradle.kts` (Marketplace shows
it), and leave `plugin.xml` alone. `pluginConfiguration.id/name` are still required there.

## Tests and visual artifacts

- 928 tests, 131 of them for the merge. Plain logic tests use JUnit 5; platform tests extend
  `BasePlatformTestCase` (JUnit 4 + `testFramework(TestFrameworkType.Platform)`).
  `WorkbookParserTest` and `XlsxParserTest` build their fixtures on the fly with HSSF/XSSF; diff
  tests cover both containers and mixed `.xls` vs `.xlsx` comparisons. `DiffRevertTest` reverts a
  fixture one context-menu action at a time (render, re-parse, re-diff) and asserts the workbooks
  converge, including the multi-range `cellsPlan`/`rowsPlan`/`columnsPlan` delta walk;
  `SheetEditTest` covers sheet create/rename/delete in both containers and their undo/redo;
  `XlsSheetTabsTest` drives the tab strip with synthetic mouse events and checks the rename
  editor colors; `SheetTabsRenderTest` (6 offscreen cases) checks the selected tab's header
  selection fill and inverted label with no top accent strip, unchanged unselected tabs with
  their separator, the `.xlsx` tab-color strip over the selected fill, the "Excel colors" theme
  and the diff dot on the selected tab;
  `WorkbookFileWriterTest` checks the lock, the notification between two editors, the conflict
  state of a modified editor and the reload after a write made outside the IDE (a plain
  `setBinaryContent` without the notifier, which is what a VCS revert does); the same external
  write is covered for the diff in `XlsDiffRevertTest`, which also checks header selection
  mirroring across the two panes and reverting several selected rows in one write;
  `XlsSaveAllActionTest` proves that the platform's background save does not write a workbook
  and that Save All does; `XlsClosePolicyTest`
  covers SAVE/DISCARD on close, `XlsFileStatusTest` the modified tab status, and
  `XlsViewerConfigurableTest` the settings page. The clipboard has its own tests:
  `ClipboardBlockTest` (codec v1 and v2, portable styles, broken payloads), `HtmlClipboardTest`
  (export of both dialects, CF_HTML byte offsets, Excel/LO/Sheets markup, merged cells, CSS
  filtering, `sdnum` translation) and `RtfClipboardTest` (table, borders, escaping, number
  fallback); `PortableStyleTest` (a style description written into `.xls` and `.xlsx`, one record
  per appearance); `XlsClipboardTest` (the per-flavor HTML read, its richness choice and its
  fallback); `EditSessionTest` covers cross-workbook paste, values-only, formatting-only and HTML
  paste, multi-range clears as one undo step and `PasteTargets` unpack/clip, and
  `XlsEditorPanelTest` the whole paste -> save -> re-parse path, HTML paste from another
  application (including the real LibreOffice clipboard fixture in `src/test/resources/clipboard`),
  the system-clipboard fallback, multi-row/column menu enablement (insert disabled, delete kept,
  delete rows off for a column-only selection, spare-only selection not deletable) and
  multi-delete, multi-clear and multi-paste as one undo step. Header selection tests:
  `HeaderSelectionTest` (single/span/toggle, merging and splitting ranges, the only selected index
  kept, another axis starting over, constructor validation, count/contains/indices),
  `HeaderSelectionGridTest` (header press/drag/shift/toggle, other axis replacing the selection,
  corner select-all, keyboard and cell-selection reset, `updateCellValues` keeping or clearing on
  a size change, `selectRowForMenu`/`selectColumnForMenu`, disabled mode, selection queries for
  plain, single-range and multi-range selections, packed copy blocks and the copy-range limit,
  right-click inside/outside a selected row) and `HeaderMouseInputTest` (synthetic mouse events
  on row and column headers: press, drag, release, lost release on exit, Shift/Ctrl/Meta, Alt and
  non-left clicks ignored, corner, disabled mode, `copySelectionFrom`). Header selection look:
  `HeaderSelectionThemeTest` (5 cases: `headerSelectionBackground` is `blend(accent, BLACK, 0.18)`
  in the default and in the "Excel colors" theme, the standard accent keeps the white label,
  `headerSelectionText` flips black/white at the 0.55 luminance threshold, and the four
  `headerLabelColor(selected, spare)` combinations) and `HeaderSelectionRenderTest` (14 offscreen
  cases: solid fill + inverted label for a single-row range and multi-range, column range with
  the separator on top, selected header labels inverted while unselected ones keep
  `headerForeground`, a plain cell block highlighting its row/column span when
  `headerSelection == null`, the spare row/column inverted when selected and keeping the accent
  "+" otherwise, the freeze boundary staying over the fill, disabled header selection painting
  no highlight and leaving the corner plain even at a whole-sheet selection, the "Excel colors"
  theme, select-all filling every band and the corner, the same on a padded sheet with the spare
  line included, a single cell leaving the corner plain, and one corner instance repainting
  between a plain and a whole-sheet selection).
  Search tests: `WorkbookSearchTest` (displayed text of
  numbers, dates, booleans and formula results, the case flag for Latin and Cyrillic, hidden
  rows/columns and hidden sheets, the match limit and truncation, a result that fills the limit
  exactly, a non-positive limit, cancellation and `estimatedCells`), `XlsSearchBarTest`
  (callbacks, the programmatic query guard, the status states, Enter/Shift+Enter/Esc, Up/Down in
  the query field, the status text being visible and the counter shrinking to its text width, the
  platform occurrence icons, the buttons, `doClick` toggles, `canToggle` refusing a click in
  both directions (state kept, `onChanged` silent, programmatic setters unguarded) and the narrow
  layout with the actions wrapped below the field),
  `GridSearchMarkTest` (hit tints, the active outline, the search outline kept when the hit is
  the active cell, the plain-frame guarantee and cleanup on setSheet/updateSheet/updateCellValues),
  `XlsToggleButtonTest` (standard icon slots, `doClick` state swap, selected background, square
  size), the expanded `XlsKeyBindingsTest` and `GridKeyBindingsTest` (the find stroke from the
  active keymap, collisions, the find stroke appearing with `onFind` and disappearing with null,
  the in-place editor guard, find next/previous falling back to F3/Shift+F3, a rebound
  next/previous shortcut, Alt/two-stroke and colliding next/previous strokes, the sheet
  navigation strokes being dropped from every derived binding (find, find next/previous, goto)
  and the shared stroke constants matching the panel shortcuts, the grid leaving F3
  free), and `XlsEditorPanelTest` covers the search button and shortcut, the match-case toggle,
  whole-book navigation across hidden sheets, close, external-write reset, edit recompute without
  moving the selection, the recompute keeping the current match when an earlier one disappears, a
  new query cancelling the background search and its stale results, next/previous keys being bound
  only while the bar is open (and navigating through the actions), the next/previous keys not
  firing while the in-place cell editor is open, the search shortcut, toolbar and bar controls
  (buttons, programmatic toggles, a new query) being ignored while a cell is being edited, a
  real click on either toggle being refused by the bar while a cell is edited (both keep
  `isSelected`, the marks and the counter stay from the old mode, the edit stays open and
  uncommitted) and working again after `cancelEdit()`, a late background
  result not moving the selection while a cell is being edited, cancelling a background search
  clearing the "Searching…" status (empty counter, disabled navigation, no stored result, query
  text kept, the next query reporting normally), the sheet navigation shortcuts using the shared
  strokes and surviving search and goto, a goto to another sheet keeping its target under a
  scoped search and under a whole-book search, a plain tab switch still jumping to the first
  match of a scoped search, and dispose. Go to cell tests:
  `GotoCellParserTest` (bare row/column and merged tokens (`5`, `C`, `B8`, `AB12`) and
  case-insensitive column letters, sheet block combined with bare tokens (`C`, `7`, `B8`),
  inherited column/row, sheet names matched case-insensitively including Cyrillic, one-based
  sheet numbers with hidden sheets, a lone numeric block as a sheet and out-of-range, empty or
  quoted-empty blocks as parse errors, quoted names taken literally, unknown/out-of-range
  sheets, legacy bracketed coordinate forms rejected (`[A][5]`, `[B][5]`, `[B][8]`, `[B]`, `[C]`,
  `[Данные][7]`, `[NoSuch]`, `B[8]`), a sheet named like a column letter winning over the
  coordinate reading (`[B]5` selects a sheet named `B`, an unresolved `[B]` is null), mixed
  coordinate forms and spaces inside a bare token rejected, clamping of oversized rows,
  columns and huge numbers, an inherited coordinate clamped on a smaller sheet, row 0 as a
  parse error, the sheet-only same-cell-or-A1 asymmetry, malformed input, doubled square
  brackets rejected, whitespace around blocks, the layout fallback for sheet names and column
  letters with a literal match winning over the swapped one, the 26 letter pairs and the 14
  sign-key pairs in both directions and shifts (including signs mixed with letters, `[<.l;tn]`
  for the sheet `Бюджет`), quotes stripped before the sign swap and signs never acting as a
  column or bare token, a wrong-layout name containing `ъ` resolving as the whole block
  (sheet `съесть` via `[c]tcnm]`, with a token `[c]tcnm]B5` and a quoted `["c]tcnm"]`),
  the block ending at the last bracket (with sheets `c` and `съесть`, `[c]` selects `c` and
  `[c]tcnm]` selects `съесть`), and unresolvable content with stray brackets (`[zz]qq]`) or
  trailing brackets after an empty block (`[]x]`) returning null, and the canonical
  `[Name]B5` format round-trip with quoting),
  `XlsGotoFieldTest` (Enter/Esc callbacks, whole-text selection, the bundle tooltip and
  accessible name), the goto cases of
  `XlsKeyBindingsTest` (fallback `Ctrl+G`/`⌘G`, a rebound shortcut, Alt/two-stroke fallback,
  collisions with copy/find) and `GridKeyBindingsTest` (the grid leaves the goto strokes free),
  and `XlsEditorPanelTest` (the shortcut bound on the whole editor, the focus regression of
  grid -> field versus leaving the field, prefill with full selection, reopen keeping the
  typed text, submit (`D10`), a bare merged token (`C7`), a jump by sheet name (including a
  mixed-case Cyrillic name `[пРиМеЧаНиЯ]A1` and a name typed in the wrong layout,
  `[ghbvtxfybz]A1`) and by hidden sheet number (`[3]A1`), invalid input (`[NoSuch]A1`, junk)
  keeping the field and the selection, Esc, clamping (`ZZZ999999`), a merged target selecting
  its anchor (`[Форматирование]B11`), a goto to another sheet keeping its target under an open
  scoped search, the
  in-place editor guard (the shortcut and `open()` do not open the field while a cell is being
  edited and open it after the edit is cancelled), the field being reset by a document reload
  (a write made outside the IDE), dispose with the field open; the sheet-only asymmetry is
  covered by `GotoCellParserTest` because the fixture gives every sheet the same padded
  extent). Undo key dispatcher tests: `XlsUndoKeyDispatcherTest` (13 cases: an undo stroke
  invoking `onUndo` and consuming the event, both redo strokes, a stroke that is neither undo
  nor redo not consumed, an event whose component is not the grid and has no grid focus owner
  not consumed, `KEY_RELEASED` and `KEY_TYPED` not consumed, a grid without callbacks still
  consuming the undo stroke, an open cell editor keeping the key, the strokes following the
  last `installKeyBindings` call, a grid in a read-only state still consuming the stroke, an
  event from a descendant of the grid (`JTextField` child) resolving to the grid and being
  consumed, `resolveUndoGrid` falling back to a focus owner inside the grid (synthetic
  container -> grid -> child hierarchy: an ancestor as the event component plus a focus owner
  in the grid resolves the grid), and `resolveUndoGrid` returning null when neither chain
  reaches a grid (the walk only goes up, so an ancestor component or an unrelated focus owner
  is not consumed and `onUndo` is not called), and `dispatchWithFocusOwner` resolving the grid
  through a non-grid event component (the event component is a container, an ancestor of the
  grid; an injected grid focus owner consumes the undo stroke and calls `onUndo`, while a focus
  owner outside any grid is not consumed and `onUndo` is not called)) and
  `XlsEditorPanelTest.testGridUndoIsNotTakenByAnIdeGlobalUndo` (a real `GlobalUndoableAction`
  recorded through `CommandProcessor` makes `UndoManager.isUndoAvailable(null)` true, and a
  Ctrl+Z through the dispatcher undoes the workbook edit and clears the modified state),
  `XlsEditorPanelTest.testGridUndoKeyThroughRealIdeEventQueue` (guarded by an `Assume` on the
  AWT queue being an `IdeEventQueue`: the Ctrl+Z `KeyEvent` is dispatched through the real
  `IdeEventQueue.dispatchEvent`, pinning the extension point path that the direct
  `dispatch` calls miss - the cell reverts, the panel is clean and the global undo stays
  available) and
  `XlsEditorPanelTest.testGridUndoResolvesThroughFocusOwnerWithNonGridEventComponent` (the
  live-IDE case made deterministic: the event component is the panel, an ancestor of the grid,
  and the focus owner is injected directly through the internal `dispatchWithFocusOwner` seam -
  no real focus, polling, event queue or `Assume` - so the `KeyEvent` is consumed, the cell
  reverts, the panel is clean and the global undo stays available) and
  `XlsUndoKeyDispatcherRegistrationTest` (a platform test: the
  `com.intellij.ideEventQueueDispatcher` extension point exposes `XlsUndoKeyDispatcher`, pinning
  the `plugin.xml` registration that the direct-dispatch unit tests do not cover). Merge tests:
  `MergeEngineTest` (the cell rules, sheet and line alignment, inserted/dropped sheets,
  structural conflicts, the base index of every sheet kind), `MergeWriterTest` (journal plan and
  render in both containers, values and number formats from theirs, formatting kept from
  ours), `MergeSidesTest` (the result preview model, the source-pane models of `buildSide` and
  the conflict anchors), `XlsMergeApplyTest` (loading,
  per-cell and bulk resolution, conflict navigation, the source panes with their synchronous
  selection and scroll - including a two-way merge, the recursion guard and the bottom-right corner
  of a 313-row sheet in every pane - the narrow layout and every Apply guard), `XlsMergeToolTest`
  (the registration order, the `canShow` gate and one apply through a real `MergeContext`),
  `XlsMergeActionTest` (the Tools action gate, the files-dialog validation and the result dialog
  without a second write path), `MergeRenderTest` (offscreen conflict markers of a single grid,
  JUnit 5) and `MergePanelRenderTest` (offscreen render of the whole panel with the three sources
  above the result, plus the product shot at the Marketplace aspect ratio; a platform test,
  because the panel loads through a background task).
  Line-size tests: `LineMetricsTest` (twips/units/pixel round-trips, idempotent normalisation,
  clamping at both ends, the max constants matching the units/points, parser clamping, dialog
  unit round-trips),
  `LineResizeGridTest` (the 3 px hot zone, first/last real lines, the last frozen row/column
  boundary staying hittable and arming a drag through `beginLineResize` after scrolling (a
  `frozen-1` candidate in `lineResizeEdgeAt`), off while editing is disabled
  or no listener is set, spare and hidden lines rejected, drag commit at zoom 1 and 2, a click
  and a clamped no-op not invoking the listener, the clamp keeping the guide in bounds, guide
  cleanup on finish/cancel, sheet/zoom/edit-mode changes cancelling a drag, an open cell editor
  committed first and a rejected commit refusing the drag, `updateSheetMetrics` keeping the
  selection/active cell and falling back to `updateSheet` on a size change, the accent guide
  painted and cleared) and `HeaderResizeInputTest` (synthetic mouse events on the row and
  column headers: a border drag resizes and clears the guide, a middle press still selects,
  editing disabled and spare/hidden lines select as before, a lost release cancelled on exit,
  the resize kept while the pointer leaves with the button held, the hover cursor, a popup
  press on a border still opening the menu, an open cell editor committed first and a rejected
  commit refusing, the header guide segment); `LineSizeDialogTest` (initial value formatting
  and parsing, the round trip of awkward initial values (column widths 110/1901/12345/65280
  units and 12.345678 pt) within the 0.001 px no-op threshold of `EditSession` (6 digits,
  `MAX_FRACTION_DIGITS`), the drag minimum row height (1 pt, `MIN_ROW_HEIGHT_PX`) accepted by
  the dialog, point and character ranges, the validation message on the field, the multi-line
  dialog). `WorkbookParserTest`/`XlsxParserTest` check that an untouched line carries the
  sheet defaults (`defaultRowHeightPx`/`defaultColWidthPx`); `WorkbookWriterTest` covers
  setting and resetting row heights and column widths in both containers, several lines in one
  render, hidden rows/columns kept, a row without a record left alone on reset, a later reset
  overriding an earlier set, and resized/hidden rows and columns following an insert and a
  delete; `EditSessionTest` covers applying, resetting, undo/redo and the saved workbook of
  line size edits (several lines as one undo step, a no-op recording nothing, out-of-sheet
  indexes and duplicates, journal order); `XlsEditorPanelTest` covers the row/column menu
  items (and their absence from the cell menu), reset through the menu, a multi-row reset as
  one journal entry and one undo step, the resize hooks updating geometry and search, a
  pending cell edit committed first, resize and reset surviving save and reopen, undo after a
  structural insert in journal order, and a hidden line staying hidden after a reset.
  Freeze tests: `EditSessionTest` covers `applyFreezePanes` (one journal command and
  one undo step, replacing the previous freeze, a no-op with the current values,
  out-of-range values and missing sheets, undo/redo, `(0, 0)` unfreezing, surviving
  cell and row-height edits, and the refused undo when the journal entry is not
  last); `WorkbookWriterTest` covers freezing rows and columns in both containers,
  one axis only, replacing an existing freeze, unfreezing in both formats, replacing
  a split pane, and replaying the command in journal order with inserts and
  deletes; `XlsEditorPanelTest` covers the cell menu (freeze above and to the left,
  disabled on the current freeze boundary, "Unfreeze" at `A1` only when frozen,
  replacing, disabled when not editable), a freeze through the menu surviving save
  and reopen, a freeze keeping the selection and geometry, a pending cell edit
  committed before the freeze and a rejected commit refusing it, undo after a
  structural insert in journal order, and a structural insert after undoing a
  freeze keeping it removed. `FreezeBoundaryRenderTest` (JUnit 5, offscreen, 12
  cases) checks the boundary line itself: the 2 px bands in the theme colour on both
  axes, only the frozen axis drawing and no line without a freeze, the fixed 2 px
  width at 150% zoom, the scrolled viewport with a non-zero horizontal offset keeping
  the line pinned to the frozen band and aligned with the headers, the line above
  selection tint with the selection frame surviving in the frozen column pane and no old inner
  active-cell outline next to the line, the transient resize guide
  over the line, header continuity with an untouched `XlsCorner`, the boundary on both
  frozen axes in a diff side through `DiffSides.mapFreeze`, and the Excel colors theme
  pinning the boundary token to mid grey (0x808080). `SelectionFrameRenderTest` (JUnit 5,
  offscreen, 16 cases) checks the selection frame: the two pixel bands and their 2 px overshoot
  at 100%, 150% and 200% zoom, the old one pixel inside frame being gone, the frame closing
  inside the top/left sheet edge, the bands closing inside at the bottom/right corner and the
  whole-sheet selection at `preferredSize`, closure by geometry when edge rows and columns are
  hidden, a single cell getting the outer frame with no inner outline, a multi-cell block
  giving the active cell the same outer frame with no inner outline (the old bold 3 px
  active-cell stroke is gone), a merged cell selected by `selectCell` selecting the whole region
  with the outer frame around it and no inner outline, and a merged region at `(0, 0)` selected
  by `setSheet`, one closed frame per range for a multi-range row and column header selection,
  the frame painting over diff marks, the freeze boundary staying on top of the frame across the
  quadrant passes, the frame ending without its right side at the freeze line for a selection on
  the last frozen column, no fill handle pixels beyond the frame, and the `selection-frame` PNG
  artifact.
  Mark-area tests: `MarkAreaOutlineTest` (15 cases of the pure contour geometry: empty rects
  returning the shared empty outline, a single cell's four centred thick runs and four corner
  pixels, horizontally and vertically adjacent cells sharing one contour, adjacent cells with
  different tokens keeping one contour split by colour, diagonal cells staying two areas, merge
  conflict and resolved side by side on the shared line, a resolved cell's 1 px inner contour
  without corners, edge cells pushing their bands inside the sheet, a one-pixel sheet,
  hidden rows/columns neither producing zero-extent runs nor splitting the band, neighbours
  outside the sheet never reaching the predicate, and areas matching the 4-connected components
  of the marked cells) and `MarkAreaRenderTest` (36 offscreen cases: the 2 px band centred on the
  cell border, closed inside the sheet origin, per-segment colours and the corner colour, a 1 px
  2/2 dashed internal border in the left/top cell colour with per-segment colours on a vertical
  pair, an isolated cell having no internal dash, the selection frame and the freeze boundary
  painting over the contour, text in front of the internal dash, a merged region outlined along
  its whole perimeter without internal dashes, a mark on a non-anchor cell ignored, marks in
  hidden rows/columns and placeholder columns drawing nothing, hidden lines inside a merged
  region keeping it one area, single and adjacent merge conflicts and resolved cells, a
  conflict left or right of a resolved cell keeping the thick band on the shared line,
  merge-only caches, merge anchors on merged regions, the contour thickness at zoom 1.5 and 2, a
  scrolled viewport clipping the contour, the mark-area cache rebuilding once per model/geometry
  change and never on paint, an internal dash following a partially marked neighbour along the
  right and the bottom side of a merged region, a merged region past the sheet extent clamped to
  the extent, a mark in a placeholder row drawing nothing, a theme change keeping the area cache
  and repainting the contour in the new colours, clearing the marks through `updateCellValues`
  dropping the old contour without counting a build, the internal dashed border painted over the
  worksheet gridlines, and two pixel-identical paints writing the `mark-areas.png` artifact).
- After any rendering or diff-mark change, run `test` and inspect
  `build/reports/render/*.png` (`formatting`, `formatting-xlsx`, `formatting-scrolled`,
  `large`, `diff`, `diff-xlsx`,
  `diff-selection`, `diff-collapsed`, `diff-collapsed-gaps`, `diff-150`, `diff-empty-hidden`,
  `diff-empty-shown`, `diff-multi-selection`, `sheet-tabs`, `spare-tail`, `toolbar-states`,
  `merge`, `merge-resolved`, `merge-three-way`, `merge-marketplace`, `search-highlight`,
  `paste-cross-workbook`, `multi-row-selection`, `multi-column-selection`, `select-all`,
  `freeze-boundary`, `selection-frame`, `mark-areas`). These are
  generated offscreen and are the fastest way to check visuals without launching the IDE.
  `merge-three-way` is the whole merge panel - the three sources above the result, placeholders and
  conflict tints included - while `merge` and `merge-resolved` render the result grid alone.
  `merge-marketplace` is the same panel on a styled sales-report fixture at 1600×800, the shot
  the README and the Marketplace use. `diff-multi-selection` is the diff with several row headers
  selected in both panes; `multi-row-selection`, `multi-column-selection` and `select-all` are the
  viewer grid with a row header selection, a column header selection and the whole-sheet corner
  selection; `selection-frame` is the viewer grid with a selected block above a multi-range
  row header selection; `mark-areas` is the MarkAreaRenderTest grid with adjacent diff marks and
  a merge conflict/resolved overlap - contours, internal dashes and the artifact of the mark-area
  geometry; `sheet-tabs` is the tab strip itself - the selected tab filled with the
  header-selection background and an inverted label (every composite artifact that shows the
  tab strip - the editor and all diff shots, `merge-three-way`, `merge-marketplace` - shows the
  same tabs, because the editor, diff and merge share `XlsSheetTabs`).
- Public screenshots for the README are `docs/viewer.png`, `docs/diff.png` and `docs/merge.png`
  and are tracked. `docs/marketplace/` (raw shots and normalized 1600×800 Marketplace images) is
  gitignored and lives only locally.

## Release checklist

Only when explicitly asked to release:

1. Bump `version`, write `changeNotes` in `build.gradle.kts`.
2. Release build against 2025.1 (the default command); tests must be green.
3. `verifyPlugin` against 2025.1, 2025.2, 2026.2 and 2026.3 (configured in `pluginVerification`).
   Requirements: **Compatible, 0 internal API usages, 0 deprecated API usages**. Three
   experimental API usages are expected and reported: two from `VirtualFilePreCloseCheck`
   (the tab-close Save/Discard prompt) and one reference to `LightEditCompatible` from
   `XlsSaveAllAction`, which keeps Save All available in Light Edit.
4. `git tag -a v<version>` and `gh release create v<version> "build/distributions/xls-viewer-<version>.zip" --title ... --notes-file ...`.
5. Marketplace upload is a browser action on the plugin page (artifact is >5 MiB, so the upload
   needs the OS file dialog). Automated publishing uses
   `.\gradlew.bat publishPlugin -PintellijPlatformPublishingToken=...`; the token comes from a
   Gradle property or `PUBLISH_TOKEN` and must never be committed.

## Pitfalls

- The platform diff navigation API is internal: `PrevNextDifferenceIterable` and
  `DiffDataKeys.PREV_NEXT_DIFFERENCE_ITERABLE` are `@ApiStatus.Internal`, so a custom
  `FrameDiffTool` cannot feed the standard ↑/↓ toolbar arrows through it without failing
  `verifyPlugin`. `XlsDiffNavigationActions` replaces `NextDiff`/`PreviousDiff` with delegating
  wrappers via the public `ActionManager.replaceAction` (installed from `XlsDiffViewer.init`,
  before the toolbar collects its actions); outside an XLS diff the wrapper forwards
  `update`/`actionPerformed` to the original action. Never reference the internal data key.
  `F7` / `Shift+F7` walk 4-connected change blocks top-to-bottom and left-to-right; a run of
  added/deleted rows or columns is one block, and cell blocks are anchored at their top-left cell.
- Never hardcode `InputEvent.CTRL_DOWN_MASK` for undo/redo/copy/paste: on macOS the primary
  modifier is Command and those bindings are dead there. `ui.XlsKeyBindings` reads
  `$Undo`/`$Redo`/`$Copy`/`$Paste` from the active IDE keymap and falls back to
  `Toolkit.getMenuShortcutKeyMaskEx()`; it rebinds on focus so a keymap change applies without
  reopening the editor. Only single-stroke shortcuts are supported, Alt-based ones are skipped
  (the Windows keymap undoes with `Alt+Backspace`, while Backspace clears the selection), and
  `Ctrl+Y` is never added on macOS (`⌘Y` is QuickImplementations). Navigation keys
  (`Ctrl+Home/End`, `Ctrl+PgUp/PgDn`) stay on Control, as in Excel for Mac.
- Ctrl+Z / Ctrl+Shift+Z / Ctrl+Y (`⌘Z` on macOS) while the focused component is an
  `XlsGridComponent` are consumed by `ui.XlsUndoKeyDispatcher` - registered through the
  `com.intellij.ideEventQueueDispatcher` extension point in `plugin.xml` - before the IDE keymap
  dispatcher. Without it `$Undo`/`$Redo` win whenever `UndoManager` holds any global undo group:
  `FileUndoProvider` records a file deleted by an IDE command as a `GlobalUndoableAction` on the
  project's global stack, `UndoManager.isUndoAvailable(FileEditor)` for our document-less
  `XlsFileEditor` falls back onto it, and the user gets the platform's undo-confirmation dialog
  instead of undoing the workbook edit. The dispatcher handles only `KEY_PRESSED` events and
  resolves the grid with `resolveUndoGrid(e.component, focusOwner)` - the event component chain
  first (a key event from a descendant of the grid), then the keyboard focus owner chain
  (`KeyboardFocusManager.focusOwner`) - and matches the strokes cached by
  `XlsGridComponent.installKeyBindings` from the same `XlsKeyBindings` as the input map. The
  focus owner chain is the live-IDE fix, not a fallback nicety: the platform delivers a key event
  with the frame (`IdeFrameImpl`, an ancestor of the grid) as its component even while the grid
  holds the focus, because routing to the focused component happens only *after* the EP
  dispatchers ran. A guard on `e.component is XlsGridComponent` never fired in a real window, so
  Ctrl+Z fell through to `$Undo` and the undo-confirmation dialog again; resolving through
  `focusOwner` fixes it only when the focus really is inside a grid (an editor grid, not the
  project tree), while an event whose component chain already holds a grid still resolves there
  first (the in-place cell editor is a descendant of the grid, and `consumeUndoRedoKey` refuses
  while `isEditing`). Synthetic dispatcher tests that pass the grid as the event component
  cannot see this defect - they pass on the broken guard - which is why the two platform tests
  exist: `testGridUndoKeyThroughRealIdeEventQueue` drives the real `IdeEventQueue.dispatchEvent`
  path with the grid as the event component and closes the event-queue blind spot, while
  `testGridUndoResolvesThroughFocusOwnerWithNonGridEventComponent` pins the live focus-owner
  resolution branch - a non-grid event component (the panel, an ancestor of the grid) with the
  focus owner injected through the internal `dispatchWithFocusOwner` seam, deterministically
  and without a real AWT focus. The inline `JTextField` cell
  editor, the toolbar, the search and goto fields keep their own undo (a non-key event, a
  non-`KEY_PRESSED` event, an open cell editor or a grid not reached through either chain
  returns `false`, so the key falls through).
  `XlsGridComponent.consumeUndoRedoKey` calls `onUndo`/`onRedo` and returns `true` even when the
  callback is null: a diff or merge grid sets no callback at all, while a read-only editor has
  the callback (`XlsEditorPanel.init` sets `onUndo`/`onRedo` unconditionally) and refuses the
  edit inside `EditController.undo`/`redo` (`if (!editableNow()) return`). The stroke is
  consumed as a no-op in both cases, because an unconsumed undo stroke falls through to the
  platform. There is no double
  undo - the dispatcher preempts the keymap dispatcher, and when it does not consume (another
  stroke, an open cell editor, another component) the event follows the usual path. Never call
  `IdeEventQueue.addDispatcher`/`removeDispatcher`: both are deprecated since 2026.2 and
  `verifyPlugin` fails on `DEPRECATED_API_USAGES`. Do not use
  `nonLockedIdeEventQueueDispatcher`/`NonLockedEventDispatcher` either: absent in 2025.1 (the EP
  exists in every IDE of the matrix); moving there is a separate task for a later minimum-IDE
  bump.
- `buildSearchableOptions` is disabled on purpose; do not re-enable it. It is switched off twice:
  `intellijPlatform { buildSearchableOptions.set(false) }` and `matching { it.name ==
  "buildSearchableOptions" }.configureEach { enabled = false }`. The extension flag is the one that
  matters for the task graph: the Gradle plugin derives "searchable options are needed" from
  `plugin.xml` (any `applicationConfigurable`/`projectConfigurable` turns it on) and then runs
  `prepareJarSearchableOptions`, whose `@InputDirectory` is the output of the disabled task - the
  build failed with "inputDirectory ... doesn't exist" as soon as the settings page was added.
- `kotlin.stdlib.default.dependency=false` — the Kotlin stdlib ships with the platform; never
  bundle a second copy.
- `idea-version since-build="251"` is set explicitly. Removing it would default to the major of
  the build IDE (263 when building against 2026.3) and silently drop every older IDE.
- Java target 21 and Kotlin API 2.1 are the floor set by 2025.1 (JBR 21, stdlib 2.1.10). Kotlin
  warns that language version 2.1 is deprecated; that warning is expected here and can only be
  removed by raising the minimum IDE. Do not silence it by bumping the version.
- Compiling against 2025.1 is what guarantees binary compatibility; `-PtargetIde=local` builds
  are for the dev loop only and must never be published.
- The configuration cache is disabled for the platform plugin; do not enable it blindly.
- OOXML theme references are resolved by POI for fills and fonts
  (`XSSFCellStyle.getFillForegroundColorColor()`, `XSSFFont.getXSSFColor()`); border and tab
  colors need `ThemesTable.inheritFromThemeAsRequired` explicitly. Tint is applied by
  `StyleColors`, because `ExtendedColor.getRGBWithTint()` ignores indexed colors.
  `poi-ooxml` is a large dependency (~10–12 MB in the archive) and optional POI artifacts
  (xmlsec, bouncycastle, pdfbox) must stay out of the runtime classpath.
- `.xlsx` sheets can be up to 1048576×16384: never allocate per-row arrays of the full sheet
  width (`RowModel` trims to the last filled column) and keep the 5M-cell budget in
  `WorkbookParser` intact. Encrypted `.xlsx` is an OLE2 container with `EncryptedPackage`,
  not a ZIP; detect it before reporting "not an Excel file".
- Merge pitfalls:
  - the merge transfers **values and number formats only**: a cell taken from theirs keeps the
    formatting of the ours cell at that position, an inserted worksheet is recreated values-only,
    and a `MergeDecision.EDITED` value takes its format from `formatOverride` or from the ours
    cell - never from the theirs style table, whose ids mean nothing in the ours workbook;
  - never write the merge result outside `XlsMergePanel.apply`: it is the only place that runs the
    unresolved-conflict check, the open-editor check and the two `modificationStamp` checks before
    `WorkbookFileWriter.write`. In the VCS window `MergeResult.RESOLVED` must stay the
    `finishMerge` that *follows* that write - offering LEFT/RIGHT/CANCEL actions would make the
    platform rewrite the file with a raw `setBinaryContent`;
  - conflicts are keyed by aligned positions (`CellRange.keyOf`), so resolving one never
    recomputes indexes - but `MergeSides.build` has to run again after every resolution
    (`refreshSheet` → `resultPane.updateModel`, i.e. `grid.updateSheet`), otherwise the preview
    keeps the old value while the journal would write the new one. The source panes are *not*
    rebuilt: a resolution changes the result only, and their content comes from the sides;
  - a merge is refused with `merge.error.limit` / `merge.error.journal` instead of being planned
    when a theirs-only sheet exceeds `DiffRevert.MAX_RESTORED_CELLS`, when the merged geometry
    does not fit the ours container, or when the journal would pass
    `MergeEngine.MAX_MERGE_EDITS`;
  - the four merge panes share one geometry by design (`MergeSides.geometryOf`): the aligned
    row/column positions are the same everywhere, which is what lets `syncFrom`/`copyViewPosition`
    copy a cell and a scroll offset 1:1. The two guards `syncingSelection`/`syncingScroll` break
    the A→B→A loop: a nested `onSelectionChanged` caused by the mirrored `selectCell` sees the
    first flag, and the viewport events of the copied selection and of the mirrored scroll see the
    second. Without them the panes bounce the selection back and forth. `buildSide` emits no merge
    marks (and no diff marks) on purpose - a conflict tint on a source would suggest that a source
    can be resolved;
  - the copied scroll offset is pixels only in the *middle* of the sheet: `copyViewPosition` sends
    a follower to its own end when the origin sits at its end (`maxViewPosition` + `syncedAxis`)
    and to 0 at the start. The panes share one geometry but not one viewport size - the sources row
    is about 45 % of the split height and a third of its width - so a raw pixel copy left a source
    a few rows and most of its width short of its own bottom-right corner while the result bar sat
    at its end and the wheel could go no further; dragging the divider to an extreme only "fixed"
    it by making the extents comparable. `XlsMergeApplyTest.testScrollToTheEndReachesTheLastRowAndColumnInEveryPane`
    pins the 313-row case in every pane and from both scroll directions;
  - a sheet whose lines the engine did not anchor in the base keeps the base pane empty (every row
    a placeholder) even when `MergedSheet.baseIndex` is set: `MergeEngine.droppedSheet` (theirs
    deleted a sheet ours left alone) and the structural-conflict `oursOnlySheet` (ours had edited
    it) build their lines through `ownLines` as `KeptLine(ours = it)` with `base == null`, so
    `MergeSides.buildSide` for `MergeSide.BASE` resolves no base line and paints placeholders.
    Filling that pane means anchoring its lines in the engine's alignment, which is out of scope:
    never "repair" an empty base pane from `baseIndex != null` - the dropped-sheet case is pinned
    by `MergeSidesTest`;
  - the mirrored selection snaps to the merged anchor of the *target* pane
    (`XlsGridComponent.selectCell` -> `anchorOf`), while the merged regions differ per pane: a
    source maps its own regions (`MergeSides.buildSide`), the result maps only those whose every
    line exists on both sides. Where a region exists on one side only, the active cells of the
    panes can therefore end up on different corners of their own region after a click. The result
    pane stays the source of truth for the status bar and the resolution, so a slightly offset
    highlight in a source pane is an accepted invariant, not a defect;
  - a merge pane is one `MergePane` holder (grid, owner-drawn headers, scroller, optional title);
    `title != null` wraps the scroller into a panel with a bold `JBLabel`, a pane without a title
    is the bare scroller. Only the result pane gets `onPopup`; the status bar is always derived
    from the result pane's active cell (the sources feed it through the sync), and
    `XlsMergePanel.dispose` has to remove the per-pane viewport listeners it registered -
    `MergePane.dispose` only drops the header sync listener;
  - whole-row/column header selection is off in every merge pane (`grid.headerSelectionEnabled =
    false` in `MergePane`): the merge resolves per cell and mirrors one selection across four
    panes, which is a separate design. Do not turn it on there without designing that
    interaction (and the result-only popup) first.
- Search pitfalls:
  - never fix `preferredSize` on an empty `JBLabel`: a `JLabel` with an empty text has a
    `preferredSize` of (0,0), so freezing `Dimension(scale(...), preferredSize.height)` keeps the
    height at 0 and makes every later status ("1 of N", "Not found", "Searching…") invisible
    while still reserving the width (a real defect in the search counter, fixed 2026-12);
  - `search.WorkbookSearch` is pure and runs on any thread: it matches `CellModel.text`, skips
    sparse rows (`rows[r] == null`) and hidden rows/columns without touching the lazy merge
    indexes of `SheetModel`, so a background scan cannot initialize a cache under another
    thread. Never call anything that initializes `SheetModel` lazily from the scan;
  - areas up to `WorkbookSearch.BACKGROUND_CELL_THRESHOLD` (250 000 estimated cells) are
    scanned synchronously on the calling thread; larger areas run in a `Task.Backgroundable`
    with progress and cancel (`XlsEditorPanel.backgroundSearchThreshold` is an internal test
    hook that defaults to the constant). Every new query, document replacement, close and
    dispose bumps the volatile `searchGeneration` and cancels the old indicator; the background
    task checks the generation before it starts scanning, while scanning (`isCanceled`), in
    `onSuccess` and in `onThrowable`, so a stale result is never applied. The registered task is
    an immutable `ActiveSearch(generation, indicator)` (volatile `activeSearch`): `run` records
    it and re-checks the generation right after, so a cancel or a newer query that raced with
    the registration cancels the indicator and returns; `clearActive(generation)` drops the
    entry only when it is still that task's. Cancelling a running search (the task's Cancel
    button, dispose) reaches `clearSearch()` through `onCancel`, `onSuccess` with
    `result == null` and `onThrowable(ProcessCanceledException)` - when the generation still
    matches - so the counter is empty, navigation is off, the marks are dropped and the query
    text stays in the field. A non-cancellation failure in the background task resets the status
    the same way: `onThrowable` logs with `LOG.warn` and then calls `clearSearch()`
    unconditionally, so the bar is never left on "Searching…". No test pins that branch on
    purpose - `WorkbookSearch` is pure and does not throw, the branch is defense-in-depth and
    no seam was added for it. A new query supersedes the old task through the generation check
    itself and manages its own status. `backgroundSearchStartedForTests`
    (`((ProgressIndicator) -> Unit)?`, volatile in `SearchController`, delegated by
    `XlsEditorPanel.backgroundSearchStartedForTests`) runs on the background thread right after
    the indicator is registered and before the scan, so a test can cancel deterministically.
    In unit-test mode `Task.Backgroundable.queue()` runs the task synchronously on the calling
    thread (in the real IDE it is asynchronous), so the latch-based tests block inside the hook
    and rely on that real-background shape. `MAX_MATCHES = 100 000`
    is a hard cap: `SearchResult.truncated` is set only when one more match exists past the
    limit, so a result that fills the limit exactly is complete (`m/N`, not `m/N+`); a
    `limit <= 0` returns the shared empty result;
  - the find shortcut is `XlsKeyBindings.fromPlatform().find`: `IdeActions.ACTION_FIND` from the
    active keymap, fallback `Ctrl+F`/`⌘F`, filtered against undo/redo/copy/paste strokes, the
    sheet navigation strokes (`Ctrl+PgDn`/`Ctrl+PgUp`) and Alt/two-stroke bindings. It is bound
    on the panel (`WHEN_ANCESTOR_OF_FOCUSED_COMPONENT`) and
    re-installed when the grid gains focus (the active keymap can change while the editor is
    open), and lazily on the grid: the `onFind` setter binds/unbinds `xls-find` (ignored while
    the in-place cell editor is open), so the diff and merge grids, where `onFind` stays null,
    leave the stroke unbound instead of swallowing it. Never hardcode `CTRL_DOWN_MASK` for it;
  - find next/previous are `XlsKeyBindings.fromPlatform().findNext` / `.findPrevious`:
    `IdeActions.ACTION_FIND_NEXT` / `ACTION_FIND_PREVIOUS` from the active keymap, falling back
    to `F3` / `Shift+F3` regardless of the platform menu modifier (the fallback is the same on
    Windows, Linux and macOS), filtered against undo/redo/copy/paste/find strokes, the sheet
    navigation strokes (`Ctrl+PgDn`/`Ctrl+PgUp`) and Alt-based
    or two-stroke bindings, and `findPrevious` also drops the `findNext` stroke (a collision
    check, `occupiedFind` in `XlsKeyBindings`). `SearchController.installSearchKeys()` binds
    them on the panel's `WHEN_ANCESTOR_OF_FOCUSED_COMPONENT` input map (actions
    `xls-search-next` / `xls-search-previous`, which call `navigateSearch(1)` / `(-1)` with no
    guard of their own - the `!chrome.grid.isEditing` guard lives in `navigateSearch` alone)
    **only while `chrome.searchBar.isVisible`** - the
    strokes are installed in `open()` and dropped by `reset()` (called by `close()`), and
    re-installed when the grid or the query field gains focus, so a keymap change applies and a
    plain workbook view never steals `F3` from the platform. The focus listeners are removed in
    `dispose()`. In the query field `Up` / `Down` map to previous/next (see `XlsSearchBar`).
    The diff and merge views create no `SearchController` at all, so they have no search keys
    either;
  - every search entry point ignores the action while the in-place cell editor is open, and the
    edit is neither committed nor cancelled: `open()` (the find shortcut, the toolbar button
    and `xls-open-search`), `onSearchInputChanged()` (typing a query in the field) and
    `navigateSearch()` (find next/previous keys, the `‹`/`›` buttons). The two toggles are
    guarded one level earlier, in the bar: a user click checks `XlsSearchBar.canToggle`
    (`SearchController` sets it to `{ !chrome.grid.isEditing }`), and a refused click puts
    `isSelected` back inside the same EDT dispatch without calling `onChanged` (no flicker,
    the toggle never flips while the search keeps the old mode); the programmatic
    `matchCase`/`entireBook` setters are not guarded. The controller guard in
    `onSearchInputChanged()` stays the second level and also covers typing in the query field.
    `jumpToMatch()` carries the same guard as an invariant, so a late background result is
    recorded - marks, counter and current hit are updated - without moving the selection or
    switching the sheet while a cell is being edited;
  - editing a cell, paste, undo/redo, a structural render or a save re-runs the search with
    `jump = false`, so the selection does not move; the previous match key is taken from the old
    result before it is replaced, so a recompute whose earlier match disappeared keeps the
    selection on the same hit instead of jumping to whatever sits at the old index. A sheet
    switch goes through `SheetController.selectSheet(..., notifySearch = true): Boolean`, which
    calls the search hook (`search.onShownSheetChanged()`): a whole-book search re-applies its
    marks, a scoped one re-runs on the new sheet and jumps to its first hit. The return value is
    true only when the sheet was really shown (false on the early exits: a pending cell edit
    that could not be committed, no document, no such sheet). `searchJumping` keeps the sheet
    hook from re-running the search on the way into a search jump. The goto path is the other
    case: the panel's goto wiring calls `selectSheet(..., notifySearch = false)` and then
    `search.onShownSheetChanged(keepSelection = true)`, so a scoped search re-runs with
    `jump = false` - highlights and counter update while the goto target stays selected (no
    matches leaves the selection alone as well). `load()` (reload, external write) and
    `dispose()` call `resetSearch()`, which hides the bar and drops the marks;
  - search is not added to the diff or merge views and is not configurable: no regex, no replace,
    no search in formulas (only the displayed result), sheet names or comments, and neither the
    query nor the toggles are persisted between sessions. Do not extend `WorkbookSearch` or the
    bar into `XlsDiffPanel`/`XlsMergePanel` without a separate design.
- Editing pitfalls:
  - the editor model keeps one empty spare row and column beyond the parsed extent and the
    content (`EditSession(spareTail = true)` -> `XlsDocument.padded()`): writing into them is an
    ordinary `SetCell`, and `SheetModel.padded` derives the extent from `usedRows`/`usedCols` plus
    the parsed base (`extraRows`/`extraCols` record what the editor appended), so a value typed
    into the spare row grows the sheet and clearing or undoing it shrinks the sheet back. Never
    turn that into an `InsertRows`/`InsertColumns` journal entry: the whole point is to avoid the
    render. `EditSession.assign` re-applies the invariant after every document replacement
    (reparse, undo/redo, save), every copy of a sheet must carry `extraRows`/`extraCols`,
    `XlsEditorPanel.refreshSheet` has to rebuild the grid geometry when the size changed, and
    `EditSession.applyPaste`/`applyValues` call `SheetModel.extendedTo` so a block is clipped by
    the container limit, not by the visible extent. `XlsGridComponent.spareTail` only drives the
    "+" header marker and the disabled insert/delete entries on the spare row/column; the diff
    and read-only workbooks leave it off;
  - a freeze may target the spare row/column: `applyFreezePanes` accepts `0 until rowCount`/
    `colCount`, the virtual line included. Clearing trailing-empty cells of the last real
    rows/columns afterwards makes `EditSession.assign`/`padded()` shrink the extent, while
    `SheetModel.resized` copies `freezeRows`/`freezeCols` unclamped, so the freeze can equal
    the new `rowCount`/`colCount` and the whole sheet body paints as "frozen". Known
    transient state: "Unfreeze", the next edit or a re-parse after saving (the parser clamps
    the freeze to the file extent) clears it - do not change the code for it;
  - a multi-row/column header selection is edited only through the range-aware APIs:
    `EditController.clearSelectionContents`/`clearSelectionFormatting` pass the grid's
    `selectionRanges()` to `EditSession.applyClearValues`/`applyClearFormat` with a list of
    ranges; they record one journal edit per changed range in coordinate-sorted order
    (overlapping cells are changed once) as one undo entry. Deleting selected rows/columns
    builds one `DeleteRows`/`DeleteColumns` per selected range **bottom-up**
    (`deletableRowRanges`/`deletableColumnRanges` trim the virtual spare row/column and skip
    ranges that become empty) and calls `EditController.applyStructural(list)`; that plans
    `Plan.Structural(newEdits, edits)` and records one `AppliedEdit.Structural(edits)`, and
    `EditSession` removes/appends `edits.size` journal entries on undo/redo, so the whole
    multi-delete is one undo step. The
    writer replays the list in order, which is why the caller must pass deletes bottom-up.
    Insert rows/columns (row, column and cell menus) is disabled while
    `hasMultiHeaderSelection` is true, as it is for the spare row/column. "Delete rows" uses
    `selectedRowRanges()` and is disabled for a column-only header selection (and vice versa),
    so the cell menu never deletes every row when only a column is selected;
  - HSSF `shiftRows(copyRowHeight = false)` moves the cell records only and leaves every
    `RowRecord` height and `zeroHeight` flag at its old index (XSSF moves the whole `CTRow`).
    `WorkbookWriter.insertRows`/`deleteRows` therefore snapshot the layout with
    `rowLayout` before the shift and rewrite height and hidden flag of the moved, inserted and
    leftover rows afterwards (`restoreRowLayout`; a default-height row is restored through
    `setHeight(-1)` so it stays a standard-height row). Never drop that wrapper from a new row
    shift: `WorkbookWriterTest` pins resized and hidden rows across an insert and a delete;
  - `selectedRowRanges()`/`selectedColumnRanges()` are not the resize targets - for a plain
    cell selection they report the row/column span of that block. `EditController.resizeTargets`
    takes the targets from `headerSelection` of the same axis when it contains the line (all
    selected indexes, one journal command and one undo step for a multi-selection) and falls
    back to the single line otherwise, always dropping the spare row/column; a hidden line is
    not draggable (`isResizableLine`) but the menu resizes/resets it and keeps it hidden;
  - `XlsGridComponent.updateSheet` clears the header selection and resets the selection to the
    active cell/merge anchor, so a resize must not use it: `XlsEditorPanel.refreshAfterResize`
    calls `updateSheetMetrics`, which replaces the sheet, rebuilds the geometry and keeps the
    selection, the header selection, the active cell and the scroll (`updateSheetMetrics`
    falls back to `updateSheet` only when the sheet dimensions changed), then re-runs
    `search.onDocumentChanged()`. Undo/redo of an `AppliedEdit.LineSize` entry goes through the
    same refresh;
  - the line resize guide (`XlsGridComponent.resizeGuide`, a `LineResizeGuide`) is a 1 px
    `theme.accent` line at the snapped position, painted by the grid and by the corresponding
    header (`XlsHeaders`); the hot zone is 3 px around the trailing edge (`RESIZE_HOT_PX`), a
    release within `RESIZE_MIN_DRAG_PX` (2 px) is a click, and an active drag is cancelled by
    `editingEnabled = false`, `setSheet`, `updateSheet`, `setZoom` and a lost release outside
    the header;
  - the model stores pixels at 100% zoom and all row-height/column-width arithmetic goes
    through `parse.LineMetrics` (rows: twips 1/20 pt, clamp 1..409 pt; columns: 1/256 character
    units with `px = chars * 7 + 5`, writable clamp 110..65280 units (~8..1790 px), the dialog
    range is about 0.43..255 characters). Never hardcode `7`, `5` or `96/72` in a new call
    site; the editing path normalises through `editableRowHeightPx`/`editableColumnWidthPx` so
    the model equals what a re-parse after saving returns;
  - copying a multi-row/column selection (`XlsGridComponent.selectionBlock`) packs the selected
    rows (columns) into one consecutive block in ascending order, the other dimension limited to
    the used range; a single-index header selection keeps the old trimmed copy range. Pasting
    onto a header selection unpacks the block through `PasteTargets`: the block row (column) at
    offset `i` goes to the `i`-th selected row (column) and the other dimension starts at 0;
    offsets past the selection are ignored (a taller/wider block is clipped, a shorter block
    leaves the remaining selected rows/columns untouched), and unselected cells are never
    touched. `EditSession.applyPaste`/`applyHtml`/`applyValues` with `PasteTargets` is the only
    path; the anchor overloads wrap `PasteTargets.at(...)`, and the whole paste is one `Block`
    undo step;
  - cell edits update `SheetModel` immediately; structural edits must be rendered by
    `WorkbookWriter` and re-parsed through `WorkbookParser`, otherwise merged ranges, formulas
    and column widths drift from the saved file;
  - `WorkbookWriter` removes merged regions before calling POI shifts and restores shifted
    regions afterwards; HSSF `shiftColumns` does not do that itself;
  - column widths and hidden flags are not shifted by POI `shiftColumns`; `WorkbookWriter`
    restores them explicitly; freeze-pane split counts are adjusted after row/column shifts;
  - HSSF column shifts are wrapped by `shiftColumnsLeft`/`shiftColumnsRight`: POI assumes every
    row's `cells` array reaches the global last column (ragged rows throw `ArrayIndexOutOfBounds`)
    and writes formatted blank cells back at their old columns. The wrapper extends short rows,
    removes/restores formatted blanks, and rebuilds affected rows so the low-level value records
    match the new columns. Row rebuild preserves height, hidden flag, row style, cell styles,
    values, formulas (cached results are recalculated later), comments and hyperlinks; HSSF does
    not expose a setter for row outline level, so grouped-row outlines can be lost. Do not call
    `HSSFSheet.shiftColumns` directly from new code;
  - deleting a range of rows/columns longer than the tail below it leaves a gap: POI's
    `shiftRows`/`shiftColumns` moves everything after the removed range, but when fewer rows (or
    columns) remain below than the range length, the vacated tail is not overwritten and old
    cells would survive as a "tail". `WorkbookWriter.deleteRows`/`deleteColumns` therefore also
    remove the leftover rows/cells at `lastRow - count + 1 .. end` (rows) and
    `lastCellCol - count + 1 .. deletedEnd` (columns) after the shift. Do not "simplify" that
    cleanup away: `WorkbookWriterTest` covers a multi-row and a multi-column delete at the
    bottom edge of the data in both containers;
  - formulas are recalculated best-effort on save (50k cell cap); unsupported functions keep
    cached values and are recalculated by Excel;
  - dates entered into General cells get a number format; `CellModel.formatOverride` keeps the
    in-session display correct and `WorkbookWriter` clones the POI cell style on save;
  - an insert past the last cell shifts nothing, so `WorkbookWriter` writes one unstyled blank
    cell at the end of the inserted range (`ensureInsertedColumnsVisible`/`ensureInsertedRowsVisible`).
    The parser either drops it or keeps it as a formatting-only empty cell, but counts it through
    `lastCellNum`/`lastRowNum`, so `colCount`/`rowCount` grow and the scroll range reaches the
    inserted empty column or row. The marker always goes into the last row/column that already
    holds a cell, never into the empty record tail: a marker cell in row 65535 turns the whole
    tail into the sheet extent, and "insert column right" on any column past the last filled one
    (including the empty columns the viewer shows beyond the data) made the sheet claim 65 536
    rows. Both helpers therefore compare against `lastRowWithCells`, not `Sheet.lastRowNum`;
  - row shifts move rows up to `WorkbookWriter.lastRowToShift`, not up to `Sheet.lastRowNum`.
    Exporters routinely keep **empty row records** (a record without a single cell) down to the
    last row of the sheet - a 300-row `.xls` then reports row 65536 as its last row - and sheet 1
    usually has none while every other sheet has. Shifting that tail is wrong twice: `insertRows`
    refused with "the sheet cannot hold another row" (the bottom is already the last possible
    row), and `shiftRows` over it materialises every record in the range, turning a one-row
    delete into a 65k-row rewrite (307 KB -> 1.6 MB observed). Empty records hold nothing, so
    they are left in place and the shift stops at the last row with a cell record or a merge.
    The refusal survives for a genuinely full sheet and is now a bundle message
    (`edit.error.noRoomForRows`) instead of a hardcoded English string;
  - `WorkbookParser.parseSheet` applies the same rule to the sheet extent: a row record without a
    single cell does not stretch `rowCount`/`usedRows`, so such a sheet no longer claims 65 536
    rows in the viewer, `Ctrl+End` lands on the last real row and the diff does not align tens of
    thousands of empty rows. A formatted blank cell *is* part of the layout and still counts.
    `WorkbookWriter.ensureInsertedRowsVisible` therefore compares against the last row with cells,
    not `Sheet.lastRowNum`, otherwise "insert row below" on such a sheet would grow nothing;
  - files larger than 50 MiB, workbooks truncated by the 5M-cell budget and read-only VFS
    entries are view-only; do not remove the guard without measuring POI save memory on large
    `.xlsx` files;
  - `VirtualFilePreCloseCheck` is an experimental public API and is used for the tab-close
    prompt; the project-close path uses `VetoableProjectManagerListener`;
  - the viewer's cell editor is an overlay `JTextField` inside `XlsGridComponent`; commit it
    before sheet switches, zoom changes, saves, structural edits and undo/redo.
  - worksheet operations (`InsertSheet`/`RenameSheet`/`DeleteSheet`) are structural edits: they
    are rendered by POI and re-parsed, never applied to `SheetModel` by hand. Sheet indexes shift
    when a sheet is inserted or deleted, so the journal is replayed in order (old edits keep the
    indexes they had at the time) and the UI must re-read the document before the next edit.
    `XlsEditorPanel` rebuilds the tab strip and the sheet picker after such an edit and selects
    the new or nearest remaining sheet;
  - `Workbook.createSheet` always appends, so an insertion in the middle is followed by
    `setSheetOrder(name, position)`. `WorkbookWriter` refuses to delete the last sheet and the
    last visible sheet (`edit.error.lastSheet` / `edit.error.lastVisibleSheet`) - Excel refuses
    to open such a workbook;
  - a worksheet name must pass `edit.SheetNames.problem` (length, `[]:*?/\`, control characters,
    leading/trailing apostrophe, reserved `History`, case-insensitive uniqueness). The editor
    validates it before opening the progress dialog, and `WorkbookWriter` validates again against
    the workbook it is writing;
  - renaming keeps formulas working in both containers: BIFF8 references sheets through the
    extern-sheet table, and `XSSFWorkbook.setSheetName` rewrites the references through
    `XSSFFormulaUtils`. Do not add a manual formula rewrite;
  - the sheet tab strip keeps an inline `JTextField` child; `XlsEditorPanel` must cancel an open
    rename before replacing `tabs.sheets`, which the component does in its own setter;
  - `WorkbookDiffer` pairs leftover sheets by tab position only when the aligned comparison says
    the sheets are still the same worksheet (at least half of the area they cover is unchanged),
    otherwise a deleted and an unrelated added sheet at the same position would look like one
    renamed sheet. `SheetDiff.renamed` compares the two names and counts as a change
    (`mark = CHANGED`) even without cell edits;
  - the editor and the diff viewer can be open on the same file at the same time. Both write
    through `WorkbookFileWriter` and pass themselves as `origin`; listeners of
    `WorkbookWriteNotifier` must ignore their own events. The diff refuses a revert when
    `WorkbookEditors.withUnsavedChanges(file)` is not empty (after committing a pending cell
    edit) and reloads the open editors after it wrote. `XlsEditorPanel` reloads on a foreign
    write when it is not modified and otherwise keeps the journal and shows
    `status.modified.external`, so the next save asks before overwriting;
  - a failed write is rolled back: `VirtualFile.setBinaryContent` stores the content before it
    writes the disk, so without restoring the previous bytes an I/O error leaves the VFS serving
    the new content cut to the old length (the damaged-document state "Try to repair" exists
    for). `WorkbookFileWriter` reads the previous content first, restores it on failure and also
    verifies the length after the write. Keep both steps - with them the stale-cache repair is a
    fallback for old cases, not part of the normal flow;
  - never look up workbook editors with `FileEditorManager.getInstance(project)` only: a diff
    request may have no project and the same file can be open in another window, which silently
    made the diff miss a modified editor and never reload it. Use `WorkbookEditors`;
  - a workbook opened in Excel/LibreOffice is locked by Windows: `setBinaryContent` stores the
    new content in the VFS *before* it writes the file, and on failure `PersistentFSImpl`
    resets the recorded length/timestamp from the disk. The VFS record then serves the new
    bytes cut to the old length (POI reports a truncated OLE2 block), and the record is
    persisted. A plain refresh only re-reads attributes, which match the disk (the failed write
    reset the timestamp), so neither `VfsUtil.markDirtyAndRefresh` nor "Reload All from Disk"
    drops that copy. Therefore:
    - `SaveController.writeBytes` probes the file with a write-only `FileChannel` (no
      `TRUNCATE_EXISTING`) and shows `edit.save.locked.*` instead of writing;
    - `XlsEditorPanel.load` distinguishes a stale cached copy from a damaged file by parsing
      the disk copy and shows `error.staleCache.*` with the "Try to repair" button, which
      writes the disk bytes back through `setBinaryContent` (the same trick as copying the file
      over itself) and reloads. Never open the disk copy silently and never refresh instead.
    - when the repair cannot help, the UI points at `File | Invalidate Caches…` with "Clear
      file system cache": clearing the VFS content records is the only public way to drop the
      stale copy (internally `PersistentFSImpl.cleanPersistedContent` sets
      `MUST_RELOAD_CONTENT`, which `contentsToByteArray` does honour).
  - copy/paste pitfalls:
    - formatting is transferred by reusing the source XF record (`WorkbookEdit.SetCellFormat`)
      inside one workbook, and as a portable description (`WorkbookEdit.SetCellStyle`) from any
      other source. `ClipboardBlock.workbookId` only selects the cheap path; the formatting
      itself comes from `ClipboardBlock.styles`, so a block from the diff viewer, from a
      read-only viewer or from Excel keeps its appearance. Diff tints and hatching are not part
      of `CellStyleModel`, so a copy from the diff carries the real formatting of that side;
    - a portable id is never an XF index: check `styleId >= StyleTable.PORTABLE_BASE` before
      passing an id to `SetCellFormat`. `EditSession.assign` re-applies the merged style table
      after every document replacement (re-parse, undo, save) and `commitSave` drops it, because
      the saved workbook has real records again;
    - the clipboard payload is hand-written (v2) precisely to avoid `ObjectInputStream` on
      untrusted data; v1 payloads still decode and are treated as a block without styles;
    - the HTML flavor is what makes Excel, LibreOffice and Google Sheets exchange formatting.
      Export writes both dialects into one table: inline CSS (`background-color`, `font-*`,
      `border-*`, `mso-number-format`) for Excel and Sheets, and LibreOffice's tag dialect
      (`<b>/<i>/<u>/<s>`, `<font face size color>`, `bgcolor`, `align`, `valign`, `sdval`,
      `sdnum`) because LibreOffice Calc's HTML import **ignores CSS entirely** - it kept every
      cell plain text until the tags were added. On import, read the tags too, treat a
      `td` element rule that shares its selector list with `body/div/p` as a document default
      (LibreOffice writes one), and prefer `x:num` -> `sdval` -> text: LibreOffice's
      `data-sheets-value` is truncated to an integer (`1,5` becomes `1`). `sdval` carries the
      document locale's decimal separator (`1,5`) and `sdnum` its own format syntax
      (`# ##0,00 "rub"`), so translate it before handing it to POI.
    - reading HTML goes through **two** clipboard sources (`XlsClipboard.readHtml`):
      `CopyPasteManager` first and the AWT clipboard (`Toolkit.getDefaultToolkit()`) as a second
      chance. The platform clipboard does not always hand out a readable `text/html` flavor -
      pasting from LibreOffice, Excel or Sheets lost all formatting while the very same payload
      read fine through `Toolkit` - so every `text/html` flavor is tried in order
      (`document=all` first) and the payload with the most formatting markers wins
      (`XlsClipboard.richness`): one flavor may return a bare `<table>` while another has the
      styles. The system clipboard is used when the platform one has no readable table *and*
      describes the same text (otherwise a test's own `StringSelection` would be overridden by
      whatever the OS clipboard holds). `XlsClipboardTest` and
      `testPanelFallsBackToTheSystemClipboardForHtml` keep that path honest. All of that is logged
      at **debug** only (`Help | Diagnostic Tools | Debug Log Settings`,
      `#org.cprime.xlsviewer`): the chosen source, payload length, formatting markers, the
      clipboard flavors when nothing was found, and the payload head of a table that arrived
      without any cell formatting. Keep it at debug - a successful paste must not write to
      `idea.log`.
    - **`<style>` only works when it sits in `<head>` for the JDK parser.** Google Sheets puts its
      style sheet into the body (inside `google-sheets-html-origin`), so the rules are collected
      from the markup with a regex *before* parsing (`HtmlClipboard.STYLE_BLOCK` ->
      `HtmlReader.addRules`). Without that, a Sheets paste keeps its inline fills but loses the
      `td {border: ...}` rule.
    - the Windows `HTML Format` payload is built in `HtmlClipboard.document` (header, byte
      offsets, `<!--StartFragment-->`/`<!--EndFragment-->`) and published as
      `text/html;document=all`; the JDK writes that flavor verbatim to the native clipboard.
      Do not rely on the JDK to wrap a bare fragment: it adds no fragment markers and
      `SourceURL:about:blank`, which is a needless risk with LibreOffice.
    - the optional RTF flavor (Settings | Tools | XLS Viewer, off by default) exists because
      LibreOffice Calc and Excel prefer RTF over HTML: their paste priority is
      `... Biff8 -> RTF -> HTML -> text`. RTF carries cell borders and exact font sizes, which
      HTML cannot for LibreOffice, but it has no number formats - the target guesses from the
      text. Calibrated against LibreOffice: border widths 15/45/60 twips become THIN/MEDIUM/
      THICK, `\brdrnil` becomes a *hairline* (so omit border tokens instead), a cell paragraph
      needs its own `\pard\intbl` or the alignment of one cell applies to the whole row, and a
      control word must be followed by a space before text (`\i 1.50`, otherwise `\i1` is read
      as italic-with-parameter).
    - BIFF8 uses XF 15 as the default cell record while `getCellStyleAt(0)` is "Normal", so
      never compare `styleId` with 0; use `CellStyleModel.sameAppearance`;
    - formulas are not transferred, their cached value is pasted; a `DateValue` with a
      per-cell format must be written *after* the style edit so the cloned style starts from
      the copied XF;
    - "paste formatting only" must keep values and formulas: a formula cell only gets the style
      edit, its display text is recomputed from `numericValue` with the new number format;
    - the selection of a whole row/column is trimmed to the used range before copying, and a
      block is limited to `ClipboardBlock.MAX_CELLS`, otherwise a full `.xlsx` column would
      allocate a million cells;
    - paste must stay behind `editableNow()`/`editingEnabled`, and the clipboard key bindings
      must not fire while the cell editor has focus;
    - "paste values only" and "paste formatting only" derive their shortcuts from the paste
      stroke found in the keymap (Shift / Alt added), so they follow a rebound paste and stay
      platform-correct. They are grid input-map bindings, like `Ctrl+V` itself: IDE actions such
      as "Paste from History" require a `PasteProvider` and are disabled in the grid, so the
      strokes reach the component. Do not hardcode `CTRL_DOWN_MASK` and do not register a global
      action with the same stroke - it would take the keymap binding away from editors.
- Mark-area pitfalls:
  - the contour geometry lives in `XlsGridComponent.markAreas` and is filled only by
    `rebuildMarkAreas` (called from `rebuildGeometry` and from the size-unchanged branch of
    `updateCellValues`); `paintMarkContours` and `paintInternalMarkEdges` read the cache and must
    never rebuild it. The cache keeps mark ordinals, not colours, so a theme change stays valid;
    a sheet without cell marks (`SheetDiffMarks.hasAnyCellMark` false) resets the cache without
    counting a build. The internal dashed border is an O(1) anchor lookup
    (`diffAnchors`/`mergeAnchors` via `markAnchorKey`) per neighbour inside `paintCell`, so it
    needs no extra geometry: a plain cell checks one neighbour per edge, a merged region checks
    its right and bottom sides line by line and draws one `drawLine` per contiguous run of
    member lines (`paintInternalRightEdge`/`paintInternalBottomEdge`), so the dash breaks on a
    non-member line where the contour shows instead. `markableRange` clamps a merged region to
    the sheet extent so the contour build never indexes the geometry out of bounds;
  - diff and merge marks build separate outlines: the diff group is always 0, which would
    collide with `MergeMark.CONFLICT` ordinal 0 in one build; the merge outline keeps the thick
    `CONFLICT` band over a thin `RESOLVED` contour sharing a line by painting thin runs before
    thick ones in `paintContour`, so do not rely on the array order alone.
- `Log4j API could not find a logging provider` on the first parse is harmless.
- `install-plugin.ps1` needs the target IDE closed: it fails fast when plugin jars are locked.
- Git normalizes line endings via `.gitattributes`; the working tree may show CRLF. Do not
  reformat files just to change line endings.
