package com.jundfauz.appscriptenvironment.versions

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent

/** Applies the library versions again when the project's manifest changes, also by `clasp pull` or a git checkout. */
class AppsScriptManifestListener(private val project: Project) : BulkFileListener {

    override fun after(events: List<VFileEvent>) {
        val changed = events.filter { event ->
            val name = event.path.substringAfterLast('/')
            name == AppsScriptManifest.FILE_NAME || name == AppsScriptManifest.CLASP_FILE_NAME
        }
        if (changed.isEmpty() || project.isDisposed) return
        val root = project.guessProjectDir()?.path ?: return
        if (changed.any { it.path.startsWith("$root/") }) {
            AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
        }
    }
}
