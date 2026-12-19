package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.index.FrameworkIndexingHandler
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringObject
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.resolve.JSEvaluateContext
import com.intellij.lang.javascript.psi.resolve.JSTypeEvaluator
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.jundfauz.appscriptenvironment.generics.AppsScriptGenericTypes
import com.jundfauz.appscriptenvironment.jsdoc.AppsScriptJSDocStringEnums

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
        (element as? JSVariable)?.let(AppsScriptJSDocStringEnums::templateConstantType)?.let { type ->
            evaluator.addType(type)
            return true
        }
        val (propertyName, targetDeclaration) = resolveDestructuredLibraryMember(element) ?: return false
        return evaluator.addTypeFromResolveResult(propertyName, PsiElementResolveResult(targetDeclaration))
    }

    /**
     * Defines the generic parameters WebStorm leaves open in the result of a call, and gives values typed with a JSDoc
     * string enum such as `{MergeAll|MergeVertically}` its literal union.
     */
    override fun adjustTypeBeforeAdd(type: JSType, context: JSEvaluateContext): JSType {
        val defined = AppsScriptGenericTypes.defineOpenGenerics(type, context)
        val enumified = AppsScriptJSDocStringEnums.enumify(defined)
        if (enumified === defined) return defined
        val element = defined.sourceElement ?: return defined
        return if (AppsScriptJSDocStringEnums.isEnabled(element)) enumified else defined
    }

    companion object {
        /**
         * The declaration in the library of a variable destructured from it, such as `initStorage` in
         * `const { initStorage } = MASTER`, with the name of the library member. Null for any other element.
         */
        fun resolveDestructuredLibraryMember(element: PsiElement): Pair<String, PsiElement>? {
            val destructuringProp = when (element) {
                is JSVariable -> element.parent as? JSDestructuringProperty
                is JSDestructuringProperty -> element
                else -> null
            } ?: return null

            val propertyName = destructuringProp.name?.takeIf { it.isNotBlank() } ?: return null
            val destructuringObj = destructuringProp.parent as? JSDestructuringObject ?: return null
            val destructuringElem = destructuringObj.parent as? JSDestructuringElement ?: return null
            val initRef = destructuringElem.initializer as? JSReferenceExpression ?: return null
            if (initRef.qualifier != null) return null

            val libraryName = initRef.referenceName?.takeIf { it.isNotBlank() } ?: return null
            val currentFilePath = element.containingFile?.originalFile?.virtualFile?.path
            val targetDeclaration = AppsScriptLibrarySymbolService.getInstance(element.project)
                .resolveLibrarySymbolDeclaration(libraryName, propertyName, currentFilePath)
                ?: return null
            return propertyName to targetDeclaration
        }
    }
}
