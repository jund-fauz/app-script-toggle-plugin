package com.jundfauz.appscriptenvironment.typecheck

import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.TypeCheckMode
import com.jundfauz.appscriptenvironment.versions.AppsScriptManifest

/** What `checker.cjs` needs to check [file]; the names are those of its JSON request. */
data class AppsScriptTypeCheckRequest(
    val file: String,
    val project: List<String>,
    val types: List<String>,
    val libraries: List<Library>,
    val services: List<String>,
    val strict: Boolean,
    /** The text of files whose content is not, or not yet, on disk. */
    val overlays: Map<String, String>
) {
    data class Library(val name: String, val files: List<String>)

    companion object {
        private const val MAX_FILE_SIZE = 1_000_000L

        /** Null when [file] is not checked. Call in a read action. */
        fun create(project: Project, file: VirtualFile): AppsScriptTypeCheckRequest? {
            val settings = AppsScriptSettingsState.getInstance()
            if (settings.typeCheckMode == TypeCheckMode.OFF || !isSource(file) || file.name.endsWith(".d.ts")) return null
            val index = ProjectFileIndex.getInstance(project)
            if (!index.isInContent(file)) return null
            val environment = AppsScriptEnvironmentService.getInstance(project)
            if (!environment.isEnvironmentEnabled()) return null
            // Without Google's types every use of SpreadsheetApp would be an error.
            val types = baseTypes(project, settings.baseTypesLibraryName)
            if (types.isEmpty()) return null

            val libraries = settings.libraries.filter { environment.isLibraryActive(it.name) }.associate { config ->
                val roots = environment.effectiveConfig(config).files
                    .mapNotNull { VirtualFileManager.getInstance().findFileByUrl(it.url) }
                config.name to roots.flatMap { collect(it, it) { true } }.distinct()
            }.filterValues { file !in it } // a library's own files are a project like any other

            val root = findRoot(project, file) ?: return null
            val libraryFiles = libraries.values.flatten().toSet()
            val sources = collect(root, root) { it !in libraryFiles && !index.isExcluded(it) }
            if (file !in sources) return null

            val overlays = HashMap<String, String>()
            val documents = FileDocumentManager.getInstance()
            for (it in sources + libraryFiles + types) {
                if (it.fileSystem.protocol == LocalFileSystem.PROTOCOL && !documents.isFileModified(it)) continue
                overlays[it.path] = documents.getDocument(it)?.text ?: VfsUtilCore.loadText(it)
            }
            val manifest = root.findChild(AppsScriptManifest.FILE_NAME)
            return AppsScriptTypeCheckRequest(
                file = file.path,
                project = sources.map { it.path },
                types = types.map { it.path },
                libraries = libraries.map { (name, files) -> Library(name, files.map { it.path }) },
                services = manifest?.let { AppsScriptManifest.parseServices(VfsUtilCore.loadText(it)) }.orEmpty(),
                strict = settings.typeCheckMode == TypeCheckMode.STRICT,
                overlays = overlays
            )
        }

        /** The folder whose files share a global scope with [file]: that of the manifest, or else the project's. */
        private fun findRoot(project: Project, file: VirtualFile): VirtualFile? =
            generateSequence(file.parent) { it.parent }
                .takeWhile { ProjectFileIndex.getInstance(project).isInContent(it) }
                .firstOrNull { it.findChild(AppsScriptManifest.FILE_NAME) != null }
                ?: project.guessProjectDir()?.takeIf { VfsUtilCore.isAncestor(it, file, true) }

        private fun isSource(file: VirtualFile): Boolean =
            !file.isDirectory && file.length <= MAX_FILE_SIZE &&
                (file.name.endsWith(".js") || file.name.endsWith(".gs") || file.name.endsWith(".d.ts"))

        /** The code in [start], without other Apps Script projects, packages, and hidden folders inside it. */
        private fun collect(start: VirtualFile, root: VirtualFile, accept: (VirtualFile) -> Boolean): List<VirtualFile> {
            val files = mutableListOf<VirtualFile>()
            VfsUtilCore.visitChildrenRecursively(start, object : VirtualFileVisitor<Unit>() {
                override fun visitFile(file: VirtualFile): Boolean {
                    if (!file.isDirectory) {
                        if (isSource(file) && accept(file)) files += file
                        return true
                    }
                    if (file == root) return true
                    return file.name != "node_modules" && !file.name.startsWith(".") && accept(file) &&
                        file.findChild(AppsScriptManifest.FILE_NAME) == null
                }
            })
            // Apps Script loads files by name
            return files.sortedBy { it.path }
        }

        private fun baseTypes(project: Project, name: String): List<VirtualFile> {
            val manager = JSLibraryManager.getInstance(project)
            val model = manager.getLibraryByName(name) ?: return emptyList()
            val urls = model.sourceFileUrls.mapNotNull { VirtualFileManager.getInstance().findFileByUrl(it) }
                .flatMap { if (it.isDirectory) listOfNotNull(it.findChild("index.d.ts")) else listOf(it) }
                .filter { it.name.endsWith(".d.ts") }
            // index.d.ts refers to the other files of the package
            urls.filter { it.name == "index.d.ts" }.ifEmpty { urls }.let { if (it.isNotEmpty()) return it }
            // Libraries downloaded in the settings keep no list of files.
            val downloaded = "${PathManager.getConfigPath()}/javascript/extLibs/global-types/node_modules/$name/index.d.ts"
            return listOfNotNull(LocalFileSystem.getInstance().findFileByPath(downloaded.replace('\\', '/')))
        }
    }
}
