package com.internal.appsscript.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSElementVisitor
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.psi.PsiElementVisitor

/**
 * Checks values passed, assigned, or returned where a JSDoc string enum such as `{MergeAll|MergeVertically}` is
 * declared: only those strings are accepted. Replaces WebStorm's own check there, which
 * [AppsScriptJSDocStringEnumSuppressor] turns off because it rejects every string.
 */
class AppsScriptJSDocStringEnumInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val file = holder.file as? JSFile ?: return PsiElementVisitor.EMPTY_VISITOR
        if (!AppsScriptJSDocStringEnums.isEnabled(file)) return PsiElementVisitor.EMPTY_VISITOR

        return object : JSElementVisitor() {
            override fun visitJSExpression(node: JSExpression) {
                super.visitJSExpression(node)
                // their parts are checked instead
                if (node is JSConditionalExpression || node is JSParenthesizedExpression) return
                val (target, expected) = AppsScriptJSDocStringEnums.findTarget(node) ?: return
                val actual = JSResolveUtil.getExpressionJSType(node) ?: return
                if (expected.isDirectlyAssignableType(actual, null)) return
                holder.registerProblem(
                    node,
                    "${target.kind.valueLabel} ${AppsScriptJSDocStringEnums.presentableText(actual)} is not assignable to " +
                        "${target.kind.targetLabel} ${AppsScriptJSDocStringEnums.presentableText(expected)}",
                    ProblemHighlightType.GENERIC_ERROR_OR_WARNING
                )
            }
        }
    }
}
