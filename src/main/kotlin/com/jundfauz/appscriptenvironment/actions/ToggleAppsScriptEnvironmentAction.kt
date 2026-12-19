package com.jundfauz.appscriptenvironment.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.ui.AppsScriptIcons

class ToggleAppsScriptEnvironmentAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        if (project == null || project.isDisposed) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        e.presentation.isEnabledAndVisible = true
        val enabled = AppsScriptEnvironmentService.getInstance(project).isEnvironmentEnabled()
        e.presentation.text = if (enabled) {
            "Disable Apps Script Environment"
        } else {
            "Enable Apps Script Environment"
        }
        e.presentation.icon = if (enabled) AppsScriptIcons.Enabled else AppsScriptIcons.Disabled
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        AppsScriptEnvironmentService.getInstance(project).toggleEnvironmentAsync()
    }
}
