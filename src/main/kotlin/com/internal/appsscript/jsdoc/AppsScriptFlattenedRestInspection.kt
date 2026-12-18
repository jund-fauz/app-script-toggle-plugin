package com.internal.appsscript.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSElementVisitor
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.psi.PsiElementVisitor

/**
 * Checks the items of arrays passed to a rest parameter that its function flattens. Replaces WebStorm's own check of
 * those arguments, which [AppsScriptFlattenedRestSuppressor] turns off because it rejects every array.
 */
class AppsScriptFlattenedRestInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val file = holder.file as? JSFile ?: return PsiElementVisitor.EMPTY_VISITOR
        if (!AppsScriptJSDocStringEnums.isEnabled(file)) return PsiElementVisitor.EMPTY_VISITOR

        return object : JSElementVisitor() {
            override fun visitJSExpression(node: JSExpression) {
                super.visitJSExpression(node)
                val itemType = AppsScriptFlattenedRestParameters.findItemType(node) ?: return
                val actual = AppsScriptFlattenedRestParameters.arrayArgumentType(node) ?: return
                val expected = AppsScriptJSDocStringEnums.enumify(itemType)
                if (AppsScriptFlattenedRestParameters.fits(actual, expected)) return
                val expectedArgument = AppsScriptFlattenedRestParameters.argumentType(expected)
                holder.registerProblem(
                    node,
                    "Argument type ${AppsScriptJSDocStringEnums.presentableText(actual)} is not assignable to " +
                        "parameter type ${AppsScriptJSDocStringEnums.presentableText(expectedArgument)}",
                    ProblemHighlightType.GENERIC_ERROR_OR_WARNING
                )
            }
        }
    }
}
