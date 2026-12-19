package com.jundfauz.appscriptenvironment.service

import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.openapi.project.Project
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService

class AppsScriptLibraryChangeListener(
    private val project: Project
) : JSLibraryManager.JSLibraryManagerChangeListener {

    override fun onChange() {
        if (!project.isDisposed) {
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
            AppsScriptEnvironmentService.getInstance(project).refreshStatusSnapshotAsync()
        }
    }
}
