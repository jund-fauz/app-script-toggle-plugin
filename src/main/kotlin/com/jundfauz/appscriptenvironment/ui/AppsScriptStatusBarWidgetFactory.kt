package com.jundfauz.appscriptenvironment.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.jundfauz.appscriptenvironment.actions.ChangeLibraryVersionAction
import com.jundfauz.appscriptenvironment.actions.ImportAppsScriptLibraryAction
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService
import javax.swing.Icon

class AppsScriptStatusBarWidgetFactory : StatusBarWidgetFactory {

    override fun getId(): String = WIDGET_ID

    override fun getDisplayName(): String = "Apps Script Environment"

    override fun isAvailable(project: Project): Boolean = !project.isDefault

    override fun createWidget(project: Project): StatusBarWidget = AppsScriptStatusBarWidget(project)

    companion object {
        const val WIDGET_ID = "AppsScriptEnvironmentStatusBarWidget"
    }
}

private class AppsScriptStatusBarWidget(
    private val project: Project
) : StatusBarWidget, StatusBarWidget.MultipleTextValuesPresentation {

    private var statusBar: StatusBar? = null

    private val envService: AppsScriptEnvironmentService
        get() = AppsScriptEnvironmentService.getInstance(project)

    private val versionService: AppsScriptLibraryVersionService
        get() = AppsScriptLibraryVersionService.getInstance(project)

    private val settings: AppsScriptSettingsState
        get() = AppsScriptSettingsState.getInstance()

    override fun ID(): String = AppsScriptStatusBarWidgetFactory.WIDGET_ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
    }

    override fun dispose() {
        statusBar = null
    }

    override fun getSelectedValue(): String {
        if (project.isDisposed) return "GAS: OFF"
        val status = envService.getCachedStatus()
        if (!status.enabled) return "GAS: OFF"
        val activeCount = status.activeLibraries.size
        return if (activeCount > 1) "GAS: ON ($activeCount)" else "GAS: ON"
    }

    override fun getIcon(): Icon {
        if (project.isDisposed) return AppsScriptIcons.Disabled
        return if (envService.getCachedStatus().enabled) AppsScriptIcons.Enabled else AppsScriptIcons.Disabled
    }

    override fun getTooltipText(): String {
        if (project.isDisposed) return "Apps Script Environment"
        val active = envService.getCachedStatus().activeLibraries
        return if (active.isEmpty()) {
            "Apps Script Environment: Disabled (click to manage)"
        } else {
            "Apps Script Environment: Enabled\nActive: ${active.joinToString(", ") { envService.libraryLabel(it) }}"
        }
    }

    override fun getPopup(): ListPopup {
        val group = DefaultActionGroup()
        val status = envService.getCachedStatus()
        val enabled = status.enabled

        group.add(object : AnAction(
            if (enabled) "Disable Apps Script Environment" else "Enable Apps Script Environment",
            null,
            if (enabled) AppsScriptIcons.Disabled else AppsScriptIcons.Enabled
        ) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
            override fun actionPerformed(e: AnActionEvent) {
                if (enabled) envService.disableEnvironment() else envService.enableEnvironment()
            }
        })

        val managedLibraries = settings.libraries
        group.add(Separator.create("Libraries"))

        val baseName = settings.baseTypesLibraryName
        group.add(object : ToggleAction("$baseName [base]") {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
            override fun isSelected(e: AnActionEvent): Boolean = envService.isLibraryActive(baseName)
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                envService.setLibraryActive(baseName, state)
            }
        })

        for (lib in managedLibraries) {
            val libName = lib.name
            val version = versionService.versionText(libName)?.let { " ($it)" }.orEmpty()
            val suffix = version + if (lib.autoEnable) " [auto]" else ""
            group.add(object : ToggleAction("$libName$suffix") {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun isSelected(e: AnActionEvent): Boolean = envService.isLibraryActive(libName)
                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    envService.setLibraryActive(libName, state)
                }
            })
        }

        val versioned = versionService.managedDependencies()
        if (versioned.isNotEmpty()) group.add(Separator.create("Versions"))
        for (library in versioned) {
            group.add(object : AnAction("Change ${library.name} Version...") {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun actionPerformed(e: AnActionEvent) {
                    ChangeLibraryVersionAction.chooseVersion(project, library)
                }
            })
        }

        group.add(Separator.create())

        group.add(object : AnAction("Import Apps Script Library...", null, AllIcons.General.Add) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) {
                ImportAppsScriptLibraryAction.showImportDialog(project)
            }
        })

        group.add(object : AnAction("Configure Apps Script Environment...", null, AllIcons.General.Settings) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, AppsScriptConfigurable::class.java)
            }
        })

        val dataContext = statusBar?.component?.let { DataManager.getInstance().getDataContext(it) }
            ?: DataManager.getInstance().dataContextFromFocusAsync.blockingGet(200)
            ?: com.intellij.openapi.actionSystem.DataContext.EMPTY_CONTEXT

        return JBPopupFactory.getInstance().createActionGroupPopup(
            "Apps Script Environment",
            group,
            dataContext,
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            false
        )
    }
}
