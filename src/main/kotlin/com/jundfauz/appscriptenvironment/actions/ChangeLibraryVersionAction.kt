package com.jundfauz.appscriptenvironment.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.SimpleListCellRenderer
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibrarySnapshots
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService
import com.jundfauz.appscriptenvironment.versions.ClaspException
import com.jundfauz.appscriptenvironment.versions.LibraryVersion
import com.jundfauz.appscriptenvironment.versions.ManifestLibrary

/** Lists the versions of a library that exist in Apps Script, and puts the chosen one in `appsscript.json`. */
class ChangeLibraryVersionAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null &&
            AppsScriptLibraryVersionService.getInstance(project).managedDependencies().isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val libraries = AppsScriptLibraryVersionService.getInstance(project).managedDependencies()
        if (libraries.size == 1) {
            chooseVersion(project, libraries.single())
            return
        }
        JBPopupFactory.getInstance().createPopupChooserBuilder(libraries)
            .setTitle("Library")
            .setRenderer(SimpleListCellRenderer.create("") { it.name })
            .setItemChosenCallback { chooseVersion(project, it) }
            .createPopup()
            .showCenteredInCurrentWindow(project)
    }

    /** One line of the list; [version] is null for HEAD. */
    private data class Choice(val version: LibraryVersion?, val text: String)

    companion object {
        fun chooseVersion(project: Project, library: ManifestLibrary) {
            object : Task.Backgroundable(project, "Reading versions of ${library.name}", false) {
                private var versions: List<LibraryVersion> = emptyList()

                override fun run(indicator: ProgressIndicator) {
                    versions = AppsScriptLibrarySnapshots.clasp.listVersions(library.scriptId)
                }

                override fun onSuccess() = showVersions(project, library, versions)

                override fun onThrowable(error: Throwable) {
                    if (error !is ClaspException) return super.onThrowable(error)
                    AppsScriptLibraryVersionService.getInstance(project).notifyProblem(
                        "Cannot list the versions of ${library.name}: ${error.message}.",
                        error.problem
                    ) { chooseVersion(project, library) }
                }
            }.queue()
        }

        private fun showVersions(project: Project, library: ManifestLibrary, versions: List<LibraryVersion>) {
            fun marks(vararg marks: String?): String =
                marks.filterNotNull().joinToString(", ").let { if (it.isEmpty()) "" else "  ($it)" }

            val head = Choice(null, "HEAD, the library's own files" + marks("current".takeIf { library.version == null }))
            val choices = listOf(head) + versions.mapIndexed { index, version ->
                val description = version.description.ifBlank { null }?.let { "  $it" }.orEmpty()
                val marks = marks(
                    "current".takeIf { version.number == library.version },
                    "latest".takeIf { index == 0 }
                )
                Choice(version, "${version.number}$description$marks")
            }
            val current = choices.firstOrNull { it.version?.number == library.version } ?: head
            JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
                .setTitle("${library.name} Version in appsscript.json")
                .setRenderer(SimpleListCellRenderer.create("") { it.text })
                .setNamerForFiltering { it.text }
                .setSelectedValue(current, true)
                .setItemChosenCallback { choice ->
                    val number = choice.version?.number
                    if (number != library.version &&
                        !AppsScriptLibraryVersionService.getInstance(project).changeVersion(library.name, number)
                    ) {
                        Messages.showErrorDialog(
                            project,
                            "The entry of ${library.name} in appsscript.json could not be changed.",
                            "Change Library Version"
                        )
                    }
                }
                .createPopup()
                .showCenteredInCurrentWindow(project)
        }
    }
}
