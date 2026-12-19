package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.index.JSIndexKeys
import com.intellij.lang.javascript.psi.JSElement
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiTreeUtil

/** Looks up globals declared by the project's own files, which all share one Apps Script scope. */
internal object AppsScriptProjectGlobals {

    /**
     * Resolve may return only the library declaration even when another project file declares the same global,
     * so look for top-level declarations in the index as well.
     */
    fun isProjectGlobal(name: String, project: Project, libraryFilePaths: Set<String>): Boolean =
        StubIndex.getElements(
            JSIndexKeys.JS_GLOBAL_SYMBOL_INDEX_KEY,
            name,
            project,
            GlobalSearchScope.projectScope(project),
            JSElement::class.java
        ).any { element ->
            val file = element.containingFile as? JSFile ?: return@any false
            val path = file.virtualFile?.path ?: return@any false
            path !in libraryFilePaths && isTopLevelDeclaration(element, file)
        }

    private fun isTopLevelDeclaration(element: PsiElement, file: JSFile): Boolean {
        if (element.parent == file) return true
        return element is JSVariable &&
            PsiTreeUtil.getParentOfType(element, JSVarStatement::class.java)?.parent == file
    }
}
