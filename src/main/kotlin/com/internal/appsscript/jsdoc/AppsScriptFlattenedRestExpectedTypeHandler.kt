package com.internal.appsscript.jsdoc

import com.intellij.lang.javascript.frameworks.JSFrameworkSpecificHandler
import com.intellij.lang.javascript.psi.JSExpectedTypeKind
import com.intellij.lang.javascript.psi.JSType
import com.intellij.psi.PsiElement

/**
 * Makes `T | T[]` the expected type of arguments of a flattened rest parameter, so that WebStorm completes the keys of
 * object literals in arrays and `map` callbacks passed for it. See [AppsScriptFlattenedRestParameters].
 */
class AppsScriptFlattenedRestExpectedTypeHandler : JSFrameworkSpecificHandler {

    override fun findExpectedType(element: PsiElement, parent: PsiElement?, expectedTypeKind: JSExpectedTypeKind): JSType? {
        val itemType = AppsScriptFlattenedRestParameters.findItemType(element)
            ?: return AppsScriptFlattenedRestParameters.findMappedItemType(element)
                ?.let(AppsScriptFlattenedRestParameters::argumentType)
        return AppsScriptFlattenedRestParameters.argumentType(itemType)
    }
}
