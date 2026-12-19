package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.psi.JSFile
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService

/**
 * Adds the usages of a project global in the project's other files to reference searches. WebStorm resolves such a
 * name, as in `const { log } = MASTER` used by another file, to the library's own declaration, so without this the
 * global looks unused (grayed out) and Find Usages misses those files.
 */
class AppsScriptGlobalReferencesSearcher :
    QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {

    override fun processQuery(
        queryParameters: ReferencesSearch.SearchParameters,
        consumer: Processor<in PsiReference>
    ) {
        val target = queryParameters.elementToSearch as? PsiNamedElement ?: return
        val file = target.containingFile as? JSFile ?: return
        if (!AppsScriptEnvironmentService.getInstance(file.project).isEnvironmentEnabled()) return
        if (!AppsScriptGlobalUsageSearch.isProjectGlobalDeclaration(target)) return

        AppsScriptGlobalUsageSearch.processUsagesInOtherFiles(target, file, queryParameters.effectiveSearchScope) {
            consumer.process(it)
        }
    }
}
