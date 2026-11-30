package com.internal.appsscript.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.internal.appsscript.service.AppsScriptEnvironmentService
import com.internal.appsscript.settings.AppsScriptSettingsState
import com.internal.appsscript.ui.EditAppsScriptLibraryDialog

class ImportAppsScriptLibraryAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && !project.isDisposed
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        showImportDialog(project)
    }

    companion object {
        fun showImportDialog(project: Project) {
            val settings = AppsScriptSettingsState.getInstance()
            val existingNames = settings.libraries.map { it.name }.toSet()
            val dialog = EditAppsScriptLibraryDialog(
                project = project,
                existingNames = existingNames,
                baseTypesName = settings.baseTypesLibraryName
            )
            if (dialog.showAndGet()) {
                val config = dialog.getResultConfig()
                AppsScriptEnvironmentService.getInstance(project).saveAndSyncLibrary(
                    config = config,
                    previousName = null,
                    syncActivationWithCurrentEnvironment = true
                )
            }
        }
    }
}
