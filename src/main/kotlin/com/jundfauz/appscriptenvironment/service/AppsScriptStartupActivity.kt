package com.jundfauz.appscriptenvironment.service

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService

class AppsScriptStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (project.isDisposed) return
        val envService = AppsScriptEnvironmentService.getInstance(project)
        envService.syncLibraryDeclarations()
        envService.syncEcmaScriptLibrary()
        envService.refreshStatusSnapshotNow()
        envService.syncIndentForCurrentState()
        AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
    }
}
