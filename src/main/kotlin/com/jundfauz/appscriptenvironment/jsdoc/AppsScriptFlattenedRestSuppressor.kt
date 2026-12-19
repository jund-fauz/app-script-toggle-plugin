package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.InspectionSuppressor
import com.intellij.codeInspection.SuppressQuickFix
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.psi.PsiElement

/**
 * Turns off WebStorm's checks of the arguments that [AppsScriptFlattenedRestInspection] checks instead:
 * `JSCheckFunctionSignatures` against the JSDoc type, and `JSValidateTypes` against the `T | T[]` that
 * [AppsScriptFlattenedRestExpectedTypeHandler] makes their expected type, which rejects arrays of arrays and some
 * arrays of objects that fit.
 */
class AppsScriptFlattenedRestSuppressor : InspectionSuppressor {

    override fun isSuppressedFor(element: PsiElement, toolId: String): Boolean {
        if (toolId !in SUPPRESSED_TOOLS) return false
        val expression = element as? JSExpression ?: return false
        if (expression.parent !is JSArgumentList) {
            // what a `map` callback returns for such an argument
            return toolId == VALIDATE_TYPES && AppsScriptFlattenedRestParameters.findMappedItemType(expression) != null
        }
        val itemType = AppsScriptFlattenedRestParameters.findItemType(expression) ?: return false
        return AppsScriptFlattenedRestParameters.checkedArgumentType(expression, itemType) != null
    }

    override fun getSuppressActions(element: PsiElement?, toolId: String): Array<SuppressQuickFix> = SuppressQuickFix.EMPTY_ARRAY

    private companion object {
        const val VALIDATE_TYPES = "JSValidateTypes"
        val SUPPRESSED_TOOLS = setOf("JSCheckFunctionSignatures", VALIDATE_TYPES)
    }
}
