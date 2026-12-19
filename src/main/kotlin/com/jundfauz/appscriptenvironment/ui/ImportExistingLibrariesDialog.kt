package com.jundfauz.appscriptenvironment.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CheckBoxList
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.webcore.libraries.ScriptingLibraryModel
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

class ImportExistingLibrariesDialog(
    project: Project,
    private val availableLibraries: List<ScriptingLibraryModel>
) : DialogWrapper(project, true) {

    private val checkBoxList = CheckBoxList<ScriptingLibraryModel>()
    private val autoEnableCheckBox = JBCheckBox(
        "Automatically enable imported libraries when Apps Script environment is enabled",
        true
    )

    init {
        title = "Import Existing WebStorm JavaScript Libraries"
        for (model in availableLibraries) {
            val levelLabel = model.libraryLevel.name.lowercase().replaceFirstChar { it.uppercase() }
            val count = model.allFileUrls.size
            checkBoxList.addItem(model, "${model.name} ($levelLabel, $count entries)", false)
        }
        init()
    }

    override fun createCenterPanel(): JComponent {
        val panel = JPanel(BorderLayout(0, 8)).apply {
            preferredSize = Dimension(460, 280)
        }
        panel.add(
            JBLabel("Select existing JavaScript libraries to manage with Apps Script Environment:"),
            BorderLayout.NORTH
        )
        panel.add(JBScrollPane(checkBoxList), BorderLayout.CENTER)
        panel.add(autoEnableCheckBox.apply { border = JBUI.Borders.emptyTop(4) }, BorderLayout.SOUTH)
        return panel
    }

    fun getSelectedLibraries(): List<ScriptingLibraryModel> =
        availableLibraries.filter { checkBoxList.isItemSelected(it) }

    fun isAutoEnableSelected(): Boolean = autoEnableCheckBox.isSelected
}
