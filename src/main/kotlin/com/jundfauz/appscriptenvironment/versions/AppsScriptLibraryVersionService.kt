package com.jundfauz.appscriptenvironment.versions

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryPin
import com.jundfauz.appscriptenvironment.ui.ClaspSetupDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the managed libraries of the project on the versions its `appsscript.json` names, so completion, types, and
 * inspections match the code Apps Script runs. A library on HEAD, or not in the manifest, uses its own files.
 */
@Service(Service.Level.PROJECT)
class AppsScriptLibraryVersionService(private val project: Project, scope: CoroutineScope) {

    private val requests = Channel<Unit>(Channel.CONFLATED)

    /**
     * Runs one refresh at a time. Without it a refresh of the background queue that read the manifest before a change
     * could apply its versions after a refresh that already applied the change.
     */
    private val refreshLock = Mutex()

    @Volatile
    private var manifestLibraries: List<ManifestLibrary> = emptyList()

    /** The failures already shown, so the same one is not reported on every change of the manifest. */
    private var reportedFailures: Set<String> = emptySet()

    init {
        scope.launch(Dispatchers.IO) {
            for (request in requests) {
                try {
                    refresh()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LOG.warn("Cannot update the Apps Script library versions", e)
                }
            }
        }
    }

    /** Applies the versions of the manifest in the background, downloading the missing ones. */
    fun refreshAsync() {
        requests.trySend(Unit)
    }

    suspend fun refresh() = refreshLock.withLock { refreshNow() }

    private suspend fun refreshNow() {
        val dependencies = ReadAction.compute<List<ManifestLibrary>, RuntimeException> { readManifest() }
        manifestLibraries = dependencies
        val environment = AppsScriptEnvironmentService.getInstance(project)
        val wanted = managedDependencies().filter { it.version != null }
        val enabled = ReadAction.compute<Boolean, RuntimeException> {
            !project.isDisposed && environment.isEnvironmentEnabled()
        }

        val failures = mutableMapOf<ManifestLibrary, ClaspException>()
        if (enabled) {
            for (library in wanted) {
                val version = library.version ?: continue
                if (AppsScriptLibrarySnapshots.isDownloaded(library.scriptId, version)) continue
                try {
                    withBackgroundProgress(project, "Downloading ${library.name} v$version", cancellable = false) {
                        AppsScriptLibrarySnapshots.download(library.scriptId, version)
                    }
                } catch (e: ClaspException) {
                    failures[library] = e
                }
            }
        }

        val pins = wanted.mapNotNull { library ->
            val version = library.version ?: return@mapNotNull null
            if (!AppsScriptLibrarySnapshots.isDownloaded(library.scriptId, version)) return@mapNotNull null
            AppsScriptLibrarySnapshots.refreshFiles(library.scriptId, version)
            LibraryPin(library.name, library.scriptId, version)
        }
        environment.applyLibraryPins(pins)
        environment.refreshStatusBar()
        reportFailures(failures)
    }

    /** The managed libraries that the manifest lists. */
    fun managedDependencies(): List<ManifestLibrary> {
        val managed = AppsScriptSettingsState.getInstance().libraries.map { it.name }.toSet()
        return manifestLibraries.filter { it.name in managed }.distinctBy { it.name }
    }

    /** The version of the library in this project for display, or null when the manifest does not list it. */
    fun versionText(libraryName: String): String? {
        val library = manifestLibraries.firstOrNull { it.name == libraryName } ?: return null
        val version = library.version ?: return "HEAD"
        val pinned = AppsScriptEnvironmentService.getInstance(project).pinOf(libraryName)?.version
        return if (pinned == version) "v$version" else "v$version, not loaded"
    }

    /** Puts [libraryName] on [version] (null for HEAD) in the manifest, as one undoable change. False if it cannot. */
    fun changeVersion(libraryName: String, version: Int?): Boolean {
        val file = AppsScriptManifest.findFile(project) ?: return false
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(file) ?: return false
        val text = AppsScriptManifest.withVersion(document.text, libraryName, version) ?: return false
        WriteCommandAction.runWriteCommandAction(project, "Change $libraryName Version", null, {
            document.setText(text)
        })
        if (documents.isDocumentUnsaved(document)) documents.saveDocument(document)
        refreshAsync()
        return true
    }

    fun notifyProblem(content: String, problem: ClaspProblem, retry: (() -> Unit)?) {
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup(AppsScriptEnvironmentService.NOTIFICATION_GROUP_ID)
            .createNotification("Apps Script library versions", content, NotificationType.WARNING)
        if (problem.needsSetup) {
            notification.addAction(NotificationAction.createSimpleExpiring("Set up clasp...") {
                ClaspSetupDialog(project).show()
            })
        }
        if (retry != null) notification.addAction(NotificationAction.createSimpleExpiring("Retry") { retry() })
        notification.notify(project)
    }

    private fun readManifest(): List<ManifestLibrary> {
        if (project.isDisposed) return emptyList()
        val file = AppsScriptManifest.findFile(project) ?: return emptyList()
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return emptyList()
        return AppsScriptManifest.parseLibraries(document.text)
    }

    private fun reportFailures(failures: Map<ManifestLibrary, ClaspException>) {
        val messages = failures.map { (library, failure) ->
            "${library.name} v${library.version}: ${failure.message}"
        }
        val isNew = messages.any { it !in reportedFailures }
        reportedFailures = messages.toSet()
        if (!isNew) return
        ApplicationManager.getApplication().invokeLater({
            notifyProblem(
                "${messages.joinToString("; ")}. The library's own files are used instead, which may differ from " +
                    "the version Apps Script runs.",
                failures.values.first().problem
            ) {
                reportedFailures = emptySet()
                refreshAsync()
            }
        }, project.disposed)
    }

    companion object {
        private val LOG = logger<AppsScriptLibraryVersionService>()

        @JvmStatic
        fun getInstance(project: Project): AppsScriptLibraryVersionService =
            project.getService(AppsScriptLibraryVersionService::class.java)
    }
}
