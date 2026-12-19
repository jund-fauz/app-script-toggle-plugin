package com.jundfauz.appscriptenvironment.completion

import com.intellij.codeInsight.daemon.ImplicitUsageProvider
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService

/**
 * Marks a project global as used when another project file uses it. The unused-symbol inspections keep only the
 * references that resolve to the global, and WebStorm resolves a name such as `PasteNormal` in another file to the
 * library's declaration rather than to `const { PasteNormal } = MASTER`.
 */
class AppsScriptGlobalImplicitUsageProvider : ImplicitUsageProvider {

    override fun isImplicitUsage(element: PsiElement): Boolean {
        val named = element as? PsiNamedElement ?: return false
        val file = element.containingFile as? JSFile ?: return false
        if (!AppsScriptEnvironmentService.getInstance(file.project).isEnvironmentEnabled()) return false
        if (!AppsScriptGlobalUsageSearch.isProjectGlobalDeclaration(element)) return false
        var used = false
        AppsScriptGlobalUsageSearch.processUsagesInOtherFiles(named, file, GlobalSearchScope.projectScope(file.project)) {
            used = true
            false
        }
        return used
    }

    override fun isImplicitRead(element: PsiElement): Boolean = isImplicitUsage(element)

    override fun isImplicitWrite(element: PsiElement): Boolean = false
}
