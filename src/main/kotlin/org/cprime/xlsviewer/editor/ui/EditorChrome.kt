package org.cprime.xlsviewer.editor.ui

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import org.cprime.xlsviewer.XlsViewerBundle
import org.cprime.xlsviewer.XlsViewerSettings
import org.cprime.xlsviewer.editor.XlsEditorPanel
import org.cprime.xlsviewer.editor.XlsGotoField
import org.cprime.xlsviewer.editor.XlsSearchBar
import org.cprime.xlsviewer.model.SheetModel
import org.cprime.xlsviewer.ui.XlsColumnHeader
import org.cprime.xlsviewer.ui.XlsCorner
import org.cprime.xlsviewer.ui.XlsGridComponent
import org.cprime.xlsviewer.ui.XlsHeaderLayout
import org.cprime.xlsviewer.ui.XlsRowHeader
import org.cprime.xlsviewer.ui.XlsSheetTabs
import org.cprime.xlsviewer.ui.XlsTheme
import org.cprime.xlsviewer.ui.XlsToolbarButton
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Insets
import java.awt.Point
import javax.swing.BorderFactory
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.event.ChangeListener
import kotlin.math.roundToInt

/**
 * Swing scaffold of [XlsEditorPanel]: owns the grid, headers, tabs, search bar, cards and
 * toolbar, wires their listeners to the panel and exposes small UI helpers to it.
 */
internal class EditorChrome(private val host: XlsEditorPanel) {

    private val settings = XlsViewerSettings.getInstance()
    val grid = XlsGridComponent()
    val rowHeader = XlsRowHeader(grid)
    val columnHeader = XlsColumnHeader(grid)
    val corner = XlsCorner(grid)
    val scrollPane = JBScrollPane(grid)
    val tabs = XlsSheetTabs()
    val sheetCombo = JComboBox<SheetItem>()
    val statusLabel = JBLabel("")
    val zoomLabel = JBLabel("100%")
    val colorsToggle = JCheckBox(XlsViewerBundle.message("toolbar.colors"))
    val gridlinesToggle = JCheckBox(XlsViewerBundle.message("toolbar.gridlines"))
    val cards = JPanel(CardLayout())
    val errorTitle = JBLabel("")
    val errorText = JBTextArea()
    val copyCommandButton = JButton(XlsViewerBundle.message("error.lfs.copy"))
    val repairButton = JButton(XlsViewerBundle.message("error.staleCache.repair"))
    val saveButton = XlsToolbarButton(square = true)
    val undoButton = XlsToolbarButton(square = true)
    val redoButton = XlsToolbarButton(square = true)
    val reloadButton = XlsToolbarButton(square = true)
    val searchButton = XlsToolbarButton(square = true)
    val searchBar = XlsSearchBar()
    /** "Go to cell" overlay anchored to the bottom edge of the viewport; shown by GotoCellController. */
    val gotoField = XlsGotoField()
    lateinit var toolbarPanel: JComponent
    var headerPanel: JComponent? = null
    private lateinit var gridCard: JComponent
    private var updatingUi = false
    private val headerSync = ChangeListener { syncHeaders() }
    val header: JComponent = createHeader()

    init {
        createCards()
        createTabs()
    }

    // ------------------------------------------------------------------ UI construction

    /** The toolbar with the search bar hidden below it; [XlsEditorPanel.openSearch] shows the bar. */
    private fun createHeader(): JComponent {
        val panel = JPanel(BorderLayout())
        toolbarPanel = createToolbar()
        panel.add(toolbarPanel, BorderLayout.NORTH)
        searchBar.isVisible = false
        panel.add(searchBar, BorderLayout.SOUTH)
        headerPanel = panel
        return panel
    }

    private fun createToolbar(): JComponent {
        val panel = JPanel(XlsHeaderLayout(leftCount = 2))
        panel.border = JBUI.Borders.empty(4, 6)

        panel.add(JBLabel(XlsViewerBundle.message("toolbar.sheet")))
        sheetCombo.isFocusable = false
        sheetCombo.preferredSize = Dimension(JBUI.scale(190), sheetCombo.preferredSize.height)
        sheetCombo.addActionListener {
            if (updatingUi) return@addActionListener
            val item = sheetCombo.selectedItem as? SheetItem ?: return@addActionListener
            host.selectSheet(item.index)
        }
        panel.add(sheetCombo)

        configureIconButton(undoButton, AllIcons.Actions.Undo, "toolbar.undo") { host.undo() }
        configureIconButton(redoButton, AllIcons.Actions.Redo, "toolbar.redo") { host.redo() }
        configureIconButton(saveButton, AllIcons.Actions.MenuSaveall, "toolbar.save") { host.requestSave() }
        panel.add(undoButton)
        panel.add(redoButton)
        panel.add(saveButton)
        panel.add(createToolbarButton("\u2212", square = true, tooltipKey = "toolbar.zoomOut") { host.changeZoom(-1) })
        zoomLabel.horizontalAlignment = SwingConstants.CENTER
        zoomLabel.preferredSize = Dimension(JBUI.scale(52), zoomLabel.preferredSize.height)
        panel.add(zoomLabel)
        panel.add(createToolbarButton("+", square = true, tooltipKey = "toolbar.zoomIn") { host.changeZoom(1) })
        panel.add(gridlinesToggle)
        panel.add(colorsToggle)
        configureIconButton(reloadButton, AllIcons.Actions.Refresh, "toolbar.reload") { host.reloadRequested() }
        panel.add(reloadButton)
        configureIconButton(searchButton, AllIcons.Actions.Find, "toolbar.search") { host.openSearch() }
        panel.add(searchButton)
        panel.add(createToolbarButton(XlsViewerBundle.message("toolbar.openInSystem")) { host.openInSystem() })

        gridlinesToggle.isFocusable = false
        colorsToggle.isFocusable = false
        gridlinesToggle.addActionListener {
            if (updatingUi) return@addActionListener
            grid.gridlinesOverride = gridlinesToggle.isSelected
            rowHeader.repaint()
            columnHeader.repaint()
            host.persist()
        }
        colorsToggle.addActionListener {
            if (updatingUi) return@addActionListener
            settings.state.originalColors = colorsToggle.isSelected
            applyTheme()
            host.persist()
        }
        return panel
    }

    private fun createButton(text: String, action: () -> Unit): JButton {
        val button = JButton(text)
        button.isFocusable = false
        button.margin = Insets(2, 8, 2, 8)
        button.addActionListener { action() }
        return button
    }

    /** Text button in the header: flat, with the same hover and pressed feedback as the icons. */
    private fun createToolbarButton(
        text: String,
        square: Boolean = false,
        tooltipKey: String? = null,
        action: () -> Unit,
    ): XlsToolbarButton {
        val button = XlsToolbarButton(text, square)
        button.margin = JBUI.insets(2, 8)
        if (tooltipKey != null) {
            val tooltip = XlsViewerBundle.message(tooltipKey)
            button.toolTipText = tooltip
            button.accessibleContext.accessibleName = tooltip
        }
        button.addActionListener { action() }
        return button
    }

    /** Flat icon-only toolbar button with a localized tooltip and an accessible name. */
    private fun configureIconButton(button: XlsToolbarButton, icon: Icon, tooltipKey: String, action: () -> Unit) {
        val tooltip = XlsViewerBundle.message(tooltipKey)
        button.icon = icon
        button.isFocusable = false
        button.toolTipText = tooltip
        button.accessibleContext.accessibleName = tooltip
        button.margin = JBUI.insets(4)
        button.addActionListener { action() }
    }

    private fun createCards(): JComponent {
        scrollPane.setRowHeaderView(rowHeader)
        scrollPane.setColumnHeaderView(columnHeader)
        scrollPane.setCorner(JScrollPane.UPPER_LEFT_CORNER, corner)
        scrollPane.border = JBUI.Borders.empty()
        scrollPane.viewport.addChangeListener(headerSync)

        val card = object : JPanel(BorderLayout()) {
            init {
                // The goto field is an overlay child: register it outside BorderLayout so the
                // layout manager neither positions nor sizes it; doLayout places it over the viewport.
                addImpl(gotoField, null, -1)
            }

            // The goto field is a lightweight child overlapping the scrollPane: the JComponent
            // default (isOptimizedDrawingEnabled() = true) promises children never overlap and
            // lets Swing skip the sibling-overlap repaint checks, so the override returns false.
            override fun isOptimizedDrawingEnabled(): Boolean = false

            override fun doLayout() {
                super.doLayout()
                layoutGotoField()
            }
        }
        gridCard = card
        gotoField.isVisible = false
        card.add(scrollPane, BorderLayout.CENTER)
        card.add(createStatusBar(), BorderLayout.SOUTH)

        cards.add(createLoadingCard(), CARD_LOADING)
        cards.add(createErrorCard(), CARD_ERROR)
        cards.add(card, CARD_GRID)
        showCard(CARD_LOADING)
        return cards
    }

    /** Centers the goto field horizontally over the viewport, leaving a scaled margin below it. */
    private fun layoutGotoField() {
        val viewport = scrollPane.viewport
        if (viewport.width <= 0 || viewport.height <= 0) return
        val origin = SwingUtilities.convertPoint(viewport, 0, 0, gridCard)
        val margin = JBUI.scale(8)
        val preferred = gotoField.preferredSize
        val width = minOf(preferred.width, (viewport.width - 2 * margin).coerceAtLeast(0))
        val x = origin.x + (viewport.width - width) / 2
        val y = origin.y + viewport.height - margin - preferred.height
        gotoField.setBounds(x, y, width, preferred.height)
    }

    /** Shows or hides the goto field overlay and relayouts the grid card. */
    fun setGotoFieldVisible(visible: Boolean) {
        if (gotoField.isVisible == visible) return
        gotoField.isVisible = visible
        gridCard.revalidate()
        gridCard.repaint()
    }

    private fun createLoadingCard(): JComponent {
        val panel = JPanel(BorderLayout())
        val label = JBLabel(XlsViewerBundle.message("loading"))
        label.horizontalAlignment = SwingConstants.CENTER
        panel.add(label, BorderLayout.CENTER)
        return panel
    }

    private fun createStatusBar(): JComponent {
        val panel = JPanel(BorderLayout())
        val borderColor = UIManager.getColor("Borders.color") ?: JBColor.GRAY
        panel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, borderColor),
            JBUI.Borders.empty(3, 8),
        )
        panel.add(statusLabel, BorderLayout.WEST)
        return panel
    }

    private fun createErrorCard(): JComponent {
        errorTitle.font = errorTitle.font.deriveFont(Font.BOLD, errorTitle.font.size2D + 2f)
        errorText.isEditable = false
        errorText.isOpaque = false
        errorText.lineWrap = true
        errorText.wrapStyleWord = true
        errorText.border = null

        val body = JPanel(BorderLayout(0, 8))
        body.add(errorTitle, BorderLayout.NORTH)
        body.add(errorText, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        buttons.add(createButton(XlsViewerBundle.message("toolbar.reload")) { host.load() })
        buttons.add(createButton(XlsViewerBundle.message("toolbar.openInSystem")) { host.openInSystem() })
        copyCommandButton.isFocusable = false
        copyCommandButton.isVisible = false
        copyCommandButton.margin = Insets(2, 8, 2, 8)
        copyCommandButton.addActionListener { host.copyLfsCommand() }
        buttons.add(copyCommandButton)
        repairButton.isFocusable = false
        repairButton.isVisible = false
        repairButton.margin = Insets(2, 8, 2, 8)
        repairButton.addActionListener { host.repairStaleCopy() }
        buttons.add(repairButton)

        val panel = JPanel(BorderLayout(0, 12))
        panel.border = JBUI.Borders.empty(28)
        panel.add(body, BorderLayout.CENTER)
        panel.add(buttons, BorderLayout.SOUTH)
        return panel
    }

    private fun createTabs(): JComponent {
        tabs.onSelect = { index -> host.selectSheet(index) }
        tabs.onAddSheet = { host.addSheet() }
        tabs.onPopup = { index, event -> host.showSheetMenu(index, event) }
        tabs.onRenameCommitted = { index, name -> host.renameSheet(index, name) }
        tabs.theme = currentTheme()
        return tabs
    }

    // ------------------------------------------------------------------ helpers

    fun applySettings() {
        updatingUi = true
        colorsToggle.isSelected = settings.state.originalColors
        gridlinesToggle.isSelected = settings.state.showGridlines
        updatingUi = false
        applyTheme()
    }

    private fun applyTheme() {
        val theme = currentTheme()
        grid.setTheme(theme)
        tabs.theme = theme
        rowHeader.repaint()
        columnHeader.repaint()
        corner.repaint()
        tabs.repaint()
        grid.repaint()
    }

    fun currentTheme(): XlsTheme = XlsTheme.current(colorsToggle.isSelected)

    fun showCard(name: String) {
        (cards.layout as CardLayout).show(cards, name)
    }

    fun syncGridlines() {
        updatingUi = true
        gridlinesToggle.isSelected = grid.gridlinesVisible()
        updatingUi = false
    }

    fun updateZoomLabel(zoom: Float) {
        zoomLabel.text = "${(zoom * 100).roundToInt()}%"
    }

    fun setSheetItems(sheets: List<SheetModel>) {
        updatingUi = true
        sheetCombo.removeAllItems()
        for (sheet in sheets) {
            sheetCombo.addItem(SheetItem(sheet.index, sheet.name, sheet.hidden))
        }
        updatingUi = false
    }

    fun selectSheetItem(index: Int) {
        updatingUi = true
        for (itemIndex in 0 until sheetCombo.itemCount) {
            if (sheetCombo.getItemAt(itemIndex).index == index) {
                sheetCombo.selectedIndex = itemIndex
                break
            }
        }
        updatingUi = false
    }

    private fun syncHeaders() {
        val position = scrollPane.viewport.viewPosition
        scrollPane.rowHeader?.viewPosition = Point(0, position.y)
        scrollPane.columnHeader?.viewPosition = Point(position.x, 0)
    }

    fun dispose() {
        scrollPane.viewport.removeChangeListener(headerSync)
    }

    data class SheetItem(val index: Int, val name: String, val hidden: Boolean) {
        override fun toString(): String =
            if (hidden) XlsViewerBundle.message("sheet.hidden", name) else name
    }

    companion object {
        const val CARD_LOADING = "loading"
        const val CARD_ERROR = "error"
        const val CARD_GRID = "grid"
    }
}
