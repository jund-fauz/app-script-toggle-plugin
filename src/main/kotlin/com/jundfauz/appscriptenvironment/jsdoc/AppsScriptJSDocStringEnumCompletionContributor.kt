package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.lang.javascript.JavascriptLanguage
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext

/** Offers the values of a JSDoc string enum such as `{MergeAll|MergeVertically}` inside a string passed for it. */
class AppsScriptJSDocStringEnumCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().withLanguage(JavascriptLanguage).withParent(JSLiteralExpression::class.java),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet
                ) {
                    val literal = parameters.position.parent as? JSLiteralExpression ?: return
                    if (!literal.isQuotedLiteral || !AppsScriptJSDocStringEnums.isEnabled(literal)) return
                    val (_, expected) = AppsScriptJSDocStringEnums.findTarget(literal) ?: return
                    for (value in AppsScriptJSDocStringEnums.literalValues(expected)) {
                        result.addElement(PrioritizedLookupElement.withPriority(LookupElementBuilder.create(value), 100.0))
                    }
                }
            }
        )
    }
}
