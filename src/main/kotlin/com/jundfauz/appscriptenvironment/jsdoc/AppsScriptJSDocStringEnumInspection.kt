package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSElementVisitor
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.lang.javascript.psi.types.JSAnyType
import com.intellij.lang.javascript.psi.types.JSUnknownType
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
                val found = AppsScriptJSDocStringEnums.findTarget(node)
                if (found == null) {
                    checkPlainProperty(node)
                    return
                }
                val (target, expected) = found
                val actual = findMismatch(node, expected) ?: return
                // reported on the property
                if (node is JSObjectLiteralExpression && node.properties.any(::hasMismatch)) return
                holder.registerProblem(
                    node,
                    "${target.kind.valueLabel} ${AppsScriptJSDocStringEnums.presentableText(actual)} is not assignable to " +
                        "${target.kind.targetLabel} ${AppsScriptJSDocStringEnums.presentableText(expected)}",
                    ProblemHighlightType.GENERIC_ERROR_OR_WARNING
                )
            }

            /** A key without an enum next to keys with one, such as `sourceSheet: 5` beside `pasteType`. */
            private fun checkPlainProperty(node: JSExpression) {
                val expected = AppsScriptJSDocStringEnums.findPlainPropertyType(node) ?: return
                val actual = findMismatch(node, expected) ?: return
                holder.registerProblem(
                    node,
                    "${AppsScriptJSDocStringEnums.TargetKind.PROPERTY.valueLabel} " +
                        "${AppsScriptJSDocStringEnums.presentableText(actual)} is not assignable to " +
                        "${AppsScriptJSDocStringEnums.TargetKind.PROPERTY.targetLabel} " +
                        AppsScriptJSDocStringEnums.presentableText(expected),
                    ProblemHighlightType.GENERIC_ERROR_OR_WARNING
                )
            }
        }
    }

    /** The type of [value] if it does not fit [expected]. */
    private fun findMismatch(value: JSExpression, expected: JSType): JSType? =
        JSResolveUtil.getExpressionJSType(value)
            ?.takeUnless { it is JSAnyType || it is JSUnknownType || expected.isDirectlyAssignableType(it, null) }

    private fun hasMismatch(property: JSProperty): Boolean {
        val value = property.value ?: return false
        // `{deep: {sheet: 1}}` is reported on `1`
        if (value is JSObjectLiteralExpression && value.properties.any(::hasMismatch)) return true
        val expected = AppsScriptJSDocStringEnums.findTarget(value)?.second
            ?: AppsScriptJSDocStringEnums.findPlainPropertyType(value)
            ?: return false
        return findMismatch(value, expected) != null
    }
}
