package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.InspectionSuppressor
import com.intellij.codeInspection.SuppressQuickFix
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.jsdoc.JSDocTagType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference

/**
 * Turns off WebStorm's warnings that come from reading a JSDoc string enum such as `{MergeAll|MergeVertically}` as
 * unknown types: the unresolved names themselves, and the type checks of values assigned to such a type, which
 * [AppsScriptJSDocStringEnumInspection] performs instead.
 */
class AppsScriptJSDocStringEnumSuppressor : InspectionSuppressor {

    override fun isSuppressedFor(element: PsiElement, toolId: String): Boolean = when (toolId) {
        VALIDATE_JSDOC -> isEnumTypeExpression(element)
        CHECK_FUNCTION_SIGNATURES, VALIDATE_TYPES -> isCheckedByEnumInspection(element)
        else -> false
    }

    override fun getSuppressActions(element: PsiElement?, toolId: String): Array<SuppressQuickFix> = SuppressQuickFix.EMPTY_ARRAY

    /** True if every unresolved name in this JSDoc type is a bare name inside a union, so it is a string enum member. */
    private fun isEnumTypeExpression(element: PsiElement): Boolean {
        val tagType = element as? JSDocTagType ?: element.parent as? JSDocTagType ?: return false
        if (!AppsScriptJSDocStringEnums.isEnabled(tagType)) return false
        val text = tagType.text
        val unresolved = tagType.references.filter(::isUnresolved)
        return unresolved.isNotEmpty() && unresolved.all { isUnionMemberName(text, it) }
    }

    private fun isUnresolved(reference: PsiReference): Boolean =
        if (reference is PsiPolyVariantReference) reference.multiResolve(false).isEmpty() else reference.resolve() == null

    private fun isUnionMemberName(text: String, reference: PsiReference): Boolean {
        val range = reference.rangeInElement
        val name = range.substring(text)
        if (!IDENTIFIER.matches(name) || AppsScriptJSDocStringEnums.isTypeParameterName(name)) return false
        val before = text.substring(0, range.startOffset).trimEnd().lastOrNull()
        val after = text.substring(range.endOffset).trimStart().firstOrNull()
        return before == '|' || after == '|'
    }

    private fun isCheckedByEnumInspection(element: PsiElement): Boolean {
        var expression = element as? JSExpression ?: element.parent as? JSExpression ?: return false
        if (!AppsScriptJSDocStringEnums.isEnabled(expression)) return false
        while (true) {
            if (AppsScriptJSDocStringEnums.findTarget(expression) != null) return true
            expression = expression.parent as? JSExpression ?: return false
        }
    }

    private companion object {
        const val VALIDATE_JSDOC = "JSValidateJSDoc"
        const val CHECK_FUNCTION_SIGNATURES = "JSCheckFunctionSignatures"
        const val VALIDATE_TYPES = "JSValidateTypes"
        val IDENTIFIER = Regex("[A-Za-z_$][\\w$]*")
    }
}
