package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSElementVisitor
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.psi.PsiElementVisitor
import com.jundfauz.appscriptenvironment.typecheck.AppsScriptTypeCheckService

/**
 * Checks the values, and the items of arrays, passed to a rest parameter that its function flattens. Replaces WebStorm's own check of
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
                val actual = AppsScriptFlattenedRestParameters.checkedArgumentType(node, itemType) ?: return
                val expected = AppsScriptJSDocStringEnums.enumify(itemType)
                val unknownKeys = AppsScriptUnknownKeys.find(node, expected)
                for (property in unknownKeys) {
                    holder.registerProblem(
                        property.nameIdentifier ?: property,
                        "Unknown key '${property.name}' in an object for parameter type " +
                            AppsScriptJSDocStringEnums.presentableText(expected),
                        ProblemHighlightType.GENERIC_ERROR_OR_WARNING
                    )
                }
                if (unknownKeys.isNotEmpty()) return
                // the compiler reports it, but not unknown keys in what a callback returns
                if (AppsScriptTypeCheckService.getInstance(file.project).isActive) return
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
