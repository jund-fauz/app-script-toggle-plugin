package com.internal.appsscript.completion

import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSSourceElement
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.TypeScriptModule
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.psi.PsiManager
import com.internal.appsscript.service.AppsScriptEnvironmentService
import com.internal.appsscript.settings.AppsScriptLibraryConfig
import com.internal.appsscript.settings.AppsScriptSettingsState
import java.util.concurrent.ConcurrentHashMap

enum class AppsScriptSymbolKind {
    FUNCTION,
    CONSTANT,
    CLASS
}

data class AppsScriptLibrarySymbol(
    val name: String,
    val libraryName: String,
    val kind: AppsScriptSymbolKind,
    val signatureText: String = "",
    val hasParams: Boolean = false,
    val valueHint: String = ""
)

@Service(Service.Level.PROJECT)
class AppsScriptLibrarySymbolService(private val project: Project) {

    private data class CachedLibraryEntry(
        val fingerprint: Long,
        val filePaths: Set<String>,
        val symbols: List<AppsScriptLibrarySymbol>
    )

    private val cache = ConcurrentHashMap<String, CachedLibraryEntry>()

    fun invalidateCache() {
        cache.clear()
    }

    fun getActiveLibrarySymbols(currentFilePath: String?): List<AppsScriptLibrarySymbol> {
        val envService = AppsScriptEnvironmentService.getInstance(project)
        if (!envService.isEnvironmentEnabled()) return emptyList()

        val settings = AppsScriptSettingsState.getInstance()
        val result = mutableListOf<AppsScriptLibrarySymbol>()

        for (config in settings.libraries) {
            if (!envService.isLibraryActive(config.name)) continue
            val entry = getOrComputeSymbols(config)
            if (currentFilePath != null && currentFilePath in entry.filePaths) {
                // Do not suggest destructuring from a library while editing that library's own source files
                continue
            }
            result.addAll(entry.symbols)
        }
        return result
    }

    private fun getOrComputeSymbols(config: AppsScriptLibraryConfig): CachedLibraryEntry {
        val files = collectLibraryVirtualFiles(config)
        val fingerprint = computeFingerprint(config.name, files)
        val cached = cache[config.name]
        if (cached != null && cached.fingerprint == fingerprint) {
            return cached
        }

        val psiManager = PsiManager.getInstance(project)
        val symbolsByName = LinkedHashMap<String, AppsScriptLibrarySymbol>()
        val filePaths = HashSet<String>(files.size * 2)

        for (vf in files) {
            filePaths.add(vf.path)
            val psiFile = psiManager.findFile(vf) as? JSFile ?: continue
            extractTopLevelSymbols(psiFile.statements, config.name, symbolsByName)
        }

        val computed = CachedLibraryEntry(
            fingerprint = fingerprint,
            filePaths = filePaths,
            symbols = symbolsByName.values.toList()
        )
        cache[config.name] = computed
        return computed
    }

    private fun extractTopLevelSymbols(
        statements: Array<JSSourceElement>,
        libraryName: String,
        target: MutableMap<String, AppsScriptLibrarySymbol>
    ) {
        for (stmt in statements) {
            when (stmt) {
                is JSFunction -> {
                    val name = stmt.name?.takeIf { it.isNotBlank() && it != libraryName } ?: continue
                    val params = stmt.parameterVariables
                    val sig = buildParameterSignature(params.mapNotNull { it.name })
                    putPreferred(
                        target,
                        AppsScriptLibrarySymbol(
                            name = name,
                            libraryName = libraryName,
                            kind = AppsScriptSymbolKind.FUNCTION,
                            signatureText = sig,
                            hasParams = params.isNotEmpty()
                        )
                    )
                }

                is JSVarStatement -> {
                    for (variable in stmt.variables) {
                        extractVariableSymbol(variable, libraryName, target)
                    }
                }

                is JSClass -> {
                    val name = stmt.name?.takeIf { it.isNotBlank() && it != libraryName } ?: continue
                    putPreferred(
                        target,
                        AppsScriptLibrarySymbol(
                            name = name,
                            libraryName = libraryName,
                            kind = AppsScriptSymbolKind.CLASS
                        )
                    )
                }

                is TypeScriptModule -> {
                    // Skip `declare global { const MASTER: typeof globalThis }`,
                    // but extract members of `declare namespace LibName { ... }`
                    if (!stmt.isGlobalScopeAugmentation && (stmt.name == libraryName || stmt.name.isNullOrBlank())) {
                        extractTopLevelSymbols(stmt.statementListItems, libraryName, target)
                    }
                }
            }
        }
    }

    private fun extractVariableSymbol(
        variable: JSVariable,
        libraryName: String,
        target: MutableMap<String, AppsScriptLibrarySymbol>
    ) {
        val name = variable.name?.takeIf { it.isNotBlank() && it != libraryName } ?: return
        val init = variable.initializer
        if (init is JSFunction) {
            val params = init.parameterVariables
            val sig = buildParameterSignature(params.mapNotNull { it.name })
            putPreferred(
                target,
                AppsScriptLibrarySymbol(
                    name = name,
                    libraryName = libraryName,
                    kind = AppsScriptSymbolKind.FUNCTION,
                    signatureText = sig,
                    hasParams = params.isNotEmpty()
                )
            )
            return
        }

        val valueHint = when {
            init is JSLiteralExpression -> init.text.take(24)
            else -> ""
        }
        putPreferred(
            target,
            AppsScriptLibrarySymbol(
                name = name,
                libraryName = libraryName,
                kind = AppsScriptSymbolKind.CONSTANT,
                valueHint = valueHint
            )
        )
    }

    private fun putPreferred(
        target: MutableMap<String, AppsScriptLibrarySymbol>,
        symbol: AppsScriptLibrarySymbol
    ) {
        val existing = target[symbol.name]
        if (existing == null || (existing.kind == AppsScriptSymbolKind.CONSTANT && symbol.kind != AppsScriptSymbolKind.CONSTANT)) {
            target[symbol.name] = symbol
        }
    }

    private fun buildParameterSignature(paramNames: List<String>): String =
        "(${paramNames.joinToString(", ")})"

    private fun collectLibraryVirtualFiles(config: AppsScriptLibraryConfig): List<VirtualFile> {
        val vfs = VirtualFileManager.getInstance()
        val files = LinkedHashSet<VirtualFile>()

        for (entry in config.files) {
            val vf = vfs.findFileByUrl(entry.url) ?: continue
            if (!vf.isValid) continue
            if (vf.isDirectory) {
                VfsUtilCore.visitChildrenRecursively(vf, object : VirtualFileVisitor<Unit>() {
                    override fun visitFile(file: VirtualFile): Boolean {
                        if (file.isDirectory) {
                            val dirName = file.name
                            if (dirName == "node_modules" || dirName == ".git" || dirName.startsWith(".")) {
                                return false
                            }
                            return true
                        }
                        if (isSupportedScriptFile(file)) {
                            files.add(file)
                        }
                        return true
                    }
                })
            } else if (isSupportedScriptFile(vf)) {
                files.add(vf)
            }
        }
        return files.toList()
    }

    private fun isSupportedScriptFile(file: VirtualFile): Boolean {
        val name = file.name.lowercase()
        return name.endsWith(".js") ||
            name.endsWith(".gs") ||
            name.endsWith(".mjs") ||
            name.endsWith(".cjs") ||
            name.endsWith(".d.ts")
    }

    private fun computeFingerprint(libraryName: String, files: List<VirtualFile>): Long {
        var hash = libraryName.hashCode().toLong() * 31L + files.size
        for (vf in files) {
            hash = hash * 31L + vf.url.hashCode()
            hash = hash * 31L + vf.timeStamp
            hash = hash * 31L + vf.modificationStamp
        }
        return hash
    }

    companion object {
        @JvmStatic
        fun getInstance(project: Project): AppsScriptLibrarySymbolService =
            project.getService(AppsScriptLibrarySymbolService::class.java)
    }
}
