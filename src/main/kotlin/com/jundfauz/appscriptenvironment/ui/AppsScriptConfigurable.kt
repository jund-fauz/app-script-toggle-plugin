package com.jundfauz.appscriptenvironment.ui

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import com.jundfauz.appscriptenvironment.settings.TypeCheckMode
import com.jundfauz.appscriptenvironment.typecheck.AppsScriptTypeCheckService
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

class AppsScriptConfigurable(private val project: Project) : Configurable {

    private val settings: AppsScriptSettingsState
        get() = AppsScriptSettingsState.getInstance()

    private val envService: AppsScriptEnvironmentService
        get() = AppsScriptEnvironmentService.getInstance(project)

    private val baseTypesField = JBTextField(26)
    private val baseTypesStatusLabel = JBLabel()
    private val applyTwoSpaceIndentCheckBox = JBCheckBox(
        "Set JavaScript tab spacing to 2 spaces when enabled (restore original setting when disabled)",
        true
    )
    private val typeCheckField = ComboBox(TypeCheckMode.entries.toTypedArray())
    private val envStatusLabel = JBLabel()
    private val toggleEnvButton = JButton()

    private var workingLibraries: MutableList<AppsScriptLibraryConfig> = mutableListOf()
    private val renamedMap: MutableMap<String, String> = mutableMapOf()
    private val deletedFromWebStorm: MutableSet<String> = mutableSetOf()

    private lateinit var tableModel: ManagedLibrariesTableModel
    private lateinit var table: JBTable
    private val editButton = JButton("Edit...")
    private val removeButton = JButton("Remove")

    override fun getDisplayName(): String = "Apps Script"

    override fun createComponent(): JComponent {
        workingLibraries = settings.libraries.map { it.deepCopy() }.toMutableList()
        tableModel = ManagedLibrariesTableModel(
            workingLibraries,
            envService,
            AppsScriptLibraryVersionService.getInstance(project)
        )
        table = JBTable(tableModel).apply {
            setShowGrid(false)
            rowHeight = JBUI.scale(26)
            selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
            columnModel.getColumn(0).apply {
                preferredWidth = 90
                maxWidth = 100
            }
            columnModel.getColumn(1).preferredWidth = 170
            columnModel.getColumn(2).apply {
                preferredWidth = 80
                maxWidth = 100
            }
            columnModel.getColumn(3).preferredWidth = 130
            columnModel.getColumn(4).apply {
                preferredWidth = 110
                maxWidth = 120
            }
            columnModel.getColumn(5).preferredWidth = 110
            selectionModel.addListSelectionListener { updateButtonStates() }
        }

        val root = JPanel(BorderLayout(0, 12))

        // Top section: Current Project Environment status + Base Types library
        val topPanel = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            anchor = GridBagConstraints.WEST
            insets = JBUI.insets(4)
        }

        // Row 0: Current project status
        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0; gbc.fill = GridBagConstraints.NONE
        topPanel.add(JBLabel("Current project:"), gbc)

        val envControlPanel = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply {
            add(envStatusLabel)
            add(toggleEnvButton)
        }
        toggleEnvButton.addActionListener {
            if (isModified) {
                apply()
            }
            envService.toggleEnvironment()
            refreshStatusLabels()
            tableModel.fireTableDataChanged()
        }
        gbc.gridx = 1; gbc.weightx = 1.0; gbc.fill = GridBagConstraints.HORIZONTAL
        topPanel.add(envControlPanel, gbc)

        // Row 1: Base types library name
        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0; gbc.fill = GridBagConstraints.NONE
        topPanel.add(JBLabel("Base types library:"), gbc)

        val openJsLibsButton = JButton("Open JS Libraries...").apply {
            addActionListener {
                ShowSettingsUtil.getInstance()
                    .showSettingsDialog(project, AppsScriptEnvironmentService.JS_LIBRARIES_CONFIGURABLE_ID)
                refreshStatusLabels()
            }
        }
        val baseTypesPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(baseTypesField)
            add(baseTypesStatusLabel)
            add(openJsLibsButton)
        }
        gbc.gridx = 1; gbc.weightx = 1.0; gbc.fill = GridBagConstraints.HORIZONTAL
        topPanel.add(baseTypesPanel, gbc)

        // Row 2: 2-space tab spacing option
        gbc.gridx = 0; gbc.gridy = 2; gbc.gridwidth = 2; gbc.weightx = 1.0; gbc.fill = GridBagConstraints.HORIZONTAL
        topPanel.add(applyTwoSpaceIndentCheckBox, gbc)

        // Row 3: clasp, which library versions depend on
        gbc.gridx = 0; gbc.gridy = 3; gbc.gridwidth = 1; gbc.weightx = 0.0; gbc.fill = GridBagConstraints.NONE
        topPanel.add(JBLabel("Library versions:"), gbc)
        val claspPanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            add(JBLabel("Taken from appsscript.json, downloaded with clasp"))
            add(JButton("Set Up clasp...").apply { addActionListener { ClaspSetupDialog(project).show() } })
        }
        gbc.gridx = 1; gbc.weightx = 1.0; gbc.fill = GridBagConstraints.HORIZONTAL
        topPanel.add(claspPanel, gbc)

        // Row 4: type checking
        gbc.gridx = 0; gbc.gridy = 4; gbc.weightx = 0.0; gbc.fill = GridBagConstraints.NONE
        topPanel.add(JBLabel("TypeScript type checking:"), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        topPanel.add(typeCheckField, gbc)

        root.add(topPanel, BorderLayout.NORTH)

        // Center section: Managed Libraries table + side buttons
        val centerPanel = JPanel(BorderLayout(8, 6))
        centerPanel.add(
            JBLabel("Managed Apps Script Libraries (checked = auto-enable when Apps Script environment is enabled):"),
            BorderLayout.NORTH
        )
        centerPanel.add(JBScrollPane(table), BorderLayout.CENTER)

        val addButton = JButton("Add / Import...").apply {
            addActionListener { onAddLibrary() }
        }
        editButton.addActionListener { onEditLibrary() }
        val importExistingButton = JButton("Import Existing...").apply {
            addActionListener { onImportExisting() }
        }
        removeButton.addActionListener { onRemoveLibrary() }

        val buttonColumn = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val buttons = listOf(addButton, editButton, importExistingButton, removeButton)
            val maxW = buttons.maxOf { it.preferredSize.width }.coerceAtLeast(130)
            for (btn in buttons) {
                btn.maximumSize = Dimension(maxW, btn.preferredSize.height)
                btn.preferredSize = Dimension(maxW, btn.preferredSize.height)
                btn.alignmentX = 0.5f
                add(btn)
                add(Box.createVerticalStrut(6))
            }
            add(Box.createVerticalGlue())
        }
        centerPanel.add(buttonColumn, BorderLayout.EAST)
        root.add(centerPanel, BorderLayout.CENTER)

        reset()
        return root
    }

    private fun onAddLibrary() {
        val existingNames = workingLibraries.map { it.name }.toSet()
        val dialog = EditAppsScriptLibraryDialog(
            project = project,
            existingNames = existingNames,
            baseTypesName = baseTypesField.text.trim().ifBlank { AppsScriptSettingsState.DEFAULT_BASE_TYPES_LIBRARY }
        )
        if (dialog.showAndGet()) {
            workingLibraries.add(dialog.getResultConfig())
            tableModel.fireTableDataChanged()
            table.setRowSelectionInterval(workingLibraries.lastIndex, workingLibraries.lastIndex)
            updateButtonStates()
        }
    }

    private fun onEditLibrary() {
        val row = table.selectedRow
        if (row !in workingLibraries.indices) return
        val current = workingLibraries[row]
        val otherNames = workingLibraries.filterIndexed { index, _ -> index != row }.map { it.name }.toSet()
        val dialog = EditAppsScriptLibraryDialog(
            project = project,
            existingNames = otherNames,
            baseTypesName = baseTypesField.text.trim().ifBlank { AppsScriptSettingsState.DEFAULT_BASE_TYPES_LIBRARY },
            initialConfig = current
        )
        if (dialog.showAndGet()) {
            val updated = dialog.getResultConfig()
            if (current.name != updated.name) {
                val originalName = renamedMap.remove(current.name) ?: current.name
                renamedMap[updated.name] = originalName
            }
            workingLibraries[row] = updated
            tableModel.fireTableDataChanged()
            table.setRowSelectionInterval(row, row)
        }
    }

    private fun onImportExisting() {
        val existingWorkingNames = workingLibraries.map { it.name }.toSet()
        val candidates = envService.getUnmanagedExistingJsLibraries()
            .filter { it.name !in existingWorkingNames }
        if (candidates.isEmpty()) {
            Messages.showInfoMessage(
                project,
                "No unmanaged custom JavaScript libraries were found in WebStorm.",
                "Import Existing Libraries"
            )
            return
        }
        val dialog = ImportExistingLibrariesDialog(project, candidates)
        if (dialog.showAndGet()) {
            val selected = dialog.getSelectedLibraries()
            val autoEnable = dialog.isAutoEnableSelected()
            for (model in selected) {
                workingLibraries.add(envService.createConfigFromExistingModel(model, autoEnable))
            }
            tableModel.fireTableDataChanged()
            updateButtonStates()
        }
    }

    private fun onRemoveLibrary() {
        val row = table.selectedRow
        if (row !in workingLibraries.indices) return
        val lib = workingLibraries[row]
        val choice = Messages.showYesNoCancelDialog(
            project,
            "Remove '${lib.name}' from Apps Script Environment?\n\nClick 'Yes' to also delete it from WebStorm's JavaScript Libraries table, or 'No' to only unmanage it.",
            "Remove Apps Script Library",
            "Remove & Delete from WebStorm",
            "Only Unmanage",
            "Cancel",
            Messages.getQuestionIcon()
        )
        when (choice) {
            Messages.YES -> {
                deletedFromWebStorm.add(renamedMap.remove(lib.name) ?: lib.name)
                workingLibraries.removeAt(row)
                tableModel.fireTableDataChanged()
                updateButtonStates()
            }
            Messages.NO -> {
                renamedMap.remove(lib.name)
                workingLibraries.removeAt(row)
                tableModel.fireTableDataChanged()
                updateButtonStates()
            }
        }
    }

    private fun refreshStatusLabels() {
        val enabled = envService.isEnvironmentEnabled()
        if (enabled) {
            val count = envService.getActiveLibraryNames().size
            envStatusLabel.text = "Enabled ($count active)"
            envStatusLabel.foreground = JBColor(0x2E7D32, 0x66BB6A)
            toggleEnvButton.text = "Disable Environment"
        } else {
            envStatusLabel.text = "Disabled"
            envStatusLabel.foreground = JBColor.GRAY
            toggleEnvButton.text = "Enable Environment"
        }

        val installed = envService.isBaseTypesInstalled()
        if (installed) {
            baseTypesStatusLabel.text = "Installed"
            baseTypesStatusLabel.foreground = JBColor(0x2E7D32, 0x66BB6A)
        } else {
            baseTypesStatusLabel.text = "Not found in JS Libraries"
            baseTypesStatusLabel.foreground = JBColor(0xC62828, 0xEF5350)
        }
    }

    private fun updateButtonStates() {
        val hasSelection = table.selectedRow in workingLibraries.indices
        editButton.isEnabled = hasSelection
        removeButton.isEnabled = hasSelection
    }

    override fun isModified(): Boolean {
        val currentBase = baseTypesField.text.trim().ifBlank { AppsScriptSettingsState.DEFAULT_BASE_TYPES_LIBRARY }
        if (currentBase != settings.baseTypesLibraryName) return true
        if (applyTwoSpaceIndentCheckBox.isSelected != settings.applyTwoSpaceIndent) return true
        if (typeCheckField.selectedItem != settings.typeCheckMode) return true
        return workingLibraries != settings.libraries
    }

    override fun apply() {
        val previousNames = settings.libraries.map { it.name }.toSet()
        val newNames = workingLibraries.map { it.name }.toSet()
        val renamedOrigins = renamedMap.values.toSet()

        settings.baseTypesLibraryName = baseTypesField.text.trim()
        settings.applyTwoSpaceIndent = applyTwoSpaceIndentCheckBox.isSelected
        val typeCheckMode = typeCheckField.selectedItem as TypeCheckMode
        if (typeCheckMode != settings.typeCheckMode) {
            settings.typeCheckMode = typeCheckMode
            AppsScriptTypeCheckService.restartAll()
        }

        // Remove deleted libraries first
        val removed = previousNames - newNames - renamedOrigins
        for (removedName in removed) {
            envService.removeManagedLibrary(
                libraryName = removedName,
                deleteFromWebStorm = removedName in deletedFromWebStorm
            )
        }

        // Save/sync added & edited libraries
        for (lib in workingLibraries) {
            val previousName = renamedMap[lib.name]
            envService.saveAndSyncLibrary(
                config = lib,
                previousName = previousName,
                syncActivationWithCurrentEnvironment = false
            )
        }

        // Keep exact table order in persisted state
        settings.libraries.clear()
        settings.libraries.addAll(workingLibraries.map { it.deepCopy() })

        envService.syncIndentForCurrentState()

        renamedMap.clear()
        deletedFromWebStorm.clear()
        refreshStatusLabels()
        tableModel.fireTableDataChanged()
    }

    override fun reset() {
        baseTypesField.text = settings.baseTypesLibraryName
        applyTwoSpaceIndentCheckBox.isSelected = settings.applyTwoSpaceIndent
        typeCheckField.selectedItem = settings.typeCheckMode
        workingLibraries.clear()
        workingLibraries.addAll(settings.libraries.map { it.deepCopy() })
        renamedMap.clear()
        deletedFromWebStorm.clear()
        tableModel.fireTableDataChanged()
        refreshStatusLabels()
        updateButtonStates()
    }

    private class ManagedLibrariesTableModel(
        private val libraries: MutableList<AppsScriptLibraryConfig>,
        private val envService: AppsScriptEnvironmentService,
        private val versionService: AppsScriptLibraryVersionService
    ) : AbstractTableModel() {

        override fun getRowCount(): Int = libraries.size
        override fun getColumnCount(): Int = 6

        override fun getColumnName(column: Int): String = when (column) {
            0 -> "Auto-Enable"
            1 -> "Name"
            2 -> "Visibility"
            3 -> "Files"
            4 -> "Active in Project"
            5 -> "Version in Project"
            else -> ""
        }

        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            0 -> Boolean::class.javaObjectType
            else -> String::class.java
        }

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = columnIndex == 0

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val lib = libraries[rowIndex]
            return when (columnIndex) {
                0 -> lib.autoEnable
                1 -> lib.name
                2 -> if (lib.visibility == LibraryVisibility.GLOBAL) "Global" else "Project"
                3 -> {
                    val dirs = lib.files.count { it.isDirectory }
                    val files = lib.files.size - dirs
                    buildList {
                        if (dirs > 0) add("$dirs dir${if (dirs == 1) "" else "s"}")
                        if (files > 0) add("$files file${if (files == 1) "" else "s"}")
                    }.joinToString(", ").ifEmpty { "Empty" }
                }
                4 -> if (envService.isLibraryActive(lib.name)) "Active" else "Inactive"
                5 -> versionService.versionText(lib.name) ?: "Own files"
                else -> ""
            }
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            if (columnIndex == 0 && aValue is Boolean) {
                libraries[rowIndex].autoEnable = aValue
                fireTableCellUpdated(rowIndex, columnIndex)
            }
        }
    }
}
