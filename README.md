# XLS Viewer

**English** | [Русский](README.ru.md)

[![JetBrains Marketplace](https://img.shields.io/badge/Marketplace-XLS%20Viewer-blue?logo=jetbrains)](https://plugins.jetbrains.com/plugin/36262-xls-viewer)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

Plugin for IntelliJ IDEA **2025.1+ (build 251)**: views Excel workbooks —
legacy `.xls` (BIFF8) and modern `.xlsx` — renders the formatting the way Excel
shows it, provides lightweight editing of cell values, copy/paste with cell
formatting and row/column editing, compares two workbooks in a diff view
(including from Git) in the same grid, markers and "Only changes" mode, and
merges three workbooks cell by cell (as the Git conflict resolver and from
**Tools | Merge Workbooks…**).

Saving an edited workbook rewrites it with Apache POI, so keep important files
in version control or make a backup before saving.

![Workbook viewer](docs/viewer.png)

![Two workbooks side by side](docs/diff.png)

![Three-way workbook merge](docs/merge.png)

## Installation

**From the IDE:** **Settings → Plugins → Marketplace** → search for "XLS Viewer" →
Install → restart the IDE. Plugin page —
[plugins.jetbrains.com/plugin/36262-xls-viewer](https://plugins.jetbrains.com/plugin/36262-xls-viewer).

**Manually** (archive from [Releases](https://github.com/IljaGnezdilov/intellij-xls-viewer/releases)):

1. Download `xls-viewer-<version>.zip`.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** → select the archive.
3. Restart the IDE.

The same archive works on IntelliJ IDEA 2025.1 through 2026.3 and newer.

License — [MIT](LICENSE), third-party libraries — [THIRD-PARTY.md](THIRD-PARTY.md).

## Viewing (v1)

**Cells**
- font: name, size, bold, italic, underline, strikethrough, color;
- fill (solid; patterns are approximated with a solid color);
- borders: style and color for each of the four sides, including double borders;
- horizontal and vertical alignment, indent, text wrapping, shrink to fit,
  text rotation 0°/90°;
- number formats via `DataFormatter`: `General`, numbers, currency, percentages,
  fractions, scientific notation, dates and times, custom formats;
- formulas: the cached value is shown, the formula itself appears in the tooltip
  and in the status bar.

**Rows and columns**
- row heights and column widths, including the defaults;
- hidden rows and columns;
- merged cells (rendered across the whole area);
- freeze panes.

**Sheets**
- switch with the tabs at the bottom, the drop-down list in the toolbar, or
  `Ctrl+PgUp` / `Ctrl+PgDn`;
- hidden sheets are marked in the list;
- sheet tab colors of `.xlsx` workbooks are shown as a strip under the tab;
- the selected tab is highlighted like the selected row and column headers: a solid fill
  with a contrasting label;
- the selected sheet, cell and zoom level are remembered across IDE restarts;
- in an editable workbook: double-click a tab to rename the sheet, right-click a
  tab for "Rename sheet" / "Delete sheet", and the `+` tab after the last sheet
  adds a new worksheet and starts renaming it.

**User interface**
- range selection with the mouse and with `Shift`+arrows, and whole rows or columns
  through their headers: click a header to select that row or column, drag to extend,
  `Shift`+click to extend from the anchor, `Ctrl`/`⌘`+click to add or remove a
  row/column (adjacent ranges merge), and click the corner to select the whole sheet;
  only one axis is selected at a time — an operation on the other axis replaces the
  selection; the selected headers get an Excel-like solid accent fill with a contrasting
  (usually white) label — no frame around the range — and selecting the whole sheet highlights
  the corner too;
- `Ctrl+C` copies the selection as TSV, as an HTML table and as a rich block, and
  `Ctrl+V` pastes it back with cell formatting (`⌘C` / `⌘V` on macOS); the HTML
  table also pastes into Excel, LibreOffice and Google Sheets with its
  formatting, and copying there pastes into the viewer the same way;
- zoom 50–300 %, grid toggle, "Excel colors" mode;
- the background of unfilled cells comes from the IDE theme; near-black text on
  a dark theme is automatically replaced with a contrasting color;
- status bar with the cell address, type and value;
- "Reload" and "Open in System" buttons;
- clear messages for password-protected files and unsupported formats.

**Search** (workbook viewer only — the diff and merge views have no search)
- `Ctrl+F` (`⌘F` on macOS — the shortcut follows the IDE keymap, like undo, copy and paste) or
  the magnifier button in the toolbar opens the search bar under the toolbar;
- the bar has the query field, the "whole workbook, including hidden sheets" toggle (off by
  default: only the current sheet is searched), the "match case" toggle (off by default: case
  is ignored), the `‹` / `›` navigation buttons (they use the IDE find bar's own arrow icons),
  the `m of N` counter between them (`m of N+` only when matches remain past the 100 000 limit;
  the counter disappears when there is no status) and a close button (`×`); the bar stays on
  one row while it fits and moves the actions below the query field when the editor gets narrow;
- search runs as you type: every match on the shown sheet gets a light tint, the active match
  a stronger tint and an outline;
- the query is matched against the displayed cell text — formatted numbers and dates, booleans
  and cached formula results — never against the formula source; hidden rows and columns are
  skipped;
- `Enter` / `Down` / `›` and `Shift+Enter` / `Up` / `‹` move to the next/previous match,
  wrapping at the ends; `F3` / `Shift+F3` do the same while the bar is open (they follow the IDE
  keymap like `Ctrl+F`, with `F3` / `Shift+F3` as the fallback); the diff and merge views have
  no search, so their shortcuts are untouched;
  jumping to a match on another sheet (a hidden one included) switches to that sheet. "No
  matches" appears in the counter, and a large workbook shows "Searching…" while the
  background scan runs (it is cancelled by a new query, closing the bar, a reload or closing
  the tab);
- opening the bar prefills the query with the active cell's text; an empty active cell keeps
  the previous query. Opening it again while it is visible only returns the focus and keeps the
  typed query;
- `Esc` or the close button hides the bar and clears the highlight; the query is not reset, so
  the next open keeps it only when the active cell is empty — a non-empty active cell prefills
  its text again;
- a cell edit, undo/redo, paste or save re-runs the search without moving the selection; a
  reload or a write made outside the IDE closes the search only when the editor has no unsaved
  changes — with unsaved changes the journal is kept, the status bar reports the conflict and
  the search stays open;
- the toggles are not remembered between sessions; regular expressions, replace, and searching
  formulas, sheet names or comments are not supported.

**Go to cell** (workbook viewer only — the diff and merge views have no go to cell)
- `Ctrl+G` (`⌘L` on macOS — the `GotoLine` action from the IDE keymap, so the shortcut is
  configurable; the fallback is `Ctrl+G` / `⌘G`) opens a small field over the bottom of the
  grid, prefilled with the active cell's address (the whole text is selected, so typing
  replaces it);
- the address format is `[Sheet]B5` — an optional single-bracket sheet block followed by an
  optional bare coordinate (spaces around the block and before the token are allowed): the
  block is always a sheet — a 1-based sheet number (`[2]`, hidden sheets included), a name
  matched case-insensitively (`[House]`), or a quoted name, which is always a name (`["6"]`);
  a numeric block is always a sheet, so a row on its own is a bare token (`5`), and an
  unresolved block is an invalid address (there are no bracketed coordinates and no fallback);
- coordinates are only bare tokens: a row (`5`), a column (`C`) or a merged cell (`B8`,
  `AB12`); a sheet block combines with any of them, for example `[House]C` or `[House]T10`,
  and partial input keeps the active cell's other coordinate; a token followed by a bracket
  block (`B[8]`) or a space inside the token is not accepted. `[B]8` is a sheet block plus a
  row token: valid only as row 8 of a sheet literally named `B`, and an invalid address when
  no such sheet exists;
- a sheet name or column letters typed in the wrong keyboard layout are still recognized:
  `[jnxtn]` finds a sheet named «Отчет», `[<.l;tn]` finds «Бюджет» (the seven punctuation keys
  map to the Cyrillic letters that have no Latin key, and their case follows Shift), and `С5`
  means `C5`; a literal name wins when both readings match; the punctuation-key pairs apply
  to sheet names only; since `]` types `ъ`, the block runs to the LAST `]` of the input, so
  `[c]tcnm]` finds «съесть» (an empty block such as `[]x]` stays invalid);
- an out-of-range column or row selects the last cell of the sheet; a sheet-only address
  (`[House]`) keeps the active cell when it fits on that sheet and falls back to `A1`
  otherwise; an invalid address leaves you where you are and keeps the field open for
  correction;
- `Enter` applies the address, `Esc` or clicking elsewhere closes the field.

`.xlsx` files additionally use colors and tints from the workbook theme,
inline and shared strings, and the 1904 date system.

## Editing

Writable workbooks open with editing enabled:

- double-click a cell, press `F2`, or just start typing to edit its value;
- `Enter` commits and moves down, `Tab` commits and moves right, `Esc` cancels,
  clicking another cell commits;
- `Delete` / `Backspace` clears the contents of the whole selection, keeping the
  cell formatting;
- numbers, dates and `TRUE`/`FALSE` are recognised. A leading apostrophe forces
  text (for example `'=1+1`), and a value starting with `=` is rejected because
  formula editing is not supported yet;
- `Ctrl+C` / `Ctrl+V` (`⌘C` / `⌘V` on macOS) copy and paste a block of cells.
  Formatting (font, fill, borders, alignment, number format) travels inside one
  workbook and between workbooks, and through Excel, LibreOffice and Google
  Sheets, which read and write the same HTML table the clipboard carries. A
  workbook that is written by those applications can express a little less than
  the viewer: pattern fills other than a solid one, protection, diagonal borders
  and rich text are kept only inside one workbook. LibreOffice receives fonts as
  the seven HTML sizes (7/10/12/14/18/24/36 pt) and does not import cell borders
  from HTML at all;
- "Also put Rich Text Format on the clipboard" in Settings | Tools | XLS Viewer
  (off by default) adds an RTF table next to HTML. LibreOffice and Excel prefer RTF
  over HTML, so this is the only way to carry cell borders and exact font sizes
  into them - at the price of number formats, which RTF cannot describe: those
  applications guess them from the displayed text, so the format may differ and an
  unusual currency notation may be pasted as text;
- `Ctrl+Shift+V` (`⌘⇧V`) pastes values only and keeps the target formatting;
  `Ctrl+Alt+V` (`⌘⌥V`) pastes formatting only and keeps the target values, the
  same commands as "Paste values only" and "Paste formatting only" in the
  context menu. Formulas are pasted as their computed values, and a block is
  limited to 100 000 cells;
- right-click a cell, a row or a column header for "Copy", "Paste", "Clear
  contents" and "Clear formatting". The commands apply to the whole selection,
  including a multi-row or multi-column header selection; "Clear formatting"
  resets the cell to the default style and keeps the value (a date then shows its
  serial number, exactly like Excel);
- right-click a row or column header (or the grid) to insert a row above/below,
  insert a column left/right, or delete the selected rows/columns. Deleting a
  multi-row or multi-column selection removes every selected range as one undo
  step and never removes the empty spare row or column; inserting next to a
  multi-row or multi-column selection is disabled, because there is no single
  position it could target. "Delete rows" is offered only when rows are part of the
  selection and "Delete columns" only when columns are (a column-only header
  selection disables "Delete rows", and vice versa);
- right-click a cell and choose "Freeze" to freeze the rows above it and the
  columns to its left: the clicked cell becomes the first unfrozen one, and
  freezing another cell replaces the previous freeze. On cell `A1` the menu
  offers "Unfreeze" while the sheet has a freeze (it removes it); on the cell
  that already is the freeze boundary "Freeze" is shown but disabled. The freeze
  is saved with the workbook and undone/redone like any other edit. View-only
  workbooks (read-only files, files larger than 50 MiB, workbooks truncated by
  the cell budget) keep "Freeze" disabled (and "Unfreeze" at `A1` of a frozen
  sheet); at `A1` of a sheet without a freeze neither item is shown. The diff
  and merge views do not offer it (the diff panes still draw the boundary of their
  side's own freeze; the merge panes have no freeze). The frozen band is separated
  from the scrolling area by a thicker line along its right and bottom edge,
  continued across the row and column headers; the line is an indicator, not a
  drag handle;
- drag the right edge of a column header or the bottom edge of a row header to
  resize it. The pointer turns into a resize cursor within 3 px of the border,
  and a guide line follows it in the grid and in the header while you drag; the
  new size is applied on release once the pointer has moved at least 2 px. The
  row/column header context menu offers "Row height…" / "Column width…" (points
  for rows within 1–409, characters for columns within about 0.43–255; a dot, a
  comma or the local decimal separator is accepted) and "Reset row height" /
  "Reset column width", which returns the line to the sheet default size. When
  the dragged or clicked line is part of a header multi-selection, the same size
  applies to every selected line as one undo step. Hidden rows and columns are
  not draggable but can be resized or reset from the menu (they stay hidden),
  and the empty spare row and column are never resized;
- copying a multi-row or multi-column selection packs the selected rows or columns
  into one consecutive block, and pasting onto such a selection unpacks it back:
  the i-th block row (column) goes to the i-th selected row (column), extra block
  rows or columns are ignored, and unselected cells stay untouched. The paste is
  one undo step;
- an editable sheet always shows one empty row below and one empty column to the
  right of its extent (while the container limit allows it: 65 536 × 256 for
  `.xls`, 1 048 576 × 16 384 for `.xlsx`). Typing a value into such a cell, or
  pasting a block there, turns the row/column into a real one without the
  "insert row/column" operation, which rewrites the whole workbook; the empty
  spare row/column then moves one position further. Headers use the plain
  platform label font; the spare row and column show a centred "+" in their
  headers instead of the number and the letter, and keep the plain label when
  the file is only displayed read-only or in the diff. Clearing the value again
  or undoing the edit removes the row/column it added. A pasted block larger
  than the visible area grows the sheet up to the container limit instead of
  being clipped;
- double-click a sheet tab to rename the sheet; `Enter` applies the name, `Esc`
  cancels. The `+` tab after the last sheet adds a worksheet, and the tab context
  menu offers "Rename sheet" and "Delete sheet" (with a confirmation; the last
  visible worksheet cannot be deleted). Names follow Excel's rules: up to 31
  characters, no `[]:*?/\`, unique without regard to case. Formulas that refer to
  a renamed sheet keep working: Apache POI updates the references for both `.xls`
  and `.xlsx`;
- `Ctrl+S` / Save All saves the workbook; undo and redo use the IDE keymap
  (`Ctrl+Z` / `Ctrl+Shift+Z`, plus `Ctrl+Y` on Windows/Linux; `⌘Z` / `⇧⌘Z` on
  macOS). Closing a tab or the project with unsaved changes follows
  Settings | Tools | XLS Viewer: save the workbook (default) or discard the
  changes — no dialog. Unsaved edits mark the tab (and the file in the Project view) as
  modified, like an edited text file; that mark never writes anything by itself.
  Nothing else writes the workbook: the IDE's background saves
  (switching to another window, autosave, a VCS operation) never rewrite it behind
  your back.

Edits are applied to an in-memory journal. Saving replays the journal on the
original bytes with Apache POI, so formulas, merged cells, hyperlinks, conditional
formatting and untouched workbook parts are handled by the same library that
reads them. Rows, columns and worksheets are re-parsed after each structural
change, so the grid matches the bytes that will be written.

## Workbook diff (v2)

The plugin picks up a comparison of two `.xls`/`.xlsx` files automatically:
"Show Diff" in the Git log, "Compare with Local", Diff from Commit, and the
regular two-file comparison in the IDE. Mixed comparisons (an `.xls` revision
against an `.xlsx` one) are supported too.

- Two "before / after" panes with synchronized scrolling.
- Sheets are matched by name first. A sheet that was renamed is paired by its tab
  position when the content still matches, so it is shown as one changed sheet
  labelled `old → new` instead of an unrelated delete plus add. When both
  workbooks have a different sheet at the same position with different content,
  they stay separate added/deleted sheets. The tabs at the bottom show the union
  of the sheets from both workbooks.
- Rows and columns are aligned, so an insertion does not shift the whole table:
  missing rows/columns are shown as a filler band with diagonal hatching.
- **Markers** — a round dot the height of a capital letter right after the label:
  - yellow — changed, green — added, red — deleted;
  - on sheet tabs, in row and column headers.
- **Outlines** — 4-connected marked cells share one 2 px contour that sits right on
  the cell borders (no gaps between neighbouring cells), yellow for changed, green for
  added and red for deleted cells, with a dashed line between the cells inside an
  area; added and deleted rows/columns are not outlined.
- Translucent band fills: yellow — changed row/column, green — added, red —
  deleted.
- **"Only changes"** — collapsed view: only changed rows and columns are shown
  (plus the first row/column as a header) with context 0–3 adjustable next to
  the checkbox. Added and deleted rows/columns are shown in full, tabs and the
  sheet list contain only sheets with changes, and skipped ranges are marked
  with a dashed line and `⋮` / `⋯` symbols. The mode is on by default
  (context 1), and the selected value is remembered.
- **"Show empty changes"** — off by default: differences where both cells are
  empty (a formatting-only cell against a missing one, an empty formula result,
  whitespace-only text) are not marked, not counted and do not keep rows or
  columns visible in the collapsed view. The status bar reports how many empty
  differences were hidden. Added and deleted rows/columns are always shown, even
  when they contain no values. Enable the checkbox to see the empty differences.
- Zoom 50–300 % — applied to both panes at once.
- Clicking a row or column header selects that row or column in both panes; the
  selection supports the same multi-selection as the viewer (drag, `Shift`+click,
  `Ctrl`/`⌘`+click, the corner selects the whole sheet), mirrored between the two
  panes. Navigating changes stays on the buttons and `F7`/`Shift+F7`.
- `▲` `▼` `◀` `▶` buttons and `Alt+↑` `Alt+↓` `Alt+←` `Alt+→` — jump to the
  previous/next changed row or column.
- `F7` / `Shift+F7` (the diff toolbar's ↑/↓ arrows) — jump to the next/previous
  change block: a 4-connected group of changed cells, top-to-bottom and
  left-to-right; a run of added or deleted rows/columns counts as one block.
- The status bar shows the cell value in both workbooks and the change counts.

### Reverting changes

Right-click a cell, row header or column header in the diff to undo that change in the
workbook of the pane you clicked (usually the working copy on the right). The command acts
on the whole selection — one range or several selected rows or columns:

- **changed cells** — right-click inside a selection; every changed cell of the selection
  gets the value of the other side. One range or several selected ranges are reverted at once.
- **added row/column** — the line exists only on your side, so the revert deletes it.
- **deleted row/column** — the line exists only on the other side, so the revert inserts
  it back with its values.
- **changed row/column** — all changed cells of that line.

A selection of several rows or columns (drag across the headers, `Shift`+click or
`Ctrl`/`⌘`+click) is reverted in one plan and one write: every selected changed line
transfers its values, every added line is deleted and every deleted line is restored with
its values in its original order, with the indexes adjusted for the earlier edits.

Right-click a **sheet tab** to revert a change that affects the whole worksheet:

- **changed sheet** — every value inside the sheet plus added/deleted rows and columns;
  the worksheet ends up equal to the other side;
- **renamed sheet** — a separate "Revert sheet rename" item, so a sheet that was both
  renamed and edited can be reverted in two independent steps;
- **added sheet** — the revert deletes it; **deleted sheet** — the revert recreates an
  empty worksheet at the same position and fills in its values (formats, widths and
  merged regions are not restored, and a sheet with more than 100 000 cells is refused).

The sheet-level revert renders every step in memory, compares the sheets again after
each step and writes the file once, so the row/column coordinates are always the ones
the grid currently shows. When both panes are writable files, the tab menu groups the
items per side.

The viewer and the diff stay in sync: a write from either side reloads the other one, and a
file rewritten outside the IDE — a revert in the Local Changes tool window, `git checkout`,
another tool — is re-read too. Unsaved edits are never discarded by such a reload: the viewer
keeps them and the status bar says the file changed on disk, so the next save asks before
overwriting. A revert is refused while the workbook is open in the viewer with unsaved
changes, and a failed write leaves both the file and the IDE's cached copy untouched instead
of producing a damaged document.

The file is saved immediately (one write per action) and the diff reloads, keeping the
sheet and moving the caret to the nearest remaining change. Values and the number format
are transferred; fonts, fills, borders, widths and merged regions are not, and a worksheet
recreated by a sheet revert gets its values only. Formulas are written as their cached
value. A formatting-only difference has nothing to revert. There is no undo: restore the
file from version control or `Local History` if the revert was not wanted. The command is
offered only when the pane's side is a writable local file (not a VCS revision) under
50 MiB and is not open with unsaved edits.

Algorithm: columns are matched by the header row (the most populated row among
the first ten is used — this survives a merged title above the header), rows —
by patience diff over the contents of the shared columns; "holes" are matched
positionally, so an edit looks like a change rather than a delete + insert.

### Git LFS and "eternal loading"

If an `.xls`/`.xlsx` file is stored in Git LFS, IntelliJ fetches the revision contents
with `git cat-file --filters`. When the LFS object is not in the local cache,
that command goes to download it from the server, and **the diff tab hangs on
loading before the plugin even receives the contents** — the plugin cannot
influence this.

What the plugin does:

- recognizes the LFS pointer (`version https://git-lfs.github.com/spec/v1`) and
  instead of "the file is not a workbook" shows the OID, size and a
  "Copy command" button with `git lfs fetch origin` (and also reminds about
  `git lfs install` if the client is not installed); if the working copy is a
  real file, it offers an "Open working copy" button;
- if loading takes longer than 10 seconds, a hint about Git LFS appears under
  the "Comparing workbooks…" text;
- writes diagnostics to `idea.log`: side sizes, read/parse/diff times and the
  error — the `XLS diff content:` / `XLS diff ready:` lines show at which stage
  everything stopped.

The fix is to download the objects:

```bash
git lfs fetch origin
# or
git lfs pull
```

## Merging workbooks

A Git conflict in an `.xls`/`.xlsx` file opens in the plugin's merge window instead of
the binary viewer, and the same panel works without version control:
**Tools | Merge Workbooks…** picks your file, the common ancestor (optional) and the
incoming file.

- The window shows the three source workbooks — the common ancestor, your changes and their
  changes — side by side, above the merged result. The selection and the scroll position are
  shared, so clicking a cell in any pane shows the same cell everywhere; the sources are
  read-only and show their own values in their own formatting. A merge without a common
  ancestor shows two source panes, not three.
- The result grid has one-sided changes already applied. A cell both sides changed differently is
  a **conflict** — an orange tint plus a thick outline; a resolved conflict keeps a thin outline
  until the merge is applied. Touching conflicts share one outline, and a conflict next to a
  resolved cell keeps its thick outline over the thin one.
- Right-click a cell or a block in the result for "Take our value" / "Take their value". "All
  ours" / "All theirs" in the toolbar resolve every conflict of the whole workbook at once, and
  the `‹` `›` buttons walk the conflicts of the current sheet, wrapping at the ends.
- Sheet tabs mark inserted (green), deleted (red) and changed (yellow) worksheets; a
  renamed worksheet is labelled `old → new`.
- **Apply** is enabled once no conflict is left. It asks for confirmation and writes the
  result: the VCS merge then completes as resolved, while **Merge Workbooks…** writes in
  place into your file. There is no "save as" and no undo — restore the file from version
  control or `Local History` if the result is not wanted.
- The merge transfers **values and number formats** only. Fonts, fills, borders, row heights,
  column widths, merged regions and formulas of your file stay as they are (a formula is
  written as its cached value), and a value taken from the other side brings its number format
  along. A worksheet that exists only in the incoming file is added with its values and number
  formats; one that the incoming file deleted is removed when your side did not edit it. A
  worksheet with more than 100 000 cells is not added at all.
- Without a common ancestor — a two-way merge — a cell conflicts only when both files hold
  different values. Workbooks above 50 MiB and Git LFS stubs are left to the built-in
  merge tools.
- Unsaved edits are never lost to a merge: a pending cell edit of an open viewer is
  committed first, and the merge is refused while that viewer still has unsaved changes or
  the file changed on disk after the merge was opened.
- "Enable the workbook merge tool" in Settings | Tools | XLS Viewer (on by default) is the
  single switch for both entry points: with it off, workbook conflicts open in the binary
  viewer and the **Merge Workbooks** action is disabled.

## Limitations

- formats: `.xls` (BIFF8) and `.xlsx`; `.xlsm`, `.xltx`, `.xlsb` and `.ods` are
  not claimed by the editor, the diff or the merge tool;
- editing covers cell values, copy/paste (values, values only or formatting only,
  inside one workbook and between workbooks), row/column insertion/deletion,
  row-height and column-width changes, freeze panes, and worksheet creation,
  renaming and deletion. Cell and sheet formatting cannot be changed (no
  font/fill/border editors) and formulas cannot be entered.
  Copy/paste does not copy merged ranges, row heights or column widths;
- formatting that goes through the HTML clipboard of Excel, LibreOffice or Google
  Sheets is limited to what those applications understand: a solid fill, four
  borders, the font, alignment, wrapping and the number format. LibreOffice takes
  fonts as seven HTML sizes and ignores cell borders in HTML, so borders reach it
  only through the optional Rich Text Format flavor (Settings | Tools | XLS
  Viewer), which in turn cannot describe number formats;
- a worksheet restored by a diff revert keeps its values only: formats, widths,
  merged regions and formulas are lost, and worksheets with more than 100 000
  cells are not recreated at all;
- merging workbooks transfers values and number formats only: the font, fill and borders
  of your cell stay as they are, a worksheet added by the merge gets its values and number
  formats only, formatting is never merged, and conflicts must all be resolved before the
  result can be written;
- saving rewrites the whole workbook with Apache POI. Unsupported Excel features
  may be lost; keep the file in version control or make a backup;
- data validation ranges, table ranges, named ranges and some other advanced
  ranges may not follow inserted/deleted rows and columns; formulas are
  recalculated on save where POI supports them, otherwise Excel recalculates
  them on open;
- read-only files, workbooks larger than 50 MiB and workbooks truncated by the five-million-cell
  budget open in view-only mode;
- not supported: charts, images, comments, conditional formatting, autofilter,
  row/column grouping, hyperlinks, formatting of individual characters inside a
  cell (rich text), password-protected workbooks;
- sheet tab colors are only available for `.xlsx` (Apache POI does not expose
  them for HSSF sheets);
- formula values come from the workbook cache before a save; saving recalculates
  formulas where POI can, and Excel recalculates the rest on open;
- the diff takes the used range of a sheet into account; "empty" trailing rows
  and columns do not participate in the diff;
- a workbook with more than five million materialized cells is truncated (a
  warning is added to the parsed document) so that an artificially styled
  `.xlsx` cannot exhaust the IDE heap.

## Build and installation

Requires IntelliJ IDEA **2025.1+ (build 251)**. The artifact is compiled against
2025.1, so one archive runs on 2025.1 through 2026.3 and newer. Compilation
needs JDK 25, but the bytecode is deliberately **Java 21**: 2025.1–2026.1 run on
JBR 21 and cannot load Java 25 classes.

The IntelliJ Platform Gradle Plugin downloads the 2025.1 IDE on the first build
(~1.3 GB), no manual IDE installation is needed.

```bash
# release build: compiles against 2025.1, the minimum supported version
gradlew clean build buildPlugin

# day-to-day development against the locally installed IDE instead
gradlew -PtargetIde=local "-PidePath=<path to IntelliJ IDEA>" runIde
```

The default `idePath` value points to the author's local installation, so with
`-PtargetIde=local` it must be passed explicitly on another machine.

Resulting archive: `build/distributions/xls-viewer-<version>.zip`.

Local installation without a dialog (the IDE must be closed):

```powershell
.\install-plugin.ps1                                    # newest local IDE (2026.3)
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2025.1  # 2025.1
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2025.2  # 2025.2
.\install-plugin.ps1 -IdeConfigName IntelliJIdea2026.2  # 2026.2
```

After installation, `.xls` and `.xlsx` files open in the XLS Viewer editor,
a comparison of two workbooks (or of an `.xls` with an `.xlsx`) opens in the
plugin's diff viewer, and a Git conflict in a workbook opens in the merge window.

## Development

```bash
# run the IDE sandbox with a demo file
gradlew runIde -Psample=build/samples/formatting.xls
gradlew runIde -Psample=build/samples/formatting.xlsx

# regenerate the demo workbooks (build/samples)
gradlew generateSamples

# parser, diff, merge and offscreen rendering tests
gradlew test
```

The offscreen renderer puts PNGs into `build/reports/render/`:
`formatting.png`, `formatting-xlsx.png`, `formatting-scrolled.png`, `large.png`,
`diff.png`, `diff-xlsx.png`, `diff-selection.png`, `diff-collapsed.png`,
`diff-collapsed-gaps.png`, `diff-150.png`, `diff-multi-selection.png`, `merge.png`,
`merge-resolved.png`, `merge-three-way.png`, `search-highlight.png`,
`paste-cross-workbook.png`, `multi-row-selection.png`, `multi-column-selection.png`,
`select-all.png` — handy for checking the rendering without launching the IDE.

## Architecture

```
parse/   WorkbookParser     BIFF8 (HSSF) and OOXML (XSSF) -> immutable model;
                            the workbook is closed immediately
         StyleTableBuilder  deduplication of XF/fonts, alignment, borders
         StyleColors        indexed BIFF palette vs. OOXML RGB/theme/tint colors
         CellTextFormatter  DataFormatter + cached formula results, 1900/1904 dates
         WorkbookFormats    extensions claimed by the editor and the diff tool
         LineMetrics        row-height/column-width conversions between model px and POI
                            units (twips, 1/256 character), writable clamps, dialog units
model/   XlsDocument, SheetModel, CellModel, CellStyleModel, CellRange,
         HeaderSelection (row/column header multi-selection), SheetDiffMarks (diff marks),
         SheetTab
ui/      GridGeometry       prefix sums of heights/widths, binary search for a cell
         XlsGridComponent   owner-drawn virtualized grid (merge, freeze, borders,
                            diff tint and outlines, search tints, filler hatching)
         XlsHeaders         row/column headers, marker dots, corner
         XlsSheetTabs       sheet tabs with dots and tab colors
         XlsToggleButton    flat toggle button with a selected state (search filters)
         XlsKeyBindings     undo/redo/copy/paste/find/next/previous strokes from the IDE keymap
         XlsTheme           colors matching the IDE theme, "Excel colors", diff and search colors
editor/  XlsFileEditorProvider / XlsFileEditor / XlsEditorPanel
         XlsSearchBar       the query bar under the editor toolbar (platform icons, auto-width counter)
         LineSizeDialog     row-height/column-width dialog (points / characters, inline validation)
search/  WorkbookSearch     substring search over displayed cell text (pure, thread-safe)
edit/    WorkbookWriter / WorkbookFileWriter   POI journal replay (including the row height
                                               and column width commands) + guarded file write
         PortableStyles                     cell style description -> POI style record
         ClipboardBlock                     copied cells + portable styles, clipboard codec
         HtmlClipboard                      HTML table export/import (Excel, LibreOffice,
                                            Google Sheets) and the Windows CF_HTML wrapper
         FileContentWatcher                 reload after a write made outside the IDE
diff/    XlsDiffTool / XlsDiffToolRegistrar   integration with the platform DiffTool API
         XlsDiffViewer / XlsDiffPanel       two panes, synchronized scrolling, tabs
         SheetDiffer                        sheet/row/column alignment, marks
         DiffSides                          synthetic SheetModels for the panes
         DiffRevert                         revert journals for the context menus
         XlsDiffContents                    reading the diff sides and validating content
merge/   MergeEngine        three-way cell merge, SAME / AUTO_OURS / AUTO_THEIRS / CONFLICT
         MergeWriter        journal plan and POI render: values + number formats from the
                            other side, formatting from your workbook
         MergeSides         synthetic preview models of the result and of each source pane,
                            conflict anchors
         MergeInput         the three sides, the output file and its modification stamp
         XlsMergePanel      four-pane merge view (three sources above the result), conflict
                            resolution and the single Apply
         XlsMergeTool       VCS conflict resolver (diff.merge.MergeTool, order="first")
         XlsMergeAction / XlsMergeFilesDialog / XlsMergeResultDialog
                            Tools | Merge Workbooks… and its two dialogs
```

Why a custom grid instead of `JTable`: merged cells, freeze panes and exact
per-side borders cannot be expressed in `JTable` without workarounds. `.xls` is
limited to 65536×256 and `.xlsx` to 1048576×16384, so the geometry is stored in
arrays, rows keep only their own columns, and painting only covers the visible
area.

Diff integration: the plugin registers `com.intellij.diff.DiffTool`
programmatically (`XlsDiffToolRegistrar`) with `LoadingOrder.FIRST` — the
built-in binary viewer is registered by the platform before plugins and would
otherwise win the selection, and the `diff.DiffTool` extension has no `order`
attribute. Registering through the public extension API lets the plugin avoid
internal platform classes.

Merge integration: `com.intellij.diff.merge.MergeTool` *does* have an `order`
attribute and the platform appends its built-in text and binary merge tools after
the plugins, so a declarative extension with `order="first"` is enough to win a
workbook conflict — no programmatic registration is involved.

## Dependencies

- Apache POI 5.5.1 (`poi` and `poi-ooxml` plus transitive `xmlbeans`,
  `poi-ooxml-lite`, `commons-compress`, `commons-*`, `SparseBitSet`,
  `log4j-api`), pulled from Maven and packaged into the plugin's `lib/` during
  the build; licenses and copyright — in [THIRD-PARTY.md](THIRD-PARTY.md);
- IntelliJ Platform `com.intellij.modules.platform` — works in both Community
  and Ultimate.

On the first file parse, log4j-api may print a single
`Log4j API could not find a logging provider` line to the log — this is
harmless.
