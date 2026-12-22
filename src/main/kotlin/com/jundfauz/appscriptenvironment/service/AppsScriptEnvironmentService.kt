package com.jundfauz.appscriptenvironment.service

import com.intellij.application.options.CodeStyle
import com.intellij.lang.javascript.JavascriptLanguage
import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.lang.javascript.library.JSLibraryMappings
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import java.util.concurrent.atomic.AtomicBoolean
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.psi.PsiManager
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.util.FileContentUtilCore
import com.intellij.webcore.libraries.ScriptingLibraryModel
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptProjectState
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryPin
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import com.jundfauz.appscriptenvironment.ui.AppsScriptStatusBarWidgetFactory
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibrarySnapshots
import com.jundfauz.appscriptenvironment.versions.AppsScriptLibraryVersionService
import java.io.File

data class EnvironmentActionResult(
    val enabled: Boolean,
    val activatedLibraries: List<String> = emptyList(),
    val deactivatedLibraries: List<String> = emptyList(),
    val missingBaseTypesLibrary: String? = null,
    val indentUpdated: Boolean = false
)

data class EnvironmentStatusSnapshot(
    val initialized: Boolean = false,
    val enabled: Boolean = false,
    val activeLibraries: List<String> = emptyList()
)

@Service(Service.Level.PROJECT)
class AppsScriptEnvironmentService(private val project: Project) {

    @Volatile
    private var cachedStatus: EnvironmentStatusSnapshot = EnvironmentStatusSnapshot()

    private val refreshInProgress = AtomicBoolean(false)

    private val settings: AppsScriptSettingsState
        get() = AppsScriptSettingsState.getInstance()

    private val projectState: AppsScriptProjectState
        get() = AppsScriptProjectState.getInstance(project)

    private val libraryManager: JSLibraryManager
        get() = JSLibraryManager.getInstance(project)

    private val libraryMappings: JSLibraryMappings
        get() = JSLibraryMappings.getInstance(project)

    fun isBaseTypesInstalled(): Boolean =
        libraryManager.getLibraryByName(settings.baseTypesLibraryName) != null

    fun isBaseTypesActive(): Boolean =
        libraryMappings.isAssociatedWithProject(settings.baseTypesLibraryName)

    /** Whether the project uses the library, with its own files or with one of its versions. */
    fun isLibraryActive(libraryName: String): Boolean =
        libraryMappings.isAssociatedWithProject(libraryName) ||
            pinOf(libraryName)?.let { libraryMappings.isAssociatedWithProject(it.modelName) } == true

    fun isEnvironmentEnabled(): Boolean {
        if (isBaseTypesActive()) return true
        return settings.libraries.any { isLibraryActive(it.name) }
    }

    /** The version of the library this project uses, or null when it uses the library's own files. */
    fun pinOf(libraryName: String): LibraryPin? =
        projectState.state.libraryPins.firstOrNull { it.library == libraryName }

    /** [config] with the files this project uses: those of the pinned version, or its own. */
    fun effectiveConfig(config: AppsScriptLibraryConfig): AppsScriptLibraryConfig {
        val pin = pinOf(config.name) ?: return config
        val snapshot = LibraryFileEntry(
            url = AppsScriptLibrarySnapshots.url(pin.scriptId, pin.version),
            type = LibraryFileType.DEBUG,
            isDirectory = true
        )
        return config.copy(files = (listOf(snapshot) + declarationFiles(config)).toMutableList())
    }

    /**
     * The `.d.ts` files next to the library's own code. Apps Script does not store them, so no version has them, while
     * they declare types the library's users need.
     */
    private fun declarationFiles(config: AppsScriptLibraryConfig): List<LibraryFileEntry> {
        val vfs = VirtualFileManager.getInstance()
        return config.files.mapNotNull { vfs.findFileByUrl(it.url) }
            .flatMap { if (it.isDirectory) it.children.toList() else listOf(it) }
            .filter { !it.isDirectory && it.name.endsWith(".d.ts") }
            .distinct()
            .map { LibraryFileEntry(url = it.url, type = LibraryFileType.DEBUG, isDirectory = false) }
    }

    /**
     * Makes the project use the versions in [pins], and the own files of every other library. The versions must be
     * downloaded.
     */
    fun applyLibraryPins(pins: List<LibraryPin>) {
        if (project.isDisposed) return
        // Written before taking the read lock: finding a new file refreshes the VFS, which may not run under it.
        settings.libraries.forEach { AppsScriptLibraryDeclarations.ensureDeclarationUrl(it.name) }
        val upToDate = ReadAction.compute<Boolean, RuntimeException> {
            project.isDisposed || (projectState.state.libraryPins == pins && settings.libraries.all(::isPinApplied))
        }
        if (upToDate) return
        runWriteOnEdt {
            if (project.isDisposed) return@runWriteOnEdt
            // Read with the previous pins, before they are replaced.
            val active = settings.libraries.filter { associatedModelNames(it.name).isNotEmpty() }
            projectState.state.libraryPins = pins.toMutableList()
            if (active.isEmpty()) return@runWriteOnEdt
            active.forEach(::ensureLibraryModelInternal)
            libraryMappings.updateAssociations { active.forEach(::associateLibraryInternal) }
            commitLibraryChanges()
            updateCachedStatusFromCurrentStateInternal()
        }
        refreshStatusBar()
    }

    private fun isPinApplied(config: AppsScriptLibraryConfig): Boolean {
        val associated = associatedModelNames(config.name)
        if (associated.isEmpty()) return true
        val pin = pinOf(config.name) ?: return associated == setOf(config.name)
        val model = libraryManager.getLibraryByName(pin.modelName)
        return associated == setOf(pin.modelName) && model != null &&
            model.sourceFileUrls.toList() == sourceUrlsOf(effectiveConfig(config))
    }

    /** The JavaScript libraries holding a version of [libraryName], which the plugin created. */
    private fun versionModels(libraryName: String): List<ScriptingLibraryModel> =
        libraryManager.allLibraries.filter { model ->
            model.name.substringBeforeLast('@', "") == libraryName && isVersionModel(model)
        }

    private fun isVersionModel(model: ScriptingLibraryModel): Boolean =
        model.sourceFileUrls.any(AppsScriptLibrarySnapshots::isSnapshotUrl)

    private fun associatedModelNames(libraryName: String): Set<String> =
        (listOf(libraryName) + listOfNotNull(pinOf(libraryName)?.modelName) + versionModels(libraryName).map { it.name })
            .filterTo(LinkedHashSet()) { libraryMappings.isAssociatedWithProject(it) }

    /** Creates the JavaScript library this project uses for [config] when it is missing, or its version is outdated. */
    private fun ensureLibraryModelInternal(config: AppsScriptLibraryConfig) {
        val pin = pinOf(config.name)
        if (pin != null) {
            syncVersionModelInternal(config, pin)
        } else if (libraryManager.getLibraryByName(config.name) == null) {
            syncLibraryModelInternal(config, previousName = null)
        }
    }

    private fun syncVersionModelInternal(config: AppsScriptLibraryConfig, pin: LibraryPin) {
        val urls = sourceUrlsOf(effectiveConfig(config))
        val existing = libraryManager.getLibraryByName(pin.modelName)
        if (existing != null) {
            if (existing.sourceFileUrls.toList() == urls) return
            existing.setSourceFileUrls(urls)
            libraryManager.scriptingLibraryTable.invalidateCache()
            return
        }
        val created = libraryManager.createLibrary(
            pin.modelName,
            VirtualFile.EMPTY_ARRAY,
            VirtualFile.EMPTY_ARRAY,
            config.docUrls.toTypedArray(),
            ScriptingLibraryModel.LibraryLevel.GLOBAL,
            false
        )
        created.setSourceFileUrls(urls)
        created.frameworkDescriptor = null
    }

    /** Uses the pinned version of [config] or its own files, and nothing else of it. Inside `updateAssociations`. */
    private fun associateLibraryInternal(config: AppsScriptLibraryConfig): Boolean {
        val target = pinOf(config.name)?.modelName ?: config.name
        if (libraryManager.getLibraryByName(target) == null) return false
        for (name in associatedModelNames(config.name) - target) {
            libraryMappings.disassociateWithProject(name)
        }
        libraryMappings.associateWithProject(target)
        return true
    }

    private fun disassociateLibraryInternal(libraryName: String): Boolean {
        val names = associatedModelNames(libraryName)
        names.forEach { libraryMappings.disassociateWithProject(it) }
        return names.isNotEmpty()
    }

    private fun removeVersionModelsInternal(libraryName: String) {
        versionModels(libraryName).forEach { libraryManager.removeLibrary(it) }
        projectState.state.libraryPins = projectState.state.libraryPins
            .filterTo(mutableListOf()) { it.library != libraryName }
    }

    private fun sourceUrlsOf(config: AppsScriptLibraryConfig): List<String> =
        config.sourceFileUrls() + listOfNotNull(AppsScriptLibraryDeclarations.ensureDeclarationUrl(config.name))

    /** The library's name with the version this project uses, such as `MASTER v57`. */
    fun libraryLabel(libraryName: String): String =
        pinOf(libraryName)?.let { "$libraryName v${it.version}" } ?: libraryName

    fun getCachedStatus(): EnvironmentStatusSnapshot {
        val current = cachedStatus
        if (!current.initialized) {
            refreshStatusSnapshotAsync()
        }
        return current
    }

    fun refreshStatusSnapshotNow(): EnvironmentStatusSnapshot {
        if (project.isDisposed) return cachedStatus
        val active = ReadAction.compute<List<String>, RuntimeException> {
            if (project.isDisposed) emptyList() else getActiveLibraryNames()
        }
        val snapshot = EnvironmentStatusSnapshot(
            initialized = true,
            enabled = active.isNotEmpty(),
            activeLibraries = active
        )
        cachedStatus = snapshot
        refreshStatusBar()
        return snapshot
    }

    fun refreshStatusSnapshotAsync() {
        if (project.isDisposed) return
        if (!refreshInProgress.compareAndSet(false, true)) return
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                if (!project.isDisposed) {
                    refreshStatusSnapshotNow()
                }
            } finally {
                refreshInProgress.set(false)
            }
        }
    }

    private fun updateCachedStatusFromCurrentStateInternal() {
        val active = getActiveLibraryNames()
        cachedStatus = EnvironmentStatusSnapshot(
            initialized = true,
            enabled = active.isNotEmpty(),
            activeLibraries = active
        )
    }

    fun getActiveLibraryNames(): List<String> {
        val active = mutableListOf<String>()
        val baseName = settings.baseTypesLibraryName
        if (libraryMappings.isAssociatedWithProject(baseName)) {
            active.add(baseName)
        }
        for (lib in settings.libraries) {
            if (isLibraryActive(lib.name)) {
                active.add(lib.name)
            }
        }
        return active
    }

    fun enableEnvironment(): EnvironmentActionResult {
        val baseName = settings.baseTypesLibraryName
        val autoEnableLibs = settings.libraries.filter { it.autoEnable }
        val activated = mutableListOf<String>()
        var missingBase: String? = null
        var indentApplied = false
        val ecmaScriptUrls = AppsScriptEcmaScriptLibrary.libraryFileUrls()

        runWriteOnEdt {
            val ecmaScriptAvailable = syncEcmaScriptLibraryInternal(ecmaScriptUrls)
            val baseModel = libraryManager.getLibraryByName(baseName)
            if (baseModel == null) {
                missingBase = baseName
            }

            // Ensure every auto-enable managed library exists in WebStorm's JS library table
            autoEnableLibs.forEach(::ensureLibraryModelInternal)

            libraryMappings.updateAssociations {
                if (ecmaScriptAvailable) {
                    libraryMappings.associateWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)
                }
                if (baseModel != null) {
                    libraryMappings.associateWithProject(baseName)
                    activated.add(baseName)
                }
                for (lib in autoEnableLibs) {
                    if (associateLibraryInternal(lib)) {
                        activated.add(libraryLabel(lib.name))
                    }
                }
            }

            commitLibraryChanges()

            if (settings.applyTwoSpaceIndent) {
                applyAppsScriptTabSpacingInternal()
                indentApplied = true
            }
            updateCachedStatusFromCurrentStateInternal()
        }

        refreshStatusBar()
        val result = EnvironmentActionResult(
            enabled = true,
            activatedLibraries = activated,
            missingBaseTypesLibrary = missingBase,
            indentUpdated = indentApplied
        )
        notifyResult(result)
        AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
        return result
    }

    fun disableEnvironment(): EnvironmentActionResult {
        val baseName = settings.baseTypesLibraryName
        val managedNames = settings.libraries.map { it.name }
        val deactivated = mutableListOf<String>()
        var indentRestored = false

        runWriteOnEdt {
            libraryMappings.updateAssociations {
                libraryMappings.disassociateWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)
                if (libraryMappings.isAssociatedWithProject(baseName)) {
                    libraryMappings.disassociateWithProject(baseName)
                    deactivated.add(baseName)
                }
                for (name in managedNames) {
                    if (disassociateLibraryInternal(name)) {
                        deactivated.add(name)
                    }
                }
            }
            commitLibraryChanges()

            indentRestored = restoreOriginalTabSpacingInternal()
            updateCachedStatusFromCurrentStateInternal()
        }

        refreshStatusBar()
        val result = EnvironmentActionResult(
            enabled = false,
            deactivatedLibraries = deactivated,
            indentUpdated = indentRestored
        )
        notifyResult(result)
        return result
    }

    fun toggleEnvironment(): EnvironmentActionResult {
        val currentlyEnabled = if (ApplicationManager.getApplication().isDispatchThread && cachedStatus.initialized) {
            cachedStatus.enabled
        } else {
            isEnvironmentEnabled()
        }
        return if (currentlyEnabled) disableEnvironment() else enableEnvironment()
    }

    fun toggleEnvironmentAsync() {
        if (project.isDisposed) return
        val current = cachedStatus
        if (current.initialized) {
            if (current.enabled) disableEnvironment() else enableEnvironment()
            return
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed) return@executeOnPooledThread
            val snapshot = refreshStatusSnapshotNow()
            if (snapshot.enabled) disableEnvironment() else enableEnvironment()
        }
    }

    fun setLibraryActive(libraryName: String, active: Boolean) {
        val config = settings.findLibrary(libraryName)
        runWriteOnEdt {
            if (active && config != null) {
                ensureLibraryModelInternal(config)
            }
            libraryMappings.updateAssociations {
                if (config != null) {
                    if (active) associateLibraryInternal(config) else disassociateLibraryInternal(libraryName)
                } else if (active) {
                    if (libraryManager.getLibraryByName(libraryName) != null) {
                        libraryMappings.associateWithProject(libraryName)
                    }
                } else {
                    libraryMappings.disassociateWithProject(libraryName)
                }
            }
            commitLibraryChanges()
            updateCachedStatusFromCurrentStateInternal()
        }
        refreshStatusBar()
        if (active && config != null) AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
    }

    fun saveAndSyncLibrary(
        config: AppsScriptLibraryConfig,
        previousName: String? = null,
        syncActivationWithCurrentEnvironment: Boolean = true
    ) {
        val lookupName = previousName ?: config.name
        settings.upsertLibrary(config, previousName)

        runWriteOnEdt {
            val wasEnvEnabled = isEnvironmentEnabled()
            val associatedNames = associatedModelNames(lookupName)
            val wasAssociated = associatedNames.isNotEmpty()

            syncLibraryModelInternal(config, previousName)

            val shouldBeActive = when {
                !syncActivationWithCurrentEnvironment -> wasAssociated
                wasEnvEnabled && config.autoEnable -> true
                wasAssociated -> true
                else -> false
            }

            if (previousName != null && previousName != config.name && wasAssociated) {
                libraryMappings.updateAssociations {
                    associatedNames.forEach { libraryMappings.disassociateWithProject(it) }
                    if (shouldBeActive) {
                        associateLibraryInternal(config)
                    }
                }
            } else if (shouldBeActive) {
                ensureLibraryModelInternal(config)
                libraryMappings.updateAssociations {
                    associateLibraryInternal(config)
                }
            }
            if (previousName != null && previousName != config.name) {
                removeVersionModelsInternal(previousName)
            }

            commitLibraryChanges()
            updateCachedStatusFromCurrentStateInternal()
        }
        refreshStatusBar()
        AppsScriptLibraryVersionService.getInstance(project).refreshAsync()
    }

    fun removeManagedLibrary(libraryName: String, deleteFromWebStorm: Boolean) {
        settings.removeLibrary(libraryName)
        runWriteOnEdt {
            libraryMappings.updateAssociations {
                disassociateLibraryInternal(libraryName)
            }
            removeVersionModelsInternal(libraryName)
            if (deleteFromWebStorm) {
                val model = libraryManager.getLibraryByName(libraryName)
                if (model != null && !model.isPredefined) {
                    libraryManager.removeLibrary(model)
                }
            }
            commitLibraryChanges()
            updateCachedStatusFromCurrentStateInternal()
        }
        refreshStatusBar()
    }

    fun syncAllLibraries(configs: List<AppsScriptLibraryConfig>) {
        runWriteOnEdt {
            val envEnabled = isEnvironmentEnabled()
            for (config in configs) {
                syncLibraryModelInternal(config, previousName = null)
            }
            if (envEnabled) {
                libraryMappings.updateAssociations {
                    configs.filter { it.autoEnable }.forEach(::associateLibraryInternal)
                }
            }
            commitLibraryChanges()
            updateCachedStatusFromCurrentStateInternal()
        }
        refreshStatusBar()
    }

    /**
     * Adds the plugin's declaration of the library name (see [AppsScriptLibraryDeclarations]) to managed libraries
     * created before the plugin wrote one, or whose declaration was deleted.
     */
    fun syncLibraryDeclarations() {
        if (project.isDisposed) return
        // Written before taking the read lock: finding a new file refreshes the VFS, which may not run under it.
        val urls = settings.libraries.mapNotNull { config ->
            AppsScriptLibraryDeclarations.ensureDeclarationUrl(config.name)?.let { config to it }
        }
        val outdated = ReadAction.compute<List<AppsScriptLibraryConfig>, RuntimeException> {
            if (project.isDisposed) return@compute emptyList()
            urls.filter { (config, url) ->
                val model = libraryManager.getLibraryByName(config.name)
                model != null && url !in model.sourceFileUrls
            }.map { it.first }
        }
        if (outdated.isEmpty()) return
        runWriteOnEdt {
            if (project.isDisposed) return@runWriteOnEdt
            for (config in outdated) {
                syncLibraryModelInternal(config, previousName = null)
            }
            commitLibraryChanges()
        }
    }

    /**
     * Gives a project whose environment is on the ES2020 types (see [AppsScriptEcmaScriptLibrary]), also when it was
     * turned on before the plugin added them, or after WebStorm moved its bundled files.
     */
    fun syncEcmaScriptLibrary() {
        if (project.isDisposed) return
        val urls = AppsScriptEcmaScriptLibrary.libraryFileUrls()
        if (urls.isEmpty()) return
        val outdated = ReadAction.compute<Boolean, RuntimeException> {
            if (project.isDisposed || !isEnvironmentEnabled()) return@compute false
            val model = libraryManager.getLibraryByName(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)
            model == null || model.sourceFileUrls.toList() != urls ||
                !libraryMappings.isAssociatedWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)
        }
        if (!outdated) return
        runWriteOnEdt {
            if (project.isDisposed || !syncEcmaScriptLibraryInternal(urls)) return@runWriteOnEdt
            libraryMappings.updateAssociations {
                libraryMappings.associateWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)
            }
            commitLibraryChanges()
        }
    }

    /** Creates or updates the ES2020 library with [urls]. False when there are no files to put in it. */
    private fun syncEcmaScriptLibraryInternal(urls: List<String>): Boolean {
        if (urls.isEmpty()) return false
        val name = AppsScriptEcmaScriptLibrary.LIBRARY_NAME
        val existing = libraryManager.getLibraryByName(name)
        if (existing != null) {
            if (existing.sourceFileUrls.toList() != urls) {
                existing.setSourceFileUrls(urls)
                libraryManager.scriptingLibraryTable.invalidateCache()
            }
        } else {
            val created = libraryManager.createLibrary(
                name,
                VirtualFile.EMPTY_ARRAY,
                VirtualFile.EMPTY_ARRAY,
                emptyArray(),
                ScriptingLibraryModel.LibraryLevel.GLOBAL,
                false
            )
            created.setSourceFileUrls(urls)
            created.frameworkDescriptor = null
        }
        return true
    }

    fun getUnmanagedExistingJsLibraries(): List<ScriptingLibraryModel> {
        val baseName = settings.baseTypesLibraryName
        val managedNames = settings.libraries.map { it.name }.toSet()
        return libraryManager.allLibraries
            .filter {
                !it.isPredefined && it.name != baseName && it.name != AppsScriptEcmaScriptLibrary.LIBRARY_NAME &&
                    it.name !in managedNames && !isVersionModel(it)
            }
            .sortedBy { it.name.lowercase() }
    }

    fun createConfigFromExistingModel(
        model: ScriptingLibraryModel,
        autoEnable: Boolean = true
    ): AppsScriptLibraryConfig {
        val entries = mutableListOf<LibraryFileEntry>()
        val vfs = VirtualFileManager.getInstance()

        for (url in model.sourceFileUrls) {
            if (AppsScriptLibraryDeclarations.isDeclarationUrl(url)) continue
            val isDir = isDirectoryUrl(vfs, url)
            entries.add(LibraryFileEntry(url = url, type = LibraryFileType.DEBUG, isDirectory = isDir))
        }
        for (pointer in model.compactFilePointers) {
            val url = pointer.url
            val isDir = isDirectoryUrl(vfs, url)
            entries.add(LibraryFileEntry(url = url, type = LibraryFileType.RELEASE, isDirectory = isDir))
        }

        return AppsScriptLibraryConfig(
            name = model.name,
            visibility = LibraryVisibility.fromLibraryLevel(model.libraryLevel),
            autoEnable = autoEnable,
            files = entries,
            docUrls = model.docUrls.toMutableList()
        )
    }

    fun refreshStatusBar() {
        val app = ApplicationManager.getApplication()
        val update = Runnable {
            if (!project.isDisposed) {
                WindowManager.getInstance()
                    .getStatusBar(project)
                    ?.updateWidget(AppsScriptStatusBarWidgetFactory.WIDGET_ID)
            }
        }
        if (app.isDispatchThread) {
            update.run()
        } else {
            app.invokeLater(update)
        }
    }

    private fun syncLibraryModelInternal(
        config: AppsScriptLibraryConfig,
        previousName: String?
    ) {
        val lookupName = previousName ?: config.name
        val existing = libraryManager.getLibraryByName(lookupName)
        val sourceUrls = sourceUrlsOf(config)
        val compactUrls = config.compactFileUrls()
        val docUrls = config.docUrls.toTypedArray()
        val level = config.visibility.toLibraryLevel()

        if (existing != null) {
            existing.name = config.name
            existing.setSourceFileUrls(sourceUrls)
            existing.setCompactFileUrls(compactUrls)
            existing.setDocUrls(docUrls)
            existing.libraryLevel = level
            if (previousName != null && previousName != config.name) {
                libraryManager.scriptingLibraryTable.renameLibrary(previousName, config.name)
            }
            libraryManager.scriptingLibraryTable.invalidateCache()
        } else {
            val created = libraryManager.createLibrary(
                config.name,
                VirtualFile.EMPTY_ARRAY,
                VirtualFile.EMPTY_ARRAY,
                docUrls,
                level,
                false
            )
            created.setSourceFileUrls(sourceUrls)
            created.setCompactFileUrls(compactUrls)
            created.frameworkDescriptor = null
        }
    }

    private fun commitLibraryChanges() {
        libraryManager.commitChanges(RootsChangeRescanningInfo.TOTAL_RESCAN)
        refreshTypeHintsOfOpenFiles()
    }

    /**
     * After a library change WebStorm drops the type hints of parameters documented in JSDoc, and only brings them back
     * once the file is edited. Parsing the open files again restores them. Libraries are shared by all projects, so the
     * files of every open project are affected.
     */
    private fun refreshTypeHintsOfOpenFiles() {
        for (openProject in ProjectManager.getInstance().openProjects) {
            DumbService.getInstance(openProject).smartInvokeLater {
                val files = FileEditorManager.getInstance(openProject).openFiles.filter { file ->
                    file.isValid && PsiManager.getInstance(openProject).findFile(file) is JSFile
                }
                if (files.isNotEmpty()) FileContentUtilCore.reparseFiles(files)
            }
        }
    }

    private fun isDirectoryUrl(vfs: VirtualFileManager, url: String): Boolean {
        val vf = vfs.findFileByUrl(url)
        if (vf != null) return vf.isDirectory
        val ioFile = File(VfsUtilCore.urlToPath(url))
        return ioFile.isDirectory
    }

    private fun runWriteOnEdt(action: () -> Unit) {
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) {
            WriteAction.run<RuntimeException> { action() }
        } else {
            app.invokeAndWait {
                WriteAction.run<RuntimeException> { action() }
            }
        }
    }

    fun syncIndentForCurrentState() {
        if (!isEnvironmentEnabled()) return
        val shouldApply = settings.applyTwoSpaceIndent
        val hasBackup = projectState.state.hasIndentBackup

        if (shouldApply && (!hasBackup || isProjectCodeStyleLost())) {
            runWriteOnEdt {
                applyAppsScriptTabSpacingInternal()
            }
        } else if (!shouldApply && hasBackup) {
            runWriteOnEdt {
                restoreOriginalTabSpacingInternal()
            }
        }
    }

    /**
     * The indent is kept in the project's code style, separately from [AppsScriptProjectState]. Without
     * `.idea/codeStyles` the project is back on the IDE's indent, although the state says it was applied.
     */
    private fun isProjectCodeStyleLost(): Boolean {
        val manager = CodeStyleSettingsManager.getInstance(project)
        return !manager.USE_PER_PROJECT_SETTINGS || manager.mainProjectCodeStyle == null
    }

    private fun applyAppsScriptTabSpacingInternal() {
        val manager = CodeStyleSettingsManager.getInstance(project)
        val currentSettings = CodeStyle.getSettings(project)
        val state = projectState.state

        if (!state.hasIndentBackup) {
            val currentJsCommon = currentSettings.getCommonSettings(JavascriptLanguage)
            val currentIndent = currentJsCommon.indentOptions ?: currentSettings.indentOptions
            state.wasUsingPerProjectSettings = manager.USE_PER_PROJECT_SETTINGS
            state.hadMainProjectCodeStyle = manager.mainProjectCodeStyle != null
            state.originalIndentSize = currentIndent.INDENT_SIZE
            state.originalTabSize = currentIndent.TAB_SIZE
            state.originalContinuationIndentSize = currentIndent.CONTINUATION_INDENT_SIZE
            state.originalUseTabCharacter = currentIndent.USE_TAB_CHARACTER
            state.originalAutodetectIndents = currentSettings.AUTODETECT_INDENTS
            state.hasIndentBackup = true
        }

        if (!manager.USE_PER_PROJECT_SETTINGS || manager.mainProjectCodeStyle == null) {
            val cloned = manager.cloneSettings(currentSettings)
            manager.mainProjectCodeStyle = cloned
            manager.USE_PER_PROJECT_SETTINGS = true
        }

        val targetSettings = manager.mainProjectCodeStyle ?: return
        targetSettings.AUTODETECT_INDENTS = false
        val jsCommon = targetSettings.getCommonSettings(JavascriptLanguage)
        val indent = jsCommon.indentOptions ?: jsCommon.initIndentOptions()
        indent.INDENT_SIZE = APPS_SCRIPT_INDENT_SIZE
        indent.TAB_SIZE = APPS_SCRIPT_INDENT_SIZE
        indent.CONTINUATION_INDENT_SIZE = APPS_SCRIPT_INDENT_SIZE
        indent.USE_TAB_CHARACTER = false

        notifyCodeStyleChangedForOpenFiles(manager)
    }

    private fun restoreOriginalTabSpacingInternal(): Boolean {
        val state = projectState.state
        if (!state.hasIndentBackup) return false

        val manager = CodeStyleSettingsManager.getInstance(project)
        if (!state.wasUsingPerProjectSettings) {
            manager.USE_PER_PROJECT_SETTINGS = false
            if (!state.hadMainProjectCodeStyle) {
                manager.mainProjectCodeStyle = null
            } else {
                manager.mainProjectCodeStyle?.let { restoreIndentValues(it, state) }
            }
        } else {
            manager.mainProjectCodeStyle?.let { restoreIndentValues(it, state) }
        }

        state.hasIndentBackup = false
        notifyCodeStyleChangedForOpenFiles(manager)
        return true
    }

    private fun restoreIndentValues(
        codeStyleSettings: com.intellij.psi.codeStyle.CodeStyleSettings,
        state: AppsScriptProjectState.State
    ) {
        codeStyleSettings.AUTODETECT_INDENTS = state.originalAutodetectIndents
        val jsCommon = codeStyleSettings.getCommonSettings(JavascriptLanguage)
        val indent = jsCommon.indentOptions ?: jsCommon.initIndentOptions()
        indent.INDENT_SIZE = state.originalIndentSize
        indent.TAB_SIZE = state.originalTabSize
        indent.CONTINUATION_INDENT_SIZE = state.originalContinuationIndentSize
        indent.USE_TAB_CHARACTER = state.originalUseTabCharacter
    }

    private fun notifyCodeStyleChangedForOpenFiles(manager: CodeStyleSettingsManager) {
        manager.notifyCodeStyleSettingsChanged()
        for (openFile in FileEditorManager.getInstance(project).openFiles) {
            if (openFile.isValid) {
                manager.fireCodeStyleSettingsChanged(openFile)
            }
        }
        for (editor in EditorFactory.getInstance().allEditors) {
            if (editor.project == project && editor is EditorEx && !editor.isDisposed) {
                editor.reinitSettings()
            }
        }
    }

    private fun notifyResult(result: EnvironmentActionResult) {
        val group = NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)

        if (result.missingBaseTypesLibrary != null) {
            val extra = if (result.activatedLibraries.isNotEmpty()) {
                " Activated: ${result.activatedLibraries.joinToString(", ")}."
            } else {
                ""
            }
            val indentNote = if (result.indentUpdated) " Tab spacing set to 2 spaces." else ""
            val notification = group.createNotification(
                "Apps Script Environment",
                "Library '${result.missingBaseTypesLibrary}' was not found in WebStorm JavaScript Libraries. Download it via Settings > Languages & Frameworks > JavaScript > Libraries.$extra$indentNote",
                NotificationType.WARNING
            )
            notification.addAction(
                NotificationAction.createSimple("Open JavaScript Libraries") {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, JS_LIBRARIES_CONFIGURABLE_ID)
                }
            )
            notification.notify(project)
            return
        }

        if (result.enabled) {
            val libsText = if (result.activatedLibraries.isEmpty()) {
                "No libraries activated."
            } else {
                "Active libraries: ${result.activatedLibraries.joinToString(", ")}."
            }
            val indentText = if (result.indentUpdated) " JavaScript tab spacing: 2 spaces." else ""
            group.createNotification(
                "Apps Script Environment Enabled",
                "$libsText$indentText",
                NotificationType.INFORMATION
            ).notify(project)
        } else {
            val libsText = if (result.deactivatedLibraries.isEmpty()) {
                "All Apps Script libraries are already disabled."
            } else {
                "Disabled libraries: ${result.deactivatedLibraries.joinToString(", ")}."
            }
            val indentText = if (result.indentUpdated) " JavaScript tab spacing restored." else ""
            group.createNotification(
                "Apps Script Environment Disabled",
                "$libsText$indentText",
                NotificationType.INFORMATION
            ).notify(project)
        }
    }

    companion object {
        const val NOTIFICATION_GROUP_ID = "Apps Script Environment"
        const val JS_LIBRARIES_CONFIGURABLE_ID = "JavaScript.Libraries"
        const val APPS_SCRIPT_INDENT_SIZE = 2

        @JvmStatic
        fun getInstance(project: Project): AppsScriptEnvironmentService =
            project.getService(AppsScriptEnvironmentService::class.java)
    }
}
