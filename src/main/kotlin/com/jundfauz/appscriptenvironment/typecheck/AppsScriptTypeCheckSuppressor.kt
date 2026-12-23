package com.jundfauz.appscriptenvironment.typecheck

import com.intellij.codeInspection.InspectionSuppressor
import com.intellij.codeInspection.SuppressQuickFix
import com.intellij.lang.javascript.DialectDetector
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiElement

/** Turns off the checks of types that the TypeScript compiler does as well, so a mistake is reported once. */
class AppsScriptTypeCheckSuppressor : InspectionSuppressor {

    override fun isSuppressedFor(element: PsiElement, toolId: String): Boolean {
        if (toolId !in SUPPRESSED_TOOLS || !AppsScriptTypeCheckService.getInstance(element.project).isActive) return false
        val file = element.containingFile?.originalFile ?: return false
        if (DialectDetector.isTypeScript(file)) return false
        val virtualFile = file.virtualFile ?: return false
        return ProjectFileIndex.getInstance(element.project).isInContent(virtualFile)
    }

    override fun getSuppressActions(element: PsiElement?, toolId: String): Array<SuppressQuickFix> = SuppressQuickFix.EMPTY_ARRAY

    private companion object {
        val SUPPRESSED_TOOLS = setOf("JSValidateTypes", "JSCheckFunctionSignatures", "AppsScriptJSDocStringEnum")
    }
}
