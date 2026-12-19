package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil

/** Finds usages of top-level declarations in other files; all Apps Script files of a project share one global scope. */
internal object AppsScriptGlobalUsageSearch {

    fun isUsedInOtherFiles(variable: JSVariable, file: JSFile): Boolean {
        var found = false
        processUsagesInOtherFiles(variable, file, GlobalSearchScope.projectScope(file.project)) {
            found = true
            false
        }
        return found
    }

    /**
     * Whether [element] is a global of the project's own code: a variable (also one bound by destructuring) or a
     * function declared at the top level of a project file that belongs to no active library.
     */
    fun isProjectGlobalDeclaration(element: PsiElement): Boolean {
        val file = element.containingFile as? JSFile ?: return false
        val path = file.originalFile.virtualFile?.path ?: return false
        val topLevel = when (element) {
            is JSVariable -> PsiTreeUtil.getParentOfType(element, JSVarStatement::class.java)?.parent == file &&
                PsiTreeUtil.getParentOfType(element, JSFunction::class.java) == null
            is JSFunction -> element.parent == file
            else -> false
        }
        return topLevel &&
            path !in AppsScriptLibrarySymbolService.getInstance(file.project).getActiveLibraryFilePaths()
    }

    /**
     * Calls [processor] for each reference by name to [declaration] in a project file other than [file], within
     * [scope], until it returns false. Matches by name instead of by resolve target, because WebStorm may resolve the
     * name straight to the library declaration rather than to the import in [file].
     */
    fun processUsagesInOtherFiles(
        declaration: PsiNamedElement,
        file: JSFile,
        scope: SearchScope,
        processor: (JSReferenceExpression) -> Boolean
    ) {
        val name = declaration.name?.takeIf { it.isNotBlank() } ?: return
        val project = file.project
        val ownPath = file.originalFile.virtualFile?.path
        val libraryFilePaths = AppsScriptLibrarySymbolService.getInstance(project).getActiveLibraryFilePaths()
        val searchScope = GlobalSearchScope.projectScope(project).intersectWith(scope)
        if (searchScope !is GlobalSearchScope) return

        PsiSearchHelper.getInstance(project).processElementsWithWord(
            { element, _ ->
                val ref = element as? JSReferenceExpression
                if (ref != null && isGlobalUsage(ref, name, ownPath, libraryFilePaths)) processor(ref) else true
            },
            searchScope,
            name,
            UsageSearchContext.IN_CODE,
            true
        )
    }

    private fun isGlobalUsage(
        ref: JSReferenceExpression,
        name: String,
        ownPath: String?,
        libraryFilePaths: Set<String>
    ): Boolean {
        if (ref.qualifier != null || ref.referenceName != name) return false
        val refFile = ref.containingFile as? JSFile ?: return false
        val path = refFile.virtualFile?.path ?: return false
        if (path == ownPath || path in libraryFilePaths) return false
        // A local, a parameter, or the file's own import shadows the global
        return ref.multiResolve(false).none { it.element?.containingFile == refFile }
    }
}
