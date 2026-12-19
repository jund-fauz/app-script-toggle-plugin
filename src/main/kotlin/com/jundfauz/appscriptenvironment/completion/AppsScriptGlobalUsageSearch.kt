package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext

/** Finds usages of top-level variables in other files; all Apps Script files of a project share one global scope. */
internal object AppsScriptGlobalUsageSearch {

    /**
     * Matches by name instead of by resolve target, because WebStorm may resolve the name straight to the
     * library declaration rather than to the import in [file].
     */
    fun isUsedInOtherFiles(variable: JSVariable, file: JSFile): Boolean {
        val name = variable.name?.takeIf { it.isNotBlank() } ?: return false
        val project = file.project
        val ownFile = file.originalFile.virtualFile
        val libraryFilePaths = AppsScriptLibrarySymbolService.getInstance(project).getActiveLibraryFilePaths()

        // The search returns false when the processor stopped it, i.e. a usage was found
        return !PsiSearchHelper.getInstance(project).processElementsWithWord(
            { element, _ -> !isGlobalUsage(element as? JSReferenceExpression, name, ownFile?.path, libraryFilePaths) },
            GlobalSearchScope.projectScope(project),
            name,
            UsageSearchContext.IN_CODE,
            true
        )
    }

    private fun isGlobalUsage(
        ref: JSReferenceExpression?,
        name: String,
        ownPath: String?,
        libraryFilePaths: Set<String>
    ): Boolean {
        if (ref == null || ref.qualifier != null || ref.referenceName != name) return false
        val refFile = ref.containingFile as? JSFile ?: return false
        val path = refFile.virtualFile?.path ?: return false
        if (path == ownPath || path in libraryFilePaths) return false
        // A local, a parameter, or the file's own import shadows the global
        return ref.multiResolve(false).none { it.element?.containingFile == refFile }
    }
}
