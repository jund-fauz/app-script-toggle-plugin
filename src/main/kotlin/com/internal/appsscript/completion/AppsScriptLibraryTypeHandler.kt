package com.internal.appsscript.completion

import com.intellij.lang.javascript.index.FrameworkIndexingHandler
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringObject
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.resolve.JSEvaluateContext
import com.intellij.lang.javascript.psi.resolve.JSTypeEvaluator
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult

/**
 * Resolves types for variables destructured from active Google Apps Script libraries
 * (e.g., `const { initStorage } = MASTER` or `const { initStorage: init } = MASTER`).
 *
 * WebStorm's built-in destructuring type evaluation fails to propagate JSDoc/declaration
 * types through `const MASTER: typeof globalThis`, causing `initStorage(...)` to lose its
 * return type (`Storage`) even though `MASTER.initStorage(...)` resolves it.
 */
class AppsScriptLibraryTypeHandler : FrameworkIndexingHandler() {

    override fun addTypeFromResolveResult(
        evaluator: JSTypeEvaluator,
        context: JSEvaluateContext,
        element: PsiElement
    ): Boolean {
        val destructuringProp = when (element) {
            is JSVariable -> element.parent as? JSDestructuringProperty
            is JSDestructuringProperty -> element
            else -> null
        } ?: return false

        val propertyName = destructuringProp.name?.takeIf { it.isNotBlank() } ?: return false
        val destructuringObj = destructuringProp.parent as? JSDestructuringObject ?: return false
        val destructuringElem = destructuringObj.parent as? JSDestructuringElement ?: return false
        val initRef = destructuringElem.initializer as? JSReferenceExpression ?: return false
        if (initRef.qualifier != null) return false

        val libraryName = initRef.referenceName?.takeIf { it.isNotBlank() } ?: return false
        val project = element.project
        val currentFilePath = element.containingFile?.originalFile?.virtualFile?.path

        val targetDeclaration = AppsScriptLibrarySymbolService.getInstance(project)
            .resolveLibrarySymbolDeclaration(libraryName, propertyName, currentFilePath)
            ?: return false

        return evaluator.addTypeFromResolveResult(propertyName, PsiElementResolveResult(targetDeclaration))
    }
}
