package com.jundfauz.appscriptenvironment.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredTableCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.ButtonGroup
import javax.swing.DefaultCellEditor
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

class EditAppsScriptLibraryDialog(
    private val project: Project,
    private val existingNames: Set<String>,
    private val baseTypesName: String,
    initialConfig: AppsScriptLibraryConfig? = null
) : DialogWrapper(project, true) {

    private val nameField = JBTextField(initialConfig?.name ?: "", 28)
    private val frameworkCombo = ComboBox(arrayOf("<Custom>")).apply {
        isEnabled = false
    }
    private val versionField = JBTextField("", 8).apply {
        isEnabled = false
    }
    private val projectRadio = JBRadioButton("Project")
    private val globalRadio = JBRadioButton("Global")
    private val autoEnableCheckBox = JBCheckBox(
        "Automatically enable when Apps Script environment is enabled",
        initialConfig?.autoEnable ?: true
    )

    private val fileEntries: MutableList<LibraryFileEntry> =
        initialConfig?.files?.map { it.deepCopy() }?.toMutableList() ?: mutableListOf()
    private val fileTableModel = LibraryFilesTableModel(fileEntries)
    private val fileTable = JBTable(fileTableModel)

    private val docUrlsModel = CollectionListModel(initialConfig?.docUrls?.toMutableList() ?: mutableListOf())
    private val docUrlList = JBList(docUrlsModel)

    init {
        title = if (initialConfig == null) "Import Apps Script Library" else "Edit Apps Script Library"
        val group = ButtonGroup()
        group.add(projectRadio)
        group.add(globalRadio)
        when (initialConfig?.visibility ?: LibraryVisibility.GLOBAL) {
            LibraryVisibility.PROJECT -> projectRadio.isSelected = true
            LibraryVisibility.GLOBAL -> globalRadio.isSelected = true
        }
        init()
    }

    override fun getPreferredFocusedComponent(): JComponent = nameField

    override fun createCenterPanel(): JComponent {
        val root = JPanel(GridBagLayout()).apply {
            preferredSize = Dimension(560, 520)
        }

        val gbc = GridBagConstraints().apply {
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            insets = JBUI.insets(4)
        }

        // Row 0: Name
        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0; gbc.gridwidth = 1
        root.add(JBLabel("Name:"), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0; gbc.gridwidth = 3
        root.add(nameField, gbc)

        // Row 1: Framework type + Version
        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0; gbc.gridwidth = 1
        root.add(JBLabel("Framework type:"), gbc)
        gbc.gridx = 1; gbc.weightx = 0.7
        root.add(frameworkCombo, gbc)
        gbc.gridx = 2; gbc.weightx = 0.0
        root.add(JBLabel("Version:"), gbc)
        gbc.gridx = 3; gbc.weightx = 0.3
        root.add(versionField, gbc)

        // Row 2: Visibility
        gbc.gridx = 0; gbc.gridy = 2; gbc.weightx = 0.0; gbc.gridwidth = 1
        root.add(JBLabel("Visibility:"), gbc)
        val radioPanel = JPanel(FlowLayout(FlowLayout.LEFT, 12, 0)).apply {
            add(projectRadio)
            add(globalRadio)
        }
        gbc.gridx = 1; gbc.weightx = 1.0; gbc.gridwidth = 3
        root.add(radioPanel, gbc)

        // Row 3: Auto-enable checkbox
        gbc.gridx = 0; gbc.gridy = 3; gbc.weightx = 1.0; gbc.gridwidth = 4
        root.add(autoEnableCheckBox, gbc)

        // Row 4: Files / Directories Table
        configureFilesTable()
        val filesPanel = ToolbarDecorator.createDecorator(fileTable)
            .setAddAction { button ->
                val actionGroup = DefaultActionGroup(
                    object : AnAction("Attach Files...", "Attach .d.ts or .js library files", AllIcons.Nodes.Folder) {
                        override fun actionPerformed(e: AnActionEvent) = attachFiles()
                    },
                    object : AnAction("Attach Directories...", "Attach library directories", AllIcons.Nodes.Folder) {
                        override fun actionPerformed(e: AnActionEvent) = attachDirectories()
                    }
                )
                val popup = JBPopupFactory.getInstance().createActionGroupPopup(
                    null,
                    actionGroup,
                    button.dataContext,
                    JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
                    true
                )
                popup.show(button.preferredPopupPoint)
            }
            .setRemoveAction {
                val rows = fileTable.selectedRows.sortedDescending()
                for (row in rows) {
                    if (row in fileEntries.indices) {
                        fileEntries.removeAt(row)
                    }
                }
                fileTableModel.fireTableDataChanged()
            }
            .disableUpDownActions()
            .createPanel()

        gbc.gridx = 0; gbc.gridy = 4; gbc.weightx = 1.0; gbc.weighty = 0.65; gbc.gridwidth = 4
        gbc.fill = GridBagConstraints.BOTH
        root.add(filesPanel, gbc)

        // Row 5: Documentation URLs header
        gbc.gridx = 0; gbc.gridy = 5; gbc.weightx = 1.0; gbc.weighty = 0.0; gbc.gridwidth = 4
        gbc.fill = GridBagConstraints.HORIZONTAL
        gbc.insets = JBUI.insets(10, 4, 2, 4)
        root.add(JBLabel("Documentation URLs"), gbc)

        // Row 6: Documentation URLs list
        docUrlList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val docsPanel = ToolbarDecorator.createDecorator(docUrlList)
            .setAddAction {
                val url = Messages.showInputDialog(
                    project,
                    "Enter documentation URL:",
                    "Add Documentation URL",
                    null
                )?.trim()
                if (!url.isNullOrEmpty() && !docUrlsModel.contains(url)) {
                    docUrlsModel.add(url)
                }
            }
            .setEditAction {
                val idx = docUrlList.selectedIndex
                if (idx >= 0) {
                    val current = docUrlsModel.getElementAt(idx)
                    val updated = Messages.showInputDialog(
                        project,
                        "Edit documentation URL:",
                        "Edit Documentation URL",
                        null,
                        current,
                        null
                    )?.trim()
                    if (!updated.isNullOrEmpty()) {
                        docUrlsModel.setElementAt(updated, idx)
                    }
                }
            }
            .setRemoveAction {
                val idx = docUrlList.selectedIndex
                if (idx >= 0) {
                    docUrlsModel.remove(idx)
                }
            }
            .disableUpDownActions()
            .createPanel()

        gbc.gridx = 0; gbc.gridy = 6; gbc.weightx = 1.0; gbc.weighty = 0.35; gbc.gridwidth = 4
        gbc.fill = GridBagConstraints.BOTH
        gbc.insets = JBUI.insets(2, 4, 4, 4)
        root.add(docsPanel, gbc)

        return JPanel(BorderLayout()).apply {
            add(root, BorderLayout.CENTER)
        }
    }

    private fun configureFilesTable() {
        fileTable.setShowGrid(false)
        fileTable.rowHeight = JBUI.scale(26)
        fileTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION

        val nameCol = fileTable.columnModel.getColumn(0)
        nameCol.preferredWidth = 380
        nameCol.cellRenderer = object : ColoredTableCellRenderer() {
            override fun customizeCellRenderer(
                table: JTable,
                value: Any?,
                selected: Boolean,
                hasFocus: Boolean,
                row: Int,
                column: Int
            ) {
                val entry = fileEntries.getOrNull(row) ?: return
                icon = if (entry.isDirectory) {
                    AllIcons.Nodes.Folder
                } else {
                    FileTypeManager.getInstance().getFileTypeByFileName(entry.displayName()).icon
                }
                append(entry.displayName(), SimpleTextAttributes.REGULAR_ATTRIBUTES)
                toolTipText = entry.systemPath()
            }
        }

        val typeCol = fileTable.columnModel.getColumn(1)
        typeCol.preferredWidth = 120
        typeCol.maxWidth = 150
        typeCol.cellEditor = DefaultCellEditor(ComboBox(LibraryFileType.entries.toTypedArray()))
        typeCol.cellRenderer = object : ColoredTableCellRenderer() {
            override fun customizeCellRenderer(
                table: JTable,
                value: Any?,
                selected: Boolean,
                hasFocus: Boolean,
                row: Int,
                column: Int
            ) {
                val entry = fileEntries.getOrNull(row) ?: return
                if (!entry.isDirectory) {
                    append(entry.type.displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                }
            }
        }
    }

    private fun attachFiles() {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, true)
            .withTitle("Attach Library Files")
            .withDescription("Select .d.ts, .ts, or .js library definition/source files")
        val selected = FileChooser.chooseFiles(descriptor, project, null)
        addEntries(selected.map { vf ->
            LibraryFileEntry(
                url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(vf.path)),
                type = LibraryFileType.DEBUG,
                isDirectory = false
            )
        })
    }

    private fun attachDirectories() {
        val descriptor = FileChooserDescriptor(false, true, false, false, false, true)
            .withTitle("Attach Library Directories")
            .withDescription("Select directories containing Apps Script library files")
        val selected = FileChooser.chooseFiles(descriptor, project, null)
        addEntries(selected.map { vf ->
            LibraryFileEntry(
                url = VfsUtilCore.pathToUrl(FileUtil.toSystemIndependentName(vf.path)),
                type = LibraryFileType.DEBUG,
                isDirectory = true
            )
        })
    }

    private fun addEntries(newEntries: List<LibraryFileEntry>) {
        if (newEntries.isEmpty()) return
        val existingUrls = fileEntries.map { it.url }.toMutableSet()
        for (entry in newEntries) {
            if (existingUrls.add(entry.url)) {
                fileEntries.add(entry)
            }
        }
        // Sort directories before files, matching WebStorm's Edit Library dialog
        fileEntries.sortWith(compareByDescending<LibraryFileEntry> { it.isDirectory }.thenBy { it.displayName().lowercase() })
        fileTableModel.fireTableDataChanged()
    }

    override fun doValidate(): ValidationInfo? {
        val trimmedName = nameField.text.trim()
        if (trimmedName.isEmpty()) {
            return ValidationInfo("Library name cannot be empty.", nameField)
        }
        if (trimmedName == baseTypesName) {
            return ValidationInfo("'$baseTypesName' is reserved as the base Apps Script types library.", nameField)
        }
        if (trimmedName in existingNames) {
            return ValidationInfo("A library named '$trimmedName' is already configured.", nameField)
        }
        if (fileEntries.isEmpty()) {
            return ValidationInfo("Attach at least one file or directory.", fileTable)
        }
        return null
    }

    fun getResultConfig(): AppsScriptLibraryConfig {
        if (fileTable.isEditing) {
            fileTable.cellEditor?.stopCellEditing()
        }
        return AppsScriptLibraryConfig(
            name = nameField.text.trim(),
            visibility = if (projectRadio.isSelected) LibraryVisibility.PROJECT else LibraryVisibility.GLOBAL,
            autoEnable = autoEnableCheckBox.isSelected,
            files = fileEntries.map { it.deepCopy() }.toMutableList(),
            docUrls = docUrlsModel.items.toMutableList()
        )
    }

    private class LibraryFilesTableModel(
        private val entries: MutableList<LibraryFileEntry>
    ) : AbstractTableModel() {

        override fun getRowCount(): Int = entries.size
        override fun getColumnCount(): Int = 2
        override fun getColumnName(column: Int): String = when (column) {
            0 -> "Name"
            1 -> "Type"
            else -> ""
        }

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean {
            if (columnIndex != 1) return false
            val entry = entries.getOrNull(rowIndex) ?: return false
            return !entry.isDirectory
        }

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val entry = entries[rowIndex]
            return when (columnIndex) {
                0 -> entry.displayName()
                1 -> if (entry.isDirectory) "" else entry.type
                else -> ""
            }
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            if (columnIndex == 1 && aValue is LibraryFileType) {
                entries[rowIndex].type = aValue
                fireTableCellUpdated(rowIndex, columnIndex)
            }
        }
    }
}
