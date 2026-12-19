package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.InspectionSuppressor
import com.intellij.codeInspection.SuppressQuickFix
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.psi.PsiElement

/** Turns off WebStorm's check of the arguments that [AppsScriptFlattenedRestInspection] checks instead. */
class AppsScriptFlattenedRestSuppressor : InspectionSuppressor {

    override fun isSuppressedFor(element: PsiElement, toolId: String): Boolean {
        if (toolId != "JSCheckFunctionSignatures") return false
        val argument = element as? JSExpression ?: return false
        if (argument.parent !is JSArgumentList) return false
        val itemType = AppsScriptFlattenedRestParameters.findItemType(argument) ?: return false
        return AppsScriptFlattenedRestParameters.checkedArgumentType(argument, itemType) != null
    }

    override fun getSuppressActions(element: PsiElement?, toolId: String): Array<SuppressQuickFix> = SuppressQuickFix.EMPTY_ARRAY
}
