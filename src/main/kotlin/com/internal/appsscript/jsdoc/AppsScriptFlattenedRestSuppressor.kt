package com.internal.appsscript.jsdoc

import com.intellij.codeInspection.InspectionSuppressor
import com.intellij.codeInspection.SuppressQuickFix
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.psi.PsiElement

/** Turns off WebStorm's check of array arguments that [AppsScriptFlattenedRestInspection] checks instead. */
class AppsScriptFlattenedRestSuppressor : InspectionSuppressor {

    override fun isSuppressedFor(element: PsiElement, toolId: String): Boolean {
        if (toolId != "JSCheckFunctionSignatures") return false
        val argument = element as? JSExpression ?: return false
        return argument.parent is JSArgumentList &&
            AppsScriptFlattenedRestParameters.findItemType(argument) != null &&
            AppsScriptFlattenedRestParameters.arrayArgumentType(argument) != null
    }

    override fun getSuppressActions(element: PsiElement?, toolId: String): Array<SuppressQuickFix> = SuppressQuickFix.EMPTY_ARRAY
}
