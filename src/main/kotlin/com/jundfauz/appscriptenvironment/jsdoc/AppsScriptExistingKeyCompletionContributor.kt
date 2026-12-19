package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.lang.javascript.dialects.JSDialectSpecificHandlersFactory
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSType

/**
 * Completes keys with the caret at the start or inside of an existing one, as in `upd|ateProtectedRange: { ... }`, and
 * replaces that key. WebStorm offers nothing there: it parses the text with the key cut in two at the caret.
 */
class AppsScriptExistingKeyCompletionContributor : CompletionContributor() {

    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC) return
        val file = parameters.originalFile
        if (!AppsScriptJSDocStringEnums.isEnabled(file)) return

        val offset = parameters.offset
        val name = file.findElementAt(offset) ?: return
        val property = name.parent as? JSProperty ?: return
        if (property.nameIdentifier != name || property.isShorthanded || !isIdentifier(name.text)) return
        val literal = property.parent as? JSObjectLiteralExpression ?: return
        val type = JSDialectSpecificHandlersFactory.findExpectedType(literal) ?: return

        val otherKeys = literal.properties.filter { it != property }.mapNotNullTo(HashSet()) { it.name }
        val signatures = AppsScriptUnknownKeys.objectTypes(type)
            .flatMap { it.asRecordType().properties }
            .distinctBy { it.memberName }
            .filter { it.memberName !in otherKeys && isIdentifier(it.memberName) }
        if (signatures.isEmpty()) return

        val prefix = name.text.substring(0, offset - name.textRange.startOffset)
        val keys = result.withPrefixMatcher(prefix)
        for (signature in signatures) {
            keys.addElement(
                LookupElementBuilder.create(signature.memberName)
                    .withIcon(AllIcons.Nodes.Property)
                    .withTypeText(signature.jsType?.getTypeText(JSType.TypeTextFormat.PRESENTABLE), true)
                    .withInsertHandler { context, _ -> deleteRestOfOldKey(context) }
            )
        }
        result.stopHere()
    }

    private fun deleteRestOfOldKey(context: InsertionContext) {
        val text = context.document.charsSequence
        val start = context.tailOffset
        var end = start
        while (end < text.length && isIdentifierPart(text[end])) end++
        context.document.deleteString(start, end)
    }

    private fun isIdentifier(text: String) = text.isNotEmpty() && text.all(::isIdentifierPart)

    private fun isIdentifierPart(char: Char) = char.isLetterOrDigit() || char == '_' || char == '$'
}
