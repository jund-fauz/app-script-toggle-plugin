package com.internal.appsscript.service

import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.openapi.project.Project
import com.internal.appsscript.completion.AppsScriptLibrarySymbolService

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
